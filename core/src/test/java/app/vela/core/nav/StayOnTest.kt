package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Test

class StayOnTest {
    private fun step(type: ManeuverType, road: String?, ref: String?, meters: Double, text: String = "") =
        Maneuver(type = type, instruction = text, location = LatLng(38.5, -121.7), distanceMeters = meters, durationSeconds = 0.0, road = road, ref = ref)

    private val run = listOf(
        step(ManeuverType.DEPART, "Main Street", null, 200.0),
        step(ManeuverType.MERGE, null, "I 80", 4000.0),
        step(ManeuverType.FORK_LEFT, null, "I 80", 5000.0),
        step(ManeuverType.RAMP_RIGHT, null, null, 300.0, "Take exit 71 toward Davis"),
        step(ManeuverType.ARRIVE, null, null, 0.0),
    )

    @Test fun aForkOntoTheSameRoadIsCountedThrough() = assertEquals(3 to 7000.0, StayOn.target(run, 2, 2000.0))

    @Test fun aForkOntoAnotherRoadEndsTheStretch() {
        val other = run.toMutableList().also { it[2] = step(ManeuverType.FORK_LEFT, null, "US 50", 5000.0) }
        assertEquals(2 to 2000.0, StayOn.target(other, 2, 2000.0))
    }

    @Test fun anExitNumberEndsItAndSoDoesATurn() {
        assertEquals(3 to 900.0, StayOn.target(run, 3, 900.0))
        val signed = run.toMutableList().also { it[2] = step(ManeuverType.FORK_LEFT, null, "I 80", 5000.0, "Keep left at exit 72 to stay on I 80") }
        assertEquals(2 to 2000.0, StayOn.target(signed, 2, 2000.0))
    }
}
