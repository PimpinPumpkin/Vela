package app.vela.car

import app.vela.core.i18n.EnNavStrings
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.RoadRename
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.nav.NavSession
import app.vela.core.nav.NavState
import app.vela.ui.nav.DriveNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The car's card, "then" step, pill and cluster trip take the phone's swap of a street name the
 * app's language cannot read for its Latin form ([DriveNames]): the Riyadh trip of
 * `google_lines/world/riyadh-1`.
 */
class CarNamesTest {
    private val branch = "طريق الملك فهد الفرعي"
    private val urubah = "طريق العروبة"

    private val depart = Maneuver(ManeuverType.DEPART, "Head out on $urubah", LatLng(24.71359, 46.67526), 342.0, 40.0, road = urubah)
    private val turn = Maneuver(
        ManeuverType.TURN_RIGHT, "Turn right onto $branch", LatLng(24.71262, 46.67303), 1800.0, 180.0,
        road = branch, instructionNoRoad = "Turn right",
    )
    private val arrive = Maneuver(ManeuverType.ARRIVE, "Arrive at your destination", LatLng(24.72301, 46.665), 0.0, 0.0)

    /** The route as the hybrid sends it: Google's name for the branch road in its dictionary. */
    private val route = Route(
        emptyList(), listOf(RouteLeg(2142.0, 220.0, null, listOf(depart, turn, arrive))), 2142.0, 220.0, null,
        roadNamesLatin = mapOf(branch to "King Fahd Branch Rd"),
    )

    @Test fun `the turn card and the then step show google's name to an english reader`() {
        val dict = DriveNames.dict(emptyMap(), route)
        val shown = DriveNames.step(turn, dict, "en")
        assertEquals(listOf("Turn right onto King Fahd Branch Rd", "King Fahd Branch Rd"), ManeuverMapper.cueTexts(shown, "", EnNavStrings).texts)
        assertEquals("King Fahd Branch Rd", shown.road)
        // An Arabic reader keeps the street sign's own script.
        assertSame(turn, DriveNames.step(turn, dict, "ar"))
        assertEquals(listOf("Turn right onto $branch", branch), ManeuverMapper.cueTexts(DriveNames.step(turn, dict, "ar"), "", EnNavStrings).texts)
    }

    @Test fun `the pill and the cluster's road follow the same swap, silent name changes too`() {
        val dict = DriveNames.dict(emptyMap(), route)
        val onBranch = NavSession.State(route = route, nav = NavState(stepIndex = 2, distanceToNextManeuver = 900.0))
        assertEquals("King Fahd Branch Rd", CarRoadName.of(onBranch) { DriveNames.text(it, dict, "en") })
        assertEquals(branch, CarRoadName.of(onBranch) { DriveNames.text(it, dict, "ar") })
        // The road changes its name along the step: the pill takes the new name's Latin form.
        val renamed = route.copy(
            legs = listOf(RouteLeg(2142.0, 220.0, null, listOf(depart.copy(renames = listOf(RoadRename(100.0, branch, null))), turn, arrive))),
        )
        val past = NavSession.State(route = renamed, nav = NavState(stepIndex = 1, distanceToNextManeuver = 100.0))
        assertEquals("King Fahd Branch Rd", CarRoadName.of(past) { DriveNames.text(it, DriveNames.dict(emptyMap(), renamed), "en") })
    }

    @Test fun `the route's own names go over the phone's and the phone's fill the rest`() {
        val phone = mapOf(branch to "Tariq al Malik Fahd al Fari", urubah to "Al Urubah Road")
        val dict = DriveNames.dict(phone, route)
        assertEquals("Turn right onto King Fahd Branch Rd", DriveNames.step(turn, dict, "en").instruction)
        assertEquals("Head out on Al Urubah Road", DriveNames.step(depart, dict, "en").instruction)
        // No names anywhere: the step as it came.
        assertSame(turn, DriveNames.step(turn, DriveNames.dict(emptyMap(), null), "en"))
    }
}
