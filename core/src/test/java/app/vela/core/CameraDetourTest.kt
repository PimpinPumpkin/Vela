package app.vela.core

import app.vela.core.model.LatLng
import app.vela.core.nav.CameraDetour
import app.vela.core.model.distanceTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Side-street candidates around camera clusters (issue #600). Davis-fixture grid. */
class CameraDetourTest {
    // A road running due north, 101 vertices, ~11 km.
    private val north = (0..100).map { LatLng(38.5 + it * 0.001, -121.7) }

    @Test fun `a candidate sits 150 m to either side of the road at the cluster`() {
        val c = CameraDetour.candidates(north, listOf(3000.0)).single()
        assertEquals(3000.0, c.atM, 1.0)
        assertEquals(1, c.count)
        // Driving north: left is west (smaller longitude), right is east; both level with the road point.
        assertTrue(c.left.lng < -121.7 && c.right.lng > -121.7)
        assertEquals(c.left.lat, c.right.lat, 1e-6)
        val p = LatLng(38.5 + 3000.0 / 111_320.0, -121.7)
        assertEquals(150.0, p.distanceTo(c.left), 2.0)
        assertEquals(150.0, p.distanceTo(c.right), 2.0)
    }

    @Test fun `heads on one corner are one cluster, clusters are capped nearest first`() {
        // Three heads within 40 m at 1 km, then singles at 4, 6 and 8 km: four clusters, three kept.
        val cams = listOf(1010.0, 1000.0, 1030.0, 8000.0, 4000.0, 6000.0)
        val out = CameraDetour.candidates(north, cams)
        assertEquals(listOf(1000.0, 4000.0, 6000.0), out.map { it.atM })
        assertEquals(3, out.first().count)
    }

    @Test fun `the plan keeps stops and detour points in travel order`() {
        val a = LatLng(1.0, 1.0); val b = LatLng(2.0, 2.0); val v = LatLng(9.0, 9.0)
        // Stop a at 500 m, stop b with no position on the line, a via at 2 km: a, via, b? No: b's
        // position is unknown and it comes after a, so it fills in past a and the via sorts by its own.
        val plan = CameraDetour.mergePlan(listOf(500.0 to a, null to b), listOf(2000.0 to v))
        assertEquals(listOf(a, b, v), plan)
        val plan2 = CameraDetour.mergePlan(listOf(500.0 to a, 3000.0 to b), listOf(2000.0 to v))
        assertEquals(listOf(a, v, b), plan2)
        assertEquals(listOf(v), CameraDetour.mergePlan(emptyList(), listOf(2000.0 to v)))
    }

    @Test fun `an edited visible list gets the silent vias back where they were`() {
        // A drive with stops A (1 km) and B (5 km) and a detour via at 3 km; the user removes A
        // and adds C, which is not on the current route: the via stays between what remains.
        val merged = CameraDetour.mergeOrdered(listOf(5000.0 to "B", null to "C"), listOf(3000.0 to "via"))
        assertEquals(listOf("via", "B", "C"), merged)
    }

    @Test fun `the camera choice leads with the lightest route inside the cap and never over it`() {
        val o = { c: Int, eta: Double -> CameraDetour.Option(c, eta) }
        // Fewest cameras wins, ties go to the faster one.
        assertEquals(2, CameraDetour.choose(listOf(o(3, 1000.0), o(1, 1150.0), o(1, 1100.0)), 1000.0, 250.0))
        // The lighter route is over the cap: the leader stays.
        assertEquals(null, CameraDetour.choose(listOf(o(3, 1000.0), o(0, 1300.0)), 1000.0, 250.0))
        // Nothing beats the leader on cameras: the leader stays, even when something is faster.
        assertEquals(null, CameraDetour.choose(listOf(o(1, 1000.0), o(1, 900.0), o(2, 800.0)), 1000.0, 250.0))
        assertEquals(null, CameraDetour.choose(emptyList(), 1000.0, 250.0))
    }

    @Test fun `a route over the cap does not hide a qualifying improvement`() {
        val options = listOf(
            CameraDetour.Option(3, 1000.0),
            CameraDetour.Option(0, 1300.0),
            CameraDetour.Option(1, 1250.0),
            CameraDetour.Option(2, 1100.0),
        )

        assertEquals(2, CameraDetour.choose(options, 1000.0, 250.0))
    }

    @Test fun `the detour cap is measured from the fastest route after the leader changes`() {
        val options = listOf(
            CameraDetour.Option(2, 1200.0),
            CameraDetour.Option(0, 1250.1),
            CameraDetour.Option(1, 1250.0),
        )

        assertEquals(2, CameraDetour.choose(options, 1000.0, 250.0))
    }

    @Test fun `the faster route wins when camera counts tie within a second`() {
        val options = listOf(
            CameraDetour.Option(3, 1000.0),
            CameraDetour.Option(1, 1100.9),
            CameraDetour.Option(1, 1100.1),
            CameraDetour.Option(1, 1100.1),
        )

        assertEquals(2, CameraDetour.choose(options, 1000.0, 250.0))
    }

    @Test fun `invalid trial ETAs do not qualify as shorter routes`() {
        val options = listOf(
            CameraDetour.Option(3, 1000.0),
            CameraDetour.Option(0, -1.0),
            CameraDetour.Option(0, Double.NEGATIVE_INFINITY),
            CameraDetour.Option(1, 1100.0),
        )
        assertEquals(3, CameraDetour.choose(options, 1000.0, 250.0))
        assertEquals(null, CameraDetour.choose(options, Double.NaN, 250.0))
    }

    @Test fun `a cluster already tried from another route is not tried again`() {
        val cands = CameraDetour.candidates(north, listOf(1000.0, 4000.0))
        // The first cluster's corner, reached 30 m off along the road, counts as tried; the second does not.
        val tried = listOf(LatLng(38.5 + 1030.0 / 111_320.0, -121.7))
        val left = CameraDetour.untried(cands, tried)
        assertEquals(listOf(4000.0), left.map { it.atM })
        assertEquals(2, CameraDetour.untried(cands, emptyList()).size)
    }

    @Test fun `widerPair shifts upstream and offsets 320 m left and right`() {
        val cum = app.vela.core.nav.RouteProjection.cumulative(north)
        val (wl, wr) = CameraDetour.widerPair(north, cum, 3000.0)!!
        val upstream = LatLng(38.5 + 2750.0 / 111_320.0, -121.7)
        assertTrue(wl.lng < -121.7 && wr.lng > -121.7)
        assertEquals(CameraDetour.WIDER_OFFSET_M, upstream.distanceTo(wl), 3.0)
        assertEquals(CameraDetour.WIDER_OFFSET_M, upstream.distanceTo(wr), 3.0)
    }
}
