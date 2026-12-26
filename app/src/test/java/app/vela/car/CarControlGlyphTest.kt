package app.vela.car

import org.junit.Assert.assertEquals
import org.junit.Test

/** The size of the light and stop sign glyphs on the car map (issue #844). */
class CarControlGlyphTest {
    @Test fun `40 px times the overlay scale at the drive's zoom`() {
        assertEquals(24f, CarMapRenderer.controlGlyphPx(0.6f, 15.5), 0.01f)
        assertEquals(18f, CarMapRenderer.controlGlyphPx(0.45f, 15.5), 0.01f)
        assertEquals(36f, CarMapRenderer.controlGlyphPx(0.9f, 15.5), 0.01f)
    }

    @Test fun `it grows as the map zooms in and shrinks as it zooms out`() {
        assertEquals(31.2f, CarMapRenderer.controlGlyphPx(0.6f, 17.0), 0.01f)
        assertEquals(31.2f, CarMapRenderer.controlGlyphPx(0.6f, 18.5), 0.01f)
        assertEquals(16.8f, CarMapRenderer.controlGlyphPx(0.6f, 14.0), 0.01f)
        assertEquals(20.4f, CarMapRenderer.controlGlyphPx(0.6f, 14.75), 0.01f)
    }

    @Test fun `never smaller than 10 px or larger than 64`() {
        assertEquals(10f, CarMapRenderer.controlGlyphPx(0.3f, 13.5), 0.01f)
        assertEquals(64f, CarMapRenderer.controlGlyphPx(1.5f, 17.0), 0.01f)
    }
}
