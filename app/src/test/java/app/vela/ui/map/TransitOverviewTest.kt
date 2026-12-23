package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.core.model.TransitStopTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The transit list on the map (SPEC 8). The trips are shaped like Davis to Sacramento, the positions are made up. */
class TransitOverviewTest {
    private val door = LatLng(38.0, -121.0)
    private val end = LatLng(38.0, -120.8)

    private fun walk(a: LatLng, b: LatLng) = TransitStep(TransitMode.WALK, durationText = "6 min", walkFrom = a, walkTo = b)
    private fun ride(line: String, stop: String, from: LatLng, to: LatLng) =
        TransitStep(TransitMode.BUS, line = TransitLine(line, TransitMode.BUS), boardStop = TransitStopTime(stop, location = from), alightStop = TransitStopTime("x", location = to))

    private fun train(second: String, dur: String): TransitItinerary {
        val a = LatLng(38.005, -121.0)
        val b = LatLng(38.005, -120.82)
        return TransitItinerary(durationText = dur, steps = listOf(walk(door, a), ride("CC", "Davis", a, b), ride(second, "Station", b, end), walk(end, end)))
    }
    private fun bus(line: String, lat: Double) = LatLng(lat, -121.0).let { a -> LatLng(lat, -120.8).let { b ->
        TransitItinerary(durationText = "1 hr 8 min", steps = listOf(walk(door, a), ride(line, "5th at G", a, b), walk(b, end)))
    } }

    private val best = train("38", "45 min")
    private val trips = listOf(best, bus("42B", 37.99), train("Green", "50 min"), bus("42B", 37.99), train("Gold", "50 min"))

    @Test fun `the map draws the first trip and the bus, not the same train again`() {
        val others = TransitOverview.others(trips, best)
        assertEquals(listOf(1), others.map { it.first })
        assertEquals(listOf("45 min" to true, "1 h 8 min" to false), TransitOverview.bubbles(trips, best, others).map { it.label to it.selected })
        assertEquals(listOf(0), TransitOverview.others(trips, trips[1]).map { it.first })
    }

    @Test fun `at most two others, and a tap on a bubble names the trip in the list`() {
        val more = trips + bus("7", 37.98) + bus("9", 37.97)
        assertEquals(listOf(1, 5), TransitOverview.others(more, best).map { it.first })
        assertEquals(listOf(0, 1, 5), TransitOverview.bubbles(more, best, TransitOverview.others(more, best)).map { it.index })
    }

    @Test fun `a trip's way runs from door to door, with points on a train that stops nowhere`() {
        val way = TransitOverview.line(best)
        assertEquals(door to end, way.first() to way.last())
        assertTrue(way.size > 100)
        assertEquals(emptyList<LatLng>(), TransitOverview.line(TransitItinerary(durationText = "5 min")))
    }
}
