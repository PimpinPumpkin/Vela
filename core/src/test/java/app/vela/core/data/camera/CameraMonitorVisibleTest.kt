package app.vela.core.data.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Monitoring screen's no-cap rules: which tiles are on screen (they all play) and when a failed tile tries again. */
class CameraMonitorVisibleTest {
    private val gap = 4f
    private val cap = 22f

    @Test fun retryScheduleIsTenThirtyThenEverySixtySeconds() {
        assertEquals(10_000L, CameraMonitorLayout.retryDelayMs(0))
        assertEquals(30_000L, CameraMonitorLayout.retryDelayMs(1))
        assertEquals(60_000L, CameraMonitorLayout.retryDelayMs(2))
        assertEquals(60_000L, CameraMonitorLayout.retryDelayMs(3))
        assertEquals(60_000L, CameraMonitorLayout.retryDelayMs(40))
        assertEquals(10_000L, CameraMonitorLayout.retryDelayMs(-1))
    }

    @Test fun everyTileOfASmallGridIsVisibleSoAllNinePlay() {
        val wall = CameraMonitorLayout.natural(List(9) { 16f / 9f }, false, -1, 360f, 2000f, gap, cap)
        val vis = CameraMonitorLayout.visibleTiles(wall, -1, 0f, 2000f, 0f, 360f)
        assertEquals((0 until 9).toSet(), vis)
    }

    @Test fun aTallWallPlaysOnlyWhatIsOnScreenAndFollowsTheScroll() {
        val wall = CameraMonitorLayout.natural(List(12) { 16f / 9f }, false, -1, 360f, 600f, gap, cap)
        assertTrue("wall is taller than the view", wall.height > 600f)
        val top = CameraMonitorLayout.visibleTiles(wall, -1, 0f, 600f, 0f, 360f)
        assertTrue(0 in top && 1 in top)
        assertTrue(11 !in top)
        val bottom = CameraMonitorLayout.visibleTiles(wall, -1, wall.height - 600f, 600f, 0f, 360f)
        assertTrue(11 in bottom && 10 in bottom)
        assertTrue(0 !in bottom)
        // A tile that only touches the edge of the view is not on screen.
        val b0 = wall.boxes[0]
        assertTrue(0 !in CameraMonitorLayout.visibleTiles(wall, -1, b0.y + b0.h, 100f, 0f, 360f))
    }

    @Test fun inTheOneLargeLayoutTheStripScrollsSidewaysAndOnlyItsVisibleTilesPlay() {
        val n = 8
        val wall = CameraMonitorLayout.natural(List(n) { 16f / 9f }, false, 0, 360f, 900f, gap, cap)
        assertTrue(wall.stripWidth > 360f)
        val atStart = CameraMonitorLayout.visibleTiles(wall, 0, 0f, 900f, 0f, 360f)
        assertTrue(0 in atStart)
        assertTrue(n - 1 !in atStart)
        val atEnd = CameraMonitorLayout.visibleTiles(wall, 0, 0f, 900f, wall.stripWidth - 360f, 360f)
        assertTrue(n - 1 in atEnd)
        assertTrue(1 !in atEnd)
        assertTrue("the large tile is always on screen", 0 in atEnd)
    }

    @Test fun noCountCapExistsForVisibleTiles() {
        val wall = CameraMonitorLayout.natural(List(12) { 4f / 3f }, true, -1, 800f, 4000f, gap, cap)
        assertEquals(12, CameraMonitorLayout.visibleTiles(wall, -1, 0f, 4000f, 0f, 800f).size)
    }
}
