package app.vela.data

import app.vela.core.data.LowDataMode
import app.vela.core.data.NoGoogle
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** What is asked for, what is kept, and whose showtimes are taken. */
class ShowtimesRepositoryTest {

    private fun fixture(name: String): String =
        checkNotNull(ShowtimesRepositoryTest::class.java.getResource("/showtimes/$name")) { "missing fixture $name" }.readText()

    private fun theater(name: String, address: String? = null, category: String? = "Movie theater") = Place(
        id = "p1", name = name, location = LatLng(38.5449, -121.7405), category = category, address = address,
    )

    private var now = 1_700_000_000_000L
    private var pageCalls = 0
    private var lastQuery: String? = null
    private var pageBody: String? = null

    private fun repo(): ShowtimesRepository = ShowtimesRepository().also { r ->
        r.nowMs = { now }
        r.pageFetch = { _, query -> pageCalls++; lastQuery = query; pageBody }
    }

    @Test fun `loads films and caches thirty minutes`() = runBlocking {
        pageBody = fixture("showtimes-amc-2d.json")
        val r = repo()
        val first = r.load(theater("AMC Metreon 16", "135 4th St, San Francisco, CA 94103"))
        assertNotNull(first)
        first!!
        assertEquals("AMC Metreon 16", first.theaterName)
        assertEquals(2, first.days.size)
        assertEquals(3, first.allFilms().size)
        assertEquals("AMC Metreon 16 San Francisco", lastQuery)
        assertEquals(1, pageCalls)
        now += 29 * 60 * 1_000L
        r.load(theater("AMC Metreon 16", "135 4th St, San Francisco, CA 94103"))
        assertEquals(1, pageCalls)
        now += 2 * 60 * 1_000L
        r.load(theater("AMC Metreon 16", "135 4th St, San Francisco, CA 94103"))
        assertEquals(2, pageCalls)
    }

    @Test fun `an empty answer is not kept as showtimes, and Google is not asked for it again at once`() = runBlocking {
        pageBody = ""
        val r = repo()
        val place = theater("Regal Davis", "420 G St, Davis, CA 95616")
        assertNull(r.load(place))
        assertNull(r.load(place))
        assertEquals(1, pageCalls)
        now += 31 * 60 * 1_000L
        pageBody = fixture("showtimes-amc-2d.json")
        assertNull(r.load(place)) // another theater's panel
        assertEquals(2, pageCalls)
    }

    @Test fun `a different theater panel is rejected and never cached`() = runBlocking {
        pageBody = fixture("showtimes-cineplex-1d.json")
        val r = repo()
        val place = theater("AMC Metreon 16", "135 4th St, San Francisco, CA 94103")
        assertNull(r.load(place))
        assertNull(r.load(place))
        assertEquals(1, pageCalls)
    }

    @Test fun `non-theaters and gated modes answer null without a fetch`() = runBlocking {
        val r = repo()
        assertNull(r.load(theater("Cafe", "123 Main St, Davis, CA 95616", "Cafe")))
        assertEquals(0, pageCalls)
        NoGoogle.enabled = true
        try {
            assertNull(r.load(theater("AMC Metreon 16")))
        } finally {
            NoGoogle.enabled = false
        }
        LowDataMode.enabled = true
        try {
            assertNull(r.load(theater("AMC Metreon 16")))
        } finally {
            LowDataMode.enabled = false
        }
        assertEquals(0, pageCalls)
    }

    private val ownSite = app.vela.core.showtimes.TheaterSite({ url ->
        app.vela.core.showtimes.SitePage(
            200, url,
            """<script type="application/ld+json">{"@type":"ScreeningEvent","name":"Paper Boats","startDate":"2099-03-02T18:00"}</script>""",
        )
    })

    private fun withSite(name: String) = theater(name).copy(website = "https://www.orchard.example/")

    @Test fun `the theater's own site answers only when Google's panel does not`() = runBlocking {
        val r = repo().also { it.site = ownSite }
        pageBody = fixture("showtimes-amc-2d.json")
        assertEquals("Google", r.load(withSite("AMC Metreon 16"))!!.source)
        pageBody = ""
        val own = r.load(withSite("Regal Davis").copy(id = "p2"))!!
        assertEquals("orchard.example", own.source)
        assertEquals(listOf("Paper Boats"), own.allFilms().map { it.title })
    }

    @Test fun `without Google only the theater's own site is read`() = runBlocking {
        val r = repo().also { it.site = ownSite }
        NoGoogle.enabled = true
        try {
            assertEquals("orchard.example", r.load(withSite("AMC Metreon 16"))!!.source)
        } finally {
            NoGoogle.enabled = false
        }
        assertEquals(0, pageCalls)
    }
}
