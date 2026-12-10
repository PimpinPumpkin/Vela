package app.vela.ui.nav

import app.vela.car.LaneImage
import app.vela.core.model.Lane
import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** More lanes than the card was drawn for: every lane shows, smaller only when the row does not fit. */
class LaneFitTest {
    private val card = 1f / 2.625f // the turn card strip's unit, 37 dp to a glyph

    @Test fun `lanes that fit keep the card's size`() {
        // A 4a-wide card, 369 dp: eight lanes are 253 dp and ten 316 dp.
        assertEquals(card, laneUnitToFit(8, card, 369f), 0.0001f)
        assertEquals(card, laneUnitToFit(10, card, 369f), 0.0001f)
    }

    @Test fun `a row wider than its strip draws every lane smaller`() {
        val unit = laneUnitToFit(14, card, 369f)
        assertTrue(unit < card)
        // The fourteen lanes and the row's ends fill the strip, no more.
        assertEquals(369f, 14 * LANE_PITCH * unit + 16f, 0.01f)
    }

    @Test fun `with no width to fit, the unit stays`() {
        assertEquals(card, laneUnitToFit(14, card, Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(card, laneUnitToFit(0, card, 100f), 0.0001f)
    }

    @Test fun `the car carries every lane, the right ones recommended`() {
        // Ten lanes, the two at the right for the right turn.
        val lanes = List(10) { i -> if (i >= 8) Lane(listOf("right"), valid = true) else Lane(listOf("straight"), valid = false) }
        val car = LaneImage.carLanes(lanes, ManeuverType.TURN_RIGHT)!!
        assertEquals(10, car.size)
        assertEquals(listOf(false, false, false, false, false, false, false, false, true, true), car.map { l -> l.directions.any { it.isRecommended } })
    }
}
