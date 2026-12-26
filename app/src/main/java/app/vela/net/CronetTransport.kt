package app.vela.net

import android.content.Context
import android.util.Log
import app.vela.ui.AppTune
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.chromium.net.CronetEngine
import org.chromium.net.CronetException
import org.chromium.net.UploadDataProviders
import org.chromium.net.UrlRequest
import org.chromium.net.UrlResponseInfo
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Cronet, Chromium's own network stack, for Vela's Google requests (2026-09-23). OkHttp's TLS
 * handshake and HTTP/2 settings identify OkHttp whatever the user agent claims; Cronet's are
 * Chrome's (SPEC 3.6: the same ClientHello as desktop Chromium, minus the newest signature
 * algorithms until the Cronet build tracks Chrome's release). One lazily built engine, shared by
 * the API transport ([Transport], behind calibration `useCronet`) and the WebView proxy
 * (`app.vela.web.WebProxy`, behind `webProxy`). If the engine cannot be built the requests stay on
 * OkHttp; nothing depends on Cronet being there.
 */
object CronetHolder {
    @Volatile private var engine: CronetEngine? = null
    @Volatile private var failed = false
    private lateinit var appContext: Context

    fun init(context: Context) { appContext = context.applicationContext }

    /** The shared engine, built on first use (off the main thread: callers are network threads). */
    fun engine(): CronetEngine? {
        engine?.let { return it }
        if (failed || !::appContext.isInitialized) return null
        return synchronized(this) {
            engine ?: runCatching {
                val cache = File(appContext.cacheDir, "cronet").apply { mkdirs() }
                org.chromium.net.ExperimentalCronetEngine.Builder(appContext)
                    // Its estimates feed the Downlink / RTT client hints the way Chrome's own do.
                    .enableNetworkQualityEstimator(true)
                    .enableHttp2(true).enableQuic(true).enableBrotli(true)
                    .setStoragePath(cache.absolutePath)
                    .enableHttpCache(CronetEngine.Builder.HTTP_CACHE_DISK, 64L * 1024 * 1024)
                    .build()
            }.onSuccess { Log.i(TAG, "engine ${it.versionString}"); maybeNetLog(it) }
                .onFailure { failed = true; Log.w(TAG, "engine unavailable, staying on OkHttp", it) }
                .getOrNull()
                .also { engine = it }
        }
    }

    /** Debug only (`adb shell setprop debug.vela.tune.netLog 1`, read when the engine is built):
     *  Cronet's own NetLog of the next 90 s into `files/netlog/`, cookies stripped, so the exact
     *  headers Cronet puts on a Google request can be read off the phone. */
    private fun maybeNetLog(e: CronetEngine) {
        if (!app.vela.ui.AppTune.localOn("netLog")) return
        val dir = appContext.getExternalFilesDir("netlog") ?: return
        val f = File(dir, "cronet-${System.currentTimeMillis()}.json")
        runCatching { e.startNetLogToFile(f.absolutePath, false) }.onSuccess {
            Log.i(TAG, "netlog -> ${f.name}")
            Thread { Thread.sleep(90_000); runCatching { e.stopNetLog() }; Log.i(TAG, "netlog stopped") }.apply { isDaemon = true }.start()
        }
    }

    private val hintNoise = java.util.concurrent.ConcurrentHashMap<String, Double>()

    /**
     * Chrome-shaped request details that Cronet does not produce by itself (captured against Chrome
     * 154, 2026-09-25): a navigation at the highest priority (`u=0`); Downlink / RTT come from
     * [netHints]. NOT zstd: Chrome offers `zstd` in Accept-Encoding and this Cronet (143) strips it
     * from a caller's header, so it cannot be sent until the engine itself supports it.
     */
    fun shape(b: org.chromium.net.UrlRequest.Builder, mainFrame: Boolean) {
        if (mainFrame) b.setPriority(org.chromium.net.UrlRequest.Builder.REQUEST_PRIORITY_HIGHEST)
    }

