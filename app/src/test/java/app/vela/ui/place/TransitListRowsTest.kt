package app.vela.ui.place

import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.core.model.TransitStopTime
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** The transit list's rows, on made-up trips out of Davis. */
class TransitListRowsTest {
    private fun sec(h: Int, m: Int) = LocalDateTime.of(2026, 12, 22, h, m).atZone(ZoneId.systemDefault()).toEpochSecond()

    private fun walk() = TransitStep(TransitMode.WALK, durationText = "6 min")
    private fun ride(line: String, stop: String, at: String) =
        TransitStep(TransitMode.BUS, line = TransitLine(line, TransitMode.BUS), boardStop = TransitStopTime(stop, timeText = at), alightStop = TransitStopTime("x"))

    private fun train(second: String?, h: Int, m: Int, at: String, dur: String) = TransitItinerary(sec(h, m), sec(h, m) + 2700, durationText = dur, steps = buildList {
        add(walk()); add(ride("CC", "Davis", at))
        if (second != null) add(ride(second, "Station", "6:20 PM"))
        add(walk())
    })
    private fun bus(h: Int, m: Int, at: String) =
        TransitItinerary(sec(h, m), sec(h, m) + 4080, durationText = "1 hr 8 min", steps = listOf(walk(), ride("42B", "5th at G", at), walk()))

    private val best = train("38", 17, 52, "5:57 PM", "45 min")
    private val trips = listOf(best, bus(17, 42, "5:47 PM"), train("Green", 17, 52, "5:57 PM", "50 min"), bus(18, 12, "6:17 PM"), train("Gold", 17, 56, "6:02 PM", "50 min"))

    @Test fun `the list has a row for a later run of the same chain, and the first line's other departures under it`() {
        assertEquals(trips, transitRows(trips + trips[0]))
        val late = bus(17, 42, "5:52 PM").let { t ->
            t.copy(steps = t.steps.map { s ->
                if (s.line == null) s else s.copy(boardStop = s.boardStop!!.copy(scheduledText = "5:47 PM"), alightStop = s.alightStop!!.copy(timeText = "6:55 PM", scheduledText = "6:44 PM"))
            })
        }
        assertEquals(Triple(sec(17, 47), sec(19, 1), "1 hr 14 min"), withLiveTimes(late).let { Triple(it.departureEpochSec, it.arrivalEpochSec, it.durationText) })
        assertEquals(sec(17, 47), boardPlanned(late))
        assertEquals(sec(17, 57), boardEpoch(best))
        assertEquals(listOf(sec(18, 2)), alsoFrom(trips, best).map { boardEpoch(it) })
        assertEquals(listOf(sec(18, 17)), alsoFrom(trips, trips[1]).map { boardEpoch(it) })
    }
}
