package app.vela.offline

import android.util.Log
import app.vela.core.data.LowDataMode
import app.vela.core.data.LowRamMode
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.EventListener
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * MapLibre cancels outstanding tiles at each whole zoom and can ask for the same tile again.
 * Share one download on [inner] across requests. When the last request is canceled, let a
 * bounded number of downloads finish and hold their answers for one more request.
 */
object TileKeeper : Interceptor {
    private const val TAG = "VelaTiles"
    private const val HOLD_MS = 60_000L
    private val HOLD_BYTES get() = if (LowRamMode.enabled) 2L shl 20 else 8L shl 20

    private val TILE = Regex("""/(\d+)/\d+/\d+\.(?:pbf|png|jpg|webp)$""")

    /** The client the downloads run on. Set before the first request. */
    @Volatile var inner: OkHttpClient? = null

    private class Kept(val code: Int, val message: String, val headers: Headers, val type: MediaType?, val bytes: ByteArray) {
        private val at = System.currentTimeMillis()
        fun fresh(now: Long) = now - at in 0L until HOLD_MS
    }

    private class Job(val call: Call) {
        val url = call.request().url.toString()
        val fromNs = System.nanoTime()
        val waiting = HashSet<CountDownLatch>()
        var delivered = false
        var kept: Kept? = null
        var error: IOException? = null
    }

    private val lock = Any()
    private val jobs = HashMap<String, Job>()
    private val strays = LinkedHashSet<Job>()
    private val held = LinkedHashMap<String, Kept>()
    private var heldBytes = 0L
    private val latches = ConcurrentHashMap<Call, CountDownLatch>()

    private val enabled get() = app.vela.ui.AppTune.on("tileKeeper", true)

    /** Wakes the waiting request when MapLibre cancels it. For the client this is installed in. */
    val events = object : EventListener() {
        override fun canceled(call: Call) { latches.remove(call)?.countDown() }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val client = inner
        if (client == null || req.method != "GET" || !TILE.containsMatchIn(req.url.encodedPath) ||
            req.header("If-None-Match") != null || req.header("If-Modified-Since") != null || req.header("Range") != null
        ) return chain.proceed(req)
        if (!enabled) return try {
            chain.proceed(req)
        } catch (e: IOException) {
            throw if (chain.call().isCanceled()) e else failure(e)
        }
        return reply(req, download(client, req, chain.call()))
    }

    private fun download(client: OkHttpClient, req: Request, owner: Call): Kept {
        val latch = CountDownLatch(1)
        latches[owner] = latch
        try {
            if (owner.isCanceled()) throw IOException("Canceled")
            val url = req.url.toString()
            val job = synchronized(lock) {
                readHeld(url, consume = true)?.let { return it }
                jobs[url]?.waitFor(latch) ?: start(client.newCall(req), latch)
            }
            return job.await(latch, owner = owner) ?: throw IOException("Canceled")
        } finally {
            latches.remove(owner)
        }
    }

    /** MapLibre retries timeouts and lost connections but treats a plain [IOException] as final. */
    private fun failure(e: IOException): IOException =
        (if (e is InterruptedIOException) InterruptedIOException(e.message) else SocketException(e.message)).apply { initCause(e) }

    /** The tile at [url] if it is on its way or held, waiting for it at most [ms]; null otherwise.
     *  For Vela's own readers, which then need no second download of a tile the map is fetching. */
    internal fun peek(url: String, ms: Long, now: Long? = null): ByteArray? {
        if (!enabled) return null
        val latch = CountDownLatch(1)
        val job = synchronized(lock) {
            readHeld(url, consume = false, now = now)?.let { return if (it.code == 200) it.bytes else null }
            (jobs[url] ?: return null).waitFor(latch)
        }
        return job.await(latch, ms)?.takeIf { it.code == 200 }?.bytes
    }

    private fun Job.waitFor(latch: CountDownLatch) = apply { waiting += latch; strays -= this }

