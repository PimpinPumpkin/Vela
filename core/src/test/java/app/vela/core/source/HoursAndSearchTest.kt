package app.vela.core.source

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.source.SourceHealth.Site as Source
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.util.Locale

/** The four directories for opening hours and ArcGIS's search, on recorded replies cut to size (the Canadian ones name invented shops), damaged ones and refusals. */
class HoursAndSearchTest {
    @get:Rule val tmp = TemporaryFolder()
    private val home = Locale.getDefault()
    private var now = Instant.parse("2026-12-22T18:00:00Z").toEpochMilli()
    private val asked = ArrayList<String>()

    @Before fun fresh() { SourceHealth.reset(); Locale.setDefault(Locale.US) }
    @After fun back() = Locale.setDefault(home)

    private fun res(name: String) = checkNotNull(javaClass.getResource("/source/$name")) { name }.readText()
    private val walls by lazy { listOf(res("wall_cloudflare.html"), res("wall_datadome.html"), "<html><title>Sign in</title><input type=\"password\">") }

    /** [find] and [page] are the saved replies (one request only at Openingstijden.nl), [week] the hours of Tuesday and Sunday a person reads there. */
    private inner class Shop(val key: String, val find: String?, val page: String, name: String, lat: Double, lng: Double, address: String, phone: String?, val week: List<String>?) {
        val place = Place("p", name, LatLng(lat, lng), category = "Shop", address = address, phone = phone)
        fun hours(find: String? = this.find?.let { res("hours/$it.html") }, page: String = res("hours/${this.page}.html"), place: Place = this.place): List<String>? = runBlocking {
            SourceHealth.reset(); asked.clear()
            val http = SourceHttp { url, _ -> asked += url; SourceAnswer.Page(200, "", if (find != null && asked.size == 1) find else page) }
            PlaceSources(http, tmp.newFolder(), { now }, { Calibration.DEFAULT }).details(SourceAsk(place, setOf(SourceNeed.HOURS), true) { it == key }).toList().singleOrNull()?.hours
        }
    }

    private val shops = listOf(
        Shop("gelbeseiten", "gs_olymp_find", "gs_olymp", "Kleiner Olymp", 53.07231, 8.8096, "Hinter der Holzpforte 20, 28195 Bremen, Germany", "+49 421 326667", listOf("Tuesday: 12:30 PM–11:30 PM", "Sunday: 12:30 PM–11:30 PM")),
        Shop("gelbeseiten", "gs_viertel_find", "gs_viertel", "Restaurant Flüsseviertel", 53.0672, 8.7881, "Donaustraße 101, 28199 Bremen", null, listOf("Tuesday: 5:30 PM–11 PM", "Sunday: Closed")),
        Shop("gelbeseiten", "gs_hunkemoeller_find", "gs_hunkemoeller", "Hunkemöller", 52.3741, 9.7376, "Große Packhofstraße 15-16, 30159 Hannover", null, listOf("Tuesday: 10 AM–8 PM", "Sunday: Closed")),
        Shop("yellowpages", "yp_element_find", "yp_element", "Harbor Element", 43.656982, -79.403173, "1221 Queen St W, Toronto, ON M5V 1A1, Canada", "+1 416-555-0188", listOf("Tuesday: 11 AM–6 PM", "Sunday: 12 PM–5 PM")),
        Shop("yellowpages", "yp_lantern_find", "yp_lantern", "Lantern Karaoke & Bar", 43.652830, -79.388410, "512 Bloor St W, Toronto, Ontario, M5S", null, listOf("Tuesday: 5 PM–2 AM", "Sunday: 5 PM–2 AM")),
        // Monday 0:00 to 23:59 at a hair salon: "by appointment", so the week is not known.
        Shop("yellowpages", "yp_cedar_find", "yp_cedar", "Cedar Hair Design", 43.643929, -79.383718, "1410 King St W, Toronto, ON M5V 1A1, Canada", "+1 416-555-0197", null),
        Shop("localch", "ch_mauro_find", "ch_mauro", "Mauro Traiteur", 46.52105, 6.6389, "Rue de l'Ancienne-Douane 4, 1003 Lausanne, Switzerland", "+41 21 323 16 67", listOf("Tuesday: 9:30 AM–7 PM", "Sunday: Closed")),
        Shop("localch", "ch_luna_find", "ch_luna", "Cosmetic Luna", 46.9478, 7.4471, "Marktgasse 5, 3011 Bern", "+41 79 562 69 64", listOf("Tuesday: Closed", "Sunday: Closed")),
        Shop("localch", "ch_coop_find", "ch_coop", "Coop", 46.5294, 6.6304, "Rue de la Pontaise 14, 1018 Lausanne", "+41 21 333 51 90", null), // hours the site guessed itself
        Shop("openingstijden", null, "nl_suitable", "Suitable Utrecht", 52.0911, 5.1204, "Vismarkt 11, 3511 KS Utrecht, Netherlands", null, listOf("Tuesday: 10 AM–6 PM", "Sunday: 12 PM–5 PM")),
        Shop("openingstijden", null, "nl_vanlier", "Van Lier", 52.0911, 5.1199, "Choorstraat 16, 3511 KM Utrecht", "+31 30 232 1950", listOf("Tuesday: 10 AM–6 PM", "Sunday: 12 PM–5 PM")),
        Shop("openingstijden", null, "nl_ah", "Albert Heijn", 53.2154, 6.5702, "Gedempte Zuiderdiep 14, 9711 HG Groningen", null, listOf("Tuesday: 8 AM–10 PM", "Sunday: 12 PM–10 PM")),
    )
    private fun shop(page: String) = shops.first { it.page == page }

