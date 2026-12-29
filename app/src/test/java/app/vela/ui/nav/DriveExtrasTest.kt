package app.vela.ui.nav

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bottom bar's lights ahead and its leaf (SPEC 4.9a). */
class DriveExtrasTest {
    private val lights = DriveExtras.Lights(doubleArrayOf(1000.0, 3000.0, 7000.0), 10_000.0)

    @After fun reset() = DriveExtras.clear()

    @Test fun `the bar counts the lights still ahead, to the next stop when there is one`() {
        assertEquals(3, DriveExtras.lightsAhead(lights, 10_000.0))
        assertEquals(1, DriveExtras.lightsAhead(lights, 4_000.0))
        assertEquals(2, DriveExtras.lightsAhead(lights, 10_000.0, toStopM = 5_000.0))
    }

    @Test fun `it says nothing when none are known or all are passed`() {
        assertNull(DriveExtras.lightsAhead(null, 5_000.0))
        assertNull(DriveExtras.lightsAhead(DriveExtras.Lights(DoubleArray(0), 10_000.0), 5_000.0))
        assertNull(DriveExtras.lightsAhead(lights, 2_000.0))
    }

    @Test fun `the leaf stays only while the drive is on the marked line`() {
        assertFalse(DriveExtras.leaf)
        DriveExtras.markedKey.value = "a"
        assertFalse(DriveExtras.leaf)
        DriveExtras.lineKey.value = "a"
        assertTrue(DriveExtras.leaf)
        DriveExtras.lineKey.value = "b" // a reroute
        assertFalse(DriveExtras.leaf)
    }
}
