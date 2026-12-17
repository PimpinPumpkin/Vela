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
 * sp-crimefine1-1202: a place in the city of Rio de Janeiro reads its police precinct (CISP) row, from the ISP file the capital total is summed from, and a
 * place outside the capital falls through to the level it answered at before. Fixture points are the centers of the repository's 0.0025 degree cells.
 */
class RioPrecinctTest {
    private fun repo() = SafetyRepository(
        SafetySources.default(SafetyFetcher(FakeHttp { null })), world = SafetyWorldSource(null), today = { LocalDate.of(2026, 12, 2) },
    )

    private class Fx(val lat: Double, val lng: Double, val key: String, val prefix: String, val homicides: Int, val residents: Int)

    private val inside = listOf(
        Fx(-22.87625, -43.55125, "35", "CISP 35 (Campo Grande", 45, 587400),
        Fx(-22.94875, -43.42625, "32", "CISP 32 (Anil", 122, 399893),
        Fx(-22.87875, -43.25125, "21", "CISP 21 (Benfica", 30, 288505),
        Fx(-22.91375, -43.73875, "36", "CISP 36 (Paciencia", 71, 338037),
    )

    /** The category sums the capital-wide row would read from the same raw columns. */
    private fun expected(raw: Map<String, Int>): Map<SafetyCategory, Int> {
        val out = HashMap<SafetyCategory, Int>()
        for ((col, n) in raw) OffenceMapper.map(RioSource.COLUMNS[col] ?: continue)?.category?.let { out.merge(it, n, Int::plus) }
        return out
    }

    @Test fun `four places in different precincts read their own rows`() = runBlocking {
        val r = repo()
        val t = FineTables.load(FineLevels.RIO_RESOURCE)
        for (f in inside) {
            val a = r.assess(LatLng(f.lat, f.lng))
            assertNotNull(f.key, a)
            a!!
            assertEquals(f.key, "br-isp", a.sourceId)
            assertTrue(a.areaName, a.areaName.startsWith(f.prefix))
            assertEquals(SafetyTier.NEIGHBOURHOOD, a.tier)
            assertEquals("police precinct level", a.tierLabel)
            assertEquals("in the police precinct", a.unitPhrase)
            assertEquals("Nov 2025 to Oct 2026", a.periodLabel)
            val u = t.units.first { it.key == f.key }
            assertEquals(f.homicides, u.counts["hom_doloso"])
            assertEquals(f.residents, u.residents)
            val want = expected(u.counts)
            for ((c, n) in a.counts) assertEquals("${f.key} $c", want[c] ?: 0, n)
            assertTrue(a.counts.isNotEmpty())
            assertNotNull("${f.key} has residents, so it is read on the common scale", a.classification)
        }
    }

    @Test fun `every precinct name is plain Latin letters`() {
        val t = FineTables.load(FineLevels.RIO_RESOURCE)
        val bad = t.units.filter { u -> u.name.any { it.code > 126 } }.map { it.name }
        assertTrue("non-Latin names: ${bad.take(5)}", bad.isEmpty())
    }

    @Test fun `a point on the beach side of a simplified outline reads the nearest precinct`() = runBlocking {
        val p = LatLng(-22.98125, -43.18875)
        assertNull("the point is in no outline", FineTables.load(FineLevels.RIO_RESOURCE).unitAt(p.lat, p.lng))
        val a = repo().assess(p)!!
        assertEquals("br-isp", a.sourceId)
        assertEquals("CISP 13 (Copacabana)", a.areaName)
    }

    @Test fun `places outside the capital fall through to the old level`() = runBlocking {
        val r = repo()
        // Niteroi and Nova Iguacu are inside the Rio profile box and in no capital precinct.
        for (p in listOf(LatLng(-22.88375, -43.10375), LatLng(-22.75875, -43.45125))) {
            assertNull(FineLevels.rio(p.lat, p.lng))
            val a = r.assess(p)
            assertTrue("${p.lat},${p.lng} source ${a?.sourceId}", a?.sourceId != "br-isp")
        }
    }

    @Test fun `the precinct figures keep the capital row's categories and the state reference`() {
        val d = FineLevels.rio(-22.94875, -43.42625)!!
        assertEquals("the Rio de Janeiro state rate", d.referenceName)
        assertEquals(AreaUnit.PRECINCT, d.unit)
        assertTrue(SafetyCategory.ROBBERY in d.tracked && SafetyCategory.VIOLENCE in d.tracked)
        val t = FineTables.load(FineLevels.RIO_RESOURCE, RioSource.STATE_POP.toLong())
        assertEquals(41, t.units.size)
        val stateRobbery = expected(t.ref)[SafetyCategory.ROBBERY]!!
        assertEquals(stateRobbery * 1000.0 / RioSource.STATE_POP, d.referencePer1000[SafetyCategory.ROBBERY]!!, 1e-9)
    }
}
