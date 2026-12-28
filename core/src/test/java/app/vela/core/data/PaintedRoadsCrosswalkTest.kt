package app.vela.core.data

import app.vela.core.data.PaintedRoads.Kind
import app.vela.core.model.LatLng
import app.vela.core.model.bearingTo
import app.vela.core.model.destinationPoint
import app.vela.core.model.distanceTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Crosswalk geometry: the measured bar style, curb clipping, squaring, and lines stopping before the band. */
class PaintedRoadsCrosswalkTest {
    private val mid = LatLng(38.5450, -121.7400)
    private val xwTags = mapOf("highway" to "footway", "footway" to "crossing", "crossing" to "zebra")
    private val road = PaintedRoads.Way(mapOf("highway" to "tertiary", "name" to "Main"),
        listOf(LatLng(38.5440, -121.7400), LatLng(38.5460, -121.7400)))

    /** Width along the walk and length across it of a 4-corner bar, and its middle. */
    private fun dims(b: List<LatLng>) = Triple(b[0].distanceTo(b[1]), b[1].distanceTo(b[2]),
        LatLng(b.sumOf { it.lat } / 4, b.sumOf { it.lng } / 4))

    @Test fun `measured style constants`() {
        assertEquals(0.86, PaintedRoads.ZEBRA_BAR_M, 1e-9)
        assertEquals(1.50, PaintedRoads.ZEBRA_STEP_M, 1e-9)
        assertEquals(5.1, PaintedRoads.ZEBRA_BAND_M, 1e-9)
        assertEquals(1.7, PaintedRoads.NO_KERB_TRIM_M, 1e-9)
        assertEquals(0.25, PaintedRoads.CROSSWALK_LINE_GAP_M, 1e-9)
    }

    @Test fun `bars are 0_86 m wide every 1_5 m and 5_1 m long, centered on the walk`() {
        val a = mid.destinationPoint(5.0, 270.0); val b = mid.destinationPoint(5.0, 90.0) // a 10 m walk east-west
        val bars = PaintedRoads.zebraBars(listOf(a, b))
        val d = bars.map { dims(it) }
        // Bars centered at 0.5, 2.0 ... 9.5 m: seven whole bars, the outer edges 0.07 m inside the ends.
        assertEquals(7, bars.size)
        // Lengths north-south read 0.6 % long by distanceTo: the bars are built in the 110,540 m-per-degree frame the scorer and the bake share.
        for ((w, l, _) in d) { assertEquals(0.86, w, 0.01); assertEquals(5.1, l, 0.05) }
        val centers = d.map { it.third.distanceTo(a) }
        for (i in 1 until centers.size) assertEquals(1.5, centers[i] - centers[i - 1], 0.01)
        assertEquals(0.5, centers.first(), 0.01)
        // Bars lie along the north-south road: their long side runs north.
        assertEquals(0.0, Math.sin(Math.toRadians(bars[0][1].bearingTo(bars[0][2]))), 0.002)
        // Nothing past either end of the walk.
        for (bar in bars) for (p in bar) assertTrue(p.lng >= a.lng - 1e-9 && p.lng <= b.lng + 1e-9)
    }

    @Test fun `a crosswalk has the level of the street it crosses`() {
        val walk = PaintedRoads.Way(xwTags, listOf(LatLng(38.5450, -121.7401), LatLng(38.5450, -121.7399)))
        fun level(tags: Map<String, String>) = PaintedRoads.build(listOf(PaintedRoads.Way(road.tags + tags, road.points), walk), emptyList(), mapRoads = true)
            .single { it.kind == Kind.CROSSWALK }.layer
        assertEquals(0, level(emptyMap()))
        assertEquals(1, level(mapOf("bridge" to "yes", "layer" to "1")))
    }

    @Test fun `on the pavement a crosswalk runs from curb to curb`() {
        val walk = PaintedRoads.Way(xwTags, listOf(LatLng(38.5450, -121.7402), LatLng(38.5450, -121.7398)))
        val m = PaintedRoads.build(listOf(road, walk), emptyList(), pavement = true).single { it.kind == Kind.CROSSWALK }
        assertEquals(app.vela.core.roadsurface.PavementWidths.widthM(road.tags), m.points.first().distanceTo(m.points.last()), 0.3)
    }

