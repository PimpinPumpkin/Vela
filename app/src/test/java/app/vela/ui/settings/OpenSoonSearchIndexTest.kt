package app.vela.ui.settings

import app.vela.R
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings search finds "Include places opening soon" only while the `openSoon` dial offers it. */
class OpenSoonSearchIndexTest {
    @Test fun theRowIsFoundOnlyWhileOffered() {
        assertTrue(settingsSearchIndex(carReadiness = false, openSoon = true).any { it.first == R.string.settings_open_soon })
        assertTrue(settingsSearchIndex(carReadiness = false, openSoon = false).none { it.first == R.string.settings_open_soon })
        assertTrue(settingsSearchIndex(carReadiness = false, openSoon = false).any { it.first == R.string.settings_open_now_default })
    }
}