    @Test fun `every directory gives the week a person reads there, or none it is not sure of`() {
        for (s in shops) assertEquals(s.page, s.week, s.hours()?.let { h -> assertEquals(7, h.size); listOf(h[1], h[6]) })
        val ah = shop("nl_ah")
        assertEquals("Friday: Closed", ah.hours()!![4]) // 25 December
        assertEquals(listOf("https://www.openingstijden.nl/Albert-Heijn/Groningen/Gedempte-Zuiderdiep-14/"), asked)
        now = Instant.parse("2026-12-27T12:00:00Z").toEpochMilli() // the Sunday after: Friday is the next one, not Christmas any more
        assertEquals("Friday: 12 PM–8 PM", ah.hours()!![4])
        shop("nl_suitable").hours()
        assertEquals(listOf("https://www.openingstijden.nl/Suitable/Utrecht/Vismarkt-11/"), asked) // the town is not part of the name there
        shop("ch_mauro").hours()
        assertTrue(asked.toString(), asked[0].endsWith("what=0213231667") && asked[1].endsWith("81IXPYLu6Mj4e9N51uZAZA"))
    }

    @Test fun `another branch, another country and an unknown shop give nothing`() {
        val h = shop("gs_hunkemoeller")
        assertEquals(null, h.hours(place = h.place.copy(address = "Ernst-August-Platz 2, 30159 Hannover", location = LatLng(52.3767, 9.7410)))) // its own row, but the page of the other
        assertEquals(null, h.hours(place = h.place.copy(address = "Karmarschstraße 1, 30159 Hannover")))
        assertEquals(1, asked.size) // no row fits: no page is asked for
        val m = shop("yp_element")
        assertEquals(null, m.hours(place = m.place.copy(location = LatLng(43.684600, -79.442400), address = "1 Other Rd NW, Toronto, ON M5V 1A1", phone = null)))
        assertEquals(null, shop("nl_suitable").hours(page = res("hours/nl_unknown.html")))
        assertEquals(null, shop("nl_vanlier").hours(page = res("hours/nl_suitable.html")))
        h.hours(place = h.place.copy(location = LatLng(48.8566, 2.3522), address = "1 Rue de Rivoli, 75004 Paris"))
        assertEquals("a French postal code is no German one", emptyList<String>(), asked)
        shop("ch_mauro").let { it.hours(place = it.place.copy(phone = null)) }
        assertEquals("nothing to look it up by", emptyList<String>(), asked)
    }

