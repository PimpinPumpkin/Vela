package app.vela.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** The spoken ETA reply says its time in words: the voice read the card's "6 h 16 min" letter by letter. */
class SpokenDurationTest {
    @Test fun `english says hours and minutes in words`() {
        assertEquals("6 hours 16 minutes", spokenDuration(6 * 3600.0 + 16 * 60.0, Locale.US))
        assertEquals("1 hour 1 minute", spokenDuration(3660.0, Locale.US))
        assertEquals("2 hours", spokenDuration(7200.0, Locale.US))
        assertEquals("45 minutes", spokenDuration(45 * 60.0, Locale.US))
        // Under a minute is a minute, not "<1 min".
        assertEquals("1 minute", spokenDuration(20.0, Locale.US))
    }
}
