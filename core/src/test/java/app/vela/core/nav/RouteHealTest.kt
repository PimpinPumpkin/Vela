package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteHealTest {
    private val line = listOf(LatLng(38.54, -121.74), LatLng(38.55, -121.74))

    private fun route(
        traffic: Boolean = true,
        abbreviated: Boolean = false,
        namesShort: Boolean = false,
        source: RouteSource = if (abbreviated) RouteSource.GOOGLE_ABBREVIATED else RouteSource.GOOGLE_HYBRID,
    ) = Route(
        line, listOf(RouteLeg(1100.0, 90.0, if (traffic) 95.0 else null, emptyList())), 1100.0, 90.0, if (traffic) 95.0 else null,
        abbreviatedSteps = abbreviated, source = source,
        namesShort = namesShort,
    )

    private val standIn = route(traffic = false, source = RouteSource.OBF)

    @Test fun `Google's route on other roads replaces a stand-in at once, a near turn or not`() {
        assertEquals(RouteHeal.StandIn.SWITCH, RouteHeal.standIn(standIn, route(), lineOk = true, firstTurnOutOfReach = false))
    }

    @Test fun `a stand-in waits only when the new first turn is out of reach`() {
        assertEquals(RouteHeal.StandIn.WAIT, RouteHeal.standIn(standIn, route(), lineOk = true, firstTurnOutOfReach = true))
        // The reroute's own test: under 5 s at the car's speed, never under 25 m.
        assertTrue(NavSession.turnOutOfReach(60.0, 15.0))
        assertFalse(NavSession.turnOutOfReach(120.0, 15.0))
        assertFalse(NavSession.turnOutOfReach(null, 15.0))
    }

    @Test fun `a stand-in waits when Google's route sets off against the car`() {
        assertEquals(RouteHeal.StandIn.WAIT, RouteHeal.standIn(standIn, route(), lineOk = false, firstTurnOutOfReach = false, turnsRoundHere = true))
        // Still only for Google's full line with traffic, and only in place of a stand-in.
        assertEquals(RouteHeal.StandIn.NO, RouteHeal.standIn(standIn, route(traffic = false), lineOk = false, firstTurnOutOfReach = false, turnsRoundHere = true))
        assertEquals(RouteHeal.StandIn.NO, RouteHeal.standIn(route(), route(), lineOk = false, firstTurnOutOfReach = false, turnsRoundHere = true))
    }

    @Test fun `only a stand-in gives way, and only to Google's full line that keeps the car's course`() {
        // Google's own route, or the open router's online one, is not a stand-in.
        assertEquals(RouteHeal.StandIn.NO, RouteHeal.standIn(route(), route(), lineOk = true, firstTurnOutOfReach = false))
        assertEquals(RouteHeal.StandIn.NO, RouteHeal.standIn(route(traffic = false, source = RouteSource.OSRM), route(), lineOk = true, firstTurnOutOfReach = false))
        // Turns the car round.
        assertEquals(RouteHeal.StandIn.NO, RouteHeal.standIn(standIn, route(), lineOk = false, firstTurnOutOfReach = false))
        // No traffic, short of names, abbreviated, or the open router's own route.
        assertEquals(RouteHeal.StandIn.NO, RouteHeal.standIn(standIn, route(traffic = false), lineOk = true, firstTurnOutOfReach = false))
        assertEquals(RouteHeal.StandIn.NO, RouteHeal.standIn(standIn, route(namesShort = true), lineOk = true, firstTurnOutOfReach = false))
        assertEquals(RouteHeal.StandIn.NO, RouteHeal.standIn(standIn, route(abbreviated = true), lineOk = true, firstTurnOutOfReach = false))
        assertEquals(RouteHeal.StandIn.NO, RouteHeal.standIn(standIn, route(source = RouteSource.OSRM), lineOk = true, firstTurnOutOfReach = false))
    }

    @Test fun `a healthy route is not degraded and takes nothing from a candidate`() {
        assertFalse(RouteHeal.degraded(route()))
        assertNull(RouteHeal.gains(route(), route()))
    }

    @Test fun `a walk or a ride without traffic is not degraded, a drive is`() {
        // Walks and rides never carry traffic, so a walk read as degraded for its whole length:
        // re-checked on the fast interval and on every network callback, for nothing.
        val open = route(traffic = false, source = RouteSource.OSRM)
        assertTrue(RouteHeal.degraded(open))
        assertTrue(RouteHeal.degraded(open, TravelMode.DRIVE))
        assertFalse(RouteHeal.degraded(open, TravelMode.WALK))
        assertFalse(RouteHeal.degraded(open, TravelMode.BICYCLE))
        // What a re-check can still bring a walk counts.
        assertTrue(RouteHeal.degraded(open.copy(namesShort = true), TravelMode.WALK))
        assertTrue(RouteHeal.degraded(route(traffic = false, abbreviated = true), TravelMode.WALK))
    }

    @Test fun `a route short of names is re-checked on the fast interval`() {
        assertTrue(RouteHeal.degraded(route(namesShort = true)))
    }

    @Test fun `the same course come back named takes its place`() {
        assertEquals("names", RouteHeal.gains(route(namesShort = true), route()))
    }

    @Test fun `a reroute's route short of lanes is re-checked and the same course with lanes takes its place`() {
        val hurried = route().copy(lanesShort = true)
        assertTrue(RouteHeal.degraded(hurried))
        assertEquals("lanes", RouteHeal.gains(hurried, route()))
        assertNull("only from Google's line", RouteHeal.gains(hurried, route().copy(source = RouteSource.OSRM)))
        assertNull("never for names", RouteHeal.gains(hurried, route(namesShort = true)))
        assertNull("nor the other way round", RouteHeal.gains(route(), hurried))
        app.vela.core.config.TuneOverride.reader = { key -> if (key == "lanesHeal") 0.0 else null }
        try {
            assertFalse(RouteHeal.degraded(hurried))
            assertNull(RouteHeal.gains(hurried, route()))
        } finally { app.vela.core.config.TuneOverride.reader = null }
    }

    @Test fun `a candidate also short of names does not`() {
        assertNull(RouteHeal.gains(route(namesShort = true), route(namesShort = true)))
    }

    @Test fun `names are never bought with traffic or steps`() {
        assertNull(RouteHeal.gains(route(namesShort = true), route(traffic = false)))
        assertNull(RouteHeal.gains(route(namesShort = true), route(abbreviated = true)))
    }

    @Test fun `traffic is never bought with names`() {
        assertNull(RouteHeal.gains(route(traffic = false), route(namesShort = true)))
    }

    @Test fun `names are taken only from a route that is Google's line`() {
        assertNull("the open router's own route may run through what Google avoided", RouteHeal.gains(route(namesShort = true), route().copy(source = RouteSource.OSRM)))
        assertEquals("names", RouteHeal.gains(route(namesShort = true), route().copy(source = RouteSource.GOOGLE_LINE_NAMED)))
        assertEquals("steps still heal from any source, as before", "steps", RouteHeal.gains(route(abbreviated = true), route().copy(source = RouteSource.OSRM)))
    }

    @Test fun `the open router's route goes back to Google's line once it does not turn the car round`() {
        val open = route().copy(source = RouteSource.OSRM)
        assertTrue(RouteHeal.offGoogleLine(open))
        assertEquals("line", RouteHeal.gains(open, route(), lineOk = true))
        assertEquals("line", RouteHeal.gains(open, route().copy(source = RouteSource.GOOGLE_LINE_NAMED), lineOk = true))
        assertNull("a candidate that turns the car round, or a walk or ride", RouteHeal.gains(open, route(), lineOk = false))
    }

    @Test fun `a route snapped through points of Google's line goes back to Google's line`() {
        val snapped = route().copy(source = RouteSource.OSRM_VIA_SNAP)
        assertTrue(RouteHeal.offGoogleLine(snapped))
        assertEquals("line", RouteHeal.gains(snapped, route(), lineOk = true))
        assertNull(RouteHeal.gains(snapped, route().copy(source = RouteSource.OSRM_VIA_SNAP), lineOk = true))
    }

    @Test fun `Google's line is not swapped for itself, nor for a route short of names or traffic`() {
        assertFalse(RouteHeal.offGoogleLine(route()))
        assertNull(RouteHeal.gains(route(), route(), lineOk = true))
        val open = route().copy(source = RouteSource.OSRM)
        assertNull(RouteHeal.gains(open, route(namesShort = true), lineOk = true))
        assertNull(RouteHeal.gains(open, route(traffic = false), lineOk = true))
        assertNull("only Google's line replaces it", RouteHeal.gains(open, route().copy(source = RouteSource.OSRM), lineOk = true))
    }

    @Test fun `the open router's route a reroute took in place of Google's line is a stand-in too`() {
        val open = route().copy(source = RouteSource.OSRM)
        // Google gave nothing in time, or its best went another way that was not named in time.
        assertTrue(RouteHeal.reroutesStandIn(open, googleBack = false, googleElsewhere = false))
        assertTrue(RouteHeal.reroutesStandIn(open, googleBack = true, googleElsewhere = true))
        // Every Google route turned the car round: the reroute chose the open router's on purpose.
        assertFalse(RouteHeal.reroutesStandIn(open, googleBack = true, googleElsewhere = false))
        // Google's own line never stands in for itself.
        assertFalse(RouteHeal.reroutesStandIn(route(), googleBack = false, googleElsewhere = true))
        // Marked, it gives way to Google's full line on other roads at once, as a phone's route does.
        val stand = open.copy(standIn = true)
        assertEquals(RouteHeal.StandIn.SWITCH, RouteHeal.standIn(stand, route(), lineOk = true, firstTurnOutOfReach = false))
        assertEquals(RouteHeal.StandIn.WAIT, RouteHeal.standIn(stand, route(), lineOk = true, firstTurnOutOfReach = true))
        assertEquals("a Google line that turns the car round or loops", RouteHeal.StandIn.NO, RouteHeal.standIn(stand, route(), lineOk = false, firstTurnOutOfReach = false))
        assertEquals(RouteHeal.StandIn.NO, RouteHeal.standIn(stand, route(namesShort = true), lineOk = true, firstTurnOutOfReach = false))
        assertEquals("unmarked, it waits for a real saving", RouteHeal.StandIn.NO, RouteHeal.standIn(open, route(), lineOk = true, firstTurnOutOfReach = false))
    }

    @Test fun `a trip file keeps the stand-in mark`() {
        val stand = route().copy(source = RouteSource.OSRM, standIn = true)
        val back = app.vela.core.replay.TripLog.parseRoute(app.vela.core.replay.TripLog.encodeRoute(stand, "reroute").lines().filter { it.isNotBlank() })
        assertTrue(back!!.standIn)
        assertFalse(app.vela.core.replay.TripLog.parseRoute(app.vela.core.replay.TripLog.encodeRoute(route(), "reroute").lines().filter { it.isNotBlank() })!!.standIn)
    }

    @Test fun `the other service's car route goes back to Google's line, a ride's is kept`() {
        // A car's Valhalla route (an avoid with Google silent, the way round a farm track).
        val other = route().copy(source = RouteSource.VALHALLA)
        assertTrue(RouteHeal.offGoogleLine(other))
        assertEquals("line", RouteHeal.gains(other, route(), lineOk = true))
        // A ride never passes lineOk (NavSession asks only in a car): the bike-safe route stays.
        assertNull(RouteHeal.gains(other, route(), lineOk = false))
    }

    /** Meters east and north of the Davis fixture corner. */
    private fun m(e: Double, n: Double) = LatLng(38.54 + n / 111_320.0, -121.74 + e / (111_320.0 * Math.cos(Math.toRadians(38.54))))

    @Test fun `a re-check route through a block Google avoided reads as the same course, and the names heal still refuses it`() {
        // Google's line: 3 km north, then east. The open router's answer: the same, except that it
        // cuts one block east and back around a closed stretch 1.2 km in, 300 m of detour.
        val google = (0..30).map { m(0.0, it * 100.0) } + (1..10).map { m(it * 100.0, 3000.0) }
        val open = (0..11).map { m(0.0, it * 100.0) } + listOf(m(150.0, 1200.0), m(150.0, 1500.0)) + (15..30).map { m(0.0, it * 100.0) } + (1..10).map { m(it * 100.0, 3000.0) }
        fun r(line: List<LatLng>, source: RouteSource, namesShort: Boolean) = Route(
            line, listOf(RouteLeg(4000.0, 300.0, 310.0, emptyList())), 4000.0, 300.0, 310.0, source = source, namesShort = namesShort,
        )
        val current = r(google, RouteSource.GOOGLE_HYBRID, namesShort = true)
        val candidate = r(open, RouteSource.OSRM, namesShort = false)
        // The session's same-course test (NavSession.SAME_COURSE_M) samples five points of the
        // candidate: the block is between two of them, so the two routes pass as one course.
        assertFalse(app.vela.core.data.RouteGeometry.divergent(current, candidate, 250.0))
        assertNull("so the heal has to refuse the open router's line on its own", RouteHeal.gains(current, candidate))
        assertEquals("names", RouteHeal.gains(current, r(google, RouteSource.GOOGLE_HYBRID, namesShort = false)))
    }

    @Test fun `steps and traffic heal as before, and say which`() {
        assertEquals("steps", RouteHeal.gains(route(abbreviated = true), route()))
        assertEquals("traffic", RouteHeal.gains(route(traffic = false), route()))
        assertEquals("steps+names+traffic", RouteHeal.gains(route(traffic = false, abbreviated = true, namesShort = true), route()))
    }

    @Test fun `abbreviated steps still heal when the full ones are short of a name`() {
        // Abbreviated steps are a fraction of the turns. Every turn, some of them bare, is better.
        assertEquals("steps", RouteHeal.gains(route(abbreviated = true), route(namesShort = true)))
    }
}