    @Test fun `a damaged page gives the same week or none`() {
        for (s in shops) {
            val whole = s.hours(); val page = res("hours/${s.page}.html"); val find = s.find?.let { res("hours/$it.html") }
            fun same(what: String, h: List<String>?) = assertTrue("${s.page} $what: $h", h == null || h == whole)
            for (i in 0..19) { same("cut at $i/20", s.hours(page = page.take(page.length * i / 20))); find?.let { same("list cut at $i/20", s.hours(find = it.take(it.length * i / 20))) } }
            val names = SourceDefaults.ALL.getValue(s.key).values.flatMap { it.split('|', ',') }.map { it.substringAfterLast('.') }.filter { it.matches(Regex("[A-Za-z_@]+")) } + listOf("opens", "closes", "dayOfWeek")
            for (n in names.toSet()) {
                fun renamed(t: String) = t.replace("\"$n\":", "\"new_$n\":").replace("\\\"$n\\\":", "\\\"new_$n\\\":")
                same("without $n", s.hours(find?.let(::renamed), renamed(page)))
            }
        }
        val o = shop("gs_olymp")
        assertEquals("the two readings disagree", null, o.hours(page = res("hours/gs_olymp.html").replace("\"Mo 12:30-23:30\"", "\"Mo 11:30-23:30\"")))
        assertEquals(null, shop("yp_lantern").hours(page = res("hours/yp_lantern.html").replace("Sa 5:00pm-2:00am", "Sa 5:00pm-1:00am")))
    }

    @Test fun `a refusal pauses a directory at once, an empty page counts as one failure`() {
        for (s in shops) for ((body, paused) in walls.map { it to true } + listOf("", "{}", "<html>Hello</html>").map { it to false }) {
            assertEquals(null, s.hours(find = body, page = body))
            assertEquals("${s.key}: ${body.take(60)}", !paused, SourceHealth.canTry(PlaceSources.READERS.first { it.key == s.key }.breaker, now))
        }
    }

    private fun search(on: Boolean = true, reply: (String) -> String) =
        SearchSources({ url, _ -> asked += url; SourceAnswer.Page(200, "", reply(url)) }, tmp.newFolder(), { now }, { Calibration.DEFAULT }).also { it.enabled = { _ -> on } }
    private fun find(file: String, text: String, near: LatLng? = null) = runBlocking { search { res("search/$file.json") }.search(text, near) }

    @Test fun `a typed text becomes places with a position, each once`() = runBlocking {
        val s = search { url -> res("search/" + if ("/suggest?" in url) "suggest_orsay.json" else if ("M9MzY5NzYxMjQj" in url) "orsay_1.json" else "orsay_2.json") }
        val rows = s.suggest("musee d or", LatLng(48.8612, 2.3364))
        assertEquals(listOf("Musée d'Orsay"), rows.map { it.name }) // "Musee d'Orsay, Paris" is the same place 60 m off
        assertEquals(listOf<Any?>("Museum", "+33 1 40494814", "https://www.musee-orsay.fr"), rows[0].let { listOf(it.category, it.phone, it.website) })
        assertTrue(rows[0].address!!, rows[0].address!!.startsWith("62 Rue de Lille, 75007") && rows[0].address!!.endsWith(", France"))
        assertEquals("one question, three positions", 4, asked.size)
        assertTrue("about a kilometer is enough to lean on: ${asked[0]}", "location=2.34,48.86&" in asked[0])
        // A position that comes back for another name is not taken.
        assertEquals(emptyList<Place>(), search { url -> res("search/" + if ("/suggest?" in url) "suggest_orsay.json" else "find_starbucks.json") }.suggest("musee d or", null))
    }

    @Test fun `a finished text gives what carries every word of it`() {
        val downing = find("find_downing", "10 downing st", LatLng(51.5, -0.12))
        assertEquals(listOf(51.503, 52.204, 30.333), downing.map { Math.round(it.location.lat * 1000) / 1000.0 }) // London once; "Ten Downing Street, Street No 1" is another
        assertEquals("streets called Gouttes d'Or", emptyList<Place>(), find("find_orsay", "musee d or"))
        assertEquals("a shop \"Toko Sky\"", emptyList<Place>(), find("find_tokyo", "tokyo sky"))
        assertEquals(listOf("Friedrichstraße 43", "Friedrichstraße 43"), find("find_friedrich", "friedrichstr 43 berl").map { it.name }) // two streets of that name, no Joachim-Friedrich-Straße
        assertEquals("Avenida Paulista 1500" to "Address", find("find_paulista", "av paulista 1500")[0].let { it.name to it.category })
        assertEquals(6, find("find_starbucks", "starbucks").size)
        assertEquals("LS6 2AB" to "Postal code", find("find_leeds", "LS6 2AB").single().let { it.name to it.category })
    }

