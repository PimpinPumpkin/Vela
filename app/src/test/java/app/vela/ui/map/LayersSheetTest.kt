package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LayersSheetTest {
    @Test fun aTallScreenKeepsTheMapInViewAndAShortOneGivesThePanelMore() {
        assertEquals(0.60f, layersSheetMaxFraction(857, false), 0f)
        assertEquals(0.85f, layersSheetMaxFraction(640, false), 0f)
        assertEquals(0.85f, layersSheetMaxFraction(360, true), 0f)
    }

    @Test fun theDimmingStaysInRange() {
        assertEquals(0f, layersScrimAlpha(-0.2f), 0f)
        assertEquals(0.3f, layersScrimAlpha(0.5f), 1e-6f)
        assertEquals(LAYERS_SCRIM_ALPHA, layersScrimAlpha(1.3f), 0f)
    }

    @Test fun aClosedPanelTakesNoTouchAndNoFocus() {
        assertFalse(layersSheetPlaced(open = false, warm = false, slide = 0f, scrim = 0f))
        assertTrue(layersSheetPlaced(open = true, warm = false, slide = 0f, scrim = 0f))
        assertTrue(layersSheetPlaced(open = false, warm = false, slide = 0.4f, scrim = 0f))
        assertTrue(layersSheetPlaced(open = false, warm = true, slide = 0f, scrim = 0f))
    }
}
