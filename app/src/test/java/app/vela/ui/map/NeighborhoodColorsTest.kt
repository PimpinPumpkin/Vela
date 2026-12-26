package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

/** Every palette has its own ink and halo for the neighborhood names. */
class NeighborhoodColorsTest {
    @Test fun `light ink is the city ink with a white halo`() {
        assertEquals("#2F3034", NeighborhoodColors.text(NeighborhoodColors.Palette.LIGHT))
        assertEquals("#FFFFFF", NeighborhoodColors.halo(NeighborhoodColors.Palette.LIGHT))
    }

    @Test fun `classic light shares the light ink`() {
        assertEquals(
            NeighborhoodColors.text(NeighborhoodColors.Palette.LIGHT),
            NeighborhoodColors.text(NeighborhoodColors.Palette.CLASSIC_LIGHT),
        )
    }

    @Test fun `dark ink and halo`() {
        assertEquals("#B5BFCD", NeighborhoodColors.text(NeighborhoodColors.Palette.DARK))
        assertEquals("#1B2026", NeighborhoodColors.halo(NeighborhoodColors.Palette.DARK))
    }

    @Test fun `amoled ink sits quiet on black`() {
        assertEquals("#ABB2BD", NeighborhoodColors.text(NeighborhoodColors.Palette.AMOLED))
        assertEquals("#000000", NeighborhoodColors.halo(NeighborhoodColors.Palette.AMOLED))
    }

    @Test fun `classic dark ink sits quiet on slate land`() {
        assertEquals("#ABB2BD", NeighborhoodColors.text(NeighborhoodColors.Palette.CLASSIC_DARK))
        assertEquals("#2b2f36", NeighborhoodColors.halo(NeighborhoodColors.Palette.CLASSIC_DARK))
    }

    @Test fun `palette mapping follows theme flags`() {
        assertEquals(NeighborhoodColors.Palette.LIGHT, NeighborhoodColors.palette(false, false, false))
        assertEquals(NeighborhoodColors.Palette.DARK, NeighborhoodColors.palette(true, false, false))
        assertEquals(NeighborhoodColors.Palette.AMOLED, NeighborhoodColors.palette(true, true, false))
        assertEquals(NeighborhoodColors.Palette.CLASSIC_LIGHT, NeighborhoodColors.palette(false, false, true))
        assertEquals(NeighborhoodColors.Palette.CLASSIC_DARK, NeighborhoodColors.palette(true, false, true))
    }
}
