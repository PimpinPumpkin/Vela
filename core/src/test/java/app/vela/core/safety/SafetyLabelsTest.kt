package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-theftlbl-1204: no text a person reads carries the police wording for pickpocketing, whichever path produced it. */
class SafetyLabelsTest {
    private val banned = listOf("from the person", "from person", "from a person")

    private fun assertClean(where: String, text: String?) {
        val t = text ?: return
        banned.forEach { assertTrue("$where shows \"$t\"", !t.contains(it, ignoreCase = true)) }
    }

    private fun assessment(cls: CrimeClassification?, counts: Map<SafetyCategory, Int> = emptyMap(), general: Boolean = false) = SafetyAssessment(
        LatLng(40.7, -74.0), "x", "src", "", "near this spot", "Somewhere", emptyList(), counts, null, false, false, 0L, SafetyTier.NEIGHBOURHOOD,
        "Somewhere", null, emptyMap(), SafetyTier.NEIGHBOURHOOD.label, cls, null, general,
    )

    @Test fun `every category and every classifier kind reads without the police wording`() {
        SafetyCategory.entries.forEach {
            assertClean("noun ${it.key}", it.noun)
            assertClean("headline ${it.key}", it.headline)
        }
        val kinds = SafetyClassifier.KINDS + SafetyClassifier.GENERAL_THEFT + SafetyClassifier.ALL_OFFENSES
        kinds.forEach {
            assertClean("title ${it.key}", SafetyLabels.kindTitle(it.key, it.name))
            assertClean("plural ${it.key}", it.plural)
        }
        assertEquals("Pickpocketing", SafetyLabels.kindTitle("theft_person", "Theft from the person"))
        assertEquals("Theft", SafetyLabels.kindTitle("theft", "Theft"))
    }

    @Test fun `the classified page rows and kinds line never show the source's own name`() {
        val figures = (SafetyClassifier.KINDS + SafetyClassifier.GENERAL_THEFT).map {
            CrimeCategoryFigure(it.key, it.name, it.plural, it.severity, 900, null, CrimeLabel.HIGH, true, 0.2, 1.0, 3.0)
        }
        val cls = CrimeClassification("Testville", "Testville", SafetyTier.NEIGHBOURHOOD, "2025", CrimeLabel.HIGH, figures, figures, "", null, Denominator.RESIDENTS, 1.0, null, 1.0, "agency", "the Testville average")
        val m = SafetyPageModels.of(assessment(cls))!!
        m.figures.forEach { f ->
            listOf(f.name, f.noun, f.line, f.comparison, f.detail).forEach { assertClean("row ${f.key}", it) }
        }
        assertClean("kinds", m.kinds)
        assertEquals("Pickpocketing", m.figures.first { it.key == "theft_person" }.name)
        assertEquals("Theft", m.figures.first { it.key == "theft" }.name)
    }

    @Test fun `the per source counts path and the general theft path read clean`() {
        val counts = SafetyCategory.entries.associateWith { 100 }
        listOf(false, true).forEach { general ->
            SafetyPageModels.assessFigures(assessment(null, counts, general)).forEach { f ->
                listOf(f.name, f.noun, f.line, f.comparison, f.detail).forEach { assertClean("count row ${f.key}", it) }
            }
        }
    }
}
