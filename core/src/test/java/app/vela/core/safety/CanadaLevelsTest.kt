package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * sp-crimecanada-1202: a Canadian place reads the finest level the bundled tables hold (neighborhood, then the census metropolitan
 * area, then a municipal police service, then the province), and never falls to the country row while a finer table covers it.
 * Fixture cities only: Toronto, Vancouver, Montreal and Ottawa, with a prairie town for the province level.
 */
class CanadaLevelsTest {
    private val today = LocalDate.of(2026, 12, 2)

    // Offline: every street-level point source refuses, so only the bundled tables answer.
    private fun repo() = SafetyRepository(
        SafetySources.default(SafetyFetcher(FakeHttp { null })), world = SafetyWorldSource(null), today = { today },
    )

    private val areaIds = setOf("ca-cma", "ca-police", "ca-prov")

    private fun finerThanCountry(a: SafetyAssessment?, label: String) {
        assertNotNull(label, a)
        assertTrue("$label tier ${a!!.tier} source ${a.sourceId}", a.tier != SafetyTier.COUNTRY)
        assertTrue("$label source ${a.sourceId}", a.sourceId.startsWith("hood-") || a.sourceId in areaIds)
        assertNotNull(label, a.classification)
    }

    /** Five points just inside the municipal boundary but outside every neighborhood outline, five in suburbs inside the CMA outline but outside the central city. */
    private val fixtures: Map<String, List<LatLng>> = mapOf(
        "Toronto edge" to listOf(43.717 to -79.387, 43.588 to -79.510, 43.741 to -79.282, 43.813 to -79.150, 43.765 to -79.357),
        "Toronto suburbs" to listOf(43.712 to -79.992, 43.472 to -79.712, 44.012 to -79.312, 44.112 to -79.512, 43.832 to -79.592),
        "Vancouver edge" to listOf(49.290 to -123.111, 49.299 to -123.135, 49.308 to -123.144, 49.302 to -123.147, 49.293 to -123.147),
        "Vancouver suburbs" to listOf(49.242 to -123.231, 49.122 to -122.791, 49.202 to -122.431, 49.362 to -122.711, 49.562 to -122.791),
        "Montreal edge" to listOf(45.517 to -73.896, 45.493 to -73.650, 45.523 to -73.653, 45.541 to -73.569, 45.583 to -73.620),
        "Montreal suburbs" to listOf(45.558 to -74.228, 45.378 to -73.768, 45.458 to -73.228, 45.778 to -73.488, 45.758 to -73.928),
        "Ottawa edge" to listOf(45.241 to -75.916, 45.508 to -75.490, 45.361 to -75.814, 45.400 to -75.910, 45.514 to -76.108),
        "Ottawa suburbs" to listOf(45.246 to -76.423, 45.406 to -75.203, 45.646 to -75.543, 45.766 to -75.743, 45.526 to -76.003),
    ).mapValues { (_, v) -> v.map { LatLng(it.first, it.second) } }

    @Test fun `places at a big city's edge and in its suburbs never read the country figure`() = runBlocking {
        val r = repo()
        var n = 0
        for ((group, points) in fixtures) for (p in points) {
            finerThanCountry(r.assess(p), "$group ${p.lat},${p.lng}")
            n++
        }
        assertEquals(40, n)
    }

    @Test fun `the cached lookup reads the same level as the live one`() = runBlocking {
        val r = repo()
        val p = LatLng(43.472, -79.712)
        val live = r.assess(p)!!
        val cached = r.cached(p)
        assertNotNull(cached)
        assertEquals(live.sourceId, cached!!.sourceId)
    }

    @Test fun `a suburb in the Quebec half of Ottawa-Gatineau reads the metropolitan area, not the country`() = runBlocking {
        val a = repo().assess(LatLng(45.4765, -75.7013))!!
        assertEquals("ca-cma", a.sourceId)
        assertEquals("Ottawa-Gatineau", a.areaName)
    }

    @Test fun `a municipal police service outside every metropolitan area reads its own figures`() = runBlocking {
        val a = repo().assess(LatLng(49.848, -99.953))!!
        assertEquals("ca-police", a.sourceId)
        assertEquals("Brandon", a.areaName)
        val m = SafetyPageModels.of(a)!!
        assertEquals(FigureScope.POLICE, m.scope)
        assertEquals(SafetyTier.CITY, m.tier)
    }

    @Test fun `a small town with no police service table reads its province`() = runBlocking {
        val a = repo().assess(LatLng(51.55, -107.99))!!
        assertEquals("ca-prov", a.sourceId)
        assertEquals("Saskatchewan", a.areaName)
        val m = SafetyPageModels.of(a)!!
        assertEquals(FigureScope.PROVINCE, m.scope)
        assertEquals(SafetyTier.CITY, m.tier)
        assertEquals("Province", m.scope.word)
    }

    @Test fun `a territory reads its own figure`() = runBlocking {
        val a = repo().assess(LatLng(64.06, -139.43))!!
        assertEquals("ca-prov", a.sourceId)
        assertEquals("Yukon", a.areaName)
    }

    @Test fun `the bundled tables hold every province and territory and carry the 2025 year`() {
        val t = AreaTables.load("ca_prov.json")
        assertEquals(13, t.rows.size)
        assertEquals(t.rows.keys, t.rings.keys)
        assertEquals("2025", t.period)
        assertEquals("the Canadian rate", t.referenceName)
        val p = AreaTables.load("ca_police.json")
        assertTrue(p.rows.size in 100..250)
        assertEquals(p.rows.keys, p.rings.keys)
        assertTrue(AreaTables.load("ca_cma.json").rows.values.any { it.name == "Montréal" })
    }
}

/** sp-crimecanada-1202: a point at a city's edge that no outline holds and no unit surrounds reads the unit within 600 m. */
class HoodEdgeTest {
    @Test fun `an Ottawa edge point outside every outline reads a unit within 600 m`() {
        val e = SafetyHoods.index().first { it.id == "ottawa" }
        val c = SafetyHoods.city("ottawa")!!
        var resolved = 0
        var lat = e.box[0]
        while (lat <= e.box[2]) {
            var lng = e.box[1]
            while (lng <= e.box[3]) {
                val p = LatLng(lat, lng)
                if (c.unitAt(lat, lng) == null && SafetyHoods.surroundingUnit(c, p) == null) {
                    val near = SafetyHoods.nearbyUnit(c, p)
                    if (near != null) { resolved++; assertEquals(near, SafetyHoods.unitAt(p)?.second) }
                    else if (resolved > 0 && SafetyHoods.unitAt(p) != null) throw AssertionError("a point 600 m from every unit must not resolve")
                }
                lng += 0.004
            }
            lat += 0.004
        }
        assertTrue("no edge point resolved", resolved > 0)
    }
}
