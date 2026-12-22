package app.vela.core.fuel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review sweep 11-29: US territory in the Caribbean and the far south-east of Mexico are inside GasBuddy's area. */
class FuelRegionEdgesTest {
    @Test fun `puerto rico and the virgin islands are covered`() {
        assertTrue(FuelRegion.covers(18.47, -66.11)) // San Juan
        assertTrue(FuelRegion.covers(18.34, -64.93)) // Charlotte Amalie
    }

    @Test fun `chiapas and tabasco are covered`() {
        assertTrue(FuelRegion.covers(17.51, -91.98)) // Palenque
        assertTrue(FuelRegion.covers(16.25, -92.13)) // Comitan
        assertTrue(FuelRegion.covers(17.47, -91.42)) // Tenosique
    }

    @Test fun `the rest of the caribbean and central america stay out`() {
        assertFalse(FuelRegion.covers(18.49, -69.93)) // Santo Domingo
        assertFalse(FuelRegion.covers(23.13, -82.38)) // Havana
        assertFalse(FuelRegion.covers(14.63, -90.51)) // Guatemala City
        assertFalse(FuelRegion.covers(15.5, -88.0)) // Honduras
    }
}
