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
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * A step the voice never says (a straight-on rename, `NavEngine.quiet`) does not hold back the
 * lines of the step after it: they are said at that step's own distances while the silent step is
 * still ahead (SPEC 4.6, Guidance). Held, a turn 250 m past a rename got one late line, an exit
 * with a rename inside its last two miles lost its two-mile line, and a start or a fork followed
 * by a rename lost its "Continue on" line. Davis fixture, a fix a second.
 */
class NavEngineQuietStepTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun pt(e: Double) = LatLng(lat, lng0 + e / mPerDegLng)

    @Before fun setUp() { NavStringsRegistry.setLocale(Locale.US) }
    @After fun reset() { TuneOverride.reader = null }

    /** A straight east-west line [end] meters long with [ms] on it. */
    private fun route(end: Double, ms: List<Maneuver>): Route {
        val poly = (0..(end / 10).toInt()).map { pt(it * 10.0) }
        return Route(poly, listOf(RouteLeg(end, end / 20.0, null, ms)), end, end / 20.0, null)
    }

    private fun drive(r: Route, mark: Double, speed: Double, start: NavState = NavState(), until: Double = r.distanceMeters - 50.0): List<Pair<Double, String>> {
        var st = start
        val said = ArrayList<Pair<Double, String>>()
        var m = 0.0
        while (m < until) {
            val (s, ev) = NavEngine.update(r, st, pt(m), imperial = true, speedMps = speed, bearingDeg = 90.0, cornerQuiet = true)
            st = s
            ev.filterIsInstance<NavEvent.Speak>().forEach { said += (mark - m) to it.text }
            if (st.arrived) break
            m += speed
        }
        return said
    }

    /** Covell Boulevard east, renamed to Russell Boulevard at [renameAt], left onto Oak Avenue at
     *  [turnAt], the end 300 m on. */
    private fun town(renameAt: Double, turnAt: Double) = route(
        turnAt + 300.0,
        listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Blvd", pt(0.0), renameAt, renameAt / 13.0, road = "Covell Blvd"),
            Maneuver(ManeuverType.STRAIGHT, "Continue onto Russell Blvd", pt(renameAt), turnAt - renameAt, (turnAt - renameAt) / 13.0, road = "Russell Blvd"),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Oak Ave", pt(turnAt), 300.0, 30.0, road = "Oak Ave"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", pt(turnAt + 300.0), 0.0, 0.0),
        ),
    )

    @Test fun `a turn just past a rename has its far and near lines`() {
        val turnAt = 1250.0
        val said = drive(town(turnAt - 250.0, turnAt), turnAt, 13.0).filter { "Oak" in it.second }
        assertEquals("$said", 2, said.size)
        val (far, near) = said
        // The far line at the far band, 455 m at 13 m/s, with its distance; the near line 9 s out.
        assertTrue("$said", far.first in 440.0..460.0)
        assertTrue("$said", far.second.startsWith("In "))
        assertTrue("$said", near.first in 100.0..125.0)
    }

    @Test fun `a turn past a rename says the same as one with no rename`() {
        val turnAt = 1250.0
        val plain = route(
            turnAt + 300.0,
            listOf(
                Maneuver(ManeuverType.DEPART, "Head east on Covell Blvd", pt(0.0), turnAt, turnAt / 13.0, road = "Covell Blvd"),
                Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Oak Ave", pt(turnAt), 300.0, 30.0, road = "Oak Ave"),
                Maneuver(ManeuverType.ARRIVE, "Arrive", pt(turnAt + 300.0), 0.0, 0.0),
            ),
        )
        val withRename = drive(town(turnAt - 250.0, turnAt), turnAt, 13.0).filter { "Oak" in it.second }
        val without = drive(plain, turnAt, 13.0).filter { "Oak" in it.second }
        assertEquals(without, withRename)
    }

    @Test fun `a drive started at a standstill says its continue line past a rename`() {
        // The rename 500 m in, the turn 2 km in: "Continue on Covell Blvd for ..." is due 100 to
        // 300 m in, while the rename is the step ahead.
        val said = drive(town(500.0, 2000.0), 2000.0, 13.0, start = NavState(startContinue = true), until = 400.0)
        assertTrue("$said", said.any { it.second.startsWith("Continue") })
    }

    @Test fun `an exit with a rename in its last two miles keeps its two-mile line`() {
        val exitWords = "Take exit 4 toward Covell Blvd"
        val exitSaid = "take exit 4 toward Covell Blvd"
        val exitAt = 9800.0
        val end = exitAt + 1000.0
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on the ramp", pt(0.0), 300.0, 15.0),
            Maneuver(ManeuverType.MERGE, "Merge onto I 80 East", pt(300.0), 8000.0, 270.0, ref = "I 80"),
            Maneuver(ManeuverType.STRAIGHT, "Continue onto I 80 East", pt(8300.0), exitAt - 8300.0, 50.0, ref = "I 80", road = "Yolo Causeway"),
            Maneuver(ManeuverType.RAMP_RIGHT, exitWords, pt(exitAt), 1000.0, 60.0, instructionNoRoad = exitWords),
            Maneuver(ManeuverType.ARRIVE, "Arrive", pt(end), 0.0, 0.0),
        )
        val said = drive(route(end, ms), exitAt, 30.0).filter { "exit 4" in it.second }
        assertEquals("$said", listOf("In 2 miles, $exitSaid", "In half a mile, $exitSaid", "Take exit 4"), said.map { it.second })
        assertTrue("$said", said[0].first in 3170.0..3200.0)
        assertTrue("$said", said[1].first in 820.0..850.0)
    }

    @Test fun `the voice prepares the lines of a turn past a rename`() {
        // As NavSession's prepare-ahead asks, from the step looked at past the quiet one.
        val turnAt = 1250.0
        val r = town(turnAt - 250.0, turnAt)
        var st = NavState()
        val prepared = HashSet<String>()
        val said = ArrayList<String>()
        var m = 0.0
        while (m < turnAt) {
            val from = if (st.aheadStep > st.stepIndex) st.aheadStep else st.stepIndex
            val spoken = if (from != st.stepIndex) st.aheadSpoken else st.spoken
            val toTurn = st.distanceToNextManeuver + if (from != st.stepIndex) NavEngine.gapAlong(r, st.stepIndex, from) else 0.0
            if (m > 0.0) prepared += NavEngine.upcomingPrompts(r, from, spoken, 13.0, imperial = true, toTurnM = toTurn, chainedStep = st.chainedStep, chainedStepBands = st.chainedBands, cornerQuiet = true)
            val (s, ev) = NavEngine.update(r, st, pt(m), imperial = true, speedMps = 13.0, bearingDeg = 90.0, cornerQuiet = true)
            st = s
            ev.filterIsInstance<NavEvent.Speak>().forEach { said += it.text }
            m += 13.0
        }
        val oak = said.filter { "Oak" in it }
        assertEquals("$said", 2, oak.size)
        oak.forEach { assertTrue("$it in $prepared", it in prepared) }
        // Asked at the start, with the rename and the turn both ahead, the far line is there too.
        val atStart = NavEngine.upcomingPrompts(r, 0, emptySet(), 13.0, imperial = true, cornerQuiet = true)
        assertTrue("${oak[0]} in $atStart", oak[0] in atStart)
    }

    @Test fun `the dial off waits for the rename as before`() {
        TuneOverride.reader = { key -> if (key == "lookPastQuiet") 0.0 else null }
        val turnAt = 1250.0
        val said = drive(town(turnAt - 250.0, turnAt), turnAt, 13.0).filter { "Oak" in it.second }
        assertTrue("$said", said.first().first < 290.0)
    }
}
