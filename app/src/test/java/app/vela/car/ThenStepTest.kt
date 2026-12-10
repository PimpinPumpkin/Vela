package app.vela.car

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.nav.CardSteps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThenStepTest {
    @Test fun `a turn that follows closely shows as then once the first is near`() {
        assertTrue(ManeuverMapper.thenShown(200.0, 300.0))
    }

    @Test fun `a turn far after the next one is not a then`() {
        assertFalse(ManeuverMapper.thenShown(3_000.0, 300.0))
    }

    @Test fun `a close pair still far ahead waits until the first turn is near`() {
        assertFalse(ManeuverMapper.thenShown(200.0, 1_200.0))
    }

    @Test fun `at highway speed the then shows from the phone's distance`() {
        // 75 mph: about 1 km, where the flat 800 m held it back.
        assertTrue(ManeuverMapper.thenShown(200.0, 950.0, app.vela.core.nav.TurnCard.laneShowM(33.5)))
        assertFalse(ManeuverMapper.thenShown(200.0, 950.0, app.vela.core.nav.TurnCard.laneShowM(13.0)))
    }

    @Test fun `the then of a roundabout is the turn after its exit step, at the summed gap`() {
        fun step(type: ManeuverType, afterM: Double) = Maneuver(type, "", LatLng(38.5449, -121.7405), afterM, 30.0)
        val ms = listOf(
            step(ManeuverType.ROUNDABOUT, 40.0),
            step(ManeuverType.EXIT_ROUNDABOUT, 300.0),
            step(ManeuverType.TURN_RIGHT, 200.0),
            step(ManeuverType.ARRIVE, 0.0),
        )
        assertEquals(ManeuverType.TURN_RIGHT, ms[CardSteps.next(ms, 0)].type)
        assertTrue(ManeuverMapper.thenShown(CardSteps.gapM(ms, 0), 300.0))
        // A turn 600 m past the ring is not a "then", though the ring's own leg is 40 m.
        val far = ms.mapIndexed { i, m -> if (i == 1) m.copy(distanceMeters = 560.0) else m }
        assertFalse(ManeuverMapper.thenShown(CardSteps.gapM(far, 0), 300.0))
    }
}
