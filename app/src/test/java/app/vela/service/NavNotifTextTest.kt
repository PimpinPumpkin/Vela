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
        R.string.nav_arrived_at_stop to "arrived at", R.string.nav_arrived_at_your_stop to "arrived at your stop",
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

    @Test fun `with no signal it says so and where the route is`() {
        val lost = onRoute.copy(nav = onRoute.nav.copy(offRoute = true, backToRoute = BackToRoute(90.0, BackToRoute.Side.LEFT)))
        assertEquals("no signal · route left(90 m)", NavNotifText.title(lost, str, dist))
        assertNull(NavNotifText.chipMeters(lost))
    }

    @Test fun `waiting at a stop it says the stop, with the flag and no distance`() {
        val wait = onRoute.copy(paused = true, atStop = NavSession.AtStop("Davis Food Co-op", 0L, 30_000L))
        assertEquals("arrived at(Davis Food Co-op)", NavNotifText.title(wait, str, dist))
        assertNull(NavNotifText.chipMeters(wait))
        assertEquals(ManeuverType.ARRIVE, NavNotifText.glyph(wait))
        val unnamed = onRoute.copy(paused = true, atStop = NavSession.AtStop("", 0L, 30_000L))
        assertEquals("arrived at your stop", NavNotifText.title(unnamed, str, dist))
    }
}
