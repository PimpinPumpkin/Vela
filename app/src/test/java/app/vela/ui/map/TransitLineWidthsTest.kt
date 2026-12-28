package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rail layer's width rules: Google's measured stroke and line distance per zoom. */
class TransitLineWidthsTest {
    @Test fun bandMatchesTheMeasuredStops() {
        assertEquals(1.0f, TransitLineWidths.bandDp(11f), 1e-4f)
        assertEquals(1.8f, TransitLineWidths.bandDp(13f), 1e-4f)
        assertEquals(2.0f, TransitLineWidths.bandDp(15f - 1f), 1e-4f)
        assertEquals(2.5f, TransitLineWidths.bandDp(17f), 1e-4f)
        assertEquals(2.5f, TransitLineWidths.bandDp(19f), 1e-4f)
        assertEquals(1.0f, TransitLineWidths.bandDp(5f), 1e-4f)
    }

    @Test fun linesSideBySideKeepGooglesDistanceAndTheirFullWidth() {
        // Google's zoom 14, 15, 16: 4.0, 4.2 and 4.7 dp from line to line.
        for ((z, dp) in listOf(13f to 4.0f, 14f to 4.2f, 15f to 4.7f)) {
            assertEquals(dp, TransitLineWidths.stepDp(z), 0.11f)
            assertEquals(TransitLineWidths.stepDp(z), TransitLineWidths.bandDp(z) + 2 * TransitLineWidths.casingDp(z), 1e-4f)
        }
    }

    @Test fun widthGrowsWithZoom() {
        var prev = 0f
        for (z in 8..19) { val w = TransitLineWidths.bandDp(z.toFloat()); assertTrue(w >= prev); prev = w }
    }
}
