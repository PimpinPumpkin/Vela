package app.vela.core.data.camera

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** How each kind of row gives its picture, with saved reply shapes and no network. */
class CameraPictureTest {
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3, 4)
    private fun reply(url: String, body: ByteArray, code: Int = 200) = Response.Builder().request(Request.Builder().url(url).build())
        .protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody("text/plain".toMediaType())).build()

    @Test fun aPictureInsideJson() {
        val body = """{"snippet":"${Base64.getEncoder().encodeToString(jpeg)}"}"""
        assertArrayEquals(jpeg, CameraPicture.resolve(CameraResolver.B64JSON, "https://example.org/a") { reply(it, body.toByteArray()) })
        assertNull(CameraPicture.resolve(CameraResolver.B64JSON, "https://example.org/a") { reply(it, "{}".toByteArray()) })
        assertNull(CameraPicture.resolve(CameraResolver.B64JSON, "https://example.org/a") { reply(it, "<html>".toByteArray()) })
    }

    @Test fun aListingNamesTheCurrentPicture() {
        val asked = ArrayList<String>()
        val listing = """{"items":[{"cameras":[{"camera_id":"1","image":"https://example.org/1.jpg"},{"camera_id":"2","image":"https://example.org/2.jpg"}]}]}"""
        val got = CameraPicture.resolve(CameraResolver.JSONPICK, "https://example.org/list#id=2") { asked += it; reply(it, if (it.endsWith("list")) listing.toByteArray() else jpeg) }
        assertArrayEquals(jpeg, got)
        assertEquals(listOf("https://example.org/list", "https://example.org/2.jpg"), asked)
    }

    @Test fun theFirstPictureOfAStream() {
        val stream = "--b\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpeg.size}\r\n\r\n".toByteArray() + jpeg + "\r\n--b\r\n".toByteArray()
        assertArrayEquals(jpeg, CameraPicture.resolve(CameraResolver.MJPEG, "https://example.org/s") { reply(it, stream) })
        // A part with no length runs to the next boundary.
        val open = "--b\r\n\r\n".toByteArray() + jpeg + "\r\n--b\r\n".toByteArray()
        assertArrayEquals(jpeg, CameraPicture.resolve(CameraResolver.MJPEG, "https://example.org/s") { reply(it, open) })
    }

    // The replies of Texas' camera table and of Taiwan's water agency, the token and the list shortened.
    private fun texas(token: String) = """{"success":true,"errors":[],"data":{"data":{"httpsurl":["https://s69.us-east-1.skyvdn.com/rtplive/TX_ELP_209/playlist.m3u8?token=$token"]},"totals":{"Records":1}},"core":"ML"}"""
    private val river = """[{"SourceId":1,"Name":"A","cameras":[{"id":"2","images":["https://fmg.wra.gov.tw/singlefmg/new/1/1797987051.jpg","https://fmg.wra.gov.tw/singlefmg/new/1/1797987587.jpg"]}]}]"""

    @Test fun aReplyNamesTheStreamOrTheNewestPicture() {
        assertEquals("https://s69.us-east-1.skyvdn.com/rtplive/TX_ELP_209/playlist.m3u8?token=a", CameraPicture.streamIn(texas("a")))
        assertEquals("https://fmg.wra.gov.tw/singlefmg/new/1/1797987587.jpg", CameraPicture.pictureIn(river))
        assertEquals("https://h/a.m3u8", CameraPicture.streamIn("""{"still":"https://h/a.jpg","clip":"https://h/a.mp4","live":"https://h/a.m3u8"}"""))
        assertEquals("https://h/a.mp4", CameraPicture.streamIn("""["https://h/a.jpg","https://h/a.mp4"]"""))
        val got = CameraPicture.resolve(CameraResolver.JSONURL, "https://example.org/q") { reply(it, if (it.endsWith("/q")) river.toByteArray() else jpeg) }
        assertArrayEquals(jpeg, got)
    }

    @Test fun aStreamAddressIsNeverAskedOutOfAnOldCache() {
        assertEquals("https://example.org/q?a=1&_=2", CameraPicture.freshly("https://example.org/q?a=1", 179_999L))
        assertEquals("https://example.org/q?_=3", CameraPicture.freshly("https://example.org/q", 180_000L))
    }

    @Test fun aReplyWithNoAddressIsNoStreamAndNoError() {
        assertNull(CameraPicture.stream("https://example.org/q") { reply(it, "<html>blocked</html>".toByteArray()) })
        assertNull(CameraPicture.stream("https://example.org/q") { reply(it, """["https://h/a.jpg",""".toByteArray()) })
        assertNull(CameraPicture.stream("https://example.org/q") { reply(it, texas("a").toByteArray(), code = 500) })
        assertNull(CameraPicture.stream("https://example.org/q") { reply(it, river.toByteArray()) }) // a picture is no stream
        assertNull(CameraPicture.resolve(CameraResolver.JSONURL, "https://example.org/q") { reply(it, texas("a").toByteArray()) })
    }

    @Test fun anErrorPageIsNoPicture() {
        assertNull(CameraPicture.resolve(CameraResolver.PLAIN, "https://example.org/a.jpg") { reply(it, "<html>gone</html>".toByteArray()) })
        assertNull(CameraPicture.resolve(CameraResolver.PLAIN, "https://example.org/a.jpg") { reply(it, jpeg, code = 404) })
        assertTrue(CameraPicture.isPicture(jpeg))
        assertFalse(CameraPicture.isPicture(ByteArray(3)))
    }

    @Test fun velaSaysItsNameButToTheServersThatRefuseIt() {
        assertEquals(app.vela.core.VelaConfig.VELA_UA, CameraPicture.userAgent("https://cwwp2.dot.ca.gov/a.jpg"))
        assertTrue(CameraPicture.userAgent("https://www.quebec511.info/x").startsWith("Mozilla/"))
    }
}