    @Test fun `a drive's crosswalk reaches the edges of its wider street, the lanes stay`() {
        val lanes = PaintedRoads.Way(road.tags + ("lanes" to "4"), road.points)
        val walk = PaintedRoads.Way(xwTags, listOf(LatLng(38.5450, -121.7403), LatLng(38.5450, -121.7397)))
        fun marks(wide: Boolean) = PaintedRoads.build(listOf(lanes, walk), emptyList(), mainlineArrows = true, mapRoads = true, wide = wide)
        fun walked(wide: Boolean) = marks(wide).single { it.kind == Kind.CROSSWALK }.let { it.points.first().distanceTo(it.points.last()) }
        val onGround = Math.cos(Math.toRadians(38.545)) / Math.cos(Math.toRadians(40.0)) // the map sizes its roads for 40 degrees
        assertEquals(16.0 * onGround - 0.4, walked(false), 0.3)
        assertEquals(20.0 * onGround - 0.4, walked(true), 0.3)
        fun offsets(wide: Boolean) = marks(wide).filter { it.kind == Kind.LANE }.map { it.offsetM }.toSet()
        assertEquals(offsets(false), offsets(true))
        assertTrue(offsets(true).isNotEmpty())
        // Outside the US, flat-drive crosswalks follow the country-scaled street width and lanes fit inside it.
        for ((cc, k) in listOf("DE" to 0.67, "JP" to 0.47)) {
            val m = PaintedRoads.build(listOf(lanes, walk), emptyList(), mainlineArrows = true, country = cc, mapRoads = true, wide = true)
            val cw = m.single { it.kind == Kind.CROSSWALK }.let { it.points.first().distanceTo(it.points.last()) }
            assertEquals(cc, 20.0 * k * onGround - 0.4, cw, 0.3)
            val maxOff = m.filter { it.kind == Kind.LANE }.maxOf { kotlin.math.abs(it.offsetM) }
            assertTrue("$cc lane offset $maxOff inside ${20.0 * k / 2}", maxOff < 20.0 * k / 2)
        }
    }

    @Test fun `a partial end bar is kept down to 0_2 m and dropped below`() {
        // 9.5 m walk: bar edges at +-(4.5 + 0.43) = 4.93 > 4.75, so the end bars are cut to 4.75 - 4.07 = 0.68 m.
        val a = mid.destinationPoint(4.75, 270.0); val b = mid.destinationPoint(4.75, 90.0)
        val w = PaintedRoads.zebraBars(listOf(a, b)).map { dims(it).first }
        assertEquals(0.68, w.first(), 0.01); assertEquals(0.68, w.last(), 0.01)
        // 8.3 m walk: the bars at +-4.5 m start at 4.07, past the 4.15 m end by only 0.08 m: dropped.
        val c = mid.destinationPoint(4.15, 270.0); val e = mid.destinationPoint(4.15, 90.0)
        val w2 = PaintedRoads.zebraBars(listOf(c, e)).map { dims(it).first }
        assertEquals(5, w2.size)
        assertTrue(w2.all { it > 0.85 })
    }

    @Test fun `the immersive scale stretches the walk and the bar length, not the bar width or pitch`() {
        val a = mid.destinationPoint(5.0, 270.0); val b = mid.destinationPoint(5.0, 90.0)
        val d = PaintedRoads.zebraBars(listOf(a, b), scale = 1.4).map { dims(it) }
        val inner = d.drop(1).dropLast(1)
        for ((w, l, _) in inner) { assertEquals(0.86, w, 0.01); assertEquals(5.1 * 1.4, l, 0.07) }
        assertEquals(1.5, inner[1].third.distanceTo(inner[0].third), 0.01)
    }

    @Test fun `a crossing way is cut to its kerb vertices`() {
        val k1 = mid.destinationPoint(6.0, 270.0); val k2 = mid.destinationPoint(6.0, 90.0)
        val pts = listOf(mid.destinationPoint(9.0, 270.0), k1, k2, mid.destinationPoint(9.0, 90.0))
        val kerbs = listOf(PaintedRoads.Node(mapOf("barrier" to "kerb"), k1), PaintedRoads.Node(mapOf("barrier" to "kerb"), k2))
        val cw = PaintedRoads.build(listOf(road, PaintedRoads.Way(xwTags, pts)), kerbs).single { it.kind == Kind.CROSSWALK }
        assertEquals(12.0, cw.points.first().distanceTo(cw.points.last()), 0.05)
    }