    private fun Job.await(latch: CountDownLatch, ms: Long? = null, owner: Call? = null): Kept? {
        try {
            if (ms == null) latch.await() else latch.await(ms, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            synchronized(lock) { leave(this, latch) }
            throw InterruptedIOException("Interrupted").apply { initCause(e) }
        }
        return synchronized(lock) {
            val tile = kept?.takeUnless { owner?.isCanceled() == true }
            if (tile != null && owner != null) delivered = true
            leave(this, latch)
            if (owner != null) error?.let { throw failure(it) }
            tile
        }
    }

    private fun start(call: Call, latch: CountDownLatch): Job {
        // A rejected enqueue can call onFailure synchronously.
        val job = Job(call).waitFor(latch)
        jobs[job.url] = job
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = finish(job, null, e)
            override fun onResponse(call: Call, response: Response) {
                val kept = try {
                    response.use { r ->
                        val body = r.body
                        Kept(r.code, r.message, r.headers, body?.contentType(), body?.bytes() ?: ByteArray(0))
                    }
                } catch (e: IOException) {
                    return finish(job, null, e)
                }
                finish(job, kept, null)
            }
        })
        return job
    }

    private fun finish(job: Job, kept: Kept?, error: IOException?) = synchronized(lock) {
        if (jobs[job.url] !== job) return@synchronized
        jobs.remove(job.url)
        job.kept = kept
        job.error = error
        strays -= job
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            // Both the path and an exception message can reveal the tile address.
            val url = job.call.request().url
            val z = TILE.find(url.encodedPath)?.groupValues?.get(1)
            val result = kept?.let { "${it.code}, ${it.bytes.size / 1024} KB" } ?: error?.javaClass?.simpleName
            Log.d(TAG, "z$z ${url.host} $result in ${(System.nanoTime() - job.fromNs) / 1_000_000} ms, ${job.waiting.size} waiting; ${jobs.size} under way, ${strays.size} kept")
        }
        if (job.waiting.isEmpty() && kept != null) hold(job.url, kept)
        job.waiting.forEach { it.countDown() }
    }

    /** A traffic reader can peek at a tile while the map is away. Only delivery to MapLibre consumes it. */
    private fun leave(job: Job, latch: CountDownLatch) {
        job.waiting -= latch
        if (job.waiting.isNotEmpty() || job.delivered || job.error != null) return
        job.kept?.let { return hold(job.url, it) }
        strays += job
        val limit = if (!enabled) 0 else if (LowDataMode.enabled) 3 else 10
        while (strays.size > limit) {
            val old = strays.first()
            strays -= old
            if (jobs[old.url] === old) jobs.remove(old.url)
            old.call.cancel()
        }
    }

    private fun hold(url: String, kept: Kept) {
        if (!enabled || kept.code != 200 || kept.bytes.size > HOLD_BYTES / 4) return
        held.remove(url)?.let { heldBytes -= it.bytes.size }
        held[url] = kept
        heldBytes += kept.bytes.size
        val now = System.currentTimeMillis()
        val it = held.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (heldBytes <= HOLD_BYTES && e.value.fresh(now)) break
            heldBytes -= e.value.bytes.size
            it.remove()
        }
    }

    private fun readHeld(url: String, consume: Boolean, now: Long? = null): Kept? {
        val tile = held[url] ?: return null
        val fresh = tile.fresh(now ?: System.currentTimeMillis())
        if (consume || !fresh) {
            held.remove(url)
            heldBytes -= tile.bytes.size
        }
        return tile.takeIf { fresh }
    }

    /** Lets go of what is held (memory is short, or a test starts over). */
    fun clear() = synchronized(lock) { held.clear(); heldBytes = 0 }

    private fun reply(req: Request, k: Kept): Response = Response.Builder()
        .request(req).protocol(Protocol.HTTP_1_1).code(k.code).message(k.message).headers(k.headers)
        .body(k.bytes.toResponseBody(k.type))
        .build()
}
