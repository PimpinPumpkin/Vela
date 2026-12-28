package app.vela.core.guide

import kotlinx.coroutines.suspendCancellableCoroutine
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

class GuideHttpRequest(val url: String, val headers: Map<String, String>, val jsonBody: String? = null)

/** [body] is null when the reply was not a 2xx or was too big to read. */
class GuideHttpReply(val status: Int, val body: String?)

/** The network seam of the restaurant guides: tests pass a fake. A null reply means the call failed at the socket. No cookies are kept. */
fun interface GuideHttp {
    suspend fun execute(req: GuideHttpRequest): GuideHttpReply?
}

/** OkHttp transport: cancelling the coroutine cancels the call; a body over [maxBytes] is dropped (status kept). */
class OkHttpFuelHttp(
    private val client: OkHttpClient = defaultClient(),
    private val maxBytes: Long = 1L * 1024 * 1024,
) : GuideHttp {
    override suspend fun execute(req: GuideHttpRequest): GuideHttpReply? = suspendCancellableCoroutine { cont ->
        val b = Request.Builder().url(req.url)
        req.headers.forEach { (k, v) -> b.header(k, v) }
        req.jsonBody?.let { b.post(it.toRequestBody("application/json".toMediaType())) }
        val call = client.newCall(b.build())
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
                        GuideHttpReply(r.code, text)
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
