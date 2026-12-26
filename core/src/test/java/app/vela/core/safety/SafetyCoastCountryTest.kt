package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Safety row's country on the shore and in Google's other address formats: a beach in Dubai read as Saudi Arabia because the address
 * "Dubai - United Arab Emirates" has no comma before the country and the point sat in no outline, so the Gulf's coarse Saudi box answered.
 */
class SafetyCoastCountryTest {
    @Test fun `Google's address formats name their country`() {
        val cases = listOf(
            "Dubai - United Arab Emirates" to "AE",
            "Jumeirah Beach - Dubai - United Arab Emirates" to "AE",
            "Botswana - Dubai - United Arab Emirates" to "AE",
            "Al Satwa - Dubai, UAE" to "AE",
            "Sheikh Zayed Rd, Dubai, U.A.E." to "AE",
            "Dubai – United Arab Emirates" to "AE",
            "دبي، الإمارات العربية المتحدة" to "AE",
            "Dubai\nUnited Arab Emirates" to "AE",
            "Doha, Qatar" to "QA",
            "Corniche Rd, Abu Dhabi - United Arab Emirates" to "AE",
            "Riyadh 12211, Saudi Arabia" to "SA",
            "Manama, Bahrain" to "BH",
            "Kuwait City, Kuwait" to "KW",
            "Muscat, Oman" to "OM",
            "Nathan Rd, Kowloon, Hong Kong" to "HK",
            "Marina Bay Sands, 10 Bayfront Ave, Singapore 018956" to "SG",
            "1-1 Marunouchi, Chiyoda City, Tokyo 100-0005, Japan" to "JP",
            "日本、東京都" to null,
            "Seoul, South Korea" to "KR",
            "Gangnam-gu, Seoul, Republic of Korea" to "KR",
            "Red Square, Moscow, Russia, 109012" to "RU",
            "Avenida Beira Mar - Mucuripe, Fortaleza - Ceará, Brazil" to "BR",
            "Rua Bocaiuva - Centro, Florianopolis - Santa Catarina" to null,
            "Copacabana, Rio de Janeiro - RJ, Brazil" to "BR",
            "Connaught Place, New Delhi, Delhi 110001, India" to "IN",
            "Taung Wine Road, Mawlamyine, Myanmar (Burma)" to "MM",
            "Gombe, Kinshasa, Congo - Kinshasa" to "CD",
            "Av. Paulista, São Paulo - SP, 01310-100, Brasil" to "BR",
            "Zurich, Schweiz" to "CH",
            "Laura Beach, Majuro Atoll, Marshall Islands" to "MH",
            "Honolulu, HI 96815" to "US",
            "Toronto, ON M5V 2T6" to "CA",
        )
        val wrong = cases.filter { SafetyPlaceCountry.isoOf(it.first) != it.second }.map { "${it.first} -> ${SafetyPlaceCountry.isoOf(it.first)}, want ${it.second}" }
        assertTrue("wrong: $wrong", wrong.isEmpty())
        assertTrue(cases.size >= 25)
    }

    @Test fun `a part that is only a postal code or a plus code never names a country`() {
        assertNull(SafetyPlaceCountry.isoOf("7HQQ56VJ+HJ"))
        assertNull(SafetyPlaceCountry.isoOf("Dubai, 12345"))
        assertNull(SafetyPlaceCountry.isoOf("Dubai - 00000"))
        assertEquals("AE", SafetyPlaceCountry.isoOf("Dubai, United Arab Emirates, 7HQQ56VJ+HJ"))
        assertEquals("AE", SafetyPlaceCountry.isoOf("Dubai - United Arab Emirates, 12345"))
        assertNull(SafetyPlaceCountry.isoOf("Atlanta - Georgia"))
    }

    @Test fun `the beach in Dubai is the United Arab Emirates by address and by position`() {
        // 7HQQ56VJ+HJ decoded by the Open Location Code algorithm: 25.19394 N, 55.23156 E.
        val beach = LatLng(25.19394, 55.23156)
        assertEquals("AE", SafetyWorld.countryIsoAt(beach))
        assertEquals("AE", SafetyWorld.countryIsoAt(beach, SafetyPlaceCountry.isoOf("Dubai - United Arab Emirates")))
        for ((lat, lng) in listOf(25.2048 to 55.2708, 25.112 to 55.139, 24.4539 to 54.3773, 24.40956 to 54.37808, 25.3 to 55.05)) {
            assertEquals("$lat,$lng", "AE", SafetyWorld.countryIsoAt(LatLng(lat, lng)))
        }
    }

    @Test fun `open Gulf water is not Saudi Arabia because its box is listed`() {
        assertNotEquals("SA", SafetyWorld.countryIsoAt(LatLng(26.2, 53.0)))
        assertNotEquals("SA", SafetyWorld.countryIsoAt(LatLng(25.6, 54.3)))
    }

    @Test fun `the address wins when it disagrees with the position`() {
        assertEquals("AE", SafetyWorld.countryIsoAt(LatLng(24.2, 51.9), "AE"))
        assertEquals("SA", SafetyWorld.countryIsoAt(LatLng(25.19394, 55.23156), "SA"))
    }

    @Test fun `shore points through 3 km of sea keep their country`() {
        val pts = listOf(
            Triple(26.23688, 50.58565, "BH"), Triple(26.2549, 50.58565, "BH"), Triple(25.29924, 51.56767, "QA"), Triple(25.30614, 51.58603, "QA"),
            Triple(29.38573, 47.96541, "KW"), Triple(29.40237, 47.95753, "KW"), Triple(23.63143, 58.40778, "OM"), Triple(23.64945, 58.40778, "OM"),
            Triple(1.27534, 103.86437, "SG"), Triple(1.2626, 103.87707, "SG"), Triple(22.30535, 114.17469, "HK"), Triple(22.32337, 114.17469, "HK"),
            Triple(17.87907, -62.86769, "BL"), Triple(17.86633, -62.88104, "BL"), Triple(49.46498, -2.51612, "GG"), Triple(49.47188, -2.49058, "GG"),
        )
        val wrong = pts.filter { SafetyWorld.countryIsoAt(LatLng(it.first, it.second)) != it.third }
            .map { "${it.first},${it.second}: want ${it.third} got ${SafetyWorld.countryIsoAt(LatLng(it.first, it.second))}" }
        assertTrue("wrong: $wrong", wrong.isEmpty())
    }

    @Test fun `a territory rectangle yields to a nearer outline of another country`() {
        // East of Doha is inside the UAE's large rectangle but Qatar's coast is nearer.
        assertEquals("QA", SafetyWorld.countryIsoAt(LatLng(25.30, 51.70)))
    }
}
