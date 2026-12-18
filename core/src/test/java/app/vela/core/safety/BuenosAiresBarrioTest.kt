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
 * sp-crimefine2-1202: a place in the city of Buenos Aires reads its barrio row, from the BA Data delitos records of 2025 aggregated per barrio, and a place
 * outside the city falls through to the comuna level it answered at before. Fixture points are centers of the repository's 0.0025 degree cells.
 */
class BuenosAiresBarrioTest {
    private fun repo() = SafetyRepository(
        SafetySources.default(SafetyFetcher(FakeHttp { null })), world = SafetyWorldSource(null), today = { LocalDate.of(2026, 12, 2) },
    )

    private class Fx(val lat: Double, val lng: Double, val key: String, val name: String, val residents: Int, val homicides: Int)

    private val inside = listOf(
        Fx(-34.57375, -58.42125, "21", "Palermo", 247252, 3),
        Fx(-34.61625, -58.44625, "8", "Caballito", 201764, 2),
        Fx(-34.58875, -58.38875, "28", "Recoleta", 160609, 1),
        Fx(-34.63625, -58.46625, "13", "Flores", 151440, 9),
    )

    /** The comuna row's rule: plain theft ("Hurto ...") also feeds the general theft kind. */
    private fun expected(raw: Map<String, Int>): Map<SafetyCategory, Int> {
        val out = HashMap<SafetyCategory, Int>()
        for ((text, n) in raw) {
            OffenceMapper.map(text)?.category?.let { out.merge(it, n, Int::plus) }
            if (text.startsWith("Hurto")) out.merge(SafetyCategory.THEFT_PERSON, n, Int::plus)
        }
        return out
    }

    @Test fun `four places in different barrios read their own rows`() = runBlocking {
        val r = repo()
        val t = FineTables.load(FineLevels2.BUENOS_AIRES_RESOURCE)
        for (f in inside) {
            val a = r.assess(LatLng(f.lat, f.lng))
            assertNotNull(f.key, a)
            a!!
            assertEquals(f.key, "ar-ba-barrio", a.sourceId)
            assertEquals(f.name, a.areaName)
            assertEquals(SafetyTier.NEIGHBOURHOOD, a.tier)
            assertEquals("barrio level", a.tierLabel)
            assertEquals("2025", a.periodLabel)
            val u = t.units.first { it.key == f.key }
            assertEquals(f.homicides, u.counts["Homicidios dolosos"])
            assertEquals(f.residents, u.residents)
            val want = expected(u.counts)
            assertTrue(a.counts.isNotEmpty())
            for ((c, n) in a.counts) assertEquals("${f.key} $c", want[c] ?: 0, n)
            assertNotNull("${f.key} has residents, so it is read on the common scale", a.classification)
        }
    }

    @Test fun `a point just outside a simplified outline reads the nearest barrio`() = runBlocking {
        val t = FineTables.load(FineLevels2.BUENOS_AIRES_RESOURCE)
        assertNull("the point is in no outline", t.unitAt(-34.56375, -58.39625))
        val a = repo().assess(LatLng(-34.56375, -58.39625))!!
        assertEquals("ar-ba-barrio", a.sourceId)
        assertEquals("Palermo", a.areaName)
    }

    @Test fun `places outside the city fall through to the comuna level or none`() = runBlocking {
        val r = repo()
        for (p in listOf(LatLng(-34.92125, -57.95375), LatLng(-34.64125, -58.56625))) {
            assertNull(FineLevels2.buenosAires(p.lat, p.lng))
            val a = r.assess(p)
            assertTrue("${p.lat},${p.lng} source ${a?.sourceId}", a?.sourceId != "ar-ba-barrio")
        }
    }

    @Test fun `the barrio figures keep the city reference and the table shape`() {
        val d = FineLevels2.buenosAires(-34.61625, -58.44625)!!
        assertEquals("the Buenos Aires city rate", d.referenceName)
        assertEquals(AreaUnit.NEIGHBOURHOOD, d.unit)
        assertTrue(d.generalTheft)
        assertTrue(SafetyCategory.ROBBERY in d.tracked && SafetyCategory.VIOLENCE in d.tracked && SafetyCategory.VEHICLE in d.tracked)
        val t = FineTables.load(FineLevels2.BUENOS_AIRES_RESOURCE)
        assertEquals(48, t.units.size)
        assertEquals(expected(t.ref)[SafetyCategory.ROBBERY]!! * 1000.0 / t.refResidents, d.referencePer1000[SafetyCategory.ROBBERY]!!, 1e-9)
    }
}
