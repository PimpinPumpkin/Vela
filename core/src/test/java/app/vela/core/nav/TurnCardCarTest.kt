package app.vela.core.nav

import app.vela.core.i18n.EnNavStrings
import app.vela.core.model.Lane
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnCardCarTest {
    private val en = EnNavStrings
    // A Davis freeway exit with two lanes for it, and a right 300 m after it.
    private val lanes = listOf(Lane(listOf("straight"), false), Lane(listOf("straight"), false), Lane(listOf("right"), true), Lane(listOf("right"), true))
    private val exit = Maneuver(ManeuverType.RAMP_RIGHT, "Take exit 71 toward Davis", LatLng(38.5449, -121.7405), 300.0, 20.0, lanes = lanes)
    private val right = Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto W Covell Blvd", LatLng(38.5470, -121.7380), 900.0, 90.0)

    @Test fun `at highway speed the car shows lanes and then as far out as the phone`() {
        // 75 mph: the phone's gate is about 1 km.
        val gate = TurnCard.laneShowM(33.5)
        assertTrue(gate > 950.0)
        val car = TurnCard.carFace(3, exit, right, 950.0, narrow = false, lanesOn = true, paused = false, band = "", strings = en, laneShow = gate)
        assertEquals("s|s|R|R", car.lanes)
        assertTrue(car.then, car.then.startsWith("TURN_RIGHT"))
        assertTrue(TurnCard.carThenShown(300.0, 950.0, gate))
    }

    @Test fun `a road of more than eight lanes keeps every lane in the card lines`() {
        // Nine lanes, the ninth marked right. Cut at eight, no lane was marked for the turn, so
        // the unmarked-turn rule lit a right arrow on the eighth, which the cards do not draw.
        val nine = List(7) { Lane(listOf("straight"), false) } + Lane(listOf("straight"), true) + Lane(listOf("right"), true)
        assertEquals("s|s|s|s|s|s|s|s|R", TurnCard.lanePicture(nine, ManeuverType.TURN_RIGHT))
        val wide = right.copy(lanes = nine)
        val car = TurnCard.carFace(4, wide, null, 300.0, narrow = false, lanesOn = true, paused = false, band = "", strings = en)
        assertEquals("s|s|s|s|s|s|s|s|R", car.lanes)
    }

    @Test fun `in town the gate is the same 800 m`() {
        val gate = TurnCard.laneShowM(13.0)
        assertEquals(TurnCard.LANE_SHOW_M, gate, 0.0)
        val car = TurnCard.carFace(3, exit, right, 950.0, narrow = false, lanesOn = true, paused = false, band = "", strings = en, laneShow = gate)
        assertEquals("", car.lanes)
        assertEquals("", car.then)
    }
}
