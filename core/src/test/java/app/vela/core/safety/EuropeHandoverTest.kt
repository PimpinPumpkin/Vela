package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * sp-crimeeurope3-1202: a bundled table that misses one point must not be held back for the rest of its country. A first source that fails or
 * has no answer hands over to the next source for that place within the same open, and the bundled table still answers the next place it holds.
 */
class EuropeHandoverTest {
    private class Http : SafetyHttp {
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? = null
    }

    private val fetcher = SafetyFetcher(Http())
    private val vilnius = LatLng(54.6872, 25.2797)
    private val kaunas = LatLng(54.9006, 23.8864)

    /** The real Lithuanian table source, except that it finds no unit for a point named by [miss]. */
    private fun sources(miss: (Double, Double) -> Boolean): Map<String, SafetySource> {
        val c = EuropeMunicipal.countries.first { it.id == "lt-ird" }
        val locator = AreaLocator { f, t, lat, lng -> if (miss(lat, lng)) null else EuropeMunicipal.LOCATOR.locate(f, t, lat, lng) }
        val table = AreaTableSource(c.id, c.attribution, c.resource, c.unit, locator, fetcher, levelLabel = c.levelLabel)
        return SafetySources.default(fetcher) + (c.id to table)
    }

    @Test fun `a table miss at one place does not hold the profile back for the next place of the country`() {
        val repo = SafetyRepository(sources { lat, _ -> lat in 54.6..54.75 }, world = SafetyWorldSource())
        // Vilnius: the table finds no unit; the open still ends with a row from the next level (the Eurostat region or the country row).
        val first = runBlocking { repo.assess(vilnius, "LT") }
        assertNotNull("a place the table misses still gets a row", first)
        assertEquals("handed over, not answered by the table", false, first!!.sourceId == "lt-ird")
        // Kaunas, a minute later: the table answers at its own level, not the country row the failed profile would have shown.
        val second = runBlocking { repo.assess(kaunas, "LT") }
        assertNotNull(second)
        assertEquals("lt-ird", second!!.sourceId)
        assertEquals("Kaunas", second.areaName)
        assertEquals("municipality level", second.tierLabel)
    }

    @Test fun `a source that throws for its first place hands over within the same open`() {
        val thrower = object : SafetySource {
            override val id = "lt-ird"
            override val attribution = "test"
            override suspend fun load(req: SafetyRequest): SafetyData? = error("source down")
        }
        val repo = SafetyRepository(SafetySources.default(fetcher) + (thrower.id to thrower), world = SafetyWorldSource())
        val a = runBlocking { repo.assess(kaunas, "LT") }
        assertNotNull("no place ends with no row while a bundled level covers it", a)
        assertEquals(false, a!!.sourceId == "lt-ird")
    }
}
