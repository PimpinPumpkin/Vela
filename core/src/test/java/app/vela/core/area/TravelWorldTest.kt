package app.vela.core.area

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The destination lookup behind "When to visit" for the address shapes the app really sees (replies recorded
 * that day, hl=en, no account): a region given as a code, a municipality in front of the region, a US city with no country, namesakes in
 * another country, and a big city that Google types as a region.
 */
class TravelWorldTest {
    private fun res(n: String) = javaClass.getResource("/area/travel/$n.txt")!!.readText()
    private val none = ")]}'\n\n40\n[[\"wrb.fr\",\"H028ib\",\"[]\",null,null,null,\"generic\"]]"
    private val winnipeg = LatLng(49.8954, -97.1385)
    private val denver = LatLng(39.7392, -104.9903)
    private val halifax = LatLng(44.6488, -63.5752)
    private val tokyo = LatLng(35.6764, 139.65)

    @Test fun theRegionIsThePartNextToTheCountryAndCodesAreSpelledOut() {
        val h = TravelWhenToVisit.whereIs("Halifax", "Halifax Regional Municipality, NS, Canada", halifax)
        assertEquals("CA", h.iso); assertEquals("Canada", h.country); assertEquals("Nova Scotia", h.region)
        assertEquals("Manitoba", TravelWhenToVisit.whereIs("Winnipeg", "MB, Canada", winnipeg).region)
        assertEquals("Saskatchewan", TravelWhenToVisit.whereIs("Saskatoon", "Corman Park No. 344, SK, Canada", LatLng(52.13, -106.67)).region)
        // A US address has no country and no code in the reply: the state is spelled out, the country comes from the point.
        val d = TravelWhenToVisit.whereIs("Denver", "Colorado", denver)
        assertEquals("US", d.iso); assertEquals("United States", d.country); assertEquals("Colorado", d.region)
        assertEquals("California", TravelWhenToVisit.whereIs("Davis", "Davis, CA 95616, USA", LatLng(38.5449, -121.7405)).region)
        // No region at all: the address is the country.
        assertNull(TravelWhenToVisit.whereIs("Lyon", "France", LatLng(45.76, 4.83)).region)
        assertEquals("France", TravelWhenToVisit.whereIs("Lyon", "France", LatLng(45.76, 4.83)).country)
    }

    @Test fun theTextsAreCountryFirstThenRegionSpelledOutThenBare() {
        assertEquals(
            listOf("Winnipeg, Canada", "Winnipeg, Manitoba, Canada", "Winnipeg, Manitoba", "Winnipeg"),
            TravelWhenToVisit.lookupQueries(TravelWhenToVisit.whereIs("Winnipeg", "MB, Canada", winnipeg)),
        )
        assertEquals(listOf("Lyon, France", "Lyon"), TravelWhenToVisit.lookupQueries(TravelWhenToVisit.whereIs("Lyon", "France", LatLng(45.76, 4.83))))
        // A city named like its state keeps no region form ("New York, New York").
        val ny = TravelWhenToVisit.lookupQueries(TravelWhenToVisit.whereIs("New York", "New York", LatLng(40.71, -74.0)))
        assertEquals(listOf("New York, United States", "New York"), ny)
    }

    @Test fun aNamesakeInAnotherCountryOrRegionIsNeverPicked() {
        val bare = TravelWhenToVisit.destinations(res("world-ac-Denver"))
        assertEquals("/m/02cl1", TravelWhenToVisit.pick(bare, TravelWhenToVisit.whereIs("Denver", "Colorado", denver))!!.mid)
        // Halifax: Nova Scotia's city for a Canadian place, Yorkshire's town for a British one, nothing for an American one.
        val halifaxes = TravelWhenToVisit.destinations(res("world-ac-Halifax-bare"))
        assertEquals("/m/02qjb7z", TravelWhenToVisit.pick(halifaxes, TravelWhenToVisit.whereIs("Halifax", "Halifax Regional Municipality, NS, Canada", halifax))!!.mid)
        assertEquals("/m/0cdw6", TravelWhenToVisit.pick(halifaxes, TravelWhenToVisit.whereIs("Halifax", "West Yorkshire, UK", LatLng(53.72, -1.86)))!!.mid)
        assertEquals("/m/0t_km", TravelWhenToVisit.pick(halifaxes, TravelWhenToVisit.whereIs("Halifax", "Massachusetts", LatLng(41.98, -70.87)))!!.mid)
    }

    @Test fun aNameThatSomeoneElseOwnsInThatCountryYieldsNothing() {
        // "Montréal, Canada" alone answers a suburb: its name is another name, so there is no candidate and the next text is tried.
        val suburb = ")]}'\n\n300\n[[\"wrb.fr\",\"H028ib\",\"[[[[3,\\\"Montréal-Est, Quebec, Canada\\\",\\\"Montréal-Est\\\",\\\"Suburb\\\",\\\"/m/073mlt\\\"]]]]\",null,null,null,\"generic\"]]"
        assertTrue(TravelWhenToVisit.pick(TravelWhenToVisit.destinations(suburb), TravelWhenToVisit.whereIs("Montreal", "Montréal, QC, Canada", LatLng(45.5, -73.57))) == null)
    }

