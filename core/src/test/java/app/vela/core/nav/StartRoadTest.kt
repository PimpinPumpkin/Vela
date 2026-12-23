package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Roads on top of each other, in meters east and north of a made-up origin: a freeway south, a street beside and below it, a cross street. */
class StartRoadTest {
    private val o = LatLng(38.5, -121.5)
    private fun line(vararg p: Pair<Double, Double>) = p.map { (e, n) ->
        LatLng(o.lat + n / 111_320.0, o.lng + e / (111_320.0 * Math.cos(Math.toRadians(o.lat))))
    }

    /** A route along [line] whose first road is driven at [mps]. */
    private fun route(line: List<LatLng>, mps: Double) = Route(
        line, listOf(RouteLeg(2_000.0, 2_000.0 / mps, null, listOf(Maneuver(ManeuverType.DEPART, "", line.first(), 1_000.0, 1_000.0 / mps)))),
        2_000.0, 2_000.0 / mps, null,
    )

    private val freeway = line(0.0 to 0.0, 0.0 to -500.0, 0.0 to -2000.0)
    private val below = line(4.0 to 0.0, 12.0 to -100.0, 40.0 to -200.0, 40.0 to -400.0, 600.0 to -400.0)
    private val across = line(2.0 to 0.0, 300.0 to 0.0, 300.0 to -2000.0)
    private val exit = line(0.0 to 0.0, 0.0 to -120.0, -60.0 to -240.0, -500.0 to -600.0)
    private val south = 180.0

    private fun off(google: Route, open: Route? = route(freeway, 27.0), heading: Double? = south, speed: Double? = 25.0) =
        StartRoad.offTheRoad(google, open, heading, speed)

    @Test fun aStreetUnderTheFreewayIsNotTheCarsRoad() {
        assertTrue(off(route(below, 9.0)))
        assertTrue(off(route(across, 9.0)))
        assertTrue(off(route(across, 27.0))) // straight across the course, however fast the road
    }

    @Test fun theSameRoadAndAnExitSoonAreFine() {
        assertFalse(off(route(line(6.0 to 0.0, 6.0 to -2000.0), 27.0)))
        assertFalse(off(route(exit, 25.0)))
    }

    @Test fun aSlowCarMayTurnIntoAnyStreet() {
        assertFalse(off(route(across, 9.0), speed = 8.0))
        assertFalse(off(route(across, 9.0), speed = null))
    }

    @Test fun withoutAHeadingOrAnOpenRouteThatFitsTheCarGoogleStands() {
        assertFalse(off(route(below, 9.0), heading = null))
        assertFalse(off(route(below, 9.0), open = null))
        assertFalse(off(route(freeway, 27.0), open = route(below, 9.0))) // the open router took the street
        assertFalse(off(route(freeway, 27.0), open = route(across, 27.0)))
    }

    @Test fun aRoadWithoutASpeedIsJudgedByItsDirectionAlone() {
        val silent = Route(below, listOf(RouteLeg(2_000.0, 0.0, null, emptyList())), 2_000.0, 0.0, null)
        assertFalse(off(silent))
    }
}
