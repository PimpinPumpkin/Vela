package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.ui.map.DriveCamera3d.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveCamera3dTest {
    @Test fun `it moves in before a turn and out after it without a step`() {
        for (kind in listOf(Kind.TURN, Kind.RAMP)) for (speed in listOf(5.0, 14.0, 28.0)) {
            var last = DriveCamera3d.zoom(speed, 1000.0, kind)
            var lastTilt = DriveCamera3d.tilt(DriveCamera3d.nearShare(speed, 1000.0, kind))
            var ahead = 999.0
            while (ahead > -300.0) {
                val z = DriveCamera3d.zoom(speed, ahead, kind)
                val tilt = DriveCamera3d.tilt(DriveCamera3d.nearShare(speed, ahead, kind))
                assertTrue("$kind $speed at $ahead: zoom $last to $z", Math.abs(z - last) < 0.09)
                assertTrue("$kind $speed at $ahead: tilt $lastTilt to $tilt", Math.abs(tilt - lastTilt) < 0.35)
                assertTrue(tilt in DriveCamera3d.TILT_NEAR..DriveCamera3d.TILT)
                last = z; lastTilt = tilt; ahead -= 1.0
            }
        }
    }

    @Test fun `a turn in town is seen closer than the street before it`() {
        val before = DriveCamera3d.zoom(7.0, 400.0, Kind.TURN)
        assertTrue(DriveCamera3d.zoom(7.0, 70.0, Kind.TURN) > before + 1.0)
        assertEquals(before, DriveCamera3d.zoom(7.0, 400.0, Kind.NONE), 1e-9)
    }

    @Test fun `an exit is taken in from farther than a turn`() {
        assertEquals(DriveCamera3d.zoom(28.0, 550.0, Kind.NONE), DriveCamera3d.zoom(28.0, 550.0, Kind.TURN), 1e-9)
        assertTrue(DriveCamera3d.zoom(28.0, 550.0, Kind.RAMP) > DriveCamera3d.zoom(28.0, 550.0, Kind.NONE) + 1.0)
    }

    @Test fun `it pulls back on an open freeway, never in town or with nothing known ahead`() {
        val base = DriveCamera3d.zoom(28.0, Double.NaN, Kind.NONE)
        assertEquals(base - 1.5, DriveCamera3d.zoom(28.0, 5000.0, Kind.TURN), 1e-9)
        assertEquals(DriveCamera3d.zoom(8.0, Double.NaN, Kind.NONE), DriveCamera3d.zoom(8.0, 5000.0, Kind.TURN), 1e-9)
    }

    @Test fun `only a fast road pulls the view back below freeway speed`() {
        fun z(mps: Double, limit: Double?, road: OpenRoad = OpenRoad()) = DriveCamera3d.zoom(mps, 2_000.0, Kind.TURN, road.update(mps, limit))
        // A town street at 25 mph with 2 km to go: no pull-back, and no further out than the measured town zoom.
        assertEquals(16.96, z(13.0, 40.0), 1e-9)
        assertEquals(16.96, z(13.0, null), 1e-9)
        assertTrue(z(13.0, 100.0) < 16.0)
        assertTrue(z(23.0, null) < 15.0)
        val road = OpenRoad()
        assertTrue(road.update(13.0, 100.0))
        assertTrue("slowing a little does not end it", road.update(10.0, 100.0))
        assertFalse(road.update(8.0, 100.0))
        assertFalse(road.update(11.0, 100.0))
    }

    @Test fun `continue and arrive are no turns`() {
        fun kind(t: ManeuverType) = DriveCamera3d.kindOf(Maneuver(t, "", LatLng(38.54, -121.74), 0.0, 0.0))
        assertEquals(Kind.NONE, DriveCamera3d.kindOf(null))
        assertEquals(Kind.NONE, kind(ManeuverType.CONTINUE))
        assertEquals(Kind.NONE, kind(ManeuverType.ARRIVE))
        assertEquals(Kind.TURN, kind(ManeuverType.ROUNDABOUT))
        assertEquals(Kind.RAMP, kind(ManeuverType.RAMP_RIGHT))
    }

    /** The car's row from the middle of the map, px below the point aimed at, by the camera's own geometry. */
    private fun rowBelow(meters: Double, tilt: Double, mPerPx: Double, h: Double): Double {
        val g = meters / mPerPx; val t = Math.toRadians(tilt); val f = 1.5 * h
        return f * g * Math.cos(t) / (f - g * Math.sin(t))
    }

    @Test fun `aiming ahead puts the car where the whole padding would`() {
        val h = 2000.0
        for (tilt in listOf(0.0, 47.1, 53.7)) {
            val m = DriveCamera3d.leadM(DriveCamera3d.PAD, DriveCamera3d.PAD_APPLIED_MAX, h, tilt, 0.2)
            assertEquals((DriveCamera3d.PAD - DriveCamera3d.PAD_APPLIED_MAX) / 2 * h, rowBelow(m, tilt, 0.2, h), 0.5)
        }
        assertEquals(0.0, DriveCamera3d.leadM(0.45, 0.45, h, 53.7, 0.2), 0.0)
    }
}

