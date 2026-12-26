package app.vela.core.guide

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

private fun ll(name: String): String =
    checkNotNull(LaListeTest::class.java.getResource("/laliste/$name")) { "missing fixture $name" }.readText()

/** A JSON text as it sits inside a page script's string literal. */
private fun jsString(json: String): String = json.replace("\\", "\\\\").replace("\"", "\\\"")

class LaListeTest {
    private val paris = LaListe.parseCity(ll("city_paris.html"))!!
    private val tokyo = LaListe.parseCity(ll("city_tokyo.html"))!!
    private val sf = LaListe.parseCity(ll("city_sf.html"))!!
    private val ny = LaListe.parseCity(ll("city_ny.html"))!!

    // Pin positions of the fixtures (the page's own coordinates).
    private val guySavoy = 48.8567046 to 2.3391491
    private val ledoyen = 48.8661356 to 2.3163359
    private val abysse = 48.8662387 to 2.3164818
    private val plenitude = 48.8588971 to 2.3420459
    private val matsukawa = 35.6674621 to 139.7423903
    private val namba = 35.6741796 to 139.7593857
    private val ryugin = 35.6742704 to 139.7592781
    private val jiroGinza = 35.6727404 to 139.7639378
    private val jiroRoppongi = 35.6586978 to 139.7291446
    private val crenn = 37.7983315 to -122.4359605
    private val benu = 37.7855007 to -122.3990397
    private val perSe = 40.7682178 to -73.9828988
    private val masa = 40.7685526 to -73.9831866

    private fun pick(pins: LaListeCity, p: Pair<Double, Double>, vararg names: String) = LaListe.pick(names.toList(), p.first, p.second, pins.pins)

    // ---- the city table ----

    @Test fun `the shipped table has every city of the guide and each is its own slug`() {
        val t = LaListe.cities
        assertEquals(80, t.size)
        assertEquals(t.size, t.map { it.slug }.toSet().size)
        assertTrue(t.any { it.slug == "united-states/san-francisco" })
        assertTrue(t.all { LaListe.cityUrl(it.slug) != null })
        assertEquals("https://www.laliste.com/restaurants/france/paris", LaListe.cityUrl("france/paris"))
        assertNull(LaListe.cityUrl("france/paris/../../x"))
        assertNull(LaListe.cityUrl("paris"))
    }

    @Test fun `a place takes the nearest city within 40 km, else none`() {
        assertEquals("france/paris", LaListe.cityFor(48.8566, 2.3522)!!.slug)
        assertEquals("france/paris", LaListe.cityFor(48.8049, 2.1204)!!.slug) // Versailles, about 17 km out
        assertEquals("united-states/san-francisco", LaListe.cityFor(37.8044, -122.2712)!!.slug) // Oakland
        assertEquals("united-states/new-york", LaListe.cityFor(40.7128, -74.0060)!!.slug)
        assertEquals("japan/tokyo", LaListe.cityFor(35.6586, 139.7454)!!.slug)
        assertEquals("canada/toronto", LaListe.cityFor(43.6532, -79.3832)!!.slug)
        assertEquals("united-kingdom/london", LaListe.cityFor(51.5072, -0.1276)!!.slug)
        assertNull("Sacramento is 120 km from the Bay Area page", LaListe.cityFor(38.5816, -121.4944))
        assertNull(LaListe.cityFor(0.0, 0.0))
        assertNull(LaListe.cityFor(48.8566, 2.3522, emptyList()))
    }

    @Test fun `table lines parse and a bad line is skipped`() {
        val t = LaListe.parseCities("# note\nfrance/paris\t48.86\t2.35\nbad line\nfrance/lyon\tx\t4.8\n\nitaly/rome\t41.9\t12.5\n")
        assertEquals(listOf("france/paris", "italy/rome"), t.map { it.slug })
    }

    // ---- the city page ----

    @Test fun `a city page gives its restaurant pins and the edition year`() {
        assertEquals(8, paris.pins.size)
        assertEquals(2027, paris.year)
        val g = paris.pins.first { it.href == "/places/guy-savoy-paris-fr" }
        assertEquals("Guy Savoy", g.name)
        assertEquals(99.5, g.score, 1e-9)
        assertEquals("5p", g.crown)
        assertEquals(guySavoy.first, g.lat, 1e-9)
        assertEquals(guySavoy.second, g.lng, 1e-9)
        assertEquals(6, tokyo.pins.size)
        assertTrue("native names survive", tokyo.pins.any { it.name == "松川 - Matsukawa" })
        assertEquals(5, sf.pins.size)
        assertEquals(97.0, sf.pins.first { it.name == "Atelier Crenn" }.score, 1e-9)
        assertEquals(99.5, ny.pins.first { it.name == "Le Bernardin" }.score, 1e-9)
    }

