package app.vela.core.data

import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/** One turn split in two by a turn lane mapped as its own way. */
class TurnLaneFoldTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * cos(Math.toRadians(lat))
    private fun pt(e: Double, n: Double) = LatLng(lat + n / 111_320.0, lng0 + e / mPerDegLng)

    @Before fun english() = NavStringsRegistry.setLocale(Locale.US)

    /** East 300 m, a lane [laneLen] m long [peelDeg] off to the right, then [turnDeg] from east
     *  for 300 m. Steps: depart, an unnamed slight right, a slight right onto Elm Street. */
    private fun case(peelDeg: Double, turnDeg: Double, laneLen: Double = 90.0, laneName: String? = null): Pair<List<LatLng>, List<Maneuver>> {
        fun go(from: Pair<Double, Double>, brg: Double, len: Double) =
            from.first + len * sin(Math.toRadians(brg)) to from.second + len * cos(Math.toRadians(brg))
        val a = 300.0 to 0.0
        val b = go(a, 90.0 + peelDeg, laneLen)
        val c = go(b, 90.0 + turnDeg, 300.0)
        val line = listOf(pt(0.0, 0.0), pt(a.first, a.second), pt(b.first, b.second), pt(c.first, c.second))
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", line[0], 300.0, 30.0),
            Maneuver(ManeuverType.SLIGHT_RIGHT, if (laneName == null) "Turn slight right" else "Turn slight right onto $laneName", line[1], laneLen, 9.0, road = laneName),
            Maneuver(ManeuverType.SLIGHT_RIGHT, "Turn slight right onto Elm Street", line[2], 300.0, 30.0, road = "Elm Street"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", line[3], 0.0, 0.0),
        )
        return line to ms
    }

    @Test fun `a lane peeling off before a right turn folds into one right turn`() {
        val (line, ms) = case(peelDeg = 25.0, turnDeg = 90.0)
        val out = RouteGeometry.foldTurnLanes(line, ms)
        assertEquals(3, out.size)
        val t = out[1]
        assertEquals(ManeuverType.TURN_RIGHT, t.type)
        assertEquals("Turn right onto Elm Street", t.instruction)
        assertEquals("Turn right", t.instructionNoRoad)
        assertEquals(ms[1].location, t.location)
        assertEquals(390.0, t.distanceMeters, 1e-9)
        assertEquals(39.0, t.durationSeconds, 1e-9)
        // The steps still tile the line.
        assertEquals(ms.sumOf { it.distanceMeters }, out.sumOf { it.distanceMeters }, 1e-9)
    }

    @Test fun `two real turns stay two`() {
        // A first step that is a real slight turn, not a lane peeling off.
        assertEquals(4, RouteGeometry.foldTurnLanes(case(peelDeg = 50.0, turnDeg = 110.0).first, case(peelDeg = 50.0, turnDeg = 110.0).second).size)
        // Two gentle bends that add up to less than a turn.
        assertEquals(4, RouteGeometry.foldTurnLanes(case(peelDeg = 20.0, turnDeg = 40.0).first, case(peelDeg = 20.0, turnDeg = 40.0).second).size)
        // A first step onto a road of its own.
        val named = case(peelDeg = 25.0, turnDeg = 90.0, laneName = "Oak Avenue")
        assertEquals(4, RouteGeometry.foldTurnLanes(named.first, named.second).size)
        // A first step longer than a turn lane.
        val long = case(peelDeg = 25.0, turnDeg = 90.0, laneLen = 200.0)
        assertEquals(4, RouteGeometry.foldTurnLanes(long.first, long.second).size)
    }

    /** East 300 m, a median turn pocket [pocketLen] m long [peelDeg] off to the left, a nameless
     *  left of [turnDeg] into a lot, 100 m on, a nameless left inside it. */
    private fun pocket(peelDeg: Double, turnDeg: Double = 89.0, pocketLen: Double = 63.0, second: ManeuverType = ManeuverType.TURN_LEFT): Pair<List<LatLng>, List<Maneuver>> {
        fun go(from: Pair<Double, Double>, brg: Double, len: Double) =
            from.first + len * sin(Math.toRadians(brg)) to from.second + len * cos(Math.toRadians(brg))
        val a = 300.0 to 0.0
        val b = go(a, 90.0 - peelDeg, pocketLen)
        val c = go(b, 90.0 - turnDeg, 100.0)
        val d = go(c, 90.0 - turnDeg - 90.0, 100.0)
        val line = listOf(pt(0.0, 0.0), pt(a.first, a.second), pt(b.first, b.second), pt(c.first, c.second), pt(d.first, d.second))
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", line[0], 300.0, 30.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.SLIGHT_LEFT, "Turn slight left", line[1], pocketLen, 8.0),
            Maneuver(second, if (second == ManeuverType.STRAIGHT) "Continue" else "Turn left", line[2], 100.0, 15.0),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left", line[3], 100.0, 15.0),
            Maneuver(ManeuverType.ARRIVE, "Arrive", line[4], 0.0, 0.0),
        )
        return line to ms
    }

    @Test fun `a median turn pocket before a left into a parking lot is one left turn`() {
        val (line, ms) = pocket(peelDeg = 10.0)
        val out = RouteGeometry.foldTurnLanes(line, ms)
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.TURN_LEFT, ManeuverType.TURN_LEFT, ManeuverType.ARRIVE), out.map { it.type })
        assertEquals("Turn left", out[1].instruction)
        assertEquals(ms[1].location, out[1].location)
        assertEquals(163.0, out[1].distanceMeters, 1e-9)
        assertEquals(ms.sumOf { it.distanceMeters }, out.sumOf { it.distanceMeters }, 1e-9)
    }

    @Test fun `a nameless turn keeps its slight turn unless that is a short pocket beside the road`() {
        // Longer than a turn pocket.
        assertEquals(5, pocket(peelDeg = 10.0, pocketLen = 110.0).let { RouteGeometry.foldTurnLanes(it.first, it.second) }.size)
        // Leaves the road at more than a pocket's angle.
        assertEquals(5, pocket(peelDeg = 35.0).let { RouteGeometry.foldTurnLanes(it.first, it.second) }.size)
        // Joins a nameless way straight on: no street to say, so both steps stay.
        assertEquals(5, pocket(peelDeg = 10.0, second = ManeuverType.STRAIGHT).let { RouteGeometry.foldTurnLanes(it.first, it.second) }.size)
    }
    /** Russell Boulevard into B Street: east, a 48 to 75 m connector at [connDeg], then [outDeg]. */
    private fun connector(first: ManeuverType, firstRoad: String?, second: ManeuverType, connLen: Double = 60.0, connDeg: Double = 100.0, outDeg: Double = 166.0): Pair<List<LatLng>, List<Maneuver>> {
        fun go(from: Pair<Double, Double>, brg: Double, len: Double) =
            from.first + len * sin(Math.toRadians(brg)) to from.second + len * cos(Math.toRadians(brg))
        val a = 300.0 to 0.0
        val b = go(a, connDeg, connLen)
        val c = go(b, outDeg, 300.0)
        val line = listOf(pt(0.0, 0.0), pt(a.first, a.second), pt(b.first, b.second), pt(c.first, c.second))
        val firstText = if (firstRoad == null) (if (first == ManeuverType.STRAIGHT) "Continue" else "Turn right") else "Turn right onto $firstRoad"
        val secondText = if (second == ManeuverType.STRAIGHT) "Continue onto B Street" else "Turn right onto B Street"
        val ms = listOf(
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Russell Boulevard", line[0], 300.0, 30.0, road = "Russell Boulevard"),
            Maneuver(first, firstText, line[1], connLen, 6.0, road = firstRoad),
            Maneuver(second, secondText, line[2], 300.0, 30.0, road = "B Street"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", line[3], 0.0, 0.0),
        )
        return line to ms
    }

    @Test fun `a connector split into two steps is one turn at the street`() {
        for ((first, firstRoad, second) in listOf(
            Triple(ManeuverType.STRAIGHT, null, ManeuverType.STRAIGHT),
            Triple(ManeuverType.TURN_RIGHT, "B Street", ManeuverType.TURN_RIGHT),
            Triple(ManeuverType.TURN_RIGHT, null, ManeuverType.TURN_RIGHT),
        )) {
            val (line, ms) = connector(first, firstRoad, second)
            val out = RouteGeometry.foldTurnLanes(line, ms)
            assertEquals("$first $firstRoad $second", 3, out.size)
            val t = out[1]
            assertEquals(ManeuverType.TURN_RIGHT, t.type)
            assertEquals("Turn right onto B Street", t.instruction)
            assertEquals("at the street, not the connector", ms[2].location, t.location)
            assertEquals("the step before runs over the connector", 360.0, out[0].distanceMeters, 1e-9)
            assertEquals(ms.sumOf { it.distanceMeters }, out.sumOf { it.distanceMeters }, 1e-9)
        }
    }

    @Test fun `two real right turns a block apart stay two`() {
        // Around the block: 90 degrees then 90 more is 180, past a turn.
        val (line, ms) = connector(ManeuverType.TURN_RIGHT, null, ManeuverType.TURN_RIGHT, connLen = 100.0, connDeg = 180.0, outDeg = 270.0)
        assertEquals(4, RouteGeometry.foldTurnLanes(line, ms).size)
        // A connector that is itself a real turn, then a gentle one.
        val (line2, ms2) = connector(ManeuverType.TURN_RIGHT, null, ManeuverType.TURN_RIGHT, connDeg = 150.0, outDeg = 170.0)
        assertEquals(4, RouteGeometry.foldTurnLanes(line2, ms2).size)
        // A first step onto a road of its own.
        val (line3, ms3) = connector(ManeuverType.TURN_RIGHT, "Oak Avenue", ManeuverType.TURN_RIGHT)
        assertEquals(4, RouteGeometry.foldTurnLanes(line3, ms3).size)
    }
}
