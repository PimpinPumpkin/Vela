package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An area table's page lists every counted kind with a level and a comparison in words, never a bare count beside a leveled row. */
class AreaComparisonTest {
    private val montevideo = LatLng(-34.9011, -56.1645)
    private val darwin = LatLng(-12.4634, 130.8456)

    private fun area(name: String, ref: String, center: LatLng, general: Boolean) = AreaData(
        "t", name, AreaUnit.REGION,
        mapOf(SafetyCategory.VIOLENCE to 4_900, SafetyCategory.ROBBERY to 12_800, SafetyCategory.VEHICLE to 12_300, SafetyCategory.THEFT_PERSON to 10_300),
        1_300_000,
        mapOf(SafetyCategory.VIOLENCE to 3.5, SafetyCategory.ROBBERY to 4.4, SafetyCategory.VEHICLE to 6.4, SafetyCategory.THEFT_PERSON to 3.7),
        ref, "12 months to Sep 2026", generalTheft = general, compare = true,
    )

    @Test fun `every counted kind of a department page has a level and a comparison`() {
        val a = SafetyScorer.scoreArea(area("Montevideo", "the Uruguayan rate", montevideo, false), montevideo, "x", 1L)
        assertNotNull(a.classification)
        assertEquals("12 months to Sep 2026", a.classification!!.monthsLabel)
        val m = SafetyPageModels.of(a)!!
        assertEquals(4, m.figures.size)
        for (f in m.figures) {
            assertNotNull(f.name, f.level)
            assertNotNull(f.name, f.comparison)
            assertTrue(f.name + " " + f.comparison, f.comparison!!.contains("Uruguayan average") || f.comparison!!.contains("national average"))
        }
        assertTrue(m.footnote != null)
        assertEquals("x", m.sourceName.substringBefore(" ·"))
    }

    @Test fun `a region page compares with the table's own state and says Theft for general theft`() {
        val a = SafetyScorer.scoreArea(area("Darwin police region", "the Northern Territory rate", darwin, true), darwin, "x", 1L)
        val m = SafetyPageModels.of(a)!!
        assertTrue(m.figures.any { it.name == "Theft" })
        assertTrue(m.figures.all { it.level != null && it.comparison != null })
        assertTrue(m.figures.all { it.comparison!!.contains("Northern Territory average") })
    }

    @Test fun `a source without the flag keeps its old unclassified answer`() {
        val d = AreaData("t", "X", AreaUnit.REGION, mapOf(SafetyCategory.VIOLENCE to 10), 1_000, mapOf(SafetyCategory.VIOLENCE to 5.0), "the national rate", "2025")
        assertEquals(null, SafetyScorer.scoreArea(d, montevideo, "x", 1L).classification)
    }

    private class NoHttp : SafetyHttp {
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? = null
    }

    @Test fun `the real northern territory and uruguay tables give a leveled page`() = kotlinx.coroutines.runBlocking {
        val all = WorldAreaSources.all(SafetyFetcher(NoHttp())).associateBy { it.id }
        val req = { p: LatLng -> SafetyRequest(p, SafetyWindow(java.time.LocalDate.of(2026, 12, 1))) }
        for ((id, p) in listOf("au-nt" to darwin, "uy-department" to montevideo)) {
            val d = all.getValue(id).load(req(p)) as AreaData
            val a = SafetyScorer.scoreArea(d, p, "x", 1L)
            assertNotNull(id, a.classification)
            val m = SafetyPageModels.of(a)
            assertNotNull(id, m)
            assertTrue(id, m!!.figures.size >= 3 && m.figures.all { it.level != null && it.comparison != null })
        }
    }

    @Test fun `the comparison survives the stored copy`() {
        val a = SafetyScorer.scoreArea(area("Darwin police region", "the Northern Territory rate", darwin, true), darwin, "x", 1L)
        val back = SafetyCodec.decode(SafetyCodec.encode(a))!!
        assertNotNull(back.areaSource)
        assertEquals(null, back.classification)
        val m = SafetyPageModels.of(SafetyScorer.areaClassification(back.areaSource!!, back.center, back.attribution)?.let { back.withClassification(it) }!!)!!
        assertTrue(m.figures.all { it.level != null && it.comparison != null })
    }
}
