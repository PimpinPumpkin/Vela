package app.vela.core.nav

import app.vela.core.data.PaintedRoads
import app.vela.core.gtiles.GTileKey
import app.vela.core.gtiles.TileWriter
import app.vela.core.model.LaneSource
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.distanceTo
import app.vela.core.model.laneGuidance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sinh

/** Lane rows from the arrows of a street tile, the tags and the count of a street ([LaneSources], [LanePaint]), at a crossing the test draws itself in Davis. */
class LanePaintTest {
    private val key = GTileKey(17, 21208, 50309)
    /** The crossing: the middle of the tile. */
    private val turn = LatLng(Math.toDegrees(atan(sinh(PI * (1 - 2 * (key.y + 0.5) / 131072)))), (key.x + 0.5) / 131072 * 360 - 180)
    private val unit = 40_075_016.7 * cos(Math.toRadians(turn.lat)) / 131072 / 4096 // meters to a tile unit
    /** Meters east and north of the crossing, as a point and as tile units. */
    private fun at(e: Double, n: Double) = LatLng(turn.lat + n / 111_320.0, turn.lng + e / (111_320.0 * cos(Math.toRadians(turn.lat))))
    private fun ring(vararg en: Double) = IntArray(en.size) { i -> (2048 + (if (i % 2 == 0) en[i] else -en[i]) / unit).roundToInt() }
    private fun box(e0: Double, n0: Double, e1: Double, n1: Double) = ring(e0, n0, e1, n0, e1, n1, e0, n1)

    /** A painted arrow whose tail stands at ([e], [n]) and points north, then to the left (-1) or right (1). */
    private fun arrow(e: Double, n: Double, way: Int): IntArray {
        val p = listOf(-0.15 to 0.0, -0.15 to 3.0, 0.9 to 3.0, 0.9 to 3.4, 1.6 to 2.85, 0.9 to 2.3, 0.9 to 2.7, 0.15 to 2.7, 0.15 to 0.0)
        return ring(*p.flatMap { (x, y) -> listOf(e + way * x, n + y) }.toDoubleArray())
    }
    /** The street from the south, 6.2 m of it on the driver's side, and its [arrows]. */
    private fun tile(vararg arrows: IntArray, curb: Double = 6.2, oncoming: Double = -6.2) = TileWriter(key.z, key.x, key.y, extent = 4096)
        .area(3508, 3547, rings = listOf(box(oncoming, -80.0, curb, 10.0)))
        .area(3508, 3628, rings = listOf(box(curb, -80.0, curb + 1.5, 10.0))) // a bike strip
        .also { w -> arrows.forEach { w.area(3508, 3620, rings = listOf(it)) } }
        .payload()
    private fun given(payload: ByteArray): (GTileKey) -> ByteArray? = { payload.takeIf { _ -> it == key } }

    private fun way(tags: String, vararg p: LatLng) = PaintedRoads.Way(tags.split(' ').associate { it.substringBefore('=') to it.substringAfter('=') }, p.toList())
    private fun streets(south: String) = listOf(
        way("highway=tertiary $south", at(0.0, -90.0), at(0.0, 0.0)), way("highway=tertiary", at(0.0, 0.0), at(0.0, 90.0)),
        way("highway=secondary", at(-90.0, 0.0), at(0.0, 0.0)), way("highway=secondary", at(0.0, 0.0), at(90.0, 0.0)),
    )
    private fun step(t: ManeuverType, p: LatLng, m: Double) = Maneuver(t, "$t", p, m, 10.0)
    private fun route(t: ManeuverType, side: Double): Route {
        val line = listOf(at(0.0, -90.0), at(0.0, 0.0), at(side, 0.0))
        return Route(line, listOf(RouteLeg(1.0, 1.0, null, listOf(step(ManeuverType.DEPART, line[0], 90.0), step(t, line[1], 90.0), step(ManeuverType.ARRIVE, line[2], 0.0)))), 1.0, 1.0, null)
    }
    private val left = route(ManeuverType.TURN_LEFT, -90.0)
    private val right = route(ManeuverType.TURN_RIGHT, 90.0)
    private fun row(r: Route) = r.maneuvers[1].lanes.joinToString("|") { it.indications.joinToString(";") } + " " + r.maneuvers[1].lanes.joinToString("") { if (it.valid) "1" else "0" }

