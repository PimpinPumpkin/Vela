package app.vela.ui.map

import app.vela.core.safety.SafetyCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyLayerTest {
    @Test fun `view rounds outward to the cache grid`() {
        val b = SafetyLayerLogic.roundBox(51.511, -0.141, 51.519, -0.129)
        assertEquals(51.50, b[0], 1e-9); assertEquals(-0.15, b[1], 1e-9)
        assertEquals(51.55, b[2], 1e-9); assertEquals(-0.10, b[3], 1e-9)
        assertEquals(SafetyLayerLogic.cacheKey(b), SafetyLayerLogic.cacheKey(SafetyLayerLogic.roundBox(51.512, -0.140, 51.518, -0.130)))
    }

    @Test fun `chips map to their categories`() {
        assertEquals(SafetyCategory.entries.toSet(), SafetyLayerLogic.categoriesFor(SafetyChip.ALL))
        assertTrue(SafetyLayerLogic.categoriesFor(SafetyChip.VIOLENCE).containsAll(listOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.WEAPONS)))
        assertFalse(SafetyLayerLogic.categoriesFor(SafetyChip.VIOLENCE).contains(SafetyCategory.VEHICLE))
        assertEquals(setOf(SafetyCategory.THEFT_PERSON, SafetyCategory.BIKE_THEFT), SafetyLayerLogic.categoriesFor(SafetyChip.THEFT))
        assertEquals(setOf(SafetyCategory.VEHICLE), SafetyLayerLogic.categoriesFor(SafetyChip.CAR_BREAK_INS))
    }

    @Test fun `weight falls with age and clamps`() {
        assertEquals(1.0, SafetyLayerLogic.weight(20_000, 20_000), 1e-9)
        assertEquals(0.676, SafetyLayerLogic.weight(20_000 - 182, 20_000), 0.001)
        assertEquals(0.35, SafetyLayerLogic.weight(20_000 - 365, 20_000), 1e-9)
        assertEquals(0.35, SafetyLayerLogic.weight(20_000 - 900, 20_000), 1e-9)
        assertEquals(1.0, SafetyLayerLogic.weight(20_010, 20_000), 1e-9)
    }

    @Test fun `gate needs on online zoom and no navigation`() {
        assertTrue(SafetyLayerLogic.allowed(on = true, offline = false, lowData = false, zoom = 11.0, navMode = false))
        assertFalse(SafetyLayerLogic.allowed(on = false, offline = false, lowData = false, zoom = 14.0, navMode = false))
        assertFalse(SafetyLayerLogic.allowed(on = true, offline = true, lowData = false, zoom = 14.0, navMode = false))
        assertFalse(SafetyLayerLogic.allowed(on = true, offline = false, lowData = true, zoom = 14.0, navMode = false))
        assertFalse(SafetyLayerLogic.allowed(on = true, offline = false, lowData = false, zoom = 10.9, navMode = false))
        assertFalse(SafetyLayerLogic.allowed(on = true, offline = false, lowData = false, zoom = 14.0, navMode = true))
    }

    @Test fun `level fills use the calm ramp`() {
        assertEquals("#F9AB00", SafetyLayerLogic.levelFill(app.vela.core.safety.SafetyLevel.HIGHER))
        assertEquals("#D93025", SafetyLayerLogic.levelFill(app.vela.core.safety.SafetyLevel.VERY_HIGH))
    }
}
