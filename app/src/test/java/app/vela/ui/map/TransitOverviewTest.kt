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
        TransitStep(TransitMode.BUS, line = TransitLine(line, TransitMode.BUS), boardStop = TransitStopTime(stop, location = from), alightStop = TransitStopTime("x", location = to),
            path = (0..40).map { k -> LatLng(from.lat + (to.lat - from.lat) * k / 40, from.lng + (to.lng - from.lng) * k / 40) })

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
        // The train with a bus after it: a gray line, and no time on it.
        val train = TransitOverview.others(trips, trips[1])
        assertEquals(listOf(0), train.map { it.first })
        assertEquals(listOf("1 h 8 min"), TransitOverview.bubbles(trips, trips[1], train).map { it.label })
        assertEquals(listOf("CC"), TransitOverview.badges(best).map { it.first.line!!.name })
    }

    @Test fun `the first three rows only, and a tap on a bubble names the trip in the list`() {
        val more = listOf(best, bus("7", 37.98), bus("9", 37.97), bus("11", 37.96))
        assertEquals(listOf(1, 2), TransitOverview.others(more, best).map { it.first })
        assertEquals(listOf(0, 1, 2), TransitOverview.bubbles(more, best, TransitOverview.others(more, best)).map { it.index })
    }

    @Test fun `a ride known by far apart stops takes a looked up way, and is left out without one`() = kotlinx.coroutines.runBlocking {
        val a = LatLng(39.0, -121.0); val b = LatLng(39.0, -120.8)
        val far = TransitItinerary(durationText = "1 hr", steps = listOf(ride("77", "Far", a, b).copy(path = null)))
        val list = listOf(best, far)
        assertEquals(emptyList<Int>(), TransitOverview.others(list, best).map { it.first })
        val loop = (0..40).map { k -> LatLng(39.0 + 0.05 * kotlin.math.sin(k * Math.PI / 40), -121.0 + 0.2 * k / 40) }
        TransitShapes.load(listOf(far), emptyList()) { _, _ -> null }
        assertEquals(emptyList<Int>(), TransitOverview.others(list, best).map { it.first })
        var asked = 0
        TransitShapes.load(listOf(far), emptyList()) { _, _ -> asked++; loop }
        TransitShapes.load(listOf(far), emptyList()) { _, _ -> asked++; null }
        assertEquals(1, asked)
        assertEquals(listOf(1), TransitOverview.others(list, best).map { it.first })
        assertTrue(TransitOverview.line(far).maxOf { it.lat } > 39.049)
        assertTrue(!TransitShapes.real(listOf(a, b)))
        assertEquals(null, TransitShapes.between(loop, b, a, back = false)) // a bus does not run its street backwards
        assertEquals(loop.size + 2, TransitShapes.between(loop, b, a, back = true)!!.size)
        assertEquals(null, TransitShapes.between(loop, a, LatLng(39.0, -120.7), back = true))
    }

    @Test fun `a trip's way runs from door to door, with points on a train that stops nowhere`() {
        val way = TransitOverview.line(best)
        assertEquals(door to end, way.first() to way.last())
        assertTrue(way.size > 100)
        assertEquals(emptyList<LatLng>(), TransitOverview.line(TransitItinerary(durationText = "5 min")))
    }
}
