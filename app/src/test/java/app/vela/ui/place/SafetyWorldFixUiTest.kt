package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.safety.SafetyAssessment
import app.vela.core.safety.SafetyCategory
import app.vela.core.safety.SafetyLevel
import app.vela.core.safety.SafetyNotice
import app.vela.core.safety.SafetyTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyWorldFixUiTest {
    private fun ratesOnlyAssessment(): SafetyAssessment {
        val notice = SafetyNotice(SafetyCategory.VIOLENCE, SafetyLevel.HIGH, 0, 2.0, 4.0, 0, null, "in Thailand", "Violent crime is high in Thailand", "Violent crime is high in Thailand: 4 per 100,000 people in Thailand, 4x the world median.")
        return SafetyAssessment(
            center = LatLng(13.75, 100.5), sourceId = "world-country", attribution = "UNODC",
            periodLabel = "2011", unitPhrase = "in Thailand", cityName = "Thailand",
            notices = listOf(notice), counts = emptyMap(), busiest = null, exposureAdjusted = false,
            truncated = false, computedAtMs = 0L, tier = SafetyTier.COUNTRY, areaName = "Thailand", dataYear = 2011,
            ratesPer100k = mapOf(SafetyCategory.VIOLENCE to 4.79),
        )
    }

    @Test fun `rates-only category is visible for the safety page`() {
        val a = ratesOnlyAssessment()
        assertTrue(SafetyUiLogic.visibleCategories(a).contains(SafetyCategory.VIOLENCE))
        assertFalse(SafetyUiLogic.visibleCategories(a).contains(SafetyCategory.ROBBERY))
        assertEquals(SafetyLevel.HIGH, SafetyUiLogic.levelOf(a, SafetyCategory.VIOLENCE))
    }

    @Test fun `area disclaimer is used for city and country only`() {
        fun tiered(tier: SafetyTier) = SafetyAssessment(
            center = LatLng(13.75, 100.5), sourceId = "x", attribution = "x",
            periodLabel = "2011", unitPhrase = "in Thailand", cityName = "Thailand",
            notices = emptyList(), counts = mapOf(SafetyCategory.VIOLENCE to 10), busiest = null, exposureAdjusted = false,
            truncated = false, computedAtMs = 0L, tier = tier, areaName = "Thailand", dataYear = 2011,
        )
        assertTrue(SafetyUiLogic.usesAreaDisclaimer(tiered(SafetyTier.COUNTRY)))
        assertTrue(SafetyUiLogic.usesAreaDisclaimer(tiered(SafetyTier.CITY)))
        assertFalse(SafetyUiLogic.usesAreaDisclaimer(tiered(SafetyTier.POINT)))
        assertFalse(SafetyUiLogic.usesAreaDisclaimer(tiered(SafetyTier.NEIGHBOURHOOD)))
    }
}