    @Test fun aBigCityTypedAsARegionTakesTheCityPageButAStateDoesNot() {
        val t = TravelWhenToVisit.destinations(res("world-ac-Tokyo"))
        val where = TravelWhenToVisit.whereIs("Tokyo", "Japan", tokyo)
        assertEquals("/m/07dfk", TravelWhenToVisit.pick(t, where, cityOnly = true)!!.mid)
        // The state of Washington is not the capital with that name (its label carries a region), and New York's is the city's.
        val dc = ")]}'\n\n300\n[[\"wrb.fr\",\"H028ib\",\"[[[[3,\\\"Washington, District of Columbia\\\",\\\"Washington\\\",\\\"Capital of the United States\\\",\\\"/m/0rh6k\\\"]]]]\",null,null,null,\"generic\"]]"
        val wa = TravelWhenToVisit.whereIs("Washington", "United States", LatLng(47.4, -120.5))
        assertNull(TravelWhenToVisit.pick(TravelWhenToVisit.destinations(dc), wa, cityOnly = true))
        assertNotNull(TravelWhenToVisit.pick(TravelWhenToVisit.destinations(dc), wa, cityOnly = false))
    }

    @Test fun theWholeLookupWalksTheTextsAndReadsGooglesLines() {
        val asked = ArrayList<String>()
        val post = { url: String, body: String ->
            if (url == TravelWhenToVisit.AUTOCOMPLETE_URL) {
                val form = java.net.URLDecoder.decode(body, "UTF-8")
                asked += form
                if (asked.size == 1) none else res("world-ac-Winnipeg")
            } else res("world-when-Winnipeg")
        }
        val l = TravelWhenToVisit.lookup("Winnipeg", "MB, Canada", winnipeg, 12, post = post)
        assertNotNull(l.seasons)
        assertEquals(2, asked.size)
        assertEquals("Winnipeg, Manitoba, Canada", l.chosen!!.label)
        assertTrue(l.seasons!!.peakMonths.isNotEmpty() && l.seasons!!.offMonths.isNotEmpty())
        // Nothing answers: the lookup asks every text and says why.
        val dead = TravelWhenToVisit.lookup("Winnipeg", "MB, Canada", winnipeg, 12) { _, _ -> none }
        assertNull(dead.seasons)
        assertEquals(4, dead.queries.size)
        assertEquals("no candidate", dead.failure)
    }

    @Test fun theAdministrativeNameOfACityIsTheSameCity() {
        // Google's destination for Malmo is "Malmö Municipality"; a lake or another country's town of a similar name is not.
        val d = TravelWhenToVisit.destinations(res("world-ac-Malmo"))
        val where = TravelWhenToVisit.whereIs("Malmö", "Sweden", LatLng(55.6, 13.0))
        assertEquals("/m/03zvnf", TravelWhenToVisit.pick(d, where)!!.mid)
        assertNull(TravelWhenToVisit.pick(d, TravelWhenToVisit.whereIs("Malmo", "Norway", LatLng(60.0, 10.0))))
    }

    @Test fun anUntypedBigCityStillResolvesAsACityOfItsCountry() {
        // Google's search reply gives Turin no type token (the sheet stays a plain place sheet for now), but its travel destination is the city.
        val d = TravelWhenToVisit.destinations(res("world-ac-Turin"))
        val where = TravelWhenToVisit.whereIs("Turin", "Metropolitan City of Turin, Italy", LatLng(45.07, 7.69))
        assertEquals("/m/07mgr", TravelWhenToVisit.pick(d, where, cityOnly = true)!!.mid)
    }

    @Test fun aRegionTypedCityShowsTheCardOnlyWhenItsOwnTravelPageResolved() {
        val tokyoPlace = app.vela.core.data.google.parse.SearchParser.parse(
            "Tokyo", app.vela.core.data.google.GoogleResponse.parse(javaClass.getResource("/area/whenvisit/Tokyo.txt")!!.readText()), LatLng(0.0, 0.0),
        ).places.first().copy(editorialSummary = "x")
        assertEquals(AreaKind.REGION, AreaClassifier.classify(tokyoPlace))
        val rows = (1..12).map { MonthlyClimate(it, ClimateOrder.labelFor(it), 10.0, 2.0, popularity = 2) }
        val climate = ClimateTable(rows, ClimateSource.SEARCH)
        val seasons = TravelWhenToVisit.parse(res("world-when-Tokyo"))
        assertNotNull(seasons)
        val with = AreaSheetBuilder.build(tokyoPlace, openMeteoClimate = climate, currentMonth = 11, travel = seasons)
        assertTrue(AreaSection.CLIMATE in AreaSheetPolicy.sections(with))
        assertEquals(AreaKind.REGION, with.kind)
        val without = AreaSheetBuilder.build(tokyoPlace, openMeteoClimate = climate, currentMonth = 11)
        assertTrue(AreaSection.CLIMATE !in AreaSheetPolicy.sections(without))
    }
}
