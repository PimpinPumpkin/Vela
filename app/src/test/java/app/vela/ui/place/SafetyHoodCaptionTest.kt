package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.safety.CrimeClassification
import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.Denominator
import app.vela.core.safety.SafetyAssessment
import app.vela.core.safety.SafetyTier
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The page's caption choice and the per-square-kilometer context line (invented names, no real community). */
class SafetyHoodCaptionTest {
    private fun cls(den: Denominator, tier: SafetyTier) = CrimeClassification(
        areaName = "Testfield Works, Exampleton", cityName = "Exampleton", tier = tier, monthsLabel = "past 12 months",
        label = CrimeLabel.MODERATE, categories = emptyList(), mainKinds = emptyList(), kindsLine = "", standout = null,
        denominator = den, index = 1.0, ratioToNational = null, ratioToWorld = 1.0,
    )

    private fun a(tier: SafetyTier, den: Denominator? = null) = SafetyAssessment(
        center = LatLng(0.5, 0.5), sourceId = "x", attribution = "x", periodLabel = "p", unitPhrase = "in the area",
        cityName = "Exampleton", notices = emptyList(), counts = emptyMap(), busiest = null, exposureAdjusted = false,
        truncated = false, computedAtMs = 0L, tier = tier, areaName = "Testfield Works, Exampleton",
        classification = den?.let { cls(it, tier) },
    )

    @Test fun `only the neighborhood tier takes the community caption`() {
        assertTrue(SafetyUiLogic.usesHoodDisclaimer(a(SafetyTier.NEIGHBOURHOOD)))
        for (t in listOf(SafetyTier.POINT, SafetyTier.CITY, SafetyTier.COUNTRY)) assertFalse(SafetyUiLogic.usesHoodDisclaimer(a(t)))
    }

    @Test fun `the context line shows for a unit scored per square kilometer only`() {
        assertTrue(SafetyUiLogic.perAreaContext(a(SafetyTier.NEIGHBOURHOOD, Denominator.AREA)))
        assertFalse(SafetyUiLogic.perAreaContext(a(SafetyTier.NEIGHBOURHOOD, Denominator.RESIDENTS)))
        assertFalse(SafetyUiLogic.perAreaContext(a(SafetyTier.NEIGHBOURHOOD, Denominator.DAYTIME)))
        assertFalse(SafetyUiLogic.perAreaContext(a(SafetyTier.NEIGHBOURHOOD)))
        assertFalse(SafetyUiLogic.perAreaContext(a(SafetyTier.CITY, Denominator.AREA)))
    }
}

/** A country or city figure says what it is; local tiers keep the kinds phrase. */
class SafetyFigureLineTest {
    @Test fun `country and city levels read as figures, local tiers as kinds`() {
        org.junit.Assert.assertEquals("Country-wide: Low crime", SafetyUiLogic.figureLine(SafetyTier.COUNTRY, ShownLevel.LOW))
        org.junit.Assert.assertEquals("Country-wide: High crime", SafetyUiLogic.figureLine(SafetyTier.COUNTRY, ShownLevel.HIGH))
        org.junit.Assert.assertEquals("City-wide: Moderate crime", SafetyUiLogic.figureLine(SafetyTier.CITY, ShownLevel.MODERATE))
        org.junit.Assert.assertNull(SafetyUiLogic.figureLine(SafetyTier.CITY, ShownLevel.HIGH, hasKinds = true))
        org.junit.Assert.assertEquals("Country-wide: High crime", SafetyUiLogic.figureLine(SafetyTier.COUNTRY, ShownLevel.HIGH, hasKinds = true))
        org.junit.Assert.assertNull(SafetyUiLogic.figureLine(SafetyTier.POINT, ShownLevel.LOW))
        org.junit.Assert.assertNull(SafetyUiLogic.figureLine(SafetyTier.NEIGHBOURHOOD, ShownLevel.HIGH))
        org.junit.Assert.assertNull(SafetyUiLogic.figureLine(null, ShownLevel.LOW))
        org.junit.Assert.assertNull(SafetyUiLogic.figureLine(SafetyTier.COUNTRY, null))
    }

    @Test fun `the second line of a country row has no kinds phrase`() {
        val v = SafetyView(ShownLevel.LOW, "Testland", emptyList(), "", classified = true, kinds = "few reports of any kind", tier = SafetyTier.COUNTRY)
        org.junit.Assert.assertEquals("Testland · Country-wide: Low crime", SafetyUiLogic.secondLine(v))
    }
}

/** Each kind has its own row icon; the house is break and enter only. */
class SafetyCategoryIconTest {
    @Test fun `theft has its own icon and the house means break and enter`() {
        val keys = listOf("violence", "robbery", "break_enter", "theft_person", "theft", "vehicle", "bike")
        val icons = keys.map { categoryIcon(it, null) }
        org.junit.Assert.assertEquals(keys.size, icons.toSet().size)
        org.junit.Assert.assertSame(app.vela.ui.icons.SymOutlined.Home, categoryIcon("break_enter", null))
        org.junit.Assert.assertNotSame(app.vela.ui.icons.SymOutlined.Home, categoryIcon("theft", null))
        org.junit.Assert.assertNotSame(app.vela.ui.icons.SymOutlined.Home, categoryIcon(null, null))
        org.junit.Assert.assertSame(categoryIcon("vehicle", null), categoryIcon(null, app.vela.core.safety.SafetyCategory.VEHICLE))
    }
}
