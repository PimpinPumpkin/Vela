package app.vela.core.incident

import app.vela.core.VelaConfig
import app.vela.core.config.CalibrationStore
import app.vela.core.net.GoogleUsage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

/**
 * Asks the road incident feeds that cover a map view and keeps each reply for the feed's cache time,
 * so a pan reads the kept replies. One request per address at a time. An address that failed is left
 * alone for [RETRY_MS], so one slow server does not hold up the signs of the others on every pan. The feeds are asked with Vela's own name ([VelaConfig.VELA_UA]).
 */
class IncidentFetch(
    http: OkHttpClient,
    private val now: () -> Long = System::currentTimeMillis,
    /** The remote settings' addresses by feed id (SPEC 11). */
    private val moved: () -> Map<String, List<String>> = { CalibrationStore.latest.roadIncidentFeeds },
    /** "Use Vela without Google" is on: a feed kept on a Google host is left out. */
    private val googleOff: () -> Boolean = { false },
    /** The body of a reply, null on any failure. A test passes a fake. */
    private val get: suspend (String) -> String? = { url -> withContext(Dispatchers.IO) { read(http, url) } },
) {
    private class Kept(val atMs: Long, val list: List<RoadIncident>)

    private val kept = ConcurrentHashMap<String, Kept>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val registryLock = Mutex()
    @Volatile private var wzdxRegistry: Map<String, String> = emptyMap()
    @Volatile private var wzdxRegistryAt = 0L
    @Volatile private var jarticBatch = ""
    @Volatile private var jarticBatchAt = 0L

    /** The incidents of every feed that covers [view], inside it, one per spot; null when a feed covers it and none answered. */
    suspend fun inView(view: IncidentBox): List<RoadIncident>? = coroutineScope {
        val feeds = IncidentFeeds.covering(view, moved()).filterNot { f -> googleOff() && f.urls.any(::onGoogle) }
        val asked = feeds.map { f -> async { feed(f, view) } }.toMutableList()
        if (Jartic.japanBox.intersects(view) && moved()[JARTIC_ID]?.isEmpty() != true) asked += async { jartic(view) }
        val got = asked.awaitAll()
        prune()
        if (got.isNotEmpty() && got.all { it == null }) null
        else IncidentMath.dedupe(got.filterNotNull().flatten().sortedBy { it.kind.rank })
    }

    private suspend fun feed(feed: IncidentFeeds.Feed, view: IncidentBox): List<RoadIncident>? {
        val urls = if (feed.format == IncidentFeeds.Format.WZDX_REGISTRY) resolveRegistryUrls(feed) else feed.urlsFor(view)
        if (urls == null) return null
        val replies = urls.map { url -> kept(url, feed.ttlMs) { body -> parse(feed, url, body) } }
        if (replies.isNotEmpty() && replies.all { it == null }) return null
        return replies.filterNotNull().flatten().filter { view.has(it.lat, it.lng) }
    }

    /** Resolves a USDOT WZDx registry feed name to its current public URL (unless remote settings gave a direct https URL). */
    private suspend fun resolveRegistryUrls(feed: IncidentFeeds.Feed): List<String>? {
        val direct = feed.urls.filter { it.startsWith("https://") }
        if (direct.isNotEmpty()) return direct.mapNotNull { app.vela.core.data.OpenServiceDials.openDataUrl(it) }
        val table = wzdxRegistryTable() ?: return null
        return feed.urls.mapNotNull { name -> table[name.lowercase()]?.let { app.vela.core.data.OpenServiceDials.openDataUrl(it) } }
    }

    private suspend fun wzdxRegistryTable(): Map<String, String>? {
        if (wzdxRegistry.isNotEmpty() && now() - wzdxRegistryAt < UsdotWzdxRegistry.TTL_MS) return wzdxRegistry
        return registryLock.withLock {
            if (wzdxRegistry.isNotEmpty() && now() - wzdxRegistryAt < UsdotWzdxRegistry.TTL_MS) return@withLock wzdxRegistry
            val regUrl = UsdotWzdxRegistry.registryUrl() ?: return@withLock emptyMap()
            val text = load(regUrl) ?: return@withLock null
            val parsed = withContext(Dispatchers.Default) { UsdotWzdxRegistry.parse(text) }
            // A reply with no usable row waits like a failed one, not asked again on every pan.
            if (parsed.isEmpty()) { failedAt[regUrl] = now(); return@withLock null }
            wzdxRegistry = parsed
            wzdxRegistryAt = now()
            parsed
        }
    }

    /** Japan's two steps: the current batch, then the files of the areas in [view]. */
    private suspend fun jartic(view: IncidentBox): List<RoadIncident>? {
        if (jarticBatch.isEmpty() || now() - jarticBatchAt > Jartic.ttlMs) {
            val next = Jartic.pointerUrl?.let { body(it) }?.let { Jartic.parseBatch(it) }
            if (next != null) { jarticBatch = next; jarticBatchAt = now() }
        }
        val batch = jarticBatch.ifEmpty { return null }
        // An area with no events has no file, so a failed file is not told apart from an empty one.
        return Jartic.areasFor(view).flatMap { area ->
            Jartic.areaUrl(batch, area)?.let { url -> kept(url, Jartic.ttlMs) { IncidentParsers.jartic(it, JARTIC_ID, null) } }.orEmpty()
        }.filter { view.has(it.lat, it.lng) }
    }

    private suspend fun kept(url: String, ttlMs: Long, parse: (String) -> List<RoadIncident>): List<RoadIncident>? {
        fun fresh() = kept[url]?.takeIf { now() - it.atMs < ttlMs }?.list
        fresh()?.let { return it }
        return locks.getOrPut(url) { Mutex() }.withLock {
            fresh() ?: load(url)?.let { text ->
                withContext(Dispatchers.Default) { parse(text) }.also { kept[url] = Kept(now(), it) }
            }
        }
    }

    private suspend fun load(url: String): String? {
        failedAt[url]?.let { if (now() - it < RETRY_MS) return null }
        return body(url).also { if (it == null) failedAt[url] = now() else failedAt.remove(url) }
    }

    private suspend fun body(url: String): String? = try {
        get(url)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun parse(feed: IncidentFeeds.Feed, url: String, body: String): List<RoadIncident> = when (feed.format) {
        IncidentFeeds.Format.WZDX -> IncidentParsers.wzdx(body, feed.id, null, now())
        // Omaha's file carries every street permit of the city, most with no lane impact (2,238 of 2,552 current on 2026-12-27): only closures of a lane or the road are shown.
        IncidentFeeds.Format.WZDX_REGISTRY -> IncidentParsers.wzdx(body, feed.id, null, now()).filter { it.kind != IncidentKind.CONSTRUCTION }
        IncidentFeeds.Format.OPEN511 -> IncidentParsers.open511(body, feed.id, null)
        IncidentFeeds.Format.CASTLE -> IncidentParsers.castleRock(url.substringAfterLast('/'), body, feed.id, null)
        IncidentFeeds.Format.DIGITRAFFIC -> IncidentParsers.digitraffic(body, null, now())
        IncidentFeeds.Format.TFL -> IncidentParsers.tfl(body, null)
        IncidentFeeds.Format.NSW -> IncidentParsers.nsw(body, null)
        IncidentFeeds.Format.NZTA -> IncidentParsers.nzta(body, null)
        IncidentFeeds.Format.DATEX -> IncidentParsers.datex(body, feed.id, null, now())
        IncidentFeeds.Format.QUEBEC -> IncidentParsers.quebec(body, feed.id, null, now())
        IncidentFeeds.Format.SA -> IncidentParsers.southAustralia(body, feed.id, null)
        IncidentFeeds.Format.NT -> IncidentParsers.northernTerritory(body, feed.id, null)
        IncidentFeeds.Format.WA -> IncidentParsers.westernAustralia(body, feed.id, null)
        IncidentFeeds.Format.UTIC -> IncidentParsers.utic(body, feed.id, null, now())
        IncidentFeeds.Format.CALGARY -> IncidentParsers.calgary(body, feed.id, null, now())
    }

    /** What the feed says about [incident]: its own text, or for a site that lists points only, the text behind the point. */
    suspend fun detail(incident: RoadIncident): String {
        if (incident.detail.isNotBlank()) return incident.detail.trim()
        return incident.textUrl?.let { body(it) }?.let { plainText(it) }.orEmpty()
    }

    private fun prune() {
        if (kept.size < MAX_KEPT) return
        val old = now() - KEEP_MS
        kept.entries.removeIf { it.value.atMs < old }
    }

    companion object {
        const val JARTIC_ID = "jartic.or.jp"
        private const val MAX_KEPT = 48

        /** Kentucky's work-zone file is on Google's storage. */
        internal fun onGoogle(url: String): Boolean = url.toHttpUrlOrNull()?.let { GoogleUsage.isGoogle(it.host) } == true

        private const val KEEP_MS = 15 * 60_000L
        const val RETRY_MS = 2 * 60_000L
        /** The largest reply read, packed or unpacked. */
        const val MAX_BYTES = 6_000_000L

        /** A small HTML fragment as one line of text: table rows and paragraphs become sentences. */
        internal fun plainText(html: String): String = html
            .replace(Regex("(?is)<(script|style|h4).*?</\\1>|<!--.*?-->"), " ")
            .replace(Regex("(?i)</th>"), ": ")
            .replace(Regex("(?i)</(tr|p|li|div)>|<br\\s*/?>"), " \u00b7 ")
            .replace(Regex("<[^>]*>"), " ")
            .replace("&nbsp;", " ").replace("&#39;", "'").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
            .split('\u00b7').map { it.replace(Regex("\\s+"), " ").replace(" :", ":").trim() }.filter { it.isNotEmpty() }
            .joinToString("\n")

        /** The body of [url] up to [MAX_BYTES]; null for an error, a larger reply or no answer. */
        internal fun read(http: OkHttpClient, url: String): String? {
            val req = Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).build()
            return http.newCall(req).execute().use { r ->
                val src = r.body?.source()
                if (!r.isSuccessful || src == null) return null
                src.request(MAX_BYTES + 1)
                if (src.buffer.size > MAX_BYTES) return null
                val bytes = src.buffer.readByteArray()
                // The Dutch files are gzip themselves, not only sent packed.
                if (bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) unpack(bytes) else bytes.toString(Charsets.UTF_8)
            }
        }

        internal fun unpack(gz: ByteArray, max: Long = MAX_BYTES): String? {
            val out = java.io.ByteArrayOutputStream()
            GZIPInputStream(gz.inputStream()).use { z ->
                val buf = ByteArray(32_768)
                while (true) {
                    val n = z.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > max) return null
                }
            }
            return out.toString("UTF-8")
        }
    }
}
