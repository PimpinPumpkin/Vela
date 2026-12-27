package app.vela.core.placedata

import app.vela.core.data.OverpassEndpoints
import app.vela.core.data.PlaceCache
import app.vela.core.model.Place
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Overpass reply shape for STREAM parsing: only the tags of each element are read. */
@Serializable
internal data class OsmTagsResp(val elements: List<OsmTagsElement> = emptyList())

@Serializable
internal data class OsmTagsElement(val tags: Map<String, String>? = null)

/**
 * The place's own OpenStreetMap tags (delivery, takeaway, outdoor_seating, diet:*, payment:*, wheelchair, ...), one small
 * Overpass request per place open: named amenities within [RADIUS_M] of the place, stream-parsed, the first two mirrors
 * of [OverpassEndpoints], cached in memory for [TTL_MS] (a failure is never cached). Only elements whose name matches the
 * place count, and a tag two matching elements disagree on is dropped.
 */
object OsmPlaceFeatures {
    const val RADIUS_M = 50
    const val TTL_MS = 30 * 60_000L
    private const val MAX_CACHE = 64
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile private var client: OkHttpClient? = null
    private fun http(): OkHttpClient = client ?: OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).build().also { client = it }

    private class Entry(val at: Long, val value: Map<AboutFeature, Boolean>)
    private val cache = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > MAX_CACHE
    }

    internal fun query(lat: Double, lng: Double): String =
        "[out:json][timeout:8];nwr(around:$RADIUS_M,${"%.5f".format(Locale.US, lat)},${"%.5f".format(Locale.US, lng)})[\"amenity\"][\"name\"];out tags 20;"

    /** The features OSM states for [place]; null when Overpass failed (nothing cached), an empty map when it answered with nothing. */
    suspend fun fetch(place: Place, now: Long = System.currentTimeMillis()): Map<AboutFeature, Boolean>? {
        val key = PlaceCache.keyOf(place)
        synchronized(cache) { cache[key]?.takeIf { now - it.at < TTL_MS }?.let { return it.value } }
        val q = query(place.location.lat, place.location.lng)
        for (ep in OverpassEndpoints.ENDPOINTS.take(2)) {
            val req = Request.Builder().url(ep + "?data=" + URLEncoder.encode(q, "UTF-8")).header("User-Agent", app.vela.core.VelaConfig.VELA_UA).build()
            val got = call(req) ?: continue
            val feats = featuresOf(place.name, got.elements.mapNotNull { it.tags })
            synchronized(cache) { cache[key] = Entry(now, feats) }
            return feats
        }
        return null
    }

    /** One request, stream-parsed on OkHttp's thread; canceling the caller cancels the call, so a slow mirror holds nothing. */
    @OptIn(ExperimentalSerializationApi::class)
    private suspend fun call(req: Request): OsmTagsResp? = suspendCancellableCoroutine { cont ->
        val c = http().newCall(req)
        cont.invokeOnCancellation { c.cancel() }
        c.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resume(null) }
            override fun onResponse(call: Call, response: Response) {
                val parsed = runCatching {
                    response.use { r -> if (r.isSuccessful) r.body?.let { json.decodeFromStream<OsmTagsResp>(it.byteStream()) } else null }
                }.getOrNull()
                if (cont.isActive) cont.resume(parsed)
            }
        })
    }

    /** The features of the elements named like [placeName]; a feature two elements contradict is dropped. */
    fun featuresOf(placeName: String, elements: List<Map<String, String>>): Map<AboutFeature, Boolean> {
        val own = elements.filter { t -> t["name"]?.let { PlaceMatcher.nameScore(placeName, it) > 0.0 } == true }
        if (own.isEmpty()) return emptyMap()
        val values = HashMap<AboutFeature, MutableSet<Boolean>>()
        for (t in own) for ((f, v) in AboutFromSources.fromOsm(t)) values.getOrPut(f) { HashSet() }.add(v)
        return values.filterValues { it.size == 1 }.mapValues { it.value.first() }
    }
}
