package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.showtimes.FilmShows
import app.vela.core.showtimes.FormatKind
import app.vela.core.showtimes.FormatShows
import app.vela.core.showtimes.ShowDay
import app.vela.core.showtimes.ShowTime
import app.vela.core.showtimes.TheaterShowtimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

private val UTC: ZoneId = ZoneId.of("UTC")
private val TODAY: LocalDate = LocalDate.of(2026, 11, 30)

private fun epoch(date: LocalDate, hour: Int = 12): Long =
    date.atTime(hour, 0).atZone(UTC).toEpochSecond()

private fun day(date: LocalDate, label: String = "Mon, Nov 30") = ShowDay(label, epoch(date), emptyList())

private fun theater(id: String = "p1", category: String? = "Movie theater") =
    Place(id = id, name = "Tower Theatre", location = LatLng(38.5449, -121.7405), category = category)

private fun model(days: List<ShowDay> = listOf(day(TODAY))) =
    TheaterShowtimes("Tower Theatre", null, days)

/** The Showtimes tab's pure helpers: whose showtimes, day labels, and which times are past. */
class ShowtimesTabTest {

    @Test fun `sheet shows showtimes only for their own theater`() {
        val m = model()
        assertEquals(m, showtimesForSheet("p1" to m, theater()))
        assertNull(showtimesForSheet(null, theater()))
        assertNull(showtimesForSheet("p2" to m, theater()))
        assertNull(showtimesForSheet("p1" to model(emptyList()), theater()))
        assertNull(showtimesForSheet("p1" to m, theater(category = "Restaurant")))
        assertNull(showtimesForSheet("p1" to m, theater(category = null)))
    }

    @Test fun `day kinds follow today and tomorrow`() {
        assertEquals(ShowtimesDayKind.TODAY, showtimesDayKind(day(TODAY), TODAY, UTC))
        assertEquals(ShowtimesDayKind.TOMORROW, showtimesDayKind(day(TODAY.plusDays(1)), TODAY, UTC))
        assertEquals(ShowtimesDayKind.OTHER, showtimesDayKind(day(TODAY.plusDays(2)), TODAY, UTC))
    }

    @Test fun `day short text is the month and day`() {
        assertEquals("Nov 30", showtimesDayShort(day(TODAY), TODAY, UTC, Locale.US))
        assertEquals("Dec 1", showtimesDayShort(day(TODAY.plusDays(1)), TODAY, UTC, Locale.US))
        // 2026-12-02 is a Wednesday.
        assertEquals("Wed, Dec 2", showtimesDayShort(day(TODAY.plusDays(2)), TODAY, UTC, Locale.US))
    }

    @Test fun `past shows are flagged by the model or by todays clock`() {
        val now = epoch(TODAY, 18)
        assertTrue(showtimeIsPast(ShowTime(epoch(TODAY, 12), "12:00 p.m.", past = true), isToday = true, nowEpochSec = now))
        assertTrue(showtimeIsPast(ShowTime(epoch(TODAY, 12), "12:00 p.m."), isToday = true, nowEpochSec = now))
        assertFalse(showtimeIsPast(ShowTime(epoch(TODAY, 20), "8:00 p.m."), isToday = true, nowEpochSec = now))
        // A later day's early show is not past just because its clock is behind now's.
        assertFalse(showtimeIsPast(ShowTime(epoch(TODAY.plusDays(1), 9), "9:00 a.m."), isToday = false, nowEpochSec = now))
    }

    @Test fun `film formats keep the model order`() {
        val film = FilmShows(
            "f1", "Davis Nights",
            listOf(
                FormatShows("IMAX", FormatKind.IMAX, emptyList(), listOf(ShowTime(epoch(TODAY, 19), "7:00 p.m."))),
                FormatShows("Standard", FormatKind.STANDARD, emptyList(), listOf(ShowTime(epoch(TODAY, 20), "8:00 p.m."))),
            ),
        )
        assertEquals(listOf("IMAX", "Standard"), film.formats.map { it.label })
    }
}
