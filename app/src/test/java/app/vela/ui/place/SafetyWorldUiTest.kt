package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.safety.SafetyAssessment
import app.vela.core.safety.SafetyCategory
import app.vela.core.safety.SafetyLevel
import app.vela.core.safety.SafetyNotice
import app.vela.core.safety.SafetyTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SafetyWorldUiTest {
    private fun assessment(tier: SafetyTier, ratio: Double?, name: String = "Seattle", year: Int? = 2025) = SafetyAssessment(
        center = LatLng(47.6, -122.3), sourceId = "world", attribution = "Seattle Police", periodLabel = year?.toString() ?: "",
        unitPhrase = "in $name", cityName = name,
        notices = if (ratio == null) emptyList() else listOf(SafetyNotice(SafetyCategory.VIOLENCE, SafetyLevel.HIGH, 100, 2.0, ratio, 0, null, "in $name", "Violent crime", "text")),
        counts = mapOf(SafetyCategory.VIOLENCE to 100), busiest = null, exposureAdjusted = false,
        truncated = false, computedAtMs = 0L, tier = tier, areaName = name, dataYear = year,
    )

    @Test fun `every tier with a notice gets a label by the same thresholds and none without data`() {
        assertEquals(ShownLevel.HIGH, SafetyUiLogic.shownLevel(assessment(SafetyTier.COUNTRY, 4.0)))
        assertEquals(ShownLevel.MODERATE, SafetyUiLogic.shownLevel(assessment(SafetyTier.CITY, 2.0)))
        assertEquals(ShownLevel.HIGH, SafetyUiLogic.shownLevel(assessment(SafetyTier.POINT, 2.5)))
        assertNull(SafetyUiLogic.shownLevel(assessment(SafetyTier.COUNTRY, null)))
    }

    @Test fun `period phrase and area follow the tier`() {
        assertEquals("in 2025", SafetyUiLogic.view(assessment(SafetyTier.COUNTRY, 4.0, "Thailand"))!!.periodPhrase)
        assertEquals("Thailand", SafetyUiLogic.view(assessment(SafetyTier.COUNTRY, 4.0, "Thailand"))!!.area)
        assertEquals("", SafetyUiLogic.view(assessment(SafetyTier.CITY, 4.0, year = null))!!.periodPhrase)
        assertEquals("in the past 12 months", SafetyUiLogic.view(assessment(SafetyTier.NEIGHBOURHOOD, 4.0))!!.periodPhrase)
    }
}
