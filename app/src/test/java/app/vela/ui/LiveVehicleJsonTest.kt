package app.vela.ui

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The vehicle sources' GeoJSON writer, the update cadence and the allocation-free geometry helpers. Fixture area: Davis/Sacramento. */
class LiveVehicleJsonTest {

    private fun coord(v: Double, q: Double = 0.0): String {
        val sb = StringBuilder()
        if (q > 0.0) VehicleJson.appendSnapped(sb, v, q) else VehicleJson.appendCoord(sb, v)
        return sb.toString()
    }

    @Test fun `coordinates print with seven decimals and no minus on a negative zero`() {
        assertEquals("38.5449000", coord(38.5449))
        assertEquals("-121.7405000", coord(-121.7405))
        assertEquals("0.0000001", coord(0.0000001))
        assertEquals("0.0000000", coord(-0.00000001))
        assertEquals("-0.0000010", coord(-0.000001))
        assertEquals("0", coord(Double.NaN))
        assertEquals("0", coord(Double.POSITIVE_INFINITY))
    }

    @Test fun `strings are escaped like JSON`() {
        val sb = StringBuilder()
        VehicleJson.appendString(sb, "a\"b\\c\nd\u0001e")
        assertEquals("\"a\\\"b\\\\c\\nd\\u0001e\"", sb.toString())
        assertEquals("\"\"", StringBuilder().also { VehicleJson.appendString(it, "") }.toString())
        assertEquals("\"Route 3\"", StringBuilder().also { VehicleJson.appendString(it, "Route 3") }.toString())
    }

    @Test fun `a written collection parses with every property a layer reads`() {
        val sb = StringBuilder()
        VehicleJson.begin(sb)
        val prefix = VehicleJson.pointPrefix("#1a73e8", "3 \"Express\"", "#ffffff", false, "d:v1", true)
        VehicleJson.appendPoint(sb, prefix, 1, "vela-veh-bs-1a73e8", 270.4, false, false, 38.5449, -121.7405, 0.0)
        sb.append(',')
        VehicleJson.appendPoint(sb, prefix, 2, null, -10.0, true, true, 38.55, -121.74, 0.0)
        VehicleJson.end(sb)
        val root = JSONObject(sb.toString())
        assertEquals("FeatureCollection", root.getString("type"))
        val feats = root.getJSONArray("features")
        assertEquals(2, feats.length())
        val p0 = feats.getJSONObject(0).getJSONObject("properties")
        assertEquals("3 \"Express\"", p0.getString("label"))
        assertEquals("#1a73e8", p0.getString("color"))
        assertEquals("#ffffff", p0.getString("tc"))
        assertEquals("d:v1", p0.getString("vid"))
        assertTrue(p0.getBoolean("live")); assertFalse(p0.getBoolean("rail"))
        assertFalse(p0.getBoolean("dot")); assertTrue(p0.getBoolean("spr")); assertFalse(p0.getBoolean("shape"))
        assertEquals("vela-veh-bs-1a73e8", p0.getString("img"))
        assertEquals(270, p0.getInt("hd"))
        assertEquals(0, p0.getInt("sk")); assertFalse(p0.getBoolean("sel")); assertFalse(p0.getBoolean("dim"))
        val c0 = feats.getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates")
        assertEquals(-121.7405, c0.getDouble(0), 1e-9)
        assertEquals(38.5449, c0.getDouble(1), 1e-9)
        val p1 = feats.getJSONObject(1).getJSONObject("properties")
        assertTrue(p1.getBoolean("shape")); assertTrue(p1.getBoolean("sel")); assertTrue(p1.getBoolean("dim"))
        assertEquals(1, p1.getInt("sk"))
        assertEquals(350, p1.getInt("hd")) // -10 degrees reads as 350
        assertFalse(p1.has("img"))
    }

    @Test fun `polygons parse and carry the properties the shape layers read`() {
        val ring = doubleArrayOf(-121.0, 38.0, -121.0001, 38.0, -121.0001, 38.0001, -121.0, 38.0001, -121.0, 38.0)
        val sb = StringBuilder()
        VehicleJson.begin(sb)
        VehicleJson.appendFlatPolygon(sb, "#d52b1e", true, false, true, ring, 5, 0.0)
        sb.append(',')
        VehicleJson.appendSolidPolygon(sb, "#d52b1e", "#e6736b", 3.2, 2.9, ring, 5, 0.0)
        VehicleJson.end(sb)
        val feats = JSONObject(sb.toString()).getJSONArray("features")
        val flat = feats.getJSONObject(0)
        assertEquals("#d52b1e", flat.getJSONObject("properties").getString("c"))
        assertTrue(flat.getJSONObject("properties").getBoolean("hollow"))
        assertTrue(flat.getJSONObject("properties").getBoolean("sel"))
        val r = flat.getJSONObject("geometry").getJSONArray("coordinates").getJSONArray(0)
        assertEquals(5, r.length())
        assertEquals(-121.0001, r.getJSONArray(1).getDouble(0), 1e-9)
        assertEquals(38.0001, r.getJSONArray(2).getDouble(1), 1e-9)
        val solid = feats.getJSONObject(1).getJSONObject("properties")
        assertEquals("#e6736b", solid.getString("cl"))
        assertEquals(3.2, solid.getDouble("h"), 1e-9)
        assertEquals(2.9, solid.getDouble("hb"), 1e-9)
        assertEquals(VehicleJson.EMPTY.length, StringBuilder().also { VehicleJson.begin(it); VehicleJson.end(it) }.length)
    }

