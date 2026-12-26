package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The edge pin's geometry: where the visible map is, and where on its edge the pin waits. */
class EdgePinMathTest {
    private val out = FloatArray(3)
    private val area = FloatArray(4)

    // A 1000 x 2000 px visible area at (0, 0); the pin reaches 100 px from its center.
    private fun clamp(px: Float, py: Float) = EdgePinMath.clamp(px, py, 0f, 0f, 1000f, 2000f, 100f, out)

    @Test fun `a place inside the visible area shows no pin`() {
        assertFalse(clamp(500f, 1000f))
        assertFalse(clamp(5f, 1995f)) // near the edge is still on screen
    }

    @Test fun `a place straight above sits at the top edge pointing up`() {
        assertTrue(clamp(500f, -3000f))
        assertEquals(500f, out[0], 0.01f)
        assertEquals(100f, out[1], 0.01f)
        assertEquals(-90f, out[2], 0.01f)
    }

    @Test fun `a place to the right sits at the right edge pointing right`() {
        assertTrue(clamp(5000f, 1000f))
        assertEquals(900f, out[0], 0.01f)
        assertEquals(1000f, out[1], 0.01f)
        assertEquals(0f, out[2], 0.01f)
    }

    @Test fun `the pin stays on the line from the center toward the place`() {
        // Up and to the left at 45 degrees: the line from (500, 1000) leaves through the left
        // side first (400 px to it against 900 px to the top).
        assertTrue(clamp(-1500f, -1000f))
        assertEquals(100f, out[0], 0.01f)
        assertEquals(600f, out[1], 0.01f)
        assertEquals(-135f, out[2], 0.01f)
        // The pointer aims at the place from where the pin is.
        val aim = Math.toDegrees(Math.atan2((-1000.0 - out[1]), (-1500.0 - out[0]))).toFloat()
        assertEquals(out[2], aim, 0.01f)
    }

    @Test fun `a place below the sheet sits on the bottom edge`() {
        assertTrue(clamp(700f, 2600f))
        assertEquals(1900f, out[1], 0.01f)
        assertTrue(out[0] > 500f && out[0] < 900f)
        assertTrue(out[2] > 0f && out[2] < 90f)
    }

    @Test fun `no projection or no room shows no pin`() {
        assertFalse(clamp(Float.NaN, 10f))
        assertFalse(clamp(10f, Float.POSITIVE_INFINITY))
        assertFalse(EdgePinMath.clamp(500f, -3000f, 0f, 0f, 150f, 2000f, 100f, out))
    }

    @Test fun `a pin following a moving place moves continuously along the edge`() {
        var lastX = Float.NaN
        for (step in 0..40) {
            assertTrue(clamp(-2000f + step * 100f, -4000f))
            if (!lastX.isNaN()) assertTrue(out[0] >= lastX && out[0] - lastX < 40f)
            lastX = out[0]
        }
    }

    @Test fun `portrait area sits under the chips, left of the buttons and above the sheet`() {
        val d = 2.5f
        assertTrue(
            EdgePinMath.visibleArea(
                1080f, 2400f, 0f, 0f, statusTop = 60f, density = d, landscape = false, sideInset = 0f,
                sheetTop = 1300f, chromeAboveSheet = false, out = area,
            ),
        )
        assertEquals(EdgePinMath.SIDE_GAP_DP * d, area[0], 0.01f)
        assertEquals(60f + EdgePinMath.TOP_PORTRAIT_DP * d, area[1], 0.01f)
        assertEquals(1080f - EdgePinMath.RIGHT_DP * d, area[2], 0.01f)
        assertEquals(1300f - EdgePinMath.ABOVE_SHEET_GAP_DP * d, area[3], 0.01f)
    }

    @Test fun `a low sheet also clears the buttons riding on it`() {
        val d = 2.5f
        assertTrue(
            EdgePinMath.visibleArea(
                1080f, 2400f, 0f, 0f, 60f, d, false, 0f, sheetTop = 2100f, chromeAboveSheet = true, out = area,
            ),
        )
        assertEquals(2100f - EdgePinMath.ABOVE_SHEET_CHROME_DP * d, area[3], 0.01f)
    }

    @Test fun `an unmeasured or covering sheet leaves no area`() {
        assertFalse(EdgePinMath.visibleArea(1080f, 2400f, 0f, 0f, 60f, 2.5f, false, 0f, 0f, false, area))
        // An expanded sheet whose top is above the chips.
        assertFalse(EdgePinMath.visibleArea(1080f, 2400f, 0f, 0f, 60f, 2.5f, false, 0f, 200f, false, area))
    }

    @Test fun `landscape takes the side panel off the left and ignores the sheet top`() {
        val d = 2f
        assertTrue(
            EdgePinMath.visibleArea(
                2400f, 1080f, 0f, 0f, 50f, d, landscape = true, sideInset = 900f,
                sheetTop = 120f, chromeAboveSheet = false, out = area,
            ),
        )
        assertEquals(900f + EdgePinMath.SIDE_GAP_DP * d, area[0], 0.01f)
        assertEquals(50f + EdgePinMath.TOP_LANDSCAPE_DP * d, area[1], 0.01f)
        assertEquals(1080f - EdgePinMath.BOTTOM_GAP_DP * d, area[3], 0.01f)
    }

    @Test fun `the area is in MapView pixels when the map is offset in the window`() {
        assertTrue(EdgePinMath.visibleArea(1080f, 2300f, 0f, 100f, 60f, 1f, false, 0f, 1500f, false, area))
        assertEquals(60f - 100f + EdgePinMath.TOP_PORTRAIT_DP, area[1], 0.01f)
        assertEquals(1400f - EdgePinMath.ABOVE_SHEET_GAP_DP, area[3], 0.01f)
    }

    // No double marker: the place's own pin stands in the strip the edge pin's area keeps clear.
    private fun drawn(px: Float, py: Float, cover: Float = 2000f) = EdgePinMath.realPinDrawn(px, py, 20f, 300f, 1080f, cover, 2.5f)

    @Test fun `a place whose pin is visible above the sheet draws no edge pin even inside the kept clear strip`() {
        // Sheet top 2000, area bottom would be 2000 - 82 dp (205 px): the tip at 1900 is outside the area but drawn.
        assertTrue(drawn(500f, 1900f))
        assertTrue(EdgePinMath.clamp(500f, 1900f, 20f, 300f, 1016f, 1795f, 100f, out)) // the area alone says "show"
    }

    @Test fun `a pin with only its head above the sheet still counts as drawn, a fully covered one does not`() {
        assertTrue(drawn(500f, 2000f + 37f * 2.5f - 5f)) // tip just under the sheet, head above it
        assertFalse(drawn(500f, 2000f + 37f * 2.5f + 5f)) // fully under the sheet
    }

    @Test fun `a pin in the right column or above the chips is judged by the screen, not the area`() {
        assertTrue(drawn(1070f, 1000f)) // inside the 64 dp right column, on screen
        assertFalse(drawn(500f, 250f)) // under the search bar and chips
        assertFalse(drawn(-100f, 1000f)) // off the left edge
        assertFalse(drawn(Float.NaN, 1000f))
    }
}
