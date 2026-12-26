package app.vela.ui.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientHoldTest {
    @Test fun aShownMapRunsAndOwesNothing() {
        val hold = AmbientHold { true }
        assertTrue(hold.mayRun(hidden = false))
        assertFalse(hold.owed)
        assertFalse(hold.shown())
    }

    @Test fun aViewAskedForUnderAPageRunsOnceWhenTheMapShows() {
        val hold = AmbientHold { true }
        assertFalse(hold.mayRun(hidden = true))
        assertFalse(hold.mayRun(hidden = true)) // a second view while hidden: still one pass owed
        assertTrue(hold.owed)
        assertTrue(hold.shown())
        assertFalse(hold.owed)
        assertFalse(hold.shown()) // the pass ran: shown again later owes nothing
    }

    @Test fun aPassUnderWayWhenThePageOpensIsStoppedAndOwed() {
        val hold = AmbientHold { true }
        assertTrue(hold.hidden(running = true))
        assertTrue(hold.owed)
        assertTrue(hold.shown())
    }

    @Test fun aPageOverAnIdleMapStopsTheWarmUpButOwesNoPass() {
        val hold = AmbientHold { true }
        assertTrue(hold.hidden(running = false))
        assertFalse(hold.owed)
        assertFalse(hold.shown())
    }

    @Test fun anIdleHideKeepsAPassAlreadyOwed() {
        val hold = AmbientHold { true }
        hold.mayRun(hidden = true)
        assertTrue(hold.hidden(running = false))
        assertTrue(hold.shown())
    }

    @Test fun theDialOffLeavesTheFanOutAsItWas() {
        val hold = AmbientHold { false }
        assertTrue(hold.mayRun(hidden = true))
        assertFalse(hold.hidden(running = true))
        assertFalse(hold.owed)
        assertFalse(hold.shown())
    }

    @Test fun theDialIsOnUnlessPushedToZero() {
        assertTrue(AmbientDials.holdHidden { _, def -> def })
        assertTrue(AmbientDials.holdHidden())
        assertFalse(AmbientDials.holdHidden { key, def -> if (key == "ambientHoldHidden") 0.0 else def })
        assertTrue(AmbientDials.holdHidden { key, def -> if (key == "ambientHoldHidden") Double.NaN else def })
    }
}
