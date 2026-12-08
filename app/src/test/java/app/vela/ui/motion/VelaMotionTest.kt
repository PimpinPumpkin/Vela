package app.vela.ui.motion

import app.vela.ui.place.SheetTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The motion table (SPEC 10.1): every family plays, exits are never longer than enters, and "remove animations" cuts. */
class VelaMotionTest {
    @Test fun `no family has a zero duration`() {
        for (f in VelaMotion.families) {
            assertTrue("${f.name} enter", f.enterMs > 0)
            assertTrue("${f.name} exit", f.exitMs > 0)
        }
    }

    @Test fun `exits are not longer than enters`() {
        for (f in VelaMotion.families) assertTrue("${f.name} exit ${f.exitMs} > enter ${f.enterMs}", f.exitMs <= f.enterMs)
    }

    @Test fun `the sheet family references the measured sheet timing`() {
        assertEquals(300, VelaMotion.SHEET_RISE_MS)
        assertEquals(SheetTiming.CLOSE_MS, VelaMotion.SHEET_FALL_MS)
    }

    @Test fun `pages rise with the sheet's enter and fall with its close`() {
        assertEquals(300, VelaMotion.PAGE_FORWARD_MS)
        assertEquals(180, VelaMotion.PAGE_BACK_MS)
        assertEquals(VelaMotion.SHEET_RISE_MS, VelaMotion.PAGE_FORWARD_MS)
        assertEquals(VelaMotion.SHEET_FALL_MS, VelaMotion.PAGE_BACK_MS)
        assertTrue(VelaMotion.PAGE_TRAVEL in 0.01f..0.25f)
    }

    @Test fun `the shared axis fade in waits for the fade out`() {
        assertEquals(VelaMotion.SHARED_AXIS_OUT_MS, VelaMotion.SHARED_AXIS_IN_FADE_DELAY_MS)
        assertTrue(VelaMotion.SHARED_AXIS_OUT_MS < VelaMotion.SHARED_AXIS_MS)
    }

    @Test fun `every family is listed once`() {
        val names = VelaMotion.families.map { it.name }
        assertEquals(names.size, names.toSet().size)
        assertTrue(names.containsAll(listOf("sheet", "page", "sharedAxisX", "fadeThrough", "dialog", "menu", "chrome")))
    }

    @Test fun `removed animations make every duration zero`() {
        for (f in VelaMotion.families) {
            assertEquals(0, VelaMotion.effectiveMs(f.enterMs, removed = true))
            assertEquals(0, VelaMotion.effectiveMs(f.exitMs, removed = true))
            assertEquals(f.enterMs, VelaMotion.effectiveMs(f.enterMs, removed = false))
        }
    }
}
