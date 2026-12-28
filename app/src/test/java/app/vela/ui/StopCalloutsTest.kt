package app.vela.ui

import app.vela.core.model.StopDeparture
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StopCalloutsTest {
    private val now = 1_000_000L
    private val colors = { l: StopDepartureLine -> (if (l.colorHex != null) 0xFF112233.toInt() else 0xFFEDEDED.toInt()) to 0xFFFFFFFF.toInt() }

    private fun dep(trip: String?, inSec: Long, rt: Boolean = true) = StopDeparture(epochSec = now + inSec, realtime = rt, tripId = trip)
    private fun line(label: String, vararg d: StopDeparture, headsign: String = "X") =
        StopDepartureLine(label = label, headsign = headsign, upcoming = d.toList(), colorHex = "#112233")

    @Test fun onlyLiveDeparturesWithATripAndNotPastCount() {
        val board = StopDepartures(lines = listOf(
            line("A", dep("t1", 180, rt = false), dep(null, 200), dep("t3", -60), dep("t4", 240)),
            line("B", dep("t5", 60, rt = false)),
        ))
        val r = StopCallouts.routesOf(board, now, colors)
        assertEquals(1, r.size)
        assertEquals("A", r[0].label)
        assertEquals(listOf("t4"), r[0].deps.map { it.tripId })
    }

    @Test fun bothDirectionsOfALineShareOneRouteSoonestFirst() {
        val board = StopDepartures(lines = listOf(
            line("7", dep("a", 300), headsign = "North"),
            line("7", dep("b", 120), headsign = "South"),
        ))
        val r = StopCallouts.routesOf(board, now, colors)
        assertEquals(1, r.size)
        assertEquals(listOf("b", "a"), r[0].deps.map { it.tripId })
    }

    @Test fun minutesRoundAndEndAfterThePass() {
        assertEquals(3, StopCallouts.minutes(now + 180, now))
        assertEquals(1, StopCallouts.minutes(now + 40, now))
        assertEquals(0, StopCallouts.minutes(now + 20, now))
        assertEquals(0, StopCallouts.minutes(now - 10, now))
        assertNull(StopCallouts.minutes(now - 21, now))
    }

    @Test fun sameTripAcceptsTheFeedTail() {
        assertTrue(StopCallouts.sameTrip("20261127_26:35_tag_12134911", "12134911"))
        assertTrue(StopCallouts.sameTrip("abc", "abc"))
        assertTrue(!StopCallouts.sameTrip("x_12", "12"))
        assertTrue(!StopCallouts.sameTrip("x_1234", "234"))
    }

    @Test fun nextKnownVehicleAndAtMostThreeRoutes() {
        val board = StopDepartures(lines = listOf(
            line("A", dep("a1", 60), dep("a2", 300)),
            line("B", dep("b1", 120)),
            line("C", dep("c1", 180)),
            line("D", dep("d1", 240)),
            line("E", dep("e1", 30)),
        ))
        val routes = StopCallouts.routesOf(board, now, colors)
        // a1 has no known position, so A shows its next vehicle a2; E has none at all.
        val known = mapOf("a2" to doubleArrayOf(1.0, 2.0), "b1" to doubleArrayOf(3.0, 4.0), "c1" to doubleArrayOf(5.0, 6.0), "d1" to doubleArrayOf(7.0, 8.0))
        val picks = StopCallouts.choose(routes, now) { known[it] }
        assertEquals(listOf("b1", "c1", "d1"), picks.map { it.dep.tripId })
        assertEquals(3, picks.size)
        assertEquals(StopCallouts.MAX_ROUTES, picks.size)
    }

    @Test fun noPositionsMeansEmptyJson() {
        val board = StopDepartures(lines = listOf(line("A", dep("a1", 60))))
        val picks = StopCallouts.choose(StopCallouts.routesOf(board, now, colors), now) { null }
        assertTrue(picks.isEmpty())
        assertEquals("{\"type\":\"FeatureCollection\",\"features\":[]}", StopCallouts.json(picks, now) { _, _ -> "x" })
    }

    @Test fun jsonCarriesPositionAndImage() {
        val board = StopDepartures(lines = listOf(line("A", dep("a1", 180))))
        val picks = StopCallouts.choose(StopCallouts.routesOf(board, now, colors), now) { doubleArrayOf(38.5, -121.75) }
        val j = StopCallouts.json(picks, now) { _, m -> "img-$m" }
        assertTrue(j.contains("[-121.750000,38.500000]"))
        assertTrue(j.contains("\"img\":\"img-3\""))
    }
}
