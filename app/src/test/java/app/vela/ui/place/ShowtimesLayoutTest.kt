package app.vela.ui.place

import app.vela.core.showtimes.FilmShows
import app.vela.core.showtimes.FormatKind
import app.vela.core.showtimes.FormatShows
import app.vela.core.showtimes.ShowDay
import app.vela.core.showtimes.ShowTime
import app.vela.core.showtimes.TheaterShowtimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun film(id: String, vararg formats: Pair<String, List<Long>>) = FilmShows(
    filmId = id,
    title = "Film $id",
    formats = formats.map { (label, times) -> FormatShows(label, FormatKind.STANDARD, emptyList(), times.map { ShowTime(it, "") }) },
)

private fun theaterOf(vararg days: List<FilmShows>) = TheaterShowtimes(
    "Test Cinema", "All times are in PT",
    days.mapIndexed { i, films -> ShowDay("Day $i", 1_000_000L + i * 86_400L, films) },
)

/** What the showtimes block and tab list: films, times still to come, and the clock they are in. */
class ShowtimesLayoutTest {

    @Test fun `overview block shows the first two films of the first day only`() {
        val m = theaterOf(
            listOf(film("a", "Standard" to listOf(1L)), film("b", "3D" to listOf(2L)), film("c", "IMAX" to listOf(3L))),
            listOf(film("d", "Standard" to listOf(4L))),
        )
        assertEquals(listOf("a", "b"), showtimesOverviewFilms(m).map { it.filmId })
    }

    @Test fun `overview block with one film shows one and with none shows none`() {
        assertEquals(1, showtimesOverviewFilms(theaterOf(listOf(film("a", "Standard" to listOf(1L))))).size)
        assertTrue(showtimesOverviewFilms(theaterOf(emptyList())).isEmpty())
    }

    private val winterNoon = 1_796_000_000_000L // 2026-11-30

    @Test fun `the zone has its short name when it is a real one`() {
        assertEquals("PST", showtimesZone("America/Los_Angeles", winterNoon))
        assertEquals("MST", showtimesZone("America/Denver", winterNoon))
        assertEquals("JST", showtimesZone("Asia/Tokyo", winterNoon))
        assertEquals(null, showtimesZone("Not/AZone", winterNoon))
        assertEquals(null, showtimesZone(null, winterNoon))
    }

    private val la = java.time.ZoneId.of("America/Los_Angeles")
    private fun at(h: Int, m: Int, d: Int = 0): Long =
        java.time.LocalDateTime.of(2026, 11, 30, h, m).plusDays(d.toLong()).atZone(la).toEpochSecond()

    private fun evening() = TheaterShowtimes(
        "Test Cinema", null,
        listOf(
            ShowDay("Mon, Nov 30", at(10, 40), listOf(
                film("a", "Standard" to listOf(at(10, 40), at(18, 0), at(21, 0)), "3D" to listOf(at(14, 0))),
                film("b", "Standard" to listOf(at(11, 0), at(15, 0))),
            )),
            ShowDay("Tue, Dec 1", at(10, 0, 1), listOf(film("a", "Standard" to listOf(at(10, 0, 1))))),
        ),
    )

    @Test fun `upcoming at 6_10 pm Pacific keeps only later times and drops empty rows and films`() {
        val m = showtimesUpcoming(evening(), at(18, 10))!!
        assertEquals(2, m.days.size)
        val today = m.days[0]
        assertEquals(listOf("a"), today.films.map { it.filmId })
        assertEquals(listOf("Standard"), today.films[0].formats.map { it.label })
        assertEquals(listOf(at(21, 0)), today.films[0].formats[0].times.map { it.epochSeconds })
    }

    @Test fun `a time exactly now is kept and one second later is gone`() {
        assertEquals(1, showtimesUpcoming(evening(), at(21, 0))!!.days[0].films[0].formats[0].times.size)
        assertEquals("Tue, Dec 1", showtimesUpcoming(evening(), at(21, 0) + 1)!!.days[0].dateLabel)
    }

    @Test fun `a day with nothing left disappears and nothing at all gives null`() {
        assertEquals(1, showtimesUpcoming(evening(), at(22, 0))!!.days.size)
        assertEquals(null, showtimesUpcoming(evening(), at(12, 0, 2)))
    }

    @Test fun `before the first show every time is kept`() {
        val m = showtimesUpcoming(evening(), at(8, 0))!!
        assertEquals(evening().totalTimes, m.totalTimes)
    }

    @Test fun `day text has no period after the month in any locale form`() {
        val d = ShowDay("x", at(12, 0), emptyList())
        val today = java.time.LocalDate.of(2026, 11, 30)
        val txt = showtimesDayShort(d, today, la, java.util.Locale("en", "CA"))
        assertEquals("Nov 30", txt)
    }
}
