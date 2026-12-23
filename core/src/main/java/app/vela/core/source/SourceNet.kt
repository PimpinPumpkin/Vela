package app.vela.core.source

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.nio.charset.Charset
import kotlin.coroutines.resume

/** What came back for one address. [Offline] = this phone reached nobody, which says nothing about the source. */
sealed interface SourceAnswer {
    class Page(val status: Int, val host: String, val body: String) : SourceAnswer
    object Offline : SourceAnswer
    object Failed : SourceAnswer
}

/** What goes along with an address; with a [json] body it is a POST. The reply is read as UTF-8 unless the source has another [charset] (Jalan). */
class SourceCall(val headers: Map<String, String>, val json: String? = null, val charset: String? = null)

/** The network seam: tests pass a fake, the app passes [OkHttpSourceHttp]. */
fun interface SourceHttp {
    suspend fun get(url: String, call: SourceCall): SourceAnswer
}

/** Why a reader stopped. REFUSED = block, sign-in or human check; BROKEN = no answer, or one that no longer has the source's shape. */
enum class SourceTrouble { REFUSED, BROKEN, OFFLINE, ENOUGH }

class SourceStop(val why: SourceTrouble) : Exception(why.name)

/** One reader's way to the network for one place: a few requests, a time limit each, and no refusal ever handed on as data. */
class SourceNet(private val http: SourceHttp, val rules: SourceRules, private val shared: SourceRules, val language: String, private val userAgent: String, val links: List<String> = emptyList()) {
    private var left = MAX_REQUESTS

    /** Requests sent so far. */
    val used: Int get() = MAX_REQUESTS - left.coerceAtLeast(0)

    /** The trouble met by an [extra] request, after which the reader went on with what it had. */
    var trouble: SourceTrouble? = null

    /** The body behind [url], which must carry [mark]; null only for "no such place" (404) when it [mayMiss]. @throws SourceStop for anything else. */
    suspend fun page(url: String, mark: String, mayMiss: Boolean = false, json: String? = null): String? {
        if (left-- <= 0) throw SourceStop(SourceTrouble.ENOUGH)
        val headers = mapOf("User-Agent" to rules.text("agent").ifEmpty { userAgent }, "Accept-Language" to "en-US,en;q=0.9", "Accept" to "text/html,application/json;q=0.9,*/*;q=0.8") +
            rules.text("referer").let { if (it.isEmpty()) emptyMap<String, String>() else mapOf("Referer" to it) }
        val a = withTimeoutOrNull(rules.number("timeoutMs", shared.number("timeoutMs", 4_000L))) { http.get(url, SourceCall(headers, json, rules.text("charset").ifEmpty { null })) } ?: throw SourceStop(SourceTrouble.BROKEN)
        val page = a as? SourceAnswer.Page ?: throw SourceStop(if (a == SourceAnswer.Offline) SourceTrouble.OFFLINE else SourceTrouble.BROKEN)
        if (page.host.isNotEmpty() && page.host !in rules.list("hosts")) throw SourceStop(SourceTrouble.REFUSED) // sent on to a sign-in or check page
        if (page.status in REFUSALS) throw SourceStop(SourceTrouble.REFUSED)
        if (mayMiss && (page.status == 404 || page.status == 410)) return null
        if (page.status in 200..299 && has(page.body, mark)) return page.body
        throw SourceStop(if (shared.list("walls").any { page.body.contains(it, ignoreCase = true) }) SourceTrouble.REFUSED else SourceTrouble.BROKEN)
    }

    /** A request the answer can do without: its trouble is noted for the source's health and gives null. */
    suspend fun <T> extra(block: suspend () -> T?): T? = try {
        block()
    } catch (e: SourceStop) {
        if (e.why != SourceTrouble.ENOUGH) trouble = e.why
        null
    }

    private fun has(body: String, mark: String): Boolean =
        if (mark.startsWith("^")) body.trimStart().startsWith(mark.drop(1)) else mark.isNotEmpty() && body.contains(mark)

    companion object {
        const val MAX_REQUESTS = 3
        private val REFUSALS = setOf(401, 402, 403, 407, 429, 432, 451, 503)
    }
}

/** OkHttp transport without cookies: cancelling the coroutine cancels the call, a page over [maxBytes] is a failure. */
class OkHttpSourceHttp(client: OkHttpClient, private val maxBytes: Long = 4L * 1024 * 1024) : SourceHttp {
    private val client = client.newBuilder().cookieJar(CookieJar.NO_COOKIES).build()

    override suspend fun get(url: String, call: SourceCall): SourceAnswer = suspendCancellableCoroutine { cont ->
        val b = Request.Builder().url(url)
        call.headers.forEach { (k, v) -> b.header(k, v) }
        call.json?.let { b.post(it.toRequestBody("application/json".toMediaType())) }
        val charset = call.charset?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
        val request = client.newCall(b.build())
        cont.invokeOnCancellation { request.cancel() }
        request.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                val offline = e is UnknownHostException || e is ConnectException || e is NoRouteToHostException
                if (cont.isActive) cont.resume(if (offline) SourceAnswer.Offline else SourceAnswer.Failed)
            }

            override fun onResponse(call: Call, response: Response) {
                val a = try {
                    response.use { r ->
                        val src = r.body?.source()
                        src?.request(maxBytes + 1)
                        if (src == null || src.buffer.size > maxBytes) SourceAnswer.Failed
                        else SourceAnswer.Page(r.code, r.request.url.host, src.readString(charset))
                    }
                } catch (e: IOException) { SourceAnswer.Failed }
                if (cont.isActive) cont.resume(a)
            }
        })
    }
}
