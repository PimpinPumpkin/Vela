package app.vela.ui.map

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** The one rule of camera moves: the times by distance and zoom, and the course against two recorded flights (720 x 1,604 px, density 1.75). */
class CameraMovesTest {
    private val view = CameraFlight.Viewport(720 / 1.75, 1604 / 1.75)
    private fun pose(zoom: Double, tilt: Double = 0.0, bearing: Double = 0.0, lat: Double = 0.0, lng: Double = 0.0) = CameraFlight.Pose(lat, lng, zoom, tilt, bearing)

    /** [px] screen pixels east of the equator's zero point at [atZoom]. */
    private fun east(px: Double, atZoom: Double, zoom: Double) = pose(zoom, lng = px / 1.75 / (512.0 * Math.pow(2.0, atZoom)) * 360.0)
    private fun plan(px: Double, from: Double, to: Double) = CameraMoves.plan(pose(from), east(px, from, to), view)

    @Test fun theTimeGrowsWithThePanAndTheZoom() {
        assertEquals(800, plan(0.0, 16.0, 16.0).ms)
        assertEquals(907.0, plan(568.0, 16.0, 16.0).ms.toDouble(), 2.0)
        assertEquals(1660.0, plan(4254.0, 16.0, 16.0).ms.toDouble(), 5.0)
        assertEquals("one level", 950, plan(0.0, 15.0, 16.0).ms)
        assertEquals(2000, plan(4493.0, 10.0, 15.76).ms)
        assertEquals(2000, plan(9_000_000.0, 15.0, 15.0).ms)
        var last = 0
        for (px in listOf(0.0, 100.0, 1000.0, 3000.0, 5000.0, 9000.0)) plan(px, 15.0, 15.0).ms.let { assertTrue(it >= last); last = it }
    }

    @Test fun aListsMoveIsShortUnlessItIsFar() {
        assertEquals(CameraMoves.LIST_MS, CameraMoves.plan(pose(15.0), pose(14.0), view, listMove = true).ms)
        assertTrue(CameraMoves.plan(pose(15.0), east(9000.0, 15.0, 15.0), view, listMove = true).ms > CameraMoves.MIN_MS)
    }

    /** Place and zoom of the recording at these ms after the start; its first frames are up to 30 ms late. */
    private fun recorded(p: CameraFlight.Plan, dz: Double, late: Int, rows: List<Triple<Int, Double, Double>>, tolZoom: Double) {
        for ((ms, place, zoom) in rows) {
            val s = p.curve((ms + late).toDouble() / p.ms)
            assertEquals("place at $ms", place, s.e, 0.03)
            assertEquals("zoom at $ms", zoom, dz * s.ez + s.zoomOff, tolZoom)
        }
    }

    @Test fun aPanOfTwoScreensRisesAndComesDown() = recorded(
        plan(4254.0, 16.0, 16.064), 0.064, -28,
        listOf(Triple(153, .225, -.327), Triple(254, .485, -.408), Triple(357, .676, -.380), Triple(454, .784, -.342), Triple(579, .879, -.259), Triple(708, .932, -.187), Triple(980, .982, -.057), Triple(1397, .998, .041)), 0.03,
    )

    @Test fun aFlightInFromFarOut() = recorded(
        plan(4493.0, 10.0, 15.763), 5.763, -16,
        listOf(Triple(254, .504, -.445), Triple(354, .661, -.303), Triple(454, .767, -.161), Triple(570, .852, .112), Triple(703, .912, .476), Triple(961, .967, 1.259), Triple(1236, .988, 2.208)), 0.07,
    )

    @Test fun aShortPanHasNoZoom() {
        val p = plan(430.0, 16.0, 16.0)
        assertEquals(880, p.ms)
        for (t in listOf(0.0, 0.2, 0.7, 1.0)) p.curve(t).let { assertEquals(CameraMoves.progress(t), it.e, 1e-9); assertEquals(0.0, it.zoomOff, 1e-9) }
        assertEquals(0.5, CameraMoves.progress(0.15), 0.01)
        assertEquals(0.9, CameraMoves.progress(0.49), 0.01)
    }

