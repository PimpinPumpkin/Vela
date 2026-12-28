package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** One trip has one time: a made 11 km trip in Davis whose steps do not add up to its own seconds. */
class TripTimeTest {
    private val step = 11_000.0 / 100 / 111_320.0
    private val line = List(101) { LatLng(38.5449 - it * step, -121.7405) }

    /** Two steps, whose own seconds add up to [stepsS]. */
    private fun route(typicalS: Double, trafficS: Double?, meters: Double = 11_000.0, stepsS: Double = typicalS) = Route(
        polyline = line,
        legs = listOf(RouteLeg(meters, typicalS, trafficS, listOf(
            Maneuver(ManeuverType.DEPART, "Head south", line[0], meters / 2, stepsS / 2),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right", line[50], meters / 2, stepsS / 2),
            Maneuver(ManeuverType.ARRIVE, "Arrive", line[100], 0.0, 0.0),
        ))),
        distanceMeters = meters, durationSeconds = typicalS, durationInTrafficSeconds = trafficS,
    )

    @Test fun `the first fixes read the sheet's minutes whatever the steps add up to`() {
        for (steps in listOf(2_400.0, 2_880.0, 1_920.0)) {
            val r = route(2_400.0, 3_000.0, stepsS = steps)
            val start = NavEngine.update(r, NavState(stepIndex = 1), line[1]).first
            assertEquals("steps $steps", 3_000.0 * 0.99, start.remainingDuration, 40.0)
            val half = NavEngine.update(r, NavState(stepIndex = 1, traveledM = 5_400.0), line[49]).first
            assertEquals("steps $steps", 3_000.0 * 0.51, half.remainingDuration, 60.0)
        }
    }

    @Test fun `a route on other roads takes Google's speed, not the open router's free flow`() {
        val google = route(2_400.0, 3_000.0)
        val open = route(1_200.0, null, meters = 11_200.0)
        val s = TripTime.scaled(open, TripTime.speedCal(open, google)!!)
        assertEquals(50.0, s.durationSeconds * 1.25 / 60.0, 1.0)
        assertEquals("the steps go along", s.durationSeconds, s.maneuvers.sumOf { it.durationSeconds }, 0.01)
        assertEquals("the same road measured twice", 1.0, TripTime.lengthScale(11_200.0, 11_000.0), 0.0)
        assertTrue(TripTime.lengthScale(13_000.0, 11_000.0) > 1.1)
    }

    @Test fun `a reroute without live times goes on at the pace shown so far`() {
        val r = TripTime.onPace(route(1_200.0, null), leftS = 2_940.0, leftM = 10_800.0)
        assertEquals(2_994.4, r.durationSeconds, 1.0)
        assertTrue("still marked as without live times, so the recheck heals it", !r.hasLiveTraffic)
        val near = route(60.0, null)
        assertSame(near, TripTime.onPace(near, leftS = 20.0, leftM = 100.0))
    }
}
