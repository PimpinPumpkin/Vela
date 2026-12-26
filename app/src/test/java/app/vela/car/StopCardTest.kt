package app.vela.car

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.nav.CardSteps
import app.vela.core.nav.NavState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The car's turn card on a trip with stops: while the next step waits for the stop before it
 *  (NavEngine's stop first), the card is the stop, as the phone's is (`CardSteps.lead`). */
class StopCardTest {
    // Davis: north on Sycamore Ln, the co-op 200 m ahead on the right, then a U-turn 300 m past it.
    private val steps = listOf(
        Maneuver(ManeuverType.DEPART, "Head north on Sycamore Ln", LatLng(38.5449, -121.7600), 400.0, 40.0, road = "Sycamore Ln"),
        Maneuver(ManeuverType.UTURN, "Make a U-turn", LatLng(38.5485, -121.7600), 900.0, 90.0),
        Maneuver(ManeuverType.ARRIVE, "Arrive", LatLng(38.5405, -121.7600), 0.0, 0.0),
    )
    private val waiting = NavState(stepIndex = 1, distanceToNextManeuver = 500.0, stopFirstM = 200.0)

    @Test fun `the card is the stop, at its distance, with the waiting step as its then`() {
        val lead = CardSteps.lead(waiting, "Davis Food Co-op")
        val (m, meters) = ManeuverMapper.shownStep(lead, waiting.stepIndex, steps, "")!!
        assertEquals(ManeuverType.ARRIVE, m.type)
        assertEquals("Davis Food Co-op", m.instruction)
        assertEquals(200.0, meters, 0.0)
        // The stop keeps its name on the card: an arrival keeps the sentence.
        assertEquals(listOf("Davis Food Co-op"), ManeuverMapper.cueTexts(m, note = "").texts)
        val (then, gap) = ManeuverMapper.thenStep(lead, waiting.stepIndex, steps)!!
        assertEquals(ManeuverType.UTURN, then.type)
        assertEquals(300.0, gap, 0.0)
        // The U-turn 300 m past the stop shows as "then" once the stop is near, by the phone's rule.
        assertTrue(ManeuverMapper.thenShown(gap, meters))
        assertFalse(ManeuverMapper.thenShown(gap, 1_200.0))
    }

    @Test fun `once the stop is reached the card is the step again`() {
        val reached = waiting.copy(distanceToNextManeuver = 300.0, stopFirstM = -1.0)
        val lead = CardSteps.lead(reached, "Davis Food Co-op")
        val (m, meters) = ManeuverMapper.shownStep(lead, reached.stepIndex, steps, "")!!
        assertEquals(ManeuverType.UTURN, m.type)
        assertEquals(300.0, meters, 0.0)
        assertEquals(ManeuverType.ARRIVE, ManeuverMapper.thenStep(lead, reached.stepIndex, steps)!!.first.type)
    }

    @Test fun `off the route the card shows no stop`() {
        val lead = CardSteps.lead(waiting.copy(offRoute = true), "Davis Food Co-op")
        assertNull(ManeuverMapper.shownStep(lead, waiting.stepIndex, steps, ""))
        assertNull(ManeuverMapper.thenStep(lead, waiting.stepIndex, steps))
    }
}
