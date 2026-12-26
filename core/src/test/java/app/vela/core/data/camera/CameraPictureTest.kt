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
