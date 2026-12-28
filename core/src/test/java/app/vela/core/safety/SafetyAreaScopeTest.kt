package app.vela.core.safety

import app.vela.core.area.AreaKind
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Safety row of an area sheet describes, and how a district is named. */
class SafetyAreaScopeTest {
    private val seoul = LatLng(37.5665, 126.9780) // the city pin lands in Jung-gu
    private val tokyo = LatLng(35.6895, 139.6917) // the city pin lands in Shinjuku

    @Test fun `district names carry the word the English map uses`() {
        assertEquals("Jung District", AdminNames.label("Jung", "KR"))
        assertEquals("Jung District", AdminNames.label("Jung-gu", "KR"))
        assertEquals("Jung District", AdminNames.label("Jung District", "KR"))
        assertEquals("Gangnam District", AdminNames.label("Gangnam", "kr"))
        assertEquals("Chuo City", AdminNames.label("Chuo", "JP"))
        assertEquals("Shinjuku City", AdminNames.label("Shinjuku-ku", "JP"))
        assertEquals("Shinjuku City", AdminNames.label("Shinjuku City", "JP"))
        assertEquals("Haidian District", AdminNames.label("Haidian", "CN"))
    }

    @Test fun `a name that is already a place name is left alone`() {
        assertEquals("Mitte", AdminNames.label("Mitte", "DE"))
        assertEquals("Coyoacán", AdminNames.label("Coyoacán", "MX"))
        assertEquals("Randwick", AdminNames.label("Randwick", "AU"))
        assertEquals("City of Melbourne", AdminNames.label("City of Melbourne", "AU"))
        assertEquals("", AdminNames.label("  ", "KR"))
    }

    @Test fun `arrondissements read as ordinals`() {
        assertEquals("1st arrondissement", AdminNames.label("1", "FR"))
        assertEquals("2nd arrondissement", AdminNames.label("02", "FR"))
        assertEquals("3rd arrondissement", AdminNames.label("Paris 3e Arrondissement", "FR"))
        assertEquals("11th arrondissement", AdminNames.label("11", "FR"))
        assertEquals("12th arrondissement", AdminNames.label("12", "FR"))
        assertEquals("21st", AdminNames.ordinal(21))
        assertEquals("Lyon", AdminNames.label("Lyon", "FR"))
    }

    @Test fun `two names are one place when one adds whole trailing words`() {
        assertTrue(AdminNames.sameName("New York", "New York City"))
        assertTrue(AdminNames.sameName("Sao Paulo", "São Paulo"))
        assertTrue(AdminNames.sameName("Washington", "Washington DC"))
        assertTrue(!AdminNames.sameName("York", "New York"))
        assertTrue(!AdminNames.sameName("", "Seoul"))
    }

    @Test fun `each sheet kind has one scope`() {
        assertEquals(SafetyArea.Scope.CITY, SafetyArea.scopeOf(AreaKind.CITY))
        assertEquals(SafetyArea.Scope.COUNTRY, SafetyArea.scopeOf(AreaKind.COUNTRY))
        assertEquals(SafetyArea.Scope.REGION, SafetyArea.scopeOf(AreaKind.REGION))
        assertEquals(SafetyArea.Scope.NONE, SafetyArea.scopeOf(AreaKind.CONTINENT))
        assertEquals(SafetyArea.Scope.PLACE, SafetyArea.scopeOf(AreaKind.NEIGHBORHOOD))
        assertEquals(SafetyArea.Scope.PLACE, SafetyArea.scopeOf(AreaKind.OTHER))
    }

    @Test fun `Seoul city sheet is Seoul and a business under the same pin is the district by its full name`() {
        assertEquals("Jung District", SafetyClassifier.at(seoul, "KR")!!.areaName)
        val city = SafetyArea.cityLevel(seoul, "Seoul", "KR")!!
        assertEquals("Seoul", city.areaName)
        assertEquals(SafetyTier.CITY, city.tier)
    }

    @Test fun `Tokyo city sheet is Tokyo, not the ward under the pin`() {
        assertEquals("Shinjuku City", SafetyClassifier.at(tokyo, "JP")!!.areaName)
        assertEquals("Tokyo", SafetyArea.cityLevel(tokyo, "Tokyo", "JP")!!.areaName)
    }

    @Test fun `a city made only of boroughs is their sum, weighted by residents`() {
        fun b(n: String, lat: Double, lng: Double, pop: Long, robbery: Int) = WorldCity(
            n, "KR", lat, lng, 3.0, 2025, mapOf(SafetyCategory.ROBBERY to SafetyCities.ratePer100k(robbery, pop)),
            mapOf(SafetyCategory.ROBBERY to robbery), pop, borough = true,
        )
        val rows = listOf(
            b("Aa", 37.56, 126.97, 100_000, 100), b("Bb", 37.60, 127.00, 300_000, 900), b("Far", 35.10, 129.05, 50_000, 5_000),
        )
        val row = SafetyArea.boroughCity(seoul, "Seoul", "KR", rows)!!
        assertEquals("Seoul", row.name)
        assertEquals(400_000L, row.population)
        assertEquals(1000, row.counts[SafetyCategory.ROBBERY])
        assertEquals(250.0, row.ratesPer100k[SafetyCategory.ROBBERY]!!, 1e-9) // (100 + 900) / 400,000, the far borough left out
        val cls = SafetyArea.cityLevel(seoul, "Seoul", "KR", rows, SafetyWorld.peers.filterKeys { it == "KR" })!!
        assertEquals("Seoul", cls.areaName)
        assertNull(SafetyArea.boroughCity(LatLng(10.0, 10.0), "X", "KR", rows))
    }

    @Test fun `a country sheet is the country row, named by its title`() {
        val kr = SafetyArea.countryLevel(seoul, "South Korea", null)!!
        assertEquals(SafetyTier.COUNTRY, kr.tier)
        assertEquals(SafetyWorld.countries()["KR"]!!.name, kr.areaName)
        assertEquals(SafetyWorld.countries()["JP"]!!.name, SafetyArea.countryLevel(seoul, "Japan", null)!!.areaName)
    }

    @Test fun `a region has a value only when a table is that region`() {
        assertNull(SafetyArea.regionLevel(seoul, "Gyeonggi"))
        val halton = LatLng(43.45, -79.80)
        assertNull(SafetyArea.regionLevel(halton, "Ontario"))
        val r = SafetyArea.regionLevel(halton, "Halton Region")
        assertNotNull(r)
        assertEquals("Halton Region", r!!.areaName)
    }

    @Test fun `New York city sheet is the whole city table`() {
        val nyc = LatLng(40.7128, -74.0060)
        val city = SafetyArea.cityLevel(nyc, "New York", "US")!!
        assertEquals("New York City", city.areaName)
        assertEquals(SafetyTier.CITY, city.tier)
        assertNotEquals(SafetyClassifier.at(nyc, "US")!!.areaName, city.areaName)
    }
}
