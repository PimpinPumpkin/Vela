package app.vela.ui

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveVehicleShapesTest {
    private val degM = 6_371_000.0 * Math.PI / 180.0

    private fun line(vararg p: Pair<Double, Double>): Triple<List<LatLng>, DoubleArray, Double> {
        val pts = p.map { LatLng(it.second / degM, it.first / degM) } // (east m, north m) at the equator
        val (cum, total) = VehicleTrack.trackLengths(pts)
        return Triple(pts, cum.toDoubleArray(), total)
    }

    private fun ring(l: Triple<List<LatLng>, DoubleArray, Double>, rear: Double, front: Double, halfW: Double): VehicleShapes.Buf {
        val out = VehicleShapes.Buf()
        VehicleShapes.bodyRing(l.first, l.second, l.third, rear, front, halfW, out, VehicleShapes.Dists(), DoubleArray(4))
        return out
    }

    @Test fun `zoom picks dot sprite or footprint and the dot style is always dots`() {
        assertEquals(0, VehicleShapes.repFor(12.4, true))
        assertEquals(1, VehicleShapes.repFor(12.5, true))
        assertEquals(1, VehicleShapes.repFor(15.49, true))
        assertEquals(2, VehicleShapes.repFor(15.5, true))
        assertEquals(0, VehicleShapes.repFor(17.0, false))
    }

    @Test fun `the tilt gate turns on at twenty degrees and off under twelve`() {
        assertFalse(VehicleShapes.tiltGate(false, 19.9))
        assertTrue(VehicleShapes.tiltGate(false, 20.0))
        assertTrue(VehicleShapes.tiltGate(true, 12.0))
        assertFalse(VehicleShapes.tiltGate(true, 11.9))
    }

    @Test fun `vehicle kinds and sizes`() {
        assertEquals(VehicleShapes.Kind.TRAM, VehicleShapes.kindOf(true, "TRAM"))
        assertEquals(VehicleShapes.Kind.TRAIN, VehicleShapes.kindOf(true, "REGIONAL_RAIL"))
        assertEquals(VehicleShapes.Kind.TRAIN, VehicleShapes.kindOf(true, null))
        assertEquals(VehicleShapes.Kind.BUS, VehicleShapes.kindOf(false, "BUS"))
        val bus = VehicleShapes.dimsFor(VehicleShapes.Kind.BUS)
        assertEquals(12.0, bus.totalM, 0.01); assertEquals(2.6, bus.widthM, 0.01); assertEquals(3.2, bus.heightM, 0.01)
        assertEquals(18.0, VehicleShapes.dimsFor(VehicleShapes.Kind.BUS, articulated = true).totalM, 0.01)
        val train = VehicleShapes.dimsFor(VehicleShapes.Kind.TRAIN)
        assertEquals(3, train.cars); assertEquals(25.0, train.carLenM, 0.01); assertEquals(4.0, train.heightM, 0.01)
        assertEquals(76.2, train.totalM, 0.01)
    }

    @Test fun `a bus is stretched to read at mid zoom and is real size at street zoom`() {
        val bus = VehicleShapes.dimsFor(VehicleShapes.Kind.BUS)
        val mppMid = VehicleShapes.metersPerPixel(15.5, 45.0)
        assertTrue(VehicleShapes.legibilityScale(bus.totalM, mppMid) > 1.5)
        assertEquals(1.0, VehicleShapes.legibilityScale(bus.totalM, VehicleShapes.metersPerPixel(18.0, 45.0)), 1e-9)
        // A train is long enough already.
        assertEquals(1.0, VehicleShapes.legibilityScale(76.0, mppMid), 1e-9)
        assertTrue(VehicleShapes.legibilityScale(12.0, 100.0) <= VehicleShapes.MAX_LEGIBILITY)
    }

    @Test fun `only the sixty vehicles nearest the center get a footprint and the picked one is kept`() {
        val d2 = DoubleArray(100) { it.toDouble() }
        val m = VehicleShapes.nearest(d2, 100, 60)
        assertEquals(60, m.count { it })
        assertTrue(m[0] && m[59] && !m[60])
        val f = VehicleShapes.nearest(d2, 100, 60, forced = 90)
        assertEquals(60, f.count { it }); assertTrue(f[90]); assertFalse(f[59])
        assertEquals(40, VehicleShapes.nearest(DoubleArray(40), 40, 60).count { it })
    }

    @Test fun `a bus footprint on a straight road is twelve meters by two point six`() {
        val l = line(0.0 to 0.0, 500.0 to 0.0)
        val r = ring(l, 244.0, 256.0, 1.3)
        assertEquals(5, r.points) // two corners a side plus the closing point
        val lngs = (0 until r.points).map { r.a[it * 2] * degM }
        val lats = (0 until r.points).map { r.a[it * 2 + 1] * degM }
        assertEquals(12.0, lngs.max() - lngs.min(), 0.05)
        assertEquals(2.6, lats.max() - lats.min(), 0.05)
        assertEquals(r.a[0], r.a[r.n - 2], 1e-12) // closed
        assertEquals(r.a[1], r.a[r.n - 1], 1e-12)
    }

    @Test fun `a car on a bend follows the corner instead of cutting across`() {
        val l = line(0.0 to 0.0, 100.0 to 0.0, 100.0 to 100.0)
        val r = ring(l, 80.0, 120.0, 1.45)
        assertEquals(7, r.points) // rear, the corner vertex, front on each side, closed
        // Some point of the body lies north of the corner and one west of it: the body turned.
        val lngs = (0 until r.points).map { r.a[it * 2] * degM }
        val lats = (0 until r.points).map { r.a[it * 2 + 1] * degM }
        assertTrue(lats.max() > 15.0)
        assertTrue(lngs.min() < 85.0)
        // And it keeps its width: the corner points sit about a half width off the line either side.
        assertTrue(lngs.max() > 100.0)
    }

    @Test fun `three cars of a train lie one behind the other with gaps along the line`() {
        val train = VehicleShapes.dimsFor(VehicleShapes.Kind.TRAIN)
        val span = DoubleArray(2)
        VehicleShapes.carSpan(train, 1.0, 300.0, 0, span)
        assertEquals(25.0, span[1] - span[0], 1e-9)
        assertEquals(300.0 + train.totalM / 2, span[1], 1e-9) // the first car's front
        val s0 = span[0]
        VehicleShapes.carSpan(train, 1.0, 300.0, 1, span)
        assertEquals(s0 - 0.6, span[1], 1e-9) // a 0.6 m gap to the car in front
        VehicleShapes.carSpan(train, 1.0, 300.0, 2, span)
        assertEquals(300.0 - train.totalM / 2, span[0], 1e-9) // the last car's rear
    }

    @Test fun `before the start of the line the cars stand in line and do not stack`() {
        val l = line(0.0 to 0.0, 200.0 to 0.0)
        val s = DoubleArray(4)
        VehicleShapes.sample(l.first, l.second, l.third, -30.0, s)
        assertEquals(-30.0, s[1] * degM, 0.01)
        assertEquals(1.0, s[2], 1e-9)
    }

    @Test fun `a straight stand-in line ends in front of the vehicle along its heading`() {
        val (pts, cum, total) = VehicleShapes.straightLine(0.0, 0.0, 90.0, 12.0, 6.0)
        assertEquals(12.0, total, 1e-9)
        assertEquals(-6.0, pts[0].lng * degM, 0.01)
        assertEquals(6.0, pts[1].lng * degM, 0.01)
        assertEquals(0.0, cum[0], 0.0)
    }

    @Test fun `badge text is black on a light line color and white on a dark one`() {
        assertEquals("#000000", VehicleShapes.onColor("#f2b705"))
        assertEquals("#ffffff", VehicleShapes.onColor("#0067b1"))
        assertEquals("#ffffff", VehicleShapes.onColor("nonsense"))
        assertEquals("#ffffff", VehicleShapes.lighten("#ffffff", 0.5))
        assertEquals("#808080", VehicleShapes.lighten("#000000", 0.5).let { if (it == "#7f7f7f") "#808080" else it })
    }

    @Test fun `a fallback segment's distance eases from the start to the full length`() {
        val seg = LiveVehicles.TransitSeg(
            "s", listOf(LatLng(0.0, 0.0), LatLng(0.0, 0.001)), listOf(0.0, 111.0), 111.0,
            1000, 1100, null, true, "BUS", null, "5", "t", "a", "b",
        )
        assertEquals(0.0, LiveVehicles.segDist(seg, 900.0), 1e-9)
        assertEquals(55.5, LiveVehicles.segDist(seg, 1050.0), 0.01)
        assertEquals(111.0, LiveVehicles.segDist(seg, 1200.0), 1e-9)
    }
}
