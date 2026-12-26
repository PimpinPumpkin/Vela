package app.vela.core.guide

import app.vela.core.VelaConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale

/**
 * The award cache: the guide's search settings (re-read after [CONFIG_TTL_MS]) and one answer per place, award or none, for
 * [PLACE_TTL_MS]. A failure is never stored. With a [file] it survives restarts (written whole on each change, at most [MAX_PLACES]).
 */
class GaultMillauStore(private val file: File? = null) {
    @Serializable
    internal data class PlaceEntry(val at: Long, val award: GaultMillauAward? = null)

    @Serializable
    internal data class Snapshot(
        val config: GmConfig? = null,
        val configAt: Long = 0L,
        val places: Map<String, PlaceEntry> = emptyMap(),
    )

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

    @Synchronized fun config(now: Long): GmConfig? = load().let { s -> s.config?.takeIf { now - s.configAt < CONFIG_TTL_MS } }

    /** The settings whatever their age: their country list still gates which places may ask. */
    @Synchronized fun anyConfig(): GmConfig? = load().config

    @Synchronized fun putConfig(c: GmConfig?, now: Long) { save(load().copy(config = c, configAt = if (c == null) 0L else now)) }

    /** A stored answer; [award] is null when the guide has no score for the place. */
    class Stored(val award: GaultMillauAward?)

    /** The stored answer, or null when there is none or it expired. */
    @Synchronized fun place(id: String, now: Long): Stored? {
        val e = load().places[id] ?: return null
        return if (now - e.at < PLACE_TTL_MS) Stored(e.award) else null
    }

    @Synchronized fun putPlace(id: String, award: GaultMillauAward?, now: Long) {
        val s = load()
        val m = LinkedHashMap(s.places.filterValues { now - it.at < PLACE_TTL_MS })
        m.remove(id)
        m[id] = PlaceEntry(now, award)
        while (m.size > MAX_PLACES) m.remove(m.minByOrNull { it.value.at }!!.key)
        save(s.copy(places = m))
    }

    companion object {
        const val CONFIG_TTL_MS = 7L * 24 * 3600_000L
        const val PLACE_TTL_MS = 30L * 24 * 3600_000L
        const val MAX_PLACES = 400
    }
}

/** What a lookup did: the award (null for none), and a short reason for the log line (no name, no position). */
class GmResult(val award: GaultMillauAward?, val outcome: String, val requests: Int)

/**
 * Gault&Millau awards (SPEC, Restaurant guide awards). The search-only key the guide's own search page embeds is read from that page, kept with the
 * country list for 7 days and re-read once on a 401 or 403; it is never part of the app. One geo search per place (300 m, nearest
 * first) and the answer, award or none, is kept 30 days per place. A place outside the covered countries sends nothing. 429 and
 * 503 start a 10 minute pause with no request. Never throws except [CancellationException].
 */
class GaultMillauClient(
    private val http: GuideHttp = OkHttpFuelHttp(),
    private val store: GaultMillauStore = GaultMillauStore(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeoutMs: Long = 4000,
) {
    private val lock = Mutex()
    @Volatile private var pauseUntil = 0L

    /** Whether [countryIso] has a guide index: the stored country list, or the built-in one before the page was ever read. */
    fun covers(countryIso: String?): Boolean {
        val cc = countryIso?.lowercase(Locale.ROOT) ?: return false
        return store.anyConfig()?.countries?.containsKey(cc) ?: (cc in GaultMillau.DEFAULT_COUNTRIES)
    }

    suspend fun lookup(placeId: String, names: List<String>, lat: Double, lng: Double, countryIso: String?): GmResult = lock.withLock {
        try {
            run(placeId, names, lat, lng, countryIso)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            GmResult(null, "failed: ${e.javaClass.simpleName}", 0)
        }
    }

    private suspend fun run(placeId: String, names: List<String>, lat: Double, lng: Double, countryIso: String?): GmResult {
        if (!lat.isFinite() || !lng.isFinite() || names.none { it.isNotBlank() }) return GmResult(null, "no name", 0)
        val now = clock()
        store.place(placeId, now)?.let { return GmResult(it.award, "cached", 0) }
        if (!covers(countryIso)) return GmResult(null, "not covered", 0)
        val cc = countryIso!!.lowercase(Locale.ROOT)
        if (now < pauseUntil) return GmResult(null, "paused", 0)
        var requests = 0
        var config = store.config(now)
        if (config == null) {
            requests++
            config = fetchConfig(now) ?: return GmResult(null, "failed: search page", requests)
            if (!config.countries.containsKey(cc)) return GmResult(null, "not covered", requests)
        }
        requests++
        var reply = search(config, cc, lat, lng)
        if (reply != null && (reply.status == 401 || reply.status == 403)) {
            requests++
            config = fetchConfig(now) ?: return GmResult(null, "failed: key refresh", requests)
            requests++
            reply = search(config, cc, lat, lng)
        }
        if (reply == null) return GmResult(null, "failed: network", requests)
        if (reply.status == 429 || reply.status == 503) {
            pauseUntil = now + PAUSE_MS
            return GmResult(null, "failed: ${reply.status}", requests)
        }
        if (reply.status != 200) return GmResult(null, "failed: ${reply.status}", requests)
        val hits = reply.body?.let { GaultMillau.parseHits(it) } ?: return GmResult(null, "failed: reply", requests)
        val hit = GaultMillau.pick(names, lat, lng, hits)
        val award = hit?.let { GaultMillau.award(it, config.countries[cc]) }
        store.putPlace(placeId, award, now)
        val outcome = when {
            award != null -> "match"
            hit != null -> "unrated"
            else -> "no match (${hits.size} near)"
        }
        return GmResult(award, outcome, requests)
    }

    private suspend fun call(req: GuideHttpRequest): GuideHttpReply? = withTimeoutOrNull(timeoutMs) { http.execute(req) }

    private suspend fun fetchConfig(now: Long): GmConfig? {
        val r = call(GuideHttpRequest(GaultMillau.SEARCH_PAGE_URL, mapOf(
            "User-Agent" to VelaConfig.USER_AGENT, "Accept-Language" to "en-US,en;q=0.9", "Accept" to "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8",
        )))
        if (r != null && (r.status == 429 || r.status == 503)) pauseUntil = now + PAUSE_MS
        val c = r?.takeIf { it.status == 200 }?.body?.let { GaultMillau.parseConfig(it) } ?: return null
        store.putConfig(c, now)
        return c
    }

    private suspend fun search(c: GmConfig, cc: String, lat: Double, lng: Double): GuideHttpReply? {
        if (!GaultMillau.isGuideHost(c.host)) return null
        return call(GuideHttpRequest(
            "${c.host}/indexes/${GaultMillau.indexFor(cc)}/search",
            mapOf(
                "User-Agent" to VelaConfig.USER_AGENT, "Accept" to "application/json", "Authorization" to "Bearer ${c.key}",
                "Origin" to "https://www.gaultmillau.com", "Referer" to GaultMillau.SEARCH_PAGE_URL,
            ),
            GaultMillau.searchBody(lat, lng),
        ))
    }

    companion object {
        const val PAUSE_MS = 10 * 60_000L
    }
}
