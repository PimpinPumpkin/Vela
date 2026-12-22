package app.vela.core.airport

import app.vela.core.config.CalibrationStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.min

/** [body] is null when the reply was not a 2xx or was larger than the transport's cap. */
class AirportHttpReply(val status: Int, val body: String?)

/** The network seam: tests pass a fake. A null reply means the call failed at the socket. */
fun interface AirportHttp {
    suspend fun get(url: String): AirportHttpReply?

    /** GET with constant extra headers. The default ignores [headers], so an existing fake keeps working. */
    suspend fun get(url: String, headers: Map<String, String>): AirportHttpReply? = get(url)

    /** POST [body] as [contentType] with constant extra headers; null when the transport cannot POST. */
    suspend fun post(url: String, body: String, contentType: String, headers: Map<String, String>): AirportHttpReply? = null
}

/** OkHttp transport: no cookies; cancelling the coroutine cancels the call; a body over [maxBytes] is dropped. */
class OkHttpAirportHttp(
    private val client: OkHttpClient = defaultClient(),
    private val maxBytes: Long = 512L * 1024,
) : AirportHttp {
    override suspend fun get(url: String): AirportHttpReply? = execute(url, emptyMap()) { it.get() }

    override suspend fun get(url: String, headers: Map<String, String>): AirportHttpReply? =
        execute(url, headers) { it.get() }

    override suspend fun post(url: String, body: String, contentType: String, headers: Map<String, String>): AirportHttpReply? =
        execute(url, headers) { it.post(body.toRequestBody(contentType.toMediaType())) }

    private suspend fun execute(url: String, headers: Map<String, String>, method: (Request.Builder) -> Request.Builder): AirportHttpReply? = suspendCancellableCoroutine { cont ->
        val req = try {
            val b = Request.Builder().url(url).header("User-Agent", CalibrationStore.latest.userAgent).header("Accept", "application/json, text/html;q=0.9, */*;q=0.5")
                .header("Accept-Language", "en-US,en;q=0.9")
            headers.forEach { (k, v) -> b.header(k, v) }
            method(b).build()
        } catch (e: IllegalArgumentException) {
            cont.resume(null)
            return@suspendCancellableCoroutine
        }
        val call = client.newCall(req)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resume(null) }
            override fun onResponse(call: Call, response: Response) {
                val reply = try {
                    response.use { r ->
                        val src = r.body?.source()
                        val text = if (src == null || !r.isSuccessful) null else {
                            src.request(maxBytes + 1)
                            if (src.buffer.size > maxBytes) null else src.readUtf8()
                        }
                        AirportHttpReply(r.code, text)
                    }
                } catch (e: IOException) {
                    null
                }
                if (cont.isActive) cont.resume(reply)
            }
        })
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(1500, TimeUnit.MILLISECONDS).readTimeout(2500, TimeUnit.MILLISECONDS)
            .callTimeout(3500, TimeUnit.MILLISECONDS).retryOnConnectionFailure(false).build()
    }
}

/**
 * Timeout and backoff around an [AirportHttp]. A 403, 429 or 503 from a host starts a backoff of [backoffBaseMs]
 * for that host, doubling up to an hour while it keeps failing; during it [get] answers null without touching the
 * network. [get] never throws except [CancellationException].
 */
class AirportFetcher(
    private val http: AirportHttp = OkHttpAirportHttp(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeoutMs: Long = 3000,
    private val backoffBaseMs: Long = 5 * 60_000L,
) {
    private class Backoff(var until: Long = 0L, var runs: Int = 0)
    private val backoffs = HashMap<String, Backoff>()

    private fun host(url: String): String = url.substringAfter("://").substringBefore('/').lowercase()

    /** True while [url]'s host is in backoff. */
    @Synchronized fun backingOff(url: String): Boolean = (backoffs[host(url)]?.until ?: 0L) > clock()

    suspend fun get(url: String): String? = request(url) { http.get(url) }

    /** GET with constant extra [headers]; same timeout and per-host backoff as [get]. */
    suspend fun get(url: String, headers: Map<String, String>): String? = request(url) { http.get(url, headers) }

    /** POST [body] as [contentType] with constant extra [headers]; same timeout and per-host backoff as [get]. */
    suspend fun post(url: String, body: String, contentType: String, headers: Map<String, String> = emptyMap()): String? =
        request(url) { http.post(url, body, contentType, headers) }

    private suspend fun request(url: String, call: suspend () -> AirportHttpReply?): String? {
        if (backingOff(url)) return null
        val reply = try {
            withTimeoutOrNull(timeoutMs) { call() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
        val h = host(url)
        synchronized(this) {
            val b = backoffs.getOrPut(h) { Backoff() }
            if (reply.status == 403 || reply.status == 429 || reply.status == 503) {
                b.until = clock() + min(backoffBaseMs shl min(b.runs, 4), 60 * 60_000L)
                b.runs++
            } else if (reply.status in 200..299) {
                b.runs = 0
            }
        }
        return reply.body
    }
}
