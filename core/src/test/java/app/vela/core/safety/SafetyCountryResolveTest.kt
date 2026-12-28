package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Safety row's country: the place's own address first, else the position through the outlines (1 km Europe and southern Africa,
 * the world's 2 km land outlines, hand outlines for the enclaves). Points are chosen at borders and enclaves.
 */
class SafetyCountryResolveTest {
    private class Pt(val name: String, val lat: Double, val lng: Double, val iso: String)

    private val points = listOf(
        Pt("Almaty pharmacy", 43.238, 76.945, "KZ"), Pt("Astana", 51.1694, 71.4491, "KZ"), Pt("Urumqi", 43.8256, 87.6168, "CN"),
        Pt("Bishkek", 42.8746, 74.5698, "KG"), Pt("Tashkent", 41.2995, 69.2401, "UZ"),
        Pt("Maputo store", -25.969, 32.573, "MZ"), Pt("Maseru, Lesotho", -29.31, 27.48, "LS"), Pt("Mbabane, Eswatini", -26.3054, 31.1367, "SZ"),
        Pt("Windhoek", -22.5609, 17.0658, "NA"),
        Pt("Torres del Paine", -51.0, -72.9, "CL"), Pt("Puerto Natales", -51.7236, -72.4975, "CL"), Pt("El Calafate", -50.3379, -72.2648, "AR"),
        Pt("Ushuaia", -54.8019, -68.303, "AR"), Pt("Buenos Aires", -34.6037, -58.3816, "AR"),
        Pt("Toronto Pearson", 43.6777, -79.6248, "CA"), Pt("Windsor ON", 42.3149, -83.0364, "CA"), Pt("Detroit", 42.3314, -83.0458, "US"),
        Pt("Niagara Falls ON", 43.0896, -79.0849, "CA"), Pt("Niagara Falls NY", 43.0962, -79.0377, "US"),
        Pt("Winnipeg", 49.8951, -97.1384, "CA"), Pt("Regina", 50.4452, -104.6189, "CA"), Pt("Vancouver", 49.2827, -123.1207, "CA"),
        Pt("Saskatoon", 52.1332, -106.6700, "CA"),
        Pt("Tijuana", 32.5149, -117.0382, "MX"), Pt("San Diego", 32.7157, -117.1611, "US"),
        Pt("Ciudad Juarez", 31.6904, -106.4245, "MX"), Pt("El Paso east side", 31.80, -106.40, "US"),
        Pt("Geneva", 46.2044, 6.1432, "CH"), Pt("Annemasse", 46.1938, 6.2354, "FR"), Pt("Basel", 47.5596, 7.5886, "CH"),
        Pt("Weil am Rhein area", 47.6, 7.65, "DE"), Pt("Saint-Louis", 47.5897, 7.5614, "FR"),
        Pt("Strasbourg", 48.5734, 7.7521, "FR"), Pt("Kehl", 48.5726, 7.8164, "DE"),
        Pt("Vienna", 48.2082, 16.3738, "AT"), Pt("Bratislava", 48.1486, 17.1077, "SK"),
        Pt("Udine", 46.0711, 13.2346, "IT"), Pt("Nova Gorica", 45.9564, 13.6483, "SI"),
        Pt("Kinshasa", -4.4419, 15.2663, "CD"), Pt("Brazzaville", -4.2634, 15.2429, "CG"),
        Pt("San Marino", 43.9424, 12.4578, "SM"), Pt("Vatican", 41.9029, 12.4534, "VA"), Pt("Rome", 41.8902, 12.4922, "IT"),
        Pt("Monaco", 43.7384, 7.4246, "MC"), Pt("Andorra la Vella", 42.5063, 1.5218, "AD"), Pt("Vaduz", 47.141, 9.5209, "LI"),
        Pt("Luxembourg", 49.6116, 6.1319, "LU"),
        Pt("Singapore", 1.3521, 103.8198, "SG"), Pt("Johor Bahru", 1.4927, 103.7414, "MY"),
        Pt("Hong Kong", 22.3193, 114.1694, "HK"), Pt("Macau", 22.1987, 113.5439, "MO"),
        Pt("Kaliningrad", 54.7104, 20.4522, "RU"),
        Pt("Belfast", 54.5973, -5.9301, "GB"), Pt("Derry", 54.9966, -7.3086, "GB"), Pt("Dublin", 53.3498, -6.2603, "IE"), Pt("Dundalk", 54.0, -6.4, "IE"),
        Pt("Gibraltar", 36.1408, -5.3536, "GI"), Pt("Ceuta", 35.8894, -5.3213, "ES"),
        Pt("Kathmandu", 27.7172, 85.324, "NP"), Pt("Erbil", 36.1911, 44.0092, "IQ"), Pt("Juba", 4.8594, 31.5713, "SS"),
        Pt("Seoul", 37.5665, 126.978, "KR"), Pt("Tokyo", 35.6762, 139.6503, "JP"), Pt("Reykjavik", 64.1466, -21.9426, "IS"),
        Pt("Port Moresby", -9.4438, 147.1803, "PG"),
    )

    @Test fun `every border and enclave point reads as its own country`() {
        assertTrue(points.size >= 40)
        val wrong = points.filter { SafetyWorld.countryIsoAt(LatLng(it.lat, it.lng)) != it.iso }
            .map { "${it.name}: want ${it.iso} got ${SafetyWorld.countryIsoAt(LatLng(it.lat, it.lng))}" }
        assertTrue("wrong: $wrong", wrong.isEmpty())
    }

    @Test fun `Baarle enclaves resolve to one of the two neighbors`() {
        // Baarle-Hertog's 22 Belgian parcels are far below the 1 km outline resolution: only the pair is pinned.
        assertTrue(SafetyWorld.countryIsoAt(LatLng(51.4458, 4.9297)) in setOf("NL", "BE"))
    }

    @Test fun `open sea in a box is still a point of no country`() {
        assertNull(SafetyWorld.countryIsoAt(LatLng(30.0, -40.0)))
    }

    @Test fun `the countries the reported places stand in have a table row`() {
        for (iso in listOf("KZ", "CL", "CA", "MZ", "AR", "US")) assertTrue("no row for $iso", iso in SafetyWorld.countries())
    }

    @Test fun `a place's own address country wins over its position`() {
        // A position on the wrong side of a simplified border: the address decides.
        assertEquals("CA", SafetyWorld.countryIsoAt(LatLng(42.3314, -83.0458), "CA"))
        assertEquals("KZ", SafetyWorld.countryIsoAt(LatLng(43.238, 76.945), "KZ"))
        // A code the table does not hold falls back to the position.
        assertEquals("US", SafetyWorld.countryIsoAt(LatLng(42.3314, -83.0458), "ZZ"))
        assertEquals("US", SafetyWorld.countryIsoAt(LatLng(42.3314, -83.0458), null))
    }

    @Test fun `address tails name their country`() {
        assertEquals("KZ", SafetyPlaceCountry.isoOf("Furmanov St 120, Almaty 050000, Kazakhstan"))
        assertEquals("CL", SafetyPlaceCountry.isoOf("Torres del Paine, Magallanes, Chile"))
        assertEquals("MZ", SafetyPlaceCountry.isoOf("Av. 24 de Julho, Maputo, Mozambique"))
        assertEquals("CA", SafetyPlaceCountry.isoOf("6301 Silver Dart Dr, Mississauga, ON L5P 1B2"))
        assertEquals("CA", SafetyPlaceCountry.isoOf("Toronto, ON M5V 2T6, Canada"))
        assertEquals("US", SafetyPlaceCountry.isoOf("1 Main St, Austin, TX 78701"))
        assertEquals("US", SafetyPlaceCountry.isoOf("1 Main St, Austin, TX 78701, USA"))
        assertEquals("GB", SafetyPlaceCountry.isoOf("10 High St, Belfast, UK"))
        assertEquals("HK", SafetyPlaceCountry.isoOf("Nathan Rd, Kowloon, Hong Kong"))
        assertEquals("CD", SafetyPlaceCountry.isoOf("Gombe, Kinshasa, DR Congo"))
        assertEquals("FI", SafetyPlaceCountry.isoOf("Helsinki, Finland"))
    }

    @Test fun `an address with no country gives none`() {
        assertNull(SafetyPlaceCountry.isoOf(null))
        assertNull(SafetyPlaceCountry.isoOf(""))
        assertNull(SafetyPlaceCountry.isoOf("123 Main St"))
        assertNull(SafetyPlaceCountry.isoOf("Atlanta, Georgia"))
        // A Mexican state code with a five digit postal code is not a US state.
        assertNull(SafetyPlaceCountry.isoOf("Av Revolucion, Tijuana, BC 22010"))
    }
}