    @Test fun `an end without a kerb vertex is pulled in when the input carries kerbs`() {
        val k1 = mid.destinationPoint(6.0, 270.0)
        val pts = listOf(k1, mid.destinationPoint(8.0, 90.0))
        val kerb = PaintedRoads.Node(mapOf("barrier" to "kerb"), k1)
        val cw = PaintedRoads.build(listOf(road, PaintedRoads.Way(xwTags, pts)), listOf(kerb)).single { it.kind == Kind.CROSSWALK }
        assertEquals(14.0 - PaintedRoads.NO_KERB_TRIM_M, cw.points.first().distanceTo(cw.points.last()), 0.05)
        // No kerb vertex anywhere in the input (a bake without them): the 14 m mapped way is cut to the drawn road surface (12.12 m modeled + 0.6 m line).
        val kept = PaintedRoads.build(listOf(road, PaintedRoads.Way(xwTags, pts))).single { it.kind == Kind.CROSSWALK }
        // The mapped way runs from 6 m west of the road's middle to 8 m east, so the road's far edge (6.36 m) cuts it to 6 + 6.36 m.
        assertEquals(12.36, kept.points.first().distanceTo(kept.points.last()), 0.1)
    }

    @Test fun `a crossing a few degrees off square is squared to the road`() {
        val sq = listOf(mid.destinationPoint(8.0, 266.0), mid.destinationPoint(8.0, 86.0))
        val cw = PaintedRoads.build(listOf(road, PaintedRoads.Way(xwTags, sq))).single { it.kind == Kind.CROSSWALK }
        assertEquals(0.0, Math.cos(Math.toRadians(cw.points.first().bearingTo(cw.points.last()))), 0.002)
    }

    @Test fun `lane and center lines stop before the band`() {
        val s = LatLng(38.5440, -121.7400); val n = LatLng(38.5460, -121.7400)
        val main = PaintedRoads.Way(mapOf("highway" to "primary", "name" to "Main", "lanes" to "4"), listOf(s, n))
        val walk = listOf(mid.destinationPoint(7.0, 270.0), mid.destinationPoint(7.0, 90.0))
        val m = PaintedRoads.build(listOf(main, PaintedRoads.Way(xwTags, walk)))
        val lines = m.filter { it.kind == Kind.LANE || it.kind == Kind.CENTER }
        assertTrue(lines.isNotEmpty())
        val reach = PaintedRoads.bandDepth(14.0) / 2 + PaintedRoadRules.STOP_PAST_BAND_M
        for (l in lines) for (p in l.points) assertTrue("line point ${p.distanceTo(mid)} m from the walk", p.distanceTo(mid) >= reach - 0.01)
        // Both sides of the walk keep their lines: two center pieces.
        assertEquals(2, lines.count { it.kind == Kind.CENTER })
    }

    // Which mapped crossings are drawn. [road] and every line below run north through [mid], so a square walk runs east-west.
    private fun walk(lenM: Double, bearing: Double, at: LatLng = mid) =
        PaintedRoads.Way(xwTags, listOf(at.destinationPoint(lenM / 2, bearing + 180.0), at.destinationPoint(lenM / 2, bearing)))
    private fun northRoad(vararg tags: Pair<String, String>) = PaintedRoads.Way(mapOf(*tags), listOf(LatLng(38.5440, -121.7400), mid, LatLng(38.5460, -121.7400)))
    private fun crossings(vararg ways: PaintedRoads.Way, drive: Boolean = false) =
        PaintedRoads.build(ways.toList(), mainlineArrows = drive, country = "US").filter { it.kind == Kind.CROSSWALK }
    private fun assertSquare(m: PaintedRoads.Mark) =
        assertEquals("square to the road", 0.0, Math.cos(Math.toRadians(m.points.first().bearingTo(m.points.last()))), 0.01)

    @Test fun `a crossing of a ramp on the ground is drawn square, one under a bridged ramp is not the ramp's`() {
        val ramp = northRoad("highway" to "motorway_link", "oneway" to "yes", "lanes" to "1")
        for (drive in listOf(false, true)) assertSquare(crossings(ramp, walk(8.0, 70.0), drive = drive).single())
        // Browse: the ramp is drawn one 3.3 m lane and 0.6 m wide, and the walk ends at its edges.
        assertEquals(3.9, crossings(ramp, walk(8.0, 90.0)).single().points.let { it.first().distanceTo(it.last()) }, 0.1)
        val bridged = northRoad("highway" to "motorway_link", "oneway" to "yes", "lanes" to "1", "bridge" to "yes")
        assertTrue(crossings(bridged, walk(8.0, 90.0)).isEmpty())
    }

