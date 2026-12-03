package app.vela.core.net

import okhttp3.Interceptor
import java.io.IOException

/**
 * Where Google-host requests are sent from. `:core` builds the one shared OkHttpClient (CoreModule)
 * and cannot see Cronet, which lives in `:app`; the app installs [interceptor] at startup and this
 * hook hands it ONLY requests to google.com hosts, plus the TLS 1.3-only community routers on
 * Android 9 and older ([carries]). Everything else (Nominatim, Photon, Transitous, tiles, images)
 * stays on OkHttp, where its honest Vela user agent belongs.
 *
 * Why: OkHttp's TLS handshake and HTTP/2 settings say "OkHttp" whatever the user agent claims
 * (SPEC 3.6, measured); Chrome's own network stack says Chrome. Null [interceptor], or a transport
 * that throws an IOException before answering, means plain OkHttp, so a Cronet failure degrades to
 * the old behavior instead of failing the request.
 */
/** Request tag (2026-09-23): send this Google request with the WebView's Google session, not the
 *  app's. The app's session is new every launch and Google gives new sessions a limited view (5
 *  reviews, and popular times missing on busy places like a big-box store); the WebView's has aged.
 *  The Cronet transport honors it; without Cronet the request keeps the app's session. */
object AgedSession

object GoogleTransport {
    @Volatile var interceptor: Interceptor? = null

    /**
     * The community routers that accept TLS 1.3 only (OpenStreetMap Germany's OSRM and Valhalla:
     * `openssl s_client -tls1_2` gets a handshake_failure, probed 2026-10-09 and again 2026-12-02).
     * The platform TLS stack of Android 9 and older has no TLS 1.3, so on those phones every OkHttp
     * request to them fails and the app is left with Google-only routes (no lane lists). Cronet
     * brings its own TLS 1.3. The requests keep their honest Vela user agent; the transport adds
     * nothing to them.
     */
    private val tls13OnlyHosts = setOf("routing.openstreetmap.de", "valhalla1.openstreetmap.de")

    /** Android 9 (API 28) and older cannot speak TLS 1.3 through the platform stack. Android 10+
     *  never takes this path: its community requests stay on OkHttp exactly as before. */
    @Volatile var platformLacksTls13: Boolean = android.os.Build.VERSION.SDK_INT <= 28

    /** The hosts the transport carries. */
    fun carries(host: String): Boolean =
        GoogleUsage.isGoogle(host) || (platformLacksTls13 && host.lowercase() in tls13OnlyHosts)

    /**
     * Chrome's image-load headers on a Google image host (photos on googleusercontent.com, ggpht.com,
     * gstatic.com), for the image loader's requests (2026-09-25). Coil used a default OkHttp client
     * of its own: every place photo went out as `okhttp/4.12.0` with no browser headers at all, the
     * most frequent Google request a place sheet makes. Installed ahead of [hook], so the request
     * carries the headers before the transport sends it.
     */
    val imageHeaders = Interceptor { chain ->
        val r = chain.request()
        val h = r.url.host.lowercase()
        val image = h.endsWith("googleusercontent.com") || h.endsWith("ggpht.com") || h.endsWith("gstatic.com") ||
            h == "streetviewpixels-pa.googleapis.com" // the Street View preview on the map
        if (!image || r.header("Sec-Fetch-Dest") != null) return@Interceptor chain.proceed(r)
        val cal = app.vela.core.config.CalibrationStore.latest
        chain.proceed(
            with(app.vela.core.data.google.BrowserHeaders) {
                r.newBuilder().browserHeaders(
                    ua = cal.userAgent,
                    secChUa = cal.secChUa,
                    referer = "https://www.google.com/",
                    accept = "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8",
                    fetchDest = "image",
                    fetchMode = "no-cors",
                    fetchSite = "cross-site",
                    networkHints = false,
                )
            }.tag(GoogleUsage.Kind::class.java, GoogleUsage.Kind("images")).build(),
        )
    }

    val hook = Interceptor { chain ->
        val t = interceptor
        val request = chain.request()
        if (GoogleUsage.isGoogle(request.url.host)) {
            GoogleUsage.record(
                request.tag(GoogleUsage.Kind::class.java)?.name
                    ?: GoogleUsage.kindOf(request.url.host, request.url.encodedPath, request.url.encodedQuery),
                url = if (GoogleUsage.trace != null) request.url.toString() else null,
            )
        }
        if (t == null || !carries(request.url.host)) return@Interceptor chain.proceed(request)
        try {
            t.intercept(chain)
        } catch (e: IOException) {
            if (chain.call().isCanceled()) throw e
            chain.proceed(request) // the transport failed before answering: OkHttp carries this one
        }
    }
}
