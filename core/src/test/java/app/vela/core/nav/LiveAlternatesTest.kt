package app.vela.core.nav

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A live alternate stays on the map until the car has passed its split point along the driven route.
 * The geometry is a long route whose shared first stretch has sparse vertices (one per 100 m) and a dense
 * tail, so the routes' coarse samples sit a kilometer and more apart on the shared street: measured to
 * sampled vertices, the car on that street read hundreds of meters off the alternate and past a fork found
 * at the trip origin, and the alternate was dropped with its split still ahead.
 */
class LiveAlternatesTest {
    private val lat0 = 37.0
    private val lng0 = -122.0
    private val mLat = 111_320.0
    private val mLng = 111_320.0 * kotlin.math.cos(Math.toRadians(lat0))

    /** [north] m north and [east] m east of the start. */
    private fun at(north: Double, east: Double = 0.0) = LatLng(lat0 + north / mLat, lng0 + east / mLng)

    private val splitM = 1_500.0

    // Driven route: north 3 km with a vertex every 100 m, then 20 km more with one every 10 m.
    private val base: List<LatLng> = List(31) { at(it * 100.0) } + List(2_000) { at(3_000.0 + (it + 1) * 10.0) }

    // Alternate: the same street to the split, then east 20 km with a vertex every 15 m.
    private val alt: List<LatLng> = List(16) { at(it * 100.0) } + List(1_340) { at(splitM, (it + 1) * 15.0) }

    private fun ahead(car: LatLng, anchorM: Double) =
        LiveAlternates.stillAhead(alt, LiveAlternates.forkOf(base, alt), car, anchorM, LiveAlternates.Rules.DRIVE)

    @Test fun theForkIsTheRealSplitNotTheTripOrigin() {
        val fork = requireNotNull(LiveAlternates.forkOf(base, alt)) { "the alternate forks" }
        assertEquals(splitM, fork.baseM, 20.0)
    }

    @Test fun onTheSharedStretch400mBeforeTheSplitTheAlternateIsKept() {
        assertTrue(ahead(at(splitM - 400.0), splitM - 400.0))
    }

    @Test fun justShortOfTheSplitTheAlternateIsKept() {
        assertTrue(ahead(at(splitM - 10.0), splitM - 10.0))
    }

    @Test fun fiftyMetersPastTheSplitOnTheDrivenRouteTheAlternateIsDropped() {
        assertFalse(ahead(at(splitM + 50.0), splitM + 50.0))
    }

    @Test fun aCarThatTookTheAlternateKeepsIt() {
        // Past the split by progress along the driven line, but on the alternate's own street.
        assertTrue(ahead(at(splitM, 60.0), splitM))
    }

    @Test fun anAlternateThatNeverRunsWithTheDrivenLineKeepsTheFarRule() {
        // A parallel street 100 m east all the way: no fork, kept while the car is within 150 m of it.
        val parallel = List(300) { at(it * 10.0, 100.0) }
        assertTrue(LiveAlternates.stillAhead(parallel, LiveAlternates.forkOf(base, parallel), at(500.0), 500.0, LiveAlternates.Rules.DRIVE))
        val farOff = List(300) { at(it * 10.0, 400.0) }
        assertFalse(LiveAlternates.stillAhead(farOff, LiveAlternates.forkOf(base, farOff), at(500.0), 500.0, LiveAlternates.Rules.DRIVE))
    }

    @Test fun theSideIsTheWayItLeaves() {
        val fork = LiveAlternates.forkOf(base, alt)!!
        assertEquals(-1, LiveAlternates.side(base, alt, fork)) // north, then east: to the right
        val west = List(16) { at(it * 100.0) } + List(1_340) { at(splitM, -(it + 1) * 15.0) }
        assertEquals(1, LiveAlternates.side(base, west, LiveAlternates.forkOf(base, west)!!))
    }

    @Test fun itsBubbleStandsAShortWayPastTheSplitAndMaySlideBack() {
        // The split is the last point still on the driven road, so up to JOIN_M past the corner itself.
        val fork = LiveAlternates.forkOf(base, alt)!!
        val splitEast = (alt[fork.altIdx].lng - lng0) * mLng
        assertTrue("$splitEast", splitEast in 0.0..LiveAlternates.JOIN_M + 1.0)
        val pts = LiveAlternates.bubblePoints(base, alt, fork, emptyList())
        assertEquals(splitEast + 120.0, (pts.first().lng - lng0) * mLng, 1.0)
        assertTrue("the next ones run back toward the split", pts[1].lng < pts[0].lng)
        assertTrue("never on the driven road", pts.all { (it.lng - lng0) * mLng > 30.0 })
        // A second alternate that shares the first one's way past the split is labeled where it runs alone.
        val second = alt.take(40) + List(400) { at(splitM + (it + 1) * 15.0, 24 * 15.0) }
        val apart = LiveAlternates.bubblePoints(base, second, LiveAlternates.forkOf(base, second), listOf(alt)).first()
        assertTrue((apart.lat - lat0) * mLat > splitM + 30.0)
    }

    @Test fun anOffsetThatRejoinsIsNotTheSplit() {
        // 60 m aside for 200 m near the start (two maps of one road), then the real split.
        val jog = List(16) { at(it * 100.0, if (it in 3..5) 60.0 else 0.0) } + List(1_340) { at(splitM, (it + 1) * 15.0) }
        assertEquals(splitM, LiveAlternates.forkOf(base, jog)!!.baseM, 30.0)
    }
}
