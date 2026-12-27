package app.vela.data

import android.content.Context
import app.vela.core.VelaConfig
import app.vela.core.area.AreaKind
import app.vela.core.area.ClimateTable
import app.vela.core.area.OpenMeteoClimateParser
import app.vela.core.area.BestMonths
import app.vela.core.area.VelaAreaCache
import app.vela.core.area.VelaAreaCodec
import app.vela.core.area.VelaAreaContent
import app.vela.core.area.VelaAreaParsers
import app.vela.core.area.VelaCountries
import app.vela.core.area.VelaCountry
import app.vela.core.area.VelaSummary
import app.vela.core.data.LowDataMode
import app.vela.core.model.Place
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The area sheet of "Use Vela without Google" (country, region, city): the overview, the photo strip, the month table and the facts come from
 * keyless open sources instead of Google's reply. Every section is its own request, all run at once and each calls [update] as it answers,
 * so the sheet fills in without waiting for the slowest. Answers are kept on the device for 14 days ([VelaAreaCache]). Not a Google request;
 * never under Low data (only the bundled country table shows then).
 */
object VelaAreaLoader {
    private const val TAG = "VelaAreaFree"
    private val http: OkHttpClient by lazy { OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build() }

    private fun log(line: String) { try { android.util.Log.i(TAG, line) } catch (_: Throwable) { /* JVM test */ } }

    suspend fun load(ctx: Context, place: Place, kind: AreaKind, month: Int, update: ((VelaAreaContent) -> VelaAreaContent) -> Unit) {
        val country = if (kind == AreaKind.COUNTRY) VelaCountries.find(VelaCountries.all, place) else null
        if (country != null) update { it.copy(country = country) }
        if (LowDataMode.enabled) return
        val cache = VelaAreaCache(File(ctx.cacheDir, "area-free"))
        val t0 = System.nanoTime()
        fun ms() = (System.nanoTime() - t0) / 1_000_000
        coroutineScope {
            // The summary names the article (and its Wikidata item); the photos start at once on the place's own name and ask again only if the article is titled otherwise.
            val summary = async {
                val key = "sum:${place.name.lowercase()}:${"%.1f,%.1f".format(java.util.Locale.US, place.location.lat, place.location.lng)}"
                cache.getOrFetch(key, VelaAreaCodec::decodeSummary, VelaAreaCodec::encodeSummary) {
                    var found: VelaSummary? = null
                    for (title in VelaAreaParsers.titleCandidates(place, kind)) {
                        val body = get(VelaAreaParsers.summaryUrl(title))
                        val s = body?.let { VelaAreaParsers.parseSummary(it) }
                        log("summary try \"$title\" kind=$kind tap=${"%.2f,%.2f".format(java.util.Locale.US, place.location.lat, place.location.lng)} " +
                            (if (body == null) "no reply" else if (s == null) "not a page" else "page at ${s.lat},${s.lng} accepted=${VelaAreaParsers.accepts(s, kind, place.location)}"))
                        if (s != null && VelaAreaParsers.accepts(s, kind, place.location)) { found = s; break }
                    }
                    found
                }.also { s -> update { it.copy(summary = s) }; log("summary ${if (s != null) "ok" else "none"} ${ms()} ms") }
            }
            launch {
                val first = photos(cache, place.name)
                val s = summary.await()
                val urls = if (s != null && !s.title.equals(place.name, ignoreCase = true)) photos(cache, s.title).ifEmpty { first } else first
                update { it.copy(photos = urls) }
                log("photos ${urls.size} ${ms()} ms")
            }
            launch {
                val table = climate(cache, place, kind, country)
                update { it.copy(climate = table) }
                log("climate ${if (table != null) table.source else "none"} ${ms()} ms")
            }
            launch {
                val qid = summary.await()?.qid ?: return@launch
                if (kind != AreaKind.COUNTRY) {
                    val pop = cache.getOrFetch("pop:$qid", { it.toLongOrNull() }, { it.toString() }) { get(VelaAreaParsers.populationUrl(qid))?.let { VelaAreaParsers.parsePopulation(it) } }
                    update { it.copy(population = pop) }
                    log("population ${pop ?: "none"} ${ms()} ms")
                }
            }
        }
        update { it.copy(done = true) }
    }

