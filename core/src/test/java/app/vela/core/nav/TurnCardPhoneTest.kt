package app.vela.core.nav

import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnCardPhoneTest {
    @Test fun lanesComeHalfAMinuteBeforeAnExitAndAt450MetersInTown() {
        assertEquals(450.0, TurnCard.phoneLaneShowM(null, null), 0.0)
        assertEquals(450.0, TurnCard.phoneLaneShowM(13.0, 56.0), 0.0)
        assertEquals(870.0, TurnCard.phoneLaneShowM(29.0, null), 1e-9)
        // Slow traffic on a 65 mph freeway: as early as at the limit.
        assertEquals(104.6 / 3.6 * 30, TurnCard.phoneLaneShowM(8.0, 104.6), 1e-9)
    }

    private fun then(
        next: ManeuverType?, gap: Double, distance: Double, type: ManeuverType = ManeuverType.TURN_LEFT, laneShow: Double = 450.0,
        lanes: Boolean = false, previewing: Boolean = false, offLine: Boolean = false,
    ) = TurnCard.thenShown(type, "next", next, gap, distance, laneShow, lanes, previewing, offLine)

    @Test fun aCloseNextTurnShowsOnceThisOneIsNear() {
        assertTrue(then(ManeuverType.TURN_RIGHT, 300.0, 300.0))
        assertFalse(then(ManeuverType.TURN_RIGHT, 301.0, 300.0))
        assertFalse(then(ManeuverType.TURN_RIGHT, 200.0, 301.0))
        assertTrue(then(ManeuverType.TURN_RIGHT, 200.0, 800.0, laneShow = 870.0)) // at freeway speed
    }

    @Test fun nothingToDoIsNoThenAndTheLanesComeFirst() {
        assertFalse(then(ManeuverType.CONTINUE, 100.0, 100.0))
        assertFalse(then(ManeuverType.TURN_RIGHT, 100.0, 100.0, lanes = true))
        assertFalse(then(ManeuverType.TURN_RIGHT, 100.0, 100.0, previewing = true))
        assertFalse(then(ManeuverType.TURN_RIGHT, 100.0, 100.0, offLine = true))
        assertFalse(then(null, 100.0, 100.0))
    }

    @Test fun theArrivalAndAnExitAfterAMergeShowFartherOut() {
        assertTrue(then(ManeuverType.ARRIVE, 1_200.0, 700.0))
        assertFalse(then(ManeuverType.ARRIVE, 1_200.0, 701.0))
        assertTrue(then(ManeuverType.RAMP_RIGHT, 900.0, 600.0, type = ManeuverType.MERGE))
        assertFalse(then(ManeuverType.TURN_RIGHT, 900.0, 600.0, type = ManeuverType.MERGE))
    }
}
