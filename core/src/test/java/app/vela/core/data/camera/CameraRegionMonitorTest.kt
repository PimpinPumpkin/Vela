package app.vela.core.data.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraRegionMonitorTest {
    @Test fun aRegionLimitedTileNeverSchedulesARetry() {
        assertTrue(CameraMonitorLayout.retryDue(failed = true, playing = true, active = true, video = true, regionLimited = false))
        assertFalse(CameraMonitorLayout.retryDue(failed = true, playing = true, active = true, video = true, regionLimited = true))
    }

    @Test fun theUsualRetryConditionsStillApply() {
        assertFalse(CameraMonitorLayout.retryDue(failed = false, playing = true, active = true, video = true, regionLimited = false))
        assertFalse(CameraMonitorLayout.retryDue(failed = true, playing = false, active = true, video = true, regionLimited = false))
        assertFalse(CameraMonitorLayout.retryDue(failed = true, playing = true, active = false, video = true, regionLimited = false))
        assertFalse(CameraMonitorLayout.retryDue(failed = true, playing = true, active = true, video = false, regionLimited = false))
    }

    @Test fun regionLimitedTilesComeAfterTheWorkingOnesInPinnedOrder() {
        val out = CameraMonitorLayout.regionLast(listOf("a", "b", "c", "d", "e")) { it == "a" || it == "c" }
        assertEquals(listOf("b", "d", "e", "a", "c"), out)
        assertEquals(listOf("x", "y"), CameraMonitorLayout.regionLast(listOf("x", "y")) { false })
    }
}