    @Test fun `a painted left arrow is the left lane, the rest of the street the others`() {
        val picture = given(tile(arrow(1.55, -18.0, -1)))
        val got = LaneSources.fill(left, streets("surface=asphalt"), tile = picture)
        assertEquals("left|straight;right 10", row(got)); assertEquals(LaneSource.GOOGLE_PAINT, got.maneuvers[1].laneSource)
        assertEquals("the curb lane turns right without an arrow", "left|straight;right 01", row(LaneSources.fill(right, streets("surface=asphalt"), tile = picture)))
        assertEquals("a wider street has one lane more", "left|straight|straight;right 100", row(LaneSources.fill(left, streets("surface=asphalt"), tile = given(tile(arrow(1.55, -18.0, -1), curb = 9.3)))))
        // Drawn, never spoken.
        assertNotNull(laneGuidance(got.maneuvers[1].lanes)); assertNull(NavEngine.spokenLanes(got.maneuvers[1], drive = false))
    }

    @Test fun `without the tile, the arrow or a tag there is no row`() {
        assertSame(left, LaneSources.fill(left, emptyList(), tile = given(tile(arrow(1.55, -18.0, -1)))))
        assertTrue(LaneSources.fill(left, streets("surface=asphalt")).maneuvers[1].lanes.isEmpty())
        assertTrue(LaneSources.fill(left, streets("surface=asphalt"), tile = given(tile())).maneuvers[1].lanes.isEmpty())
        val back = ring(1.4, -15.0, 1.4, -18.0, 0.35, -18.0, 0.35, -18.4, -0.35, -17.85, 0.35, -17.3, 0.35, -17.7, 1.1, -17.7, 1.1, -15.0)
        assertTrue("an arrow of the other direction", LaneSources.fill(left, streets("surface=asphalt"), tile = given(tile(back))).maneuvers[1].lanes.isEmpty())
    }

    @Test fun `tagged turn lanes win, and a count gives the curb lane of a turn to the curb`() {
        val picture = given(tile(arrow(1.55, -18.0, -1)))
        val tagged = LaneSources.fill(left, streets("turn:lanes:forward=left|through|right"), tile = picture)
        assertEquals("left|straight|right 100", row(tagged)); assertEquals(LaneSource.OSM_TAGS, tagged.maneuvers[1].laneSource)
        assertNotNull("tags are spoken", NavEngine.spokenLanes(tagged.maneuvers[1], drive = false))
        val counted = LaneSources.fill(right, streets("lanes=4"))
        assertEquals("straight|straight;right 01", row(counted)); assertEquals(LaneSource.OSM_COUNT, counted.maneuvers[1].laneSource)
        assertTrue("away from the curb a count says nothing", LaneSources.fill(left, streets("lanes=4")).maneuvers[1].lanes.isEmpty())
        assertEquals("the picture takes the count's place", LaneSource.GOOGLE_PAINT, LaneSources.fill(counted, streets("lanes=4"), tile = picture).maneuvers[1].laneSource)
    }

    @Test fun `where traffic keeps left the picture is read in the mirror`() {
        val picture = given(tile(arrow(-1.55, -18.0, 1), curb = 6.2)) // the driver is on the left half
        val got = LaneSources.fill(right, streets("surface=asphalt"), keepsLeft = true, tile = picture)
        assertEquals("the lane by the middle turns right", '1', row(got).last())
        assertEquals(LaneSource.GOOGLE_PAINT, got.maneuvers[1].laneSource)
    }

    @Test fun `streets and tiles are asked for only before turns without lanes`() {
        val q = checkNotNull(LaneCorridor.query(left))
        assertEquals(1, Regex("way\\(around").findAll(q).count())
        assertEquals(listOf(key), LaneCorridor.paintTiles(left, 0))
        val done = LaneSources.fill(left, streets("turn:lanes:forward=left|through"))
        assertNull(LaneCorridor.query(done)); assertTrue(LaneCorridor.paintTiles(done, 0).isEmpty())
        assertNull("no turn", LaneCorridor.query(route(ManeuverType.CONTINUE, 90.0)))
        assertEquals(0.0, LaneCorridor.changedShare(left.polyline, left.polyline), 1e-9); assertEquals("one of four samples lies off the other line", 0.25, LaneCorridor.changedShare(left.polyline, right.polyline), 1e-9)
    }

    @Test fun `lights that land after the lanes keep them`() {
        val filled = LaneSources.fill(left, streets("turn:lanes:forward=left|through"))
        val lit = left.copy(legs = left.legs.map { l -> l.copy(maneuvers = l.maneuvers.map { it.copy(lightAtTurn = true) }) })
        val both = checkNotNull(LaneSources.carry(filled, left, lit))
        assertTrue(both.maneuvers[1].lightAtTurn); assertEquals("left|straight 10", row(both))
        assertNull("other steps", LaneSources.carry(right, left, lit))
        assertFalse(left.maneuvers[1].lightAtTurn); assertTrue(left.polyline[0].distanceTo(turn) in 88.0..92.0)
    }
}
