package app.vela.core.util

import app.vela.core.model.LatLng
import app.vela.core.safety.SafetyCountryOutlines
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** The one clock of a single-zone country, from the country outlines. */
class SingleZoneCountryTest {
    @After fun clear() = PlaceZones.clear()

    private fun id(lat: Double, lng: Double) = SingleZoneCountry.zoneFor(lat, lng)?.id

    @Test fun tokyoIsTokyo() = assertEquals("Asia/Tokyo", id(35.6762, 139.6503))
    @Test fun londonIsLondon() = assertEquals("Europe/London", id(51.5074, -0.1278))
    @Test fun helsinkiIsHelsinki() = assertEquals("Europe/Helsinki", id(60.1699, 24.9384))
    @Test fun sanFranciscoHasNoSingleZone() = assertNull(id(37.7749, -122.4194))
    @Test fun openSeaHasNoZone() = assertNull(id(35.0, -40.0))

    @Test fun severalZoneCountriesAnswerNull() {
        assertNull(id(55.7558, 37.6173)) // Moscow, Russia
        assertNull(id(43.6532, -79.3832)) // Toronto, Canada
        assertNull(id(19.4326, -99.1332)) // Mexico City
        assertNull(id(-23.5505, -46.6333)) // Sao Paulo, Brazil
        assertNull(id(-33.8688, 151.2093)) // Sydney, Australia
        assertNull(id(-6.2088, 106.8456)) // Jakarta, Indonesia
        assertNull(id(28.3949, -16.5000)) // Tenerife: Spain's outline also holds the Canaries, so Spain is out
    }

    /** Natural Earth's default file draws Crimea with Russia and puts Narva and Heihe on the Russian bank of their rivers: both outline files are corrected there. */
    @Test fun crimeaNarvaAndHeiheLieInTheirCountries() {
        for ((lat, lng, iso) in listOf(
            Triple(44.9521, 34.1024, "UA"), Triple(45.3531, 36.4743, "UA"), Triple(44.6167, 33.5254, "UA"), // Simferopol, Kerch, Sevastopol
            Triple(45.3570, 36.6150, "UA"), Triple(45.3400, 36.6750, "RU"), Triple(45.2126, 36.7167, "RU"), // Port Krym; Port Kavkaz and Taman across the strait
            Triple(59.3797, 28.1791, "EE"), Triple(59.3764, 28.2233, "RU"), // Narva, Ivangorod
            Triple(50.2451, 127.5286, "CN"), Triple(50.2907, 127.5272, "RU"), // Heihe, Blagoveshchensk
        )) {
            assertEquals("$lat,$lng", iso, SafetyCountryOutlines.isoAt(lat, lng))
        }
        for ((lat, lng, iso) in listOf(Triple(44.9521, 34.1024, "UA"), Triple(59.3797, 28.1791, "EE"), Triple(50.2451, 127.5286, "CN")))
            assertTrue(iso, iso in SafetyCountryOutlines.landInView(lat - 0.05, lng - 0.05, lat + 0.05, lng + 0.05, 1500).keys)
        assertEquals("Europe/Tallinn", id(59.3797, 28.1791))
        // Ukraine, Russia and China keep more than one clock, so nothing is guessed there: Crimea's clocks show Moscow's time.
        assertNull(id(44.9521, 34.1024))
        assertNull(id(50.2451, 127.5286))
    }

    @Test fun capitals() {
        val expect = listOf(
            Triple(48.8566, 2.3522, "Europe/Paris"), Triple(52.52, 13.405, "Europe/Berlin"), Triple(41.9028, 12.4964, "Europe/Rome"),
            Triple(52.3676, 4.9041, "Europe/Amsterdam"), Triple(50.8503, 4.3517, "Europe/Brussels"), Triple(53.3498, -6.2603, "Europe/Dublin"),
            Triple(59.3293, 18.0686, "Europe/Stockholm"), Triple(59.9139, 10.7522, "Europe/Oslo"), Triple(55.6761, 12.5683, "Europe/Copenhagen"),
            Triple(52.2297, 21.0122, "Europe/Warsaw"), Triple(47.3769, 8.5417, "Europe/Zurich"), Triple(48.2082, 16.3738, "Europe/Vienna"),
            Triple(50.0755, 14.4378, "Europe/Prague"), Triple(37.9838, 23.7275, "Europe/Athens"), Triple(41.0082, 28.9784, "Europe/Istanbul"),
            Triple(37.5665, 126.978, "Asia/Seoul"), Triple(25.033, 121.5654, "Asia/Taipei"), Triple(1.3521, 103.8198, "Asia/Singapore"),
            Triple(22.3193, 114.1694, "Asia/Hong_Kong"), Triple(13.7563, 100.5018, "Asia/Bangkok"), Triple(21.0278, 105.8342, "Asia/Ho_Chi_Minh"),
            Triple(14.5995, 120.9842, "Asia/Manila"), Triple(31.7683, 35.2137, "Asia/Jerusalem"), Triple(25.2048, 55.2708, "Asia/Dubai"),
            Triple(28.6139, 77.209, "Asia/Kolkata"), Triple(-36.8485, 174.7633, "Pacific/Auckland"), Triple(30.0444, 31.2357, "Africa/Cairo"),
            Triple(-1.2921, 36.8219, "Africa/Nairobi"), Triple(-26.2041, 28.0473, "Africa/Johannesburg"), Triple(4.711, -74.0721, "America/Bogota"),
            Triple(-12.0464, -77.0428, "America/Lima"), Triple(23.1136, -82.3666, "America/Havana"), Triple(-34.6037, -58.3816, "America/Argentina/Buenos_Aires"),
        )
        for ((lat, lng, zone) in expect) assertEquals("$lat,$lng", zone, id(lat, lng))
    }

    @Test fun everyTableEntryIsAKnownZone() {
        assertTrue(SingleZoneCountry.TABLE.size > 100)
        for ((iso, zone) in SingleZoneCountry.TABLE) {
            assertTrue(iso, iso.length == 2 && iso.all { it in 'A'..'Z' })
            assertTrue("$iso $zone", ZoneId.of(zone).id == zone)
        }
        for (many in listOf("US", "CA", "MX", "BR", "RU", "AU", "ID", "KZ", "MN", "CL", "EC", "PG", "CN", "UA", "ES", "PT", "GL"))
            assertTrue(many, many !in SingleZoneCountry.TABLE)
    }

    private fun at(lat: Double, lng: Double) = app.vela.core.model.Place("p", "A cafe", LatLng(lat, lng))

    @Test fun aPlaceNothingDescribedReadsItsCountrysClock() {
        assertEquals("Asia/Tokyo", PlaceZones.knownZoneFor(at(35.6762, 139.6503))?.id)
        assertNull(PlaceZones.knownZoneFor(at(37.7749, -122.4194)))
        val ms = java.time.Instant.parse("2026-12-10T23:00:00Z").toEpochMilli()
        assertEquals(java.time.LocalDateTime.of(2026, 12, 11, 8, 0), PlaceZones.localNow(at(35.6762, 139.6503), ms))
    }

    @Test fun aLearnedZoneBeatsTheCountryTable() {
        PlaceZones.learn(null, 35.6762, 139.6503, "Asia/Seoul")
        assertEquals("Asia/Seoul", PlaceZones.knownZoneFor(at(35.6762, 139.6503))?.id)
    }
}
