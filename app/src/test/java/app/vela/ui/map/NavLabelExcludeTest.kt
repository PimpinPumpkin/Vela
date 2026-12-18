package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.RoadRename
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The roads the white street callouts leave out (navLabelExcludeOf, xlabelKey). */
class NavLabelExcludeTest {
    private val at = LatLng(38.5449, -121.7405)

    private fun step(type: ManeuverType, road: String?, ref: String? = null, renames: List<RoadRename> = emptyList()) =
        Maneuver(type, "", at, 800.0, 60.0, road = road, ref = ref, renames = renames)

    @Test
    fun theRoadARenameEntersIsLeftOut() {
        // Head out on one road that becomes another with no turn, then turn left.
        val steps = listOf(
            step(ManeuverType.DEPART, "Russell Boulevard", renames = listOf(RoadRename(400.0, "West Covell Boulevard", null))),
            step(ManeuverType.TURN_LEFT, "Anderson Road"),
            step(ManeuverType.ARRIVE, null),
        )
        val out = navLabelExcludeOf(steps, 1, "Anderson Road")
        assertTrue("Russell Boulevard" in out)
        assertTrue("West Covell Boulevard" in out)
        assertTrue("Anderson Road" in out)
    }

    @Test
    fun routeNumbersComeWholeAndBare() {
        val steps = listOf(
            step(ManeuverType.DEPART, null, renames = listOf(RoadRename(300.0, null, "CA 113"))),
            step(ManeuverType.TURN_RIGHT, "Covell Boulevard"),
        )
        val out = navLabelExcludeOf(steps, 1, null)
        assertTrue("CA 113" in out)
        assertTrue("113" in out)
    }

    @Test
    fun roadsAheadAreNotLeftOut() {
        val steps = listOf(
            step(ManeuverType.DEPART, "Russell Boulevard"),
            step(ManeuverType.TURN_LEFT, "Anderson Road", renames = listOf(RoadRename(500.0, "Alvarado Avenue", null))),
        )
        val out = navLabelExcludeOf(steps, 1, null)
        assertFalse("Anderson Road" in out)
        assertFalse("Alvarado Avenue" in out)
    }

    @Test
    fun spellingsOfOneStreetShareAKey() {
        assertEquals(xlabelKey("West Covell Boulevard"), xlabelKey("W Covell Blvd"))
        assertEquals(xlabelKey("5th Street Southeast"), xlabelKey("5th St SE"))
        // Different streets stay apart.
        assertFalse(xlabelKey("5th Street Southeast") == xlabelKey("5th Street Northeast"))
        assertFalse(xlabelKey("North Street") == xlabelKey("South Street"))
    }
}
