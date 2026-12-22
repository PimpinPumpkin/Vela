package app.vela.data

import app.vela.core.weather.AlplakesSource
import app.vela.core.weather.LakeChain
import app.vela.core.VelaConfig
import app.vela.core.weather.SeaConditions
import app.vela.core.weather.SeaConditionsParser
import app.vela.core.weather.SeaPolicy
import app.vela.core.weather.SeaWind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Beach water temperatures from Open-Meteo Marine (keyless, ~3 KB / ~0.6 s a
 * point). One request carries the current temperature +
 * wave/swell split and today's modeled min/max (see [SeaPolicy.marineUrl]).
 *
 * Not a Google request, so it runs in No Google mode too; never under Low
 * data (the caller gates that). Replies are cached in memory per
 * [SeaPolicy.cacheKey] for [SeaPolicy.TTL_MS]; a lake (every value null) and
 * a sea cell further than 25 km from the beach both read as no reading.
 */
object SeaLoader {

    internal data class Entry(val atMs: Long, val cond: SeaConditions?)

    private val mutex = Mutex()
    private val cache = HashMap<String, Entry>()

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
    }

    internal data class LakeEntry(val atMs: Long, val cond: SeaConditions?)

    private val lakeCache = HashMap<String, LakeEntry>()
    private val replyCache = HashMap<String, Pair<Long, String>>()
    private const val REPLY_TTL_MS = 30 * 60 * 1000L

    /** Log tag for every decision of this feature (one line each). */
    const val TAG = "VelaWater"

    /** One decision line; the Android log is absent in plain unit tests. */
    internal fun log(line: String) {
        try { android.util.Log.i(TAG, line) } catch (_: Throwable) { /* JVM unit test */ }
    }

    /**
     * The sea reading, else (lake, fjord, no sea cell) the regional lake chain. Null = no row.
     * A [SeaPolicy.Kind.SHORE] place (pool, public bath) skips the sea source and asks only the
     * Alplakes model, and only a cell within [SeaPolicy.SHORE_MAX_M] counts: a pool far from the
     * shore gets no row, and nothing is requested outside the modeled lakes.
     */
    suspend fun load(lat: Double, lng: Double, kind: SeaPolicy.Kind = SeaPolicy.Kind.WATER): SeaConditions? {
        if (!lat.isFinite() || !lng.isFinite() || (lat == 0.0 && lng == 0.0)) { log("skip reason=no-coords"); return null }
        val water = loadWater(lat, lng, kind)
        // A pool or bath with no confirmed shore gets no row at all; a beach with no water value can still show wind and UV.
        if (water == null && kind == SeaPolicy.Kind.SHORE) return null
        val wind = loadWind(lat, lng)
        if (wind == null) return water
        return (water ?: SeaConditions(null, null, null, null, null, null, null, lat, lng)).copy(
            windKmh = wind.windKmh, windDirDeg = wind.dirDeg, gustKmh = wind.gustKmh, uv = wind.uv,
        )
    }

    private val windCache = HashMap<String, Pair<Long, SeaWind.Now>>()

    /** Wind and UV: one api.open-meteo.com request per place open, cached like the water value. Null = none. */
    private suspend fun loadWind(lat: Double, lng: Double): SeaWind.Now? {
        val key = SeaPolicy.cacheKey(lat, lng)
        mutex.withLock {
            windCache[key]?.takeIf { SeaPolicy.cacheFresh(System.currentTimeMillis(), it.first) }?.let {
                logWind(it.second, "hit"); return it.second
            }
        }
        val now = withContext(Dispatchers.IO) { getBody(SeaWind.url(lat, lng)) }?.let { SeaWind.parse(it) }
        if (now == null) { log("wind none cache=miss"); return null }
        mutex.withLock {
            if (windCache.size > 128) windCache.clear()
            windCache[key] = System.currentTimeMillis() to now
        }
        logWind(now, "miss")
        return now
    }

    private fun logWind(w: SeaWind.Now, cache: String) =
        log("wind=${w.windKmh} gust=${w.gustKmh} uv=${w.uv} source=Open-Meteo forecast cache=$cache")

    private suspend fun loadWater(lat: Double, lng: Double, kind: SeaPolicy.Kind): SeaConditions? {
        if (kind == SeaPolicy.Kind.SHORE && !AlplakesSource.covers(lat, lng)) {
            log("skip reason=category-needs-shore"); return null
        }
        if (kind != SeaPolicy.Kind.SHORE) loadSea(lat, lng)?.let {
            log("sea value=${it.waterC} source=Open-Meteo marine"); return it
        }
        val lake = loadLake(lat, lng)
        val dist = lake?.let { LakeChain.distKm(lat, lng, it.cellLat, it.cellLng) }
        if (lake != null && kind == SeaPolicy.Kind.SHORE && dist!! * 1000.0 > SeaPolicy.SHORE_MAX_M) {
            log("none reason=not-on-shore dist=${"%.2f".format(java.util.Locale.US, dist)}km"); return null
        }
        if (lake == null) log("none") else log(
            "lake source=${lake.sourceLine?.substringBefore(',')} value=${lake.waterC} " +
                "age=${lake.observedAtMs?.let { (System.currentTimeMillis() - it) / 60_000 }}min dist=${"%.2f".format(java.util.Locale.US, dist)}km",
        )
        return lake
    }

    private suspend fun loadLake(lat: Double, lng: Double): SeaConditions? {
        val key = SeaPolicy.cacheKey(lat, lng)
        val now = System.currentTimeMillis()
        mutex.withLock {
            lakeCache[key]?.takeIf { SeaPolicy.cacheFresh(now, it.atMs) }?.let { return it.cond }
        }
        val out = LakeChain.resolve(lat, lng, now) { url -> lakeGet(url) }
        val cond = out.reading?.let { LakeChain.asConditions(it, lat, lng) }
        if (out.complete) mutex.withLock {
            if (lakeCache.size > 128) lakeCache.clear()
            lakeCache[key] = LakeEntry(System.currentTimeMillis(), cond)
        }
        return cond
    }

    /** One chain request (shared replies such as the buoy list are kept 30 minutes). */
    private suspend fun lakeGet(url: String): String? {
        val now = System.currentTimeMillis()
        mutex.withLock { replyCache[url]?.takeIf { now - it.first < REPLY_TTL_MS }?.let { return it.second } }
        val body = withContext(Dispatchers.IO) { getBody(url) } ?: return null
        mutex.withLock {
            if (replyCache.size > 24) replyCache.clear()
            replyCache[url] = System.currentTimeMillis() to body
        }
        return body
    }

    /** The cached reading for the beach at [lat]/[lng], or the fresh fetch. Null = no reading. */
    private suspend fun loadSea(lat: Double, lng: Double): SeaConditions? {
        val key = SeaPolicy.cacheKey(lat, lng)
        val now = System.currentTimeMillis()
        mutex.withLock { cache[key]?.let { valid(it, lat, lng, now)?.let { return it } } }
        // Null here is a failed fetch (no HTTP 200 / unparseable): it caches
        // nothing, so the next open tries again. A real reply, even a lake's
        // no-reading one, occupies the slot for the hour.
        val fetched = withContext(Dispatchers.IO) { fetch(lat, lng) }
            ?: return null
        mutex.withLock {
            if (cache.size > 128) cache.entries.removeIf { !SeaPolicy.cacheFresh(System.currentTimeMillis(), it.value.atMs) }
            cache[key] = Entry(System.currentTimeMillis(), fetched.takeIf { it.hasReading })
        }
        return fetched.takeIf { it.hasReading && SeaPolicy.cellNear(lat, lng, it.cellLat, it.cellLng) }
    }

    /** The cached entry's reading for the beach at [lat]/[lng], or null: stale,
     *  unread, or answered from a sea cell too far away to trust. Pure, unit-tested.
     *  The entry keeps the raw reading (even a far cell's) so a neighbor sharing
     *  the bucket still gets its own distance verdict instead of a poisoned null. */
    internal fun valid(entry: Entry, lat: Double, lng: Double, nowMs: Long): SeaConditions? {
        if (!SeaPolicy.cacheFresh(nowMs, entry.atMs)) return null
        val cond = entry.cond ?: return null
        if (!cond.hasReading) return null
        return cond.takeIf { SeaPolicy.cellNear(lat, lng, it.cellLat, it.cellLng) }
    }

    /** One marine reply, cancellable: a deselect mid-flight cancels the call
     *  instead of holding a Dispatchers.IO thread up to the 15 s timeout. */
    private suspend fun fetch(lat: Double, lng: Double): SeaConditions? {
        val body = getBody(SeaPolicy.marineUrl(lat, lng)) ?: return null
        return runCatching { SeaConditionsParser.parse(body) }.getOrNull()
    }

    private suspend fun getBody(url: String): String? = suspendCancellableCoroutine { cont ->
        val address = moved(url) ?: run { cont.resumeWith(Result.success(null)); return@suspendCancellableCoroutine }
        val call = http.newCall(Request.Builder().url(address).header("User-Agent", VelaConfig.VELA_UA).build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!cont.isCompleted) cont.resumeWith(Result.success(null))
            }
            override fun onResponse(call: Call, r: Response) {
                val s = r.use { if (it.isSuccessful) it.body?.string() else null }
                if (!cont.isCompleted) cont.resumeWith(Result.success(s))
            }
        })
    }

    /** [url] on the server the remote settings put in place of its own (`waterServers`, by host); null when they switched it off. */
    internal fun moved(url: String, servers: Map<String, String> = app.vela.core.config.CalibrationStore.latest.waterServers): String? {
        val host = url.substringAfter("://").substringBefore('/')
        val to = servers[host] ?: return url
        return if (to.isEmpty()) null else to + url.substringAfter("://").removePrefix(host)
    }
}
