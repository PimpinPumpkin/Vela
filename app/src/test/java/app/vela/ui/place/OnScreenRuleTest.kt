package app.vela.ui.place

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnScreenRuleTest {
    private val w = 720f
    private val h = 1600f
    private val m = 800f

    @Test fun insideTheWindowLoads() = assertTrue(OnScreenRule.near(10f, 900f, 300f, 300f, w, h, m))

    @Test fun justBelowTheFoldWithinTheMarginLoads() = assertTrue(OnScreenRule.near(10f, h + 700f, 300f, 300f, w, h, m))

    @Test fun farBelowTheFoldWaits() = assertFalse(OnScreenRule.near(10f, h + 900f, 300f, 300f, w, h, m))

    @Test fun farRightInAHorizontalRowWaits() = assertFalse(OnScreenRule.near(w + 900f, 900f, 300f, 300f, w, h, m))

    @Test fun scrolledAboveTheTopButInMarginLoads() = assertTrue(OnScreenRule.near(10f, -900f, 300f, 300f, w, h, m))

    @Test fun farAboveTheTopWaits() = assertFalse(OnScreenRule.near(10f, -1200f, 300f, 300f, w, h, m))
}
