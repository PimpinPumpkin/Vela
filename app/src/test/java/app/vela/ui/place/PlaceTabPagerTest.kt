package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaceTabPagerTest {
    @Test fun `another tab jumps, a second tap on a scrolled Overview glides up, any other repeat does nothing`() {
        assertEquals(TabTapAction.Jump, tabTapAction("Overview", "Reviews", 0))
        assertEquals(TabTapAction.ScrollToTop, tabTapAction("Overview", "Overview", 300))
        assertEquals(TabTapAction.None, tabTapAction("Overview", "Overview", 0))
        assertEquals(TabTapAction.None, tabTapAction("Reviews", "Reviews", 900))
    }

    @Test fun `a tab is given back the scroll it was left at, under the stuck row`() {
        assertEquals(240, tabScrollUnderRow(100f, -140f))
        assertEquals(0, tabScrollUnderRow(100f, 400f))
        assertEquals(741, tabJumpTarget(500, 240))
        assertEquals(501, tabJumpTarget(500, null))
    }

    @Test fun `the content comes from the side its tab is on`() {
        val tabs = listOf("Overview", "Reviews", "Photos")
        assertEquals(1, tabSlideDirection(tabs, "Overview", "Photos"))
        assertEquals(-1, tabSlideDirection(tabs, "Photos", "Reviews"))
        assertEquals(0, tabSlideDirection(tabs, null, "Reviews"))
        assertEquals(0, tabSlideDirection(tabs, "Menu", "Reviews"))
    }

    @Test fun `the leaving content is gone before the arriving one shows`() {
        assertEquals(1f, tabLeaveAlpha(0f), 0.001f)
        assertEquals(0f, tabLeaveAlpha(TAB_SLIDE_OUT_MS.toFloat()), 0.001f)
        assertEquals(0f, tabArriveAlpha(TAB_SLIDE_OUT_MS.toFloat()), 0.001f)
        assertEquals(1f, tabArriveAlpha(TAB_SLIDE_MS.toFloat()), 0.001f)
        assertEquals(1f, tabSlideTravel(TAB_SLIDE_MS.toFloat()), 0.001f)
    }
}
