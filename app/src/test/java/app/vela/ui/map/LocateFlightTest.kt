package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The math of a flight, and what the follow does around the locate button's. */
class LocateFlightTest {
    @Test fun tappingRoundAndRoundDoesNotCreepIn() {
        val browse = 15.5
        val second = HeadingFollowMath.enterZoom(browse, browse)
        assertEquals(browse + 1.44, second, 1e-9)
        val third = HeadingFollowMath.leaveZoom(second, browse)
        assertEquals(second - .36, third, 1e-9)
        assertEquals("tapping round and round does not creep in", second, HeadingFollowMath.enterZoom(third, browse), 1e-9)
        assertEquals("a zoom of the user's own stays", 18.2, HeadingFollowMath.leaveZoom(HeadingFollowMath.enterZoom(18.2, browse), browse), 1e-9)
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
        val plan = CameraMoves.plan(from, a, CameraFlight.Viewport(411.0, 917.0))
        for (f in listOf(0.0, 0.1, 0.3, 0.5)) {
            val s = plan.curve(f)
            val before = CameraFlight.poseAt(from, a, s, 0.0)
            val after = CameraFlight.poseAt(CameraFlight.rebase(from, a, b, s), b, s, 0.0)
            assertEquals("$f", before.lat, after.lat, 1e-6); assertEquals(before.zoom, after.zoom, 1e-6)
            assertEquals(before.tilt, after.tilt, 1e-6); assertEquals(0.0, CameraFlight.turn(before.bearing, after.bearing), 1e-6)
            assertEquals(100.0, CameraFlight.poseAt(CameraFlight.rebase(from, a, b, s), b, plan.curve(1.0), 0.0).bearing, 1e-6)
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
