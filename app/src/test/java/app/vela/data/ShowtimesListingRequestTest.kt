package app.vela.data

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.showtimes.SitePage
import app.vela.core.showtimes.TheaterSite
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When a cinema listing site is asked: after Google and the theater's own site, and behind its switch. */
class ShowtimesListingRequestTest {
    private val asked = ArrayList<String>()
    private var now = 1_700_000_000_000L
    private var on = true

    private val grid = """
        <div class="day">Mo. 1. Jan.</div>
        <div class="mp"></div><div class="row"><h2><a href="/f">Papierboote</a></h2>
        <div class="c"><a data-k="kino" data-v="Lichtspiele Muster">x</a><div>Ahornstrasse 4</div></div><p><a href="https://tickets.example/1">12:45</a></p></div>
    """

    private fun repo(own: String = "<p>nothing</p>") = ShowtimesRepository().also { r ->
        r.nowMs = { now }
        r.pageFetch = { _, _ -> "null" }
        r.listingsOn = { on }
        r.site = TheaterSite({ url ->
            asked += url
            SitePage(200, url, if ("allekinos" in url) grid else if ("orchard" in url) own else "")
        }, { now })
    }

    private val house = Place(
        id = "p1", name = "Lichtspiele Muster", location = LatLng(38.5449, -121.7405), category = "Movie theater",
        address = "Ahornstr. 4, 12345 Musterstadt", countryCode = "DE", website = "https://www.orchard.example/",
    )

    private fun listing() = asked.filter { "allekinos.de/programm" in it }

    @Test fun `asked after the theater's own site, and the answer is kept`() = runBlocking {
        val r = repo()
        assertEquals("allekinos.de", r.load(house)!!.source)
        assertEquals("https://www.orchard.example/", asked[1])
        r.load(house)
        assertEquals(1, listing().size)
    }

    @Test fun `not asked when the theater's own site has times, when switched off, or for a place only its name calls a cinema`() = runBlocking {
        val events = """<script type="application/ld+json">{"@type":"ScreeningEvent","name":"Kites","startDate":"2099-03-02T18:00"}</script>"""
        assertEquals("orchard.example", repo(events).load(house)!!.source)
        on = false
        assertNull(repo().load(house))
        on = true
        assertNull(repo().load(house.copy(name = "Orchard Film House", category = "Non-profit organization")))
        assertEquals(0, listing().size)
    }

    @Test fun `a theater the listing does not have is not asked again for half an hour`() = runBlocking {
        val r = repo()
        val other = house.copy(name = "Kino Nirgends")
        assertNull(r.load(other))
        assertNull(r.load(other))
        assertEquals(1, listing().size)
        now += 31 * 60 * 1_000L
        assertNull(r.load(other))
        assertEquals(2, listing().size)
    }
}