    /** The picture strip of [title]: the travel guide's photos and the encyclopedia's, interleaved. Empty when neither answers. */
    private suspend fun photos(cache: VelaAreaCache, title: String): List<String> = coroutineScope {
        cache.getOrFetch("ph:${title.lowercase()}", VelaAreaCodec::decodePhotos, VelaAreaCodec::encodePhotos) {
            val guide = async { get(VelaAreaParsers.mediaUrl(VelaAreaParsers.WIKIVOYAGE, title))?.let { VelaAreaParsers.parsePhotos(it) }.orEmpty() }
            val wiki = async { get(VelaAreaParsers.mediaUrl(VelaAreaParsers.WIKIPEDIA, title))?.let { VelaAreaParsers.parsePhotos(it) }.orEmpty() }
            VelaAreaParsers.mergePhotos(guide.await(), wiki.await()).takeIf { it.isNotEmpty() }
        }.orEmpty()
    }

    /** A city's own month table, a country's from its capital (never for a country over [VelaCountries.MAX_CLIMATE_AREA_KM2]); a region has none. */
    private suspend fun climate(cache: VelaAreaCache, place: Place, kind: AreaKind, country: VelaCountry?): ClimateTable? {
        val (lat, lng, note) = when {
            kind == AreaKind.CITY -> Triple(place.location.lat, place.location.lng, null)
            country?.capLat != null && country.capLng != null && country.areaKm2 in 1..VelaCountries.MAX_CLIMATE_AREA_KM2 ->
                Triple(country.capLat!!, country.capLng!!, country.capital)
            else -> return null
        }
        val key = "clim:${"%.2f,%.2f".format(java.util.Locale.US, lat, lng)}"
        return cache.getOrFetch(key, VelaAreaCodec::decodeClimate, VelaAreaCodec::encodeClimate) {
            VelaAreaParsers.parseNasa(get(VelaAreaParsers.nasaUrl(lat, lng)).orEmpty(), note) ?: openMeteo(lat, lng, note)
        }
    }

    /** The fallback when NASA POWER does not answer: Open-Meteo's five-year archive, the same source the Google-side sheet uses. */
    private suspend fun openMeteo(lat: Double, lng: Double, note: String?): ClimateTable? {
        val end = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) - 1
        val url = "https://archive-api.open-meteo.com/v1/archive?latitude=${"%.4f".format(java.util.Locale.US, lat)}&longitude=${"%.4f".format(java.util.Locale.US, lng)}" +
            "&start_date=${end - 4}-01-01&end_date=$end-12-31&daily=temperature_2m_max,temperature_2m_min,precipitation_sum,weather_code&timezone=auto"
        val t = OpenMeteoClimateParser.parse(get(url) ?: return null, 1) ?: return null
        val (peak, off) = BestMonths.compute(t.rows)
        return t.copy(peakMonths = peak, offMonths = off, note = note)
    }

    private suspend fun get(url: String): String? = suspendCancellableCoroutine { cont ->
        val address = AreaServers.moved(url) ?: run { cont.resumeWith(Result.success(null)); return@suspendCancellableCoroutine }
        val call = http.newCall(Request.Builder().url(address).header("User-Agent", VelaConfig.VELA_UA).build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (!cont.isCompleted) cont.resumeWith(Result.success(null)) }
            override fun onResponse(call: Call, r: Response) {
                val s = try { r.use { if (it.isSuccessful) it.body?.string() else null } } catch (e: Exception) { if (e is CancellationException) throw e; null }
                if (!cont.isCompleted) cont.resumeWith(Result.success(s))
            }
        })
    }
}
