package app.vela.web

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

/**
 * Ads and other companies' trackers on Google's pages, which nothing here needs: they get an empty
 * answer, so the hidden pages load less and the phone calls fewer third parties (a tracker blocker on
 * /e/OS counted googlesyndication every minute of use, issue #751). google.com, gstatic.com and
 * googleusercontent.com pass.
 *
 * Google's own page pings (gen_204, log204, `/log?`, play.google.com/log, csi.gstatic.com, domain
 * reliability) are not in here: [telemetryUrl] names them, and Settings > Privacy "Block Google's page
 * telemetry" ([GoogleTelemetry]) answers them on the phone ([WebProxy.intercept]). A browser always
 * sends them, and a page that cannot logs errors that look like a blocker to Google.
 */
internal object BlockedHosts {
    private val HOSTS = listOf(
        "doubleclick.net", "googleadservices.com", "googlesyndication.com",
        "google-analytics.com", "googletagmanager.com", "adservice.google",
    )

    fun blocked(req: WebResourceRequest): Boolean {
        val url = req.url ?: return false
        // A page navigation is never a beacon or an ad: the scrape's own pages always pass.
        if (req.isForMainFrame) return false
        return blockedUrl(url.host.orEmpty())
    }

    /** Pure core of [blocked], so the rules are unit-tested without Android's Uri. */
    internal fun blockedUrl(host: String): Boolean =
        HOSTS.any { host == it || host.endsWith(".$it") || host.contains(it) }

    /** Google's own page telemetry, which flows unless the user blocks it ([GoogleTelemetry]). */
    internal fun telemetryUrl(host: String, path: String, hasQuery: Boolean): Boolean {
        val google = host == "google.com" || host.endsWith(".google.com")
        if (host == "csi.gstatic.com") return true
        if (google && host.startsWith("ogads-pa.")) return true
        if (!google) return false
        if (host == "play.google.com" && path.startsWith("/log")) return true
        if (path.endsWith("/gen_204") || path.contains("/log204") || path.contains("/domainreliability/")) return true
        // The logging call is `.../log?...`: it needs its query. A page path that merely ends in
        // /log (a place named "log") is a page, not a beacon.
        return hasQuery && path.endsWith("/log")
    }

    /** The empty answer a blocked or locally answered request gets: a 200 with CORS headers for the
     *  page's origin, so its script accepts it and the console logs no CORS error. 200, not 204: an
     *  intercepted 204 reached the page without these headers on a 4a (WebView 153). */
    fun empty(req: WebResourceRequest?): WebResourceResponse {
        val h = req?.requestHeaders.orEmpty()
        fun header(name: String) = h.entries.firstOrNull { it.key.equals(name, true) }?.value
        val headers = mapOf(
            "Access-Control-Allow-Origin" to (header("Origin") ?: "https://www.google.com"),
            "Access-Control-Allow-Credentials" to "true",
            "Access-Control-Allow-Methods" to "GET, POST, OPTIONS",
            "Access-Control-Allow-Headers" to (header("Access-Control-Request-Headers") ?: "*"),
        )
        return WebResourceResponse("text/plain", "utf-8", 200, "OK", headers, ByteArrayInputStream(ByteArray(0)))
    }
}
