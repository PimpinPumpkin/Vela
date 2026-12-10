package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

class DrivenFractionTest {
    @Test fun `a drive in nav mode cuts the line at the arrow`() {
        assertEquals(0.42f, drivenFraction(navMode = true, freeDrawn = false, live = 0.42f, held = 0.40f), 0f)
        // No arrow yet: the last cut holds, so a moment's gap never redraws the line un-driven.
        assertEquals(0.40f, drivenFraction(navMode = true, freeDrawn = false, live = null, held = 0.40f), 0f)
    }

    @Test fun `a paused drive or one off its route keeps the road already driven cut`() {
        assertEquals(0.40f, drivenFraction(navMode = false, freeDrawn = true, live = null, held = 0.40f), 0f)
    }

    @Test fun `a route that is not being driven is drawn whole`() {
        assertEquals(0f, drivenFraction(navMode = false, freeDrawn = false, live = null, held = 0.40f), 0f)
    }
}
