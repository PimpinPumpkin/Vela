package app.vela.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The units default is automatic by the country the user is in: a US-locale phone in
 *  a Canadian city reads metric, while an explicit Settings > Units choice always wins (that half is
 *  [Units.applyLocation], which needs a Context and is covered by the phone check, not here).
 *  The UK keeps road miles/mph like the roads are signed; yards are not used anywhere. */
class UnitsDefaultTest {
    @Test fun `toronto reads metric`() {
        assertEquals("CA", Units.countryForLatLng(43.65, -79.38))
        assertFalse(Units.isImperialCountry(Units.countryForLatLng(43.65, -79.38)))
    }

    @Test fun `canada reads metric coast to coast`() {
        for (p in listOf(43.65 to -79.38, 49.28 to -123.12, 45.50 to -73.57, 44.65 to -63.57)) {
            assertEquals("CA", Units.countryForLatLng(p.first, p.second))
            assertFalse(Units.isImperialCountry(Units.countryForLatLng(p.first, p.second)))
        }
    }

    @Test fun `us reads imperial with alaska and hawaii`() {
        for (p in listOf(40.71 to -74.0, 34.05 to -118.24, 61.21 to -149.9, 21.31 to -157.86)) {
            assertEquals("US", Units.countryForLatLng(p.first, p.second))
            assertTrue(Units.isImperialCountry(Units.countryForLatLng(p.first, p.second)))
        }
    }

    @Test fun `uk liberia and myanmar read imperial`() {
        assertEquals("GB", Units.countryForLatLng(51.5, -0.1))
        assertTrue(Units.isImperialCountry("GB"))
        assertTrue(Units.isImperialCountry("LR"))
        assertTrue(Units.isImperialCountry("MM"))
    }

    @Test fun `everywhere else and unknown read metric`() {
        assertEquals(null, Units.countryForLatLng(52.52, 13.4))
        assertFalse(Units.isImperialCountry(Units.countryForLatLng(52.52, 13.4)))
        assertFalse(Units.isImperialCountry(null))
        assertFalse(Units.isImperialCountry(""))
        assertFalse(Units.isImperialCountry("CA"))
        assertFalse(Units.isImperialCountry("DE"))
    }
}
