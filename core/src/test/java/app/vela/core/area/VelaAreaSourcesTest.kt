package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The Vela-only area sheet's sources: parsers, the best-months rule, the bundled country table, the typing of an untyped hit and the device cache. */
class VelaAreaSourcesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val belgium = LatLng(50.64, 4.67)
    private val newYork = LatLng(40.7128, -74.006)

    private fun summary(type: String, title: String, lat: Double?, lng: Double?, desc: String = "Country in Europe") = """
        {"type":"$type","title":"$title","wikibase_item":"Q31","description":"$desc","extract":"$title is a place.",
         ${if (lat != null) """"coordinates":{"lat":$lat,"lon":$lng},""" else ""}
         "content_urls":{"desktop":{"page":"https://en.wikipedia.org/wiki/$title"}}}
    """.trimIndent()

    @Test fun `a standard summary parses and a disambiguation page does not`() {
        val s = VelaAreaParsers.parseSummary(summary("standard", "Belgium", 50.83, 4.0))!!
        assertEquals("Q31", s.qid)
        assertEquals("https://en.wikipedia.org/wiki/Belgium", s.pageUrl)
        assertNull(VelaAreaParsers.parseSummary(summary("disambiguation", "New York", null, null)))
        assertNull(VelaAreaParsers.parseSummary("not json"))
    }

    @Test fun `a page is the tapped area only near the tap, or by its short description when it has no point`() {
        val be = VelaAreaParsers.parseSummary(summary("standard", "Belgium", 50.83, 4.0))!!
        assertTrue(VelaAreaParsers.accepts(be, AreaKind.COUNTRY, belgium))
        assertTrue("a country row whose point is the viewer's own", VelaAreaParsers.accepts(be, AreaKind.COUNTRY, LatLng(37.77, -122.42)))
        assertFalse("a city must be near its page", VelaAreaParsers.accepts(be, AreaKind.CITY, LatLng(37.77, -122.42)))
        val state = VelaAreaParsers.parseSummary(summary("standard", "New York", 43.0, -75.0, "State in the United States"))!!
        assertFalse("the state is 300 km from the city's pin", VelaAreaParsers.accepts(state, AreaKind.CITY, newYork))
        val film = VelaAreaParsers.parseSummary(summary("standard", "Belgium (film)", null, null, "2012 film"))!!
        assertFalse(VelaAreaParsers.accepts(film, AreaKind.COUNTRY, belgium))
        val region = VelaAreaParsers.parseSummary(summary("standard", "Flanders", null, null, "Region of Belgium"))!!
        assertTrue(VelaAreaParsers.accepts(region, AreaKind.REGION, belgium))
    }

    @Test fun `title candidates add the region and city for a city`() {
        val p = Place(id = "photon:1", name = "Lyon", location = LatLng(45.76, 4.84), address = "Lyon, Auvergne-Rhône-Alpes, 69001, France", category = "City")
        assertEquals(listOf("Lyon", "Lyon, Auvergne-Rhône-Alpes", "Lyon City"), VelaAreaParsers.titleCandidates(p, AreaKind.CITY))
        assertEquals(listOf("Belgium"), VelaAreaParsers.titleCandidates(Place(id = "x", name = "Belgium", location = belgium, address = "Belgium"), AreaKind.COUNTRY))
    }

    private fun item(title: String, scale: String = "2x", section: Int = 1, type: String = "image", src: String = "//thumb.wikimedia.org/wikipedia/commons/thumb/a/ab/F.jpg/1280px-F.jpg?utm_source=x") =
        """{"title":"$title","type":"$type","section_id":$section,"showInGallery":true,"srcset":[{"src":"$src","scale":"$scale"}]}"""

    @Test fun `photos keep jpg pictures of places, large first, as 960 px copies`() {
        val body = """{"items":[
            ${item("File:Flag_of_Belgium.svg")},
            ${item("File:Map_of_Belgium.jpg")},
            ${item("File:Philippe_of_Belgium_portrait.jpg")},
            ${item("File:Brussels_Airlines_Airbus.jpg")},
            ${item("File:Small_old.jpg", "1x", 0, src = "//thumb.wikimedia.org/x/500px-Small_old.jpg")},
            ${item("File:Antwerp_Cathedral.jpg", "2x", 5)},
            ${item("File:Bruges_canal.JPG", "2x", 2)},
            ${item("File:Song.oga", type = "audio")}]}"""
        val photos = VelaAreaParsers.parsePhotos(body)
        assertEquals(listOf("File:Bruges_canal.JPG", "File:Antwerp_Cathedral.jpg", "File:Small_old.jpg"), photos.map { it.title })
        assertEquals("https://thumb.wikimedia.org/wikipedia/commons/thumb/a/ab/F.jpg/960px-F.jpg", photos[0].url)
        assertEquals("https://thumb.wikimedia.org/x/500px-Small_old.jpg", photos[2].url)
    }

    @Test fun `maps, atlas pages and engravings drop out by whole word, photos with those letters stay`() {
        for (t in listOf("File:MapBelg1832-1724.jpg", "File:Belgium_relief_location_map.jpg", "File:Carte_de_Belgique_1700.jpg", "File:Kaart_van_Vlaanderen.jpg",
            "File:Karte_Belgien.jpg", "File:Mapa_de_Belgica.jpg", "File:Atlas_Blaeu_Belgium.jpg", "File:Brussels_engraving_1650.jpg")) assertTrue(t, VelaAreaParsers.isMapTitle(t))
        for (t in listOf("File:Mapperley_church.jpg", "File:Atlas_Mountains_Morocco.jpg", "File:Cartesian_garden.jpg", "File:Spa_So1JPG.jpg", "File:Karteek_street.jpg"))
            assertFalse(t, VelaAreaParsers.isMapTitle(t))
        val body = """{"items":[${item("File:MapBelg1832-1724.jpg")},${item("File:Atlas_Mountains_Morocco.jpg")}]}"""
        assertEquals(listOf("File:Atlas_Mountains_Morocco.jpg"), VelaAreaParsers.parsePhotos(body).map { it.title })
    }

    @Test fun `two photo lists interleave without repeats up to the cap`() {
        fun l(vararg t: String) = t.map { VelaPhoto(it, "https://u/$it.jpg", true, 1) }
        val out = VelaAreaParsers.mergePhotos(l("a", "b", "c"), l("b", "d"), max = 4)
        assertEquals(listOf("https://u/a.jpg", "https://u/b.jpg", "https://u/d.jpg", "https://u/c.jpg"), out)
        assertEquals(2, VelaAreaParsers.mergePhotos(l("a", "b", "c"), emptyList(), max = 2).size)
    }

    private fun claim(amount: String, rank: String = "normal", time: String? = null) = """{"rank":"$rank","mainsnak":{"datavalue":{"value":{"amount":"$amount"}}}
        ${if (time != null) ""","qualifiers":{"P585":[{"datavalue":{"value":{"time":"$time"}}}]}""" else ""}}"""

    @Test fun `population takes the preferred claim, else the latest dated one`() {
        val preferred = """{"claims":{"P1082":[${claim("+100", time = "+2020-01-01T00:00:00Z")},${claim("+300", "preferred")},${claim("+200", time = "+2023-01-01T00:00:00Z")}]}}"""
        assertEquals(300L, VelaAreaParsers.parsePopulation(preferred))
        val dated = """{"claims":{"P1082":[${claim("+2102650", time = "+2019-01-01T00:00:00Z")},${claim("+2133111", time = "+2022-01-01T00:00:00Z")},${claim("+2000000", time = "+2010-01-01T00:00:00Z")}]}}"""
        assertEquals(2133111L, VelaAreaParsers.parsePopulation(dated))
        assertNull(VelaAreaParsers.parsePopulation("""{"claims":{}}"""))
    }

    private val months = listOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
    private fun nasa(mean: List<Double>, range: List<Double>, rain: List<Double>): String {
        fun obj(v: List<Double>) = months.indices.joinToString(",", "{", "}") { "\"${months[it]}\":${v[it]}" }
        return """{"properties":{"parameter":{"T2M":${obj(mean)},"T2M_RANGE":${obj(range)},"PRECTOTCORR":${obj(rain)}}}}"""
    }

    // Paris, NASA POWER 1991-2020 .
    private val parisMean = listOf(3.0, 3.6, 6.7, 10.1, 13.8, 17.4, 19.3, 18.9, 15.6, 11.7, 6.7, 3.5)
    private val parisRange = listOf(5.8, 7.2, 9.5, 11.1, 10.8, 11.0, 11.2, 11.3, 11.0, 9.1, 6.5, 5.5)
    private val parisRain = listOf(1.7, 1.9, 1.6, 1.3, 2.0, 2.0, 1.7, 1.8, 1.4, 1.8, 2.0, 2.2)

    @Test fun `NASA climatology becomes a 12 month table with highs, lows, rain and seasons`() {
        val t = VelaAreaParsers.parseNasa(nasa(parisMean, parisRange, parisRain), note = "Paris")!!
        assertEquals(ClimateSource.NASA_POWER, t.source)
        assertEquals(12, t.rows.size)
        assertEquals(5.9, t.rows[0].highC, 0.01)
        assertEquals(0.1, t.rows[0].lowC, 0.01)
        assertEquals(53.0, t.rows[0].rainMm!!, 0.01) // 1.7 mm a day over 31 days
        assertEquals("Paris", t.note)
        assertTrue("summer months are the best weather", t.peakMonths.all { it in 5..9 })
        assertTrue("winter months are the hardest", t.offMonths.all { it == 12 || it <= 3 })
        assertNull(VelaAreaParsers.parseNasa("""{"properties":{"parameter":{"T2M":{"JAN":1.0}}}}"""))
        assertNull(VelaAreaParsers.parseNasa("{}"))
    }

    @Test fun `a table whose months barely differ has no season lines`() {
        val flat = (1..12).map { MonthlyClimate(it, "m", 22.0, 14.0, rainMm = 40.0) }
        assertEquals(emptyList<Int>() to emptyList<Int>(), BestMonths.compute(flat))
        assertEquals(emptyList<Int>() to emptyList<Int>(), BestMonths.compute(flat.take(6)))
    }

    @Test fun `best months follow the hemisphere`() {
        val south = (1..12).map { m -> MonthlyClimate(m, "m", 12.0 + 12.0 * kotlin.math.cos(2 * Math.PI * (m - 1) / 12), 2.0, rainMm = 40.0) }
        val (best, hard) = BestMonths.compute(south)
        assertTrue("southern summer is Dec to Feb: $best", best.all { it == 12 || it <= 3 })
        assertTrue("southern winter is June to Aug: $hard", hard.all { it in 5..9 })
    }

    private val table = "BE\tBelgium\tBrussels\t50.85\t4.35\tEuro (€)\tGerman, French, Dutch\t+32\t30528\t11825551\n" +
        "CA\tCanada\tOttawa\t45.42\t-75.7\tCanadian dollar (\$)\tEnglish, French\t+1\t9984670\t41000000\nbroken line\n"

    @Test fun `the country table gives the capital, the facts and a climate point`() {
        val all = VelaCountries.parse(table)
        assertEquals(2, all.size)
        val be = VelaCountries.find(all, Place(id = "p", name = "Belgium", location = belgium))!!
        assertEquals(50.85, be.capLat!!, 0.001)
        assertTrue(be.areaKm2 <= VelaCountries.MAX_CLIMATE_AREA_KM2)
        assertTrue(all.first { it.iso == "CA" }.areaKm2 > VelaCountries.MAX_CLIMATE_AREA_KM2)
        val facts = VelaCountries.facts(be).associate { it.kind to it.value }
        assertEquals("Brussels", facts[VelaAreaFact.Kind.CAPITAL])
        assertEquals("11.8 million", facts[VelaAreaFact.Kind.POPULATION])
        assertEquals("30,528 km² (11,787 mi²)", facts[VelaAreaFact.Kind.AREA])
        assertNull(VelaCountries.find(all, Place(id = "p", name = "Atlantis", location = belgium)))
    }

    @Test fun `an untyped hit that names a country or a region becomes that area, nothing else does`() {
        val photon = Place(id = "photon:52411", name = "Belgium", location = belgium, address = "Belgium", category = "Administrative")
        assertEquals(AreaKind.OTHER, AreaClassifier.classify(photon))
        assertEquals(AreaKind.COUNTRY, AreaClassifier.classify(AreaOpen.typed(photon)!!))
        val state = Place(id = "photon:1", name = "California", location = LatLng(36.78, -119.42), address = "United States", category = "Administrative")
        assertEquals(AreaKind.REGION, AreaClassifier.classify(AreaOpen.typed(state)!!))
        // A shop that carries the country's name, a typed city and a street address stay as they are.
        assertNull(AreaOpen.typed(photon.copy(category = "Restaurant", address = "1 Rue X, Brussels, Belgium", rating = 4.0)))
        assertNull(AreaOpen.typed(Place(id = "photon:2", name = "Walhain", location = belgium, address = "Walhain, Belgium", category = "Village")))
        assertNull(AreaOpen.typed(photon.copy(address = "Dubai, United Arab Emirates")))
    }

    @Test fun `a sheet fills its overview and table from the open sources only where Google left them empty`() {
        val place = Place(id = "p", name = "Paris", location = LatLng(48.8566, 2.3522), areaType = "locality")
        val base = AreaSheetBuilder.build(place, currentMonth = 3)
        val t = VelaAreaParsers.parseNasa(nasa(parisMean, parisRange, parisRain))!!
        val content = VelaAreaContent(summary = VelaAreaParsers.parseSummary(summary("standard", "Paris", 48.85, 2.35, "Capital of France")), climate = t)
        val merged = content.mergeInto(base, month = 3)
        assertEquals("Wikipedia", merged.description!!.sourceLabel)
        assertEquals(3, merged.climate!!.rows.first().month)
        assertTrue(AreaSection.CLIMATE in AreaSheetPolicy.sections(merged))
        val meteo = ClimateTable(VelaAreaParsers.parseNasa(nasa(parisMean, parisRange, parisRain))!!.rows, ClimateSource.OPEN_METEO)
        assertTrue("a table the repository made gets the seasons too", content.mergeInto(base.copy(climate = meteo), 3).climate!!.peakMonths.isNotEmpty())
        assertEquals("Google text stays", content.mergeInto(base.copy(description = AreaDescription("Google text stays")), 3).description!!.text)
        // A country carries the open table too; a country with a Google-type table does not.
        val country = AreaSheetBuilder.build(place.copy(areaType = "country"), currentMonth = 3)
        assertTrue(AreaSection.CLIMATE in AreaSheetPolicy.sections(content.mergeInto(country, 3)))
        assertFalse(AreaSection.CLIMATE in AreaSheetPolicy.sections(country.copy(climate = t.copy(source = ClimateSource.OPEN_METEO))))
    }

    @Test fun `the device cache keeps an answer, expires it, drops the oldest and never saves a failure`() {
        var now = 1_000L
        val cache = VelaAreaCache(tmp.newFolder("c"), ttlMs = 100, now = { now }, maxEntries = 2)
        cache.put("a", "one")
        assertEquals("one", cache.get("a"))
        now += 101
        assertNull("expired", cache.get("a"))
        var asked = 0
        runBlocking {
            assertNull(cache.getOrFetch("f", { it }, { it }) { asked++; null })
            assertNull(cache.getOrFetch("f", { it }, { it }) { asked++; null })
            assertEquals("v", cache.getOrFetch("g", { it }, { it }) { asked++; "v" })
            assertEquals("v", cache.getOrFetch("g", { it }, { it }) { asked++; "other" })
        }
        assertEquals("a failure is asked again, an answer once", 3, asked)
        cache.put("h", "1"); cache.put("i", "2"); cache.put("j", "3")
        assertNotNull(cache.get("j"))
        assertTrue((tmp.root.resolve("c").listFiles()?.size ?: 0) <= 2)
    }
}