    @Test fun `a movement under the grid writes the same text and a bigger one does not`() {
        val q = VehicleJson.quantumDeg(1.0) // street zoom
        val a = coord(38.5449000, q)
        assertEquals(a, coord(38.5449000 + q * 0.1, q))
        assertTrue(a != coord(38.5449000 + q * 2.6, q))
    }

    @Test fun `the grid is a power of two between a seventh and a third of a pixel`() {
        for (mpp in listOf(0.05, 0.3, 1.0, 4.7, 19.0, 76.0)) {
            val q = VehicleJson.quantumDeg(mpp)
            val px = q * 111_320.0 / mpp
            assertTrue("mpp $mpp -> $px px", px in 0.1..0.31 || mpp < 0.1)
            assertEquals(0.0, Math.log(q) / Math.log(2.0) - Math.rint(Math.log(q) / Math.log(2.0)), 1e-9)
        }
    }

    @Test fun `updates come as often as a visible move can happen`() {
        assertEquals(500L, VehicleCadence.pointMs(76.0))   // z11: a bus moves a fraction of a pixel a second
        assertEquals(500L, VehicleCadence.pointMs(19.0))
        assertEquals(120L, VehicleCadence.pointMs(3.0))    // z14
        assertEquals(50L, VehicleCadence.pointMs(0.9))     // z17: frame time
        assertEquals(100L, VehicleCadence.shapeMs(0.9))    // footprints at 10 Hz
        assertEquals(500L, VehicleCadence.shapeMs(19.0))   // never faster than the points
    }

    @Test fun `a fast camera slows both sources and a slow one does not`() {
        val still = VehicleCadence.cameraMovePx(0.0, 0.0, 0.0, 1.0)
        assertFalse(VehicleCadence.fast(still))
        assertTrue(VehicleCadence.fast(VehicleCadence.cameraMovePx(40.0, 0.0, 0.0, 1.0))) // 40 px of pan
        assertTrue(VehicleCadence.fast(VehicleCadence.cameraMovePx(0.0, 0.0, 0.2, 1.0)))   // a zoom of 0.2
        assertFalse(VehicleCadence.fast(VehicleCadence.cameraMovePx(5.0, 0.0, 0.02, 1.0)))
        assertEquals(150L, VehicleCadence.pointInterval(0.9, true))
        assertEquals(50L, VehicleCadence.pointInterval(0.9, false))
        assertEquals(300L, VehicleCadence.shapeInterval(0.9, true))
        assertEquals(100L, VehicleCadence.shapeInterval(0.9, false))
        assertEquals(500L, VehicleCadence.pointInterval(19.0, true))
    }

    @Test fun `the garbage-free nearest picks the same vehicles as the sorting one`() {
        val rnd = java.util.Random(7)
        repeat(20) {
            val n = 80 + rnd.nextInt(200)
            val d2 = DoubleArray(n) { Math.floor(rnd.nextDouble() * 50.0) } // ties on purpose
            val forced = if (it % 2 == 0) -1 else rnd.nextInt(n)
            val want = VehicleShapes.nearest(d2, n, 60, forced)
            val got = BooleanArray(n + 5)
            VehicleShapes.nearestInto(d2, n, 60, forced, DoubleArray(n), got)
            for (i in 0 until n) assertEquals("n=$n forced=$forced i=$i", want[i], got[i])
        }
        val few = BooleanArray(10)
        VehicleShapes.nearestInto(DoubleArray(10), 10, 60, 3, DoubleArray(10), few)
        assertEquals(10, few.count { it })
    }

    @Test fun `a straight ring is the ring of the straight line`() {
        for (hd in listOf(0.0, 37.0, 90.0, 215.0, 300.0)) {
            val len = 12.0
            val (pts, cum, total) = VehicleShapes.straightLine(38.5449, -121.7405, hd, len, len / 2)
            val want = VehicleShapes.Buf()
            VehicleShapes.bodyRing(pts, cum, total, 0.0, len, 1.3, want, VehicleShapes.Dists(), DoubleArray(4))
            val got = VehicleShapes.Buf()
            VehicleShapes.straightRing(38.5449, -121.7405, hd, -len / 2, len / 2, 1.3, got)
            assertEquals(want.points, got.points)
            for (i in 0 until want.n) assertEquals("hd=$hd i=$i", want.a[i], got.a[i], 2e-8)
        }
    }

