package app.vela.core.transit

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tokyo grid scale (35.69, 139.70): a coarse two-point leg is put back on an L-shaped track. */
class TrackMatchTest {
    private val lat0 = 35.69
    private val lng0 = 139.70
    private val mLat = 111_320.0
    private val mLng = 111_320.0 * Math.cos(Math.toRadians(35.69))
    private fun p(e: Double, n: Double) = LatLng(lat0 + n / mLat, lng0 + e / mLng)
    private fun m(a: LatLng, b: LatLng) = Math.hypot((a.lng - b.lng) * mLng, (a.lat - b.lat) * mLat)

    // A track east for 300 m then north for 300 m, vertices every 30 m, as two lines cut at a tile border.
    private val east = (0..5).map { p(it * 30.0, 0.0) }
    private val rest = (5..10).map { p(150.0 + (it - 5) * 30.0, 0.0) } + (1..10).map { p(300.0, it * 30.0) }

    @Test fun aChordAcrossTheCornerFollowsTheTrack() {
        val chord = listOf(p(1.0, 2.0), p(299.0, 298.0)) // the straight line cuts the corner by 200 m
        val out = TrackMatch.match(chord, listOf(east, rest))
        assertTrue(out.size > chord.size)
        // The corner vertex is on the way, and every point is within 3 m of the track.
        assertTrue(out.any { m(it, p(300.0, 0.0)) < 1.0 })
        for (q in out) {
            val onEast = Math.abs((q.lat - lat0) * mLat) < 3.0 && (q.lng - lng0) * mLng in -3.0..303.0
            val onNorth = Math.abs((q.lng - lng0) * mLng - 300.0) < 3.0 && (q.lat - lat0) * mLat in -3.0..303.0
            assertTrue(onEast || onNorth)
        }
    }

    @Test fun noTrackUnderTheChordKeepsTheChord() {
        val chord = listOf(p(1.0, 500.0), p(299.0, 800.0))
        assertTrue(chord === TrackMatch.match(chord, listOf(east, rest)))
    }

    @Test fun aWayMuchLongerThanTheChordIsRefused() {
        // Two ends 100 m apart across a gap, joined only by a 600 m detour.
        val detour = listOf(p(0.0, 0.0), p(0.0, 300.0), p(100.0, 300.0), p(100.0, 0.0))
        val chord = listOf(p(0.0, 0.0), p(100.0, 0.0))
        assertTrue(chord === TrackMatch.match(chord, listOf(detour)))
    }

    @Test fun shortChordsAndEmptyMapsPassThrough() {
        val short = listOf(p(0.0, 0.0), p(20.0, 0.0))
        assertTrue(short === TrackMatch.match(short, listOf(east)))
        val long = listOf(p(0.0, 0.0), p(100.0, 0.0))
        assertTrue(long === TrackMatch.match(long, emptyList()))
        assertEquals(2, TrackMatch.match(long, emptyList()).size)
    }
}
