package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlin.math.roundToInt

/** A Wikipedia page summary: the overview text, its source link and the page's own point (kept to check it is the tapped place). */
@Serializable
data class VelaSummary(
    val title: String,
    val qid: String? = null,
    val text: String,
    val pageUrl: String? = null,
    val lat: Double? = null,
    val lng: Double? = null,
    val blurb: String? = null,
)

/** One candidate picture of an area's photo strip. [hi] marks a large original (a 960 px copy exists). */
data class VelaPhoto(val title: String, val url: String, val hi: Boolean, val section: Int)

/**
 * "Use Vela without Google" area content: the keyless sources that stand in for Google's area sheet for the
 * page: the Wikipedia page summary (overview + source link), the Wikipedia and Wikivoyage media lists (photo strip), Wikidata's
 * population claim and NASA POWER's 30-year climatology (the monthly table). Every parser is tolerant: anything unreadable is null.
 */
object VelaAreaParsers {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    const val WIKIPEDIA = "https://en.wikipedia.org/api/rest_v1/page"
    const val WIKIVOYAGE = "https://en.wikivoyage.org/api/rest_v1/page"

    private fun enc(title: String) = java.net.URLEncoder.encode(title.trim().replace(' ', '_'), "UTF-8").replace("+", "%20")

    fun summaryUrl(title: String) = "$WIKIPEDIA/summary/${enc(title)}"
    fun mediaUrl(base: String, title: String) = "$base/media-list/${enc(title)}"
    fun populationUrl(qid: String) = "https://www.wikidata.org/w/api.php?action=wbgetclaims&format=json&entity=$qid&property=P1082"

    fun nasaUrl(lat: Double, lng: Double): String =
        "https://power.larc.nasa.gov/api/temporal/climatology/point?parameters=T2M,T2M_RANGE,PRECTOTCORR&community=RE" +
            "&longitude=${String.format(java.util.Locale.US, "%.2f", lng)}&latitude=${String.format(java.util.Locale.US, "%.2f", lat)}&format=JSON"

    /**
     * Page titles to try for [place], most likely first: the name alone, the name with its region ("New York, New York" is the city), and
     * a city's name with "City" ("New York City", "Mexico City"). "New York" alone is a disambiguation page and is skipped by [parseSummary].
     */
    fun titleCandidates(place: Place, kind: AreaKind): List<String> {
        val name = place.name.trim()
        if (name.isEmpty()) return emptyList()
        val parts = place.address.orEmpty().split(',').map { it.trim() }
            .filter { it.isNotEmpty() && it.none { c -> c.isDigit() } && !it.equals(name, ignoreCase = true) }
        val region = if (kind == AreaKind.CITY || kind == AreaKind.REGION) parts.dropLast(1).lastOrNull() else null
        return listOfNotNull(
            name,
            region?.let { "$name, $it" },
            if (kind == AreaKind.CITY) "$name City" else null,
        ).distinct()
    }

    /** The summary of a standard article with text; null for a disambiguation page, a missing page or anything unreadable. */
    fun parseSummary(body: String): VelaSummary? {
        val o = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        if (o.str("type") != "standard") return null
        val text = o.str("extract")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val coords = o["coordinates"] as? JsonObject
        val page = ((o["content_urls"] as? JsonObject)?.get("desktop") as? JsonObject)?.str("page")
        return VelaSummary(
            title = o.str("title") ?: return null,
            qid = o.str("wikibase_item"),
            text = text,
            pageUrl = page?.takeIf { it.startsWith("https://") },
            lat = (coords?.get("lat") as? JsonPrimitive)?.doubleOrNull,
            lng = (coords?.get("lon") as? JsonPrimitive)?.doubleOrNull,
            blurb = o.str("description"),
        )
    }

    private val AREA_WORD = Regex("country|state|province|region|prefecture|territory|city|capital|municipality|county|district|island|town|village|borough", RegexOption.IGNORE_CASE)

    /**
     * True when [s] is the page of the tapped area: its own point lies within the kind's reach of the tap, and a page with no point reads as a place by its
     * short description. A country is read by its exact name and a short description that says it is a country or state, wherever the sheet's point
     * is (a row's point can be the viewer's own map center, which would refuse Belgium's page from across the ocean); a city still has to be near.
     */
    fun accepts(s: VelaSummary, kind: AreaKind, tap: LatLng): Boolean {
        if (kind == AreaKind.COUNTRY && COUNTRY_WORD.containsMatchIn(s.blurb.orEmpty())) return true
        val lat = s.lat
        val lng = s.lng
        if (lat != null && lng != null) return AreaContext.verified(kind, tap, LatLng(lat, lng))
        return AREA_WORD.containsMatchIn(s.blurb.orEmpty())
    }

