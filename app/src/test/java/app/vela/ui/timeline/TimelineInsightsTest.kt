package app.vela.ui.timeline

import app.vela.core.timeline.StoredTrip
import app.vela.core.timeline.StoredVisit
import app.vela.core.timeline.TimelineSegment
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** Insights totals read effective times with overrides and bucket by month. */
class TimelineInsightsTest {
    private val zone = ZoneId.of("UTC")
    private val june = YearMonth.of(2026, 6)

    private fun ms(day: Int, hour: Int, min: Int = 0): Long =
        LocalDate.of(2026, 6, day).atTime(hour, min).atZone(zone).toInstant().toEpochMilli()

    private fun visit(
        id: String, day: Int, startH: Int, endH: Int,
        label: String? = null, labelOverride: String? = null,
        startOverride: Long? = null, endOverride: Long? = null,
        placeRef: String? = null,
    ) = StoredVisit(id, "2026-06-%02d".format(day), ms(day, startH), ms(day, endH), 38.5449, -121.7405, placeRef, label, labelOverride, startOverride, endOverride, false)

    private fun trip(
        id: String, day: Int, startH: Int, endH: Int,
        mode: TimelineSegment.Mode, modeOverride: TimelineSegment.Mode? = null, distanceM: Double = 1000.0,
    ) = StoredTrip(id, "2026-06-%02d".format(day), ms(day, startH), ms(day, endH), mode, modeOverride, null, null, distanceM, false)

    @Test fun `distance and time sum per effective mode`() {
        val trips = listOf(
            trip("a", 3, 8, 9, TimelineSegment.Mode.DRIVING, distanceM = 20_000.0),
            trip("b", 3, 10, 11, TimelineSegment.Mode.DRIVING, modeOverride = TimelineSegment.Mode.WALKING, distanceM = 2_000.0),
        )
        val s = summarizeMonth(june, emptyList(), trips, zone = zone)
        assertEquals(20_000.0, s.modes[TimelineSegment.Mode.DRIVING]?.distanceM ?: -1.0, 0.001)
        assertEquals(2_000.0, s.modes[TimelineSegment.Mode.WALKING]?.distanceM ?: -1.0, 0.001)
        assertEquals(3_600_000L, s.modes[TimelineSegment.Mode.DRIVING]?.durationMs)
        assertEquals(20_000.0, s.longestTripM, 0.001)
        assertEquals(TimelineSegment.Mode.DRIVING, s.longestTripMode)
    }

    @Test fun `a visit time correction wins in its duration`() {
        val v = visit("v", 4, 9, 12, label = "Grocery store", startOverride = ms(4, 10))
        val s = summarizeMonth(june, listOf(v), emptyList(), zone = zone)
        assertEquals(2 * 3_600_000L, s.categories.values.single().durationMs)
        assertEquals(1, s.visits)
        assertEquals(1, s.places)
    }

    @Test fun `one place with two visits counts one place`() {
        val vs = listOf(
            visit("v1", 4, 9, 10, label = "Grocery store", placeRef = "saved/1"),
            visit("v2", 5, 9, 10, label = "Grocery store", placeRef = "saved/1"),
            visit("v3", 6, 9, 10, label = "Museum of art"),
        )
        val s = summarizeMonth(june, vs, emptyList(), zone = zone)
        assertEquals(3, s.visits)
        assertEquals(2, s.places)
        assertEquals(3, s.categories.values.sumOf { it.visits })
        assertEquals(3, s.activeDays)
    }

    @Test fun `a may trip stays out of the june summary`() {
        val mayMs = LocalDate.of(2026, 5, 30).atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        val may = StoredTrip("m", "2026-05-30", mayMs, mayMs + 3_600_000, TimelineSegment.Mode.DRIVING, null, null, null, 5_000.0, false)
        val juneTrips = listOf(trip("j", 3, 8, 9, TimelineSegment.Mode.DRIVING, distanceM = 1_000.0))
        val s = summarizeMonth(june, emptyList(), listOf(may) + juneTrips, zone = zone)
        assertEquals(1_000.0, s.modes[TimelineSegment.Mode.DRIVING]?.distanceM ?: -1.0, 0.001)
        val m = summarizeMonth(YearMonth.of(2026, 5), emptyList(), listOf(may), zone = zone)
        assertEquals(5_000.0, m.modes[TimelineSegment.Mode.DRIVING]?.distanceM ?: -1.0, 0.001)
    }

    @Test fun `streak counts consecutive active days`() {
        assertEquals(3, longestStreak(setOf(LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 2), LocalDate.of(2026, 6, 3), LocalDate.of(2026, 6, 5), LocalDate.of(2026, 6, 6))))
        assertEquals(0, longestStreak(emptySet()))
        assertEquals(1, longestStreak(setOf(LocalDate.of(2026, 6, 9))))
    }

    @Test fun `chart months end at the selected month`() {
        assertEquals(
            listOf(YearMonth.of(2026, 1), YearMonth.of(2026, 2), YearMonth.of(2026, 3), YearMonth.of(2026, 4), YearMonth.of(2026, 5), YearMonth.of(2026, 6)),
            chartMonths(june),
        )
    }

    @Test fun `empty month reads zero`() {
        val s = summarizeMonth(june, emptyList(), emptyList(), zone = zone)
        assertEquals(0, s.visits)
        assertEquals(0, s.places)
        assertEquals(0, s.activeDays)
        assertEquals(0, s.bestStreak)
        assertEquals(0.0, s.longestTripM, 0.001)
    }
}
