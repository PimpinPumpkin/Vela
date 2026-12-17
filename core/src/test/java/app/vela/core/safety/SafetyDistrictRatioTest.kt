package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** sp-safetyhead2-1202: a per-resident ratio over a district few people live in is not shown as a comparison; plus the second sweep. */
class SafetyDistrictRatioTest {
    private fun fig(count: Int, rate: Double) = PageFigure("violence", null, "Violent crime", "assaults", count, rate, null, true)

    @Test fun `residents are implied by the busiest row's count over its rate`() {
        assertEquals(68_832L, SafetyPageModels.impliedResidents(listOf(fig(373, 541.9), fig(5, 1.0))))
        assertNull(SafetyPageModels.impliedResidents(listOf(PageFigure("x", null, "x", "x", 4, null, null, true))))
    }

    @Test fun `the ratio is meaningful from the threshold up and only for whole areas`() {
        val min = SafetyPageModels.MIN_RATIO_RESIDENTS
        val m = SafetyPageModels::ratioMeaningful
        assertFalse(m(FigureScope.BOROUGH, min - 1, 9.9, "the national average"))
        assertTrue(m(FigureScope.BOROUGH, min, 9.9, "the national average"))
        assertFalse(m(FigureScope.CITY, 117_000L, 2.9, "the South Korean average"))
        assertTrue("a modest ratio stays", m(FigureScope.CITY, 69_000L, 1.4, "the national average"))
        assertTrue("a territory's own rate stays", m(FigureScope.CITY, 90_000L, 4.0, "the Northern Territory rate"))
        assertTrue(m(FigureScope.CITY, null, 9.0, "the national average"))
        assertTrue(m(FigureScope.NEIGHBOURHOOD, 3_000L, 9.0, "the Toronto average"))
        assertTrue(m(FigureScope.POINT, 10L, 9.0, "the national average"))
    }

    private class Case(val city: String, val kind: String, val lat: Double, val lng: Double)

    private val cases = listOf(
        Case("Tokyo", "business", 35.6812, 139.7671), Case("Seoul", "business", 37.5636, 126.9976),
        Case("Copenhagen", "business", 55.6761, 12.5683), Case("Copenhagen", "residential", 55.6900, 12.5400),
        Case("San Francisco", "business", 37.7946, -122.3999), Case("San Francisco", "residential", 37.7530, -122.4940),
        Case("Chicago", "business", 41.8781, -87.6298), Case("Chicago", "residential", 41.9980, -87.8150),
        Case("Paris", "business", 48.8566, 2.3522), Case("Paris", "residential", 48.8640, 2.2700),
        Case("Berlin", "business", 52.5200, 13.4050), Case("Berlin", "residential", 52.5350, 13.2000),
        Case("Mexico City", "business", 19.4326, -99.1332), Case("Mexico City", "residential", 19.3500, -99.1620),
    )

    @Test fun `sweep the missing cities and keep office districts out of ratios`() = runBlocking {
        val repo = SafetyRepository(SafetySources.default(SafetyFetcher(FakeHttp { null })), world = SafetyWorldSource(null), today = { LocalDate.of(2026, 12, 2) })
        for (c in cases) {
            val a = repo.assess(LatLng(c.lat, c.lng))
            val m = a?.let { SafetyPageModels.of(it) }
            if (a == null || m == null) { println("SWEEP2|${c.city}|${c.kind}|no answer"); continue }
            val cls = a.classification
            val oldWord = m.figures.filter { it.included }.mapNotNull { it.level }.maxByOrNull { it.ordinal }?.let { r -> if (cls != null && r.ordinal > cls.label.ordinal && m.relativeTitle == null) r else r } ?: cls?.label
            val res = SafetyPageModels.impliedResidents(m.figures)
            println("SWEEP2|${c.city}|${c.kind}|area=${m.area}|scope=${m.scope}|abs=${cls?.label}/${cls?.tier}|oldHeadline=$oldWord|newHeadline=${if (m.leveled) m.level else "none"}|title=${m.relativeTitle ?: "-"}|kinds=${m.kinds}|residents=$res|rows=" +
                m.figures.filter { it.included }.joinToString(";") { "${it.name}:${it.count}:${it.comparison ?: "-"}" })
            if (m.scope != FigureScope.COUNTRY && m.leveled && m.level == CrimeLabel.HIGH) assertEquals("${c.city} ${c.kind}", CrimeLabel.HIGH, cls?.label)
            if (res != null && res < SafetyPageModels.MIN_RATIO_RESIDENTS && m.scope in setOf(FigureScope.CITY, FigureScope.BOROUGH, FigureScope.MUNICIPALITY, FigureScope.REGION)) {
                assertNull("${c.city} ${c.kind} multiplier", m.relativeTitle)
                assertTrue("${c.city} ${c.kind} no row comparison", m.figures.all { it.comparison == null })
            }
        }
        val tokyo = SafetyPageModels.of(repo.assess(LatLng(35.6812, 139.7671))!!)!!
        assertNull(tokyo.relativeTitle)
        assertFalse(tokyo.leveled)
    }
}
