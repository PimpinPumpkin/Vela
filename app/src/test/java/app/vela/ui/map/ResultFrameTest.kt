package app.vela.ui.map

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A results list is framed near the view it was searched from. Screen 720 x 1604, strip above the list about 640 x 160. */
class ResultFrameTest {
    private fun out(offsets: List<Pair<Float, Float>>, need: Int = 3, firstToo: Boolean = false) =
        ResultFrame.zoomOut(offsets, need, 320f, 80f, 360f, 802f, firstToo)

    @Test fun enoughHitsInTheStripKeepTheZoom() {
        assertEquals(0.0, out(listOf(10f to 20f, 300f to 5f, 40f to 79f, 9_000f to 9_000f))!!, 1e-9)
    }

    @Test fun hitsUnderTheListZoomOutOnlyUntilTheyShow() {
        // The third nearest is 160 px down, twice the half strip: one level, whatever lies 40 km away.
        assertEquals(-1.0, out(listOf(20f to 60f, 0f to 150f, 30f to 160f, 40_000f to 40_000f))!!, 1e-6)
    }

    @Test fun tooFewHitsInTheSearchedViewLeavesItToTheFit() {
        assertNull(out(listOf(20f to 60f, 0f to 150f, 900f to 0f)))
        assertNull(out(emptyList()))
    }

    @Test fun aNameSearchAlsoWantsItsFirstRowInView() {
        assertNull(out(listOf(5_000f to 0f, 10f to 10f), need = 1, firstToo = true))
        assertEquals(0.0, out(listOf(10f to 10f, 5_000f to 0f), need = 1, firstToo = true)!!, 1e-9)
    }

    @Test fun theFitTakesTheNearestHitsAndTheFirstRow() {
        val from = LatLng(0.0, 0.0)
        fun at(deg: Double) = LatLng(0.0, deg)
        val near = listOf(at(0.05), at(0.06), at(0.07), at(0.10))
        assertEquals(near, ResultFrame.near(near + at(0.40), from, 3))
        assertEquals(5, ResultFrame.near(listOf(at(0.40)) + near, from, 3).size)
    }
}
