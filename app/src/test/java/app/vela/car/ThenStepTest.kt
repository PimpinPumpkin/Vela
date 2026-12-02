package app.vela.car

import androidx.car.app.model.CarText
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThenStepTest {
    private fun turn(gapM: Double) = Maneuver(ManeuverType.TURN_RIGHT, "", LatLng(38.5449, -121.7405), gapM, 30.0)

    @Test fun `a turn that follows closely shows as then once the first is near`() {
        assertTrue(ManeuverMapper.thenShown(turn(200.0), 300.0))
    }

    @Test fun `a turn far after the next one is not a then`() {
        assertFalse(ManeuverMapper.thenShown(turn(3_000.0), 300.0))
    }

    @Test fun `a close pair still far ahead waits until the first turn is near`() {
        assertFalse(ManeuverMapper.thenShown(turn(200.0), 1_200.0))
    }

    @Test fun `the one-line step leads with the exit decision even without variant support`() {
        val ramp = turn(180.0).copy(type = ManeuverType.RAMP_RIGHT,
            instruction = "Take exit 9 on the right toward I-5 North, Davis, West Sacramento: Sacramento")
        val info = ManeuverMapper.routingInfo(ramp, ramp, 120.0, false, carApiLevel = 1)
        assertEquals(CarText.create("Take exit 9 on the right toward I-5 N, Davis, West Sacramento"), info.currentStep!!.cue)
        assertEquals("Exit 9 right: I-5 N, Davis, West Sacramento", info.nextStep!!.cue.toString())
    }

    @Test fun `the current step offers both cues and keeps the warning and second action in each`() {
        val ramp = turn(180.0).copy(type = ManeuverType.RAMP_LEFT, mayBeBanned = true,
            instruction = "Take exit 9 on the left toward I-5 South, then keep right")
        val previous = ManeuverMapper.bannedNote
        try {
            ManeuverMapper.bannedNote = "may not be allowed"
            val info = ManeuverMapper.routingInfo(ramp, ramp, 120.0, false, carApiLevel = 2)
            val full = "Take exit 9 on the left toward I-5 S, then keep right (may not be allowed)"
            val compact = "Exit 9 left: I-5 S, then keep right (may not be allowed)"
            assertEquals(CarText.Builder(full).addVariant(compact).build(), info.currentStep!!.cue)
            assertEquals(CarText.create(compact), info.nextStep!!.cue)
        } finally {
            ManeuverMapper.bannedNote = previous
        }
    }
}
