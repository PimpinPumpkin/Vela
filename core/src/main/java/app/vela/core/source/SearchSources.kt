package app.vela.core.source

import android.content.Context
import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.data.LowDataMode
import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import app.vela.core.model.OsmKind
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.search.OpenFarName
import app.vela.core.source.SourceText.at
import app.vela.core.source.SourceText.number
import app.vela.core.source.SourceText.rows
import app.vela.core.source.SourceText.text
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import java.io.File
import java.text.Normalizer
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Places and addresses of the whole world from ArcGIS's geocoder, one more backup beside Photon and the phone's own data: used without
 * Google, and when Google refuses. On the rules, health record and refusal checks of [PlaceSources]; whatever goes wrong is an empty answer.
 * Nothing is written to the phone: ArcGIS lets its free answers be shown, not stored.
 */
@Singleton
class SearchSources internal constructor(
    private val http: SourceHttp,
    dir: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val calibration: () -> Calibration = { CalibrationStore.latest },
) {
    @Inject constructor(@ApplicationContext context: Context, client: OkHttpClient) : this(OkHttpSourceHttp(client), File(context.filesDir, "place_sources"))

    /** The source's switch in Settings, set by the app. */
    @Volatile var enabled: (String) -> Boolean = { true }
    private val rules get() = SourceRules.of(KEY, calibration())

    init { SourceHealth.keepIn(File(dir, "health")) } // the same record as PlaceSources

    /** What [typed] may become, at most three places: names first, then each one's position, so four requests; none while typing goes on. */
    suspend fun suggest(typed: String, near: LatLng?): List<Place> {
        delay(PAUSE_MS)
        val r = rules
        val names = ask(r, url(r, "urlSuggest", typed, near), r.text("markSuggest")).rows(r.text("suggestions"))
            .filter { !it.at(r.text("many")).bool() }.mapNotNull { s -> s.text(r.text("suggestion"))?.let { t -> s.text(r.text("key"))?.let { t to it } } }
        return coroutineScope {
            names.take(3).map { (text, key) ->
                async {
                    // Two readings: the place that comes back for a name has to begin like it.
                    places(r, ask(r, url(r, "urlFind", text, null, key), r.text("mark")), near).firstOrNull()
                        ?.takeIf { p -> words(text).containsAll(words(p.name)) }
                }
            }.awaitAll()
        }.filterNotNull().once()
    }

    /** The places and addresses a finished text names. Every typed word has to be in the answer: "Musee d Or" is not a street "Les Gouttes d'Or". */
    suspend fun search(text: String, near: LatLng?): List<Place> {
        val r = rules
        return places(r, ask(r, url(r, "urlFind", text, near), r.text("mark")), near).filter { fits(text, it, r) }.once()
    }

    /** The street address at [at], null where it knows only a shop's name or a district. */
    suspend fun reverse(at: LatLng, lang: String): Place? {
        val r = rules
        val a = ask(r, r.url("urlReverse", "LAT" to at.lat.toString(), "LNG" to at.lng.toString(), "LANG" to lang), r.text("markReverse")).at("address") ?: return null
        val street = a.text("Address") ?: return null
        val city = a.text("City")
        val found = LatLng(a.number("Y") ?: return null, a.number("X") ?: return null)
        val label = a.text("LongLabel").orEmpty() // the same address in one line: a second reading
        if (a.text("Addr_type") == "Locality" || at.distanceTo(found) > REVERSE_M || (city != null && city !in label)) return null
        val country = country(a.text("CountryCode"))
        val cc = country?.country?.lowercase(Locale.ROOT)
        val zip = listOfNotNull(a.text("Postal"), a.text("PostalExt").takeIf { cc == "ca" }).joinToString(" ").ifEmpty { null }
        val region = a.text("Region")
        val tail = listOfNotNull(city, listOfNotNull(region?.takeIf { it != city }, zip).joinToString(" ").ifEmpty { null }).joinToString(", ").ifEmpty { null }
        val abroad = country?.takeIf { it.country != Locale.getDefault().country }?.getDisplayCountry(Locale.ENGLISH)
        return Place(
            id = "pin:${at.lat},${at.lng}", name = street, location = at, address = listOfNotNull(street, tail, abroad).joinToString(", "),
        )
    }

    private fun url(r: SourceRules, name: String, text: String, near: LatLng?, key: String = ""): String =
        // About a kilometer is enough to lean on.
        r.url(name, "TEXT" to text, "KEY" to key, "LAT" to near?.let { "%.2f".format(Locale.ROOT, it.lat) }.orEmpty(), "LNG" to near?.let { "%.2f".format(Locale.ROOT, it.lng) }.orEmpty())
            .replace("&location=,", "").replace("&magicKey=&", "&")

    /** The reply behind [url] as JSON, null for "nothing there" as for any trouble, which goes on the source's record. */
    private suspend fun ask(r: SourceRules, url: String, mark: String): JsonElement? {
        if (r.off || LowDataMode.enabled || !enabled(KEY) || !SourceHealth.canTry(SOURCE, now())) return null
        // A text or a point it can do nothing with comes back as an error 400 inside a good reply.
        val none = r.text("none")
        val asked = SourceHttp { u, call -> http.get(u, call).let { if (it is SourceAnswer.Page && none.isNotEmpty() && none in it.body) SourceAnswer.Page(404, it.host, it.body) else it } }
        return try {
            val body = SourceNet(asked, r, SourceRules.of(SourceDefaults.SHARED, calibration()), "en", calibration().userAgent).page(url, mark, mayMiss = true)
            val json = body?.let { SourceText.json(it) ?: throw SourceStop(SourceTrouble.BROKEN) }
            SourceHealth.recordSuccess(SOURCE)
            json
        } catch (e: SourceStop) {
            if (e.why == SourceTrouble.REFUSED || e.why == SourceTrouble.BROKEN) SourceHealth.recordFailure(SOURCE, now(), hardBlock = e.why == SourceTrouble.REFUSED)
            null
        }
    }

    private fun places(r: SourceRules, reply: JsonElement?, near: LatLng?): List<Place> = reply.rows(r.text("rows")).mapNotNull { c ->
        val at = LatLng(c.number(r.text("lat")) ?: return@mapNotNull null, c.number(r.text("lng")) ?: return@mapNotNull null)
        val box = (r.list("box").map { c.number(it) ?: return@mapNotNull null }.takeIf { it.size == 4 } ?: return@mapNotNull null).let { (w, s, e, n) -> LatLngBounds(s, w, n, e) }
        if ((c.number(r.text("score")) ?: 0.0) < r.number("minScore", 90) || at.lat !in box.south..box.north || at.lng !in box.west..box.east) return@mapNotNull null
        val line = c.text(r.text("address")) ?: return@mapNotNull null
        val named = c.text(r.text("name")); val type = c.text(r.text("type")); val kind = c.text(r.text("kind")).orEmpty()
        val area = if (kind != "Locality") null else when (type) {
            "City" -> "city"; "State or Province" -> "state"; "Country" -> "country"; else -> null
        }
        val postal = kind.startsWith("Postal")
        val name = if (postal) line.split(',').map { it.trim() }.firstOrNull { p -> p.any { it.isDigit() } } ?: return@mapNotNull null else named ?: line.substringBefore(',')
        val abroad = country(c.text(r.text("country")))?.takeIf { it.country != Locale.getDefault().country }?.displayCountry?.takeIf { it != name }
        Place(
            id = "arcgis:%.5f,%.5f,%s".format(Locale.ROOT, at.lat, at.lng, name), name = name, location = at, category = if (postal) "Postal code" else if (named == null) "Address" else type,
            address = listOfNotNull(line, abroad).joinToString(", "), phone = SourceCheck.phone(c.text(r.text("phone"))?.let(::dialled)),
            website = c.text(r.text("web"))?.let { SourceCheck.link(if ("://" in it) it else "https://$it") },
            distanceMeters = near?.distanceTo(at), osmKind = area?.let { OsmKind("place", it, it, box) }, // framed whole, as Photon's cities are
        )
    }

    companion object {
        const val KEY = "arcgis"
        private val SOURCE = SourceHealth.Site.ARCGIS
        private const val PAUSE_MS = 120L
        private const val REVERSE_M = 150.0
        private const val SAME_PLACE_M = 150.0
        private const val SAME_AREA_M = 30_000.0
        private val MARKS = Regex("\\p{Mn}+")
        private val COUNTRIES by lazy { Locale.getISOCountries().associate { c -> Locale("", c).let { runCatching { it.isO3Country }.getOrDefault("") to it } } }

        /** Asked for the address at a point when OpenStreetMap's geocoder has none ([app.vela.core.data.MapDataSource.reverseGeocode]); set by the app. */
        @Volatile var spareReverse: (suspend (LatLng) -> Place?)? = null

        private fun country(iso3: String?): Locale? = iso3?.let { COUNTRIES[it] }

        /** "+(33)-(1)-40494814" as "+33 1 40494814". */
        internal fun dialled(s: String): String = if (s.startsWith("+(")) s.replace("(", "").replace(")", "").replace('-', ' ') else s

        internal fun words(s: String): Set<String> =
            MARKS.replace(Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD), "").replace("ß", "ss").split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()

        /** Every word of [typed] begins one of the place's, or is the long form of a short one there ("street" for "St"). */
        internal fun fits(typed: String, p: Place, r: SourceRules): Boolean {
            val there = words("${p.name} ${p.address}")
            return words(typed).filter { w -> (w.length > 2 || w.any { it.isDigit() }) && w !in r.list("loose") }.all { w -> there.any { it.startsWith(w) || (it.length in 2..3 && w.startsWith(it) && !it[0].isDigit()) } }
        }

        /** One row per place: the same name close by is the same place (its entry with a street address comes first). */
        internal fun List<Place>.once(): List<Place> = fold(emptyList()) { out, p -> if (out.any { twins(it, p) }) out else out + p }

        /** [more] without what [shown] has under the same name close by, or as the same house. */
        fun new(more: List<Place>, shown: List<Place>): List<Place> = more.filterNot { m -> shown.any { twins(it, m) || it.location.distanceTo(m.location) < 60.0 && sameLine(it, m) } }

        /** The same name close by, with "Musée d'Orsay" and "Musee d'Orsay" one name; two cities or regions of a name may have their middles farther apart. */
        private fun twins(a: Place, b: Place): Boolean = words(a.name).let { it.isNotEmpty() && it == words(b.name) } &&
            a.location.distanceTo(b.location) <= if (OpenFarName.isArea(a.osmKind) && OpenFarName.isArea(b.osmKind)) SAME_AREA_M else SAME_PLACE_M

        private fun sameLine(a: Place, b: Place): Boolean = (a.address ?: a.name).substringBefore(',').let { x ->
            x.any { it.isDigit() } && words(x) == words((b.address ?: b.name).substringBefore(',')) && (a.category == "Address" || b.category == "Address")
        }
    }
}
