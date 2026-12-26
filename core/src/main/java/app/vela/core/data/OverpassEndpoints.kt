package app.vela.core.data

import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared endpoint list + failover runner for every keyless **Overpass** (OpenStreetMap query API) fetch in
 * Vela: ALPR/Flock cameras ([OverpassAlprCameras]), traffic controls ([OverpassTrafficSignals]) and the
 * offline OSM POI/address index ([OverpassPois]).
 *
 * A single hardcoded endpoint was a real reliability hole. The main instance `overpass-api.de` regularly
 * returns HTTP 504 "dispatcher" errors when it's under load (observed 2026-07-13 - the exact failure behind
 * a "Flock cameras never show" report: the fetch failed and the layer silently stayed empty). [run] tries
 * each endpoint in turn and uses the FIRST that answers 2xx, so one overloaded mirror no longer takes a
 * whole feature down; the caller only sees a failure when EVERY endpoint is unreachable.
 *
 * The remote settings can replace the mirrors (`overpassMirrors`) and switch Overpass off
 * (`overpassOff`). When every mirror refuses (HTTP 429 or 5xx), no request is made for
 * `overpassCooldownSec` (SPEC 11, Community services).
 *
 * The street paint asks through [first], which does not wait for a silent server.
 */
object OverpassEndpoints {
    /** Overpass mirrors are community infrastructure and their policies want a contactable client,
     *  so this is the honest identifier, never the scrape's browser UA. Single-sourced from
     *  [app.vela.core.VelaConfig.VELA_UA] — the old local copy said "0.1" long after the app
     *  shipped 0.4, which is exactly the drift a contact string must not have. */
    private val USER_AGENT: String get() = app.vela.core.VelaConfig.VELA_UA

