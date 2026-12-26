package app.vela.core.guide

import app.vela.core.VelaConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The parsed city pages: one entry per city slug, kept for [CITY_TTL_MS] (the scores change once a year). A failure is never stored.
 * With a [file] it survives restarts (written whole on each change, at most [MAX_CITIES]).
 */
class LaListeStore(private val file: File? = null) {
    @Serializable
    internal data class Entry(val at: Long, val city: LaListeCity)

    @Serializable
    internal data class Snapshot(val cities: Map<String, Entry> = emptyMap())

    private val json = Json { ignoreUnknownKeys = true }
    private var snap: Snapshot? = null

    @Synchronized private fun load(): Snapshot {
        snap?.let { return it }
        val s = file?.takeIf { it.isFile }?.let { f -> runCatching { json.decodeFromString(Snapshot.serializer(), f.readText()) }.getOrNull() }
            ?: Snapshot()
        snap = s
        return s
    }

    @Synchronized private fun save(s: Snapshot) {
        snap = s
        val f = file ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(json.encodeToString(Snapshot.serializer(), s))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    /** The stored city, or null when there is none or it expired. */
    @Synchronized fun city(slug: String, now: Long): LaListeCity? {
        val e = load().cities[slug] ?: return null
        return if (now - e.at < CITY_TTL_MS) e.city else null
    }

    @Synchronized fun putCity(slug: String, city: LaListeCity, now: Long) {
        val m = LinkedHashMap(load().cities.filterValues { now - it.at < CITY_TTL_MS })
        m.remove(slug)
        m[slug] = Entry(now, city)
        while (m.size > MAX_CITIES) m.remove(m.minByOrNull { it.value.at }!!.key)
        save(Snapshot(m))
    }

    companion object {
        const val CITY_TTL_MS = 30L * 24 * 3600_000L
        const val MAX_CITIES = 100
    }
}

/** What a lookup did: the award (null for none), and a short reason for the log line (no name, no position). */
class LaListeResult(val award: LaListeAward?, val outcome: String, val requests: Int)

/**
 * La Liste awards (SPEC, Restaurant guide awards). A place takes the nearest city of the shipped table within 40 km; one GET of that city's page gives
 * every restaurant pin of the city (name, score, crowns, page, position), parsed once and kept 30 days per city, so the cost is one
 * request per city a month, not one per place. A place outside every city sends nothing. 429 and 503 start a 10 minute pause with
 * no request. Never throws except [CancellationException].
 */
class LaListeClient(
    private val http: GuideHttp = OkHttpFuelHttp(client = httpClient(), maxBytes = MAX_PAGE_BYTES),
    private val store: LaListeStore = LaListeStore(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeoutMs: Long = 12_000,
    private val table: List<LaListeCityRef> = LaListe.cities,
) {
    private val lock = Mutex()
    @Volatile private var pauseUntil = 0L

    suspend fun lookup(names: List<String>, lat: Double, lng: Double): LaListeResult = lock.withLock {
        try {
            run(names, lat, lng)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LaListeResult(null, "failed: ${e.javaClass.simpleName}", 0)
        }
    }

    private suspend fun run(names: List<String>, lat: Double, lng: Double): LaListeResult {
        if (!lat.isFinite() || !lng.isFinite() || names.none { it.isNotBlank() }) return LaListeResult(null, "no name", 0)
        val city = LaListe.cityFor(lat, lng, table) ?: return LaListeResult(null, "no city", 0)
        val now = clock()
        store.city(city.slug, now)?.let { return finish(it, names, lat, lng, 0, "cached") }
        if (now < pauseUntil) return LaListeResult(null, "paused", 0)
        val url = LaListe.cityUrl(city.slug) ?: return LaListeResult(null, "no city", 0)
        val reply = withTimeoutOrNull(timeoutMs) {
            http.execute(GuideHttpRequest(url, mapOf(
                "User-Agent" to VelaConfig.USER_AGENT, "Accept-Language" to "en", "Accept" to "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8",
            )))
        } ?: return LaListeResult(null, "failed: network", 1)
        if (reply.status == 429 || reply.status == 503) {
            pauseUntil = now + PAUSE_MS
            return LaListeResult(null, "failed: ${reply.status}", 1)
        }
        if (reply.status != 200) return LaListeResult(null, "failed: ${reply.status}", 1)
        val parsed = reply.body?.let { LaListe.parseCity(it) } ?: return LaListeResult(null, "failed: reply", 1)
        store.putCity(city.slug, parsed, now)
        return finish(parsed, names, lat, lng, 1, "fetched")
    }

    private fun finish(city: LaListeCity, names: List<String>, lat: Double, lng: Double, requests: Int, how: String): LaListeResult {
        val pin = LaListe.pick(names, lat, lng, city.pins)
        return if (pin != null) LaListeResult(LaListe.award(pin, city.year), "match ($how)", requests)
        else LaListeResult(null, "no match ($how, ${city.pins.size} pins)", requests)
    }

    companion object {
        const val PAUSE_MS = 10 * 60_000L
        /** The biggest city page measured is 755 KB decoded (Tokyo, 2026-12-05). */
        const val MAX_PAGE_BYTES = 2L * 1024 * 1024

        /** A city page is a few hundred KB: more time than the small JSON calls get. OkHttp asks for gzip and decodes it itself. */
        fun httpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(11, TimeUnit.SECONDS).retryOnConnectionFailure(false)
            .build()
    }
}
