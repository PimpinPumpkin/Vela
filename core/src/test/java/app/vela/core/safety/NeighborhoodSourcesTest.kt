package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The neighborhood level of the Netherlands (wijk) and of Paris, Lyon and Marseille (arrondissement), on saved replies; and the bundled tables of Barcelona and Berlin. */
class NeighborhoodSourcesTest {
    private val today = LocalDate.of(2026, 12, 25)
    private fun req(lat: Double, lng: Double) = SafetyRequest(LatLng(lat, lng), SafetyWindow(today))
    private fun res(name: String) = (javaClass.getResourceAsStream("/safety/$name") ?: error("missing $name")).readBytes().decodeToString()

    private class Web(val answer: (String) -> String?) : SafetyHttp {
        val urls = ArrayList<String>()
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply {
            urls += url
            return answer(url)?.let { SafetyReply(200, it) } ?: SafetyReply(503, null)
        }
    }

    private object Municipality : SafetySource {
        override val id = "nl-cbs"
        override val attribution = "t"
        override suspend fun load(req: SafetyRequest): SafetyData =
            AreaData(id, "the municipality", AreaUnit.MUNICIPALITY, mapOf(SafetyCategory.VIOLENCE to 1), 1000, mapOf(SafetyCategory.VIOLENCE to 1.0), "r", "2025")
    }

    private fun utrecht(url: String): String = res(
        when { "locatieserver" in url -> "nl_wijk_place_utrecht.json"; "86165NED" in url -> "nl_wijk_people_utrecht.json"; "47022NED" in url -> "nl_wijk_crimes_utrecht.json"; else -> error(url) },
    )

    @Test fun `a dutch place reads its own wijk, pickpocketing included`() = runBlocking {
        val web = Web(::utrecht)
        val d = DutchNeighborhoodSource(SafetyFetcher(web), Municipality).load(req(52.0907, 5.1214)) as AreaData
        assertEquals(3, web.urls.size)
        assertTrue(java.net.URLDecoder.decode(web.urls[2], "UTF-8"), "Perioden ge '2025MM10'" in java.net.URLDecoder.decode(web.urls[2], "UTF-8"))
        assertEquals("nl-cbs", d.sourceId)
        assertEquals("Binnenstad, Utrecht", d.areaName)
        assertEquals(20_645, d.residents)
        assertEquals("Dec 2025 to Nov 2026", d.period) // the two older months in the reply are not counted
        assertEquals(
            mapOf(
                SafetyCategory.VIOLENCE to 374, SafetyCategory.ROBBERY to 16, SafetyCategory.VEHICLE to 660, SafetyCategory.BIKE_THEFT to 1568,
                SafetyCategory.THEFT_PERSON to 362, SafetyCategory.WEAPONS to 27,
            ),
            d.counts,
        )
        val a = SafetyScorer.scoreArea(d, LatLng(52.0907, 5.1214), "t", 1L)
        val m = SafetyPageModels.of(a)!!
        assertEquals(FigureScope.NEIGHBOURHOOD, m.scope)
        assertTrue(m.figures.any { it.name == "Pickpocketing" && it.count == 362 })
    }

    @Test fun `without a wijk, with a handful of residents or with a silent server the municipality answers`() = runBlocking {
        fun name(web: Web) = runBlocking { (DutchNeighborhoodSource(SafetyFetcher(web), Municipality).load(req(52.0907, 5.1214)) as AreaData).areaName }
        assertEquals("the municipality", name(Web { """{"response":{"docs":[]}}""" }))
        assertEquals("the municipality", name(Web { u -> if ("86165NED" in u) res("nl_wijk_people_utrecht.json").replace("20645", "75") else utrecht(u) }))
        assertEquals("the municipality", name(Web { u -> if ("47022NED" in u) null else utrecht(u) }))
    }

    private fun paris(url: String): String = res(
        when { "arrondissement-municipal" in url -> "fr_arrondissement_paris1.json"; "geo.api.gouv.fr" in url -> "fr_commune_paris.json"; "exact=75101" in url -> "fr_ssmsi_75101.json"; else -> error(url) },
    )

    @Test fun `paris answers by arrondissement`() = runBlocking {
        val d = FranceSource(SafetyFetcher(Web(::paris))).load(req(48.8606, 2.3376)) as AreaData
        assertEquals("1st arrondissement, Paris", d.areaName)
        assertEquals(15_114, d.residents)
        assertEquals("2025", d.period)
        assertEquals(469, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(317, d.counts[SafetyCategory.ROBBERY])
        assertEquals(4710, d.counts[SafetyCategory.THEFT_PERSON])
        assertEquals(493, d.counts[SafetyCategory.VEHICLE])
        val m = SafetyPageModels.of(SafetyScorer.scoreArea(d, LatLng(48.8606, 2.3376), "t", 1L))!!
        assertEquals(FigureScope.NEIGHBOURHOOD, m.scope)
        // 34 times the national figure over 15,114 residents is the Louvre's visitors, not a level: counted without a comparison.
        assertTrue(m.figures.all { it.comparison == null })
    }

    @Test fun `when the arrondissement does not answer the whole of paris does`() = runBlocking {
        val web = Web { u -> if ("arrondissement-municipal" in u) null else if ("exact=75056" in u) res("fr_ssmsi_75101.json") else res("fr_commune_paris.json") }
        val d = FranceSource(SafetyFetcher(web)).load(req(48.8606, 2.3376)) as AreaData
        assertEquals("Paris", d.areaName)
        assertEquals(AreaUnit.COMMUNE, d.unit)
    }

    @Test fun `barcelona has its ten districts and berlin its neighborhoods, ahead of the tables of whole towns`() = runBlocking {
        val (city, unit) = SafetyHoods.unitAt(LatLng(41.3809, 2.1734))!!
        assertEquals("Barcelona", city.name)
        assertEquals("Ciutat Vella", unit.name)
        assertEquals(10, city.units.size)
        val repo = SafetyRepository(SafetySources.default(SafetyFetcher(Web { null })), world = SafetyWorldSource(null), today = { today })
        val a = repo.assess(LatLng(41.3809, 2.1734))!!
        assertEquals("hood-barcelona", a.sourceId)
        assertEquals("Ciutat Vella, Barcelona", a.areaName)
        val b = repo.assess(LatLng(52.52, 13.405))!!
        assertEquals("hood-berlin", b.sourceId)
        assertEquals("Alexanderplatz, Berlin", b.areaName)
        assertEquals("Jan 2025 to Dec 2025", b.periodLabel)
    }
}
