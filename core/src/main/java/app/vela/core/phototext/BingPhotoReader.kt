package app.vela.core.phototext

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.toByteString

/**
 * Has Bing read and translate one picture ([BingPhoto]), with no account and no key in the app. The results page's session
 * key is kept in memory for [SESSION_MS], so the next picture takes two requests instead of three. Cookies Bing sets live
 * only as long as the one picture's requests. After a 401, 403 or 429 nothing is asked for [REST_MS].
 */
class BingPhotoReader(
    private val http: OkHttpClient,
    // Monotonic, so a change of the phone's clock does not stretch a session or a rest.
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private class Kept(val session: BingPhoto.Session, val at: Long)

    @Volatile private var kept: Kept? = null
    @Volatile private var restUntil = Long.MIN_VALUE

    val resting: Boolean get() = clock() < restUntil

    /**
     * The text of [jpeg] ([width] by [height] pixels) with a translation into [target], or null when Bing did not give one
     * within [TIMEOUT_MS] in all. Blocks; call off the main thread.
     */
    fun read(jpeg: ByteArray, width: Int, height: Int, target: String, userAgent: String): BingPhoto.Reading? {
        if (resting) return null
        return runCatching { Exchange(userAgent).run(jpeg, width, height, target) }.getOrNull()
    }

    private inner class Exchange(private val userAgent: String) {
        private val end = clock() + TIMEOUT_MS
        // HTTP/1.1: Bing answers 400 to the upload over HTTP/2 from Android's OkHttp.
        private val client = http.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).cookieJar(PassingCookies()).build()

        fun run(jpeg: ByteArray, width: Int, height: Int, target: String): BingPhoto.Reading? {
            val upload = BingPhoto.parseUpload(
                send(
                    Request.Builder().url("${BingPhoto.HOST}/images/kblob?iss=sbiupload&FORM=SBIIRP&sbisrc=ImgPicker")
                        .header("Accept", "application/json")
                        .post(form("imgurl" to "", "cbir" to "sbi", "imageBin" to jpeg.toByteString().base64())),
                    FEED,
                ).second ?: return null,
            ) ?: return null
            val old = kept?.takeIf { clock() - it.at < SESSION_MS }?.session
            var session = old ?: open(upload) ?: return null
            var answer = ask(upload, session, target)
            // A key Bing ended early gets one fresh page and one more try.
            if (old != null && (answer.first == 400 || answer.first == 404)) {
                kept = null
                session = open(upload) ?: return null
                answer = ask(upload, session, target)
            }
            return answer.second?.let { BingPhoto.parseReading(it, width, height) }
        }

        private fun open(upload: BingPhoto.Upload): BingPhoto.Session? =
            send(Request.Builder().url(BingPhoto.HOST + upload.path), FEED).second
                ?.let { BingPhoto.parsePage(it) }
                ?.also { kept = Kept(it, clock()) }

        private fun ask(upload: BingPhoto.Upload, session: BingPhoto.Session, target: String): Pair<Int, String?> = send(
            Request.Builder().url(BingPhoto.knowledgeUrl(session))
                .post(form("knowledgeRequest" to BingPhoto.knowledgeRequest(upload.id, target))),
            BingPhoto.HOST + upload.path,
        )

        private fun form(vararg fields: Pair<String, String>) = MultipartBody.Builder().setType(MultipartBody.FORM).apply {
            // Parts with no content type of their own, as the page's form data has them.
            for ((name, value) in fields) {
                addPart(MultipartBody.Part.createFormData(name, null, value.toByteArray().toRequestBody(null as okhttp3.MediaType?)))
            }
        }.build()

        /** The status and, for a success, the body. Status 0 when the time is up. */
        private fun send(request: Request.Builder, referer: String): Pair<Int, String?> {
            val left = end - clock()
            if (left <= 0) return 0 to null
            val call = client.newCall(
                request.header("User-Agent", userAgent).header("Accept-Language", "en-US,en;q=0.9")
                    .header("Origin", BingPhoto.HOST).header("Referer", referer).build(),
            )
            call.timeout().timeout(left, TimeUnit.MILLISECONDS)
            return call.execute().use { reply ->
                if (reply.code == 401 || reply.code == 403 || reply.code == 429) restUntil = clock() + REST_MS
                reply.code to (if (reply.isSuccessful) reply.body?.string() else null)
            }
        }
    }

    /** Cookies of one exchange, dropped with it. */
    private class PassingCookies : CookieJar {
        private val held = CopyOnWriteArrayList<Cookie>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            for (c in cookies) { held.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }; held += c }
        }
        override fun loadForRequest(url: HttpUrl): List<Cookie> = held.filter { it.matches(url) }
    }

    companion object {
        const val TIMEOUT_MS = 8_000L
        const val SESSION_MS = 25 * 60_000L
        const val REST_MS = 60 * 60_000L
        private const val FEED = "${BingPhoto.HOST}/images/feed"
    }
}
