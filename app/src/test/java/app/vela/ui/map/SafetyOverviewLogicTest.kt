package app.vela.ui.map

import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.SafetyCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-crimebr-1201: when the zoomed-out safety level draws, its tints, and when a chip is usable. */
class SafetyOverviewLogicTest {
    @Test fun `the overview draws below the close zoom whenever the layer is on and not navigating, with no network gate`() {
        assertTrue(SafetyLayerLogic.overviewAllowed(true, false, 6.3))
        assertTrue(SafetyLayerLogic.overviewAllowed(true, false, 10.9))
        assertFalse(SafetyLayerLogic.overviewAllowed(true, false, 11.0))
        assertFalse(SafetyLayerLogic.overviewAllowed(false, false, 6.3))
        assertFalse(SafetyLayerLogic.overviewAllowed(true, true, 6.3))
        // The close view's own gate is unchanged: low zoom still means no fetch.
        assertFalse(SafetyLayerLogic.allowed(true, false, 6.3, false))
    }

    @Test fun `every label has a tint and the low one is the faintest`() {
        assertEquals(SafetyPalette.HIGH, SafetyLayerLogic.overviewFill(CrimeLabel.HIGH))
        assertEquals(SafetyPalette.MODERATE, SafetyLayerLogic.overviewFill(CrimeLabel.MODERATE))
        assertEquals(SafetyPalette.LOW, SafetyLayerLogic.overviewFill(CrimeLabel.LOW))
        assertTrue(SafetyLayerLogic.overviewOpacity(CrimeLabel.LOW) < SafetyLayerLogic.overviewOpacity(CrimeLabel.MODERATE))
        assertTrue(SafetyLayerLogic.overviewOpacity(CrimeLabel.LOW) > 0.0)
    }

    @Test fun `a chip is disabled when the data on screen lacks its kinds and a chosen disabled chip draws as All`() {
        val brazil = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE)
        assertTrue(SafetyLayerLogic.chipEnabled(SafetyChip.ALL, emptySet()))
        assertTrue(SafetyLayerLogic.chipEnabled(SafetyChip.VIOLENCE, brazil))
        assertTrue(SafetyLayerLogic.chipEnabled(SafetyChip.CAR_BREAK_INS, brazil))
        assertFalse(SafetyLayerLogic.chipEnabled(SafetyChip.THEFT, brazil))
        assertEquals(SafetyChip.ALL, SafetyLayerLogic.effectiveChip(SafetyChip.THEFT, brazil))
        assertEquals(SafetyChip.VIOLENCE, SafetyLayerLogic.effectiveChip(SafetyChip.VIOLENCE, brazil))
    }

    @Test fun `a close view with only off-screen tints counts as quiet, one with a tint on screen does not`() {
        val level = app.vela.core.safety.SafetyLevel.HIGHER
        val off = SafetyCell(35.70, 139.60, 35.72, 139.62, level)
        val on = SafetyCell(35.64, 139.64, 35.66, 139.66, level)
        assertFalse(SafetyLayerLogic.anyInView(emptyList(), listOf(off), 35.62, 139.62, 35.68, 139.68))
        assertTrue(SafetyLayerLogic.anyInView(emptyList(), listOf(off, on), 35.62, 139.62, 35.68, 139.68))
        assertTrue(SafetyLayerLogic.anyInView(listOf(SafetyPoint(35.65, 139.65, SafetyCategory.THEFT_PERSON, 1.0)), emptyList(), 35.62, 139.62, 35.68, 139.68))
        assertFalse(SafetyLayerLogic.anyInView(emptyList(), emptyList(), 35.62, 139.62, 35.68, 139.68))
    }
}
