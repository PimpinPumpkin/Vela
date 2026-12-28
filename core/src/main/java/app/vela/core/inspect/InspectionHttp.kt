package app.vela.core.inspect

import app.vela.core.config.CalibrationStore
import app.vela.core.data.OpenServiceDials
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** The readers' network seam: the body of a 2xx reply (capped), null for a clean 404, [InspectionFetchException] for anything else. */
fun interface InspectionHttp {
    suspend fun get(url: String): String?
}

/** A file as it stands on the server, for the one authority that publishes its list as a spreadsheet. */
interface InspectionBytes {
    suspend fun bytes(url: String, maxBytes: Long): ByteArray?
}

/** A form or JSON POST, for the few search sites that have no GET query. Same body rules as [InspectionHttp.get]. */
interface InspectionForm {

    suspend fun post(url: String, body: String, contentType: String): String?

    /** A POST whose reply may be larger than the usual cap (a whole facility list, about 5 MB of JSON, 0.8 MB on the wire). */
    suspend fun postLarge(url: String, body: String, contentType: String, maxBytes: Long): String? = post(url, body, contentType)

    /** A POST with extra request headers (a Power Pages portal takes its anti-forgery token as a header) and the larger reply cap. A transport that cannot add headers sends none. */
    suspend fun postWith(url: String, body: String, contentType: String, headers: Map<String, String>, maxBytes: Long): String? = postLarge(url, body, contentType, maxBytes)

    /** A GET with extra request headers (e.g. Referer for session-scoped detail views). */
    suspend fun getWith(url: String, headers: Map<String, String>): String? = null

    /** The value of the cookie [name] this transport holds for [url] (a site that sends its anti-forgery token as a cookie wants it back as a header); null when it has none or keeps no cookies. */
    suspend fun cookie(url: String, name: String): String? = null
}

/**
 * The text of [bytes] in the charset the reply declared (the header's, else a meta tag in the first 2 KB), UTF-8 when none or an
 * unknown name: Shift-JIS, EUC-KR, GBK and the windows code pages read as a browser shows them.
 */
internal fun decodeBody(bytes: ByteArray, headerCharset: Charset?): String {
    val cs = headerCharset ?: run {
        val head = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1)
        val name = Regex("charset" + "\\s*=\\s*[\"']?([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE).find(head)?.groupValues?.get(1)
        name?.let { runCatching { Charset.forName(it) }.getOrNull() }
    } ?: Charsets.UTF_8
    return String(bytes, cs)
}

/** A host that answered 403 or 429 is left alone for [BACKOFF_MS]. */
class HostBackoff(private val clock: () -> Long = System::currentTimeMillis) {
    private val until = HashMap<String, Long>()

    @Synchronized fun blocked(host: String): Boolean = (until[host] ?: 0L) > clock()

    @Synchronized fun refused(host: String) { until[host] = clock() + BACKOFF_MS }

    companion object { const val BACKOFF_MS = 6L * 3600 * 1000 }
}

