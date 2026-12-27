package app.vela.core.phototext

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The reader against a made-up Bing, answered inside the client. */
class BingPhotoReaderTest {
    private var now = 0L
    private val asked = mutableListOf<String>()
    private val cookiesSent = mutableListOf<String?>()
    private var knowledgeCodes = ArrayDeque<Int>()
    private var uploadCode = 200

    private val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val request = chain.request()
        val path = request.url.encodedPath
        asked += path
        cookiesSent += request.header("Cookie")
        val (code, body) = when (path) {
            "/images/kblob" -> uploadCode to """{"redirectUrl":"/search?q=a&bcid=abc"}"""
            "/search" -> 200 to """skey=abcdefghij0123456789abcd IG:"AB12""""
            else -> (knowledgeCodes.removeFirstOrNull() ?: 200) to """{"_type":"ImageKnowledge","tags":[{"actions":[]}]}"""
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("x")
            .body(body.toResponseBody("text/plain".toMediaType())).build()
    }).build()

    private val reader = BingPhotoReader(http) { now }

    private fun read() = reader.read(byteArrayOf(1, 2, 3), 10, 10, "en", "test")

    @Test fun thePageIsOpenedOnceForSeveralPictures() {
        assertNotNull(read())
        assertEquals(listOf("/images/kblob", "/search", "/images/api/custom/knowledge"), asked)
        asked.clear()
        assertNotNull(read())
        assertEquals(listOf("/images/kblob", "/images/api/custom/knowledge"), asked)
        now += BingPhotoReader.SESSION_MS
        asked.clear()
        read()
        assertEquals(3, asked.size)
    }

    @Test fun aKeyEndedEarlyGetsOneFreshPage() {
        read()
        asked.clear()
        knowledgeCodes = ArrayDeque(listOf(404))
        assertNotNull(read())
        assertEquals(listOf("/images/kblob", "/images/api/custom/knowledge", "/search", "/images/api/custom/knowledge"), asked)
    }

    @Test fun aRefusalRestsForAnHour() {
        for (code in listOf(401, 403, 429)) {
            uploadCode = code
            assertNull(read())
            assertTrue(reader.resting)
            asked.clear()
            uploadCode = 200
            assertNull(read())
            assertTrue(asked.isEmpty())
            now += BingPhotoReader.REST_MS
            assertNotNull(read())
        }
    }

    @Test fun anyOtherFailureDoesNotRest() {
        uploadCode = 500
        assertNull(read())
        uploadCode = 200
        assertNotNull(read())
    }

    @Test fun noCookieIsSentFromOnePictureToTheNext() {
        read()
        read()
        assertTrue(cookiesSent.all { it == null })
    }
}