class Overpasses3dTest {
    private val o = LatLng(38.5449, -121.7405)
    private val kx = 111_320.0 * Math.cos(Math.toRadians(o.lat))
    private fun p(e: Double, n: Double) = LatLng(o.lat + n / 111_320.0, o.lng + e / kx)
    private val north = listOf(p(0.0, 0.0), p(0.0, 200.0), p(0.0, 500.0))

    @Test fun `a bridge across the route is a deck at the place they cross`() {
        val d = Overpasses3d.deckOver(north, 1000.0, listOf(p(-40.0, 300.0), p(40.0, 300.0)), 12.0, 2)
        assertNotNull(d)
        assertEquals(1300.0, d!!.atM, 0.5)
        assertEquals(2, d.level)
        assertEquals(5, d.ring.size)
        assertEquals(12.0, Math.abs(d.ring[0].lat - d.ring[3].lat) * 111_320.0, 0.1)
    }

    @Test fun `a bridge beside the route, its own bridge and one that stops short stay flat`() {
        assertNull(Overpasses3d.deckOver(north, 0.0, listOf(p(20.0, 100.0), p(20.0, 400.0)), 12.0, 1))
        assertNull(Overpasses3d.deckOver(north, 0.0, listOf(p(1.0, 100.0), p(1.0, 250.0), p(1.0, 400.0)), 12.0, 1))
        assertNull(Overpasses3d.deckOver(north, 0.0, listOf(p(10.0, 300.0), p(90.0, 300.0)), 12.0, 1))
        assertNull(Overpasses3d.deckOver(north, 0.0, listOf(p(-10.0, 100.0), p(10.0, 400.0)), 12.0, 1)) // a ramp drifting across
    }

    @Test fun `only the deck the car is under turns see through`() {
        val at = listOf(100.0, 400.0)
        assertEquals(emptyList<Double>(), Overpasses3d.under(at, 20.0))
        assertEquals(listOf(100.0), Overpasses3d.under(at, 50.0))
        assertEquals(listOf(100.0), Overpasses3d.under(at, 120.0))
        assertEquals(emptyList<Double>(), Overpasses3d.under(at, 130.0))
    }

    @Test fun `bridges are as wide as the roads they carry`() {
        assertEquals(RoadWidths.ONEWAY_WIDTH_M["motorway"], Overpasses3d.widthM("motorway", ramp = false, oneway = false))
        assertEquals(RoadWidths.WIDTH_M["trunk_primary"], Overpasses3d.widthM("primary", ramp = false, oneway = false))
        assertEquals(RoadWidths.ONEWAY_WIDTH_M["link"], Overpasses3d.widthM("primary", ramp = true, oneway = true))
        assertNull(Overpasses3d.widthM("ferry", ramp = false, oneway = false))
    }

    @Test fun `the lane close-up comes in before its maneuver, never steps and never moves out`() {
        for (speed in listOf(5.0, 14.0, 28.0)) {
            assertEquals(0.0, DriveCamera3d.laneShare(speed, 241.0), 0.0)
            assertEquals(1.0, DriveCamera3d.laneShare(speed, 10.0), 0.0)
            assertEquals(0.0, DriveCamera3d.laneShare(speed, -13.0), 0.0)
            assertEquals(0.0, DriveCamera3d.laneShare(speed, Double.NaN), 0.0)
            var last = 0.0
            for (ahead in 300 downTo 0) DriveCamera3d.laneShare(speed, ahead.toDouble()).let { assertTrue(it >= last && it - last < 0.04); last = it }
            for (z in listOf(15.0, 17.0, 18.7, 20.0)) {
                assertEquals(z, DriveCamera3d.laneZoom(z, speed, 0.0), 1e-9)
                assertTrue(DriveCamera3d.laneZoom(z, speed, 1.0) in z..maxOf(z, 19.8))
            }
        }
    }
}
