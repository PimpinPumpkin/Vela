package app.vela.ui.camera

import app.vela.core.data.camera.TrafficCamera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinnedCamerasTest {
    private val mace = TrafficCamera(-1, 38.557, -121.687, true, 30, "caltrans", "US", "I-80 at Mace Blvd", "https://example.org/a.m3u8", kind = 'h')
    private val beach = TrafficCamera(-1, 38.31, -123.05, false, 60, "worldwatcher", "US", "Bodega Bay", "https://example.org/b", category = "beach_nature", kind = 'p')
    private val clip = TrafficCamera(-1, 38.58, -121.5, false, 60, "x", "US", "Capitol Mall", "https://example.org/c", resolver = "mp4", kind = 's')

    @Test fun aPinnedCameraComesBackWhole() = assertEquals(listOf(mace, beach, clip), PinnedCameras.parse(PinnedCameras.text(listOf(mace, beach, clip))))

    @Test fun eachKindHasItsOwnWord() {
        val river = mace.copy(resolver = "mjpeg", kind = 's')
        val still = clip.copy(resolver = "")
        assertEquals(
            listOf(TrafficCamera.Motion.LIVE, TrafficCamera.Motion.LIVE, TrafficCamera.Motion.CLIP, TrafficCamera.Motion.PAGE, TrafficCamera.Motion.STILL),
            listOf(mace, river, clip, beach, still).map { it.motion },
        )
        assertEquals(listOf(true, true, true, false, false), listOf(mace, river, clip, beach, still).map { it.moving })
        assertEquals(river, PinnedCameras.parse(PinnedCameras.text(listOf(river))).single()) // an endless stream of pictures stays live when pinned
    }

    @Test fun aBrokenListIsSkippedNotFatal() {
        assertTrue(PinnedCameras.parse("").isEmpty())
        assertTrue(PinnedCameras.parse("{").isEmpty())
        assertEquals(listOf(mace), PinnedCameras.parse(PinnedCameras.text(listOf(mace)).dropLast(1) + ",{\"lat\":1}]"))
    }
}
