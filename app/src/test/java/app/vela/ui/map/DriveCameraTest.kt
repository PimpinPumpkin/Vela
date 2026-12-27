package app.vela.ui.map

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The drive camera's views ([DriveCamera], SPEC 4.7 Nav camera). Fixture: a 1080 x 2340 px phone at
 *  420 dpi (2.625), near Davis (latitude 38.54). */
class DriveCameraTest {
    private val lat = 38.54
    private val heightDp = 2340 / 2.625

    @Test fun `the city zoom holds from a standstill to a main road's speed`() {
        val c = DriveCamera()
        for (v in listOf(0.0, 3.0, 8.0, 13.0, 18.0, 22.0)) assertEquals("$v m/s", DriveCamera.ZOOM_CITY, c.zoom(v, drive = true), 1e-9)
    }

    @Test fun `a fast road's zoom comes on and goes off at different speeds`() {
        val c = DriveCamera()
        assertEquals(DriveCamera.ZOOM_FAST, c.zoom(23.0, true), 1e-9)
        assertEquals(DriveCamera.ZOOM_FAST, c.zoom(18.0, true), 1e-9) // slower traffic keeps it
        assertEquals(DriveCamera.ZOOM_CITY, c.zoom(16.0, true), 1e-9)
        assertEquals(DriveCamera.ZOOM_CITY, c.zoom(20.0, true), 1e-9)
        c.zoom(25.0, true)
        c.reset()
        assertEquals(DriveCamera.ZOOM_CITY, c.zoom(20.0, true), 1e-9)
    }

    @Test fun `city and turn views lie in one whole zoom level`() {
        // Crossing a whole level lays out every tile in view again.
        assertEquals(16, DriveCamera.ZOOM_CITY.toInt())
        assertEquals(16, DriveCamera.ZOOM_TURN.toInt())
        assertTrue(DriveCamera.ZOOM_TURN > DriveCamera.ZOOM_CITY)
    }

    @Test fun `a walk or a ride keeps the close zoom`() {
        val c = DriveCamera()
        assertEquals(18.5, c.zoom(0.0, drive = false), 1e-9)
        assertEquals(18.374, c.zoom(1.4, drive = false), 1e-3)
        assertEquals(15.8, c.zoom(40.0, drive = false), 1e-9)
    }

    @Test fun `the turn view comes on by travel time and holds while the car slows`() {
        val c = DriveCamera()
        val turn = LatLng(38.55, -121.74)
        assertFalse(c.nearAt(turn, 300.0, 13.0)) // 260 m at 13 m/s
        assertTrue(c.nearAt(turn, 259.0, 13.0))
        // Braking takes the reach under the distance; the view stays.
        assertTrue(c.nearAt(turn, 230.0, 3.0))
        assertTrue(c.nearAt(turn, 330.0, 3.0)) // a crawl's jitter, or a bend that leads away a little
        assertFalse(c.nearAt(turn, 340.0, 3.0))
        // The next turn is judged on its own.
        val next = LatLng(38.56, -121.74)
        assertFalse(c.nearAt(next, 400.0, 5.0))
        assertTrue(c.nearAt(next, 199.0, 0.0))
    }

    @Test fun `the reach is held to its limits`() {
        assertEquals(DriveCamera.NEAR_MIN_M, DriveCamera.nearReachM(0.0), 1e-9)
        assertEquals(DriveCamera.NEAR_MAX_M, DriveCamera.nearReachM(30.0), 1e-9)
        assertEquals(260.0, DriveCamera.nearReachM(13.0), 1e-9)
    }

    /** Meters of road between the arrow and the map's top edge or the turn card. */
    private fun ahead(zoom: Double, wantedTilt: Double, upDp: Double, h: Double) =
        NavFraming.groundAhead(upDp, NavFraming.tiltAt(zoom, wantedTilt), h) * NavFraming.metersPerDp(zoom, lat)

