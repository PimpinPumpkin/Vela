package app.vela.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The road being driven partway along a leg (the road pill): a piece the map data has only by its
 * number keeps the road's name (user drive 2026-12-02), and a real new name still takes over.
 * Davis fixture names.
 */
class RoadAtTest {
    private val here = LatLng(38.5449, -121.7405)
    private fun leg(vararg renames: RoadRename) =
        Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Russell Boulevard", here, 2000.0, 120.0,
            road = "Russell Boulevard", ref = "CA 113", renames = renames.toList())

    @Test fun `a piece with only the number keeps the name`() {
        val m = leg(RoadRename(400.0, null, "CA 113"), RoadRename(900.0, "", "CA-113"))
        assertEquals("Russell Boulevard" to "CA 113", m.roadAt(500.0))
        assertEquals("Russell Boulevard" to "CA-113", m.roadAt(1000.0))
    }

    @Test fun `a real new name takes over, and so does a different number`() {
        val m = leg(RoadRename(400.0, "5th Street", "CA 113"), RoadRename(900.0, null, "I 80"))
        assertEquals("5th Street" to "CA 113", m.roadAt(500.0))
        assertEquals(null to "I 80", m.roadAt(1000.0))
    }

    @Test fun `a road with no name to begin with shows its number`() {
        val m = Maneuver(ManeuverType.TURN_LEFT, "Turn left", here, 2000.0, 120.0, road = null, ref = "CA 113",
            renames = listOf(RoadRename(400.0, null, "CA 113")))
        assertEquals(null to "CA 113", m.roadAt(500.0))
    }
}
