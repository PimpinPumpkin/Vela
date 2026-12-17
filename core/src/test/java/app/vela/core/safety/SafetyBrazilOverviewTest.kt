package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** sp-crimebr-1201: the Sao Paulo state source, the bundled municipal table and the zoomed-out overview. */
class SafetyBrazilOverviewTest {
    private val sao = LatLng(-23.5505, -46.6333)
    private val campinas = LatLng(-22.9056, -47.0608)

    private class Http(val text: (String) -> String?) : SafetyHttp {
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? = text(url)?.let { SafetyReply(200, it) }
    }

    private fun req(p: LatLng) = SafetyRequest(p, SafetyWindow(LocalDate.of(2026, 11, 30)))

    @Test fun `the bundled table holds every municipality of the state`() {
        val t = SaoPauloData.table
        assertEquals(645, t.munis.size)
        assertTrue(t.year >= 2025)
        assertTrue(t.state.residents > 40_000_000)
        assertTrue(t.munis.all { it.residents > 0 && it.rings.isNotEmpty() })
    }

    @Test fun `a point resolves to its municipality outline and a neighbor state is no data`() {
        assertEquals(3550308, SaoPauloData.muniAt(sao.lat, sao.lng)?.code)
        assertEquals(3509502, SaoPauloData.muniAt(campinas.lat, campinas.lng)?.code)
        // Curitiba is inside the state's box but in Parana.
        assertNull(SaoPauloData.muniAt(-25.43, -49.27))
    }

    @Test fun `sao paulo resolves to the ssp profile and rio keeps its own`() {
        assertEquals("br-ssp", SafetyProfiles.at(sao)?.sourceId)
        assertEquals("br-isp", SafetyProfiles.at(LatLng(-22.951, -43.210))?.sourceId)
    }

    private val muniJson = """{"success":true,"data":[{"idUnidade":565,"ano":2025,"homicidio":501,"furto":250168,"roubo":98358,"furtoVeiculo":0,"rouboVeiculo":0,"frv":48571},{"idUnidade":565,"ano":2024,"homicidio":481,"furto":241369,"roubo":115172,"furtoVeiculo":0,"rouboVeiculo":0,"frv":54943}]}"""
    private val stateJson = """{"success":true,"data":[{"idUnidade":1,"ano":2025,"homicidio":2438,"furto":549973,"roubo":161310,"furtoVeiculo":0,"rouboVeiculo":0,"frv":112358}]}"""

    @Test fun `the live reply gives the newest year as municipality counts against the state rate`() = runBlocking {
        val http = Http { url ->
            when {
                url.endsWith("recuperaDadosMunicipio?idMunicipio=565") -> muniJson
                url.endsWith("OcorrenciasAnuais/RecuperaDadosArea") -> stateJson
                else -> null
            }
        }
        val d = SaoPauloSource(SafetyFetcher(http)).load(req(sao)) as AreaData
        assertEquals("Sao Paulo", d.areaName.replace("ã", "a"))
        assertEquals(AreaUnit.MUNICIPALITY, d.unit)
        assertEquals(501, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(98358, d.counts[SafetyCategory.ROBBERY])
        assertEquals(48571, d.counts[SafetyCategory.VEHICLE])
        assertNull(d.counts[SafetyCategory.THEFT_PERSON])
        assertEquals("2025", d.period)
        assertEquals(2438.0 / SaoPauloData.table.state.residents * 1000.0, d.referencePer1000.getValue(SafetyCategory.VIOLENCE), 1e-9)
    }

    @Test fun `a dead service falls back to the bundled snapshot and a place outside the state is no data`() = runBlocking {
        val down = SaoPauloSource(SafetyFetcher(Http { null }))
        val d = down.load(req(sao)) as AreaData
        assertEquals(SaoPauloData.muniAt(sao.lat, sao.lng)!!.homicides, d.counts[SafetyCategory.VIOLENCE])
        assertNull(down.load(req(LatLng(-25.43, -49.27))))
    }

    @Test fun `zoom picks the level and the close view keeps its own path`() {
        assertEquals(OverviewTier.COUNTRY, SafetyOverview.tierFor(2.0, 11.0))
        assertEquals(OverviewTier.CITY, SafetyOverview.tierFor(6.3, 11.0))
        assertEquals(OverviewTier.CITY, SafetyOverview.tierFor(10.9, 11.0))
        assertNull(SafetyOverview.tierFor(11.0, 11.0))
    }

    @Test fun `a 200 km view over the state draws municipalities, never nothing`() {
        val items = SafetyOverview.items(OverviewTier.CITY, -25.2, -50.5, -21.0, -44.5)
        assertTrue("municipalities in view: ${items.size}", items.size > 200)
        val city = items.first { it.name.startsWith("S") && it.name.endsWith("o Paulo") }
        assertTrue(city.rings.isNotEmpty())
        assertTrue(city.byCategory.containsKey(SafetyCategory.ROBBERY))
        assertTrue(items.all { it.label != CrimeLabel.NONE })
    }

    @Test fun `the world view draws a dot per country in view with the homicide based label`() {
        val items = SafetyOverview.items(OverviewTier.COUNTRY, -60.0, -120.0, 60.0, 20.0)
        val brazil = items.firstOrNull { it.name == "Brazil" }
        assertNotNull(brazil)
        assertTrue(brazil!!.dot)
        assertEquals(setOf(SafetyCategory.VIOLENCE), brazil.byCategory.keys)
        assertTrue(brazil.polygons().isEmpty())
    }

    @Test fun `chip filters keep only items that publish the kind and a bundled city has a circle`() {
        val items = SafetyOverview.items(OverviewTier.CITY, -25.2, -50.5, -21.0, -44.5)
        assertTrue(SafetyCategory.THEFT_PERSON !in SafetyOverview.categoriesIn(items))
        val any = items.first()
        assertNull(SafetyOverview.labelUnder(any, setOf(SafetyCategory.THEFT_PERSON)))
        assertEquals(any.label, SafetyOverview.labelUnder(any, null))
        val usa = SafetyOverview.items(OverviewTier.CITY, 37.0, -123.0, 38.5, -121.5)
        assertTrue(usa.isNotEmpty())
        assertEquals(25, usa.first { it.rings.isEmpty() }.polygons().first().size / 2)
    }

    @Test fun `a regional view with no bundled city falls back to the country under the center`() {
        // Central London: no bundled United Kingdom city row, so the city tier is empty.
        assertTrue(SafetyOverview.items(OverviewTier.CITY, 51.2, -0.8, 51.8, 0.6).isEmpty())
        val c = SafetyOverview.centerCountryItem(51.2, -0.8, 51.8, 0.6)
        assertNotNull(c)
        assertTrue(c!!.dot && c.label != CrimeLabel.NONE)
        // Open sea has no country, so the pill is the only answer there.
        assertNull(SafetyOverview.centerCountryItem(-10.0, -20.0, -9.0, -19.0))
    }
}
