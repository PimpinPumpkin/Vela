package app.vela.core.showtimes

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.util.PlaceZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/** The listing sites' pages, made up and cut to the markup read, and whose theater is taken. */
class ListingSitesTest {
    private val zone = PlaceZone("America/Los_Angeles", null)

    /** 2027-03-01 12:00 UTC: 4 a.m. in the zone above, so every show on that day is still to come. */
    private val now = LocalDateTime.of(2027, 3, 1, 12, 0).toEpochSecond(ZoneOffset.UTC) * 1000
    private val asked = ArrayList<String>()

    private fun sites(pages: Map<String, String>) = ListingSites(
        TheaterSite({ url ->
            asked += url
            if (url.endsWith("/robots.txt")) SitePage(200, url, "User-agent: *\nDisallow: /aw/") else pages[url]?.let { SitePage(200, url, it) } ?: SitePage(404, url, "")
        }),
    )

    private fun place(name: String, address: String, country: String, at: LatLng = LatLng(38.5449, -121.7405)) =
        Place(id = "p", name = name, location = at, category = "Movie theater", address = address, countryCode = country)

    private val cards = """
        <a href="/movie-theaters/orchard-7" class="cinemaname"><h3>Orchard 7 <s class="chain">Grove</s></h3>
        <em class="address">Orchard Mall, 420 G St., Davis, ON</em></a>
        <a href="/movie-theaters/orchard-12" class="cinemaname"><h3>Orchard 12 </h3>
        <em class="address">9 Levee Rd., Davis, ON</em></a>
        <a href="/movie-theaters/fifth" class="cinemaname"><h3>Fifth Avenue 19+ only <s class="chain">Grove</s></h3>
        <em class="address">5 Fifth Ave., Davis, ON</em></a>
        <a href="/movie-theaters/orchard-old" class="cinemaname"><h3>Orchard 7 <svg></svg><span class="warning"> CLOSED</span></h3>
        <em class="address">420 G St., Davis, ON</em></a>
    """

    private fun theaterPage(lat: Double) = """
        <script type="application/ld+json">{"@type":"MovieTheater","geo":{"latitude": "$lat","longitude": "-121.7405"}}</script>
        <div class="showtimeblock movie today"><h3 class='movietitle short' data-sort='x'><a class='okienko' href='/movies/paper-boats'>Paper Boats &amp; Kites</a></h3></div>
        <div data-earliest-date="20270301" class="filall fil2d"><p class="timesalso">Standard auditorium<!-- A --> &nbsp;&bull;&nbsp; Reserved Seating</p>
        <p class="timesalso ccad">Optional: Closed Captions</p>
        <p class="times"><u>Today <span class="timesdate">Mar 1</span></u><i><span class="tix tod" data-time="1640" id="tix11">4:40 </span></i></p>
        <p class="timesother"><s><u>Tue <span class="timesdate">Mar 2</span></u><i><span class="notix" data-time="15">12:15am </span></i></s></p></div>
        <div data-earliest-date="20270301" class="filall fil3d"><p class="timesalso"> UltraAVX 3D&nbsp;Version &nbsp;&bull;&nbsp; <span class="dboxe" title>D-BOX Motion Seats</span> &nbsp;&bull;&nbsp; Recliner Seating &nbsp;&bull;&nbsp; Dolby Atmos</p>
        <p class="times"><u>Today <span class="timesdate">Mar 1</span></u><i><span class="tix tod" data-time="1925" id="tix12">7:25 </span></i></p></div>
    """

    private val town = "https://www.cinemaclock.com/davis-on/movie-theaters"
    private val own = "https://www.cinemaclock.com/movie-theaters/orchard-7"

    @Test fun `a theater found by name and position, its runs by day and format`() {
        val found = sites(mapOf(town to cards, own to theaterPage(38.5450)))
            .showtimes(place("Grove Orchard 7", "420 G Street, Davis, ON M5V 1A1", "CA"), zone, now)!!
        assertEquals("cinemaclock.com", found.source)
        assertEquals(2, found.days.size)
        val film = found.days[0].films.single()
        assertEquals("Paper Boats & Kites", film.title)
        assertEquals(listOf("UltraAVX 3D D-BOX Atmos", ""), film.formats.map { it.label })
        assertEquals("https://www.cinemaclock.com/buy-tickets/tix11", film.formats[1].times.single().url)
        // A show after midnight belongs to the next calendar day; without a ticket the tap opens the theater's page.
        val late = found.days[1].films.single().formats.single().times.single()
        assertEquals(LocalDateTime.of(2027, 3, 3, 0, 15).toEpochSecond(ZoneOffset.UTC), late.epochSeconds)
        assertEquals(own, late.url)
        assertEquals(listOf("https://www.cinemaclock.com/robots.txt", town, own), asked)
    }

