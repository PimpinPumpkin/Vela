package app.vela.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Test

/** The step list's Drive options (issue #1121): the three guidance volume tiers stand for the
 *  values Settings > Voice writes. */
class DriveOptionsTest {
    @Test fun `each stored volume shows as one of the three tiers`() {
        assertEquals(0.6f, volumeTier(0.6f))
        assertEquals(1.0f, volumeTier(1.0f))
        assertEquals(1.6f, volumeTier(1.6f))
        // Settings' Loudest shows as Louder.
        assertEquals(1.6f, volumeTier(2.2f))
        // Anything else stored lands on the nearest tier.
        assertEquals(0.6f, volumeTier(0.2f))
        assertEquals(1.0f, volumeTier(1.2f))
    }
}