    @Test fun `a point gets its street address, a shop's name or a square is none`() = runBlocking {
        fun at(file: String, lat: Double, lng: Double) = runBlocking { search { res("search/$file.json") }.reverse(LatLng(lat, lng), "en") }
        assertEquals("127 Queen St W, Toronto, Ontario M5H 2M5, Canada", at("reverse_toronto", 43.651100, -79.377400)!!.address)
        assertEquals("11Bis Rue du Colisée, Paris, Île-de-France 75008, France", at("reverse_paris", 48.8708, 2.3075)!!.address)
        assertEquals("George Street, Sydney, New South Wales 2000, Australia", at("reverse_sydney", -33.8737, 151.2069)!!.address)
        assertEquals(null, at("reverse_cairo", 30.0444, 31.2357))
        assertEquals("a point somewhere else", null, at("reverse_paris", 48.9, 2.3075))
        assertEquals(null, at("error400", 0.0, 0.0))
        assertEquals("nothing there is an answer", 0, SourceHealth.failuresOf(Source.ARCGIS))
    }

    @Test fun `damaged replies, refusals and the switch give nothing, a missing key pauses it`() = runBlocking {
        val whole = res("search/find_downing.json"); val all = find("find_downing", "10 downing st").toSet()
        for (i in 0..19) assertTrue(all.containsAll(search { whole.take(whole.length * i / 20) }.also { SourceHealth.reset() }.search("10 downing st", null)))
        for (n in listOf("candidates", "location", "extent", "score", "attributes", "Place_addr")) assertEquals(n, emptyList<Place>(), search { whole.replace("\"$n\":", "\"new\":") }.also { SourceHealth.reset() }.search("10 downing st", null))
        for (wall in walls) {
            SourceHealth.reset()
            assertEquals(emptyList<Place>(), search { wall }.search("10 downing st", null))
            assertTrue(!SourceHealth.canTry(Source.ARCGIS, now))
        }
        SourceHealth.reset()
        repeat(3) { search { "{\"error\":{\"code\":498,\"message\":\"Invalid Token\",\"details\":[]}}" }.search("10 downing st", null) }
        assertTrue(!SourceHealth.canTry(Source.ARCGIS, now))
        SourceHealth.reset(); asked.clear()
        assertEquals(emptyList<Place>(), search(on = false) { whole }.search("10 downing st", null))
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun `a register speaks only when every license of the shop has ended`() {
        val web = SourceHttp { url, _ -> SourceAnswer.Page(200, "", res(if ("data.sfgov.org" in url) "live/closed_us.json" else "live/closed_ca.json")) }
        fun gone(name: String, lat: Double, lng: Double, change: (String) -> String = { it }) = runBlocking {
            SourceHealth.reset()
            LiveSources({ url, call -> (web.get(url, call) as SourceAnswer.Page).let { SourceAnswer.Page(200, "", change(it.body)) } }, tmp.newFolder(), { now }, { Calibration.DEFAULT })
                .closedBy(Place("p", name, LatLng(lat, lng))) { true }
        }
        assertEquals("City of Vancouver licenses", gone("Roundel Cafe", 49.2814, -123.0554))
        assertEquals(null, gone("Shoppers Drug Mart 2245", 49.2834, -123.1221)) // the old owner's license ended, the new one's runs
        assertEquals(null, gone("Philz Coffee", 37.7648, -122.4013))
        assertEquals("San Francisco business register", gone("Starbucks Coffee 52861", 37.7887, -122.4036))
        assertEquals(null, gone("Starbucks Coffee 52861", 37.7887, -122.4036) { it.replace("2021-04-19", "2205-04-19") }) // their way to say "no end"
        assertEquals(null, gone("Starbucks Coffee 52861", 37.7887, -122.4036) { it.replace("location_end_date", "ended") })
        assertEquals(null, gone("Roundel Cafe", 49.2814, -123.0554) { it.take(it.length / 2) })
    }
}
