package app.vela.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitGuideServiceTest {
    @Test fun guidanceEndedBeforeTheServiceRanStillPromotesThenStops() {
        val (notice, stop) = TransitGuideService.startNotice(null, "Navigating")
        assertEquals("Navigating", notice.title)
        assertTrue(stop)
    }

    @Test fun guidanceStillOnPromotesWithItsNotice() {
        val n = TransitGuide.Notice("Take 42", "towards Sacramento")
        val (notice, stop) = TransitGuideService.startNotice(n, "Navigating")
        assertEquals(n, notice)
        assertFalse(stop)
    }
}