    @Test fun `a restaurant the page lists without a position has no pin`() {
        // The Paris fixture lists "Alan Geeam" in its HTML list beside the 8 pins: the page's map has no position for it.
        assertTrue(ll("city_paris.html").contains("alan-geeam-paris-fr"))
        assertTrue(paris.pins.none { it.href.contains("alan-geeam") })
    }

    @Test fun `only restaurants are kept`() {
        val page = ll("city_sf.html").replaceFirst("\\\"kind\\\":\\\"restaurant\\\"", "\\\"kind\\\":\\\"pleasure\\\"")
        val c = LaListe.parseCity(page)!!
        assertEquals(4, c.pins.size)
        assertNull(c.pins.firstOrNull { it.name == "Atelier Crenn" })
    }

    @Test fun `a quote or an ampersand in a name survives the page's string escapes`() {
        val arr = """[{"name":"Chez \"Bob\" & Fils - L'Atelier","score":88.5,"crown":"3","href":"/places/chez-bob-paris-fr","kind":"restaurant","location":{"lat":48.85,"lng":2.35}}]"""
        val page = "<title>The best restaurants in Paris in 2027 | LaListe</title><script>self.__next_f.push([1,\"{\\\"pins\\\":" + jsString(arr).replace("&", "\\u0026") + "}\"])</script>"
        val c = LaListe.parseCity(page)!!
        assertEquals("Chez \"Bob\" & Fils - L'Atelier", c.pins.single().name)
    }

    @Test fun `a page with no pins array is a failure, an empty array is an empty city`() {
        assertNull(LaListe.parseCity("<html><body>The best restaurants</body></html>"))
        assertNull(LaListe.parseCity("<script>\"pins\":[1,2,3]</script>"))
        assertNull(LaListe.parseCity("<script>\"pins\":[{\"name\":\"x\"</script>"))
        assertTrue(LaListe.parseCity("<title>x 2027</title><script>\"pins\":[]</script>")!!.pins.isEmpty())
    }

    @Test fun `a pin with a bad score, page or position is dropped`() {
        val arr = """[{"name":"A","score":0,"crown":"3","href":"/places/a","kind":"restaurant","location":{"lat":1.0,"lng":2.0}},""" +
            """{"name":"B","score":90,"crown":"3","href":"https://evil.example/x","kind":"restaurant","location":{"lat":1.0,"lng":2.0}},""" +
            """{"name":"C","score":90,"crown":"3","href":"/places/c","kind":"restaurant","location":{"lat":99.0,"lng":2.0}},""" +
            """{"name":"D","score":90,"crown":"","href":"/places/d","kind":"restaurant","location":{"lat":1.0,"lng":2.0}}]"""
        val c = LaListe.parseCity("<script>\"pins\":$arr</script>")!!
        assertEquals(listOf("D"), c.pins.map { it.name })
    }

    @Test fun `the year comes from the title, else the publish year, else none`() {
        assertEquals(2027, LaListe.yearOf("<title>The best restaurants in Paris in 2027 | LaListe</title>"))
        assertEquals(2026, LaListe.yearOf("<title>Paris | LaListe</title>{\"datePublished\":\"2026\"}"))
        assertNull(LaListe.yearOf("<title>Paris | LaListe</title>"))
        assertNull(LaListe.yearOf("<title>Paris in 1999 | LaListe</title>"))
    }

    @Test fun `script escapes resolve left to right`() {
        assertEquals("a\"b\\c/d&e\n", LaListe.unescapeJs("a\\\"b\\\\c\\/d\\u0026e\\n"))
        assertEquals("\\\"", LaListe.unescapeJs("\\\\\\\""))
        assertEquals("trailing\\", LaListe.unescapeJs("trailing\\"))
        assertEquals("\\u12", LaListe.unescapeJs("\\u12"))
    }

    // ---- matching ----

