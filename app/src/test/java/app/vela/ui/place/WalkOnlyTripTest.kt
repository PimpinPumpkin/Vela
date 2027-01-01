package app.vela.ui.place

import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Walk-only detection for the Public transport header and trip detail header. */
class WalkOnlyTripTest {

    @Test fun `isWalkOnlyTrip distinguishes walk-only itineraries from transit rides`() {
        val walkOnly = TransitItinerary(
            durationText = "4 min",
            steps = listOf(TransitStep(TransitMode.WALK, durationText = "4 min")),
        )
        assertTrue(isWalkOnlyTrip(walkOnly))

        val withBus = TransitItinerary(
            durationText = "22 min",
            lines = listOf(TransitLine("102", TransitMode.BUS, "#4285f4")),
            steps = listOf(
                TransitStep(TransitMode.WALK, durationText = "5 min"),
                TransitStep(TransitMode.BUS, durationText = "7 min", line = TransitLine("102", TransitMode.BUS, "#4285f4")),
            ),
        )
        assertFalse(isWalkOnlyTrip(withBus))
    }
}
