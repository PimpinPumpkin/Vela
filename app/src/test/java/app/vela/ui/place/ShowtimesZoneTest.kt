package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.showtimes.ShowtimesJson
import app.vela.core.showtimes.TheaterShowtimes
import app.vela.core.util.PlaceZones
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.util.TimeZone

/** Google's showtime epochs are the cinema's wall clock as UTC seconds: nothing may depend on the phone's zone. */
class ShowtimesZoneTest {
    private val fixture: TheaterShowtimes by lazy {
        val raw = javaClass.classLoader!!.getResource("showtimes/showtimes-amc-2d.json")!!.readText()
        ShowtimesJson.parse(raw, nowSec = 0L)!!
    }

    /** "2:15p.m." / "11:15a.m." as the panel prints it. */
    private fun labelTime(label: String): LocalTime {
        val m = Regex("""(\d{1,2}):(\d{2})\s*([ap])""").find(label.lowercase())!!
        var h = m.groupValues[1].toInt() % 12
        if (m.groupValues[3] == "p") h += 12
        return LocalTime.of(h, m.groupValues[2].toInt())
    }

    private fun <T> inDeviceZone(id: String, block: () -> T): T {
        val old = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(id))
        try { return block() } finally { TimeZone.setDefault(old) }
    }

    private val devices = listOf("America/Denver", "America/New_York", "UTC", "Asia/Tokyo")

    @Test fun `every chip prints the panel's own clock on any phone zone`() {
        val times = fixture.days.flatMap { d -> d.films.flatMap { f -> f.formats.flatMap { it.times } } }
        assertTrue(times.size > 20)
        for (zone in devices) inDeviceZone(zone) {
            for (t in times) assertEquals("$zone ${t.label}", labelTime(t.label), showtimeLocalTime(t.epochSeconds))
        }
    }

    private fun davis(): Place {
        PlaceZones.learn("0xdavis:1", 38.5449, -121.7405, "America/Los_Angeles")
        return Place(id = "davis", name = "Regal Davis Holiday", location = LatLng(38.5449, -121.7405), featureId = "0xdavis:1", category = "Movie theater")
    }

    /** 8:13 pm Pacific on Nov 30 (04:13 UTC on Dec 1). */
    private val nowMs = 1_796_098_380_000L

    @Test fun `today and past times follow the cinema's clock on any phone zone`() {
        val zone = PlaceZones.zoneFor(davis())
        val results = devices.map { dev ->
            inDeviceZone(dev) {
                val nowLocal = showtimesLocalNowSec(zone, nowMs)
                val m = showtimesUpcoming(fixture, nowLocal)!!
                Triple(showtimesLocalToday(nowLocal), m.days[0].dateLabel, m.days[0].films.flatMap { f -> f.formats.flatMap { fm -> fm.times.map { showtimeLocalTime(it.epochSeconds) } } }.sorted())
            }
        }
        assertEquals(1, results.toSet().size)
        val (today, firstDay, left) = results[0]
        assertEquals(LocalDate.of(2026, 11, 30), today)
        assertEquals("Mon, Nov 30", firstDay)
        assertTrue(left.isNotEmpty() && left.all { it > LocalTime.of(20, 13) })
        assertEquals(LocalTime.of(20, 13), showtimeLocalTime(showtimesLocalNowSec(zone, nowMs)))
    }
}
