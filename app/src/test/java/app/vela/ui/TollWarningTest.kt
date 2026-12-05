package app.vela.ui

import app.vela.core.model.TollNote
import app.vela.core.model.TravelMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When Start asks before a drive with tolls ([TollWarning.shouldAsk], issue #909). */
class TollWarningTest {
    private fun ask(
        on: Boolean = true,
        mode: TravelMode = TravelMode.DRIVE,
        avoidTolls: Boolean = false,
        tolls: TollNote? = TollNote.MAY_HAVE_TOLLS,
        priced: Boolean = false,
    ) = TollWarning.shouldAsk(on, mode, avoidTolls, tolls, priced)

    @Test fun `a drive marked may have tolls asks`() = assertTrue(ask())

    @Test fun `a drive the toll file prices asks, with or without the note`() {
        assertTrue(ask(tolls = null, priced = true))
        assertTrue(ask(tolls = TollNote.NO_TOLLS, priced = true))
    }

    @Test fun `the setting off never asks`() {
        assertFalse(ask(on = false))
        assertFalse(ask(on = false, priced = true))
    }

    @Test fun `avoid tolls already on never asks`() {
        assertFalse(ask(avoidTolls = true))
        assertFalse(ask(avoidTolls = true, priced = true))
    }

    @Test fun `walking, cycling and transit never ask`() {
        for (m in listOf(TravelMode.WALK, TravelMode.BICYCLE, TravelMode.TRANSIT)) {
            assertFalse(m.name, ask(mode = m))
            assertFalse(m.name, ask(mode = m, priced = true))
        }
    }

    @Test fun `a route with no tolls or no word on tolls does not ask`() {
        assertFalse(ask(tolls = TollNote.NO_TOLLS))
        assertFalse(ask(tolls = null))
    }
}
