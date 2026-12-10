package app.vela.core.data

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.net.URLEncoder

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
}
