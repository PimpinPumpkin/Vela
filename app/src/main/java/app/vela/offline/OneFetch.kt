package app.vela.offline

import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * One download for a basemap tile that is asked for twice at once. Two sources over the same tiles, or the car's map beside the
 * phone's, ask for the same address at the same moment, and MapLibre merges only the requests of one source: a dense z14 tile is
 * some hundred KB, fetched twice. The second asker waits for the first one's answer and gets a copy of it. Only a full answer
 * (200) is handed on: after an error, a "not modified" or [waitMs] the second asks for itself.
 */
internal class OneFetch(private val waitMs: Long = WAIT_MS) : Interceptor {
    private val flying = ConcurrentHashMap<String, CompletableFuture<Pair<Response, ByteArray>?>>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val url = req.url.toString()
        if (!TILE.containsMatchIn(url)) return chain.proceed(req)
        val mine = CompletableFuture<Pair<Response, ByteArray>?>()
        val other = flying.putIfAbsent(url, mine)
        if (other != null) {
            val got = runCatching { other.get(waitMs, TimeUnit.MILLISECONDS) }.getOrNull()
            if (got != null && !chain.call().isCanceled()) {
                return got.first.newBuilder().request(req).body(got.second.toResponseBody(got.first.body?.contentType())).build()
            }
            return chain.proceed(req)
        }
        try {
            val r = chain.proceed(req)
            if (r.code == 200) runCatching { r.peekBody(MAX_TILE) }.getOrNull()?.let { mine.complete(r to it.bytes()) }
            return r
        } finally {
            mine.complete(null) // nothing to hand on, unless done above
            flying.remove(url, mine)
        }
    }

    private companion object {
        val TILE = Regex("""^https://tiles\.openfreemap\.org/(?:backup_)?planet/[^/]+/\d+/\d+/\d+\.pbf""")
        const val WAIT_MS = 6_000L
        const val MAX_TILE = 16L * 1024 * 1024
    }
}