    private val COUNTRY_WORD = Regex("country|sovereign state|republic|kingdom|island nation|nation|territory", RegexOption.IGNORE_CASE)

    private val KEEP = Regex("\\.jpe?g$", RegexOption.IGNORE_CASE)
    // Flags, maps, emblems, people, vehicles and war or disaster pictures are no picture of a place. The title is checked with its underscores read as spaces.
    private val JUNK = Regex(
        "flag|coat of|arms|\\bmap\\b|locator|\\bseal\\b|logo|emblem|diagram|chart|signature|icon|symbol|banner|portrait|\\bking\\b|\\bqueen\\b|" +
            "president|minister|\\bprime\\b|emperor|\\bprince|statue of|airport|airlines|airbus|boeing|\\btrain\\b|\\bmetro\\b|navigo|ticket|taxi|" +
            "desiro|painting|episode|battle|troops|attack|bombing|crash|satellite",
        RegexOption.IGNORE_CASE,
    )
    // A map, chart or engraving by a whole word of the title in several languages. Words are cut at underscores, case changes and digits first, so
    // "MapBelg1832-1724" reads "Map Belg 1832 1724"; "Mapperley" or "Atlas Mountains" photos stay.
    private val SPLIT = Regex("[_\\-(),.]+|(?<=[a-z])(?=[A-Z])|(?<=[A-Za-z])(?=\\d)|(?<=\\d)(?=[A-Za-z])")
    private val MAPS = Regex("\\b(maps?|kaarten?|kaart|karten?|karte|cartes?|carte|mapas?|mappa|atlas(?! mountains)|engravings?|etchings?|lithographs?|google art project)\\b", RegexOption.IGNORE_CASE)

    /** True when a media title names a map, an atlas page, an engraving or a painting scan rather than a photo of the place. */
    fun isMapTitle(title: String): Boolean = MAPS.containsMatchIn(title.removePrefix("File:").replace(SPLIT, " "))

