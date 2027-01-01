package app.vela.ui.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The motion table (SPEC 10.1). */
class VelaMotionTest {
    @Test fun `nothing takes longer to leave than to come`() {
        assertTrue(VelaMotion.MENU_OUT_MS <= VelaMotion.MENU_IN_MS)
        assertTrue(VelaMotion.CHROME_OUT_MS <= VelaMotion.CHROME_IN_MS)
        assertTrue(VelaMotion.PAGE_FADE_MS <= VelaMotion.PAGE_FORWARD_MS)
        assertTrue(VelaMotion.SHARED_AXIS_OUT_MS < VelaMotion.SHARED_AXIS_MS)
    }

    @Test fun `every curve runs from 0 to 1 and never back`() {
        for (e in listOf(VelaMotion.QUINTIC, VelaMotion.STANDARD_IN, VelaMotion.STANDARD_OUT, VelaMotion.PAGE_EASING, VelaMotion.SHEET_FALL_EASING, VelaMotion.SHARED_AXIS_EASING)) {
            var prev = 0f
            for (i in 0..50) { val v = e.transform(i / 50f); assertTrue(v >= prev - 0.0001f && v <= 1.0001f); prev = v }
            assertEquals(1f, prev, 0.0001f)
        }
        assertEquals(0.96875f, VelaMotion.QUINTIC.transform(0.5f), 0.0001f) // 1 - 0.5^5
        assertTrue("in is fast first", VelaMotion.STANDARD_IN.transform(0.3f) > 0.5f)
        assertTrue("out is slow first", VelaMotion.STANDARD_OUT.transform(0.3f) < 0.3f)
    }
}
