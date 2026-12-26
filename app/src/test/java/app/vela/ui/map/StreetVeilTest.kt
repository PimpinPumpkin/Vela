package app.vela.ui.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The street paint waits for the basemap's streets ([StreetVeil]). */
class StreetVeilTest {
    private val v = StreetVeil().apply { close(0L) }

    @Test fun `paint that is ready first shows only with the streets`() {
        for (ms in 100L..60_000L step 100L) assertFalse(v.opens(streets = false, own = true, now = ms))
        assertTrue(v.closed)
        assertTrue(v.opens(streets = true, own = true, now = 60_100L))
        assertFalse(v.closed)
    }

    @Test fun `a street the basemap lacks does not keep it away once the view is whole`() {
        v.framed(true, 1_000L) // the old place's last frame
        v.framed(false, 1_050L)
        assertFalse(v.opens(streets = false, own = false, now = 1_300L))
        v.framed(true, 2_000L)
        v.framed(true, 2_100L)
        assertTrue(v.opens(streets = false, own = false, now = 2_200L))
    }

    @Test fun `the crosswalks are waited for a while`() {
        assertFalse(v.opens(streets = true, own = false, now = 1_000L))
        assertTrue(v.opens(streets = true, own = false, now = 1_600L))
    }
}
