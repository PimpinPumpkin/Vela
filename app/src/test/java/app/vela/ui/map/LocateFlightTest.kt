package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The locate button's flights against the recorded ones, and what the follow does around them. */
class LocateFlightTest {
    private val density = 1.75

    /** Progress at 0, .1, .2 ... 1 of the flight; the first recorded sample is a frame late, so it is not compared. */
    private fun near(name: String, want: List<Double>, tol: Double, got: (CameraFlight.Sample) -> Double, plan: CameraFlight.Plan) {
        for (i in 1..10) assertEquals("$name at ${i / 10.0}", want.getOrElse(i) { 1.0 }, got(plan.curve(i / 10.0)), tol)
    }

    @Test fun aShortPanTakes890MsAndNeverZooms() {
        val p = CameraFlight.locatePlan(570 / density, 0.0)
        assertEquals(890, p.ms)
        near("place", listOf(.03, .21, .59, .77, .85, .91, .95, .97, .99, 1.0, 1.0), .06, { it.e }, p)
        near("zoom", List(11) { 0.0 }, 1e-9, { it.zoomOff }, p)
    }

    @Test fun aLongPanTakes1720MsWithASmallDip() {
        val p = CameraFlight.locatePlan(3450 / density, 0.0)
        assertEquals(1720.0, p.ms.toDouble(), 1.0)
        near("place", listOf(.01, .36, .68, .85, .93, .97, .99, 1.0, 1.0, 1.0, 1.0), .06, { it.e }, p)
        near("zoom", listOf(.0, -.39, -.38, -.29, -.19, -.10, -.03, .01, .04, .05, .06), .061, { it.zoomOff }, p)
    }

    @Test fun aZoomedOutStartClimbsAlmostSteadily() {
        val p = CameraFlight.locatePlan(570 / density, 5.76)
        assertEquals(2140, p.ms)
        near("place", listOf(.01, .46, .76, .89, .95, .98, .99, 1.0), .06, { it.e }, p)
        val zoom = listOf(-.03, -.46, -.20, .31, .94, 1.65, 2.4, 3.25, 4.03, 5.32, 5.76).map { it / 5.76 }
        near("zoom share", zoom, .06, { it.ez + it.zoomOff / 5.76 }, p)
    }

    @Test fun theTimeStaysInsideItsBoundsAndGrowsWithThePan() {
        assertEquals(CameraFlight.LOCATE_MIN_MS, CameraFlight.locatePlan(0.0, 0.0).ms)
        assertEquals(CameraFlight.LOCATE_MAX_MS, CameraFlight.locatePlan(5_000_000.0, 0.0).ms)
        var prev = 0
        for (dp in listOf(50.0, 200.0, 400.0, 900.0, 2_000.0, 4_000.0, 9_000.0)) CameraFlight.locatePlan(dp, 0.0).let { assertTrue(it.ms >= prev); prev = it.ms }
        // A far pan lifts like every other flight, and still lands exactly on its goal.
        val far = CameraFlight.locatePlan(3450 / density * 16, 0.0)
        assertTrue(far.curve(1.0 / 6).zoomOff < -4.0)
        for (p in listOf(far, CameraFlight.HEADING_ENTER, CameraFlight.HEADING_LEAVE)) p.curve(1.0).let {
            assertEquals(1.0, it.e, 1e-9); assertEquals(1.0, it.ez, 1e-9); assertEquals(0.0, it.zoomOff, 1e-9)
        }
    }

    @Test fun theSecondAndThirdTapsAreOneMoveEach() {
        assertEquals(1090, CameraFlight.HEADING_ENTER.ms)
        near("enter", listOf(.0, .06, .28, .51, .74, .94, 1.09, 1.23, 1.32, 1.39, 1.44).map { it / 1.44 }, .06, { it.ez }, CameraFlight.HEADING_ENTER)
        assertEquals(420, CameraFlight.HEADING_LEAVE.ms)
        near("leave", listOf(.07, .70, .84, .92, .96, .98, .99), .06, { it.e }, CameraFlight.HEADING_LEAVE)
    }

