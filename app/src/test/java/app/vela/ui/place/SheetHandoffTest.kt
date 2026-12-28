package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SheetHandoffTest {
    @Test
    fun `a picked row hands the half list's height over once`() {
        SheetHandoff.listShown(900, full = false)
        SheetHandoff.arm(now = 10_000)
        assertTrue(SheetHandoff.armed(now = 10_100))
        assertEquals(900, SheetHandoff.takeStartPx(now = 10_100))
        assertEquals(0, SheetHandoff.takeStartPx(now = 10_200))
    }

    @Test
    fun `a full list is not a height to grow from`() {
        SheetHandoff.listShown(2000, full = true)
        SheetHandoff.arm(now = 20_000)
        assertTrue(SheetHandoff.armed(now = 20_100))
        assertEquals(0, SheetHandoff.takeStartPx(now = 20_100))
    }

    @Test
    fun `an old pick and a side panel arm nothing`() {
        SheetHandoff.listShown(900, full = false)
        SheetHandoff.arm(now = 30_000)
        assertFalse(SheetHandoff.armed(now = 32_000))
        SheetHandoff.listShown(0, full = false)
        SheetHandoff.arm(now = 40_000)
        assertFalse(SheetHandoff.armed(now = 40_100))
    }
}
