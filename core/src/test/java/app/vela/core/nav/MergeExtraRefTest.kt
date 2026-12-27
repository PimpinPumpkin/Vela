package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MergeExtraRefTest {
    private val at = LatLng(38.55, -121.75)

    private fun trip(sign: String) = listOf(
        Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto the ramp toward $sign", at, 200.0, 20.0),
        Maneuver(ManeuverType.MERGE, "Merge onto Example Freeway", at, 900.0, 60.0, road = "Example Freeway"),
    )

    @Test fun theSignsSecondRouteStandsBesideTheFirst() {
        assertEquals("70", CardRoad.mergeExtraRef(trip("99 North, 70"), 1))
    }

    @Test fun oneRouteHasNoSecond() {
        assertNull(CardRoad.mergeExtraRef(trip("99 North"), 1))
        assertNull(CardRoad.mergeExtraRef(trip("99 North, 99"), 1))
        assertNull(CardRoad.mergeExtraRef(trip("99 North, Main Street 4"), 1))
    }

    @Test fun theRoadsNumberWithoutItsName() {
        val mans = listOf(Maneuver(ManeuverType.MERGE, "Merge", at, 900.0, 60.0, road = "Example Trail", ref = "CA 113"))
        assertEquals("CA 113", refLabelAt(mans, 1, 500.0))
    }
}