    @Test fun theFirstTapKeepsYourZoomAsGoogleDoes() {
        fun z(zoom: Double, accuracy: Float? = null) = HeadingFollowMath.locateZoom(zoom, accuracy, 360.0, 38.55)
        assertEquals(17.3, z(17.3), 1e-9)
        assertEquals(12.0, z(12.0), 1e-9)
        assertEquals("from far out", 14.0, z(9.0), 1e-9)
        assertEquals("a good fix changes nothing", 17.3, z(17.3, 12f), 1e-9)
        assertEquals("a 2 km circle stays on the screen", 12.0, z(16.0, 2_000f), 1e-9)
        assertEquals(12.0, z(9.0, 2_000f), 1e-9)
    }

    @Test fun lookAheadIsReadBackFromTheCameraAndNotCountedTwice() {
        val dot = app.vela.core.model.LatLng(38.55, -121.74)
        val cam = CameraFlight.ahead(dot.lat, dot.lng, 60.0, 75.0)
        assertEquals(75.0, CameraFlight.lookAheadM(dot.lat, dot.lng, cam.lat, cam.lng, 60.0, 250.0), 0.5)
        assertEquals("a camera behind the dot looks at nothing ahead", 0.0, CameraFlight.lookAheadM(dot.lat, dot.lng, cam.lat, cam.lng, 240.0, 250.0), 1e-9)
        val back = CameraFlight.ahead(cam.lat, cam.lng, 60.0, -75.0)
        assertEquals(dot.lat, back.lat, 1e-5); assertEquals(dot.lng, back.lng, 1e-5)
    }

    @Test fun aGoalThatMovesBendsTheFlightWithoutAJump() {
        val from = CameraFlight.Pose(10.0, 20.0, 12.0, 0.0, 0.0)
        val a = CameraFlight.Pose(11.0, 21.0, 14.0, 48.0, 90.0)
        val b = CameraFlight.Pose(11.0, 21.0, 14.0, 48.0, 100.0)
        for (f in listOf(0.0, 0.2, 0.5, 0.7)) {
            val s = CameraFlight.HEADING_ENTER.curve(f)
            val before = CameraFlight.poseAt(from, a, s, 0.0)
            val after = CameraFlight.poseAt(CameraFlight.rebase(from, a, b, s), b, s, 0.0)
            assertEquals("$f", before.lat, after.lat, 1e-6); assertEquals(before.zoom, after.zoom, 1e-6)
            assertEquals(before.tilt, after.tilt, 1e-6); assertEquals(0.0, CameraFlight.turn(before.bearing, after.bearing), 1e-6)
            assertEquals(100.0, CameraFlight.poseAt(CameraFlight.rebase(from, a, b, s), b, CameraFlight.HEADING_ENTER.curve(1.0), 0.0).bearing, 1e-6)
        }
    }

    @Test fun aFlightLandsOnItsGoalAcrossTheDateLineAndGivesWay() {
        val from = CameraFlight.Pose(10.0, 179.0, 12.0, 0.0, 350.0)
        val goal = CameraFlight.Pose(11.0, -179.0, 15.0, 48.0, 20.0)
        val mid = CameraFlight.poseAt(from, goal, CameraFlight.Sample(0.5, 0.5, 0.0), 0.0)
        assertEquals("the short way", 180.0, Math.abs(mid.lng), 1e-9)
        assertEquals(5.0, mid.bearing, 1e-9)
        val end = CameraFlight.poseAt(from, goal, CameraFlight.Sample(1.0, 1.0, 0.0), 0.0)
        assertEquals(-179.0, end.lng, 1e-9); assertEquals(15.0, end.zoom, 1e-9); assertEquals(48.0, end.tilt, 1e-9); assertEquals(20.0, end.bearing, 1e-9)
        assertEquals("the lift stops at the floor", 9.0, CameraFlight.poseAt(from, goal, CameraFlight.Sample(0.0, 0.0, -8.0), 9.0).zoom, 1e-9)
        assertTrue(!CameraFlight.movedAway(end, CameraFlight.Pose(11.0, 181.0, 15.0, 48.0, 380.0)))
        assertTrue(CameraFlight.movedAway(end, CameraFlight.Pose(11.0, -179.0, 15.1, 48.0, 20.0)))
    }
}