    @Test fun `another town's theater of the same name, two alike or another name give nothing`() {
        val far = sites(mapOf(town to cards, own to theaterPage(38.70)))
        assertNull(far.showtimes(place("Orchard 7", "1 Elm Ave, Davis, ON M5V 1A1", "CA"), zone, now))
        val twin = cards + """<a href="/movie-theaters/orchard-7-b" class="cinemaname"><h3>Orchard 7 </h3><em class="address">5 Oak St, Davis, ON</em></a>"""
        asked.clear()
        assertNull(sites(mapOf(town to twin)).showtimes(place("Orchard 7", "1 Elm Ave, Davis, ON M5V 1A1", "CA"), zone, now))
        assertEquals(2, asked.size)
        assertNull(sites(mapOf(town to cards)).showtimes(place("Varsity Twin", "420 G St, Davis, ON M5V 1A1", "CA"), zone, now))
    }

    @Test fun `an age rule is no part of a name, and of two near names the exact one is taken`() {
        val twin = cards + """<a href="/movie-theaters/orchard-12-east" class="cinemaname"><h3>Orchard East Seven </h3><em class="address">5 Oak St, Davis, ON</em></a>
            <a href="/movie-theaters/orchard-west" class="cinemaname"><h3>Orchard West Seven </h3><em class="address">7 Oak St, Davis, ON</em></a>"""
        val east = "https://www.cinemaclock.com/movie-theaters/orchard-12-east"
        val fifth = "https://www.cinemaclock.com/movie-theaters/fifth"
        val s = sites(mapOf(town to twin, east to theaterPage(38.5450), fifth to theaterPage(38.5450)))
        assertEquals("cinemaclock.com", s.showtimes(place("Orchard East Seven", "1 Elm Ave, Davis, ON M5V 1A1", "CA"), zone, now)!!.source)
        assertEquals("cinemaclock.com", s.showtimes(place("Fifth Avenue Cinemas", "5 Fifth Avenue, Davis, ON M5V 1A1", "CA"), zone, now)!!.source)
    }

    @Test fun `no listing for the country, no town in the address, or a refusal asks for no theater`() {
        val s = sites(mapOf(town to cards))
        for (country in listOf("FR", "US")) assertNull(s.showtimes(place("Orchard 7", "420 G St, Davis, ON M5V 1A1", country), zone, now))
        assertNull(s.showtimes(place("Orchard 7", "420 G St", "CA"), zone, now))
        assertEquals(emptyList<String>(), asked)
        val refusing = ListingSites(TheaterSite({ url -> asked += url; SitePage(403, url, "") }))
        repeat(2) { assertNull(refusing.showtimes(place("Orchard 7", "420 G St, Davis, ON M5V 1A1", "CA"), zone, now)) }
        assertEquals(1, asked.size)
    }

    private val germanPage = """
        <div class="day">Mo. 1. März</div><div class="day">Di. 2. März</div>
        <div class="mp"><img src="/p.jpg" /></div><div class="row"><div class="mt"><h2><a href="/programm?stadt=Musterstadt&amp;film=X">Papierboote</a>
        (<a data-k="bild" data-v="3D">3D</a>, <a data-k="ton" data-v="DolbyAtmos">DolbyAtmos</a>)</h2></div><p class="e"></p>
        <div class="c"><a data-k="kino" data-v="Lichtspiele Muster">Lichtspiele Muster</a><div>Ahornstrasse 4-6 • <a data-k="bezirk">Mitte</a></div></div>
        <p><a href="https://tickets.example/1" style="left:1px;">12:45</a><a style="left:2px;">20:00</a></p><p></p>
        <div class="c"><a data-k="kino" data-v="Kino Zwei">Kino Zwei</a><div>Birkenweg 2</div></div><p></p><p><a href="https://tickets.example/2">18:00</a></p></div>
    """

    @Test fun `the German grid gives one cinema its own columns, matched by street`() {
        val url = "https://allekinos.de/programm?stadt=Musterstadt"
        val found = sites(mapOf(url to germanPage))
            .showtimes(place("Lichtspiele Muster Musterstadt", "Ahornstr. 4, 12345 Musterstadt, Germany", "DE"), zone, now)!!
        assertEquals("allekinos.de", found.source)
        val format = found.days.single().films.single().formats.single()
        assertEquals("3D Atmos", format.label)
        assertEquals(listOf("https://tickets.example/1", url), format.times.map { it.url })
        assertNull(sites(mapOf(url to germanPage)).showtimes(place("Lichtspiele Muster", "Ulmenweg 4, 12345 Musterstadt", "DE"), zone, now))
    }

