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
 * A drive's freeway exit as Google says it (NavEngine.earlyLine, exitFarM): "In 2 miles, ..." about
 * two miles out after a long stretch from where the freeway was joined, "In half a mile, ..." at
 * about half a mile, the exit's own line near the gore and nothing at it. I 80 east from the Davis
 * fixture toward Sacramento, a fix a second.
 */
class NavEngineExitCadenceTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun pt(e: Double) = LatLng(lat, lng0 + e / mPerDegLng)

    @Before fun setUp() { NavStringsRegistry.setLocale(Locale.US) }
    @After fun reset() {
        SpokenDetail.mode = SpokenDetail.Mode.FULL
        TuneOverride.reader = null
    }

    private val exitWords = "Take exit 4 toward Covell Blvd"
    private val exitSaid = "take exit 4 toward Covell Blvd"

    /** On-ramp at 0, the merge onto I 80 East at [mergeAt], exit 4 at [exitAt], the end 1 km on. */
    private fun freeway(mergeAt: Double, exitAt: Double): Route {
        val end = exitAt + 1000.0
        val poly = (0..(end / 10).toInt()).map { pt(it * 10.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on the ramp", pt(0.0), mergeAt, mergeAt / 15.0),
            Maneuver(ManeuverType.MERGE, "Merge onto I 80 East", pt(mergeAt), exitAt - mergeAt, (exitAt - mergeAt) / 30.0, ref = "I 80"),
            Maneuver(ManeuverType.RAMP_RIGHT, exitWords, pt(exitAt), 1000.0, 60.0, instructionNoRoad = exitWords),
            Maneuver(ManeuverType.ARRIVE, "Arrive", pt(end), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(end, end / 28.0, null, ms)), end, end / 28.0, null)
    }

    /** Drives [r] from [from] meters along with a fix a second at [speed] (m/s at meters along),
     *  quiet corners as on a drive unless [quiet] is off; each line with the meters left to
     *  [mark], and the state at the end. */
    private fun drive(
        r: Route, mark: Double, quiet: Boolean = true, from: Double = 0.0, start: NavState = NavState(),
        until: Double = r.distanceMeters - 50.0, speed: (Double) -> Double,
    ): Pair<List<Pair<Double, String>>, NavState> {
        var st = start
        val said = ArrayList<Pair<Double, String>>()
        var m = from
        while (m < until) {
            val v = speed(m)
            val (s, ev) = NavEngine.update(r, st, pt(m), imperial = true, speedMps = v, bearingDeg = 90.0, cornerQuiet = quiet)
            st = s
            ev.filterIsInstance<NavEvent.Speak>().forEach { said += (mark - m) to it.text }
            if (st.arrived) break
            m += v
        }
        return said to st
    }

    private fun exitLines(said: List<Pair<Double, String>>) = said.filter { "exit 4" in it.second }

    @Test fun `a long stretch says the exit two miles out, half a mile out and near the gore`() {
        val exitAt = 9800.0
        val (said, _) = drive(freeway(300.0, exitAt), exitAt) { m -> if (m < 300.0) 20.0 else 30.0 }
        val exit = exitLines(said)
        assertEquals("$said", 3, exit.size)
        val (early, far, near) = exit
        assertEquals("In 2 miles, $exitSaid", early.second)
        assertTrue("two-mile line ${early.first.toInt()} m out", early.first in 3170.0..3200.0)
        assertEquals("In half a mile, $exitSaid", far.second)
        assertTrue("half-mile line ${far.first.toInt()} m out", far.first in 820.0..850.0)
        assertEquals("Take exit 4", near.second)
        assertTrue("near line ${near.first.toInt()} m out", near.first in 270.0..300.0)
        // The merge said Google's continue line, well before the two-mile line, and nothing is said at the gore.
        val cont = said.first { it.second.startsWith("Continue on I 80") }
        assertEquals("Continue on I 80 for 6 miles", cont.second)
        assertTrue("$said", cont.first - early.first > 1500.0)
        assertTrue("$said", said.none { it.first < 100.0 && it.first > -100.0 })
    }

    @Test fun `at 75 mph the first line still says half a mile`() {
        // Before, the far band at 34 m/s was 1200 m: "In three quarters of a mile".
        val exitAt = 9800.0
        val (said, _) = drive(freeway(300.0, exitAt), exitAt) { m -> if (m < 300.0) 20.0 else 34.0 }
        val exit = exitLines(said)
        assertEquals("$said", listOf("In 2 miles, $exitSaid", "In half a mile, $exitSaid", "Take exit 4"), exit.map { it.second })
        assertTrue("$said", exit[1].first in 816.0..850.0)
    }

    @Test fun `a short stretch says only half a mile and near the gore`() {
        // 2.5 km from the merge to the exit: Google gave an exit a mile past the step before only
        // "In half a mile".
        val exitAt = 2800.0
        val (said, _) = drive(freeway(300.0, exitAt), exitAt) { m -> if (m < 300.0) 20.0 else 30.0 }
        val exit = exitLines(said)
        assertEquals("$said", listOf("In half a mile, $exitSaid", "Take exit 4"), exit.map { it.second })
        assertTrue("$said", exit[0].first in 820.0..850.0)
    }

    @Test fun `a stretch just under the rule has no two-mile line`() {
        val exitAt = 300.0 + NavEngine.EXIT_EARLY_STRETCH_M - 20.0
        val (said, _) = drive(freeway(300.0, exitAt), exitAt) { m -> if (m < 300.0) 20.0 else 30.0 }
        assertTrue("$said", said.none { it.second.startsWith("In 2 miles") })
        val (longer, _) = drive(freeway(300.0, exitAt + 40.0), exitAt + 40.0) { m -> if (m < 300.0) 20.0 else 30.0 }
        assertEquals("$longer", 1, longer.count { it.second.startsWith("In 2 miles") })
    }

    @Test fun `an exit right after the merge has its first line at half a mile`() {
        // The merge 300 m in, the exit 1.2 km past it.
        val exitAt = 1500.0
        val (said, _) = drive(freeway(300.0, exitAt), exitAt) { m -> if (m < 300.0) 20.0 else 30.0 }
        val exit = exitLines(said)
        assertTrue("$said", said.none { it.second.startsWith("In 2 miles") })
        assertEquals("$said", listOf("In half a mile, $exitSaid", "Take exit 4"), exit.map { it.second })
        assertTrue("$said", exit[0].first <= 850.0)
    }

    /** 30 m/s, braking from 1.2 km before the exit to a 4 m/s crawl 600 m before it. */
    private fun slowdown(exitAt: Double): (Double) -> Double = { m ->
        when {
            m < 300.0 -> 20.0
            m < exitAt - 1200.0 -> 30.0
            m < exitAt - 600.0 -> 30.0 - 26.0 * (m - (exitAt - 1200.0)) / 600.0
            else -> 4.0
        }
    }

    @Test fun `slow traffic before the exit keeps both lines where they were`() {
        val exitAt = 9800.0
        val (said, _) = drive(freeway(300.0, exitAt), exitAt, speed = slowdown(exitAt))
        val exit = exitLines(said)
        assertEquals("$said", listOf("In 2 miles, $exitSaid", "In half a mile, $exitSaid", "Take exit 4"), exit.map { it.second })
        // The held band (1050 m at 30 m/s) is capped at half a mile, not pulled in by the crawl.
        assertTrue("half-mile line ${exit[1].first.toInt()} m out", exit[1].first in 800.0..850.0)
        assertTrue("$said", exit[2].first <= 160.0)
    }

    @Test fun `a jam at the two-mile point goes without the two-mile line`() {
        val exitAt = 9800.0
        val (said, _) = drive(freeway(300.0, exitAt), exitAt) { m -> if (m < 300.0) 20.0 else if (m < exitAt - 3500.0) 30.0 else 8.0 }
        assertTrue("$said", said.none { it.second.startsWith("In 2 miles") })
        assertTrue("$said", exitLines(said).first().second.startsWith("In "))
    }

    @Test fun `the dials turn each rule off`() {
        val exitAt = 9800.0
        TuneOverride.reader = { key -> if (key == "exitEarly") 0.0 else null }
        val (noEarly, _) = drive(freeway(300.0, exitAt), exitAt) { m -> if (m < 300.0) 20.0 else 30.0 }
        assertEquals("$noEarly", listOf("In half a mile, $exitSaid", "Take exit 4"), exitLines(noEarly).map { it.second })
        TuneOverride.reader = { key -> if (key == "exitFarM") 0.0 else null }
        val (noCap, _) = drive(freeway(300.0, exitAt), exitAt) { m -> if (m < 300.0) 20.0 else 30.0 }
        // The speed's band again: 35 s at 30 m/s.
        assertEquals("$noCap", listOf("In 2 miles, $exitSaid", "In three quarters of a mile, $exitSaid", "Take exit 4"), exitLines(noCap).map { it.second })
        TuneOverride.reader = { key -> mapOf("exitEarlyM" to 2400.0, "exitFarM" to 1000.0)[key] }
        val (moved, _) = drive(freeway(300.0, exitAt), exitAt) { m -> if (m < 300.0) 20.0 else 30.0 }
        val lines = exitLines(moved)
        assertEquals("$moved", "In 1.5 miles, $exitSaid", lines[0].second)
        assertTrue("$moved", lines[0].first in 2370.0..2400.0)
        assertTrue("$moved", lines[1].first in 970.0..1000.0)
    }

    @Test fun `a walk or ride keeps its own cadence`() {
        val exitAt = 9800.0
        val (said, _) = drive(freeway(300.0, exitAt), exitAt, quiet = false) { m -> if (m < 300.0) 20.0 else 30.0 }
        assertTrue("$said", said.none { it.second.startsWith("In 2 miles") })
    }

    @Test fun `the brief voice keeps its one line`() {
        SpokenDetail.mode = SpokenDetail.Mode.BRIEF
        val exitAt = 9800.0
        val (said, _) = drive(freeway(300.0, exitAt), exitAt) { m -> if (m < 300.0) 20.0 else 30.0 }
        assertEquals("$said", 1, exitLines(said).size)
        assertTrue("$said", said.none { it.second.startsWith("In 2 miles") })
    }

    @Test fun `a town turn at speed is not an exit`() {
        // The same stretch ending in a right turn: no two-mile line, and the far line keeps its band.
        val exitAt = 9800.0
        val r = freeway(300.0, exitAt).let { r ->
            r.copy(legs = r.legs.map { leg ->
                leg.copy(maneuvers = leg.maneuvers.map { m ->
                    if (m.type == ManeuverType.RAMP_RIGHT) m.copy(type = ManeuverType.TURN_RIGHT, instruction = "Turn right onto Covell Blvd", road = "Covell Blvd", instructionNoRoad = "Turn right") else m
                })
            })
        }
        val (said, _) = drive(r, exitAt) { m -> if (m < 300.0) 20.0 else 30.0 }
        assertTrue("$said", said.none { it.second.startsWith("In 2 miles") })
        val first = said.first { "Covell" in it.second }
        assertTrue("$said", first.first > 1000.0)
    }

    @Test fun `a ramp off a road joined by a turn has no two-mile line`() {
        // A state route joined at a light, then the ramp off it: crossed at grade, no freeway.
        val exitAt = 9800.0
        val r = freeway(300.0, exitAt).let { r ->
            r.copy(legs = r.legs.map { leg ->
                leg.copy(maneuvers = leg.maneuvers.map { m ->
                    when (m.type) {
                        ManeuverType.MERGE -> m.copy(type = ManeuverType.TURN_RIGHT, instruction = "Turn right onto CA 113", road = "CA 113", instructionNoRoad = "Turn right")
                        ManeuverType.RAMP_RIGHT -> m.copy(instruction = "Take the ramp on the right toward I 80 East", instructionNoRoad = "Take the ramp on the right toward I 80 East")
                        else -> m
                    }
                })
            })
        }
        val (said, _) = drive(r, exitAt) { m -> if (m < 300.0) 15.0 else 30.0 }
        assertTrue("$said", said.none { it.second.startsWith("In 2 miles") })
        val ramp = said.filter { "ramp on the right" in it.second }
        assertEquals("$said", "In half a mile, take the ramp on the right toward I 80 East", ramp.first().second)
    }

    @Test fun `a route swapped in after the two-mile line does not say it again`() {
        val exitAt = 9800.0
        val route = freeway(300.0, exitAt)
        val (said, st) = drive(route, exitAt, until = exitAt - 3100.0) { m -> if (m < 300.0) 20.0 else 30.0 }
        assertEquals("$said", 1, said.count { it.second.startsWith("In 2 miles") })
        assertEquals(2, st.earlySaidStep)
        val car = st.traveledM
        val again = fromCar(car, exitAt)
        val carried = NavEngine.carrySaid(route, st, again, pt(car), NavState())
        assertEquals(1, carried.earlySaidStep)
        val (after, _) = drive(again, exitAt, from = car, start = carried, until = exitAt + 500.0) { 30.0 }
        assertEquals("$after", listOf("In half a mile, $exitSaid", "Take exit 4"), exitLines(after).map { it.second })
    }

    @Test fun `a route swapped in before the two-mile point keeps the line to come`() {
        // The re-check's route starts at the car 4 km before the exit: by itself too short a
        // stretch, but the route it replaced reached the exit by 9.5 km.
        val exitAt = 9800.0
        val route = freeway(300.0, exitAt)
        val (_, st) = drive(route, exitAt, until = exitAt - 4000.0) { m -> if (m < 300.0) 20.0 else 30.0 }
        val car = st.traveledM
        val again = fromCar(car, exitAt)
        val carried = NavEngine.carrySaid(route, st, again, pt(car), NavState())
        assertEquals(1, carried.earlyKeptStep)
        val (after, _) = drive(again, exitAt, from = car, start = carried, until = exitAt + 500.0) { 30.0 }
        assertEquals("$after", listOf("In 2 miles, $exitSaid", "In half a mile, $exitSaid", "Take exit 4"), exitLines(after).map { it.second })
        // Without the carry the short route says no two-mile line.
        val (fresh, _) = drive(again, exitAt, from = car, until = exitAt + 500.0) { 30.0 }
        assertTrue("$fresh", fresh.none { it.second.startsWith("In 2 miles") })
    }

    /** A re-check's route from the car at [car] down the same line. */
    private fun fromCar(car: Double, exitAt: Double): Route {
        val end = exitAt + 1000.0
        val poly = (0..((end - car) / 10).toInt()).map { pt(car + it * 10.0) }
        return Route(
            poly,
            listOf(RouteLeg(end - car, 100.0, null, listOf(
                Maneuver(ManeuverType.DEPART, "Head east on I 80", pt(car), exitAt - car, 50.0, road = "I 80"),
                Maneuver(ManeuverType.RAMP_RIGHT, exitWords, pt(exitAt), 1000.0, 60.0, instructionNoRoad = exitWords),
                Maneuver(ManeuverType.ARRIVE, "Arrive", pt(end), 0.0, 0.0),
            ))),
            end - car, 100.0, null,
        )
    }

    @Test fun `a resume inside the two-mile line takes it as said`() {
        val exitAt = 9800.0
        val route = freeway(300.0, exitAt)
        val (_, st) = drive(route, exitAt, until = 5000.0) { m -> if (m < 300.0) 20.0 else 30.0 }
        val resumed = NavEngine.resumedAt(route, st, exitAt - 3300.0, 30.0)
        assertEquals(2, resumed.earlySaidStep)
        val (after, _) = drive(route, exitAt, from = exitAt - 3300.0, start = resumed) { 30.0 }
        assertTrue("$after", after.none { it.second.startsWith("In 2 miles") })
    }

    @Test fun `the voice prepares the two-mile line ahead`() {
        val exitAt = 9800.0
        val route = freeway(300.0, exitAt)
        val ahead = NavEngine.upcomingPrompts(route, 2, emptySet(), 30.0, imperial = true, toTurnM = 5000.0, cornerQuiet = true)
        assertTrue("$ahead", "In 2 miles, $exitSaid" in ahead)
        assertTrue("$ahead", "In half a mile, $exitSaid" in ahead)
        val said = NavEngine.upcomingPrompts(route, 2, emptySet(), 30.0, imperial = true, toTurnM = 2000.0, cornerQuiet = true, earlySaidStep = 2)
        assertTrue("$said", said.none { it.startsWith("In 2 miles") })
        assertTrue("$said", "In half a mile, $exitSaid" in said)
    }

    @Test fun `metric says the kilometers`() {
        val exitAt = 9800.0
        var st = NavState()
        val said = ArrayList<String>()
        var m = 0.0
        val r = freeway(300.0, exitAt)
        while (m < exitAt) {
            val v = if (m < 300.0) 20.0 else 30.0
            val (s, ev) = NavEngine.update(r, st, pt(m), imperial = false, speedMps = v, bearingDeg = 90.0, cornerQuiet = true)
            st = s
            ev.filterIsInstance<NavEvent.Speak>().forEach { said += it.text }
            m += v
        }
        assertTrue("$said", "In 3 kilometers, $exitSaid" in said)
        assertTrue("$said", "In 850 meters, $exitSaid" in said)
    }
}