    /** Photos of a media-list reply: jpg pictures only, large originals first (as a 960 px copy), then by their place in the article. */
    fun parsePhotos(body: String): List<VelaPhoto> {
        val items = runCatching { json.parseToJsonElement(body).jsonObject["items"] as? JsonArray }.getOrNull() ?: return emptyList()
        val out = ArrayList<VelaPhoto>()
        for (el in items) {
            val o = el as? JsonObject ?: continue
            val title = o.str("title") ?: continue
            if (o.str("type") != "image" || !KEEP.containsMatchIn(title) || JUNK.containsMatchIn(title.replace('_', ' ')) || isMapTitle(title)) continue
            if ((o["showInGallery"] as? JsonPrimitive)?.contentOrNull == "false") continue
            val sets = (o["srcset"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: continue
            val best = sets.maxByOrNull { it.str("scale")?.removeSuffix("x")?.toDoubleOrNull() ?: 0.0 } ?: continue
            val src = best.str("src")?.substringBefore('?') ?: continue
            val hi = (best.str("scale")?.removeSuffix("x")?.toDoubleOrNull() ?: 1.0) >= 2.0
            val full = if (src.startsWith("//")) "https:$src" else src
            if (!full.startsWith("https://")) continue
            val url = if (hi) full.replaceFirst(Regex("/\\d+px-"), "/960px-") else full
            out += VelaPhoto(title, url, hi, (o["section_id"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 99)
        }
        return out.sortedWith(compareBy({ !it.hi }, { it.section }))
    }

    /** The two lists interleaved (travel guide first), a picture once, at most [max]. */
    fun mergePhotos(first: List<VelaPhoto>, second: List<VelaPhoto>, max: Int = 10): List<String> {
        val out = LinkedHashMap<String, String>()
        var i = 0
        while (out.size < max && (i < first.size || i < second.size)) {
            first.getOrNull(i)?.let { out.putIfAbsent(it.title.lowercase(), it.url) }
            if (out.size < max) second.getOrNull(i)?.let { out.putIfAbsent(it.title.lowercase(), it.url) }
            i++
        }
        return out.values.toList()
    }

    /** The newest population claim (the preferred one, else the latest "point in time", else the last listed) of a wbgetclaims reply. */
    fun parsePopulation(body: String): Long? {
        val claims = runCatching { (json.parseToJsonElement(body).jsonObject["claims"] as? JsonObject)?.get("P1082") as? JsonArray }.getOrNull() ?: return null
        fun amount(c: JsonObject): Long? = (((((c["mainsnak"] as? JsonObject)?.get("datavalue") as? JsonObject)?.get("value")) as? JsonObject)
            ?.str("amount"))?.toDoubleOrNull()?.toLong()?.takeIf { it > 0 }
        fun time(c: JsonObject): String = ((((c["qualifiers"] as? JsonObject)?.get("P585") as? JsonArray)?.firstOrNull() as? JsonObject)
            ?.get("datavalue") as? JsonObject)?.let { (it["value"] as? JsonObject)?.str("time") }.orEmpty()
        val list = claims.mapNotNull { it as? JsonObject }.filter { amount(it) != null }
        val pick = list.firstOrNull { it.str("rank") == "preferred" } ?: list.filter { time(it).isNotEmpty() }.maxByOrNull { time(it) } ?: list.lastOrNull()
        return pick?.let { amount(it) }
    }

    private val NASA_MONTHS = listOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
    private val DAYS = listOf(31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)

    /**
     * NASA POWER climatology (30-year monthly means) as the 12-month table: the mean temperature plus and minus half the daily range for the
     * month's typical high and low, rain per day times the month's days. Null unless all twelve months carry all three values.
     * Rows are in calendar order; [note] says where the figures were read ("Brussels" for a country).
     */
    fun parseNasa(body: String, note: String? = null): ClimateTable? {
        val p = runCatching { (json.parseToJsonElement(body).jsonObject["properties"] as? JsonObject)?.get("parameter") as? JsonObject }.getOrNull() ?: return null
        fun series(key: String): Map<String, Double>? = (p[key] as? JsonObject)?.let { o ->
            NASA_MONTHS.associateWith { m -> (o[m] as? JsonPrimitive)?.doubleOrNull?.takeIf { it > -900 } ?: return null }
        }
        val mean = series("T2M") ?: return null
        val range = series("T2M_RANGE") ?: return null
        val rain = series("PRECTOTCORR") ?: return null
        val rows = NASA_MONTHS.mapIndexed { i, m ->
            val high = round1(mean.getValue(m) + range.getValue(m) / 2.0)
            val low = round1(mean.getValue(m) - range.getValue(m) / 2.0)
            val mm = (rain.getValue(m) * DAYS[i]).roundToInt().toDouble()
            MonthlyClimate(i + 1, ClimateOrder.labelFor(i + 1), high, low, rainMm = mm, icon = ClimateIcons.fromRainAndTemp(high, low, mm, null))
        }
        val (peak, off) = BestMonths.compute(rows)
        return ClimateTable(rows, ClimateSource.NASA_POWER, peakMonths = peak, offMonths = off, note = note)
    }

    private fun round1(v: Double) = (v * 10).roundToInt() / 10.0

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}

/**
 * The best and the hardest months of a 12-month table, from its own numbers (a stand-in for Google's peak and off season, which come from
 * visits): a month is penalized for a daytime high under 18 or over 24 degrees, for a night under freezing and for rain. The three best
 * and the three worst months are the lines; a table whose months barely differ gets none.
 */
object BestMonths {
    private const val MIN_SPREAD = 2.0

    fun penalty(row: MonthlyClimate): Double {
        val cold = if (row.highC < 18.0) 18.0 - row.highC else 0.0
        val hot = if (row.highC > 24.0) (row.highC - 24.0) * 1.5 else 0.0
        val frost = if (row.lowC < 0.0) -row.lowC * 0.3 else 0.0
        return cold + hot + frost + (row.rainMm ?: 0.0) / 50.0
    }

    /** (best months, hardest months), each ascending; both empty when the table is not 12 months or the months are alike. */
    fun compute(rows: List<MonthlyClimate>): Pair<List<Int>, List<Int>> {
        if (rows.size != 12) return emptyList<Int>() to emptyList()
        val ranked = rows.sortedBy { penalty(it) }
        if (penalty(ranked.last()) - penalty(ranked.first()) < MIN_SPREAD) return emptyList<Int>() to emptyList()
        return ranked.take(3).map { it.month }.sorted() to ranked.takeLast(3).map { it.month }.sorted()
    }
}
