package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** A place reads as the country it stands in, also where the neighbor's coarse box covers it (South Africa's box holds Maputo). */
class BorderCapitalTest {
    @Test fun `Maputo is Mozambique and its country row says so`() {
        val maputo = LatLng(-25.9692, 32.5732)
        assertEquals("MZ", SafetyWorld.countryIsoAt(maputo))
        assertNotNull(SafetyWorld.countryAt(maputo))
        assertEquals("Mozambique", SafetyWorld.countryAt(maputo)!!.name)
    }

    @Test fun `the neighbors of South Africa read as themselves and South African cities stay South African`() {
        assertEquals("SZ", SafetyWorld.countryIsoAt(LatLng(-26.3054, 31.1367))) // Mbabane
        assertEquals("BW", SafetyWorld.countryIsoAt(LatLng(-24.6282, 25.9231))) // Gaborone
        assertEquals("ZW", SafetyWorld.countryIsoAt(LatLng(-17.8292, 31.0522))) // Harare
        assertEquals("ZA", SafetyWorld.countryIsoAt(LatLng(-26.2041, 28.0473))) // Johannesburg
        assertEquals("ZA", SafetyWorld.countryIsoAt(LatLng(-29.8587, 31.0218))) // Durban
        assertEquals("ZA", SafetyWorld.countryIsoAt(LatLng(-33.9249, 18.4241))) // Cape Town
    }

    @Test fun `Kinshasa and Brazzaville, a river apart, are two countries`() {
        assertEquals("CD", SafetyWorld.countryIsoAt(LatLng(-4.3250, 15.3222)))
        assertEquals("CG", SafetyWorld.countryIsoAt(LatLng(-4.2634, 15.2429)))
    }

    @Test fun `Vienna and Bratislava, an hour apart, are two countries`() {
        assertEquals("AT", SafetyWorld.countryIsoAt(LatLng(48.2082, 16.3738)))
        assertEquals("SK", SafetyWorld.countryIsoAt(LatLng(48.1486, 17.1077)))
    }
}
