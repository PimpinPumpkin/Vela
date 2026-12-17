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
 * sp-crimefine2-1202: a place in Greater Sydney reads its suburb row, from the BOCSAR monthly suburb counts of the newest 12 months, and a place outside
 * Greater Sydney falls through to the local government area level it answered at before. Fixture points are centers of the repository's 0.0025 degree cells.
 */
class SydneySuburbTest {
    private fun repo() = SafetyRepository(
        SafetySources.default(SafetyFetcher(FakeHttp { null })), world = SafetyWorldSource(null), today = { LocalDate.of(2026, 12, 2) },
    )

    private class Fx(val lat: Double, val lng: Double, val key: String, val name: String, val residents: Int, val stealFromVehicle: Int)

    private val inside = listOf(
        Fx(-33.77375, 150.90125, "10396", "Blacktown", 50961, 139),
        Fx(-33.72625, 150.98125, "10846", "Castle Hill", 40874, 49),
        Fx(-33.85375, 151.03625, "10107", "Auburn", 39333, 127),
        Fx(-33.75625, 150.96125, "10233", "Baulkham Hills", 37415, 44),
    )

    private fun expected(raw: Map<String, Int>): Map<SafetyCategory, Int> {
        val out = HashMap<SafetyCategory, Int>()
        for ((text, n) in raw) OffenceMapper.map(text)?.category?.let { out.merge(it, n, Int::plus) }
        return out
    }

    @Test fun `four places in different suburbs read their own rows`() = runBlocking {
        val r = repo()
        val t = FineTables.load(FineLevels2.SYDNEY_RESOURCE)
        for (f in inside) {
            val a = r.assess(LatLng(f.lat, f.lng))
            assertNotNull(f.key, a)
            a!!
            assertEquals(f.key, "nsw-bocsar-suburb", a.sourceId)
            assertEquals(f.name, a.areaName)
            assertEquals(SafetyTier.NEIGHBOURHOOD, a.tier)
            assertEquals("suburb level", a.tierLabel)
            assertEquals("Jul 2025 to Jun 2026", a.periodLabel)
            val u = t.units.first { it.key == f.key }
            assertEquals(f.stealFromVehicle, u.counts["Steal from motor vehicle"])
            assertEquals(f.residents, u.residents)
            val want = expected(u.counts)
            assertTrue(a.counts.isNotEmpty())
            for ((c, n) in a.counts) assertEquals("${f.key} $c", want[c] ?: 0, n)
            assertNotNull("${f.key} has residents, so it is read on the common scale", a.classification)
        }
    }

    @Test fun `a point just outside a simplified outline reads the nearest suburb`() = runBlocking {
        val t = FineTables.load(FineLevels2.SYDNEY_RESOURCE)
        assertNull("the point is in no outline", t.unitAt(-33.94875, 151.25875))
        val a = repo().assess(LatLng(-33.94875, 151.25875))!!
        assertEquals("nsw-bocsar-suburb", a.sourceId)
        assertEquals("Maroubra", a.areaName)
    }

    @Test fun `places outside Greater Sydney fall through to the area level`() = runBlocking {
        val r = repo()
        // Newcastle and Wollongong are inside the New South Wales box and in no Sydney suburb.
        for (p in listOf(LatLng(-32.92875, 151.78125), LatLng(-34.42875, 150.89375))) {
            assertNull(FineLevels2.sydney(p.lat, p.lng))
            val a = r.assess(p)
            assertTrue("${p.lat},${p.lng} source ${a?.sourceId}", a?.sourceId != "nsw-bocsar-suburb")
        }
    }

    @Test fun `the suburb figures keep the state reference and the table shape`() {
        val d = FineLevels2.sydney(-33.77375, 150.90125)!!
        assertEquals("the New South Wales rate", d.referenceName)
        assertEquals(AreaUnit.NEIGHBOURHOOD, d.unit)
        assertTrue(SafetyCategory.ROBBERY in d.tracked && SafetyCategory.VIOLENCE in d.tracked && SafetyCategory.VEHICLE in d.tracked)
        val t = FineTables.load(FineLevels2.SYDNEY_RESOURCE)
        assertEquals(899, t.units.size)
        assertEquals(expected(t.ref)[SafetyCategory.ROBBERY]!! * 1000.0 / t.refResidents, d.referencePer1000[SafetyCategory.ROBBERY]!!, 1e-9)
        // A suburb under 200 residents is a count-only row.
        val tiny = t.units.first { it.residents < FineLevels.MIN_RESIDENTS && it.counts.isNotEmpty() }
        val c = FineLevels2.sydney((tiny.south + tiny.north) / 2, (tiny.west + tiny.east) / 2)
        if (c != null && c.areaName == tiny.name) assertNull(c.residents)
    }
}
