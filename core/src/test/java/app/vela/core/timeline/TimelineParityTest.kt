package app.vela.core.timeline

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** The Timeline parity helpers: current stay, Trips grouping, city age line (Davis / Sacramento / San Francisco fixtures). */
class TimelineParityTest {
    private val min = 60_000L
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)
    private val sanFrancisco = LatLng(37.7749, -122.4194)

    private fun pt(minute: Long, at: LatLng, still: Boolean = false) = TimelinePoint(minute * min, at.lat, at.lng, 10.0, still)

    private fun visit(id: String, day: String, startMin: Long, endMin: Long, at: LatLng) = StoredVisit(
        id = id, day = day, startMs = startMin * min, endMs = endMin * min, lat = at.lat, lng = at.lng,
        placeRef = null, label = null, labelOverride = null, startOverride = null, endOverride = null, deleted = false,
    )

    // ---- current stay ----

    private val hintAtDavis = StayHint(110 * min, davis.lat, davis.lng)

    @Test fun `a long trailing run with a stored visit is the current stay and keeps the visit id`() {
        val pts = (0L..20L step 2).map { pt(it, davis) }
        val v = visit("v1", "2026-11-28", 0, 20, davis)
        val s = OpenStay.current(pts, listOf(v), nowMs = 21 * min, recorderStay = null, dayStartMs = 0)
        assertNotNull(s)
        assertEquals("v1", s!!.visitId)
        assertEquals(0L, s.arrivedMs)
    }

    @Test fun `a short run with the recorder still is a current stay without a visit row`() {
        val pts = listOf(pt(100, davis, true), pt(102, davis))
        val s = OpenStay.current(pts, emptyList(), nowMs = 110 * min, recorderStay = hintAtDavis, dayStartMs = 0)
        assertNotNull(s)
        assertNull(s!!.visitId)
        assertEquals(100 * min, s.arrivedMs)
    }

    @Test fun `a short run with a moving recorder is not a stay`() {
        val pts = listOf(pt(100, davis), pt(101, davis))
        assertNull(OpenStay.current(pts, emptyList(), nowMs = 102 * min, recorderStay = null, dayStartMs = 0))
    }

    @Test fun `a stale last fix without an armed recorder shows no current stay`() {
        val pts = (0L..20L step 2).map { pt(it, davis) }
        val v = visit("v1", "2026-11-28", 0, 20, davis)
        assertNull(OpenStay.current(pts, listOf(v), nowMs = 200 * min, recorderStay = null, dayStartMs = 0))
        assertNotNull(OpenStay.current(pts, listOf(v), nowMs = 200 * min, recorderStay = StayHint(20 * min, davis.lat, davis.lng), dayStartMs = 0))
    }

    @Test fun `the run stops where the phone arrived after moving`() {
        val drive = (0L..10L).map { pt(it, LatLng(davis.lat + it * 0.003, davis.lng)) }
        val stay = (11L..30L step 3).map { pt(it, sacramento) }
        val s = OpenStay.current(drive + stay, emptyList(), nowMs = 31 * min, recorderStay = null, dayStartMs = 0)
        assertNotNull(s)
        assertEquals(11 * min, s!!.arrivedMs)
        assertEquals(sacramento.lat, s.lat, 1e-9)
    }

    @Test fun `no fixes and no recorder stay means no current stay`() {
        assertNull(OpenStay.current(emptyList(), emptyList(), nowMs = 0, recorderStay = null, dayStartMs = 0))
    }

    @Test fun `a new day with no fix yet shows the recorder stay from the start of the day`() {
        val dayStart = 1_000 * min
        val s = OpenStay.current(emptyList(), emptyList(), nowMs = dayStart + 30 * min, recorderStay = StayHint(dayStart - 120 * min, davis.lat, davis.lng), dayStartMs = dayStart)
        assertNotNull(s)
        assertEquals(dayStart, s!!.arrivedMs)
        assertNull(s.visitId)
    }

    @Test fun `a recorder stay newer than every fix and elsewhere is where the phone is`() {
        val pts = (0L..20L step 2).map { pt(it, davis) }
        val s = OpenStay.current(pts, emptyList(), nowMs = 60 * min, recorderStay = StayHint(30 * min, sacramento.lat, sacramento.lng), dayStartMs = 0)
        assertNotNull(s)
        assertEquals(sacramento.lat, s!!.lat, 1e-9)
        assertEquals(30 * min, s.arrivedMs)
    }

    @Test fun `an outing with no fixes does not stretch the arrival back before it`() {
        // Fixes at the spot, a long silence, then fixes back at the spot: the run starts at the return.
        val pts = listOf(pt(0, davis), pt(5, davis), pt(300, davis), pt(305, davis), pt(310, davis))
        val s = OpenStay.current(pts, emptyList(), nowMs = 312 * min, recorderStay = null, dayStartMs = 0)
        assertNotNull(s)
        assertEquals(300 * min, s!!.arrivedMs)
    }

    @Test fun `two still anchors bridge a long silence into one stay`() {
        val pts = listOf(pt(0, davis, true), pt(300, davis, true), pt(302, davis))
        val s = OpenStay.current(pts, emptyList(), nowMs = 305 * min, recorderStay = hintAtDavis, dayStartMs = 0)
        assertNotNull(s)
        assertEquals(0L, s!!.arrivedMs)
    }

    @Test fun `leaving and coming back within half an hour is a new stay, not the old visit`() {
        val old = visit("v1", "2026-11-28", 0, 20, davis)
        val pts = (0L..20L step 4).map { pt(it, davis) } + listOf(pt(25, sacramento), pt(40, davis), pt(44, davis), pt(48, davis))
        val s = OpenStay.current(pts, listOf(old), nowMs = 50 * min, recorderStay = null, dayStartMs = 0)
        assertNotNull(s)
        assertNull(s!!.visitId)
        assertEquals(40 * min, s.arrivedMs)
    }

    // ---- trips ----

    @Test fun `home is the place with the most time`() {
        val vs = listOf(visit("a", "2026-11-20", 0, 600, davis), visit("b", "2026-11-20", 700, 760, sacramento))
        val h = TimelineTrips.home(vs)!!
        assertEquals(davis.lat, h.lat, 1e-9)
    }

    @Test fun `visits far from home on consecutive days are one trip`() {
        val vs = listOf(
            visit("h1", "2026-11-01", 0, 900, davis),
            visit("h2", "2026-11-02", 0, 900, davis),
            visit("s1", "2026-11-10", 0, 120, sanFrancisco),
            visit("s2", "2026-11-11", 0, 300, sanFrancisco),
            visit("s3", "2026-11-12", 0, 60, sanFrancisco),
            visit("h3", "2026-11-13", 0, 900, davis),
        )
        val trips = TimelineTrips.group(vs)
        assertEquals(1, trips.size)
        assertEquals(LocalDate.parse("2026-11-10"), trips[0].firstDay)
        assertEquals(LocalDate.parse("2026-11-12"), trips[0].lastDay)
        assertEquals(3, trips[0].days)
        assertEquals(3, trips[0].visits)
        assertEquals(sanFrancisco.lat, trips[0].anchor.lat, 1e-9)
    }

    @Test fun `one empty day inside a trip does not split it`() {
        val vs = listOf(
            visit("h1", "2026-11-01", 0, 900, davis),
            visit("s1", "2026-11-10", 0, 120, sanFrancisco),
            visit("s2", "2026-11-12", 0, 120, sanFrancisco),
        )
        val trips = TimelineTrips.group(vs)
        assertEquals(1, trips.size)
        assertEquals(3, trips[0].days)
    }

    @Test fun `a day spent at home between two away days splits the trips`() {
        val vs = listOf(
            visit("h1", "2026-11-01", 0, 900, davis),
            visit("s1", "2026-11-10", 0, 120, sanFrancisco),
            visit("h2", "2026-11-11", 0, 600, davis),
            visit("s2", "2026-11-12", 0, 120, sanFrancisco),
        )
        assertEquals(2, TimelineTrips.group(vs).size)
    }

    @Test fun `a week apart makes two trips, newest first`() {
        val vs = listOf(
            visit("h1", "2026-11-01", 0, 900, davis),
            visit("s1", "2026-11-03", 0, 120, sanFrancisco),
            visit("s2", "2026-11-20", 0, 120, sanFrancisco),
        )
        val trips = TimelineTrips.group(vs)
        assertEquals(2, trips.size)
        assertEquals(LocalDate.parse("2026-11-20"), trips[0].firstDay)
    }

    @Test fun `the trip anchor is the place with the most total time, not the single longest visit`() {
        val la = LatLng(34.0522, -118.2437)
        val vs = listOf(
            visit("h1", "2026-11-01", 0, 900, davis),
            visit("a", "2026-11-10", 0, 200, sanFrancisco),
            visit("b", "2026-11-10", 300, 500, sanFrancisco),
            visit("c", "2026-11-10", 600, 900, la),
        )
        assertEquals(sanFrancisco.lat, TimelineTrips.group(vs)[0].anchor.lat, 1e-9)
    }

    @Test fun `a given home place wins over the busiest place`() {
        val vs = listOf(visit("a", "2026-11-01", 0, 900, davis), visit("s", "2026-11-02", 0, 60, sanFrancisco))
        // With home at San Francisco, Davis is 120 km away: one trip made of the Davis visit.
        assertEquals(1, TimelineTrips.group(vs, home = sanFrancisco).size)
    }

    @Test fun `nearby visits are not trips`() {
        val vs = listOf(visit("h", "2026-11-01", 0, 900, davis), visit("s", "2026-11-02", 0, 60, sacramento))
        assertEquals(0, TimelineTrips.group(vs).size)
    }

    @Test fun `no visits means no trips`() {
        assertEquals(0, TimelineTrips.group(emptyList()).size)
    }

    // ---- age line ----

    private val today = LocalDate.parse("2026-11-28")

    @Test fun `age line steps from today to years`() {
        fun age(d: String) = TimelineAge.of(LocalDate.parse(d), today)
        assertEquals(TimelineAge(TimelineAge.Unit.TODAY, 0), age("2026-11-28"))
        assertEquals(TimelineAge(TimelineAge.Unit.YESTERDAY, 1), age("2026-11-27"))
        assertEquals(TimelineAge(TimelineAge.Unit.DAYS, 4), age("2026-11-24"))
        assertEquals(TimelineAge(TimelineAge.Unit.WEEKS, 2), age("2026-11-12"))
        assertEquals(TimelineAge(TimelineAge.Unit.MONTHS, 5), age("2026-06-28"))
        assertEquals(TimelineAge(TimelineAge.Unit.LAST_YEAR, 1), age("2025-05-01"))
        assertEquals(TimelineAge(TimelineAge.Unit.YEARS, 2), age("2024-08-02"))
    }

    @Test fun `a future day reads as today`() {
        assertEquals(TimelineAge.Unit.TODAY, TimelineAge.of(LocalDate.parse("2026-12-01"), today).unit)
    }
}
