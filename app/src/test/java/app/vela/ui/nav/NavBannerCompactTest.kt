package app.vela.ui.nav

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The maneuver banner's compact gate, pinned at real screen sizes. The 480x640 @ 204 dpi case is
 * the negative control: it fails against the old threshold of 500.
 */
class NavBannerCompactTest {

    @Test
    fun `a 480x640 phone at 204 dpi is compact`() {
        // Reports 502dp tall, two dp over the old test.
        assertTrue(navBannerCompact(screenHeightDp = 502))
    }

    @Test
    fun `a phone in landscape is compact`() {
        assertTrue(navBannerCompact(screenHeightDp = 393))
    }

    @Test
    fun `an ordinary portrait phone keeps the roomy banner`() {
        assertFalse(navBannerCompact(screenHeightDp = 851))
        assertFalse(navBannerCompact(screenHeightDp = 640))
    }
}
