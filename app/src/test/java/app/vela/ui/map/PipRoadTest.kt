package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PipRoadTest {
    private fun turn(road: String?, ref: String?) =
        Maneuver(ManeuverType.TURN_RIGHT, "Turn right", LatLng(38.5449, -121.7405), 100.0, 10.0, road = road, ref = ref)

    @Test fun `the mini map names the road as the turn card does`() {
        // A street that also carries a state route: its name, as the card and the voice say it.
        assertEquals("Russell Blvd", pipRoad(turn("Russell Boulevard", "CA 113")))
    }

    @Test fun `a road with no name shows its number`() {
        assertEquals("CA 113", pipRoad(turn(null, "CA 113")))
        assertEquals("CA 113", pipRoad(turn(" ", "CA 113")))
        assertNull(pipRoad(turn(null, null)))
    }
}
