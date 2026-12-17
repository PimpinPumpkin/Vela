package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-safetyhead2-1202: a relative comparison is worded as relative; the level word is only ever the absolute (classifier) level. */
class SafetyHeadlineWordingTest {
    private fun assessment(area: String, counts: Map<SafetyCategory, Int>, notices: List<SafetyNotice>) = SafetyAssessment(
        LatLng(1.28, 103.85), "x", "src", "", "near this spot", area, notices, counts, null, false, false, 0L, SafetyTier.POINT, area, null, emptyMap(),
        SafetyTier.POINT.label, SafetyClassifier.country("GB", "United Kingdom", 2021)!!, null,
    )

    private fun notice(cat: SafetyCategory, level: SafetyLevel, n: Int) = SafetyNotice(cat, level, n, 1.0, 3.0, 0, null, "", "", "")

    private val high = listOf(notice(SafetyCategory.VEHICLE, SafetyLevel.HIGHER, 40), notice(SafetyCategory.ROBBERY, SafetyLevel.VERY_HIGH, 9))
    private val counts = mapOf(SafetyCategory.VEHICLE to 40, SafetyCategory.ROBBERY to 9)

    @Test fun `a safe country's high-reading area is Higher than most of the city, never High crime`() {
        val m = SafetyPageModels.of(assessment("Singapore", counts, high))!!
        assertEquals(CrimeLabel.LOW, m.level)
        assertEquals("Higher than most of Singapore", m.relativeTitle)
        assertFalse(m.relativeTitle!!.contains("crime", ignoreCase = true))
    }

    @Test fun `a reference named with its own article reads Higher than the reference`() {
        val m = SafetyPageModels.of(assessment("the Norwegian national rate", counts, high))!!
        assertEquals("Higher than the Norwegian national rate", m.relativeTitle)
    }

    @Test fun `no row above the absolute level means no comparison title`() {
        val m = SafetyPageModels.of(assessment("Singapore", mapOf(SafetyCategory.VEHICLE to 4), emptyList()))!!
        assertEquals(null, m.relativeTitle)
        assertFalse(m.leveled)
        assertNotEquals(CrimeLabel.HIGH, m.level)
        assertTrue(m.kinds!!.isNotBlank())
    }
}