    /** Downlink and RTT for [host] from the estimator, or null while it has no estimate. */
    fun netHints(host: String): Pair<String?, String?> {
        val e = engine ?: return null to null
        val noise = hintNoise.getOrPut(host) { 0.9 + kotlin.random.Random.nextDouble() * 0.2 }
        val kbps = runCatching { e.downstreamThroughputKbps }.getOrDefault(-1)
        val rtt = runCatching { e.httpRttMs }.getOrDefault(-1)
        return (if (kbps > 0) app.vela.core.data.google.BrowserHeaders.downlinkHint(kbps, noise) else null) to
            (if (rtt > 0) app.vela.core.data.google.BrowserHeaders.rttHint(rtt, noise) else null)
    }

    private const val TAG = "VelaCronet"
}

/** The API transport: an OkHttp interceptor that sends the request through Cronet, installed as
 *  `GoogleTransport.interceptor` (google.com hosts, plus the TLS 1.3-only community routers on Android 9 and
 *  older). Cookies stay in OkHttp's jar, redirects
 *  are followed like OkHttp does, Cronet decodes gzip/brotli. Throws IOException before answering
 *  when Cronet is off or broken, which GoogleTransport turns into a plain OkHttp request. */
class CronetTransport(
    private val appCookies: CookieJar,
    /** The WebView's Google session, for requests tagged [app.vela.core.net.AgedSession]. */
    private val agedCookies: CookieJar? = null,
) : Interceptor {
    private val logged = java.util.concurrent.atomic.AtomicInteger()
    /** The community routers get their own log budget, so the Google lines cannot use it up. */
    private val routerLogged = java.util.concurrent.atomic.AtomicInteger()
    private val agedLogged = java.util.concurrent.atomic.AtomicInteger()
    private val executor = Executors.newCachedThreadPool { r -> Thread(r, "cronet-cb").apply { isDaemon = true } }

    override fun intercept(chain: Interceptor.Chain): Response {
        if (!AppTune.on("useCronet", true)) throw IOException("cronet off")
        val engine = CronetHolder.engine() ?: throw IOException("cronet unavailable")
        val req = chain.request()
        val out = ByteArrayOutputStream()
        val done = CountDownLatch(1)
        var info: UrlResponseInfo? = null
        var error: CronetException? = null
        val callback = object : UrlRequest.Callback() {
            override fun onRedirectReceived(request: UrlRequest, i: UrlResponseInfo, newLocationUrl: String) { request.followRedirect() }
            override fun onResponseStarted(request: UrlRequest, i: UrlResponseInfo) { info = i; request.read(ByteBuffer.allocateDirect(64 * 1024)) }
            override fun onReadCompleted(request: UrlRequest, i: UrlResponseInfo, buf: ByteBuffer) {
                buf.flip(); val b = ByteArray(buf.remaining()); buf.get(b); out.write(b); buf.clear(); request.read(buf)
            }
            override fun onSucceeded(request: UrlRequest, i: UrlResponseInfo) { info = i; done.countDown() }
            override fun onFailed(request: UrlRequest, i: UrlResponseInfo?, e: CronetException) { info = i; error = e; done.countDown() }
            override fun onCanceled(request: UrlRequest, i: UrlResponseInfo?) { done.countDown() }
        }
        val b = engine.newUrlRequestBuilder(req.url.toString(), callback, executor).setHttpMethod(req.method)
        val (downlink, rtt) = CronetHolder.netHints(req.url.host)
        req.headers.forEach { (k, v) ->
            val value = when {
                k.equals("Downlink", true) -> downlink ?: v
                k.equals("RTT", true) -> rtt ?: v
                else -> v
            }
            b.addHeader(k, value)
        }
        CronetHolder.shape(b, mainFrame = req.header("Sec-Fetch-Mode") == "navigate")
        val aged = agedCookies != null && req.tag(app.vela.core.net.AgedSession::class.java) != null
        val cookies = if (aged) agedCookies!! else appCookies
        val jar = cookies.loadForRequest(req.url)
        if (jar.isNotEmpty() && req.header("Cookie") == null) b.addHeader("Cookie", jar.joinToString("; ") { "${it.name}=${it.value}" })
        req.body?.let { body ->
            val buf = okio.Buffer(); body.writeTo(buf)
            body.contentType()?.let { if (req.header("Content-Type") == null) b.addHeader("Content-Type", it.toString()) }
            b.setUploadDataProvider(UploadDataProviders.create(buf.readByteArray()), executor)
        }
        val urlReq = b.build()
        val sentAt = System.currentTimeMillis()
        urlReq.start()
        // The OkHttp call's own deadline (12 s on the shared client) still bounds the wait.
        val limitMs = chain.call().timeout().timeoutNanos().takeIf { it > 0 }?.let { it / 1_000_000 } ?: 30_000L
        var waited = 0L
        while (!done.await(250, TimeUnit.MILLISECONDS)) {
            waited += 250
            if (chain.call().isCanceled() || waited >= limitMs) { urlReq.cancel(); throw IOException(if (waited >= limitMs) "cronet timeout" else "canceled") }
        }
        error?.let { throw IOException("cronet: ${it.message}", it) }
        val i = info ?: throw IOException("cronet: no response")
        if (AppTune.localOn("cookieLog")) cookieLog(if (aged) "aged" else "app", req, jar, i.httpStatusCode)
        val headers = okhttp3.Headers.Builder().apply {
            i.allHeadersAsList.forEach { (k, v) -> if (!k.equals("content-encoding", true) && !k.equals("content-length", true)) add(k, v) }
        }.build()
        okhttp3.Cookie.parseAll(req.url, headers).takeIf { it.isNotEmpty() }?.let { set ->
            if (AppTune.localOn("cookieLog")) Log.i("VelaCookies", "  set ${set.size}: " + set.joinToString(" ") { "${it.name}(${it.value.length})" })
            cookies.saveFromResponse(req.url, set)
        }
        if ((if (aged) agedLogged else if (!app.vela.core.net.GoogleUsage.isGoogle(req.url.host)) routerLogged else logged).getAndIncrement() < 5) Log.i("VelaCronet", "over cronet: ${req.url.host}${req.url.encodedPath.take(40)} ${i.negotiatedProtocol} ${i.httpStatusCode}${if (aged) " (aged session)" else ""}")
        val proto = when {
            i.negotiatedProtocol.startsWith("h3") || i.negotiatedProtocol.contains("quic") -> Protocol.QUIC
            i.negotiatedProtocol == "h2" -> Protocol.HTTP_2
            else -> Protocol.HTTP_1_1
        }
        // The request that answered, after redirects, as OkHttp reports it: a reply that landed on
        // Google's sorry page or consent wall says so (`GoogleRefusal`).
        val landed = i.url.takeIf { it != req.url.toString() }?.toHttpUrlOrNull()?.let { req.newBuilder().url(it).build() } ?: req
        // The send and receive times are what an HTTP cache ages a stored reply by (Coil's disk
        // cache reads them as OkHttp's does): left at 0, every photo looked decades old, was never
        // served from disk, and each sheet, reopen and repeated tile fetched it from Google again.
        return Response.Builder().request(landed).protocol(proto).code(i.httpStatusCode).message(i.httpStatusText ?: "")
            .sentRequestAtMillis(sentAt).receivedResponseAtMillis(System.currentTimeMillis())
            .headers(headers)
            .body(out.toByteArray().toResponseBody(headers["Content-Type"]?.toMediaTypeOrNull()))
            .build()
    }

    /** adb only (`setprop debug.vela.tune.cookieLog 1`): the Cookie header a Google request carried,
     *  by count and bytes, each cookie's name and value length, and the reply's status; then the
     *  cookies the reply set, by name and value length. Never a value. */
    private fun cookieLog(which: String, req: okhttp3.Request, jar: List<okhttp3.Cookie>, status: Int) {
        val now = System.currentTimeMillis()
        val bytes = jar.sumOf { it.name.length + it.value.length + 1 } + 2 * (jar.size - 1).coerceAtLeast(0)
        Log.i("VelaCookies", "$which ${req.url.host}${req.url.encodedPath.take(32)} $status: ${jar.size} cookies, $bytes bytes, " +
            "${jar.count { it.expiresAt < now }} expired; " + jar.joinToString(" ") { "${it.name}(${it.value.length})" })
    }
}
