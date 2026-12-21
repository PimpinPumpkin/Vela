package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

/** The walk and bike dots already passed ([passedDots]). */
class PassedDotsTest {
    // A 246 m walk with a dot every 4 m: 62 dots.
    @Test fun `the dots behind the walker are counted`() {
        assertEquals(0, passedDots(0f, 246.0, 4.0, 62))
        assertEquals(1, passedDots(0.004f, 246.0, 4.0, 62))
        assertEquals(31, passedDots(0.5f, 246.0, 4.0, 62))
        assertEquals(62, passedDots(1f, 246.0, 4.0, 62))
    }

    @Test fun `no dots and no route draw none`() {
        assertEquals(0, passedDots(0.5f, 0.0, 0.0, 0))
        assertEquals(0, passedDots(0.5f, 246.0, 4.0, 0))
    }
}
