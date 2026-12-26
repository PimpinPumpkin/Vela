package app.vela.core.showtimes

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parser, policy and script contract against fixtures cut from the saved desktop pages. */
class ShowtimesTest {
    private fun fixture(name: String): String =
        checkNotNull(ShowtimesTest::class.java.getResource("/showtimes/$name")) { "missing fixture $name" }.readText()

    private fun place(name: String, category: String?, address: String? = null) = Place(
        id = "p1", name = name, location = LatLng(38.5449, -121.7405),
        category = category, address = address,
    )

    @Test fun `amc fixture parses two days with ordered formats`() {
        val m = ShowtimesJson.parse(fixture("showtimes-amc-2d.json"), nowSec = 1L)
        assertNotNull(m)
        m!!
        assertEquals("AMC Metreon 16", m.theaterName)
        assertEquals("All times are in PT", m.timeZoneNote)
        assertEquals(listOf("Mon, Nov 30", "Tue, Dec 1"), m.days.map { it.dateLabel })
        val first = m.days.first().films.first()
        assertEquals("The Hunger Games: Sunrise on the Reaping", first.title)
        assertEquals("/g/11zzxq100n", first.filmId)
        // Premium first, Standard last.
        assertEquals(
            listOf("Dolby Cinema", "ScreenX", "AMC Prime", "3D", "Standard"),
            first.formats.map { it.label },
        )
        assertEquals(
            listOf(FormatKind.DOLBY, FormatKind.SCREENX, FormatKind.LARGE_FORMAT, FormatKind.THREE_D, FormatKind.STANDARD),
            first.formats.map { it.kind },
        )
        val std = first.formats.last()
        assertEquals(listOf(1796048100L, 1796050800L, 1796064300L, 1796073300L), std.times.map { it.epochSeconds })
        assertTrue(std.times.none { it.past })
        assertTrue(m.totalTimes > 10)
        assertEquals(3, m.allFilms().size)
    }

    @Test fun `past times are kept but flagged`() {
        val m = ShowtimesJson.parse(fixture("showtimes-amc-2d.json"), nowSec = 1796050801L)!!
        val std = m.days.first().films.first().formats.last()
        assertEquals(listOf(true, true, false, false), std.times.map { it.past })
        // A day anchor is the day's earliest showtime.
        assertEquals(1796037300L, m.days.first().date)
    }

    @Test fun `cineplex fixture normalizes premium formats and tags`() {
        val m = ShowtimesJson.parse(fixture("showtimes-cineplex-1d.json"), nowSec = 1L)!!
        assertEquals("Cineplex Cinemas Yonge-Dundas and VIP", m.theaterName)
        val hexed = m.days.single().films.first { it.title == "Hexed" }
        val kinds = hexed.formats.associate { it.label to it.kind }
        assertEquals(FormatKind.FOUR_DX, kinds["4DX"])
        assertEquals(FormatKind.DBOX, kinds["DBOX UltraAVX"])
        assertEquals(FormatKind.LARGE_FORMAT, kinds["UltraAVX"])
        assertEquals(FormatKind.THREE_D, kinds["3D"])
        assertEquals(FormatKind.STANDARD, kinds["Standard"])
        assertTrue("UltraAVX" in hexed.formats.first { it.label == "DBOX UltraAVX" }.tags)
        // 4DX before large format before 3D before D-BOX before Standard.
        assertEquals(
            listOf("4DX", "UltraAVX", "3D", "DBOX UltraAVX", "Standard"),
            hexed.formats.map { it.label },
        )
        val hunger = m.days.single().films.first { it.title.startsWith("The Hunger Games") }
        assertEquals(
            listOf("IMAX", "3D 4DX", "3D", "VIP", "Standard"),
            hunger.formats.map { it.label },
        )
        assertTrue("3D" in hunger.formats.first { it.label == "3D 4DX" }.tags)
        val focker = m.days.single().films.first { it.title == "Focker In-Law" }
        assertEquals(FormatKind.VIP, focker.formats.first { it.label == "VIP" }.kind)
    }

    @Test fun `bfi thin panel parses`() {
        val m = ShowtimesJson.parse(fixture("showtimes-bfi-1d.json"), nowSec = 1L)!!
        assertEquals("BFI IMAX", m.theaterName)
        assertEquals("All times are in United Kingdom Time", m.timeZoneNote)
        assertEquals(1, m.days.single().films.size)
        val f = m.days.single().films.single()
        assertEquals(FormatKind.IMAX, f.formats.single().kind)
    }

    @Test fun `empty panel yields null never an empty model`() {
        assertNull(ShowtimesJson.parse(fixture("showtimes-empty.json"), nowSec = 1L))
        assertNull(ShowtimesJson.parse("", nowSec = 1L))
        assertNull(ShowtimesJson.parse("null", nowSec = 1L))
        assertNull(ShowtimesJson.parse("not json", nowSec = 1L))
        // A day with no films is dropped; no days left means null.
        assertNull(
            ShowtimesJson.parse(
                """{"theater":"X","tz":null,"days":[{"date":"Mon","theater":"X","films":[]}]}""",
                nowSec = 1L,
            ),
        )
    }

