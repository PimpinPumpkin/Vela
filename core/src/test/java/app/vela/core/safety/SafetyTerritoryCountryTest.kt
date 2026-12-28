package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Island territories and disputed places in the Safety row's country lookup, from the scripted world check of 840 cities. The place's
 * own address answers first (a territory with no crime table row still names itself), then the position through the outlines and the
 * territory rectangles. Territories have no figures: the row names the right place and the assessment is absent, never a neighbor's.
 */
class SafetyTerritoryCountryTest {
    private class Pt(val name: String, val country: String, val lat: Double, val lng: Double, val iso: String)

    private val cities = listOf(
        Pt("Abu Dhabi", "United Arab Emirates", 24.45118, 54.39696, "AE"),
        Pt("The Valley", "Anguilla", 18.21704, -63.05783, "AI"),
        Pt("Taulaga", "American Samoa", -11.05528, -171.08833, "AS"),
        Pt("Föglö", "Åland", 60.01392, 20.41377, "AX"),
        Pt("Gustavia", "Saint Barthélemy", 17.895, -62.851, "BL"),
        Pt("Hamilton", "Bermuda", 32.2949, -64.78303, "BM"),
        Pt("Kralendijk", "Caribbean Netherlands", 12.15, -68.26667, "BQ"),
        Pt("Oranjestad", "Caribbean Netherlands", 17.48303, -62.9864, "BQ"),
        Pt("San Pedro", "Belize", 17.91598, -87.9659, "BZ"),
        Pt("West Island", "Cocos Islands", -12.15681, 96.82251, "CC"),
        Pt("Avarua", "Cook Islands", -21.2075, -159.77546, "CK"),
        Pt("Flying Fish Cove", "Christmas Island", -10.42172, 105.67912, "CX"),
        Pt("Nicosia", "Cyprus", 35.17284, 33.35397, "CY"),
        Pt("Famagusta", "Cyprus", 35.12489, 33.94135, "CY"),
        Pt("Laayoune", "Western Sahara", 27.1418, -13.18797, "EH"),
        Pt("Dakhla", "Western Sahara", 23.68477, -15.95798, "EH"),
        Pt("Weno", "Federated States of Micronesia", 7.44648, 151.84135, "FM"),
        Pt("Hillsborough", "Grenada", 12.48292, -61.45597, "GD"),
        Pt("Cayenne", "French Guiana", 4.9381, -52.33455, "GF"),
        Pt("Kourou", "French Guiana", 5.16281, -52.64265, "GF"),
        Pt("Saint Peter Port", "Guernsey", 49.45981, -2.53527, "GG"),
        Pt("Basse-Terre", "Guadeloupe", 15.99714, -61.73214, "GP"),
        Pt("Grand-Bourg", "Guadeloupe", 15.88402, -61.3148, "GP"),
        Pt("Jerusalem", "Israel", 31.76904, 35.21633, "IL"),
        Pt("Tarawa", "Kiribati", 1.3278, 172.97696, "KI"),
        Pt("Little Cayman", "Cayman Islands", 19.66114, -80.10984, "KY"),
        Pt("Marigot", "Saint Martin", 18.06819, -63.08302, "MF"),
        Pt("Majuro", "Marshall Islands", 7.08971, 171.38027, "MH"),
        Pt("Saipan", "Northern Mariana Islands", 15.21233, 145.7545, "MP"),
        Pt("Fort-de-France", "Martinique", 14.60365, -61.07418, "MQ"),
        Pt("Plymouth", "Montserrat", 16.70555, -62.21292, "MS"),
        Pt("Victoria", "Malta", 36.04473, 14.24118, "MT"),
        Pt("Male", "Maldives", 4.17521, 73.50916, "MV"),
        Pt("Port Mathurin", "Mauritius", -19.68333, 63.41667, "MU"),
        Pt("Yaren", "Nauru", -0.55085, 166.9252, "NR"),
        Pt("Vaitape", "French Polynesia", -16.50741, -151.74913, "PF"),
        Pt("Saint-Pierre", "Saint Pierre and Miquelon", 46.77914, -56.1773, "PM"),
        Pt("Adamstown", "Pitcairn", -25.06597, -130.10147, "PN"),
        Pt("Tobi Village", "Palau", 3.00488, 131.12168, "PW"),
        Pt("Saint-Denis", "Réunion", -20.88231, 55.4504, "RE"),
        Pt("Gizo", "Solomon Islands", -8.10303, 156.84186, "SB"),
        Pt("Baie Sainte Anne", "Seychelles", -4.31997, 55.75338, "SC"),
        Pt("Jamestown", "Saint Helena", -15.92488, -5.71816, "SH"),
        Pt("Longyearbyen", "Svalbard", 78.22334, 15.64689, "SJ"),
        Pt("Philipsburg", "Sint Maarten", 18.026, -63.04582, "SX"),
        Pt("Cockburn Town", "Turks and Caicos Islands", 21.46122, -71.14188, "TC"),
        Pt("Fakaofo", "Tokelau", -9.3669, -171.2236, "TK"),
        Pt("Funafuti", "Tuvalu", -8.52425, 179.19417, "TV"),
        Pt("Road Town", "British Virgin Islands", 18.42693, -64.62079, "VG"),
        Pt("Charlotte Amalie", "United States Virgin Islands", 18.3419, -64.9307, "VI"),
        Pt("Mata-Utu", "Wallis and Futuna", -13.28163, -176.17453, "WF"),
        Pt("Mamoudzou", "Mayotte", -12.78234, 45.22878, "YT"),
    )

    @Test fun `address path names the territory`() {
        val wrong = cities.mapNotNull {
            val got = SafetyWorld.countryIsoAt(LatLng(it.lat, it.lng), SafetyPlaceCountry.isoOf("${it.name}, ${it.country}"))
            if (got != it.iso) "${it.name}: want ${it.iso} got $got" else null
        }
        assertTrue("wrong: $wrong", wrong.isEmpty())
    }

    @Test fun `position path names the territory`() {
        val wrong = cities.mapNotNull {
            val got = SafetyWorld.countryIsoAt(LatLng(it.lat, it.lng))
            if (got != it.iso) "${it.name}: want ${it.iso} got $got" else null
        }
        assertTrue("wrong: $wrong", wrong.isEmpty())
    }

    @Test fun `northern Cyprus is Cyprus, not Norway, and Siachen is not Slovenia`() {
        assertEquals("CY", SafetyWorld.countryIsoAt(LatLng(35.3387, 33.3183)))
        assertEquals("IN", SafetyWorld.countryIsoAt(LatLng(35.4, 77.1)))
    }

    @Test fun `a territory without a table row has no assessment`() {
        val src = SafetyWorldSource()
        val at = LatLng(14.60365, -61.07418)
        assertNull(src.assess(at, 0L, SafetyPlaceCountry.isoOf("Fort-de-France, Martinique")))
        assertNull(src.assess(at, 0L))
    }

    @Test fun `territory names read from an address`() {
        assertEquals("AX", SafetyPlaceCountry.isoOf("Mariehamn, Åland Islands"))
        assertEquals("VI", SafetyPlaceCountry.isoOf("Charlotte Amalie, U.S. Virgin Islands"))
        assertEquals("SJ", SafetyPlaceCountry.isoOf("9170 Longyearbyen, Svalbard"))
        assertEquals("FM", SafetyPlaceCountry.isoOf("Weno, Micronesia"))
    }
}
