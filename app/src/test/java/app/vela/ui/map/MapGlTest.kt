package app.vela.ui.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapGlTest {
    @Test fun `a device that states ES 3 is never asked`() {
        assertFalse(MapGl.verdict(0x30000) { error("asked") })
        assertFalse(MapGl.verdict(0x30002) { error("asked") })
    }

    @Test fun `a device that states ES 2 or nothing is judged by what its driver offers`() {
        for (stated in listOf(0, 0x20000)) {
            assertTrue(MapGl.verdict(stated) { 0 })
            assertFalse(MapGl.verdict(stated) { 1 })
            // A driver that could not be asked gets the map, as before.
            assertFalse(MapGl.verdict(stated) { null })
        }
    }
}
