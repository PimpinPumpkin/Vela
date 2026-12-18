package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * sp-crimefine2-1202: a place in the city of Sao Paulo reads its police district (DP) row, counted from the SSP-SP occurrence records by district of
 * jurisdiction, and a place outside the city falls through to the municipal level it answered at before. Fixture points are centers of the repository's 0.0025 degree cells.
 */
class SaoPauloDistrictTest {
    private fun repo() = SafetyRepository(
        SafetySources.default(SafetyFetcher(FakeHttp { null })), world = SafetyWorldSource(null), today = { LocalDate.of(2026, 12, 2) },
    )

    private class Fx(val lat: Double, val lng: Double, val key: String, val name: String, val residents: Int, val homicides: Int)

    private val inside = listOf(
        Fx(-23.67375, -46.79625, "47", "Police district 47 (Capao Redondo)", 327556, 24),
        Fx(-23.42625, -46.72875, "46", "Police district 46 (Perus)", 275991, 10),
        Fx(-23.63875, -46.73875, "37", "Police district 37 (Campo Limpo)", 266544, 12),
        Fx(-23.66375, -46.73625, "92", "Police district 92 (P. Sto Antonio)", 261778, 10),
    )

    private fun expected(raw: Map<String, Int>): Map<SafetyCategory, Int> {
        val out = HashMap<SafetyCategory, Int>()
        for ((text, n) in raw) OffenceMapper.map(text)?.category?.let { out.merge(it, n, Int::plus) }
        return out
    }

    @Test fun `four places in different districts read their own rows`() = runBlocking {
        val r = repo()
        val t = FineTables.load(FineLevels2.SAO_PAULO_RESOURCE)
        for (f in inside) {
            val a = r.assess(LatLng(f.lat, f.lng))
            assertNotNull(f.key, a)
            a!!
            assertEquals(f.key, "br-ssp-dp", a.sourceId)
            assertEquals(f.name, a.areaName)
            assertEquals(SafetyTier.NEIGHBOURHOOD, a.tier)
            assertEquals("police district level", a.tierLabel)
            assertEquals("Nov 2025 to Oct 2026", a.periodLabel)
            val u = t.units.first { it.key == f.key }
            assertEquals(f.homicides, u.counts["HOMICÍDIO DOLOSO"])
            assertEquals(f.residents, u.residents)
            val want = expected(u.counts)
            assertTrue(a.counts.isNotEmpty())
            for ((c, n) in a.counts) assertEquals("${f.key} $c", want[c] ?: 0, n)
            assertNotNull("${f.key} has residents, so it is read on the common scale", a.classification)
        }
    }

    @Test fun `a point just outside a simplified outline reads the nearest district`() = runBlocking {
        val t = FineTables.load(FineLevels2.SAO_PAULO_RESOURCE)
        assertNull("the point is in no outline", t.unitAt(-23.70625, -46.79625))
        val a = repo().assess(LatLng(-23.70625, -46.79625))!!
        assertEquals("br-ssp-dp", a.sourceId)
        assertEquals("Police district 100 (Jardim Herculano)", a.areaName)
    }

    @Test fun `places outside the city fall through to the municipal level`() = runBlocking {
        val r = repo()
        // Guarulhos and Campinas are inside the Sao Paulo state box and in no district of the capital.
        for (p in listOf(LatLng(-23.45375, -46.53375), LatLng(-22.90625, -47.06125))) {
            assertNull(FineLevels2.saoPaulo(p.lat, p.lng))
            val a = r.assess(p)
            assertTrue("${p.lat},${p.lng} source ${a?.sourceId}", a?.sourceId != "br-ssp-dp")
        }
    }

    @Test fun `the district figures keep the state reference and the table shape`() {
        val d = FineLevels2.saoPaulo(-23.67375, -46.79625)!!
        assertEquals("the Sao Paulo state rate", d.referenceName)
        assertEquals(AreaUnit.PRECINCT, d.unit)
        assertTrue(SafetyCategory.ROBBERY in d.tracked && SafetyCategory.VIOLENCE in d.tracked && SafetyCategory.VEHICLE in d.tracked)
        val t = FineTables.load(FineLevels2.SAO_PAULO_RESOURCE)
        assertEquals(93, t.units.size)
        assertEquals(44_411_238L, t.refResidents)
        assertEquals(expected(t.ref)[SafetyCategory.ROBBERY]!! * 1000.0 / 44_411_238L, d.referencePer1000[SafetyCategory.ROBBERY]!!, 1e-9)
        assertTrue(t.units.all { it.residents > 0 && it.name.all { ch -> ch.code < 592 } })
    }
}
