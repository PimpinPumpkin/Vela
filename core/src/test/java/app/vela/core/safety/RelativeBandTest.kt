package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** sp-safetytint-1202: the four looks of a comparison headline, cut where the wording changes. */
class RelativeBandTest {
    @Test fun `bands switch exactly where the comparison words switch`() {
        // The word is read off SafetyPageModels.comparisonText; the band must agree on both sides of every cut.
        val cuts = listOf(0.84 to RelativeBand.LOWER, 0.85 to RelativeBand.ABOUT, 1.19 to RelativeBand.ABOUT, 1.2 to RelativeBand.HIGHER,
            1.69 to RelativeBand.HIGHER, 2.49 to RelativeBand.HIGHER, 2.5 to RelativeBand.MUCH_HIGHER, 11.0 to RelativeBand.MUCH_HIGHER)
        for ((r, b) in cuts) assertEquals("ratio $r", b, RelativeBand.of(r))
        assertEquals("Below the US average", SafetyPageModels.comparisonText(0.84, "the US average"))
        assertEquals("About the US average", SafetyPageModels.comparisonText(0.85, "the US average"))
        assertEquals("About the US average", SafetyPageModels.comparisonText(1.19, "the US average"))
        assertEquals("Above the US average", SafetyPageModels.comparisonText(1.2, "the US average"))
        assertEquals("Twice the US average", SafetyPageModels.comparisonText(2.49, "the US average"))
        assertEquals("3 times the US average", SafetyPageModels.comparisonText(2.5, "the US average"))
    }

    @Test fun `a unit ratio under the cap shows N times in the top band, at the cap it is counts only`() {
        val cap = SafetyPageModels.UNIT_RATIO_CAP
        assertEquals(10.0, cap, 0.0)
        assertEquals(true, SafetyPageModels.ratioMeaningful(FigureScope.NEIGHBOURHOOD, 3_000L, 9.9, "the Sydney average"))
        assertEquals("10 times the Sydney average", SafetyPageModels.comparisonText(9.9, "the Sydney average"))
        assertEquals(RelativeBand.MUCH_HIGHER, RelativeBand.of(9.9))
        assertEquals(false, SafetyPageModels.ratioMeaningful(FigureScope.NEIGHBOURHOOD, 3_000L, 10.0, "the Sydney average"))
        assertEquals(false, SafetyPageModels.ratioMeaningful(FigureScope.NEIGHBOURHOOD, null, 30.0, "the New South Wales average"))
        // City, region and country scopes keep their own rules.
        assertEquals(true, SafetyPageModels.ratioMeaningful(FigureScope.CITY, 2_000_000L, 30.0, "the national average"))
        assertEquals(true, SafetyPageModels.ratioMeaningful(FigureScope.POINT, null, 30.0, "the national average"))
    }

    private fun model(relativeTitle: String?, ratio: Double?) = SafetyPageModel(
        level = CrimeLabel.LOW, area = "Toronto", tier = SafetyTier.CITY, scope = FigureScope.CITY, heading = null, figures = emptyList(), elevated = emptyList(),
        kinds = null, periodText = "", sourceName = "", sourcePeriod = "", caption = null, basis = null, relativeTitle = relativeTitle, relativeRatio = ratio,
    )

    @Test fun `the model band follows its ratio and falls back to higher for a ratio-less title`() {
        assertEquals(RelativeBand.MUCH_HIGHER, model("3 times the city average", 3.2).relativeBand)
        assertEquals(RelativeBand.HIGHER, model("Twice the city average", 2.0).relativeBand)
        assertEquals(RelativeBand.ABOUT, model("About the city average", 1.0).relativeBand)
        assertEquals(RelativeBand.HIGHER, model("Higher than most of Toronto", null).relativeBand)
        assertNull(model(null, 3.2).relativeBand)
    }

    @Test fun `a circle's ratio-less comparison title reads as higher`() {
        val a = SafetyAssessment(
            LatLng(1.28, 103.85), "x", "src", "", "near this spot", "Singapore",
            listOf(SafetyNotice(SafetyCategory.VEHICLE, SafetyLevel.HIGHER, 40, 1.0, 3.0, 0, null, "", "", ""), SafetyNotice(SafetyCategory.ROBBERY, SafetyLevel.VERY_HIGH, 9, 1.0, 3.0, 0, null, "", "", "")),
            mapOf(SafetyCategory.VEHICLE to 40, SafetyCategory.ROBBERY to 9), null, false, false, 0L, SafetyTier.POINT, "Singapore", null, emptyMap(),
            SafetyTier.POINT.label, SafetyClassifier.country("GB", "United Kingdom", 2021)!!, null,
        )
        val m = SafetyPageModels.of(a)!!
        assertEquals("Higher than most of Singapore", m.relativeTitle)
        assertNull(m.relativeRatio)
        assertEquals(RelativeBand.HIGHER, m.relativeBand)
    }
}
