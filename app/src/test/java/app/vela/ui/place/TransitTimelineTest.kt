package app.vela.ui.place

import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.core.model.TransitStopTime
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitTimelineTest {

    private fun walk() = TransitStep(mode = TransitMode.WALK, durationText = "4 min")

    private fun ride(board: String = "Central Station", alight: String = "West End") = TransitStep(
        mode = TransitMode.TRAIN,
        line = TransitLine("S1", TransitMode.TRAIN, "#008000"),
        boardStop = TransitStopTime(name = board),
        alightStop = TransitStopTime(name = alight),
    )

    @Test
    fun `origin row shows when trip starts with a walk`() {
        assertTrue(TransitTimelinePlan.showOriginRow("Your location", listOf(walk(), ride())))
    }

    @Test
    fun `origin row hides when direct ride boards at the same named station`() {
        assertFalse(TransitTimelinePlan.showOriginRow("Central Station", listOf(ride(board = "Central Station"))))
        assertFalse(TransitTimelinePlan.showOriginRow("  central station ", listOf(ride(board = "Central Station"))))
    }

    @Test
    fun `origin row shows when direct ride boards at a different named place`() {
        assertTrue(TransitTimelinePlan.showOriginRow("123 Main St", listOf(ride(board = "Central Station"))))
    }

    @Test
    fun `origin row hides when origin name is blank`() {
        assertFalse(TransitTimelinePlan.showOriginRow("", listOf(walk(), ride())))
        assertFalse(TransitTimelinePlan.showOriginRow("   ", listOf(ride())))
    }

    @Test
    fun `adjacent rides with no walk leg get transfer connector dots`() {
        val steps = listOf(ride("A", "B"), ride("B", "C"))
        assertFalse(TransitTimelinePlan.needsTopTransferDots(steps, 0))
        assertTrue(TransitTimelinePlan.needsTopTransferDots(steps, 1))
        assertTrue(TransitTimelinePlan.needsBottomConnectorDots(steps, 0))
        assertFalse(TransitTimelinePlan.needsBottomConnectorDots(steps, 1))
    }

    @Test
    fun `walk between rides supplies its own dots so next ride needs no top transfer dots`() {
        val steps = listOf(ride("A", "B"), walk(), ride("C", "D"))
        assertFalse(TransitTimelinePlan.needsTopTransferDots(steps, 2))
        assertTrue(TransitTimelinePlan.needsBottomConnectorDots(steps, 0))
        assertFalse(TransitTimelinePlan.needsBottomConnectorDots(steps, 2))
    }
}
