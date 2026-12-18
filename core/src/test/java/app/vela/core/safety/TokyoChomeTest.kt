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
 * sp-crimefine1-1202: a place in Tokyo reads its cho-chome (block) row, from the same Metropolitan Police file the ward level sums, and a place the table
 * does not cover falls through to the level the place answered at before. Fixture points are the centers of the repository's 0.0025 degree cells.
 */
class TokyoChomeTest {
    // Offline: the ward source refuses, so only the bundled cho-chome table can answer.
    private fun repo() = SafetyRepository(
        SafetySources.default(SafetyFetcher(FakeHttp { null })), world = SafetyWorldSource(null), today = { LocalDate.of(2026, 12, 2) },
    )

    private class Fx(val lat: Double, val lng: Double, val name: String, val violence: Int, val bike: Int, val vehicle: Int)

    private val inside = listOf(
        Fx(35.68625, 139.68625, "Nishishinjuku 4-chome, Shinjuku", 14, 11, 1),
        Fx(35.64125, 139.66375, "Sangenjaya 2-chome, Setagaya", 14, 23, 1),
        Fx(35.72125, 139.79625, "Asakusa 5-chome, Taito", 7, 14, 1),
        Fx(35.77125, 139.74625, "Shinden 3-chome, Adachi", 2, 6, 3),
    )

    @Test fun `four places in different wards read their own block rows`() = runBlocking {
        val r = repo()
        for (f in inside) {
            val a = r.assess(LatLng(f.lat, f.lng))
            assertNotNull(f.name, a)
            a!!
            assertEquals(f.name, "tokyo-mpd", a.sourceId)
            assertEquals(f.name, a.areaName)
            assertEquals(SafetyTier.NEIGHBOURHOOD, a.tier)
            assertEquals("block level", a.tierLabel)
            assertEquals("2025", a.periodLabel)
            assertEquals(f.name, f.violence, a.counts[SafetyCategory.VIOLENCE])
            assertEquals(f.name, f.bike, a.counts[SafetyCategory.BIKE_THEFT])
            assertEquals(f.name, f.vehicle, a.counts[SafetyCategory.VEHICLE])
            assertNotNull("${f.name} has residents, so it is read on the common scale", a.classification)
        }
    }

    @Test fun `the figures are the baked table's, unit by unit`() {
        val t = FineTables.load(FineLevels.TOKYO_RESOURCE)
        assertEquals(5086, t.units.size)
        for (f in inside) {
            val u = t.unitAt(f.lat, f.lng)!!
            assertEquals(f.name, u.name)
            val d = FineLevels.tokyo(f.lat, f.lng)!!
            assertEquals(u.counts["VIOLENCE"], d.counts[SafetyCategory.VIOLENCE])
            assertEquals(u.counts["BIKE_THEFT"] ?: 0, d.counts[SafetyCategory.BIKE_THEFT])
            assertEquals(u.residents, d.residents)
            // A kind counted across Tokyo and absent in this block is a published zero, tracked.
            assertTrue(d.tracked.containsAll(t.ref.keys.map { SafetyCategory.valueOf(it) }))
        }
    }

    @Test fun `every block name is in Latin letters`() {
        val t = FineTables.load(FineLevels.TOKYO_RESOURCE)
        val bad = t.units.filter { u -> u.name.any { it.code > 126 } }.map { it.name }
        assertTrue("non-Latin names: ${bad.take(5)}", bad.isEmpty())
    }

    @Test fun `a point just off the shore of a simplified outline reads the nearest block`() = runBlocking {
        val p = LatLng(35.64375, 139.76125)
        assertNull("the point is in no outline", FineTables.load(FineLevels.TOKYO_RESOURCE).unitAt(p.lat, p.lng))
        val a = repo().assess(p)!!
        assertEquals("tokyo-mpd", a.sourceId)
        assertEquals("Kaigan 3-chome, Minato", a.areaName)
    }

    @Test fun `places outside the city fall through to the old level`() = runBlocking {
        val r = repo()
        for (p in listOf(LatLng(35.46625, 139.62125), LatLng(35.60625, 140.10625))) {
            assertNull(FineLevels.tokyo(p.lat, p.lng))
            val a = r.assess(p)
            assertTrue("${p.lat},${p.lng} source ${a?.sourceId}", a?.sourceId != "tokyo-mpd")
        }
    }

    @Test fun `the fine source hands a point it does not cover to the source it wraps`() = runBlocking {
        val sentinel = AreaData("stub", "Old ward row", AreaUnit.MUNICIPALITY, mapOf(SafetyCategory.VIOLENCE to 1), 100, emptyMap(), "x", "2025")
        val base = object : SafetySource {
            override val id = "tokyo-mpd"
            override val attribution = "old"
            override suspend fun load(req: SafetyRequest): SafetyData? = sentinel
        }
        val src = FineFirstSource(base, "fine", FineLevels::tokyo)
        assertEquals("tokyo-mpd", src.id)
        assertEquals("fine; old", src.attribution)
        val out = src.load(SafetyRequest(LatLng(35.46625, 139.62125), SafetyWindow(LocalDate.of(2026, 12, 2))))
        assertEquals("Old ward row", (out as AreaData).areaName)
        val inside = src.load(SafetyRequest(LatLng(35.68625, 139.68625), SafetyWindow(LocalDate.of(2026, 12, 2)))) as AreaData
        assertEquals("Nishishinjuku 4-chome, Shinjuku", inside.areaName)
    }
}
