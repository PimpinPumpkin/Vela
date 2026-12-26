package app.vela.service

import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.nav.BackToRoute
import app.vela.core.nav.NavSession
import app.vela.core.nav.NavState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavNotifTextTest {
    // Strings as "<name>(args)", so a test reads which string a title is made of.
    private val names = mapOf(
        R.string.navservice_notif_title_arrived to "arrived", R.string.navservice_notif_title_navigating to "navigating",
        R.string.navservice_notif_title_in_distance to "in", R.string.nav_rerouting to "rerouting…",
        R.string.nav_no_signal to "no signal", R.string.nav_back_to_route_left to "route left",
    )
    private val str: (Int, Array<out Any>) -> String = { id, args -> names.getValue(id) + if (args.isEmpty()) "" else args.joinToString(",", "(", ")") }
    private val dist: (Double) -> String = { "${it.toInt()} m" }

    // Davis: a left onto W Covell Blvd 300 m ahead.
    private val left = Maneuver(ManeuverType.TURN_LEFT, "Turn left onto W Covell Blvd", LatLng(38.5615, -121.7650), 500.0, 60.0)
    private val route = Route(listOf(LatLng(38.5590, -121.7650), LatLng(38.5615, -121.7650)), listOf(RouteLeg(800.0, 90.0, null, listOf(left))), 800.0, 90.0, null)
    private val onRoute = NavSession.State(
        navigating = true, route = route, nav = NavState(distanceToNextManeuver = 300.0),
        maneuverText = "Turn left onto W Covell Blvd",
    )

    @Test fun `on the route the title leads with the distance to the turn`() {
        assertEquals("in(300 m,Turn left onto W Covell Blvd)", NavNotifText.title(onRoute, str, dist))
        assertEquals(300.0, NavNotifText.chipMeters(onRoute)!!, 0.0)
        assertEquals(ManeuverType.TURN_LEFT, NavNotifText.glyph(onRoute))
    }

    @Test fun `off the route it says rerouting, with no distance and no turn`() {
        val missed = onRoute.copy(nav = onRoute.nav.copy(offRoute = true))
        assertEquals("Rerouting…", NavNotifText.title(missed, str, dist))
        assertNull(NavNotifText.chipMeters(missed))
        assertNull(NavNotifText.glyph(missed))
    }

    @Test fun `away from a GPX track it gives the distance to the track`() {
        // 60 m from the track's start, whose first turn is 2.3 km along it.
        val toStart = onRoute.copy(nav = NavState(distanceToNextManeuver = 2_300.0, toTrackM = 60.0), maneuverText = "Go to the start of the route")
        assertEquals("in(60 m,Go to the start of the route)", NavNotifText.title(toStart, str, dist))
        assertEquals(60.0, NavNotifText.chipMeters(toStart)!!, 0.0)
        assertEquals(ManeuverType.DEPART, NavNotifText.glyph(toStart))
    }

    @Test fun `with the next step waiting for a stop it leads with the stop, as the turn card does`() {
        // The left onto W Covell Blvd is 300 m on and waits for the co-op, 120 m ahead.
        val waiting = onRoute.copy(
            nav = NavState(distanceToNextManeuver = 300.0, stopFirstM = 120.0),
            nextStop = NavSession.NextStop("Davis Food Co-op", 120.0, 20.0),
        )
        assertEquals("in(120 m,Davis Food Co-op)", NavNotifText.title(waiting, str, dist))
        assertEquals(120.0, NavNotifText.chipMeters(waiting)!!, 0.0)
        assertEquals(ManeuverType.ARRIVE, NavNotifText.glyph(waiting))
        // Past the stop the turn leads again.
        val past = waiting.copy(nav = NavState(distanceToNextManeuver = 180.0), nextStop = null)
        assertEquals("in(180 m,Turn left onto W Covell Blvd)", NavNotifText.title(past, str, dist))
        assertEquals(ManeuverType.TURN_LEFT, NavNotifText.glyph(past))
    }

    @Test fun `with no signal it says so and where the route is`() {
        val lost = onRoute.copy(nav = onRoute.nav.copy(offRoute = true, backToRoute = BackToRoute(90.0, BackToRoute.Side.LEFT)))
        assertEquals("no signal · route left(90 m)", NavNotifText.title(lost, str, dist))
        assertNull(NavNotifText.chipMeters(lost))
    }

    @Test fun `a street in a script the app language cannot read takes its latin name`() {
        // Riyadh (google_lines/world/riyadh-1): the route carries Google's name for the street.
        val branch = "طريق الملك فهد الفرعي"
        val riyadh = onRoute.copy(
            route = route.copy(roadNamesLatin = mapOf(branch to "King Fahd Branch Rd")),
            maneuverText = "Turn right onto $branch",
        )
        fun shown(lang: String): (String) -> String = { app.vela.ui.nav.DriveNames.text(it, app.vela.ui.nav.DriveNames.dict(emptyMap(), riyadh.route), lang) }
        assertEquals("in(300 m,Turn right onto King Fahd Branch Rd)", NavNotifText.title(riyadh, str, dist, shown("en")))
        assertEquals("in(300 m,Turn right onto $branch)", NavNotifText.title(riyadh, str, dist, shown("ar")))
    }
}
