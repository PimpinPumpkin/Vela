package app.vela.core.nav

import app.vela.core.config.TuneOverride
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * A trip out to a stop and back the same way, cut at its stop (`StopLegs`): each leg's steps are
 * placed on that leg's stretch of the line (SPEC 4.6, Progress and off route, dial `stepsByLeg`).
 * The step lengths (dial `stepsByLength`) place this route too, so the old behavior is both dials
 * off. Davis fixture, drawn in meters north and east.
 */
class StepsByLegTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun p(n: Double, e: Double) = LatLng(lat + n / 111_320.0, lng0 + e / mPerDegLng)

    @After fun reset() {
        TuneOverride.reader = null
        NavStringsRegistry.setLocale(Locale.US)
    }

    private val lane = 3.0
    private val bothOff: (String) -> Double? = { key -> if (key == "stepsByLeg" || key == "stepsByLength") 0.0 else null }
    private val stopE = 300.0
    private val junction = p(300.0, 0.0)
    private val stopPin = p(300.0, stopE)

    /**
     * North 300 m to a junction, right for 300 m to the stop, and back: left at the junction and
     * south to the start. Each way runs on its own side of the road, as Google's line does, and both
     * turns sit on the junction's middle, as the open router's steps do: the left turn back cuts
     * nearer the middle than the right turn out, so the right turn's point is nearer the way back.
     * One leg per stretch, the stop's arrival and departure dropped and the departure's meters given
     * to the step before, as `StopLegs.join` makes it. A new object each call: the engine keeps one
     * route's placement by identity.
     */
    private fun outAndBack(): Route {
        val out = listOf(p(0.0, lane), p(300.0 - lane, lane), p(300.0 - lane, stopE), p(300.0, stopE))
        val back = listOf(p(300.0, stopE), p(300.0 + lane, stopE), p(300.0 + lane, -lane), p(0.0, -lane))
        val outM = RouteProjection.cumulative(out).last()
        val backM = RouteProjection.cumulative(back).last()
        val line = out + back.drop(1)
        fun man(type: ManeuverType, text: String, at: LatLng, d: Double) = Maneuver(type, text, at, d, d / 10.0)
        return Route(
            polyline = line,
            legs = listOf(
                RouteLeg(outM, outM / 10.0, null, listOf(
                    man(ManeuverType.DEPART, "Head north", line.first(), 300.0),
                    man(ManeuverType.TURN_RIGHT, "Turn right", junction, (outM - 300.0) + (backM - 300.0)),
                )),
                RouteLeg(backM, backM / 10.0, null, listOf(
                    man(ManeuverType.TURN_LEFT, "Turn left", junction, 300.0),
                    man(ManeuverType.ARRIVE, "Arrive", line.last(), 0.0),
                )),
            ),
            distanceMeters = outM + backM, durationSeconds = (outM + backM) / 10.0, durationInTrafficSeconds = null,
        )
    }

    /** On the whole line, nearest past the step before, the right turn out lands on the way back,
     *  past the stop; leg by leg it sits at the junction on the way out, and the left turn back at
     *  the junction on the way back. */
    @Test fun eachTurnIsPlacedOnItsOwnPass() {
        val r = outAndBack()
        val cum = RouteProjection.cumulative(r.polyline)
        val stopM = r.legs[0].distanceMeters
        val whole = NavEngine.placeSteps(r, cum, byLeg = false, byLength = false)
        assertEquals("on the whole line the right turn is counted on the way back, past the stop at $stopM", 903.0, whole[1], 4.0)
        val placed = NavEngine.placeSteps(r, cum)
        assertEquals(0.0, placed[0], 0.5)
        assertEquals("the right turn at the junction on the way out", 300.0 - lane, placed[1], 1.0)
        assertTrue("the left turn on the way back, at ${placed[2]}", placed[2] > stopM && placed[2] < stopM + stopE + 2 * lane + 1.0)
        assertEquals(cum.last(), placed[3], 0.5)
        // With the leg dial off the step lengths still put the right turn on the way out.
        TuneOverride.reader = { key -> if (key == "stepsByLeg") 0.0 else null }
        assertEquals(300.0 - lane, NavEngine.placeSteps(r, cum)[1], 1.0)
        // Both dials off place it on the whole line again.
        TuneOverride.reader = bothOff
        assertTrue(NavEngine.placeSteps(r, cum).contentEquals(whole))
    }

    /** A route of one leg is placed on the whole line either way. */
    @Test fun oneLegIsPlacedOnTheWholeLine() {
        val r = outAndBack()
        val one = r.copy(legs = listOf(RouteLeg(r.distanceMeters, r.durationSeconds, null, r.maneuvers)))
        val cum = RouteProjection.cumulative(one.polyline)
        assertTrue(NavEngine.placeSteps(one, cum, byLeg = true).contentEquals(NavEngine.placeSteps(one, cum, byLeg = false)))
    }

    private class Drive(val said: List<Pair<Double, String>>, val stopFirstAt: List<Double>, val toTurnAt200: Double, val stepAt200: Int)

    /** Drives [r] at 10 m/s down its line with the stop handed to the engine as `NavSession` hands
     *  it, until the car is [NavSession.STOP_ARRIVE_TOL_M] short of its mark. Each line with how far
     *  in it was said, where the card showed the stop instead of the step, and the step and its
     *  distance 200 m in, on the way out. */
    private fun drive(r: Route): Drive {
        val cum = RouteProjection.cumulative(r.polyline)
        val total = cum.last()
        val mark = NavEngine.stopMarks(r, listOf(stopPin))[0]!!
        val said = ArrayList<Pair<Double, String>>()
        val stopFirst = ArrayList<Double>()
        var toTurn = Double.NaN
        var stepAt = -1
        var st = NavState()
        var passed = false
        var m = 0.0
        while (m <= total - 40.0) {
            val here = RouteProjection.pointAt(r.polyline, cum, m)
            val ahead = RouteProjection.pointAt(r.polyline, cum, minOf(total, m + 5.0))
            val brg = Math.toDegrees(Math.atan2((ahead.lng - here.lng) * Math.cos(Math.toRadians(here.lat)), ahead.lat - here.lat)).let { (it + 360.0) % 360.0 }
            val stop = if (!passed) StopAhead(mark, "the stop", holdsNext = true) else null
            val (s, ev) = NavEngine.update(r, st, here, speedMps = 10.0, bearingDeg = brg, stop = stop, cornerQuiet = true)
            st = s
            if (!passed && st.traveledM >= mark - NavSession.STOP_ARRIVE_TOL_M) passed = true
            if (st.stopFirstM >= 0.0 && m < mark - NavSession.STOP_ARRIVE_TOL_M) stopFirst += m
            if (m == 200.0) { toTurn = st.distanceToNextManeuver; stepAt = st.stepIndex }
            ev.filterIsInstance<NavEvent.Speak>().forEach { said += m to it.text.lowercase(Locale.US) }
            m += 10.0
        }
        return Drive(said, stopFirst, toTurn, stepAt)
    }

    /** Leg by leg: the right turn is said on the way out, before the junction, and the card has
     *  the turn, not the stop, until the junction (past it, the left turn back waits for the stop);
     *  on the way back the junction is a left. */
    @Test fun theWayOutSaysItsTurn() {
        NavStringsRegistry.setLocale(Locale.US)
        val r = outAndBack()
        val stopM = r.legs[0].distanceMeters
        val d = drive(r)
        assertEquals(1, d.stepAt200)
        assertEquals("200 m in, the turn is 97 m on", 97.0, d.toTurnAt200, 5.0)
        assertTrue(d.said.toString(), d.said.any { (m, t) -> "right" in t && m < 300.0 })
        assertTrue(d.said.toString(), d.said.none { (m, t) -> "right" in t && m > stopM })
        assertTrue(d.said.toString(), d.said.any { (m, t) -> "left" in t && m > stopM && m < stopM + stopE })
        assertTrue("the card showed the stop at ${d.stopFirstAt}", d.stopFirstAt.none { it < 250.0 })
    }

    /** Both dials off is the whole line again: nothing is said on the way out, the card shows the
     *  stop the whole way, and the junction on the way back is said as the right turn. */
    @Test fun withTheDialsOffTheWayOutHasNoTurn() {
        NavStringsRegistry.setLocale(Locale.US)
        TuneOverride.reader = bothOff
        val r = outAndBack()
        val stopM = r.legs[0].distanceMeters
        val d = drive(r)
        assertTrue("200 m in, the turn is ${d.toTurnAt200} m on", d.toTurnAt200 > 600.0)
        assertTrue(d.said.toString(), d.said.none { (m, t) -> "right" in t && m < 300.0 })
        assertTrue(d.said.toString(), d.said.any { (m, t) -> "right" in t && m > stopM })
        assertTrue("the card showed the stop from the start", d.stopFirstAt.isNotEmpty() && d.stopFirstAt.first() <= 10.0)
    }

    /** `StepFit` checks each turn where the engine places it. Leg by leg the right turn out is on
     *  its bend and kept; on the whole line, nearest past the step before, it was looked for on the
     *  way back, where the line bends left, and dropped. */
    @Test fun stepFitKeepsTheTurnOut() {
        assertEquals(false, StepFit.fit(outAndBack()).changed)
        TuneOverride.reader = bothOff
        assertTrue(StepFit.fit(outAndBack()).route.maneuvers.none { it.type == ManeuverType.TURN_RIGHT })
    }
}