    @Test fun `unknown labels are kept verbatim as other before standard`() {
        assertEquals(FormatKind.OTHER, FormatKinds.normalize("Mystery Vision").kind)
        // Bare Atmos is Dolby's object sound (TOHO panel label): a DOLBY badge, not OTHER.
        assertEquals(FormatKind.DOLBY, FormatKinds.normalize("Atmos 360").kind)
        assertEquals(FormatKind.OTHER, FormatKinds.normalize("English subtitles").kind)
        assertTrue("Subtitles" in FormatKinds.normalize("English subtitles").tags)
        assertTrue("Dubbed" in FormatKinds.normalize("Hindi Dubbed").tags)
        assertEquals(FormatKind.IMAX, FormatKinds.normalize("IMAX 3D").kind)
        assertTrue("3D" in FormatKinds.normalize("IMAX 3D").tags)
        assertTrue("Laser" in FormatKinds.normalize("IMAX-L").tags)
        assertTrue("Laser" in FormatKinds.normalize("IMAX with Laser").tags)
        assertTrue("3D" in FormatKinds.normalize("3D 4DX").tags)
        assertEquals(FormatKind.THREE_D, FormatKinds.normalize("RealD 3D").kind)
        assertEquals(FormatKind.DOLBY, FormatKinds.normalize("Dolby Atmos").kind)
        assertEquals(FormatKind.FOUR_DX, FormatKinds.normalize("MX4D").kind)
        assertEquals(FormatKind.LARGE_FORMAT, FormatKinds.normalize("AMC Prime").kind)
        assertTrue(FormatKinds.rank(FormatKind.OTHER) < FormatKinds.rank(FormatKind.STANDARD))
        val m = ShowtimesJson.parse(
            """{"theater":"X","tz":null,"days":[{"date":"Mon","theater":"X","films":[
              |{"name":"F","title":"F","id":"1","link":"","formats":[
              |{"label":"Standard","times":[{"epoch":10,"label":"t"}]},
              |{"label":"Mystery Vision","times":[{"epoch":11,"label":"t"}]}]}]}]}""".trimMargin(),
            nowSec = 1L,
        )!!
        assertEquals(listOf("Mystery Vision", "Standard"), m.days.single().films.single().formats.map { it.label })
    }

    @Test fun `applies to theaters only`() {
        assertTrue(ShowtimesPolicy.appliesTo(place("AMC Metreon 16", "Movie theater")))
        assertTrue(ShowtimesPolicy.appliesTo(place("BFI IMAX", "IMAX theater")))
        assertTrue(ShowtimesPolicy.appliesTo(place("X", "Drive-in movie theater")))
        assertTrue(ShowtimesPolicy.appliesTo(place("Y", "Cinema")))
        assertFalse(ShowtimesPolicy.appliesTo(place("Cafe", "Cafe")))
        assertFalse(ShowtimesPolicy.appliesTo(place("Cafe", null)))
    }

    @Test fun `city comes from the address the place already carries`() {
        assertEquals("San Francisco", ShowtimesPolicy.cityOf("135 4th St, San Francisco, CA 94103"))
        assertEquals("Davis", ShowtimesPolicy.cityOf("123 Main St, Davis, CA 95616"))
        assertEquals("Sacramento", ShowtimesPolicy.cityOf("1100 Capitol Mall, Sacramento, CA 95814, USA"))
        assertEquals("Davis", ShowtimesPolicy.cityOf("Davis, CA"))
        assertEquals("London", ShowtimesPolicy.cityOf("South Bank, London, UK"))
        // City glued to the postcode reads as a region: null, never a wrong city.
        assertNull(ShowtimesPolicy.cityOf("Belvedere Rd, London SE1 8XX, UK"))
        assertNull(ShowtimesPolicy.cityOf("239 G St"))
        assertNull(ShowtimesPolicy.cityOf(null))
    }

    @Test fun `short names gain the city, long names stand alone`() {
        assertEquals(
            "BFI IMAX London",
            ShowtimesPolicy.queryFor("BFI IMAX", "South Bank, London, UK"),
        )
        assertEquals("AMC Metreon 16", ShowtimesPolicy.queryFor("AMC Metreon 16", "135 4th St, San Francisco, CA 94103"))
        assertEquals("Regal Davis", ShowtimesPolicy.queryFor("Regal Davis", null))
    }

    @Test fun `a different theater panel is rejected`() {
        assertTrue(ShowtimesPolicy.nameMatches("AMC Metreon 16", "AMC Metreon 16"))
        assertTrue(ShowtimesPolicy.nameMatches("Cineplex Yonge-Dundas", "Cineplex Cinemas Yonge-Dundas and VIP"))
        assertFalse(ShowtimesPolicy.nameMatches("AMC Kabuki 8", "AMC Metreon 16"))
        assertFalse(ShowtimesPolicy.nameMatches("AMC Metreon 16", null))
        assertFalse(ShowtimesPolicy.nameMatches("", "AMC Metreon 16"))
    }

    @Test fun `script keeps the measured selectors and fills its placeholders`() {
        for (s in listOf("data-date", "data-theater-name", "data-movie-name", "data-sk", "lr_c_vn", "lr_c_tz_msg", "VelaBridge")) {
            assertTrue("script misses $s", s in ShowtimesScript.SCRIPT)
        }
        val rendered = ShowtimesScript.render("\"https://x/\"", "\"7\"")
        assertTrue("\"https://x/\"" in rendered)
        assertTrue("\"7\"" in rendered)
        assertTrue("VelaBridge" in rendered)
    }

    @Test fun `a film is listed once whatever days it plays`() {
        assertEquals(3, ShowtimesJson.parse(fixture("showtimes-amc-2d.json"), nowSec = 1L)!!.allFilms().size)
    }
}
