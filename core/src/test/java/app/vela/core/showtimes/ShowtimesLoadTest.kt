package app.vela.core.showtimes

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * sp-showload-1130: why the Showtimes tab never appeared on the phone.
 * Pins the Toronto pair, the brand-only rejection, the exact query, the desktop
 * agent and the shell/bytes contract cut from the saved pages.
 */
class ShowtimesLoadTest {
    private fun place(name: String, category: String?, address: String? = null) = Place(
        id = "p1", name = name, location = LatLng(43.6522, -79.3832),
        category = category, address = address,
    )

    @Test fun `toronto pair matches after dropping vip and movie`() {
        // Phone place "Cineplex Cinemas Yonge-Dundas" vs panel "Cineplex Cinemas Yonge-Dundas and VIP".
        assertTrue(
            ShowtimesPolicy.nameMatches(
                "Cineplex Cinemas Yonge-Dundas",
                "Cineplex Cinemas Yonge-Dundas and VIP",
            ),
        )
        assertTrue(
            ShowtimesPolicy.nameMatches(
                "Cineplex Cinemas Yonge-Dundas and VIP",
                "Cineplex Cinemas Yonge-Dundas",
            ),
        )
        // Generic movie/vip tokens never decide the match.
        assertTrue(
            ShowtimesPolicy.nameMatches(
                "Cineplex Cinemas Yonge-Dundas VIP",
                "Cineplex Cinemas Yonge-Dundas",
            ),
        )
        assertTrue(
            ShowtimesPolicy.nameMatches(
                "Cineplex Movie Theatres Yonge-Dundas",
                "Cineplex Cinemas Yonge-Dundas and VIP",
            ),
        )
    }

    @Test fun `same brand other location is rejected`() {
        // Same brand, different locality: brand alone is not enough.
        assertFalse(
            ShowtimesPolicy.nameMatches(
                "Cineplex Cinemas Yonge-Dundas and VIP",
                "Cineplex Cinemas Scarborough",
            ),
        )
        assertFalse(
            ShowtimesPolicy.nameMatches(
                "Cineplex Cinemas Scarborough",
                "Cineplex Cinemas Yonge-Dundas and VIP",
            ),
        )
        // Brand-only place never matches a panel that adds a locality.
        assertFalse(ShowtimesPolicy.nameMatches("Cineplex", "Cineplex Yonge-Dundas"))
    }

    @Test fun `toronto query stands alone`() {
        // Long name: the repository asks for the name plus " showtimes", no city appended.
        // This is the exact URL the desktop fixture was fetched with.
        assertEquals(
            "Cineplex Cinemas Yonge-Dundas",
            ShowtimesPolicy.queryFor(
                "Cineplex Cinemas Yonge-Dundas",
                "10 Dundas St E, Toronto, ON M5B 2G9",
            ),
        )
    }

    @Test fun `the page is asked for as a desktop browser`() {
        // Only the desktop page has the panel.
        val ua = app.vela.core.VelaConfig.USER_AGENT
        assertTrue("desktop UA must be Windows Chrome, was: $ua", "Windows" in ua && "Chrome/" in ua)
        assertFalse("desktop UA must not be mobile", "Mobile" in ua || "Android" in ua)
    }

    @Test fun `script reports shell and bytes and asks once`() {
        for (s in listOf("data-date", "data-theater-name", "data-movie-name", "data-sk", "data-st", "lr_c_vn", "lr_c_tz_msg", "VelaBridge")) {
            assertTrue("script misses $s", s in ShowtimesScript.SCRIPT)
        }
        assertEquals("one request", 1, Regex("fetch\\(").findAll(ShowtimesScript.SCRIPT).count())
        assertTrue("shell flag missing", "\"shell\"" in ShowtimesScript.SCRIPT || "shell" in ShowtimesScript.SCRIPT)
        assertTrue("bytes flag missing", "bytes" in ShowtimesScript.SCRIPT)
    }

    @Test fun `parser ignores shell and bytes`() {
        // Bytes cut from the live shell probe (repro/eval-desktop.json: 94314, days 0).
        val raw = """{"theater":"Cineplex Cinemas Yonge-Dundas and VIP","tz":null,"shell":false,"bytes":2232535,"days":[
          |{"date":"Mon, Nov 30","theater":"Cineplex Cinemas Yonge-Dundas and VIP","films":[
          |{"name":"Hexed","title":"Hexed","id":"/g/1","link":"","formats":[
          |{"label":"Standard","times":[{"epoch":1796048100,"label":"2:15p.m."}]}]}]}]}""".trimMargin()
        val m = ShowtimesJson.parse(raw, nowSec = 1L)
        assertNotNull(m)
        m!!
        assertEquals("Cineplex Cinemas Yonge-Dundas and VIP", m.theaterName)
        assertEquals(1, m.days.size)
    }

    @Test fun `shell empty yields null`() {
        // Shell probe shape: the HTML carried no panel (days 0).
        assertNull(
            ShowtimesJson.parse(
                """{"theater":null,"tz":null,"shell":true,"bytes":94314,"days":[]}""",
                nowSec = 1L,
            ),
        )
    }

    // What the script's walk returns for a hand-made panel read by its data attributes.
    @Test fun `the walk of a made-up panel parses by format`() {
        val raw = checkNotNull(ShowtimesLoadTest::class.java.getResource("/showtimes/showtimes-attrs-1d.json")).readText()
        val m = ShowtimesJson.parse(raw, nowSec = 1L)!!
        assertEquals("Example Cinema 16", m.theaterName)
        assertEquals(listOf("IMAX" to 1798289100L, "Standard" to 1798294500L),
            m.days.single().films.single().formats.map { it.label to it.times.single().epochSeconds })
        assertEquals("Google", m.source)
    }

    @Test fun `applies to the phone theater category`() {
        assertTrue(ShowtimesPolicy.appliesTo(place("Cineplex Cinemas Yonge-Dundas", "Movie theater")))
        assertFalse(ShowtimesPolicy.appliesTo(place("Cineplex Cinemas Yonge-Dundas", null)))
    }
}