    @Test fun `the Dutch page is one cinema, placed by its map`() {
        val list = "https://www.filmladder.nl/den-bosch/bioscopen"
        val page = "https://www.filmladder.nl/bioscoop/luxor-den-bosch"
        val pages = mapOf(
            list to """<li><a title="Scroll naar Luxor" href="#luxor-den-bosch">Luxor</a></li>""",
            page to """
                <h4><a class="movie-link text-link" title="Paper Boats" href="/f">Paper Boats <span><sup style="x">3D</sup></span></a></h4>
                <div itemprop="startDate" content="2027-03-01T13:20:00+01:00"><a class="ticket" href="https://www.filmladder.nl/kaartjes/1">13:20</a></div>
                <h4><a class="movie-link text-link" title="Kites" href="/g">Kites <span><sup>2D</sup></span></a></h4>
                <div itemprop="startDate" content="2027-03-02T20:40:00+01:00"></div>
                <script>var map = L.map('map').setView([38.5450, -121.7405], 17);</script>
            """,
        )
        val found = sites(pages).showtimes(place("Luxor", "Markt 1, 5211 AB 's-Hertogenbosch", "NL"), zone, now)!!
        val films = found.days.flatMap { it.films }
        assertEquals(listOf("Paper Boats", "Kites"), films.map { it.title })
        assertEquals(listOf("3D", ""), films.map { it.formats.single().label })
        assertEquals(listOf("https://www.filmladder.nl/kaartjes/1", page), films.map { it.formats.single().times.single().url })
    }

    @Test fun `the town is read from Google's address and from open map data's`() {
        fun cc(a: String) = CinemaClockListing.town(a)
        assertEquals(Town("Davis", "ON"), cc("420 G St, Davis, ON M5V 1A1"))
        assertEquals(Town("Davis", "ON"), cc("420 G Street, Davis, Ontario, M5V 1A1, Canada"))
        assertEquals(Town("Davis", "BC"), cc("420 G Street, Davis, V5K 1A1"))
        assertNull(cc("420 G Street, Davis"))
        for (a in listOf("Ahornstr. 4, 12345 Musterstadt, Germany", "4 Ahornstrasse, Musterstadt, 12345", "4 Ahornstrasse, Musterstadt, Bayern, 12345, Deutschland", "4 Ahornstrasse, Musterstadt")) {
            assertEquals(a, "Musterstadt", AlleKinosListing.town(a)?.name)
        }
        assertEquals("Amsterdam", FilmladderListing.town("26 Reguliersbreestraat, Amsterdam, North Holland, 1017 CN, Netherlands")?.name)
        assertEquals("Köln", AlleKinosListing.town("4 Ahornstrasse, Cologne, North Rhine-Westphalia, 50672, Germany")?.name)
        assertNull(AlleKinosListing.town("Ahornstrasse 4"))
    }

    @Test fun `names match either way round, and a street is a number and a name`() {
        fun same(place: String, listed: String, chain: String = "") = ListingMatch.sameName(place, ListedTheater(listed, "u", chain = chain), "Davis")
        assertTrue(same("Cineplex Cinemas Yonge-Eglinton and VIP", "Cineplex Yonge-Eglinton & VIP"))
        assertTrue(same("Regal Davis Stonestown Galleria", "Regal Stonestown & RPX"))
        assertTrue(same("Regal Cinemas Davis", "Regal 10 Davis"))
        assertTrue(!same("AMC Metreon 16", "AMC Bay Street 16"))
        assertTrue(ListingMatch.sameStreet("600 Pine St Suite 400, Seattle, WA", "600 Pine S., - Ste. 400, Seattle, WA"))
        assertTrue(ListingMatch.sameStreet("3555 Highway 7, Vaughan, ON", "3555 Highway 7 West, Vaughan, ON"))
        assertTrue(!ListingMatch.sameStreet("600 Olive Way Suite 400", "600 Pine S., - Ste. 400"))
        assertTrue(!ListingMatch.sameStreet("Town Centre, Davis", "Town Centre, Davis"))
        assertEquals(LocalDate.of(2028, 1, 2), ListingText.dated(2, 1, LocalDate.of(2027, 12, 26)))
    }
}
