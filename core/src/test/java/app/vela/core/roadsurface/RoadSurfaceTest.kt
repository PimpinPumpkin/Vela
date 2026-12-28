package app.vela.core.roadsurface

import app.vela.core.data.PaintedRoads
import app.vela.core.model.LatLng
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/** The pavement: distance transform, contour, and the shapes of streets, corners, gaps and sidewalks. */
class RoadSurfaceTest {
    private val lat0 = 38.5449; private val lng0 = -121.7405
    private val kx = 111_320.0 * cos(Math.toRadians(lat0)); private val ky = 110_540.0
    private fun ll(x: Double, y: Double) = LatLng(lat0 + y / ky, lng0 + x / kx)
    private fun way(tags: Map<String, String>, vararg xy: Pair<Double, Double>) = PaintedRoads.Way(tags, xy.map { ll(it.first, it.second) })
    private val win = RoadSurface.Window(lat0, lng0, 60.0, 60.0, 0.35)

    @Test fun `distance transform matches brute force`() {
        val w = 23; val h = 17
        val rnd = java.util.Random(7)
        val seeds = List(6) { rnd.nextInt(w) to rnd.nextInt(h) }
        val a = FloatArray(w * h) { Edt.INF }
        for ((x, y) in seeds) a[y * w + x] = 0f
        Edt.squared(a, w, h)
        for (y in 0 until h) for (x in 0 until w) {
            val want = seeds.minOf { (sx, sy) -> ((x - sx) * (x - sx) + (y - sy) * (y - sy)).toFloat() }
            assertEquals("cell $x,$y", want, a[y * w + x], 1e-3f)
        }
    }

    @Test fun `contour of a disc is one counter-clockwise ring of the right area, a ring field has a hole`() {
        val w = 60; val h = 60
        val disc = FloatArray(w * h) { val x = it % w - 30; val y = it / w - 30; 12f - sqrt((x * x + y * y).toFloat()) }
        val rings = Contour(disc, w, h).rings(0.0, 0.0, 1.0)
        assertEquals(1, rings.size)
        val a = Rings.area(rings[0])
        assertTrue("area $a", a > 0)
        assertEquals(PI * 144, a, 4.0)
        val ring = FloatArray(w * h) { val x = it % w - 30; val y = it / w - 30; val d = sqrt((x * x + y * y).toFloat()); minOf(20f - d, d - 8f) }
        val r2 = Contour(ring, w, h).rings(0.0, 0.0, 1.0)
        assertEquals(2, r2.size)
        assertEquals(1, r2.count { Rings.area(it) > 0 }); assertEquals(1, r2.count { Rings.area(it) < 0 })
    }

    @Test fun `a straight street has its width, a sidewalk band, and nothing past it`() {
        val r = RoadSurface.build(listOf(way(mapOf("highway" to "residential", "width" to "10"), -80.0 to 0.0, 80.0 to 0.0)), win)
        assertNotNull(r); r!!
        assertTrue(r.surfaceContains(0.0, 0.0)); assertTrue(r.surfaceContains(30.0, 4.5)); assertTrue(r.surfaceContains(30.0, -4.5))
        assertFalse(r.surfaceContains(30.0, 5.5)); assertFalse(r.surfaceContains(30.0, -5.5))
        assertTrue(r.sidewalkContains(30.0, 6.5)); assertTrue(r.sidewalkContains(30.0, -6.5))
        assertFalse(r.sidewalkContains(30.0, 8.0))
        assertEquals(1, r.surface.size); assertEquals(0, r.surface[0].holes.size)
    }

    @Test fun `no sidewalk where the tags say none`() {
        val r = RoadSurface.build(listOf(way(mapOf("highway" to "residential", "width" to "10", "sidewalk" to "no"), -80.0 to 0.0, 80.0 to 0.0)), win)!!
        assertTrue(r.surfaceContains(0.0, 4.0))
        assertFalse(r.sidewalkContains(0.0, 6.5))
        assertTrue(r.sidewalk.isEmpty())
    }