    /** Primary first, then community mirrors. Order is preference; each is tried until one answers 2xx.
     *  All speak the same Overpass QL, so the query string is endpoint-agnostic. The compiled list;
     *  a bundle's `overpassMirrors` replaces it. */
    val ENDPOINTS = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
    )

    /** Seconds without a request after every mirror refused. Dial `overpassCooldownSec`. */
    const val COOLDOWN_SEC = 60

    /** A monotonic clock in ms. A test passes its own. */
    @Volatile internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    /** No request before this time on [clock]. */
    @Volatile private var quietUntil = Long.MIN_VALUE

    /** Ends a cooldown at once. For tests. */
    internal fun resetCooldown() { quietUntil = Long.MIN_VALUE }

    /**
     * Run [query] against each endpoint in order and hand the FIRST successful (2xx) response body to
     * [onBody], returning its result. A non-2xx status, a network error, a timeout or an exception thrown
     * while parsing one endpoint's body all fall through to the NEXT endpoint. Returns null only when every
     * endpoint failed - callers treat that as "fetch failed" (distinct from a successful-but-empty parse, so
     * a transient outage is never cached as an authoritative "nothing here").
     *
     * Also null, with no request made, while `overpassOff` is set and during a cooldown. A cooldown
     * starts when every mirror answered 429 or 5xx: the servers are refusing, and asking again on
     * the next pan only adds to their load. A network error or a timeout on any mirror is the
     * phone's connection, not a refusal, and starts none.
     *
     * [onBody] must fully consume the body before it returns; it runs inside the response's `use` block.
     */
    fun <T> run(http: OkHttpClient, query: String, onBody: (ResponseBody) -> T): T? {
        if (OpenServiceDials.overpassOff()) return null
        if (clock() < quietUntil) return null
        val endpoints = OpenServiceDials.overpassMirrors()
        var refused = 0
        for (ep in endpoints) {
            val url = "$ep?data=" + URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
            try {
                http.newCall(req).execute().use { resp ->
                    val body = resp.body
                    if (resp.isSuccessful && body != null) return onBody(body)
                    if (resp.code == 429 || resp.code >= 500) refused++
                    // non-2xx or no body: fall through to the next endpoint
                }
            } catch (e: Exception) {
                // network / timeout / parse error on this endpoint - try the next one
            }
        }
        if (endpoints.isNotEmpty() && refused == endpoints.size) {
            val ms = OpenServiceDials.overpassCooldownMs()
            if (ms > 0) quietUntil = clock() + ms
        }
        return null
    }

    // ---- the street paint's way to ask --------------------------------------------------------

    private const val FAILED_MS = 90_000L
    private const val MAX_HOLD_MS = 10 * 60_000L
    /** Mirrors that failed lately: asked last until then. */
    private val failedUntil = ConcurrentHashMap<String, Long>()
    /** Until when a mirror asked to be left alone (Retry-After). */
    private val holdUntil = ConcurrentHashMap<String, Long>()
    @Volatile private var lastGood: String? = null
    @Volatile private var note: File? = null

    /** The last mirror that answered is written to [file], so the first request after an app start does not begin with a dead one. */
    fun rememberIn(file: File) {
        if (note != null) return
        note = file
        if (lastGood == null) lastGood = runCatching { file.readText().trim() }.getOrNull()
    }

    /** The mirrors for the next [first]: the last that answered, then the others in their order, the ones that failed lately at the end,
     *  without those that asked for a pause. */
    internal fun askable(nowMs: Long = System.currentTimeMillis()): List<String> {
        val all = OpenServiceDials.overpassMirrors()
        return all.sortedBy { ep -> if ((failedUntil[ep] ?: 0L) > nowMs) 2 else if (ep == lastGood) 0 else 1 }.filter { (holdUntil[it] ?: 0L) <= nowMs }
    }

    /** The pause a refusal asks for (`Retry-After` in seconds) is kept, up to [MAX_HOLD_MS]; a 429 that names none means 10 s. */
    private fun noteRefusal(ep: String, code: Int, retryAfter: String?) {
        markFailed(ep)
        val s = retryAfter?.trim()?.toLongOrNull() ?: if (code == 429) 10L else return
        holdUntil[ep] = System.currentTimeMillis() + s.coerceIn(0L, MAX_HOLD_MS / 1000) * 1000
    }

    internal fun markFailed(ep: String) {
        failedUntil[ep] = System.currentTimeMillis() + FAILED_MS
        if (lastGood == ep) lastGood = null
    }

    private fun markGood(ep: String) {
        failedUntil.remove(ep)
        if (lastGood == ep) return
        lastGood = ep
        note?.let { runCatching { it.writeText(ep) } }
    }

    /** For tests. */
    internal fun clearHealth() { failedUntil.clear(); holdUntil.clear(); lastGood = null }

    /**
     * The first good answer to [query] and the mirror that gave it. The next mirror is asked at once when one fails, and also when none
     * has begun to answer for [silentMs]; the ones still open are then canceled, and only a real failure counts against a mirror.
     * `overpassOff` and the cooldown of [run] hold here too, and every mirror refusing starts that cooldown. [http] must have a call timeout.
     */
    internal fun <T : Any> first(http: OkHttpClient, query: String, silentMs: Long, skip: String? = null, onBody: (ResponseBody) -> T): Pair<String, T>? {
        if (OpenServiceDials.overpassOff() || clock() < quietUntil) return null
        val left = askable().filter { it != skip }.iterator()
        val answers = LinkedBlockingQueue<Pair<String, T?>>()
        val calls = ArrayList<Call>()
        val answering = AtomicInteger()
        val refused = AtomicInteger()
        val over = AtomicBoolean()
        fun ask(ep: String) {
            val call = http.newCall(
                Request.Builder().url(ep).post(FormBody.Builder().add("data", query).build()).header("User-Agent", USER_AGENT).build(),
            )
            calls += call
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!over.get()) markFailed(ep)
                    answers.add(ep to null)
                }
                override fun onResponse(call: Call, response: Response) {
                    answering.incrementAndGet()
                    var got: T? = null
                    try {
                        response.use { r ->
                            val body = r.body?.takeIf { r.isSuccessful && "html" !in r.header("Content-Type").orEmpty() }
                            if (body != null) got = onBody(body)
                            else { if (r.code == 429 || r.code >= 500) refused.incrementAndGet(); noteRefusal(ep, r.code, r.header("Retry-After")) }
                        }
                    } catch (e: Exception) {
                        if (!over.get()) markFailed(ep)
                    }
                    answering.decrementAndGet()
                    answers.add(ep to got)
                }
            })
        }
        var pending = 0
        var next = true
        try {
            while (true) {
                if (next && left.hasNext()) { ask(left.next()); pending++ }
                if (pending == 0) {
                    if (skip == null && calls.isNotEmpty() && refused.get() == OpenServiceDials.overpassMirrors().size) quietUntil = clock() + OpenServiceDials.overpassCooldownMs()
                    return null
                }
                val a = answers.poll(silentMs, TimeUnit.MILLISECONDS)
                next = a != null || answering.get() == 0
                if (a == null) continue
                pending--
                val got = a.second ?: continue
                markGood(a.first)
                return a.first to got
            }
        } finally {
            over.set(true)
            calls.forEach { it.cancel() }
        }
    }
}