    @Test fun everyMoveStartsWhereTheCameraIsAndLandsOnItsGoal() {
        val a = pose(16.0, tilt = 40.0, bearing = 350.0)
        for (b in listOf(pose(12.0), east(9000.0, 16.0, 16.0), east(900_000.0, 16.0, 11.0), east(300.0, 16.0, 19.0))) {
            val p = CameraMoves.plan(a, b, view)
            val s = CameraFlight.poseAt(a, b, p.curve(0.0), 0.0)
            assertEquals(16.0, s.zoom, 1e-9); assertEquals(a.lng, s.lng, 1e-12); assertEquals(350.0, s.bearing, 1e-9)
            val e = CameraFlight.poseAt(a, b, p.curve(1.0), 0.0)
            assertEquals(b.zoom, e.zoom, 1e-9); assertEquals(b.lng, e.lng, 1e-9); assertEquals(0.0, e.tilt, 1e-9); assertEquals(0.0, CameraFlight.turn(e.bearing, 0.0), 1e-9)
        }
    }

    @Test fun aFlightNeverRisesAboveTheWorld() {
        val p = CameraMoves.plan(pose(4.0), pose(4.0, lng = 170.0), view)
        for (i in 0..100) assertTrue(4.0 + p.curve(i / 100.0).zoomOff >= 1.0 - 1e-9)
    }

    @Test fun aGoalThatChangesInTheAirDoesNotJump() {
        val a = pose(16.0, bearing = 350.0)
        val first = east(3000.0, 16.0, 16.0)
        val then = pose(13.0, tilt = 48.0, bearing = 200.0, lat = 0.001, lng = first.lng)
        val p = CameraMoves.plan(a, first, view)
        for (f in listOf(0.05, 0.2, 0.4, 0.6)) {
            val s = p.curve(f)
            val at = CameraFlight.poseAt(a, first, s, 0.0)
            val from = CameraFlight.rebase(a, first, then, s)
            val now = CameraFlight.poseAt(from, then, s, 0.0)
            assertEquals(0.0, hypot(now.lat - at.lat, now.lng - at.lng), 1e-9)
            assertEquals(at.zoom, now.zoom, 1e-9); assertEquals(at.tilt, now.tilt, 1e-9); assertEquals(0.0, CameraFlight.turn(at.bearing, now.bearing), 1e-6)
            assertEquals(200.0, CameraFlight.poseAt(from, then, p.curve(1.0), 0.0).bearing, 1e-6)
        }
    }

    @Test fun aFlightThatTakesOverKeepsTheSpeed() {
        val p = pose(15.0, tilt = 10.0, bearing = 359.0)
        val was = doubleArrayOf(1e-6, 2e-6, 0.002, 0.03, 0.05)
        val d = CameraFlight.Drift(was, DoubleArray(5), 200.0)
        CameraFlight.speed(p, d.at(p, 0.01), 0.01).forEachIndexed { i, v -> assertEquals("speed $i", was[i], v, was[i] * 0.001) }
        for (ms in listOf(0.0, 200.0, 300.0)) assertEquals(15.0, d.at(p, ms).zoom, 1e-12)
        assertTrue(d.at(p, 199.0).zoom - 15.0 < 1e-4)
    }

    @Test fun aFingerStopsAFlightAtOnce() {
        assertTrue("a route's fit, a place's, a list's", CameraMoves.stopsAtTouch(drive = false, toDot = false))
        assertFalse("to the dot: the follow would pull on from there", CameraMoves.stopsAtTouch(drive = false, toDot = true))
        assertFalse("a drive's own", CameraMoves.stopsAtTouch(drive = true, toDot = false))
        assertTrue("one that moved the map ends the rest", CameraFlight.movedAway(pose(16.0), pose(16.0, lat = 1e-4)))
    }

    @Test fun `a fit ends with its own padding`() {
        val from = doubleArrayOf(0.0, 0.0, 0.0, 600.0)
        val to = doubleArrayOf(140.0, 420.0, 140.0, 740.0)
        assertArrayEquals(from, CameraFlight.padAt(from, to, CameraMoves.progress(0.0)), 1e-9)
        assertArrayEquals(to, CameraFlight.padAt(from, to, CameraMoves.progress(1.0)), 1e-9)
    }
}
