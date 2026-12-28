package app.vela.core.data.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraFramesTest {
    @Test
    fun `a repeated picture is not kept`() {
        val l = FrameLedger()
        assertNotNull(l.offer(1, 100, 1000).kept)
        assertNull(l.offer(1, 100, 2000).kept)
        assertNotNull(l.offer(2, 100, 3000).kept)
        assertEquals(2, l.frames.size)
    }

    @Test
    fun `frame cap drops the oldest`() {
        val l = FrameLedger(maxFrames = 3)
        for (i in 1..5) l.offer(i.toLong(), 10, i * 1000L)
        assertEquals(listOf(3000L, 4000L, 5000L), l.frames.map { it.atMs })
    }

    @Test
    fun `byte cap drops the oldest until it fits`() {
        val l = FrameLedger(maxFrames = 60, maxBytes = 250)
        l.offer(1, 100, 1000); l.offer(2, 100, 2000)
        val r = l.offer(3, 100, 3000)
        assertEquals(1, r.evicted.size)
        assertEquals(1000L, r.evicted[0].atMs)
        assertTrue(l.totalBytes <= 250)
    }

    @Test
    fun `history frames slot in by time`() {
        val l = FrameLedger()
        l.offer(1, 10, 5000)
        l.offer(2, 10, 1000)
        l.offer(3, 10, 3000)
        assertEquals(listOf(1000L, 3000L, 5000L), l.frames.map { it.atMs })
        assertEquals(4L, l.spanS())
    }

    @Test
    fun `an oversized picture is refused`() {
        assertNull(FrameLedger(maxBytes = 50).offer(1, 51, 1).kept)
    }

    @Test
    fun `hash differs for different bytes`() {
        assertTrue(FrameLedger.hashOf(byteArrayOf(1, 2, 3)) != FrameLedger.hashOf(byteArrayOf(1, 2, 4)))
    }

    @Test
    fun `cadence has a 20 second floor and backs off on repeats`() {
        assertEquals(20_000L, CameraCadence.baseMs(5))
        assertEquals(30_000L, CameraCadence.baseMs(30))
        assertEquals(30_000L, CameraCadence.nextMs(30, 0))
        assertEquals(45_000L, CameraCadence.nextMs(30, 1))
        assertEquals(120_000L, CameraCadence.nextMs(30, 8))
        assertEquals(300_000L, CameraCadence.nextMs(300, 5)) // a slow agency is never polled faster than it says
    }

    @Test
    fun `history rules for the two agencies that keep one`() {
        val u = "https://cwwp2.dot.ca.gov/data/d7/cctv/image/abc/abc.jpg"
        val h = CameraHistory.earlierFrames(u)
        assertEquals(12, h.size)
        assertEquals("https://cwwp2.dot.ca.gov/data/d7/cctv/image/abc/previous/abc-12.jpg", h.first())
        assertEquals("https://cwwp2.dot.ca.gov/data/d7/cctv/image/abc/previous/abc-1.jpg", h.last())
        assertTrue(CameraHistory.earlierFrames("https://example.org/a.jpg").isEmpty())
        assertEquals("https://s3-eu-west-1.amazonaws.com/jamcams.tfl.gov.uk/00002.00865.mp4",
            CameraHistory.clipUrl("https://s3-eu-west-1.amazonaws.com/jamcams.tfl.gov.uk/00002.00865.jpg"))
        assertNull(CameraHistory.clipUrl(u))
    }

    @Test
    fun `viewer waits then shows one frame then plays`() {
        var s = CameraViewerModel.initial(live = false)
        assertEquals(CameraViewerState.Mode.LOADING, s.mode)
        s = CameraViewerModel.reduce(s, CameraViewerEvent.Frames(1, 0))
        assertEquals(CameraViewerState.Mode.SINGLE, s.mode)
        s = CameraViewerModel.reduce(s, CameraViewerEvent.Frames(3, 540))
        assertEquals(CameraViewerState.Mode.PLAYBACK, s.mode)
        s = CameraViewerModel.reduce(s, CameraViewerEvent.Tick)
        s = CameraViewerModel.reduce(s, CameraViewerEvent.Tick)
        s = CameraViewerModel.reduce(s, CameraViewerEvent.Tick)
        assertEquals(0, s.position) // wraps
        s = CameraViewerModel.reduce(s, CameraViewerEvent.Scrub(2))
        assertEquals(2, s.position); assertEquals(false, s.playing)
        s = CameraViewerModel.reduce(s, CameraViewerEvent.Tick)
        assertEquals(2, s.position) // paused by scrubbing
    }

    @Test
    fun `failed video falls back to stills`() {
        var s = CameraViewerModel.initial(live = true, hasStill = true)
        s = CameraViewerModel.reduce(s, CameraViewerEvent.VideoStarted)
        assertEquals(CameraViewerState.Mode.VIDEO, s.mode)
        s = CameraViewerModel.reduce(s, CameraViewerEvent.VideoFailed)
        assertEquals(false, s.live)
        assertEquals(CameraViewerState.Mode.LOADING, s.mode)
        s = CameraViewerModel.reduce(s, CameraViewerEvent.Frames(1, 0))
        assertEquals(CameraViewerState.Mode.SINGLE, s.mode)
    }

    @Test
    fun `failed video with no still says unavailable`() {
        var s = CameraViewerModel.initial(live = true)
        s = CameraViewerModel.reduce(s, CameraViewerEvent.VideoFailed)
        assertEquals(CameraViewerState.Mode.UNAVAILABLE, s.mode)
    }

    @Test
    fun `offline with frames keeps them and marks the age`() {
        var s = CameraViewerModel.reduce(CameraViewerModel.initial(false), CameraViewerEvent.Frames(2, 60))
        s = CameraViewerModel.reduce(s, CameraViewerEvent.FetchFailed)
        assertTrue(s.offline); assertEquals(CameraViewerState.Mode.PLAYBACK, s.mode)
        val none = CameraViewerModel.reduce(CameraViewerModel.initial(false), CameraViewerEvent.FetchFailed)
        assertEquals(CameraViewerState.Mode.UNAVAILABLE, none.mode)
    }

    @Test
    fun `pinned data note scales with cadence`() {
        val a = CameraViewerModel.megabytesPerHour(30)
        val b = CameraViewerModel.megabytesPerHour(60)
        assertTrue(a > b && a in 6.0..8.0)
    }

    @Test
    fun `agency is read from the feed host`() {
        assertEquals("Caltrans", CameraAgency.name("https://wzmedia.dot.ca.gov/D8/x.stream/playlist.m3u8", "opentrafficcam"))
        assertEquals("Transport for London", CameraAgency.name("https://s3-eu-west-1.amazonaws.com/jamcams.tfl.gov.uk/1.jpg", "tfl"))
        assertEquals("Florida 511", CameraAgency.name("https://fl511.com/map/Cctv/1", "state511"))
        assertEquals("cams.example.org", CameraAgency.name("https://cams.example.org/a.jpg", "x"))
        assertEquals("Some src", CameraAgency.name("", "some_src"))
    }
}
