package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/** The half hours of the drive time chart and what is asked for them (SPEC 4.9b). */
class DepartureTimesTest {
    @After fun reset() { DepartureTimes.ask = null }

    private fun route(meters: Double) = Route(
        polyline = listOf(LatLng(38.5449, -121.7405), LatLng(38.5816, -121.4944)), legs = emptyList(),
        distanceMeters = meters, durationSeconds = 1_200.0, durationInTrafficSeconds = 1_500.0,
    )

    @Test fun `six half hours from the one before now`() {
        assertEquals(listOf(960, 990, 1020, 1050, 1080, 1110), DepartureTimes.starts(LocalDateTime.of(2026, 12, 22, 16, 41)))
        assertEquals(listOf(1410, 0, 30, 60, 90, 120), DepartureTimes.starts(LocalDateTime.of(2026, 12, 22, 0, 10)))
    }

    @Test fun `a half hour already past is tomorrow's`() {
        val now = LocalDateTime.of(2026, 12, 22, 16, 41)
        fun at(day: Int, h: Int, m: Int) = LocalDateTime.of(2026, 12, day, h, m).toEpochSecond(ZoneOffset.UTC)
        assertEquals(at(23, 16, 0), DepartureTimes.epochOf(now, 960))
        assertEquals(at(22, 16, 30), DepartureTimes.epochOf(now, 990))
        assertEquals(at(22, 18, 0), DepartureTimes.epochOf(now, 1080))
    }

    @Test fun `five are asked, now is the route's own, and a second look asks nothing`() = runBlocking {
        val asked = java.util.Collections.synchronizedList(ArrayList<Long>())
        DepartureTimes.ask = { _, _, at, _ -> asked += at; 1_300.0 }
        val now = LocalDateTime.of(2026, 12, 22, 16, 41)
        assertEquals(listOf(1_300.0, 1_500.0, 1_300.0, 1_300.0, 1_300.0, 1_300.0), DepartureTimes.load(route(24_000.0), now))
        assertEquals(5, asked.toSet().size)
        DepartureTimes.load(route(24_000.0), now)
        assertEquals(5, asked.size)
    }

    @Test fun `one that does not answer means no chart`() = runBlocking {
        DepartureTimes.ask = { _, _, at, _ -> if (at % 3_600L == 0L) null else 1_300.0 }
        assertNull(DepartureTimes.load(route(31_000.0), LocalDateTime.of(2026, 12, 22, 16, 41)))
    }

    @Test fun `the scale leaves a quarter above the tallest bar`() {
        assertEquals(30, DepartureTimes.scaleMin(listOf(20 * 60.0, 23 * 60.0)))
        assertEquals(45, DepartureTimes.scaleMin(listOf(25 * 60.0)))
    }
}
