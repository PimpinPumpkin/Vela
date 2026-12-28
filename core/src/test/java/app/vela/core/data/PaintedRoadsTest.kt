package app.vela.core.data

import app.vela.core.data.PaintedRoads.Kind
import app.vela.core.model.LatLng
import app.vela.core.model.bearingTo
import app.vela.core.model.destinationPoint
import app.vela.core.model.distanceTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaintedRoadsTest {
    private val line = listOf(LatLng(38.545, -121.740), LatLng(38.546, -121.740))
    private fun marks(vararg tags: Pair<String, String>) = PaintedRoads.build(listOf(PaintedRoads.Way(mapOf(*tags), line)))
    private fun offsets(m: List<PaintedRoads.Mark>, k: Kind) = m.filter { it.kind == k }.map { it.offsetM }.sorted()

    @Test fun `two-way two lanes is one center line`() {
        val m = marks("highway" to "secondary", "lanes" to "2")
        assertEquals(listOf(0.0), offsets(m, Kind.CENTER))
        assertTrue(offsets(m, Kind.LANE).isEmpty())
    }

    @Test fun `two-way four lanes has a center and one divider each side`() {
        val m = marks("highway" to "primary", "lanes" to "4")
        assertEquals(listOf(0.0), offsets(m, Kind.CENTER))
        assertEquals(listOf(-PaintedRoads.LANE_M, PaintedRoads.LANE_M), offsets(m, Kind.LANE))
    }

    @Test fun `uneven split moves the center line`() {
        val m = marks("highway" to "primary", "lanes" to "3", "lanes:forward" to "2", "lanes:backward" to "1")
        // 3 lanes, 9.9 m: backward lane on the left, so the center sits one lane in from the left edge.
        assertEquals(-1.65, offsets(m, Kind.CENTER).single(), 1e-9)
        assertEquals(1.65, offsets(m, Kind.LANE).single(), 1e-9)
    }

    @Test fun `one-way three lanes has two dividers and no center`() {
        val m = marks("highway" to "secondary", "oneway" to "yes", "lanes" to "3")
        assertTrue(offsets(m, Kind.CENTER).isEmpty())
        assertEquals(listOf(-1.65, 1.65), offsets(m, Kind.LANE).map { Math.round(it * 100) / 100.0 })
    }

    @Test fun `an untagged residential street gets no lines`() {
        assertTrue(marks("highway" to "residential").none { it.kind == Kind.CENTER || it.kind == Kind.LANE })
    }

    @Test fun `an untagged two-way street with bike lanes gets a center line`() {
        val m = marks("highway" to "residential", "cycleway" to "lane")
        assertEquals(listOf(0.0), offsets(m, Kind.CENTER))
        assertEquals(2, offsets(m, Kind.BIKE).size)
    }

    @Test fun `bike lane on a one-way is on the right`() {
        val m = marks("highway" to "tertiary", "oneway" to "yes", "lanes" to "1", "cycleway" to "lane")
        assertEquals(listOf(PaintedRoads.LANE_M / 2 + PaintedRoads.BIKE_OUT_M), offsets(m, Kind.BIKE))
    }

    @Test fun `unmarked crossings are not painted while untagged footway crossings are`() {
        assertTrue(marks("highway" to "footway", "footway" to "crossing", "crossing" to "unmarked").isEmpty())
        assertTrue(marks("highway" to "footway", "footway" to "crossing", "crossing:markings" to "no").isEmpty())
        assertEquals(1, marks("highway" to "footway", "footway" to "crossing").size)
        assertEquals(1, marks("highway" to "footway", "footway" to "crossing", "crossing" to "uncontrolled").size)
        assertEquals(1, marks("highway" to "footway", "footway" to "crossing", "crossing:markings" to "zebra").size)
    }

    @Test fun `markings stop short of an intersection but the surface does not`() {
        // A two-way street with bike lanes crossed halfway by a differently named street.
        val a = LatLng(38.545, -121.740); val mid = LatLng(38.5455, -121.740); val b = LatLng(38.546, -121.740)
        val main = PaintedRoads.Way(mapOf("highway" to "tertiary", "name" to "Main", "cycleway" to "lane"), listOf(a, mid, b))
        val cross = PaintedRoads.Way(mapOf("highway" to "residential", "name" to "Cross"), listOf(LatLng(38.5455, -121.7405), mid, LatLng(38.5455, -121.7395)))
        val m = PaintedRoads.build(listOf(main, cross))
        val centers = m.filter { it.kind == Kind.CENTER }
        assertEquals("one center piece each side of the junction", 2, centers.size)
        for (c in centers) assertTrue(c.points.none { it == mid })
        val surface = m.single { it.kind == Kind.SURFACE }
        assertEquals(listOf(a, mid, b), surface.points)
    }

    // A north-running street crossed at its far end by an east-west street (a junction).
    private val south = LatLng(38.5450, -121.7400)
    private val junction = LatLng(38.5460, -121.7400)
    private fun crossStreet() = PaintedRoads.Way(mapOf("highway" to "residential", "name" to "Cross"),
        listOf(LatLng(38.5460, -121.7410), junction, LatLng(38.5460, -121.7390)))

    @Test fun `turn arrows sit in their lanes before the junction`() {
        val main = PaintedRoads.Way(mapOf("highway" to "secondary", "name" to "Main", "oneway" to "yes",
            "turn:lanes" to "left|through|through;right"), listOf(south, junction))
        val arrows = PaintedRoads.build(listOf(main, crossStreet())).filter { it.kind == Kind.ARROW }
        assertEquals(listOf("arrow-left", "arrow-through", "arrow-through-right"), arrows.map { it.icon })
        // Heading north; lanes left to right = west to east; all short of the junction.
        assertTrue(arrows.zipWithNext().all { (a, b) -> a.points[0].lng < b.points[0].lng })
        assertTrue(arrows.all { it.points[0].lat < junction.lat && Math.abs(it.rotDeg) < 1.0 || Math.abs(it.rotDeg - 360) < 1.0 })
    }

    @Test fun `a signal at a junction gets a stop line on the approaching half`() {
        val main = PaintedRoads.Way(mapOf("highway" to "secondary", "name" to "Main", "lanes" to "2"), listOf(south, junction))
        val sig = PaintedRoads.Node(mapOf("highway" to "traffic_signals"), junction)
        val stops = PaintedRoads.build(listOf(main, crossStreet()), listOf(sig), country = "US").filter { it.kind == Kind.STOP }
        // Main's northbound approach: the line sits ~8.5 m south of the junction, across the east half.
        val line = stops.single { it.points.all { p -> p.lat < junction.lat - 0.00005 } }
        assertTrue(line.points.all { it.lng >= -121.74001 })
        assertTrue(line.points.any { it.lng > -121.73999 })
    }

    @Test fun `a marked crossing node becomes a crosswalk across the road`() {
        val mid = LatLng(38.5455, -121.7400)
        val main = PaintedRoads.Way(mapOf("highway" to "secondary", "name" to "Main", "lanes" to "2"), listOf(south, mid, junction))
        val x = PaintedRoads.Node(mapOf("highway" to "crossing", "crossing" to "marked"), mid)
        val cw = PaintedRoads.build(listOf(main), listOf(x)).filter { it.kind == Kind.CROSSWALK }
        assertEquals(1, cw.size)
        assertTrue(cw[0].points[0].lng < -121.7400 && cw[0].points[1].lng > -121.7400)
    }

    @Test fun `a divided road gets a median between its halves`() {
        val off = 0.00025 // ~22 m apart
        val nb = PaintedRoads.Way(mapOf("highway" to "primary", "name" to "Blvd", "oneway" to "yes", "lanes" to "2"),
            listOf(LatLng(38.5400, -121.7400), LatLng(38.5450, -121.7400)))
        val sb = PaintedRoads.Way(mapOf("highway" to "primary", "name" to "Blvd", "oneway" to "yes", "lanes" to "2"),
            listOf(LatLng(38.5450, -121.7400 + off), LatLng(38.5400, -121.7400 + off)))
        val med = PaintedRoads.build(listOf(nb, sb)).filter { it.kind == Kind.MEDIAN }
        assertEquals(1, med.size)
        assertTrue(med[0].points.all { it.lng > -121.7400 && it.lng < -121.7400 + off })
        assertTrue("gap minus both carriageways", med[0].widthM in 10.0..16.0)
    }

    @Test fun `a slanted crossing is squared to the road so its bars stay parallel to it`() {
        // A north-south street crossed by a footway mapped about 25 degrees off square.
        val road = PaintedRoads.Way(mapOf("highway" to "tertiary", "name" to "Main"), listOf(LatLng(38.5440, -121.7400), LatLng(38.5460, -121.7400)))
        val mid = LatLng(38.5450, -121.7400)
        val a = mid.destinationPoint(8.0, 245.0); val b = mid.destinationPoint(8.0, 65.0)
        val cw = PaintedRoads.Way(mapOf("highway" to "footway", "footway" to "crossing", "crossing" to "zebra"), listOf(a, b))
        val m = PaintedRoads.build(listOf(road, cw)).single { it.kind == Kind.CROSSWALK }
        val bearing = m.points.first().bearingTo(m.points.last())
        assertEquals("square across a north-south road", 90.0, bearing % 180.0, 1.0)
        val len = m.points.first().distanceTo(m.points.last())
        assertEquals("cut to the drawn road surface: 12.12 m modeled + 0.6 m", 12.72, len, 0.5)
    }

    @Test fun `a crossing within half a degree of square, or far from any road, is left as mapped, a few degrees off is squared`() {
        val road = PaintedRoads.Way(mapOf("highway" to "tertiary", "name" to "Main"), listOf(LatLng(38.5440, -121.7400), LatLng(38.5460, -121.7400)))
        val mid = LatLng(38.5450, -121.7400)
        val tags = mapOf("highway" to "footway", "footway" to "crossing", "crossing" to "zebra")
        // 0.4 and 4 degrees off square: both become a true rectangle square to the road, cut to the drawn road surface (12.12 m modeled + 0.6 m).
        for (bearing in listOf(269.6, 266.0)) {
            val near = listOf(mid.destinationPoint(8.0, bearing), mid.destinationPoint(8.0, bearing - 180.0))
            val m = PaintedRoads.build(listOf(road, PaintedRoads.Way(tags, near))).single { it.kind == Kind.CROSSWALK }.points
            assertEquals(0.0, Math.cos(Math.toRadians(m.first().bearingTo(m.last()))), 0.0005)
            assertEquals(12.72, m.first().distanceTo(m.last()), 0.1)
        }
        // A crossing far from any public road (e.g. private shopping-mall parking lot) is dropped instead of floating in open lots.
        val farMid = LatLng(38.5450, -121.7420)
        val slant = listOf(farMid.destinationPoint(8.0, 245.0), farMid.destinationPoint(8.0, 65.0))
        assertTrue(PaintedRoads.build(listOf(road, PaintedRoads.Way(tags, slant))).none { it.kind == Kind.CROSSWALK })
    }

    @Test fun `divided four-way intersection emits an interior fill polygon and suppresses short interior arrows`() {
        val d = 0.00018 // ~18 m divided carriageway spacing
        val nb = PaintedRoads.Way(mapOf("highway" to "primary", "name" to "Blvd", "oneway" to "yes", "lanes" to "2", "turn:lanes" to "left|through"),
            listOf(LatLng(38.5440, -121.7400), LatLng(38.5450, -121.7400), LatLng(38.5450 + d, -121.7400), LatLng(38.5460, -121.7400)))
        val sb = PaintedRoads.Way(mapOf("highway" to "primary", "name" to "Blvd", "oneway" to "yes", "lanes" to "2"),
            listOf(LatLng(38.5460, -121.7400 - d), LatLng(38.5450 + d, -121.7400 - d), LatLng(38.5450, -121.7400 - d), LatLng(38.5440, -121.7400 - d)))
        val eb = PaintedRoads.Way(mapOf("highway" to "secondary", "name" to "Ave", "oneway" to "yes", "lanes" to "2"),
            listOf(LatLng(38.5450, -121.7410), LatLng(38.5450, -121.7400 - d), LatLng(38.5450, -121.7400), LatLng(38.5450, -121.7390)))
        val wb = PaintedRoads.Way(mapOf("highway" to "secondary", "name" to "Ave", "oneway" to "yes", "lanes" to "2"),
            listOf(LatLng(38.5450 + d, -121.7390), LatLng(38.5450 + d, -121.7400), LatLng(38.5450 + d, -121.7400 - d), LatLng(38.5450 + d, -121.7410)))
        val m = PaintedRoads.build(listOf(nb, sb, eb, wb), country = "CA")
        assertTrue("divided intersection gets interior surface fill", m.any { it.kind == Kind.INTERSECTION && it.points.size >= 4 })
        // No arrow placed inside the ~18 m interior connector between eb and wb.
        val interiorArrows = m.filter { it.kind == Kind.ARROW && it.points[0].lat in 38.5450..(38.5450 + d) }
        assertTrue("no floating arrows inside divided intersection", interiorArrows.isEmpty())
    }

    @Test fun `signalized urban trunk boulevard skips freeway edge lines`() {
        val a = LatLng(38.5440, -121.7400); val mid = LatLng(38.5450, -121.7400); val b = LatLng(38.5460, -121.7400)
        val trunk = PaintedRoads.Way(mapOf("highway" to "trunk", "name" to "Main St", "oneway" to "yes", "lanes" to "3"), listOf(a, mid, b))
        val sig = PaintedRoads.Node(mapOf("highway" to "traffic_signals"), mid)
        val m = PaintedRoads.build(listOf(trunk), listOf(sig), country = "CA")
        assertTrue("signalized urban trunk emits no freeway edge lines", m.none { it.kind == Kind.EDGE })
    }

    @Test fun `drive paint builds freeway edges, tertiary lanes, center, arrows, and crosswalks`() {
        val fwy = PaintedRoads.Way(
            mapOf("highway" to "motorway", "oneway" to "yes", "lanes" to "3", "name" to "US-101"),
            listOf(LatLng(38.5400, -121.7400), LatLng(38.5425, -121.7400), LatLng(38.5450, -121.7400)),
        )
        val tert = PaintedRoads.Way(
            mapOf("highway" to "tertiary", "lanes" to "4", "name" to "Oak Ave"),
            listOf(LatLng(38.5460, -121.7410), LatLng(38.5460, -121.7390)),
        )
        val cw = PaintedRoads.Way(
            mapOf("highway" to "footway", "footway" to "crossing"),
            listOf(LatLng(38.5459, -121.7400), LatLng(38.5461, -121.7400)),
        )
        val m = PaintedRoads.build(listOf(fwy, tert, cw), mainlineArrows = true, country = "US")
        assertTrue("freeway edge lines present during drive", m.any { it.kind == Kind.EDGE && it.freeway })
        assertTrue("freeway cream median edge in US", m.any { it.kind == Kind.EDGE && it.freeway && it.color == PaintedRoads.Color.CREAM })
        assertTrue("tertiary lane dividers built during drive", m.any { it.kind == Kind.LANE && !it.freeway })
        assertTrue("center line built during drive", m.any { it.kind == Kind.CENTER && it.color == PaintedRoads.Color.YELLOW })
        assertTrue("crosswalk built during drive", m.any { it.kind == Kind.CROSSWALK })
        assertTrue("mainline arrows built during drive", m.any { it.kind == Kind.ARROW })
    }

    @Test fun `long crossing over divided road splits per carriageway instead of painting across the median`() {
        val lat = 38.5440; val lng = -121.7400
        val kx = 111_320.0 * Math.cos(Math.toRadians(lat)); val ky = 110_540.0
        fun at(x: Double, y: Double) = LatLng(lat + y / ky, lng + x / kx)
        // Two one-way carriageways separated by an 18 m centerline spacing (~8 m median gap between pavements).
        val sb = PaintedRoads.Way(mapOf("highway" to "secondary", "name" to "Main St", "oneway" to "yes", "lanes" to "2"), listOf(at(-9.0, 60.0), at(-9.0, -60.0)))
        val nb = PaintedRoads.Way(mapOf("highway" to "secondary", "name" to "Main St", "oneway" to "yes", "lanes" to "2"), listOf(at(9.0, -60.0), at(9.0, 60.0)))
        val longXw = PaintedRoads.Way(mapOf("highway" to "footway", "footway" to "crossing", "crossing" to "traffic_signals"), listOf(at(-18.0, 0.0), at(18.0, 0.0)))
        val m = PaintedRoads.build(listOf(sb, nb, longXw), mainlineArrows = true, country = "CA")
        val xws = m.filter { it.kind == Kind.CROSSWALK }
        assertEquals("split into two carriageway bands, not one band across the median", 2, xws.size)
        for (cw in xws) {
            val len = cw.points.first().distanceTo(cw.points.last())
            assertTrue("each band fits the carriageway the map draws (got $len m)", len in 8.0..9.2)
        }
    }

    @Test fun `drive mode skips stray edge lines on one-lane ramps and suppresses interior intersection dashes`() {
        val lat = 38.5440; val lng = -121.7400
        val kx = 111_320.0 * Math.cos(Math.toRadians(lat)); val ky = 110_540.0
        fun at(x: Double, y: Double) = LatLng(lat + y / ky, lng + x / kx)
        val ramp = PaintedRoads.Way(mapOf("highway" to "motorway_link", "oneway" to "yes", "lanes" to "1"), listOf(at(-100.0, 0.0), at(100.0, 0.0)))
        val mRamp = PaintedRoads.build(listOf(ramp), mainlineArrows = true, country = "CA")
        assertTrue("1-lane motorway_link gets no stray cream edge lines during drive", mRamp.none { it.kind == Kind.EDGE })

        // Divided 4-way intersection in drive mode: no lane dashes inside the 16 m interior connector!
        val eb = PaintedRoads.Way(mapOf("highway" to "primary", "name" to "Ave", "oneway" to "yes", "lanes" to "3"), listOf(at(-80.0, -8.0), at(0.0, -8.0), at(80.0, -8.0)))
        val wb = PaintedRoads.Way(mapOf("highway" to "primary", "name" to "Ave", "oneway" to "yes", "lanes" to "3"), listOf(at(80.0, 8.0), at(0.0, 8.0), at(-80.0, 8.0)))
        val nb = PaintedRoads.Way(mapOf("highway" to "primary", "name" to "Trail", "oneway" to "yes", "lanes" to "3"), listOf(at(0.0, -80.0), at(0.0, -8.0), at(0.0, 8.0), at(0.0, 80.0)))
        val mDrive = PaintedRoads.build(listOf(eb, wb, nb), mainlineArrows = true, country = "CA")
        val interiorLanes = mDrive.filter { it.kind == Kind.LANE && it.points.any { p -> Math.abs(p.lat - lat) * ky < 7.5 && Math.abs(p.lng - lng) * kx < 4.0 } }
        assertTrue("no lane dashes inside the divided intersection box", interiorLanes.isEmpty())
    }

    @Test fun `on the map's own roads a crosswalk runs from edge to edge and no second surface is laid`() {
        val road = PaintedRoads.Way(mapOf("highway" to "tertiary", "lanes" to "2", "name" to "Main"), listOf(LatLng(38.5440, -121.7400), LatLng(38.5460, -121.7400)))
        val cw = PaintedRoads.Way(mapOf("highway" to "footway", "footway" to "crossing"), listOf(LatLng(38.5450, -121.74008), LatLng(38.5450, -121.73992)))
        val m = PaintedRoads.build(listOf(road, cw), country = "US", mapRoads = true)
        val walk = m.single { it.kind == Kind.CROSSWALK }.points
        val drawn = PaintedRoads.basemapWidth40M(road.tags, false) * Math.cos(Math.toRadians(38.545)) / Math.cos(Math.toRadians(40.0))
        assertEquals(drawn, walk[0].distanceTo(walk[1]), 0.3)
        assertTrue(m.none { it.kind == Kind.SURFACE })
        assertTrue(PaintedRoads.build(listOf(road, cw), country = "US").any { it.kind == Kind.SURFACE })
    }
}
