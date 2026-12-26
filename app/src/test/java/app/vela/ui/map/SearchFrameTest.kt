package app.vela.ui.map

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where the map stands after a search: on a 720 x 1604 px screen at 1.75 px a dp, where Google Maps was recorded for the same
 * searches on 2026-12-22. Hits are given in px from the searched middle at zoom 15.
 */
class SearchFrameTest {
    private val strip = SearchFrame.Strip(720.0, 1604.0, 0.0, 1213.0, 252.0, 1.75)

    private fun hit(x: Int, y: Int): LatLng {
        val world = 512.0 * 1.75 * 32768.0
        return LatLng(Math.toDegrees(Math.atan(Math.sinh(-2.0 * Math.PI * y / world))), x / world * 360.0)
    }

    private fun goal(zoom: Double, hits: List<LatLng>, name: Boolean = false, zoomIn: Boolean = true, bearing: Double = 0.0, s: SearchFrame.Strip = strip) =
        SearchFrame.goal(ResultCamera.View(0.0, 0.0, zoom, bearing, 0.0), hits, if (name) 1 else 3, name, s, zoomIn, 15.5)

    /** Where [p] stands on the screen under camera [v], north up. */
    private fun onScreen(v: ResultCamera.View, p: LatLng, s: SearchFrame.Strip = strip): Pair<Double, Double> {
        val world = 512.0 * 1.75 * Math.pow(2.0, v.zoom)
        return (s.w / 2 + (p.lng - v.lng) / 360.0 * world) to (s.centerY + (SearchFrame.mercatorY(p.lat) - SearchFrame.mercatorY(v.lat)) * world)
    }

    private val middle = LatLng(0.0, 0.0)

    private fun assertKept(zoom: Double, v: ResultCamera.View) {
        assertEquals(zoom, v.zoom, 1e-9)
        assertEquals(360.0, onScreen(v, middle).first, 0.01)
        assertEquals(330.0, onScreen(v, middle).second, 10.0) // 330 in all four of Google's
    }

    private val coffee = listOf(327 to 239, 89 to 17, -82 to 76, -263 to 328, 146 to 143, -6 to 183, 1370 to 374, 71 to 229, -776 to 314, -67 to 158, 85 to 230, -136 to 66,
        -21 to 366, -141 to 99, 54 to 120, 1362 to 415, 37 to -163, -276 to 99, -1595 to -268, -1530 to 250).map { hit(it.first, it.second) }
    private val restaurants = listOf(1245 to 283, 50 to 52, -3776 to -931, -243 to 51, -136 to 66, -130 to 114, -43 to 132, 167 to 106, -434 to 100, -47 to 231, 454 to -403,
        -372 to 88, -41 to 361, -342 to 219, 2179 to -826, -84 to 119, 83 to -154, 119 to 164, -276 to 99, -1607 to -247).map { hit(it.first, it.second) }
    private val gas = listOf(-1534 to -179, 669 to -34, 516 to -412, 200 to 422, 718 to 492, -1505 to -1621, 694 to 474, 226 to 409, -1539 to -203, -1426 to -1632, -3682 to -1598,
        -2385 to -1724, 3590 to -644, 3570 to -582, -1430 to -1604, -126 to -78, -18 to 449, 3744 to -1253, 3839 to -599, 708 to 381).map { hit(it.first, it.second) }

    @Test fun coffeeOverAFewBlocksGoesOneStepOutAndKeepsTheMiddle() = assertKept(15.0, goal(16.0, coffee))

    @Test fun restaurantsOverADowntownKeepTheZoom() = assertKept(14.0, goal(14.0, restaurants))

    @Test fun gasOverAWideViewKeepsTheZoom() = assertKept(10.0, goal(10.0, gas))

    @Test fun aNameWhoseFirstHitIsJustOutsideGoesOneStepOut() = assertKept(13.0, goal(14.0, listOf(hit(1340, 372), hit(2600, 900)), name = true))

    @Test fun hitsInOnePileZoomIn() {
        val v = goal(12.0, restaurants)
        assertEquals(15.0, v.zoom, 1e-9)
        assertTrue(onScreen(v, middle).toString(), onScreen(v, middle).first in 320.0..400.0)
    }

    @Test fun searchThisAreaNeverZoomsIn() = assertKept(12.0, goal(12.0, restaurants, zoomIn = false))

    @Test fun hitsFarAwayAreFramedInTheStrip() {
        val far = listOf(hit(90_000, 100), hit(90_400, 300), hit(90_200, 200))
        val v = goal(14.0, far)
        for (p in far) {
            val (x, y) = onScreen(v, p)
            assertTrue("$x $y", x in 0.0..720.0 && y in 252.0..391.0)
        }
        assertEquals(15.5, goal(14.0, far.take(1), name = true).zoom, 1e-9)
    }

    @Test fun aListOverHalfTheScreenPutsTheMiddleInTheMiddleOfTheRest() {
        val half = SearchFrame.Strip(720.0, 1604.0, 0.0, 802.0, 252.0, 1.75)
        val v = goal(16.0, coffee, s = half)
        assertEquals(16.0, v.zoom, 1e-9)
        assertEquals(527.0, onScreen(v, middle, half).second, 0.5)
    }

    @Test fun aTurnedMapKeepsItsBearingAndTheMiddleAtTheSamePlaceOnTheScreen() {
        val v = goal(16.0, coffee, bearing = 90.0)
        assertEquals(90.0, v.bearing, 0.0)
        val straight = goal(16.0, coffee)
        // East is up: the camera's center, above the middle on the screen, lies east of it by as much as it lies north of it otherwise.
        assertEquals(0.0, v.lat, 1e-9)
        assertEquals((0.5 - SearchFrame.mercatorY(straight.lat)) * 360.0, v.lng, 1e-6)
    }

    @Test fun theNearestHitsAndTheFirstRowAreTaken() {
        fun at(deg: Double) = LatLng(0.0, deg)
        val near = listOf(at(0.05), at(0.06), at(0.07), at(0.10))
        assertEquals(near, SearchFrame.near(near + at(0.40), middle, 3))
        assertEquals(5, SearchFrame.near(listOf(at(0.40)) + near, middle, 3).size)
    }
}
