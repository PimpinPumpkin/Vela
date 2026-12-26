package app.vela.ui.map

import app.vela.core.safety.SafetyCategory
import app.vela.core.safety.SafetyLevel
import app.vela.core.safety.SafetyRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil

/** Review fixes for the safety map layer: one test per phone-free point. */
class SafetyLayerFixTest {
    @Test fun `heatmap alphas are normalized`() {
        assertEquals(listOf(0.0, 0.35, 0.59, 0.75, 0.86), SafetyLayerLogic.HEAT_ALPHAS)
        SafetyLayerLogic.HEAT_ALPHAS.forEach { assertTrue("alpha $it", it in 0.0..1.0) }
    }

    @Test fun `stride keeps sampled cells within the cap`() {
        listOf(13 to 11, 1 to 100, 100 to 1, 200 to 200, 4 to 4, 6 to 6).forEach { (rows, cols) ->
            val s = SafetyLayerLogic.strideFor(rows, cols)
            val sampled = ceil(rows.toDouble() / s) * ceil(cols.toDouble() / s)
            assertTrue("rows=$rows cols=$cols stride=$s sampled=$sampled", sampled <= SafetyLayerLogic.MAX_AREA_CELLS)
        }
        assertEquals(1, SafetyLayerLogic.strideFor(4, 4))
    }

    @Test fun `a failed pass relaunches only when the box changed`() {
        val a = doubleArrayOf(51.50, -0.15, 51.55, -0.10)
        val b = doubleArrayOf(51.55, -0.10, 51.60, -0.05)
        val ka = SafetyLayerLogic.cacheKey(a)
        assertFalse(SafetyLayerLogic.shouldRefetch(a, ka))
        assertFalse(SafetyLayerLogic.shouldRefetch(null, ka))
        assertTrue(SafetyLayerLogic.shouldRefetch(b, ka))
    }

    @Test fun `box cache evicts the eldest entry`() {
        val c = SafetyLayerLogic.Lru<String, Int>(3)
        c["a"] = 1; c["b"] = 2; c["c"] = 3; c["d"] = 4
        assertFalse(c.containsKey("a"))
        assertTrue(c.containsKey("d"))
        assertEquals(3, c.size)
    }

    @Test fun `tap respects the category chip`() {
        val v = SafetyPoint(38.5449, -121.7405, SafetyCategory.VIOLENCE, 1.0)
        assertTrue(SafetyLayerLogic.tapHit(listOf(v), emptyList(), 38.5450, -121.7404, SafetyChip.ALL))
        assertTrue(SafetyLayerLogic.tapHit(listOf(v), emptyList(), 38.5450, -121.7404, SafetyChip.VIOLENCE))
        assertFalse(SafetyLayerLogic.tapHit(listOf(v), emptyList(), 38.5450, -121.7404, SafetyChip.CAR_BREAK_INS))
        assertFalse(SafetyLayerLogic.tapHit(listOf(v), emptyList(), 38.6000, -121.7404, SafetyChip.ALL))
        val cell = SafetyCell(38.54, -121.75, 38.55, -121.73, SafetyLevel.HIGH, setOf(SafetyCategory.VIOLENCE))
        assertTrue(SafetyLayerLogic.tapHit(emptyList(), listOf(cell), 38.5449, -121.7405, SafetyChip.ALL))
        assertTrue(SafetyLayerLogic.tapHit(emptyList(), listOf(cell), 38.5449, -121.7405, SafetyChip.VIOLENCE))
        assertFalse(SafetyLayerLogic.tapHit(emptyList(), listOf(cell), 38.5449, -121.7405, SafetyChip.THEFT))
        assertFalse(SafetyLayerLogic.tapHit(emptyList(), listOf(cell), 38.6000, -121.7405, SafetyChip.ALL))
    }

    @Test fun `boxes crossing the antimeridian unwrap`() {
        assertEquals(180.0, SafetyRepository.centerLng(179.9, -179.9), 1e-9)
        assertEquals(0.2, SafetyRepository.boxWidthDeg(179.9, -179.9), 1e-9)
        assertTrue(SafetyRepository.lngInBox(179.95, 179.9, -179.9))
        assertTrue(SafetyRepository.lngInBox(-179.95, 179.9, -179.9))
        assertFalse(SafetyRepository.lngInBox(0.0, 179.9, -179.9))
        assertTrue(SafetyRepository.lngInBox(-121.74, -121.75, -121.73))
        assertEquals(-0.125, SafetyRepository.centerLng(-0.15, -0.10), 1e-9)
    }

    @Test fun `tap wraps longitude at the antimeridian`() {
        val p = SafetyPoint(0.0, 179.999, SafetyCategory.VIOLENCE, 1.0)
        assertTrue(SafetyLayerLogic.tapHit(listOf(p), emptyList(), 0.0, -179.999, SafetyChip.ALL))
        assertFalse(SafetyLayerLogic.tapHit(listOf(p), emptyList(), 0.0, -179.999, SafetyChip.THEFT))
    }

    @Test fun `a view that failed holds back itself only, never the next place`() {
        // Davis has no feed; Sacramento, reached 9.6 s later, has one and was never asked.
        val davis = SafetyLayerLogic.cacheKey(SafetyLayerLogic.roundBox(38.51, -121.77, 38.58, -121.71))
        val sacramento = SafetyLayerLogic.cacheKey(SafetyLayerLogic.roundBox(38.52, -121.50, 38.60, -121.44))
        assertTrue(SafetyLayerLogic.heldAfterFailure(davis, davis, 1_000L, 10_600L))
        assertFalse(SafetyLayerLogic.heldAfterFailure(sacramento, davis, 1_000L, 10_600L))
        assertFalse(SafetyLayerLogic.heldAfterFailure(davis, davis, 1_000L, 11_000L))
    }
}