    @Test fun `the same name at the pin is the place`() {
        val p = pick(paris, guySavoy, "Guy Savoy")!!
        assertEquals("/places/guy-savoy-paris-fr", p.href)
        assertEquals("Plénitude", pick(paris, plenitude, "Plenitude")!!.name)
        assertEquals("Atelier Crenn", pick(sf, crenn, "Atelier Crenn")!!.name)
        assertEquals("Benu", pick(sf, benu, "Restaurant Benu")!!.name)
        assertEquals("Le Bernardin", pick(ny, 40.7614218 to -73.9817558, "Le Bernardin")!!.name)
    }

    @Test fun `a name matches within 100 m and not beyond`() {
        assertNotNull(pick(paris, guySavoy.first + 0.0007 to guySavoy.second, "Guy Savoy")) // about 78 m
        assertNull(pick(paris, guySavoy.first + 0.0011 to guySavoy.second, "Guy Savoy")) // about 122 m
    }

    @Test fun `each side of a dashed name is compared, the native name too`() {
        assertEquals("松川 - Matsukawa", pick(tokyo, matsukawa, "Matsukawa")!!.name)
        assertEquals("松川 - Matsukawa", pick(tokyo, matsukawa, "Matsukawa Restaurant", "松川")!!.name)
        assertEquals("Pavillon Ledoyen - Yannick Alléno", pick(paris, ledoyen, "Pavillon Ledoyen")!!.name)
        assertEquals("Table - Bruno Verjus", pick(paris, 48.8488016 to 2.3758487, "Bruno Verjus")!!.name)
        assertEquals(listOf("鮨 なんば 日比谷 -Sushi Namba" to true, "鮨 なんば 日比谷" to true, "Sushi Namba" to false), LaListe.pinNames("鮨 なんば 日比谷 -Sushi Namba"))
        assertEquals(listOf("Pur - Jean-François Rouquette" to true, "Pur" to true, "Jean-François Rouquette" to false), LaListe.pinNames("Pur - Jean-François Rouquette"))
    }

    @Test fun `two pins 15 m apart are told apart by name`() {
        // Pavillon Ledoyen's house name is the second side of the dining room's pin, the first side of its own.
        assertEquals("/places/pavillon-ledoyen-yannick-alleno-paris-fr", pick(paris, ledoyen, "Pavillon Ledoyen")!!.href)
        assertEquals("/places/labysse-pavillon-ledoyen-paris-fr", pick(paris, abysse, "L'Abysse")!!.href)
        assertEquals("/places/sushi-namba-chiyoda-city-jp", pick(tokyo, namba, "Sushi Namba")!!.href)
        assertEquals("/places/ryugin-chiyoda-ku-jp", pick(tokyo, ryugin, "日本料理 龍吟", "Ryugin")!!.href)
    }

    @Test fun `no name agreeing, a pin within 30 m in another script is the place`() {
        // The guide writes names the app may not share: a place written natively takes the Latin-only pin it stands on.
        val robuchon = LaListePin("Joël Robuchon", 96.5, "4", "/places/joel-robuchon-meguro-ku-jp", 35.6419322, 139.7145827)
        val p = LaListe.pick(listOf("ジョエル・ロブション"), robuchon.lat + 0.00009, robuchon.lng, listOf(robuchon) + tokyo.pins)
        assertEquals("Joël Robuchon", p!!.name)
        // the other way round: a Latin place name on a pin written natively only
        val sugita = LaListePin("日本橋蛎殻町 すぎた", 99.0, "5", "/places/sugita-chuo-ku-jp", 35.6819299, 139.7849207)
        assertEquals("/places/sugita-chuo-ku-jp", LaListe.pick(listOf("Sugita"), sugita.lat, sugita.lng, listOf(sugita))!!.href)
        assertEquals(setOf("CJK"), LaListe.scriptsOf(listOf("まつかわ", "松川 2")))
        assertEquals(setOf("LATIN", "CJK"), LaListe.scriptsOf(listOf("Joël 松川")))
    }

    @Test fun `a Starbucks at a pin's exact position gets no row`() {
        assertNull(pick(ny, perSe, "Starbucks"))
        assertNull(pick(paris, guySavoy, "Starbucks Coffee"))
        assertNull(pick(paris, guySavoy.first + 0.00009 to guySavoy.second, "Maison Dupont Traiteur"))
        assertNull("two names in one script must agree: hiragana against a name with kanji", pick(tokyo, matsukawa, "まつかわ"))
        assertNull("40 m is too far", LaListe.pick(listOf("ジョエル・ロブション"), 35.6419322 + 0.00036, 139.7145827, listOf(LaListePin("Joël Robuchon", 96.5, "4", "/places/j", 35.6419322, 139.7145827))))
    }