    @Test fun `the drive shows over twice the road the close camera did`() {
        val card = 250.0
        val bar = heightDp - 140
        val f = NavFraming.frame(2340.0, 2.625, 2.625, card * 2.625, bar * 2.625, NavFraming.belowPuck(true, 40 * 2.625), restPad = NavFraming.DRIVE_PAD)
        val arrow = heightDp * (1 + f.pad) / 2
        assertTrue("arrow ${arrow / heightDp}", arrow / heightDp > 0.75)
        assertEquals(0.0, f.zoomOffset, 1e-9)
        val wide = ahead(DriveCamera.ZOOM_CITY, 51.0, arrow - card, heightDp)
        val close = ahead(DriveCamera.closeZoom(13.0), 52.6, heightDp * 0.725 - card, heightDp)
        assertTrue("wide $wide close $close", wide > 950 && wide > 2.5 * close)
    }

    @Test fun `picture-in-picture reaches as far ahead as the full map`() {
        val pipH = 320.0
        val off = NavFraming.pipZoomOffset(pipH, heightDp)
        assertEquals(-1.48, off, 0.01)
        val z = NavFraming.zoom(DriveCamera.ZOOM_CITY, off, NavFraming.PIP_ZOOM_FLOOR)
        val before = ahead(DriveCamera.closeZoom(13.0), 55.0, pipH * 0.725, pipH)
        val after = ahead(z, 55.0, pipH * 0.725, pipH)
        assertTrue("before $before after $after", after > 1500 && after > 3 * before)
        // A window as tall as the map, or with no height known, changes nothing.
        assertEquals(0.0, NavFraming.pipZoomOffset(heightDp, heightDp), 1e-9)
        assertEquals(0.0, NavFraming.pipZoomOffset(0.0, heightDp), 1e-9)
        // Bounded, and never under its floor.
        assertEquals(-NavFraming.PIP_MAX_ZOOM_OUT, NavFraming.pipZoomOffset(60.0, heightDp), 1e-9)
        assertEquals(NavFraming.PIP_ZOOM_FLOOR, NavFraming.zoom(DriveCamera.ZOOM_FAST, -3.0, NavFraming.PIP_ZOOM_FLOOR), 1e-9)
    }

    @Test fun `the framer takes picture-in-picture's window and gives the full map back`() {
        val f = NavFramer()
        f.update(0, 2340, 2.625f, 2.625f, 650f, 1970f, 170f, restPad = NavFraming.DRIVE_PAD)
        assertFalse(f.pip)
        assertEquals(DriveCamera.ZOOM_CITY, f.zoomed(DriveCamera.ZOOM_CITY), 1e-9)
        repeat(2) { f.update(1000 + it * NavFraming.SETTLE_MS, 840, 2.625f, 2.625f, 130f, 770f, 34f, restPad = NavFraming.DRIVE_PAD, pipOfDp = 891f) }
        assertTrue(f.pip)
        assertEquals(DriveCamera.ZOOM_CITY - 1.48, f.zoomed(DriveCamera.ZOOM_CITY), 0.01)
        // The window is the full map drawn small, so it keeps the full map's tilt.
        assertEquals(51.0, f.tiltAt(f.zoomed(DriveCamera.ZOOM_CITY), 51.0), 1e-9)
        assertTrue(NavFraming.tiltAt(f.zoomed(DriveCamera.ZOOM_CITY), 51.0) < 46.0)
        // The turn view comes closer there than the same scale would.
        assertEquals(DriveCamera.ZOOM_TURN - 0.48, f.turnZoomed(DriveCamera.ZOOM_TURN), 0.01)
        // The arrow clears the strip at the window's bottom.
        val arrow = 840 * (1 + f.pad) / 2
        assertTrue("arrow $arrow", arrow + 34 < 770 && arrow > 600)
        f.update(2000, 2340, 2.625f, 2.625f, 650f, 1970f, 170f, restPad = NavFraming.DRIVE_PAD)
        f.update(2000 + NavFraming.SETTLE_MS, 2340, 2.625f, 2.625f, 650f, 1970f, 170f, restPad = NavFraming.DRIVE_PAD)
        assertFalse(f.pip)
        assertEquals(DriveCamera.ZOOM_CITY, f.zoomed(DriveCamera.ZOOM_CITY), 1e-9)
        assertEquals(DriveCamera.ZOOM_TURN, f.turnZoomed(DriveCamera.ZOOM_TURN), 1e-9)
    }
}
