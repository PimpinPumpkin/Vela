package app.vela.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A Transitous trips reply saved for Tokyo (Dec 2026): a JR feed's route_short_name carries trip numbers ("6214791", "6215791") on some legs. */
class LineLabelFeedTest {
    private val segs = VehicleFeedReader.parseTransitSegments(javaClass.getResource("/tokyo_trips_labels.json")!!.readText())

    @Test fun tripNumbersNeverBecomeALabel() {
        assertEquals(8, segs.size)
        for (s in segs) assertTrue("label '${s.label}' is an identifier", !app.vela.core.transit.LineLabel.isIdLike(s.label))
        assertEquals(3, segs.count { it.label.isEmpty() })
    }

    @Test fun realLineCodesStay() {
        val labels = segs.map { it.label }
        assertTrue(labels.containsAll(listOf("JB", "E")))
    }
}
