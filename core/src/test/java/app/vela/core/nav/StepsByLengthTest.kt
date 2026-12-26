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
 * A route of one leg that drives a road twice: each step is scored from where the step lengths put
 * it (SPEC 4.6, Progress and off route, dial `stepsByLength`). Davis fixture, drawn in meters north
 * and east.
 */
class StepsByLengthTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun p(n: Double, e: Double) = LatLng(lat + n / 111_320.0, lng0 + e / mPerDegLng)

    @After fun reset() {
        TuneOverride.reader = null
        NavStringsRegistry.setLocale(Locale.US)
    }

    private val lane = 3.0
    private val junction = p(300.0, 0.0)

    private val uTurnLine = listOf(
        p(0.0, lane), p(300.0 - lane, lane), p(300.0 - lane, 400.0),
        p(300.0 + lane, 400.0), p(300.0 + lane, -lane), p(0.0, -lane),
    )
    private val uTurnCum = RouteProjection.cumulative(uTurnLine)

    /** Where each step is on the line: the start, the way out's corner, the U-turn's middle, the
     *  junction's middle on the way back (400 of the 403 m west), the end. */
    private val uTurnAt = uTurnCum.let { c -> listOf(0.0, c[1], (c[2] + c[3]) / 2, c[3] + (c[4] - c[3]) * 400.0 / 403.0, c.last()) }

    private fun man(type: ManeuverType, text: String, at: LatLng, d: Double) = Maneuver(type, text, at, d, d / 10.0)

    /**
     * North 300 m to a junction, right for 400 m, a U-turn, back west and left at the junction, south
     * to the start: one leg, as the open router answers a U-turn. Each way runs on its own side of
     * the road and both turns sit on the junction's middle, so the right turn's point is nearer the
     * way back (3 m) than the way out (4.2 m). Each step's length is the meters to the next along
     * the line, times [lengths]. A new object each call: the engine keeps one route's placement by
     * identity.
     */
    private fun uTurnRoute(lengths: Double = 1.0): Route {
        val line = uTurnLine
        val total = uTurnCum.last()
        val d = uTurnAt.zipWithNext { a, b -> (b - a) * lengths } + 0.0
        val ms = listOf(
            man(ManeuverType.DEPART, "Head north", line.first(), d[0]),
            man(ManeuverType.TURN_RIGHT, "Turn right", junction, d[1]),
            man(ManeuverType.UTURN, "Make a U-turn", p(300.0, 400.0), d[2]),
            man(ManeuverType.TURN_LEFT, "Turn left", junction, d[3]),
            man(ManeuverType.ARRIVE, "Arrive", line.last(), d[4]),
        )
        return Route(polyline = line, legs = listOf(RouteLeg(total, total / 10.0, null, ms)), distanceMeters = total, durationSeconds = total / 10.0, durationInTrafficSeconds = null)
    }

    /** Placed nearest past the step before, the right turn out is counted on the way back and the
     *  U-turn and the left turn pile up behind it; by the lengths each step is on its own pass. */
    @Test fun eachStepOfOneLegIsPlacedOnItsOwnPass() {
        val r = uTurnRoute()
        val cum = RouteProjection.cumulative(r.polyline)
        val old = NavEngine.placeSteps(r, cum, byLength = false)
        assertTrue("nearest past the depart, the right turn is on the way back, at ${old[1]}", old[1] > uTurnAt[3] - 1.0)
        assertTrue("the U-turn behind it at ${old[2]}", old[2] >= old[1])
        val now = NavEngine.placeSteps(r, cum)
        for (k in uTurnAt.indices) assertEquals("step $k", uTurnAt[k], now[k], 0.5)
        assertEquals("the right turn at the junction on the way out", 297.0, now[1], 1.0)
        // Leg by leg changes nothing on a route of one leg.
        assertTrue(NavEngine.placeSteps(r, cum, byLeg = false).contentEquals(now))
        // The dial off places it nearest past the step before again.
        TuneOverride.reader = { key -> if (key == "stepsByLength") 0.0 else null }
        assertTrue(NavEngine.placeSteps(r, cum).contentEquals(old))
    }

    /** Lengths a fifth short of the line (another router's meters) are scaled to it. */
    @Test fun lengthsThatMissTheLineAreScaledToIt() {
        val r = uTurnRoute(lengths = 0.8)
        val now = NavEngine.placeSteps(r, RouteProjection.cumulative(r.polyline))
        for (k in uTurnAt.indices) assertEquals("step $k", uTurnAt[k], now[k], 0.5)
    }

    /** Steps with no lengths, or lengths that add up to under half the line, are placed nearest
     *  past the step before. */
    @Test fun withoutLengthsThatFitTheLineTheStepsArePlacedAsBefore() {
        for (k in listOf(0.0, 0.3)) {
            val r = uTurnRoute(lengths = k)
            val cum = RouteProjection.cumulative(r.polyline)
            assertTrue("lengths x$k", NavEngine.placeSteps(r, cum).contentEquals(NavEngine.placeSteps(r, cum, byLength = false)))
        }
        // The slack dial opened to the whole line's length takes the 0.3 lengths, scaled.
        TuneOverride.reader = { key -> if (key == "stepsByLengthSlack") 1.0 else null }
        val r = uTurnRoute(lengths = 0.3)
        assertEquals(uTurnAt[1], NavEngine.placeSteps(r, RouteProjection.cumulative(r.polyline))[1], 0.5)
    }

    /**
     * East 500 m, right onto a loop ramp that turns round under the road and comes out heading
     * north 50 m back, then right. The ramp's mouth is 50 m from the road north of it, and the merge
     * 70 m from the road it left: every step has one pass near it. Lengths 20% long and short in
     * turn put each step's anchor up to 140 m off, and no step moves.
     */
    @Test fun aLoopRampWithLengthsOffKeepsEveryStep() {
        val loop = listOf(p(0.0, 500.0), p(-10.0, 520.0), p(-40.0, 535.0), p(-80.0, 530.0), p(-100.0, 500.0), p(-95.0, 465.0), p(-70.0, 450.0))
        val line = listOf(p(0.0, 0.0)) + loop + listOf(p(0.0, 450.0), p(300.0, 450.0), p(300.0, 700.0))
        val cum = RouteProjection.cumulative(line)
        val at = listOf(0.0, cum[1], cum[loop.size], cum[loop.size + 2], cum.last())
        val off = listOf(1.2, 0.8, 1.2, 0.8)
        val d = at.zipWithNext { a, b -> b - a }.mapIndexed { i, x -> x * off[i] } + 0.0
        val ms = listOf(
            man(ManeuverType.DEPART, "Head east", line.first(), d[0]),
            man(ManeuverType.RAMP_RIGHT, "Take the ramp", p(0.0, 500.0), d[1]),
            man(ManeuverType.MERGE, "Merge", p(-70.0, 450.0), d[2]),
            man(ManeuverType.TURN_RIGHT, "Turn right", p(300.0, 450.0), d[3]),
            man(ManeuverType.ARRIVE, "Arrive", line.last(), d[4]),
        )
        val r = Route(polyline = line, legs = listOf(RouteLeg(cum.last(), cum.last() / 10.0, null, ms)), distanceMeters = cum.last(), durationSeconds = cum.last() / 10.0, durationInTrafficSeconds = null)
        val now = NavEngine.placeSteps(r, cum)
        val old = NavEngine.placeSteps(r, cum, byLength = false)
        for (k in at.indices) {
            assertEquals("step $k", at[k], now[k], 0.5)
            assertEquals("step $k", old[k], now[k], 0.01)
        }
    }

    private class Drive(val said: List<Pair<Double, String>>, val toTurnAt200: Double, val stepAt200: Int)

    /** Drives [r] at 10 m/s down its line: each line with how far in it was said, and the step and
     *  its distance 200 m in. */
    private fun drive(r: Route): Drive {
        val cum = RouteProjection.cumulative(r.polyline)
        val total = cum.last()
        val said = ArrayList<Pair<Double, String>>()
        var toTurn = Double.NaN
        var stepAt = -1
        var st = NavState()
        var m = 0.0
        while (m <= total - 40.0) {
            val here = RouteProjection.pointAt(r.polyline, cum, m)
            val ahead = RouteProjection.pointAt(r.polyline, cum, minOf(total, m + 5.0))
            val brg = Math.toDegrees(Math.atan2((ahead.lng - here.lng) * Math.cos(Math.toRadians(here.lat)), ahead.lat - here.lat)).let { (it + 360.0) % 360.0 }
            val (s, ev) = NavEngine.update(r, st, here, speedMps = 10.0, bearingDeg = brg, cornerQuiet = true)
            st = s
            if (m == 200.0) { toTurn = st.distanceToNextManeuver; stepAt = st.stepIndex }
            ev.filterIsInstance<NavEvent.Speak>().forEach { said += m to it.text.lowercase(Locale.US) }
            m += 10.0
        }
        return Drive(said, toTurn, stepAt)
    }

    /** The right turn is said on the way out and the card counts down to it; the left turn is said
     *  on the way back. With the dial off the way out has no turn: the card counts to the junction
     *  on the way back and the right turn is said there. */
    @Test fun theWayOutSaysItsTurn() {
        NavStringsRegistry.setLocale(Locale.US)
        val d = drive(uTurnRoute())
        assertEquals(1, d.stepAt200)
        assertEquals("200 m in, the turn is 97 m on", 97.0, d.toTurnAt200, 5.0)
        assertTrue(d.said.toString(), d.said.any { (m, t) -> "right" in t && m < 300.0 })
        assertTrue(d.said.toString(), d.said.none { (m, t) -> "right" in t && m > uTurnAt[2] })
        assertTrue(d.said.toString(), d.said.any { (m, t) -> "left" in t && m > uTurnAt[2] && m < uTurnAt[3] })

        TuneOverride.reader = { key -> if (key == "stepsByLength") 0.0 else null }
        val off = drive(uTurnRoute())
        assertTrue("200 m in, the turn is ${off.toTurnAt200} m on", off.toTurnAt200 > 600.0)
        assertTrue(off.said.toString(), off.said.none { (m, t) -> "right" in t && m < 300.0 })
    }

    /** `StepFit` checks each turn where the engine places it: by the lengths no turn is off its
     *  bend; placed nearest past the step before, the right turn is looked for on the way back. */
    @Test fun stepFitKeepsTheTurnOut() {
        assertEquals(false, StepFit.fit(uTurnRoute()).changed)
        TuneOverride.reader = { key -> if (key == "stepsByLength") 0.0 else null }
        assertTrue(StepFit.fit(uTurnRoute()).changed)
    }
}
