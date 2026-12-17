package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** sp-crimeworld-1201: Europe by NUTS region from Eurostat's crim_gen_reg (bundled outlines and snapshot, one small live refresh). */
class EurostatRegionTest {
    private val berlin = LatLng(52.52, 13.405)
    private val munich = LatLng(48.137, 11.575)
    private val madrid = LatLng(40.4168, -3.7038)
    private val rome = LatLng(41.9, 12.5)

    private fun fixture(): String =
        (javaClass.getResourceAsStream("/safety/eurostat_crim_gen_reg_berlin_de.json") ?: error("missing fixture")).readBytes().decodeToString()

    private class Http(val text: (String) -> String?) : SafetyHttp {
        val urls = ArrayList<String>()
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? {
            urls += url
            return text(url)?.let { SafetyReply(200, it) }
        }
    }

    private fun req(p: LatLng) = SafetyRequest(p, SafetyWindow(LocalDate.of(2026, 12, 1)))

    @Test fun `the bundle holds regions in over 30 countries with a national reference each`() {
        val t = EuRegionData.table
        assertTrue(t.regions.size > 1000)
        val countries = t.regions.map { it.country }.toSet()
        assertTrue(countries.toString(), countries.size >= 30)
        assertTrue("DE" in countries && "ES" in countries && "IT" in countries && "PL" in countries)
        // France, the Netherlands and Turkey keep their own sources or stay out.
        assertTrue("FR" !in countries && "NL" !in countries && "TR" !in countries)
        for (r in t.regions) assertNotNull("${r.code} ${r.year}", t.refs[r.country]?.get(r.year))
        assertTrue(t.regions.all { it.residents > 0 && it.rings.isNotEmpty() })
    }

    @Test fun `a point resolves to its district or province and the sea is no data`() {
        assertEquals("DE300", EuRegionData.regionAt(berlin.lat, berlin.lng)?.code)
        assertEquals("DE212", EuRegionData.regionAt(munich.lat, munich.lng)?.code)
        assertEquals("ES300", EuRegionData.regionAt(madrid.lat, madrid.lng)?.code)
        assertEquals("ITI43", EuRegionData.regionAt(rome.lat, rome.lng)?.code)
        assertNull(EuRegionData.regionAt(54.8, 5.0))
        // Paris is France: its own source answers, not this table.
        assertNull(EuRegionData.regionAt(48.8566, 2.3522))
    }

    @Test fun `country boxes sit behind every city source`() {
        // Berlin: Germany has its own district table now (sp-crimeeurope-1202), ahead of the region boxes; the region path stays pinned by Madrid below and Milan in SafetyRoutingTest.
        assertEquals("de-kreis", SafetyProfiles.at(berlin)?.sourceId)
        assertEquals("de-kreis", SafetyProfiles.at(berlin)?.id)
        assertEquals("eurostat-region", SafetyProfiles.at(madrid)?.sourceId)
        assertEquals("cz-prague", SafetyProfiles.at(LatLng(50.0755, 14.4378))?.id)
        assertEquals("fr-ssmsi", SafetyProfiles.at(LatLng(45.764, 4.8357))?.sourceId)
        assertTrue(SafetySources.default(SafetyFetcher(Http { null })).containsKey("eurostat-region"))
    }

    @Test fun `the live reply reads region and country cells per year`() {
        val src = EurostatRegionSource(SafetyFetcher(Http { null }))
        val years = src.liveYears(fixture(), "DE300", "DE")!!
        assertEquals(setOf(2023, 2024), years.keys)
        val (own, nat) = years.getValue(2024)
        // Violence = homicide + assault; residents = count over rate per 100,000.
        assertTrue(own.violence!! > 40_000)
        assertTrue(own.residents in 3_000_000.0..4_500_000.0)
        assertTrue(nat.residents in 80_000_000.0..90_000_000.0)
        assertNull(src.liveYears("not json", "DE300", "DE"))
    }

    @Test fun `offline the snapshot answers as region counts against the national rate`() = runBlocking {
        val http = Http { null }
        val d = EurostatRegionSource(SafetyFetcher(http)).load(req(berlin)) as AreaData
        assertEquals("Berlin", d.areaName)
        assertEquals(AreaUnit.REGION, d.unit)
        assertEquals("the German national rate", d.referenceName)
        assertEquals("2024", d.period)
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE), d.tracked)
        assertEquals(50691, d.counts[SafetyCategory.VIOLENCE])
        val ref = d.referencePer1000.getValue(SafetyCategory.VIOLENCE)
        assertEquals(626629.0 / 83_614_458 * 1000, ref, 1e-6)
        // The request names the region and its country and asks only for the years since the snapshot.
        assertTrue(http.urls.single(), http.urls.single().contains("geo=DE300&geo=DE&sinceTimePeriod=2024"))
    }

    @Test fun `a newer year in the live reply replaces the snapshot`() = runBlocking {
        val newer = fixture().replace("\"2024\"", "\"2025\"")
        val d = EurostatRegionSource(SafetyFetcher(Http { newer })).load(req(berlin)) as AreaData
        assertEquals("2025", d.period)
        assertTrue(d.counts.getValue(SafetyCategory.VIOLENCE) > 40_000)
    }

    @Test fun `a point outside every outline has no data and asks for nothing`() = runBlocking {
        val http = Http { fixture() }
        assertNull(EurostatRegionSource(SafetyFetcher(http)).load(req(LatLng(54.8, 5.0))))
        assertTrue(http.urls.isEmpty())
    }

    @Test fun `a berlin cell scores against the german rate through the common classifier`() = runBlocking {
        val d = EurostatRegionSource(SafetyFetcher(Http { null })).load(req(berlin)) as AreaData
        val a = SafetyScorer.scoreArea(d, berlin, "x", 0L)
        assertEquals(SafetyTier.NEIGHBOURHOOD, a.tier)
        // Berlin robs and fights well above the German average: at least one notice, none for an untracked kind.
        assertTrue(a.notices.isNotEmpty())
        assertTrue(a.notices.none { it.category == SafetyCategory.WEAPONS })
    }
}