    @Test fun `no guess when two pins are that close or the name is a sibling venue`() {
        assertNull("Plenitude and Hakuba stand 13 m apart", pick(paris, plenitude, "Maison Zed"))
        assertNull("two Latin pins 13 m apart, a native place name", pick(paris, plenitude, "プレニチュード"))
        assertNull("a cafe is a sibling by its own name", pick(paris, guySavoy, "Cafe Zed"))
        assertNull("a wine bar of the house is not the house", pick(paris, guySavoy, "Guy Savoy Wine Bar"))
        assertNull(pick(paris, guySavoy, "Boulangerie Dupont"))
        assertNull("an unnamed place", pick(paris, guySavoy, ""))
        assertNull(LaListe.pick(listOf("Guy Savoy"), Double.NaN, 2.0, paris.pins))
    }

    @Test fun `a longer name that adds a place word still matches, a sibling does not`() {
        assertEquals("Sukiyabashi Jiro (Roppongi)", pick(tokyo, jiroRoppongi, "Sukiyabashi Jiro")!!.name.substringAfter(" - "))
        assertEquals("すきやばし 次郎 - Sukiyabashi Jiro", pick(tokyo, jiroGinza, "Sukiyabashi Jiro")!!.name)
        assertNull("another city's pins are not near", pick(sf, guySavoy, "Guy Savoy"))
    }

    @Test fun `Per Se and Masa share a building and are told apart`() {
        assertEquals("Per Se", pick(ny, perSe, "Per Se")!!.name)
        assertEquals("Masa", pick(ny, masa, "Masa")!!.name)
    }

    // ---- the award ----

    @Test fun `the award carries score, crowns, year and the page on the guide's own host`() {
        val a = LaListe.award(paris.pins.first { it.name == "Guy Savoy" }, paris.year)
        assertEquals(99.5, a.score, 1e-9)
        assertEquals("5p", a.crown)
        assertEquals(2027, a.year)
        assertEquals("https://www.laliste.com/places/guy-savoy-paris-fr", a.url)
        assertEquals("96.0", LaListe.scoreText(96.0))
        assertEquals("99.5", LaListe.scoreText(99.5))
        assertEquals(4 to false, LaListe.crowns("4"))
        assertEquals(5 to true, LaListe.crowns("5p"))
        assertEquals(3 to false, LaListe.crowns("3"))
        assertNull(LaListe.crowns(""))
        assertNull(LaListe.crowns("9"))
        assertNull(LaListe.award(LaListePin("x", 90.0, "3", "https://evil.example/p", 1.0, 2.0), 2027).url)
    }

    // ---- client ----

    private class Fake(val reply: (GuideHttpRequest) -> GuideHttpReply?) : GuideHttp {
        val requests = ArrayList<GuideHttpRequest>()
        override suspend fun execute(req: GuideHttpRequest): GuideHttpReply? {
            requests += req
            return reply(req)
        }
    }

    private fun byCity(req: GuideHttpRequest): GuideHttpReply? = when {
        req.url.endsWith("/san-francisco") -> GuideHttpReply(200, ll("city_sf.html"))
        req.url.endsWith("/new-york") -> GuideHttpReply(200, ll("city_ny.html"))
        req.url.endsWith("/paris") -> GuideHttpReply(200, ll("city_paris.html"))
        req.url.endsWith("/tokyo") -> GuideHttpReply(200, ll("city_tokyo.html"))
        else -> GuideHttpReply(404, null)
    }

    private class Clock(var now: Long = 1_000_000_000L) : () -> Long {
        override fun invoke() = now
    }