/** OkHttp transport for the authorities' web pages: the browser name of the remote settings (one vendor's sites answer 403 to any other), 6 s per call, body capped at [maxBytes] (read as a stream, never beyond) and decoded by its declared charset. `openDataUrls` in the remote settings can move or stop an address (SPEC 11, Community services). */
class OkInspectionHttp(
    private val client: OkHttpClient = defaultClient(),
    private val maxBytes: Long = MAX_BYTES,
    private val backoff: HostBackoff = HostBackoff(),
) : InspectionHttp, InspectionForm, InspectionLargeGet, InspectionBytes {
    // Latin-1 maps every byte to one character and back, so the file comes through unchanged.
    override suspend fun bytes(url: String, maxBytes: Long): ByteArray? = send(url, null, null, maxBytes, raw = true)?.toByteArray(Charsets.ISO_8859_1)

    override suspend fun get(url: String): String? = send(url, null, null)

    override suspend fun getWith(url: String, headers: Map<String, String>): String? = send(url, null, null, extra = headers)

    override suspend fun getLarge(url: String, maxBytes: Long): String? = send(url, null, null, maxBytes)

    override suspend fun post(url: String, body: String, contentType: String): String? = send(url, body, contentType)

    override suspend fun postLarge(url: String, body: String, contentType: String, maxBytes: Long): String? = send(url, body, contentType, maxBytes)

    override suspend fun postWith(url: String, body: String, contentType: String, headers: Map<String, String>, maxBytes: Long): String? = send(url, body, contentType, maxBytes, headers)

    override suspend fun cookie(url: String, name: String): String? = try {
        client.cookieJar.loadForRequest(url.toHttpUrl()).firstOrNull { it.name == name }?.value
    } catch (e: IllegalArgumentException) {
        null
    }

    private suspend fun send(url: String, postBody: String?, contentType: String?, cap: Long = maxBytes, extra: Map<String, String> = emptyMap(), raw: Boolean = false): String? {
        val at = OpenServiceDials.openDataUrl(url) ?: throw InspectionFetchException("stopped by the remote settings")
        val host = at.substringAfter("://").substringBefore('/').lowercase()
        if (backoff.blocked(host)) throw InspectionFetchException("backoff $host")
        val req = try {
            Request.Builder().url(at).header("User-Agent", CalibrationStore.latest.userAgent).header("Accept", "text/html,application/json;q=0.9,*/*;q=0.5")
                .header("Accept-Language", "en-US,en;q=0.9")
                .apply { for ((k, v) in extra) header(k, v) }
                .apply { if (postBody != null) post(postBody.toRequestBody((contentType ?: "application/x-www-form-urlencoded").toMediaTypeOrNull())) }
                .build()
        } catch (e: IllegalArgumentException) {
            throw InspectionFetchException("bad url")
        }
        val outcome = suspendCancellableCoroutine<Any> { cont ->
            val call = (if (cap > maxBytes) client.newBuilder().readTimeout(15, TimeUnit.SECONDS).callTimeout(25, TimeUnit.SECONDS).build() else client).newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resume(InspectionFetchException("io")) }
                override fun onResponse(call: Call, response: Response) {
                    val r: Any = try {
                        response.use { resp ->
                            when {
                                resp.code == 403 || resp.code == 429 -> { backoff.refused(host); InspectionFetchException("http ${resp.code}") }
                                resp.code == 404 -> NOT_FOUND
                                !resp.isSuccessful -> InspectionFetchException("http ${resp.code}")
                                else -> {
                                    val body = resp.body ?: return@use InspectionFetchException("no body")
                                    val src = body.source()
                                    src.request(cap)
                                    decodeBody(src.readByteArray(minOf(src.buffer.size, cap)), if (raw) Charsets.ISO_8859_1 else body.contentType()?.charset())
                                }
                            }
                        }
                    } catch (e: IOException) {
                        InspectionFetchException("io")
                    }
                    if (cont.isActive) cont.resume(r)
                }
            })
        }
        return when (outcome) {
            is String -> outcome
            is InspectionFetchException -> throw outcome
            else -> null
        }
    }

    companion object {
        const val MAX_BYTES = 600_000L
        private val NOT_FOUND = Any()
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).callTimeout(6, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).followRedirects(true).cookieJar(SessionCookies()).build()
    }
}

/** Session cookies kept in memory, per host, for the inspection sites that ask a visitor to accept a disclaimer once (Hedgehog portals). Nothing is written to disk. */
class SessionCookies : okhttp3.CookieJar {
    private val jar = HashMap<String, MutableList<okhttp3.Cookie>>()

    @Synchronized override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<okhttp3.Cookie>) {
        val list = jar.getOrPut(url.host) { ArrayList() }
        for (c in cookies) { list.removeAll { it.name == c.name }; list.add(c) }
    }

    @Synchronized override fun loadForRequest(url: okhttp3.HttpUrl): List<okhttp3.Cookie> {
        val now = System.currentTimeMillis()
        val list = jar[url.host] ?: return emptyList()
        list.removeAll { it.expiresAt < now }
        return list.filter { it.matches(url) }
    }
}
