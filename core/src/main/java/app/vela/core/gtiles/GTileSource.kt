package app.vela.core.gtiles

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.data.LowDataMode
import app.vela.core.data.NoGoogle
import app.vela.core.data.google.BrowserHeaders.browserHeaders
import app.vela.core.data.google.BrowserHeaders.browserXhrHeaders
import app.vela.core.data.google.GoogleRefusal
import app.vela.core.net.GoogleUsage
import app.vela.core.net.NoSession
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Asks Google for vector tiles, keeps them, and hands them out (SPEC 3.9). One request brings many tiles; a tile on the phone is not asked for again for
 * 30 days. The request carries no cookie ([NoSession]), key or account: Google sees the address, the squares and the language.
 *
 * [mayAsk] is false under "Use Vela without Google", under Low data, with the dial `googleTiles` at 0 and while the [gate] is closed. Kept tiles are still
 * handed out then, except under "Use Vela without Google", where the callers draw none. Everything here blocks: one worker at a time.
 */
class GTileSource(
    http: OkHttpClient,
    private val dir: File,
    private val calibration: () -> Calibration = { CalibrationStore.latest },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val store = GTileStore(dir, now = now)
    private val gate = GTileGate()
    // The shared client (its hook counts the request and hands it to the browser's network stack), with a deadline for a reply of up to a few megabytes.
    private val client = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).callTimeout(20, TimeUnit.SECONDS).build()
    /** Asked for and not in the answer: not asked again while the app runs. */
    private val void = ConcurrentHashMap.newKeySet<Pair<String, GTileKey>>()
    @Volatile private var askedAt = 0L
    private val streets = MutableStateFlow(0)
    /** Counts up when street tiles came: their crosswalks may be new ([GCrossings]). */
    val streetsCame: StateFlow<Int> = streets

    init {
        val (format, closed) = runCatching { File(dir, STATE).readText().split(' ').map { it.trim().toLong() } }.getOrNull()?.takeIf { it.size == 2 } ?: listOf(0L, 0L)
        GTileRequest.restore(format.toInt())
        gate.closedUntil = closed.coerceAtMost(now() + 6 * GTileGate.HOUR)
        GTileRequest.onLearned = { gate.reopen(); save() }
    }

    fun has(lang: String, k: GTileKey) = store.has(lang, k)

    fun tile(lang: String, k: GTileKey): ByteArray? = store.get(lang, k)

    /** Whether asking for [k] could bring something new. */
    fun lacks(lang: String, k: GTileKey) = !store.has(lang, k) && (lang to k) !in void

    /** When asking is open again after a failure or a refusal, in ms from now; 0 when it is open. */
    fun wait(): Long = (gate.closedUntil - now()).coerceAtLeast(0L)

    /** [moving]: the map follows a car, where at most one request goes out in [DRIVE_GAP_MS], whatever the speed. */
    fun mayAsk(moving: Boolean = false): Boolean =
        !NoGoogle.enabled && !LowDataMode.enabled && calibration().tune("googleTiles", 1.0) >= 0.5 &&
            gate.open(now()) && !(moving && now() - askedAt < DRIVE_GAP_MS)

    /** A kept tile that cannot be read: dropped, and asked for again later, but not for ever. */
    fun unreadable(lang: String, k: GTileKey) { store.remove(lang, k); gate.failed(now()); save() }

    /** One request for those of [keys] that are not on the phone, the first [GTileRequest.MAX_TILES] of them. True when tiles came. */
    @Synchronized fun fetch(keys: List<GTileKey>, lang: String, country: String): Boolean {
        val missing = keys.distinct().filter { lacks(lang, it) }.take(calibration().tune("googleTilesPerAsk", GTileRequest.MAX_TILES.toDouble()).toInt().coerceIn(1, GTileRequest.MAX_TILES))
        if (missing.isEmpty() || !mayAsk()) return false
        GTileRequest.restore(calibration().tune("googleTileFormat", GTileRequest.BUILT_IN.toDouble()).toInt())
        askedAt = now()
        var got = ask(missing, lang, country)
        // The number died while the app was running: the Maps page names today's, as at every start.
        if (got == RETIRED) got = if (learnFromPage()) ask(missing, lang, country) else RETIRED
        when (got) {
            RETIRED -> gate.retired(now())
            REFUSED -> gate.refused(now())
            0 -> gate.failed(now())
            else -> gate.answered()
        }
        save()
        return got > 0
    }

    /** The number of tiles that came, or [RETIRED] or [REFUSED]. */
    private fun ask(keys: List<GTileKey>, lang: String, country: String): Int {
        val cal = calibration()
        val req = Request.Builder().url(GTileRequest.url(keys, lang, country, template = cal.mapTilesUrl))
            .browserXhrHeaders(cal.userAgent, cal.secChUa, "https://www.google.com/maps/")
        val body = call(req) { code, url -> if (code == 410) return RETIRED else if (code == 403 || GoogleRefusal.refused(code, url)) return REFUSED } ?: return 0
        val parts = GTileDecoder.split(body)
        // Too long to read, or nothing in it: fewer tiles make a shorter reply.
        if (parts.isEmpty()) return if (keys.size > SURE_TILES) ask(keys.take(SURE_TILES), lang, country) else 0
        for (p in parts) { store.put(lang, p.key, p.payload); void.remove(lang to p.key) }
        if (parts.any { it.key.z >= GCrossings.TILES }) streets.update { it + 1 }
        val came = parts.mapTo(HashSet()) { it.key }
        for (k in keys) if (k !in came) void += lang to k
        return parts.size
    }

    private fun learnFromPage(): Boolean {
        val cal = calibration()
        val page = call(Request.Builder().url(cal.sessionWarmUrl).browserHeaders(cal.userAgent, cal.secChUa), kind = "session") { code, url ->
            if (GoogleRefusal.refused(code, url)) return false
        } ?: return false
        return GTileRequest.learn(String(page, Charsets.UTF_8))
    }

    /** The body of a good reply, or null. One over [MAX_BODY] reads as an empty one. [other] sees the code and the address that answered first. */
    private inline fun call(req: Request.Builder, kind: String = USAGE, other: (Int, okhttp3.HttpUrl) -> Unit): ByteArray? {
        val built = req.tag(NoSession::class.java, NoSession).tag(GoogleUsage.Kind::class.java, GoogleUsage.Kind(kind)).build()
        val r = try { client.newCall(built).execute() } catch (e: IOException) { return null }
        r.use {
            other(it.code, it.request.url)
            if (!it.isSuccessful) return null
            val src = it.body?.source() ?: return null
            return try { if (src.request(MAX_BODY + 1)) ByteArray(0) else src.readByteArray() } catch (e: IOException) { null }
        }
    }

    private fun save() { runCatching { dir.mkdirs(); File(dir, STATE).writeText("${GTileRequest.format} ${gate.closedUntil}") } }

    companion object {
        /** What these requests are counted as (Settings > Privacy). */
        const val USAGE = "map detail"
        const val DRIVE_GAP_MS = 20_000L
        internal const val STATE = "state"
        /** 40 tiles in the middle of a large city are 6 MB. */
        private const val MAX_BODY = 24_000_000L
        private const val SURE_TILES = 20
        private const val RETIRED = -410
        private const val REFUSED = -429
    }
}
