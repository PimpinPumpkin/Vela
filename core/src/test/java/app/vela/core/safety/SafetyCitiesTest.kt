package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyCitiesTest {
    private val body = """{"version":1,"sources":{"t":{"n":"Test feed","u":"https://example.org/"}},
      "peers":{"ZZ":{"n":"Testland","y":2025,"s":"t","p":1000000,"ct":{"robbery":500,"violence":2000}}},
      "cities":[
       {"n":"Alpha","c":"ZZ","la":37.0,"lo":-122.0,"r":10.0,"y":2025,"p":250000,"s":"t","ct":{"robbery":1000,"violence":500}},
       {"n":"Beta","c":"ZZ","la":37.0,"lo":-121.0,"r":10.0,"y":2024,"p":100000,"s":"t","u":"https://example.org/beta","ct":{"robbery":10}},
       {"n":"Inner","c":"ZZ","k":"b","la":37.02,"lo":-122.02,"r":3.0,"y":2025,"p":50000,"s":"t","ct":{"robbery":50},
        "g":[37.01,-122.03,37.01,-122.01,37.03,-122.01,37.03,-122.03]}]}"""

    private val table = SafetyCities.parse(body)

    @Test fun `rate math is count per 100000 residents`() {
        assertEquals(200.0, SafetyCities.ratePer100k(500, 250_000), 1e-9)
        assertEquals(0.0, SafetyCities.ratePer100k(5, 0), 0.0)
        val alpha = table.cities.first { it.name == "Alpha" }
        assertEquals(400.0, alpha.ratesPer100k[SafetyCategory.ROBBERY]!!, 1e-9)
        assertEquals(200.0, alpha.ratesPer100k[SafetyCategory.VIOLENCE]!!, 1e-9)
        assertNull(alpha.ratesPer100k[SafetyCategory.BIKE_THEFT])
        assertEquals(50.0, table.peers["ZZ"]!!.ratesPer100k[SafetyCategory.ROBBERY]!!, 1e-9)
        assertEquals("Test feed", alpha.sourceName)
        assertEquals("https://example.org/beta", table.cities.first { it.name == "Beta" }.sourceUrl)
    }

    @Test fun `a point in a city matches it and one between two cities matches none`() {
        assertEquals("Alpha", SafetyCities.match(table.cities, LatLng(37.05, -122.05))?.name)
        assertNull(SafetyCities.match(table.cities, LatLng(37.0, -121.5)))
        assertNull(SafetyCities.match(table.cities, LatLng(10.0, 10.0)))
    }

    @Test fun `a borough outline wins over the city around it`() {
        assertEquals("Inner", SafetyCities.match(table.cities, LatLng(37.02, -122.02))?.name)
        assertTrue(SafetyCities.match(table.cities, LatLng(37.02, -122.02))!!.borough)
        assertEquals("Alpha", SafetyCities.match(table.cities, LatLng(37.0, -122.0))?.name)
    }

    @Test fun `the bundled table is small and covers the regions`() {
        val t = SafetyCities.bundled
        assertTrue("rows ${t.cities.size}", t.cities.size in 150..800)
        val bytes = SafetyCities::class.java.getResourceAsStream("/app/vela/core/safety/cw_cities.json")!!.use { it.readBytes().size }
        assertTrue("size $bytes", bytes < 300_000)
        for (iso in listOf("US", "CA", "MX", "DE", "JP", "AU", "CO", "BR")) assertTrue(iso, t.cities.any { it.iso2 == iso })
        assertEquals(16, t.cities.count { it.borough && it.iso2 == "MX" })
        for (iso in t.cities.map { it.iso2 }.toSet()) assertNotNull("peer for $iso", t.peers[iso])
    }

    @Test fun `a bundled city answers at city level with its label and a Mexico City borough at borough level`() {
        val src = SafetyWorldSource()
        val atl = src.assess(LatLng(33.749, -84.388), 0L)!!
        assertEquals(SafetyTier.CITY, atl.tier)
        assertEquals("city level", atl.tierLabel)
        assertEquals(2025, atl.dataYear)
        assertEquals("Atlanta", atl.areaName)
        assertTrue(atl.counts.containsKey(SafetyCategory.ROBBERY))
        assertNull(atl.counts[SafetyCategory.BIKE_THEFT])
        val coy = src.assess(LatLng(19.3467, -99.1618), 0L)!!
        assertEquals("Coyoacán", coy.areaName)
        assertEquals("borough level", coy.tierLabel)
        assertEquals(SafetyTier.CITY, coy.tier)
    }

    @Test fun `a place outside every city falls to country`() {
        val a = SafetyWorldSource().assess(LatLng(-45.0, -70.0), 0L)!!
        assertEquals(SafetyTier.COUNTRY, a.tier)
        assertNotNull(a.areaName)
    }

    @Test fun `tier label survives the stored form`() {
        val coy = SafetyWorldSource().assess(LatLng(19.3467, -99.1618), 0L)!!
        val back = SafetyCodec.decode(SafetyCodec.encode(coy))!!
        assertEquals("borough level", back.tierLabel)
        val country = SafetyCodec.decode(SafetyCodec.encode(SafetyWorldSource().assess(LatLng(-45.0, -70.0), 0L)!!))!!
        assertEquals("country level", country.tierLabel)
    }

    @Test fun `new regions resolve to a city or district row with a same-source reference`() {
        val src = SafetyWorldSource()
        val tokyo = src.assess(LatLng(35.6938, 139.7034), 0L)!!
        assertEquals("Shinjuku", tokyo.areaName)
        assertEquals("borough level", tokyo.tierLabel)
        assertEquals(2025, tokyo.dataYear)
        val sydney = src.assess(LatLng(-33.8688, 151.2093), 0L)!!
        assertEquals(SafetyTier.CITY, sydney.tier)
        assertEquals("Sydney", sydney.areaName)
        val paulo = src.assess(LatLng(-23.5505, -46.6333), 0L)!!
        assertEquals(SafetyTier.CITY, paulo.tier)
        assertEquals("city level", paulo.tierLabel)
        assertTrue(paulo.areaName.startsWith("S"))
        assertNull(paulo.counts[SafetyCategory.ROBBERY])
    }
}