    @Test fun `one request per city a month, not one per place`() = runBlocking {
        val http = Fake(::byCity)
        val clock = Clock()
        val c = LaListeClient(http, LaListeStore(), clock)
        val r = c.lookup(listOf("Atelier Crenn"), crenn.first, crenn.second)
        assertEquals("match (fetched)", r.outcome)
        assertEquals(1, r.requests)
        assertEquals(97.0, r.award!!.score, 1e-9)
        assertEquals("4", r.award!!.crown)
        assertEquals(2027, r.award!!.year)
        assertEquals("https://www.laliste.com/places/atelier-crenn-san-francisco-us", r.award!!.url)
        val req = http.requests.single()
        assertEquals("https://www.laliste.com/restaurants/united-states/san-francisco", req.url)
        assertNull(req.jsonBody)
        assertFalse(req.headers.containsKey("Authorization"))
        assertFalse(req.headers.containsKey("Cookie"))
        assertEquals("en", req.headers["Accept-Language"])
        // a second place of the same city: no request
        val b = c.lookup(listOf("Benu"), benu.first, benu.second)
        assertEquals("match (cached)", b.outcome)
        assertEquals(0, b.requests)
        assertEquals(96.0, b.award!!.score, 1e-9)
        // a restaurant the guide does not list: no row, no request
        val miss = c.lookup(listOf("Zuni Cafe"), 37.7737, -122.4212)
        assertTrue(miss.outcome.startsWith("no match"))
        assertNull(miss.award)
        assertEquals(0, miss.requests)
        assertEquals(1, http.requests.size)
        // 29 days later still stored, 31 days later fetched again
        clock.now += 29L * 24 * 3600_000L
        assertEquals(0, c.lookup(listOf("Benu"), benu.first, benu.second).requests)
        clock.now += 2L * 24 * 3600_000L
        assertEquals(1, c.lookup(listOf("Benu"), benu.first, benu.second).requests)
        assertEquals(2, http.requests.size)
    }

    @Test fun `a place outside every city sends nothing`() = runBlocking {
        val http = Fake { error("no request expected") }
        val c = LaListeClient(http, LaListeStore(), Clock())
        assertEquals("no city", c.lookup(listOf("Some Diner"), 38.5816, -121.4944).outcome)
        assertEquals("no city", c.lookup(listOf("Some Diner"), 0.0, 0.0).outcome)
        assertEquals("no name", c.lookup(listOf(" "), 48.85, 2.35).outcome)
        assertTrue(http.requests.isEmpty())
    }

    @Test fun `a failure is never stored`() = runBlocking {
        var fail = true
        val http = Fake { if (fail) null else GuideHttpReply(200, ll("city_ny.html")) }
        val c = LaListeClient(http, LaListeStore(), Clock())
        assertEquals("failed: network", c.lookup(listOf("Per Se"), perSe.first, perSe.second).outcome)
        fail = false
        assertEquals("match (fetched)", c.lookup(listOf("Per Se"), perSe.first, perSe.second).outcome)
        assertEquals(2, http.requests.size)
    }

    @Test fun `a changed page is a failure and is not stored`() = runBlocking {
        val http = Fake { GuideHttpReply(200, "<html>nothing</html>") }
        val c = LaListeClient(http, LaListeStore(), Clock())
        assertEquals("failed: reply", c.lookup(listOf("Per Se"), perSe.first, perSe.second).outcome)
        assertEquals("failed: reply", c.lookup(listOf("Per Se"), perSe.first, perSe.second).outcome)
        assertEquals(2, http.requests.size)
    }

    @Test fun `a rate limit pauses the source`() = runBlocking {
        val http = Fake { GuideHttpReply(429, null) }
        val clock = Clock()
        val c = LaListeClient(http, LaListeStore(), clock)
        assertEquals("failed: 429", c.lookup(listOf("Per Se"), perSe.first, perSe.second).outcome)
        assertEquals("paused", c.lookup(listOf("Masa"), masa.first, masa.second).outcome)
        assertEquals(1, http.requests.size)
        clock.now += LaListeClient.PAUSE_MS
        assertEquals("failed: 429", c.lookup(listOf("Masa"), masa.first, masa.second).outcome)
        assertEquals(2, http.requests.size)
        assertEquals("failed: 404", LaListeClient(Fake { GuideHttpReply(404, null) }, LaListeStore(), Clock()).lookup(listOf("Per Se"), perSe.first, perSe.second).outcome)
    }

    @Test fun `parsed cities survive a restart`() = runBlocking {
        val dir = Files.createTempDirectory("ll").toFile()
        val f = File(dir, "ll.json")
        val clock = Clock()
        val http = Fake(::byCity)
        LaListeClient(http, LaListeStore(f), clock).lookup(listOf("Guy Savoy"), guySavoy.first, guySavoy.second)
        assertTrue(f.isFile)
        val http2 = Fake { error("no request expected") }
        val r = LaListeClient(http2, LaListeStore(f), clock).lookup(listOf("Guy Savoy"), guySavoy.first, guySavoy.second)
        assertEquals("match (cached)", r.outcome)
        assertEquals("5p", r.award!!.crown)
        assertEquals(99.5, r.award!!.score, 1e-9)
        dir.deleteRecursively()
        Unit
    }
}
