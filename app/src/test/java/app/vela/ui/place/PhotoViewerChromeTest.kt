package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoViewerChromeTest {
    @Test
    fun noBackZoneMeansEveryTapGoesForward() {
        assertFalse(photoTapGoesBack(0f, 1080f, zone = 0f))
        assertFalse(photoTapGoesBack(540f, 1080f, zone = 0f))
    }

    @Test
    fun backZoneIsTheLeftShareOfTheWidth() {
        assertTrue(photoTapGoesBack(100f, 1000f, zone = 0.3f))
        assertTrue(photoTapGoesBack(299f, 1000f, zone = 0.3f))
        assertFalse(photoTapGoesBack(300f, 1000f, zone = 0.3f))
        assertFalse(photoTapGoesBack(900f, 1000f, zone = 0.3f))
    }

    @Test
    fun unknownWidthNeverGoesBack() {
        assertFalse(photoTapGoesBack(10f, 0f, zone = 0.3f))
    }

    @Test
    fun savedFileTypeFollowsTheResponse() {
        assertEquals("jpg" to "image/jpeg", photoExtension("image/jpeg"))
        assertEquals("png" to "image/png", photoExtension("IMAGE/PNG; charset=binary"))
        assertEquals("webp" to "image/webp", photoExtension("image/webp"))
        assertNull(photoExtension("text/html"))
        assertNull(photoExtension(null))
    }

    @Test
    fun sharedAndSavedUrlIsTheLargeSize() {
        assertEquals("https://lh3.googleusercontent.com/p/AF1Q=w2048", photoFullUrl("https://lh3.googleusercontent.com/p/AF1Q=w408-h306-k-no"))
        assertEquals("https://th.bing.com/th/id/OIP.x", photoFullUrl("https://th.bing.com/th/id/OIP.x"))
    }
}
