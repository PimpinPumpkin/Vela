package app.vela.core.net

import app.vela.core.config.CalibrationStore
import java.io.File
import java.security.MessageDigest
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Keeps the lists of Vela's data files (the `*-manifest.json` and `cells-*.json` of a release) on
 * the phone between launches. GitHub serves them uncompressed at 100 to 300 KB each and its
 * redirect to a signed address defeats an ordinary HTTP cache, so a launch downloaded about
 * 700 KB of them, unchanged. A copy younger than `manifestFreshMin` (60 minutes) answers by
 * itself; an older one is asked about by its ETag, and a 304 costs no body. With no network an
 * older copy does not answer: the stores tell an unreachable list from an empty one.
 *
 * Outermost on the shared client, so an answer from here is no proof of a network ([NetHealth]).
 */
object ManifestCache : Interceptor {
    /** Set by the app at start, before anything fetches. Null keeps nothing. */
    @Volatile var dir: File? = null
    internal var clock: () -> Long = System::currentTimeMillis

    const val FRESH_MIN = 60.0
    /** A list longer than this is not kept. */
    private const val MAX_BYTES = 2_000_000L
    private val JSON = "application/json".toMediaType()

    internal fun applies(url: HttpUrl): Boolean {
        val file = url.encodedPath.substringAfterLast('/')
        return "/releases/download/" in url.encodedPath && file.endsWith(".json") && ("manifest" in file || file.startsWith("cells-"))
    }

    private class Kept(val etag: String, val atMs: Long, val body: String)

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val file = dir?.takeIf { req.method == "GET" && req.header("Range") == null && applies(req.url) }
            ?.let { File(it, name(req.url)) } ?: return chain.proceed(req)
        val kept = read(file)
        val freshMs = (CalibrationStore.latest.tune("manifestFreshMin", FRESH_MIN).coerceIn(0.0, 1440.0) * 60_000).toLong()
        // A clock set back leaves the copy in the future: asked about, not trusted.
        if (kept != null && clock() - kept.atMs in 0 until freshMs) return answer(chain, kept)
        val resp = chain.proceed(if (kept == null) req else req.newBuilder().header("If-None-Match", kept.etag).build())
        if (resp.code == 304 && kept != null) {
            resp.close()
            write(file, kept.etag, kept.body)
            return answer(chain, kept)
        }
        val etag = resp.header("ETag")
        if (resp.code == 200 && etag != null) runCatching {
            val body = resp.peekBody(MAX_BYTES + 1)
            if (body.contentLength() <= MAX_BYTES) write(file, etag, body.string())
        }
        return resp
    }

    private fun answer(chain: Interceptor.Chain, kept: Kept): Response = Response.Builder()
        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        .header("ETag", kept.etag)
        .body(kept.body.toResponseBody(JSON))
        .build()

    /** The ETag, the time it was last confirmed, then the list as it came. */
    private fun read(file: File): Kept? = runCatching {
        if (!file.exists()) return null
        val s = file.readText()
        val a = s.indexOf('\n'); val b = s.indexOf('\n', a + 1)
        Kept(s.substring(0, a), s.substring(a + 1, b).toLong(), s.substring(b + 1))
    }.getOrNull()

    @Synchronized
    private fun write(file: File, etag: String, body: String) {
        runCatching {
            file.parentFile?.mkdirs()
            app.vela.core.util.AtomicFiles.writeText(file, "$etag\n${clock()}\n$body")
        }
    }

    private fun name(url: HttpUrl): String =
        MessageDigest.getInstance("SHA-1").digest(url.toString().toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
}
