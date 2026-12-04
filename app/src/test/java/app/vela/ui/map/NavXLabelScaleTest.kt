package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

/** The cross-street bubbles' distances follow the camera's zoom past town speed (user drive 2026-12-02). */
class NavXLabelScaleTest {
    @Test fun `zoomed out or at town zoom the meters stay`() {
        assertEquals(1.0, navXLabelScale(15.5), 1e-9)
        assertEquals(1.0, navXLabelScale(17.5), 1e-9)
    }

    @Test fun `zoomed in they shrink with the zoom, to half`() {
        assertEquals(Math.pow(2.0, -0.5), navXLabelScale(18.0), 1e-9)
        assertEquals(0.5, navXLabelScale(18.5), 1e-9)
        assertEquals(0.5, navXLabelScale(20.0), 1e-9)
    }
}
