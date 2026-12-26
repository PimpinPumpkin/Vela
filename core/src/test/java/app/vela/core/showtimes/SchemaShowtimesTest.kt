package app.vela.core.showtimes

import app.vela.core.util.PlaceZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** The screenings in a theater's own schema.org data, and which pages of its site are asked. Made-up pages. */
class SchemaShowtimesTest {
    private val now = LocalDateTime.parse("2030-03-01T12:00").toEpochSecond(ZoneOffset.UTC) * 1000
    private val utc = PlaceZone("Etc/UTC", 0)
    private val pacific = PlaceZone("America/Los_Angeles", -8 * 3600)

    private fun page(json: String) = """<html><script type="application/ld+json">$json</script></html>"""

    private fun show(title: String, start: String, extra: String = "") =
        """{"@type":"ScreeningEvent","name":"$title","startDate":"$start"$extra}"""

    private fun clock(epoch: Long) = LocalDateTime.ofEpochSecond(epoch, 0, ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))

    @Test fun `a ticket shop graph with references gives the film, its link and no date in the title`() {
        val html = page(
            """{"@graph":[
              {"@type":"MovieTheater","@id":"#theater","name":"The Orchard"},
              {"@type":"Movie","@id":"#film","name":"Paper Boats"},
              {"@type":"ScreeningEvent","name":"Paper Boats - 3/2/30 @ 4:00 pm","startDate":"2030-03-02T16:00:00-08:00",
               "workPresented":{"@id":"#film"},"location":{"@id":"#theater"},"offers":[{"url":"https://tickets.example/1"}]},
              {"@type":"ScreeningEvent","name":"Old Kites - 3/3/30 @ 1:00 pm","startDate":"2030-03-03T13:00:00-08:00",
               "url":"https://tickets.example/2","videoFormat":"3D"}
            ]}""",
        )
        val (first, second) = SchemaShowtimes.events(html)
        assertEquals(SiteShow("Paper Boats", "2030-03-02T16:00:00-08:00", "https://tickets.example/1", "", "The Orchard"), first)
        assertEquals("Old Kites" to "3D", second.title to second.format)
    }

    @Test fun `only screenings count, and canceled or broken data is left out`() {
        val html = page("[" + show("Gone", "2030-03-02T10:00", ""","eventStatus":"https://schema.org/EventCancelled"""") + "," +
            """{"@type":"Event","name":"Quiz night","startDate":"2030-03-02T10:00"},
               {"@type":"Event","startDate":"2030-03-02T11:00","workPresented":{"@type":"Movie","name":"Tom &amp; Kite&#8217;s"}},
               {"@type":"VisualArtsEvent","name":"Shop film","startDate":"2030-03-02T12:00"}]""") + page("{not json")
        assertEquals(listOf("Tom & Kite’s", "Shop film"), SchemaShowtimes.events(html).map { it.title })
    }

    @Test fun `days and films are on the theater's clock and past times are gone`() {
        val shows = listOf(
            SiteShow("Paper Boats", "2030-03-02T21:30:00-08:00"),
            SiteShow("Paper Boats", "2030-03-02T18:00:00-08:00", format = "IMAX"),
            SiteShow("Old Kites", "2030-03-01T03:00:00-08:00"),
            SiteShow("Old Kites", "2030-03-02T19:00:00-08:00"),
            SiteShow("Date only", "2030-03-02"),
        )
        val model = SchemaShowtimes.build(shows, "The Orchard", pacific, "orchard.example", now)!!
        val day = model.days.single()
        assertEquals(listOf("Paper Boats", "Old Kites"), day.films.map { it.title })
        assertEquals(listOf("IMAX" to "03-02 18:00", "" to "03-02 21:30"),
            day.films.first().formats.map { it.label to clock(it.times.single().epochSeconds) })
        assertEquals("orchard.example", model.source)
    }

    @Test fun `a time written in UTC is moved to the theater's zone`() {
        assertEquals("03-02 01:00", clock(SchemaShowtimes.wallEpoch("2030-03-02T09:00:00.000Z", pacific)!!))
        assertEquals("03-02 09:00", clock(SchemaShowtimes.wallEpoch("2030-03-02T09:00+00:00", utc)!!))
        assertEquals("03-02 09:00", clock(SchemaShowtimes.wallEpoch("2030-03-02T09:00+01:00", pacific)!!))
    }

    @Test fun `another venue's screenings are never shown`() {
        fun at(venue: String) = SiteShow("Paper Boats", "2030-03-02T18:00", venue = venue)
        fun build(vararg venues: String) = SchemaShowtimes.build(venues.map { at(it) }, "Orchard Hill Cinema", utc, "x", now)
        assertEquals(1, build("Orchard Hill", "Harbor Screen")!!.days.single().films.single().formats.single().times.size)
        assertNull(build("Harbor Screen"))
        assertNull(build("Harbor Screen", "Mill Lane"))
    }

    @Test fun `nothing still to come is no model`() {
        assertNull(SchemaShowtimes.build(listOf(SiteShow("Old Kites", "2030-02-01T18:00")), "The Orchard", utc, "x", now))
        assertNull(SchemaShowtimes.build(emptyList(), "The Orchard", utc, "x", now))
    }

    @Test fun `robots rules are obeyed, the own group first and the longest rule winning`() {
        val robots = "User-agent: *\nDisallow: /\nAllow: /films/\n\nUser-agent: VelaMaps\nDisallow: /private*.html$\n"
        assertTrue(RobotsTxt.allows(robots, "velamaps", "/anything"))
        assertFalse(RobotsTxt.allows(robots, "velamaps", "/private/a.html"))
        assertFalse(RobotsTxt.allows(robots, "other", "/"))
        assertTrue(RobotsTxt.allows(robots, "other", "/films/today"))
        assertTrue(RobotsTxt.allows("", "other", "/"))
    }

    private val event = page(show("Paper Boats", "2030-03-02T18:00"))

    private fun site(pages: Map<String, Pair<Int, String>>, asked: MutableList<String> = ArrayList(), clock: () -> Long = { now }) =
        TheaterSite({ url -> asked.add(url); val (code, body) = pages[url] ?: (404 to ""); SitePage(code, url, body) }, clock)

    @Test fun `the site's ticket shop is preferred to its own listing page, and one film's page is never asked`() {
        val shop = "https://ticketing.uswest.veezi.com/sessions/?siteToken=abc"
        val home = """<a href="/films/paper-boats">x</a><a href="/showtimes/">y</a><a href="$shop">z</a>"""
        val asked = ArrayList<String>()
        val found = site(mapOf("https://orchard.example/" to (200 to home), shop to (200 to event)), asked).shows("http://orchard.example/")
        assertEquals(1, found.size)
        assertEquals(shop, asked.last())
        assertEquals("https://orchard.example/showtimes/",
            TheaterSite.nextPage(SitePage(200, "https://orchard.example/", """<a href="/films/paper-boats">x</a><a href="/showtimes/">y</a>""")))
        assertNull(TheaterSite.nextPage(SitePage(200, "https://orchard.example/", """<a href="https://other.example/showtimes">x</a>""")))
        // A link to one screening's ticket page names the shop: its whole list is asked, never the purchase page.
        assertEquals(shop, TheaterSite.nextPage(SitePage(200, "https://orchard.example/",
            """<a href="https://ticketing.uswest.veezi.com/purchase/7?siteToken=abc">x</a><a href="/coming-soon/">y</a>""")))
        assertEquals("https://orchard.example/coming-soon/",
            TheaterSite.nextPage(SitePage(200, "https://orchard.example/", """<a href="/coming-soon/">y</a>""")))
    }

    @Test fun `a disallowed page is not asked and a refusing site is left alone for an hour`() {
        val asked = ArrayList<String>()
        val closed = site(mapOf("https://a.example/robots.txt" to (200 to "User-agent: *\nDisallow: /")), asked)
        assertTrue(closed.shows("https://a.example/").isEmpty())
        assertEquals(listOf("https://a.example/robots.txt"), asked)

        asked.clear()
        var at = now
        val refusing = site(mapOf("https://b.example/" to (429 to "")), asked) { at }
        refusing.shows("https://b.example/")
        refusing.shows("https://b.example/")
        assertEquals(2, asked.size)
        at += 61 * 60 * 1000L
        refusing.shows("https://b.example/")
        assertEquals(3, asked.size)
    }
}
