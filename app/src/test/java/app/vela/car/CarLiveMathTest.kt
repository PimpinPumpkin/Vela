package app.vela.car

import app.vela.core.model.LatLng
import app.vela.core.model.TrafficSpan
import app.vela.core.model.destinationPoint
import app.vela.core.model.distanceTo
import app.vela.core.nav.RouteProjection
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class CarLiveMathTest {
    private val start = LatLng(38.55, -121.75)

    @Test fun `a display frame eases the snapshot tick's curve in time`() {
        // One tick of the snapshot loop closes the tick's share.
        assertEquals(0.22, CarLiveMath.ease(0.22, CarLiveMath.TICK_S), 1e-12)
        // Four 60 Hz frames across 70 ms close the same gap as one tick.
        val frame = CarLiveMath.TICK_S / 4
        val left = (1 - CarLiveMath.ease(0.22, frame)).pow(4)
        assertEquals(0.78, left, 1e-12)
        assertEquals(0.0, CarLiveMath.ease(0.22, 0.0), 0.0)
        assertTrue(CarLiveMath.ease(0.06, 1.0) < 1.0)
    }

    @Test fun `the glide starts and ends still`() {
        assertEquals(0.0, CarLiveMath.glide(0.0), 0.0)
        assertEquals(1.0, CarLiveMath.glide(1.0), 0.0)
        assertEquals(0.5, CarLiveMath.glide(0.5), 1e-12)
        assertEquals(1.0, CarLiveMath.glide(3.0), 0.0)
        assertTrue(CarLiveMath.glide(0.1) < 0.1)
    }

    @Test fun `a blend turns the short way round and keeps its ends`() {
        val a = CarCam(38.5, -121.7, 15.0, 350.0, 0.0, 0.0, 100.0)
        val b = CarCam(38.6, -121.8, 17.0, 10.0, 55.0, 40.0, 0.0)
        assertEquals(a, CarCam.blend(a, b, 0.0))
        assertTrue(CarCam.blend(a, b, 1.0).near(b))
        val mid = CarCam.blend(a, b, 0.5)
        assertEquals(0.0, mid.bearing, 1e-9)
        assertEquals(16.0, mid.zoom, 1e-9)
        assertEquals(27.5, mid.tilt, 1e-9)
        assertEquals(50.0, mid.padRight, 1e-9)
    }

    @Test fun `a camera that has not moved needs no frame`() {
        val a = CarCam(38.5, -121.7, 15.0, 0.0, 55.0, 0.0, 0.0)
        assertTrue(a.near(a.copy(bearing = 359.999)))
        assertFalse(a.near(null))
        assertFalse(a.near(a.copy(zoom = 15.01)))
        assertFalse(a.near(a.copy(lat = 38.5001)))
    }

    @Test fun `the frame loop steps at the cap on a faster display`() {
        val at120 = (1e9 / 120).toLong()
        var last = 0L
        var steps = 0
        for (i in 1..120) {
            val t = i * at120
            if (CarLiveMath.frameDue(t, last, 60)) { steps++; last = t }
        }
        assertEquals(60, steps)
        // At the cap's own rate every frame steps.
        val at60 = (1e9 / 60).toLong()
        assertTrue(CarLiveMath.frameDue(2 * at60, at60, 60))
    }

    @Test fun `the cap is the display's rate between 30 and 60`() {
        assertEquals(60, CarLiveMath.capFor(60f))
        assertEquals(60, CarLiveMath.capFor(120f))
        assertEquals(30, CarLiveMath.capFor(30f))
        assertEquals(30, CarLiveMath.capFor(24f))
        assertEquals(60, CarLiveMath.capFor(0f))
        assertEquals(60, CarLiveMath.capFor(Float.NaN))
    }

    @Test fun `the piece holds while the cut is on it and moves on near its end`() {
        val total = 5_000.0
        val first = CarLiveMath.pieceStart(100.0, Double.NaN, total)
        assertEquals(100.0 - CarLiveMath.PIECE_BEHIND_M, first, 0.0)
        assertEquals(first, CarLiveMath.pieceStart(300.0, first, total), 0.0)
        val near = first + CarLiveMath.PIECE_M - CarLiveMath.PIECE_AHEAD_MIN_M + 1.0
        assertEquals(near - CarLiveMath.PIECE_BEHIND_M, CarLiveMath.pieceStart(near, first, total), 0.0)
        // A cut behind the piece (a jump back) starts a new one; never before the route.
        assertEquals(0.0, CarLiveMath.pieceStart(10.0, 500.0, total), 0.0)
        // The last piece runs to the end and holds there.
        val last = total - 100.0
        assertEquals(last, CarLiveMath.pieceStart(total, last, total), 0.0)
    }

    @Test fun `each segment takes the grade at its midpoint`() {
        val cum = doubleArrayOf(0.0, 100.0, 200.0, 300.0, 400.0)
        val spans = listOf(TrafficSpan(2, 120.0, 100.0), TrafficSpan(5, 300.0, 200.0))
        assertArrayEquals(intArrayOf(0, 2, 0, 3), CarLiveMath.segmentLevels(cum, spans))
        // End exclusive: a span ending at a midpoint does not color it.
        assertArrayEquals(intArrayOf(0, 0), CarLiveMath.segmentLevels(doubleArrayOf(0.0, 100.0, 200.0), listOf(TrafficSpan(1, 0.0, 50.0), TrafficSpan(1, 100.0, 50.0))))
    }

    @Test fun `runs merge equal grades and cut at the ends`() {
        val cum = doubleArrayOf(0.0, 100.0, 200.0, 300.0, 400.0)
        val levels = intArrayOf(0, 2, 2, 0)
        val runs = CarLiveMath.runs(cum, levels, 50.0, 350.0)
        assertEquals(
            listOf(CarLiveMath.Run(50.0, 100.0, 0), CarLiveMath.Run(100.0, 300.0, 2), CarLiveMath.Run(300.0, 350.0, 0)),
            runs,
        )
        assertEquals(listOf(CarLiveMath.Run(0.0, 400.0, 0)), CarLiveMath.runs(cum, IntArray(4), 0.0, 400.0))
        // From a vertex exactly.
        assertEquals(CarLiveMath.Run(100.0, 300.0, 2), CarLiveMath.runs(cum, levels, 100.0, 400.0).first())
        assertTrue(CarLiveMath.runs(cum, levels, 300.0, 300.0).isEmpty())
    }

    @Test fun `a slice keeps the inner vertices and cuts the ends inside their segments`() {
        val line = listOf(start, start.destinationPoint(100.0, 90.0), start.destinationPoint(200.0, 90.0))
        val cum = RouteProjection.cumulative(line)
        val s = CarLiveMath.slice(line, cum, 50.0, 150.0)
        assertEquals(3, s.size)
        assertEquals(50.0, start.distanceTo(s[0]), 0.1)
        assertEquals(line[1], s[1])
        assertEquals(150.0, start.distanceTo(s[2]), 0.1)
        assertTrue(CarLiveMath.slice(line, cum, 150.0, 150.0).isEmpty())
        assertEquals(2, CarLiveMath.slice(line, cum, -10.0, 50.0).size)
        // The binary search finds what a scan of the whole line finds, from and to vertices too.
        val long = (0..50).map { start.destinationPoint(it * 37.0, 90.0 + it) }
        val lc = RouteProjection.cumulative(long)
        for ((f, t) in listOf(0.0 to lc.last(), lc[3] to lc[10], 12.5 to 900.0, lc[49] to lc.last())) {
            val want = listOf(RouteProjection.pointAt(long, lc, f)) +
                long.indices.filter { lc[it] > f && lc[it] < t }.map { long[it] } + RouteProjection.pointAt(long, lc, t)
            assertEquals("$f to $t", want, CarLiveMath.slice(long, lc, f, t))
        }
    }

    /** The ground point at surface pixel ([x], [y]) on the panned map: north-up, flat, [c] drawn at (cx, cy). */
    private fun groundAt(c: LatLng, zoom: Double, x: Double, y: Double, cx: Double, cy: Double): LatLng {
        val mpp = CarLiveMath.metersPerPixel(c.lat, zoom)
        return c.destinationPoint((x - cx) * mpp, 90.0).destinationPoint((y - cy) * mpp, 180.0)
    }

    @Test fun `a pinch keeps the ground under the fingers where it is`() {
        val davis = LatLng(38.5449, -121.7405)
        for ((fx, fy, factor) in listOf(Triple(900f, 200f, 1.5f), Triple(150f, 650f, 0.6f), Triple(640f, 360f, 2f), Triple(1200f, 40f, 1.05f))) {
            val before = groundAt(davis, 15.0, fx.toDouble(), fy.toDouble(), 640.0, 360.0)
            val (c, z) = CarLiveMath.pinch(davis, 15.0, fx, fy, 640.0, 360.0, factor)
            assertEquals(15.0 + kotlin.math.ln(factor.toDouble()) / kotlin.math.ln(2.0), z, 1e-9)
            val after = groundAt(c, z, fx.toDouble(), fy.toDouble(), 640.0, 360.0)
            assertTrue("moved ${before.distanceTo(after)} m at $fx,$fy x$factor", before.distanceTo(after) < 0.5)
        }
    }

    @Test fun `a knob's pinch has no focus and zooms about the center, within the zoom limits`() {
        val davis = LatLng(38.5449, -121.7405)
        val (c, z) = CarLiveMath.pinch(davis, 15.0, -1f, -1f, 640.0, 360.0, 2f)
        assertEquals(davis, c)
        assertEquals(16.0, z, 1e-9)
        assertEquals(CarLiveMath.PINCH_ZOOM_MAX, CarLiveMath.pinch(davis, 19.5, 100f, 100f, 640.0, 360.0, 4f).second, 0.0)
        assertEquals(CarLiveMath.PINCH_ZOOM_MIN, CarLiveMath.pinch(davis, 2.5, 100f, 100f, 640.0, 360.0, 0.25f).second, 0.0)
    }

    @Test fun `glyph sizes follow the snapshot's sign size by zoom`() {
        val stops = CarLiveMath.glyphSizeStops(720, 46)
        assertEquals(13.5f, stops.first().first, 0f)
        assertEquals(18.0f, stops.last().first, 0f)
        for ((z, size) in stops) assertEquals(CarMapRenderer.controlGlyphPx(720, z.toDouble()) / 46f, size, 1e-6f)
        val tall = CarLiveMath.glyphSizeStops(720, 60, CarMapRenderer.LIGHT_TALL)
        assertEquals(CarMapRenderer.controlGlyphPx(720, 15.5) * CarMapRenderer.LIGHT_TALL / 60f, tall.first { it.first == 15.5f }.second, 1e-6f)
    }
}
