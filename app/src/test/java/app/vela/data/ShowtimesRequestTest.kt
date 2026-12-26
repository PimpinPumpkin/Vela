package app.vela.data

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** How often Google is asked: once per theater, and not at all for half an hour after it refuses. */
class ShowtimesRequestTest {
    private val panel = checkNotNull(ShowtimesRequestTest::class.java.getResource("/showtimes/showtimes-amc-2d.json")).readText()
    private val asked = ArrayList<String>()
    private var now = 1_700_000_000_000L

    private fun repo(answer: (String) -> String?): ShowtimesRepository =
        ShowtimesRepository().also { r ->
            r.nowMs = { now }
            r.pageFetch = { _, q -> asked += q; answer(q) }
        }

    private fun cinema(addr: String?, id: String = "t1") =
        Place(id = id, name = "AMC Metreon 16", location = LatLng(37.78, -122.40), category = "Movie theater", address = addr)

    @Test fun `the one ask carries the city, and a miss is not asked again`() = runBlocking {
        val r = repo { "null" }
        assertNull(r.load(cinema("135 4th St, San Francisco, CA 94103")))
        assertNull(r.load(cinema("239 G St", id = "t2")))
        assertEquals(listOf("AMC Metreon 16 San Francisco", "AMC Metreon 16"), asked)
    }

    @Test fun `after a refusal no theater is asked for half an hour, a restart included`() = runBlocking {
        var reply = """{"theater":null,"days":[],"diag":{"first":{"status":429,"sorry":true,"bytes":3400}},"found":{"days":0}}"""
        var stored = 0L
        fun kept() = repo { reply }.also { r -> r.readHeld = { stored }; r.writeHeld = { stored = it } }
        assertNull(kept().load(cinema(null)))
        reply = panel
        now += 29 * 60 * 1_000L
        val restarted = kept()
        assertNull(restarted.load(cinema(null, id = "t2")))
        assertEquals(1, asked.size)
        now += 2 * 60 * 1_000L
        assertNotNull(restarted.load(cinema(null, id = "t3")))
        assertEquals(2, asked.size)
    }

    @Test fun `a theater Google gave nothing for is not asked again for half an hour`() = runBlocking {
        val r = repo { "null" }
        r.load(cinema(null))
        r.load(cinema(null))
        assertEquals(1, asked.size)
        now += 31 * 60 * 1_000L
        r.load(cinema(null))
        assertEquals(2, asked.size)
    }

    @Test fun `a refusal of another hidden page holds showtimes too`() = runBlocking {
        val pause = app.vela.web.GooglePagePause()
        val r = repo { panel }.also { it.usePause(pause) }
        pause.refused(now)
        assertNull(r.load(cinema(null)))
        assertEquals(0, asked.size)
    }

    @Test fun `a place only its name calls a cinema asks its own site, once, and never Google`() = runBlocking {
        var pages = 0
        val r = repo { panel }.also { r ->
            r.site = app.vela.core.showtimes.TheaterSite({ url -> pages++; app.vela.core.showtimes.SitePage(200, url, "<p>no screenings</p>") })
        }
        val house = Place(id = "h", name = "Orchard Film House", location = LatLng(38.54, -121.74), category = "Non-profit organization", website = "https://www.orchard.example/")
        assertNull(r.load(house))
        val first = pages
        assertNull(r.load(house))
        assertEquals(0, asked.size)
        assertEquals(first, pages)
        assertNull(r.load(house.copy(id = "m", name = "Orchard Market")))
        assertEquals(first, pages)
    }

}
