package app.vela.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CarFailureLogTest {
    @Test fun `a logged snapshot error keeps no tile numbers, paths or decimals`() {
        val raw = "Failed to load tile 14/1234/5678 from https://tiles.example.org/planet/v1/14/1234/5678.pbf at 1.2345,-6.789"
        assertEquals("Failed to load tile z/x/y from https://tiles.example.org/... at #,#", CarMapRenderer.scrubReason(raw))
        assertFalse(CarMapRenderer.scrubReason("file:///files/glyphs/Noto Sans Regular/0-255.pbf").contains("glyphs"))
        assertEquals("no reason given", CarMapRenderer.scrubReason(null))
    }
}
