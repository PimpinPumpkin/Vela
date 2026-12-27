package app.vela.core.data.transit

import app.vela.core.model.LatLng
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.core.model.TransitStopTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Made-up trips out of Davis: line, board clock, the trip's ends in minutes from a fixed midnight. */
class TransitMergeTest {
    private val stop = LatLng(38.5436, -121.7377)
    private fun trip(line: String?, clock: String, from: Long, to: Long, scheduled: String? = null, at: LatLng = stop) = TransitItinerary(
        departureEpochSec = from * 60, arrivalEpochSec = to * 60, durationText = "$line $clock",
        steps = if (line == null) listOf(TransitStep(TransitMode.WALK, durationText = "20 min")) else listOf(
            TransitStep(
                TransitMode.BUS, line = TransitLine(line, TransitMode.BUS),
                boardStop = TransitStopTime("Stop", timeText = clock, scheduledText = scheduled, location = at),
            ),
        ),
    )

    @Test fun `the same run is one trip, by its timetable time`() {
        val google = trip("42B", "5:49 PM", 1060, 1120, scheduled = "5:42 PM")
        assertTrue(TransitMerge.same(google, trip("42B", "17:43", 1058, 1122)))
        assertFalse(TransitMerge.same(google, trip("42B", "6:12 PM", 1088, 1150)))
    }

    @Test fun `another name is the same run only in the same minute at the same stop`() {
        val google = trip("Capitol Corridor", "5:56 PM", 1070, 1115)
        assertTrue(TransitMerge.same(google, trip("CC", "5:56 PM", 1072, 1114)))
        assertFalse(TransitMerge.same(google, trip("CC", "5:57 PM", 1072, 1114)))
        assertFalse(TransitMerge.same(google, trip("CC", "5:56 PM", 1072, 1114, at = LatLng(38.56, -121.7377))))
    }

    @Test fun `further trips are rides Google does not have and that are not far worse`() {
        val google = listOf(trip("42B", "5:42 PM", 1060, 1120))
        val new = trip("43", "6:00 PM", 1075, 1135)
        val planner = listOf(trip("42B", "5:42 PM", 1061, 1119), new, trip("9", "7:00 PM", 1140, 1400), trip(null, "", 1060, 1090))
        val out = TransitMerge.further(google, planner)
        assertEquals(listOf(new.durationText), out.map { it.durationText })
        assertTrue(out.all { it.fromPlanner })
        assertTrue(TransitMerge.further(planner, planner).isEmpty())
    }
}