    @Test fun `a T junction gets a rounded curb return, not a square corner`() {
        val tags = mapOf("highway" to "residential", "width" to "10")
        val r = RoadSurface.build(listOf(
            way(tags, -80.0 to 0.0, 0.0 to 0.0, 80.0 to 0.0),
            way(tags, 0.0 to 0.0, 0.0 to 80.0),
        ), win)!!
        // the square inside corner is at (5, 5); the fillet of 4.5 m fills the part of the corner square outside the arc
        assertTrue("fill near the corner", r.surfaceContains(5.6, 5.6))
        assertTrue(r.surfaceContains(6.0, 5.3))
        assertFalse("arc is round, the far corner stays open", r.surfaceContains(9.0, 9.0))
        // the arm and the bar are plain road
        assertTrue(r.surfaceContains(0.0, 40.0)); assertTrue(r.surfaceContains(40.0, 0.0))
        assertFalse(r.surfaceContains(20.0, 20.0))
        // the sidewalk follows the curve: 1.5 m outside the arc is band, the arc's center (4.5 m out) is not
        assertFalse(r.surfaceContains(7.4, 7.4))
        assertTrue(r.sidewalkContains(7.4, 7.4))
        assertFalse(r.sidewalkContains(9.5, 9.5))
    }

    @Test fun `the gap between two carriageways stays open away from a junction`() {
        val one = mapOf("highway" to "primary", "width" to "6", "oneway" to "yes")
        val r = RoadSurface.build(listOf(
            way(one, -80.0 to -6.0, 80.0 to -6.0),
            way(one, 80.0 to 6.0, -80.0 to 6.0),
        ), win)!!
        assertTrue(r.surfaceContains(0.0, 4.0)); assertTrue(r.surfaceContains(0.0, -4.0))
        assertFalse("a 6 m median is not filled by the closing", r.surfaceContains(0.0, 0.0))
    }

    @Test fun `ways outside the window or not streets build nothing`() {
        assertNull(RoadSurface.build(listOf(way(mapOf("highway" to "residential"), 500.0 to 500.0, 600.0 to 500.0)), win))
        assertNull(RoadSurface.build(listOf(way(mapOf("highway" to "footway"), -50.0 to 0.0, 50.0 to 0.0)), win))
    }

    @Test fun `geojson holds a surface and a sidewalk feature with closed rings`() {
        val r = RoadSurface.build(listOf(way(mapOf("highway" to "residential", "width" to "10"), -80.0 to 0.0, 80.0 to 0.0)), win)!!
        val fc = JSONObject(r.toGeoJson())
        val feats = fc.getJSONArray("features")
        assertEquals(2, feats.length())
        assertEquals("sidewalk", feats.getJSONObject(0).getJSONObject("properties").getString("k"))
        assertEquals("surface", feats.getJSONObject(1).getJSONObject("properties").getString("k"))
        val coords = feats.getJSONObject(1).getJSONObject("geometry").getJSONArray("coordinates")
        val ring = coords.getJSONArray(0).getJSONArray(0)
        assertEquals(ring.getJSONArray(0).getDouble(0), ring.getJSONArray(ring.length() - 1).getDouble(0), 0.0)
        assertEquals(ring.getJSONArray(0).getDouble(1), ring.getJSONArray(ring.length() - 1).getDouble(1), 0.0)
        // the numbers are real longitudes and latitudes near the window center
        assertEquals(lng0, ring.getJSONArray(0).getDouble(0), 0.002); assertEquals(lat0, ring.getJSONArray(0).getDouble(1), 0.002)
    }

    @Test fun `cell size grows only when the window would pass the cell cap`() {
        assertEquals(0.35, RoadSurface.cellFor(100.0 * 100.0), 1e-9)
        assertEquals(sqrt(600.0 * 1000.0 / 600_000.0), RoadSurface.cellFor(600.0 * 1000.0), 1e-9)
    }

