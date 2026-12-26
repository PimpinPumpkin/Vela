package app.vela.core.transit

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** TrackMatch with chord ends projected onto the nearest segment (Tokyo grid scale), and one graph reused for many legs. */
class TrackMatchProjectionTest {
    private val lat0 = 35.69
    private val lng0 = 139.70
    private val mLat = 111_320.0
    private val mLng = 111_320.0 * Math.cos(Math.toRadians(35.69))
    private fun p(e: Double, n: Double) = LatLng(lat0 + n / mLat, lng0 + e / mLng)
    private fun north(q: LatLng) = (q.lat - lat0) * mLat

    // A straight track with a vertex only every 400 m: the stops are 150 m or more from any vertex.
    private val track = listOf(p(0.0, 0.0), p(400.0, 0.0), p(800.0, 0.0))

    @Test fun stopsFarFromAnyVertexStillSnapToTheSegment() {
        val chord = listOf(p(100.0, 15.0), p(300.0, -12.0))
        val out = TrackMatch.match(chord, listOf(track))
        assertNotSame(chord, out)
        assertEquals(2, out.size)
        for (q in out) assertTrue("on the track: ${north(q)}", Math.abs(north(q)) < 0.5)
    }

    @Test fun oneMatcherServesManyLegsAndCountsWhatHappened() {
        val m = TrackMatch.Matcher(listOf(track), lat0)
        val st = IntArray(4)
        assertNotSame(m.match(listOf(p(50.0, 5.0), p(700.0, 5.0)), st).size, 0)
        assertEquals(1, st[TrackMatch.ST_MATCHED])
        val far = listOf(p(50.0, 300.0), p(700.0, 300.0))
        assertTrue(far === m.match(far, st))
        assertEquals(2, st[TrackMatch.ST_CHORDS])
        assertEquals(1, st[TrackMatch.ST_NOSNAP])
    }

    @Test fun aDrawnLineBeside60mIsFollowedWithAWiderSnapAndShorterChords() {
        // A leg with a vertex every 30 m, lying 55 m beside the drawn line: the default matcher leaves it (no track within 40 m, chords under 40 m),
        // the drawn-line matcher (chords over 10 m, snap 80 m) puts every vertex on the line.
        val leg = (0..6).map { p(it * 30.0, 55.0) }
        val default = TrackMatch.Matcher(listOf(track), lat0)
        assertTrue(leg === default.match(leg))
        val drawn = TrackMatch.Matcher(listOf(track), lat0, null, 10.0, 80.0)
        val out = drawn.match(leg)
        assertEquals(leg.size, out.size)
        for (q in out) assertTrue("on the drawn line: ${north(q)}", Math.abs(north(q)) < 0.5)
    }

    @Test fun aChordWithNoWayOnTheFirstMatcherFallsBackToTheSecond() {
        val other = listOf(p(0.0, 200.0), p(400.0, 200.0))
        val m = TrackMatch.Matcher(listOf(track), lat0, TrackMatch.Matcher(listOf(other), lat0))
        val out = m.match(listOf(p(50.0, 205.0), p(350.0, 205.0)))
        for (q in out) assertTrue(Math.abs(north(q) - 200.0) < 0.5)
    }

    @Test fun aWayAcrossTwoSegmentsPassesTheJoint() {
        val chord = listOf(p(300.0, 8.0), p(500.0, 8.0))
        val out = TrackMatch.match(chord, listOf(track))
        assertEquals(3, out.size) // the joint at 400 m is an inner node
        assertTrue(Math.abs((out[1].lng - lng0) * mLng - 400.0) < 1.0)
    }
}
