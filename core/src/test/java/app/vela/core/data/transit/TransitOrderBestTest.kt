package app.vela.core.data.transit

import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import org.junit.Assert.assertEquals
import org.junit.Test

/** The order of the transit list under "Best route", on the rows of two lists Google Maps showed on 2026-12-22. */
class TransitOrderBestTest {
    /** "CC,38 17:52-18:36 6+7": lines, clocks, minutes of each walk. */
    private fun trip(s: String): TransitItinerary {
        val (lines, clock, walks) = s.split(' ')
        val (dep, arr) = clock.split('-').map { it.substringBefore(':').toLong() * 3600 + it.substringAfter(':').toLong() * 60 }
        return TransitItinerary(
            departureEpochSec = dep, arrivalEpochSec = arr, durationText = s,
            steps = walks.split('+').map { TransitStep(TransitMode.WALK, durationText = "$it min") } + lines.split(',').map { TransitStep(TransitMode.BUS, line = TransitLine(it, TransitMode.BUS)) },
        )
    }

    private fun check(rows: List<String>, from: Long, arriveBy: Boolean = false) =
        assertEquals(rows, TransitOrder.best(rows.map(::trip).sortedBy { it.departureEpochSec!! * 7 % 13 }, from, arriveBy).map { it.durationText })

    @Test fun `Google's own lists keep their order`() {
        check(listOf("CC,38 17:52-18:36 6+7", "42B 17:42-18:42 6+6", "CC,Green 17:52-18:41 6+7+5", "CC,42B 17:52-18:42 6+7+6", "CC,Gold 17:56-18:45 6+5+5", "CC,88 17:56-18:44 6+7+8"), 17 * 3600L + 39 * 60)
        check(listOf("Circle 21:15-21:41 4+10", "Thameslink 21:15-21:49 7+21", "Northern 21:15-21:51 4+23", "17 21:25-22:04 4+14"), 21 * 3600L + 14 * 60)
    }

    @Test fun `the list that led with 1 hr 8 leads with the 39 minute trip, and a bus that has left stands last`() {
        val reply = listOf("42B 17:42-18:50 6+6", "CC,38 17:56-18:35 6+5", "42B 18:12-19:20 6+6", "CC,88 17:56-18:44 6+6+5", "CC,Gold 17:56-18:46 6+5+5", "42A,42A 17:31-19:21 7+6").map(::trip)
        val out = TransitOrder.best(reply, 17 * 3600L + 41 * 60)
        assertEquals("CC,38 17:56-18:35 6+5", out.first().durationText)
        assertEquals("42A,42A 17:31-19:21 7+6", out.last().durationText)
    }

    @Test fun `arrive by leads with the latest departure, and a trip without times changes nothing`() {
        check(listOf("A 10:30-11:00 5", "B 10:00-10:40 5"), 0L, arriveBy = true)
        val odd = listOf(TransitItinerary(durationText = "x"), trip("A 10:30-11:00 5"))
        assertEquals(odd, TransitOrder.best(odd, 0L))
    }
}