    @Test fun `a straight way gives straight curb and sidewalk lines`() {
        val r = RoadSurface.build(listOf(way(mapOf("highway" to "residential", "width" to "10"), -80.0 to 3.0, 80.0 to 3.0)), win)!!
        fun check(poly: RoadSurface.Poly, offset: Double) {
            var seen = 0
            val o = poly.outer
            for (i in 0 until o.size / 2) {
                val x = o[2 * i]; val y = o[2 * i + 1]
                if (kotlin.math.abs(x) < 59.0) { seen++; assertEquals("x=$x", offset, kotlin.math.abs(y - 3.0), 0.08) }
            }
            assertTrue("a straight edge needs few vertices, got ${o.size / 2}", o.size / 2 <= 8)
        }
        check(r.surface[0], 5.0)
        check(r.sidewalk[0], 7.0)
    }

    @Test fun `a gap wider than the curb radius between two carriageways stays open at a junction`() {
        val one = mapOf("highway" to "primary", "width" to "6", "oneway" to "yes")
        val cross = mapOf("highway" to "residential", "width" to "8")
        // carriageways 6 m apart (center lines 12 m), both ending on a cross street at x = 0
        val r = RoadSurface.build(listOf(
            way(one, -80.0 to -6.0, 0.0 to -6.0), way(one, 0.0 to 6.0, -80.0 to 6.0),
            way(cross, 0.0 to -40.0, 0.0 to -6.0, 0.0 to 6.0, 0.0 to 40.0),
        ), win)!!
        assertFalse(r.surfaceContains(-30.0, 0.0))
        assertTrue(r.surfaceContains(-30.0, 4.0))
    }

    private fun loop(side: Double): RoadSurface.Result {
        val t = mapOf("highway" to "residential", "width" to "7", "oneway" to "yes")
        val h = side / 2
        return RoadSurface.build(listOf(way(t, -h to -h, h to -h), way(t, h to -h, h to h), way(t, h to h, -h to h), way(t, -h to h, -h to -h)), win)!!
    }

    @Test fun `a pocket under 10 m2 inside a ring of streets is filled, a real island stays open`() {
        val small = loop(14.0)
        assertTrue("pocket of about 6 m2 is closed", small.surface.all { it.holes.isEmpty() })
        assertTrue(small.surfaceContains(0.0, 0.0))
        val big = loop(24.0)
        assertTrue("a 17 m block in the ring stays a hole", big.surface.any { it.holes.isNotEmpty() })
        assertFalse(big.surfaceContains(0.0, 0.0))
    }

    @Test fun `a service road has no sidewalk, a freeway has an outline of its own, a bridge none here`() {
        val alley = RoadSurface.build(listOf(way(mapOf("highway" to "service"), -80.0 to 0.0, 80.0 to 0.0)), win)!!
        assertTrue(alley.surfaceContains(0.0, 2.0)); assertFalse(alley.surfaceContains(0.0, 3.0)); assertTrue(alley.sidewalk.isEmpty())
        val fwy = mapOf("highway" to "motorway", "lanes" to "3", "oneway" to "yes")
        val deck = RoadSurface.build(listOf(way(fwy, -80.0 to 0.0, 80.0 to 0.0)), win)!!
        assertTrue(deck.freeway.isNotEmpty()); assertTrue(deck.toGeoJson().contains("\"fwy\":true"))
        val street = RoadSurface.build(listOf(way(mapOf("highway" to "residential"), -80.0 to 0.0, 80.0 to 0.0)), win)!!
        assertTrue(street.freeway.isEmpty()); assertFalse(street.toGeoJson().contains("fwy"))
        assertNull(RoadSurface.build(listOf(way(fwy + ("bridge" to "yes"), -80.0 to 0.0, 80.0 to 0.0)), win))
    }
}
