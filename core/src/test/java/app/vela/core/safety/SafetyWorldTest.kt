package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SafetyWorldTest {
    private val today = LocalDate.of(2026, 11, 30)

    @Test fun `country lookup returns figures for twelve countries on six continents`() {
        val cases = mapOf(
            LatLng(35.68, 139.69) to "JP", LatLng(13.75, 100.50) to "TH", LatLng(19.07, 72.87) to "IN",
            LatLng(30.05, 31.25) to "EG", LatLng(6.50, 3.37) to "NG", LatLng(-33.92, 18.42) to "ZA",
            LatLng(52.52, 13.40) to "DE", LatLng(48.85, 2.35) to "FR", LatLng(19.43, -99.13) to "MX",
            LatLng(-12.05, -77.04) to "PE", LatLng(-33.86, 151.21) to "AU", LatLng(-36.85, 174.76) to "NZ",
        )
        val src = SafetyWorldSource()
        for ((point, iso) in cases) {
            assertEquals(iso, SafetyWorld.countryIsoAt(point))
            val a = src.assess(point, 0L)
            assertNotNull("$iso assessment", a)
            // Berlin, Paris and Mexico City sit inside bundled city rows now (city tier); the rest still fall to the country.
            assertEquals(if (iso in setOf("DE", "FR", "MX", "JP", "AU")) SafetyTier.CITY else SafetyTier.COUNTRY, a!!.tier)
            assertTrue(a.ratesPer100k.isNotEmpty())
        }
    }

    @Test fun `a point at sea returns null`() {
        assertNull(SafetyWorld.countryIsoAt(LatLng(0.0, -30.0)))
        assertNull(SafetyWorldSource().assess(LatLng(0.0, -30.0), 0L))
    }

    @Test fun `country wording names the country and never says here`() {
        val a = SafetyWorldSource().assess(LatLng(-33.92, 18.42), 0L)!!
        assertEquals("South Africa", a.areaName)
        assertTrue(a.notices.isNotEmpty())
        for (n in a.notices) {
            assertTrue(n.text, n.text.contains("South Africa"))
            assertFalse(n.text, n.text.contains(" here"))
            assertFalse(n.headline, n.headline.contains(" here"))
        }
        assertEquals(SafetyLevel.VERY_HIGH, a.topLevel)
    }

    @Test fun `city wording names the city and compares with the national rate`() {
        val a = SafetyScorer.scoreRates(
            LatLng(13.75, 100.5), "test", "test", SafetyTier.CITY, "Bangkok", 2024,
            mapOf(SafetyCategory.ROBBERY to 30.0), mapOf(SafetyCategory.ROBBERY to 100),
            mapOf(SafetyCategory.ROBBERY to 10.0), "the national rate in Thailand", 0L,
        )
        assertEquals(SafetyTier.CITY, a.tier)
        assertEquals(SafetyLevel.HIGH, a.topLevel)
        assertTrue(a.notices.single().text.contains("Bangkok"))
        assertFalse(a.notices.single().text.contains(" here"))
    }

    @Test fun `a country-only point gets COUNTRY through the repository and a UK point keeps POINT`() = runBlocking {
        val worldOnly = SafetyRepository(emptyMap(), store = MemorySafetyStore(), clock = { 0L }, today = { today }, world = SafetyWorldSource())
        val bangkok = worldOnly.assess(LatLng(13.75, 100.50))
        assertNotNull(bangkok)
        assertEquals(SafetyTier.COUNTRY, bangkok!!.tier)
        assertNull(worldOnly.assess(LatLng(0.0, -30.0)))

        val http = FakeHttp { url ->
            ok((0 until 40).joinToString(",", "[", "]") {
                """{"category":"violent-crime","location":{"latitude":"51.5000","longitude":"-0.1200"},"month":"${url.substringAfter("date=")}"}"""
            })
        }
        val fetcher = SafetyFetcher(http, clock = { 0L })
        val uk = SafetyRepository(SafetySources.default(fetcher), store = MemorySafetyStore(), clock = { 0L }, today = { today }, world = SafetyWorldSource())
        val london = uk.assess(LatLng(51.5, -0.12))
        assertNotNull(london)
        assertEquals(SafetyTier.POINT, london!!.tier)
    }
}