    @Test fun `text on a badge is the route's own when it reads and black or white when it does not`() {
        assertEquals("#ffffff", VehicleShapes.textOn("#d52b1e", "#ffffff"))
        assertEquals("#ffffff", VehicleShapes.textOn("#222222", "#333333")) // too close: contrast pick
        assertEquals("#000000", VehicleShapes.textOn("#f2b705", null))
        assertEquals("#000000", VehicleShapes.textOn("#f2b705", "#ffff00"))
        assertEquals("#1a1a1a", VehicleShapes.textOn("#f2b705", "#1a1a1a"))
    }

    /** The old way, kept here to measure against: Feature objects, Gson. */
    private fun oldFrame(n: Int, shapes: Int, tick: Int): String {
        val points = ArrayList<org.maplibre.geojson.Feature>(n)
        for (i in 0 until n) {
            val f = org.maplibre.geojson.Feature.fromGeometry(org.maplibre.geojson.Point.fromLngLat(-121.74 + i * 1e-4 + tick * 1e-6, 38.54 + i * 1e-4))
            f.addStringProperty("color", "#1a73e8"); f.addStringProperty("label", "3"); f.addStringProperty("tc", "#ffffff")
            f.addBooleanProperty("rail", false); f.addStringProperty("vid", "d:v$i"); f.addBooleanProperty("live", true)
            f.addBooleanProperty("dot", false); f.addBooleanProperty("spr", true); f.addBooleanProperty("shape", false)
            f.addStringProperty("img", "vela-veh-bs-1a73e8"); f.addNumberProperty("hd", 90.0); f.addNumberProperty("sk", 0)
            f.addBooleanProperty("sel", false); f.addBooleanProperty("dim", false)
            points += f
        }
        val polys = ArrayList<org.maplibre.geojson.Feature>()
        for (i in 0 until shapes) for (car in 0 until 2) {
            val ring = ArrayList<org.maplibre.geojson.Point>(8)
            for (j in 0 until 8) ring += org.maplibre.geojson.Point.fromLngLat(-121.74 + i * 1e-4 + j * 1e-6, 38.54 + car * 1e-5)
            val f = org.maplibre.geojson.Feature.fromGeometry(org.maplibre.geojson.Polygon.fromLngLats(listOf(ring)))
            f.addStringProperty("c", "#1a73e8"); f.addBooleanProperty("hollow", false); f.addBooleanProperty("dim", false); f.addBooleanProperty("sel", false)
            polys += f
        }
        return org.maplibre.geojson.FeatureCollection.fromFeatures(points).toJson() +
            org.maplibre.geojson.FeatureCollection.fromFeatures(polys).toJson()
    }

    private val sbP = StringBuilder(64 * 1024)
    private val sbF = StringBuilder(32 * 1024)
    private val ring = DoubleArray(20) { if (it % 2 == 0) -121.74 + it * 1e-6 else 38.54 }
    private val prefixes = Array(300) { VehicleJson.pointPrefix("#1a73e8", "3", "#ffffff", false, "d:v$it", true) }

    /** The new way: text into reused builders, one String per source. */
    private fun newFrame(n: Int, shapes: Int, tick: Int): String {
        VehicleJson.begin(sbP)
        for (i in 0 until n) {
            if (sbP[sbP.length - 1] != '[') sbP.append(',')
            VehicleJson.appendPoint(sbP, prefixes[i], 1, "vela-veh-bs-1a73e8", 90.0, false, false, 38.54 + i * 1e-4, -121.74 + i * 1e-4 + tick * 1e-6, 1e-6)
        }
        VehicleJson.end(sbP)
        VehicleJson.begin(sbF)
        for (i in 0 until shapes) for (car in 0 until 2) {
            if (sbF[sbF.length - 1] != '[') sbF.append(',')
            VehicleJson.appendFlatPolygon(sbF, "#1a73e8", false, false, false, ring, 8, 1e-6)
        }
        VehicleJson.end(sbF)
        return sbP.toString() + sbF.toString()
    }

    @Test fun `a frame of 300 vehicles and 60 footprints allocates a small fraction of the old way`() {
        val bean = java.lang.management.ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        if (bean == null || !bean.isThreadAllocatedMemorySupported) return // not a HotSpot JVM: nothing to measure
        val id = Thread.currentThread().id
        fun measure(frame: (Int) -> String): Long {
            repeat(30) { frame(it) } // warm up
            val frames = 100
            val before = bean.getThreadAllocatedBytes(id)
            var chars = 0L
            for (t in 0 until frames) chars += frame(t).length
            val per = (bean.getThreadAllocatedBytes(id) - before) / frames
            println("  frame text ${chars / frames} chars")
            return per
        }
        val oldBytes = measure { oldFrame(300, 60, it) }
        val newBytes = measure { newFrame(300, 60, it) }
        println("VEHICLE-ALLOC old=$oldBytes B/frame new=$newBytes B/frame ratio=${oldBytes.toDouble() / newBytes}")
        assertTrue("new $newBytes vs old $oldBytes", newBytes * 4 < oldBytes)
    }
}
