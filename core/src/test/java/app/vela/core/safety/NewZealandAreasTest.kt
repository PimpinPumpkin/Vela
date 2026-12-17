package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-crimeroute-1202: New Zealand by territorial authority (NZ Police victimisations, Stats NZ population and outlines, all bundled). */
class NewZealandAreasTest {
    private val auckland = LatLng(-36.8485, 174.7633)
    private val wellington = LatLng(-41.2866, 174.7756)
    private val christchurch = LatLng(-43.5321, 172.6362)
    private val ruralDistrict = LatLng(-45.2486, 169.3790) // Central Otago District

    private class Http : SafetyHttp {
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? = null
    }

    private fun answer(p: LatLng): SafetyAssessment =
        runBlocking { SafetyRepository(SafetySources.default(SafetyFetcher(Http())), world = SafetyWorldSource()).assess(p) } ?: error("no answer at $p")

    @Test fun `the table holds the territorial authorities with residents, four counts each and outlines`() {
        val t = AreaTables.load(NewZealandAreas.RESOURCE)
        assertTrue(t.rows.size >= 66)
        assertEquals(t.rows.size, t.rings.size)
        assertTrue(t.rows.values.all { it.residents > 0 && it.violence != null && it.robbery != null && it.vehicle != null && it.person != null })
        assertEquals(t.rows.values.sumOf { it.residents }, t.ref!!.residents)
        assertTrue(t.ref!!.residents in 4_500_000..6_000_000)
    }

    @Test fun `the profile is selected by the New Zealand outlines`() {
        for (p in listOf(auckland, wellington, christchurch, ruralDistrict)) assertEquals(p.toString(), "nz-territorial", SafetyProfiles.at(p)?.sourceId)
    }

    @Test fun `auckland wellington christchurch and a rural district answer at territorial authority level, never the country row`() {
        val names = mapOf(auckland to "Auckland", wellington to "Wellington City", christchurch to "Christchurch City", ruralDistrict to "Central Otago District")
        for ((p, name) in names) {
            val a = answer(p)
            assertEquals(p.toString(), "nz-territorial", a.sourceId)
            assertEquals(name, a.areaName)
            assertEquals("territorial authority level", a.tierLabel)
            assertNotNull(a.classification)
        }
    }

    @Test fun `a point outside every outline reads the edge rule or no data`() = runBlocking {
        // The same locator as Scotland: a point far out at sea is in no authority.
        val src = NewZealandAreas.source(SafetyFetcher(Http()))
        assertNull(src.load(SafetyRequest(LatLng(-38.0, 160.0), SafetyWindow(java.time.LocalDate.of(2026, 12, 1)))))
    }
}
