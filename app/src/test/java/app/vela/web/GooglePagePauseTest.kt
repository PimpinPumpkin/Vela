package app.vela.web

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GooglePagePauseTest {
    @Test fun `a refusal holds the hidden pages for half an hour`() {
        val pause = GooglePagePause()
        val t = 1_700_000_000_000L
        assertFalse(pause.held(t))
        pause.refused(t)
        assertTrue(pause.held(t + 29 * 60_000L))
        assertFalse(pause.held(t + 30 * 60_000L))
        assertFalse(pause.held(t - 60_000L)) // the phone's clock went back: the stored end is not believed
    }
}
