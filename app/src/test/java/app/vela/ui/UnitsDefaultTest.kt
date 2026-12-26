package app.vela.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The units default is automatic by the country the user is in: a US-locale phone in
 *  a French city reads metric, while an explicit Settings > Units choice always wins (that half is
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

    @Test fun `the border with canada runs through the lakes, not along the 43rd parallel`() {
        // Minneapolis, Duluth, Milwaukee, Detroit, Flint, Buffalo, Rochester, Syracuse, Burlington, Portland and Bangor in Maine, Seattle.
        for (p in listOf(
            44.98 to -93.27, 46.79 to -92.10, 43.04 to -87.91, 42.35 to -83.06, 43.01 to -83.69, 42.89 to -78.86, 43.16 to -77.61,
            43.05 to -76.15, 44.48 to -73.21, 43.66 to -70.26, 44.80 to -68.77, 47.61 to -122.33,
        )) assertEquals("$p", "US", Units.countryForLatLng(p.first, p.second))
        // Windsor, London, Hamilton, Toronto, Sault Ste. Marie, Thunder Bay, Kingston, Ottawa, Quebec, Fredericton, Winnipeg.
        for (p in listOf(
            42.29 to -82.99, 42.98 to -81.25, 43.26 to -79.87, 43.65 to -79.38, 46.55 to -84.33, 48.41 to -89.25, 44.26 to -76.50,
            45.42 to -75.70, 46.81 to -71.21, 45.96 to -66.64, 49.90 to -97.14,
        )) assertEquals("$p", "CA", Units.countryForLatLng(p.first, p.second))
    }

    @Test fun `mexico reads metric up to the border`() {
        // San Diego, El Paso, Laredo, Brownsville, Miami; then Tijuana, Hermosillo, Chihuahua, Monterrey, Mexico City.
        for (p in listOf(32.72 to -117.16, 31.76 to -106.49, 27.53 to -99.49, 25.93 to -97.48, 25.76 to -80.19))
            assertEquals("$p", "US", Units.countryForLatLng(p.first, p.second))
        for (p in listOf(32.50 to -117.02, 29.07 to -110.96, 28.63 to -106.07, 25.67 to -100.31, 19.43 to -99.13))
            assertFalse("$p", Units.isImperialCountry(Units.countryForLatLng(p.first, p.second)))
    }

    @Test fun `the limit sign is that of the country driven in`() {
        fun sign(lat: Double, lng: Double, imperial: Boolean = false) =
            app.vela.core.nav.RegionRules.speedSign(Units.signRegionAt(lat, lng), imperial)
        val us = app.vela.core.nav.SpeedSign.US; val ca = app.vela.core.nav.SpeedSign.CANADA; val ring = app.vela.core.nav.SpeedSign.RING
        assertEquals(us, sign(38.58, -121.49)) // Sacramento, in kilometers too
        assertEquals(us, sign(18.40, -66.06)) // San Juan
        assertEquals(us, sign(13.47, 144.75)) // Guam
        assertEquals(ca, sign(43.65, -79.38, imperial = true)) // Toronto, in miles too
        assertEquals(ring, sign(51.51, -0.13, imperial = true)) // London signs miles in a ring
        assertEquals(ring, sign(48.86, 2.35, imperial = true)) // Paris, a country the outline does not name
        assertEquals(ring, sign(35.68, 139.69)) // Tokyo
        // North on I-5 from Seattle to Vancouver the sign changes once, at the border.
        val way = (0..17).map { sign(47.6 + it * 0.1, -122.45) }
        assertEquals(us, way.first())
        assertEquals(ca, way.last())
        assertEquals(1, way.zipWithNext().count { (a, b) -> a != b })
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
