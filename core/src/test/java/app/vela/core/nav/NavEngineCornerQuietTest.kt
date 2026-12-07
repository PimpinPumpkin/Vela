package app.vela.core.nav

import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.distanceTo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * A drive's town turns in Google's rhythm (NavEngine.update's cornerQuiet): a far line with its
 * distance, a near line with none, and nothing at the corner. The near line names a turn close after
 * in a sentence of its own without its street ("Then you'll turn right"), and that turn's own line
 * comes once the corner is made. Davis fixture, metric, 10 m/s.
 */
class NavEngineCornerQuietTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun pt(e: Double, n: Double) = LatLng(lat + n / 111_320.0, lng0 + e / mPerDegLng)

    @Before fun setUp() { NavStringsRegistry.setLocale(Locale.US) }
    @After fun reset() { SpokenDetail.mode = SpokenDetail.Mode.FULL }

    /** East 1500 m, [type] onto North Road, north [northM], then (with [second]) a right onto Elm
     *  Street and east 400 m. */
    private fun route(type: ManeuverType = ManeuverType.TURN_LEFT, northM: Double = 500.0, second: Boolean = false): Route {
        val east = (0..150).map { pt(it * 10.0, 0.0) }
        val north = (1..(northM / 10).toInt()).map { pt(1500.0, it * 10.0) }
        val east2 = if (second) (1..40).map { pt(1500.0 + it * 10.0, northM) } else emptyList()
        val poly = east + north + east2
        val ms = buildList {
            add(Maneuver(ManeuverType.DEPART, "Head east", poly.first(), 1500.0, 150.0))
            val first = when (type) {
                ManeuverType.RAMP_RIGHT -> "Take the ramp on the right toward I 80 East"
                else -> "Turn left onto North Road"
            }
            add(Maneuver(type, first, pt(1500.0, 0.0), northM, northM / 10, road = "North Road", instructionNoRoad = "Turn left"))
            if (second) add(Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto Elm Street", pt(1500.0, northM), 400.0, 40.0, road = "Elm Street", instructionNoRoad = "Turn right"))
            add(Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0))
        }
        val d = poly.zipWithNext { a, b -> a.distanceTo(b) }.sum()
        return Route(poly, listOf(RouteLeg(d, d / 10, null, ms)), d, d / 10, null)
    }

    /** Drives [r] at 10 m/s along its line, a fix every 5 m; each line with the meters driven. */
    private fun drive(r: Route, quiet: Boolean, start: Boolean = false, speed: Double = 10.0): List<Pair<Double, String>> {
        var st = NavState(startContinue = start)
        val said = ArrayList<Pair<Double, String>>()
        val poly = r.polyline
        val cum = RouteProjection.cumulative(poly)
        var m = 0.0
        while (m <= cum.last() - 30.0) {
            val here = RouteProjection.pointAt(poly, cum, m)
            val ahead = RouteProjection.pointAt(poly, cum, m + 5.0)
            val brg = Math.toDegrees(Math.atan2((ahead.lng - here.lng) * mPerDegLng, (ahead.lat - here.lat) * 111_320.0)).let { (it + 360) % 360 }
            val (s, ev) = NavEngine.update(r, st, here, speedMps = speed, bearingDeg = brg, cornerQuiet = quiet)
            st = s
            ev.filterIsInstance<NavEvent.Speak>().forEach { said += m to it.text }
            if (st.arrived) break
            m += 5.0
        }
        return said
    }

    @Test fun `a town turn says a far and a near line and nothing at the corner`() {
        val quiet = drive(route(), quiet = true)
        val turnLines = quiet.filter { "North Road" in it.second }
        assertEquals("$quiet", listOf("In 400 meters, Turn left onto North Road", "Turn left onto North Road"), turnLines.map { it.second })
        assertTrue("$quiet", quiet.none { it.first in 1460.0..1530.0 })
        // Without it (walking, cycling) the line at the turn stays.
        val loud = drive(route(), quiet = false)
        assertTrue("$loud", loud.any { it.second == "Turn left onto North Road" && it.first > 1450.0 })
    }

    @Test fun `the near line names a turn close after, and that turn speaks once the corner is made`() {
        val said = drive(route(northM = 100.0, second = true), quiet = true)
        val near = said.first { it.second.startsWith("Turn left onto North Road") }.second
        assertEquals("Turn left onto North Road. Then you'll turn right", near)
        // As Google's, the far line says the turn alone; the "then" is on the near line only.
        assertEquals("In 400 meters, Turn left onto North Road", said.first { it.second.startsWith("In 400") }.second)
        // Nothing inside either corner: from 30 m before the first to 15 m past it, and from 25 m
        // before the second.
        assertTrue("$said", said.none { it.first in 1470.0..1514.0 })
        assertTrue("$said", said.none { it.first in 1575.0..1610.0 })
        // The second turn's own line comes after the first corner, before its own.
        val own = said.filter { it.second.contains("Turn right onto Elm Street") && !it.second.contains("North Road") }
        assertEquals("$said", 1, own.size)
        assertTrue("$said", own[0].first in 1515.0..1575.0)
    }

    @Test fun `a town turn 300 m after another is not its then, and its first line says how far`() {
        val said = drive(route(northM = 300.0, second = true), quiet = true)
        assertEquals("$said", listOf("In 400 meters, Turn left onto North Road", "Turn left onto North Road"),
            said.filter { "North Road" in it.second }.map { it.second })
        assertTrue("$said", said.none { "Then" in it.second && "turn right" in it.second })
        val own = said.filter { "Elm Street" in it.second }
        assertEquals("$said", listOf("In 280 meters, Turn right onto Elm Street", "Turn right onto Elm Street"), own.map { it.second })
        assertTrue("$said", own[0].first in 1515.0..1530.0)
    }

    @Test fun `a town turn 150 m after another is still its then`() {
        val said = drive(route(northM = 150.0, second = true), quiet = true)
        assertTrue("$said", said.any { it.second == "Turn left onto North Road. Then you'll turn right" })
    }

    @Test fun `one line for far and near keeps its distance`() {
        // The near band, under 8 s on, counts as said by the line just past the corner.
        val said = drive(route(northM = 230.0, second = true), quiet = true, speed = 15.0)
        val own = said.filter { "Elm Street" in it.second }
        assertEquals("$said", 1, own.size)
        assertTrue("$said", own[0].second.startsWith("In 2") && own[0].second.endsWith("meters, Turn right onto Elm Street"))
    }

    @Test fun `a town turn's near line comes about 9 s out, not at 150 m`() {
        // 12.5 m/s (28 mph): the near line at 110 m, where the 150 m floor said it 12 s early.
        val said = drive(route(), quiet = true, speed = 12.5)
        val near = said.single { it.second == "Turn left onto North Road" }
        assertTrue("$said", near.first in 1385.0..1395.0)
        // At 230 m on at 10 m/s the far line is 12 s before the near one, so both are said.
        val two = drive(route(northM = 230.0, second = true), quiet = true).filter { "Elm Street" in it.second }
        assertEquals("$two", listOf("In 210 meters, Turn right onto Elm Street", "Turn right onto Elm Street"), two.map { it.second })
        assertTrue("$two", two[1].first in 1635.0..1645.0)
        // A crawl still hears it with time to spare.
        assertEquals(60.0, NavEngine.townNearBand(3.0), 0.0)
        // Walking and cycling keep the 150 m near band.
        val walk = drive(route(), quiet = false, speed = 1.4)
        assertTrue("$walk", walk.any { it.second == "In 150 meters, Turn left onto North Road" && it.first in 1345.0..1355.0 })
    }

    @Test fun `the voice prepares the lines of a town turn too far on to be a then`() {
        val r = route(northM = 300.0, second = true)
        val lines = NavEngine.upcomingPrompts(r, fromStep = 1, spoken = emptySet(), speedMps = 10.0, imperial = false, nearestFirst = false, cornerQuiet = true)
        assertTrue("$lines", "Turn left onto North Road" in lines && lines.none { "Then you'll turn right" in it })
        // What the drive says for that turn is among the lines made ready.
        val close = route(northM = 230.0, second = true)
        val one = NavEngine.upcomingPrompts(close, fromStep = 1, spoken = emptySet(), speedMps = 10.0, imperial = false, nearestFirst = false, cornerQuiet = true)
        drive(r, quiet = true).filter { "Elm Street" in it.second }.forEach { assertTrue("${it.second} in $lines", it.second in lines) }
        drive(close, quiet = true).filter { "Elm Street" in it.second }.forEach { assertTrue("${it.second} in $one", it.second in one) }
    }

    @Test fun `a ramp says Google's two lines too and nothing at the turn`() {
        val said = drive(route(type = ManeuverType.RAMP_RIGHT), quiet = true)
        val ramp = said.filter { "ramp" in it.second }
        assertEquals("$said", listOf("In 400 meters, Take the ramp on the right toward I 80 East", "Take the ramp on the right"), ramp.map { it.second })
        assertTrue("$said", said.none { it.first in 1460.0..1530.0 })
    }

    @Test fun `the voice prepares the near line with the turn after, not a line at the corner`() {
        val r = route(northM = 100.0, second = true)
        val lines = NavEngine.upcomingPrompts(r, fromStep = 1, spoken = emptySet(), speedMps = 10.0, imperial = false, nearestFirst = false, cornerQuiet = true)
        // The far line, then the near line with no distance and the turn after: nothing else
        // names North Road, so nothing is prepared for the corner.
        assertEquals("$lines", listOf("In 400 meters, Turn left onto North Road", "Turn left onto North Road. Then you'll turn right"),
            lines.filter { "North Road" in it }.distinct())
    }

    @Test fun `a town turn named on the line at a fork just before it still gets its own line`() {
        // East 1000 m, keep slight left (a bend 20 degrees north of east) for 44 m, a left onto
        // Oak Avenue, north 400 m.
        val bend = 20.0 * Math.PI / 180
        val east = (0..100).map { pt(it * 10.0, 0.0) }
        val fork = (1..4).map { pt(1000.0 + it * 11.0 * Math.cos(bend), it * 11.0 * Math.sin(bend)) }
        val corner = fork.last()
        val cE = (corner.lng - lng0) * mPerDegLng
        val cN = (corner.lat - lat) * 111_320.0
        val north = (1..40).map { pt(cE, cN + it * 10.0) }
        val poly = east + fork + north
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", poly.first(), 1000.0, 100.0),
            Maneuver(ManeuverType.FORK_LEFT, "Keep slight left", pt(1000.0, 0.0), 44.0, 5.0),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Oak Avenue", corner, 400.0, 40.0, road = "Oak Avenue", instructionNoRoad = "Turn left"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        val d = poly.zipWithNext { a, b -> a.distanceTo(b) }.sum()
        val said = drive(Route(poly, listOf(RouteLeg(d, d / 10, null, ms)), d, d / 10, null), quiet = true)
        val own = said.filter { "Oak Avenue" in it.second && "Keep" !in it.second && !it.second.startsWith("In 400") }
        assertTrue("$said", own.any { it.first >= 975.0 })
    }

    @Test fun `a turn close after a corner is said once at most, and not into the corner`() {
        // East 1500 m, left onto North Road, right into a lot [gap] m on, arrive 50 m on. Slowed
        // through the corners as a car is: 9 m/s, 5 m/s within 15 m of a turn.
        for (gap in listOf(25.0, 32.0, 39.0, 45.0, 60.0)) {
            val east = (0..150).map { pt(it * 10.0, 0.0) }
            val north = (1..gap.toInt()).map { pt(1500.0, it.toDouble()) }
            val east2 = (1..50).map { pt(1500.0 + it, gap) }
            val poly = east + north + east2
            val ms = listOf(
                Maneuver(ManeuverType.DEPART, "Head east", poly.first(), 1500.0, 150.0),
                Maneuver(ManeuverType.TURN_LEFT, "Turn left onto North Road", pt(1500.0, 0.0), gap, gap / 5, road = "North Road", instructionNoRoad = "Turn left"),
                Maneuver(ManeuverType.TURN_RIGHT, "Turn right into the parking lot", pt(1500.0, gap), 50.0, 10.0, instructionNoRoad = "Turn right into the parking lot"),
                Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
            )
            val d = poly.zipWithNext { a, b -> a.distanceTo(b) }.sum()
            val r = Route(poly, listOf(RouteLeg(d, d / 10, null, ms)), d, d / 10, null)
            var st = NavState()
            val said = ArrayList<Pair<Double, String>>()
            val cum = RouteProjection.cumulative(poly)
            var m = 0.0
            while (m <= cum.last() - 5.0) {
                val near = listOf(1500.0, 1500.0 + gap).minOf { kotlin.math.abs(m - it) }
                val v = if (near < 15.0) 5.0 else 9.0
                val here = RouteProjection.pointAt(poly, cum, m)
                val ahead = RouteProjection.pointAt(poly, cum, m + 3.0)
                val brg = Math.toDegrees(Math.atan2((ahead.lng - here.lng) * mPerDegLng, (ahead.lat - here.lat) * 111_320.0)).let { (it + 360) % 360 }
                val (s2, ev) = NavEngine.update(r, st, here, speedMps = v, bearingDeg = brg, cornerQuiet = true)
                st = s2
                ev.filterIsInstance<NavEvent.Speak>().forEach { said += m to it.text }
                if (st.arrived) break
                m += v
            }
            val lot = said.filter { it.second.startsWith("Turn right into the parking lot") }
            assertTrue("gap $gap: $said", lot.size <= 1)
            // The "then" on North Road's near line said it; its own line comes only out of the
            // first corner, about CORNER_CLEAR_M past it, and only when it ends before the second.
            lot.firstOrNull()?.let { (m, text) ->
                assertTrue("gap $gap: $said", m >= 1510.0)
                assertTrue("gap $gap: $said", (1500.0 + gap - m) / 5.0 >= text.length / 13.0 + 0.6 || (1500.0 + gap - m) / 9.0 >= text.length / 13.0 + 0.6)
            }
            if (gap >= 60.0) assertEquals("gap $gap: $said", 1, lot.size)
        }
    }

    /** East 1500 m, right onto North Road, and 35 m on a left onto Fifth Street Southwest, then
     *  west 300 m. Driven a fix a second at [speedAt] (meters driven to m/s). */
    private fun closeTurns(speedAt: (Double) -> Double): List<Triple<Double, Double, NavEvent>> {
        val east = (0..150).map { pt(it * 10.0, 0.0) }
        val north = (1..35).map { pt(1500.0, -it.toDouble()) }
        val west = (1..300).map { pt(1500.0 - it, -35.0) }
        val poly = east + north + west
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", poly.first(), 1500.0, 150.0),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto North Road", pt(1500.0, 0.0), 35.0, 7.0, road = "North Road", instructionNoRoad = "Turn right"),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto Fifth Street Southwest", pt(1500.0, -35.0), 300.0, 30.0, road = "Fifth Street Southwest", instructionNoRoad = "Turn right"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        val d = poly.zipWithNext { a, b -> a.distanceTo(b) }.sum()
        val r = Route(poly, listOf(RouteLeg(d, d / 10, null, ms)), d, d / 10, null)
        var st = NavState()
        val out = ArrayList<Triple<Double, Double, NavEvent>>()
        val cum = RouteProjection.cumulative(poly)
        var m = 0.0
        while (m <= 1700.0) {
            val v = speedAt(m)
            val here = RouteProjection.pointAt(poly, cum, m)
            val ahead = RouteProjection.pointAt(poly, cum, m + 3.0)
            val brg = Math.toDegrees(Math.atan2((ahead.lng - here.lng) * mPerDegLng, (ahead.lat - here.lat) * 111_320.0)).let { (it + 360) % 360 }
            val (s2, ev) = NavEngine.update(r, st, here, speedMps = v, bearingDeg = brg, cornerQuiet = true)
            st = s2
            ev.forEach { out += Triple(m, v, it) }
            m += maxOf(v, 0.0)
            if (v == 0.0 && out.count { it.second == 0.0 } > 30) m += 1.0
        }
        return out
    }

    @Test fun `a turn said as a then is not said again while the car rolls through it`() {
        val ev = closeTurns { m -> if (m < 1490.0) 9.0 else 7.0 }
        val lines = ev.filter { it.third is NavEvent.Speak }.map { it.first to (it.third as NavEvent.Speak).text }
        // Named as the "then" on North Road's near line, and not again in or between the corners.
        assertTrue("$lines", lines.any { it.first < 1500.0 && "Then" in it.second })
        assertTrue("$lines", lines.none { it.first in 1500.0..1540.0 })
        // The buzz at the second turn still comes.
        assertTrue("$ev", ev.any { it.first in 1505.0..1540.0 && it.third is NavEvent.Haptic })
    }

    @Test fun `a turn said as a then gets its own line when the car stops short of it`() {
        // Slowing to a stop 10 m short of the second turn, waiting, then on round it.
        var waited = 0
        val ev = closeTurns { m ->
            when {
                m < 1490.0 -> 9.0
                m < 1512.0 -> 6.0
                m < 1520.0 -> 3.0
                m < 1524.0 -> 1.0
                waited < 5 -> { waited++; 0.0 }
                else -> 3.0
            }
        }
        val lines = ev.filter { it.third is NavEvent.Speak }.map { it.first to (it.third as NavEvent.Speak).text }
        val own = lines.filter { "Fifth Street Southwest" in it.second && it.first > 1500.0 }
        assertEquals("$lines", 1, own.size)
        assertTrue("$lines", own[0].first < 1535.0)
    }

    @Test fun `a destination close after the last turn rides on its near line`() {
        // East 1500 m, left onto North Road, the destination 60 m up it on the left.
        val east = (0..150).map { pt(it * 10.0, 0.0) }
        val north = (1..12).map { pt(1500.0, it * 5.0) }
        val poly = east + north
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", poly.first(), 1500.0, 150.0),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto North Road", pt(1500.0, 0.0), 60.0, 6.0, road = "North Road", instructionNoRoad = "Turn left"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0, side = "left"),
        )
        val d = poly.zipWithNext { a, b -> a.distanceTo(b) }.sum()
        val said = drive(Route(poly, listOf(RouteLeg(d, d / 10, null, ms)), d, d / 10, null), quiet = true)
        assertTrue("$said", said.any { it.second == "Turn left onto North Road. Then your destination will be on the left" })
        // Nothing more about it until the arrival itself.
        assertEquals("$said", 1, said.count { "destination will be" in it.second })
    }

    @Test fun `a language with no then keeps the destination's own line after a close last turn`() {
        // East 1500 m, left onto North Road, the destination 120 m up it on the right. Dutch has no
        // "then": the near line says the turn alone, and the destination's approach line still comes.
        val east = (0..150).map { pt(it * 10.0, 0.0) }
        val north = (1..12).map { pt(1500.0, it * 10.0) }
        val poly = east + north
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", poly.first(), 1500.0, 150.0),
            Maneuver(ManeuverType.TURN_LEFT, "Sla linksaf naar North Road", pt(1500.0, 0.0), 120.0, 12.0, road = "North Road", instructionNoRoad = "Sla linksaf"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0, side = "right"),
        )
        val d = poly.zipWithNext { a, b -> a.distanceTo(b) }.sum()
        val r = Route(poly, listOf(RouteLeg(d, d / 10, null, ms)), d, d / 10, null)
        NavStringsRegistry.setLocale(Locale("nl"))
        try {
            val said = drive(r, quiet = true)
            assertTrue("$said", said.any { it.second.endsWith("Uw bestemming ligt aan de rechterkant") && it.first > 1500.0 })
            // The prepared lines have it too.
            val prepared = NavEngine.upcomingPrompts(r, fromStep = 1, spoken = emptySet(), speedMps = 10.0, imperial = false, cornerQuiet = true)
            assertTrue("$prepared", prepared.any { it.endsWith("Uw bestemming ligt aan de rechterkant") })
        } finally {
            NavStringsRegistry.setLocale(Locale.US)
        }
    }

    @Test fun `a roundabout just after a town turn is its then and has its own near line, and nothing at its entry`() {
        // East 1500 m, left onto North Road, a roundabout 100 m up it, then 470 m to the end.
        val east = (0..150).map { pt(it * 10.0, 0.0) }
        val north = (1..60).map { pt(1500.0, it * 10.0) }
        val poly = east + north
        val ring = "At the roundabout, take the 2nd exit onto Oak Avenue"
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", poly.first(), 1500.0, 150.0),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto North Road", pt(1500.0, 0.0), 100.0, 10.0, road = "North Road", instructionNoRoad = "Turn left"),
            Maneuver(ManeuverType.ROUNDABOUT, ring, pt(1500.0, 100.0), 30.0, 3.0, road = "Oak Avenue"),
            Maneuver(ManeuverType.EXIT_ROUNDABOUT, ring, pt(1500.0, 130.0), 470.0, 47.0, road = "Oak Avenue"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        val d = poly.zipWithNext { a, b -> a.distanceTo(b) }.sum()
        val r = Route(poly, listOf(RouteLeg(d, d / 10, null, ms)), d, d / 10, null)
        val said = drive(r, quiet = true)
        val ringLines = said.filter { "roundabout" in it.second }
        assertEquals("$said", 2, ringLines.size)
        assertEquals("$said", "Turn left onto North Road. Then at the roundabout, take the 2nd exit onto Oak Avenue", ringLines[0].second)
        assertTrue("$said", ringLines[1].second.startsWith("In ") && ringLines[1].first > 1500.0)
        // Nothing at the entry, where the driver is yielding.
        assertTrue("$said", said.none { it.first in 1560.0..1600.0 })
        // The prepared lines leave the entry line out too.
        val prepared = NavEngine.upcomingPrompts(r, fromStep = 1, spoken = emptySet(), speedMps = 10.0, imperial = false, cornerQuiet = true)
        assertTrue("$prepared", ring !in prepared)
    }

    @Test fun `a turn from the one lane at its own edge says no lanes, two lanes still do`() {
        fun withLanes(lanes: List<app.vela.core.model.Lane>): Route {
            val r = route()
            val ms = r.legs[0].maneuvers.map { if (it.type == ManeuverType.TURN_LEFT) it.copy(lanes = lanes) else it }
            return r.copy(legs = listOf(r.legs[0].copy(maneuvers = ms)))
        }
        fun lane(ind: String, valid: Boolean) = app.vela.core.model.Lane(listOf(ind), valid)
        val one = drive(withLanes(listOf(lane("left", true), lane("none", false), lane("none", false))), quiet = true)
        assertTrue("$one", one.none { "lane" in it.second })
        assertTrue("$one", one.any { it.second == "In 400 meters, Turn left onto North Road" })
        val two = drive(withLanes(listOf(lane("left", true), lane("left", true), lane("none", false))), quiet = true)
        assertTrue("$two", two.any { it.second.startsWith("In 400 meters, Use the left 2 lanes to turn left") })
        // One lane that is not at the turn's own edge is still said.
        val middle = drive(withLanes(listOf(lane("none", false), lane("left", true), lane("none", false))), quiet = true)
        assertTrue("$middle", middle.any { it.second.startsWith("In 400 meters, Use the center lane to turn left") })
    }

    @Test fun `a drive started at a standstill says Google's continue line once, rolling along its first road`() {
        val r0 = route()
        val ms = r0.legs[0].maneuvers.mapIndexed { i, m -> if (i == 0) m.copy(instruction = "Head east on Covell Boulevard", road = "Covell Boulevard") else m }
        val r = r0.copy(legs = listOf(r0.legs[0].copy(maneuvers = ms)))
        val said = drive(r, quiet = true, start = true)
        val cont = said.filter { it.second.startsWith("Continue on Covell Boulevard for ") }
        assertEquals("$said", 1, cont.size)
        assertTrue("$said", cont[0].first in NavEngine.START_CONTINUE_M..NavEngine.CONTINUE_WINDOW_M)
        // The first turn's own lines are still said.
        assertTrue("$said", said.any { it.second.contains("Turn left onto North Road") })
        // A drive that started rolling (or a reroute) has no such line.
        assertTrue(drive(r, quiet = true).none { it.second.startsWith("Continue on") })
    }

    @Test fun `the first spoken step's distance skips a quiet step`() {
        assertEquals(1500.0, NavEngine.firstSpokenM(route())!!, 0.5)
        val r = route()
        val quiet = Maneuver(ManeuverType.CONTINUE, "Continue onto East Covell Boulevard", pt(700.0, 0.0), 800.0, 80.0)
        val ms = r.legs[0].maneuvers.toMutableList().apply {
            this[0] = this[0].copy(distanceMeters = 700.0)
            add(1, quiet)
        }
        assertEquals(1500.0, NavEngine.firstSpokenM(r.copy(legs = listOf(r.legs[0].copy(maneuvers = ms))))!!, 0.5)
    }

    /** East [m] meters on Covell Boulevard, then the arrival, with [renames] along the way. */
    private fun straightToArrival(m: Double, renames: List<app.vela.core.model.RoadRename>): Route {
        val poly = (0..(m / 10).toInt()).map { pt(it * 10.0, 0.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", poly.first(), m, m / 10, road = "Covell Boulevard", renames = renames),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(m, m / 10, null, ms)), m, m / 10, null)
    }

    @Test fun `a drive whose next step is the arrival says the continue line too`() {
        val said = drive(straightToArrival(5000.0, emptyList()), quiet = true, start = true)
        val cont = said.filter { it.second.startsWith("Continue on Covell Boulevard for ") }
        assertEquals("$said", 1, cont.size)
        assertTrue("$said", cont[0].first in NavEngine.START_CONTINUE_M..NavEngine.CONTINUE_WINDOW_M)
    }

    @Test fun `a road that takes another name on the way is not named in the continue line`() {
        val renamed = straightToArrival(5000.0, listOf(app.vela.core.model.RoadRename(2000.0, "East Covell Boulevard", null)))
        val said = drive(renamed, quiet = true, start = true)
        assertEquals("$said", 1, said.count { it.second.startsWith("Continue for ") })
        assertTrue("$said", said.none { it.second.startsWith("Continue on") })
        // A piece known only by the road's own number is the same road: it is still named.
        val numbered = straightToArrival(5000.0, emptyList()).let { r ->
            val ms = r.legs[0].maneuvers.mapIndexed { i, m -> if (i == 0) m.copy(ref = "CA 113", renames = listOf(app.vela.core.model.RoadRename(2000.0, null, "CA 113"))) else m }
            r.copy(legs = listOf(r.legs[0].copy(maneuvers = ms)))
        }
        val kept = drive(numbered, quiet = true, start = true)
        assertTrue("$kept", kept.any { it.second.startsWith("Continue on CA 113 for ") })
    }

    @Test fun `a fork more than half the lanes take says no lanes on a drive`() {
        fun lane(ind: String, valid: Boolean) = app.vela.core.model.Lane(listOf(ind), valid)
        fun fork(lanes: List<app.vela.core.model.Lane>) =
            Maneuver(ManeuverType.FORK_LEFT, "Keep left toward US 50 East", pt(0.0, 0.0), 1000.0, 40.0, lanes = lanes)
        val four = List(4) { lane("slight left", true) } + List(2) { lane("slight right", false) }
        assertEquals(null, NavEngine.spokenLanes(fork(four), drive = true))
        assertEquals(app.vela.core.model.LaneSide.LEFT, NavEngine.spokenLanes(fork(four), drive = false)?.side)
        // Half or fewer still says them.
        val two = List(2) { lane("slight left", true) } + List(2) { lane("slight right", false) }
        assertEquals(2, NavEngine.spokenLanes(fork(two), drive = true)?.count)
    }
}