    @Test fun `a crossing of a service road or an aisle is drawn square on its own pavement, as a way or as a node`() {
        for (kind in listOf("alley", "parking_aisle")) {
            val aisle = northRoad("highway" to "service", "service" to kind)
            val m = PaintedRoads.build(listOf(aisle, walk(8.0, 70.0)), country = "US")
            val cw = m.single { it.kind == Kind.CROSSWALK }
            assertSquare(cw)
            assertEquals(m.single { it.kind == Kind.SURFACE }.widthM, cw.points.first().distanceTo(cw.points.last()), 0.1)
            val node = PaintedRoads.Node(mapOf("highway" to "crossing", "crossing" to "marked"), mid)
            assertSquare(PaintedRoads.build(listOf(aisle), listOf(node)).single { it.kind == Kind.CROSSWALK })
        }
    }

    @Test fun `a crossing 50 degrees off square is squared to its road, curb to curb`() {
        for (drive in listOf(false, true)) assertSquare(crossings(road, walk(24.0, 40.0), drive = drive).single())
        assertEquals(12.72, crossings(road, walk(24.0, 40.0)).single().points.let { it.first().distanceTo(it.last()) }, 0.3)
    }

    /** One way drawn round all four sides of the junction (OpenStreetMap maps some that way); it was dropped whole, its two ends being the same point. */
    @Test fun `a crossing way round a junction gives one crossing on every side`() {
        val main = northRoad("highway" to "tertiary", "name" to "Main")
        val side = PaintedRoads.Way(mapOf("highway" to "residential", "name" to "Side"), listOf(mid.destinationPoint(100.0, 270.0), mid, mid.destinationPoint(100.0, 90.0)))
        fun at(east: Double, north: Double) = mid.destinationPoint(Math.hypot(east, north), Math.toDegrees(Math.atan2(east, north)))
        val corners = listOf(at(-11.0, 11.0), at(-11.0, -11.0), at(11.0, -11.0), at(11.0, 11.0))
        val startAtCorner = corners + corners[0]
        val startMidSide = listOf(at(0.0, 11.0)) + corners + at(0.0, 11.0)
        for (ring in listOf(startAtCorner, startMidSide)) for (drive in listOf(false, true)) {
            val cw = crossings(main, side, PaintedRoads.Way(xwTags, ring), drive = drive)
            assertEquals(4, cw.size)
            val walks = cw.map { it.points.first().bearingTo(it.points.last()) % 180.0 }
            assertEquals("two across each street", 2, walks.count { kotlin.math.abs(it - 90.0) < 3.0 })
        }
        assertEquals("three sides", 3, crossings(main, side, PaintedRoads.Way(xwTags, corners), drive = true).size)
        assertEquals("a gentle bend is one crossing", 1, PaintedRoads.legs(listOf(at(-8.0, 0.0), at(0.0, 2.0), at(8.0, 0.0))).size)
    }

    @Test fun `a stub along the road, a line far from any road and the diagonal of an all-way crossing are not drawn`() {
        assertTrue(crossings(road, walk(10.0, 5.0, mid.destinationPoint(2.0, 90.0))).isEmpty())
        assertTrue(crossings(road, walk(10.0, 90.0, mid.destinationPoint(60.0, 90.0))).isEmpty())
        val main = northRoad("highway" to "tertiary", "name" to "Main")
        val side = PaintedRoads.Way(mapOf("highway" to "tertiary", "name" to "Side"), listOf(mid.destinationPoint(100.0, 270.0), mid, mid.destinationPoint(100.0, 90.0)))
        assertTrue(crossings(main, side, walk(26.0, 45.0)).isEmpty())
    }

    @Test fun `the live query asks for curb points and the side roads crossings touch, and only marked crossings keep their side road`() {
        val q = PaintedRoads.overpassQuery("(1,2,3,4)")
        assertTrue(q.contains("node[\"barrier\"=\"kerb\"](1,2,3,4);"))
        assertTrue(q.contains("way(bn.v)[\"highway\"~\"^(service|busway)$\"];"))
        val aisle = northRoad("highway" to "service", "service" to "parking_aisle")
        fun walkOver(vararg t: Pair<String, String>) = PaintedRoads.Way(mapOf("highway" to "footway", "footway" to "crossing", *t), listOf(mid.destinationPoint(4.0, 270.0), mid, mid.destinationPoint(4.0, 90.0)))
        fun kept(x: PaintedRoads.Way) = PaintedRoads.crossedSideRoads(listOf(road, aisle, x), emptyList()).filter { it.tags["highway"] == "service" }
        assertEquals(mapOf("highway" to "service"), kept(walkOver("crossing" to "marked")).single().tags)
        assertTrue(kept(walkOver()).isEmpty())
        assertTrue(kept(walkOver("crossing" to "unmarked")).isEmpty())
    }
}
