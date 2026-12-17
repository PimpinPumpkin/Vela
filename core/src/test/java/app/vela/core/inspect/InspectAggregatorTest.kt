package app.vela.core.inspect

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The host pause, the order of sources, and the two sites that republish official results, on trimmed real replies. */
class InspectAggregatorTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()

    private fun fakeHttp(vararg routes: Pair<String, String?>, log: MutableList<String> = mutableListOf()) = object : InspectionHttp {
        override suspend fun get(url: String): String? {
            log.add(url)
            val hit = routes.firstOrNull { url.contains(it.first) } ?: throw InspectionFetchException("unexpected $url")
            return hit.second
        }
    }

    private val noHttp = InspectionHttp { throw InspectionFetchException("no network") }

    // ---- OpenWarning

    @Test fun openWarningHalifaxPass() {
        val list = OpenWarningSource(noHttp).parse(Json.parseToJsonElement(text("openwarning_halifax.json")))
        assertEquals(1, list.size)
        val p = InspectionMatcher.match("Noggins on Coburg", null, LatLng(44.63921, -63.58999), list.map { it.first })!!
        val r = list.first { it.first === p }.second
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Pass", r.headline)
        assertEquals("2026-03-27", r.lastDate)
        assertEquals("OpenWarning", r.via)
        assertEquals("Nova Scotia public inspection data", r.authority)
        assertEquals(1, r.history.size)
    }

    @Test fun openWarningKeepsRegionalWordsAndAuthorityName() {
        val vcl = OpenWarningSource(noHttp).parse(Json.parseToJsonElement(text("openwarning_vancouver.json"))).single().second
        assertEquals("Vancouver Coastal Health", vcl.authority)
        assertEquals(InspectionStatus.CONDITIONAL, vcl.status)
        assertEquals(2, vcl.history.single().violations)
        val nl = OpenWarningSource(noHttp).parse(Json.parseToJsonElement(text("openwarning_nl.json")))
        assertEquals(2, nl.size)
        assertEquals("Non-Critical Violations", nl[0].second.headline)
        assertEquals(InspectionStatus.CONDITIONAL, nl[0].second.status)
    }

    @Test fun openWarningLookupAsksTheProvinceAndMatchesByPosition() = runBlocking {
        val log = mutableListOf<String>()
        val http = fakeHttp("/api/facilities?q=" to text("openwarning_halifax.json"), log = log)
        val src = OpenWarningSource(http)
        assertNotNull(src.lookup("Noggins on Coburg", "6124 Coburg Rd, Halifax, NS B3H 1Z4, Canada", 44.63921, -63.58999))
        assertTrue(log[0], log[0].contains("province=NS"))
        assertTrue(log[0], log[0].contains("q=noggins%20coburg%206124"))
        // the right name 400 m away is not it
        assertNull(src.lookup("Noggins on Coburg", null, 44.6436, -63.5900))
    }

    @Test fun openWarningMakesNoRequestForAnAddressOutsideCanada() = runBlocking {
        val log = mutableListOf<String>()
        val src = OpenWarningSource(fakeHttp(log = log))
        assertNull(src.lookup("Pike Place Chowder", "1530 Post Alley, Seattle, WA 98101", 47.6097, -122.3425))
        assertNull(src.lookup("Pike Place Chowder", null, 47.6097, -122.3425))
        assertTrue(log.isEmpty())
    }

    @Test fun provinceFromAddress() {
        assertEquals("NS", OpenWarningSource.provinceOf("1 Hollis St, Halifax, NS B3J 1T1, Canada"))
        assertEquals("ON", OpenWarningSource.provinceOf("110 Laurier Ave W, Ottawa, ON K1P 1J1"))
        assertEquals("BC", OpenWarningSource.provinceOf("958 Main St, Vancouver V6A 2W1"))
        assertEquals("NL", OpenWarningSource.provinceOf("11 Freshwater Rd, St. John's, NL"))
        assertNull(OpenWarningSource.provinceOf("1530 Post Alley, Seattle, WA 98101"))
        assertNull(OpenWarningSource.provinceOf("100 Main St, Los Angeles, CA 90012"))
        assertNull(OpenWarningSource.provinceOf(null))
    }

    @Test fun canadianWordsMapToTheFourLevels() {
        assertEquals(InspectionStatus.PASS, canadianStatus("In Compliance"))
        assertEquals(InspectionStatus.CONDITIONAL, canadianStatus("Conditional Pass"))
        assertEquals(InspectionStatus.FAIL, canadianStatus("Not in Compliance"))
        assertEquals(InspectionStatus.CLOSED, canadianStatus("Closed"))
        assertNull(canadianStatus("Moderate"))
        assertNull(canadianStatus("Convicted"))
    }

    // ---- client rules and precedence

    @Test fun aHostThatRefusedIsLeftAloneForSixHours() {
        var now = 1_000_000L
        val b = HostBackoff { now }
        assertFalse(b.blocked("a.example.org"))
        b.refused("a.example.org")
        assertTrue(b.blocked("a.example.org"))
        assertFalse(b.blocked("b.example.org"))
        now += 6L * 3600 * 1000 - 1
        assertTrue(b.blocked("a.example.org"))
        now += 2
        assertFalse(b.blocked("a.example.org"))
    }

    private class Fake(override val id: String, val answer: () -> InspectionRecord?) : FoodInspectionSource {
        var calls = 0
        override fun covers(lat: Double, lng: Double, country: String?) = true
        override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? { calls++; return answer() }
    }

    private fun rec(a: String) = InspectionRecord(a, InspectionStatus.PASS, "Pass", "Pass", null, "2026-11-01", emptyList(), null)

    @Test fun anOfficialFeedStaysPrimaryAndTheAggregatorAnswersWhenItFailsOrMisses() = runBlocking {
        val official = Fake("official") { rec("official") }
        val agg = Fake("agg") { rec("agg") }
        assertEquals("official", FoodInspections(listOf(official, agg), InspectionCache(null)).lookup("A", null, 1.0, 1.0)!!.authority)
        assertEquals(0, agg.calls)

        val miss = Fake("official") { null }
        assertEquals("agg", FoodInspections(listOf(miss, agg), InspectionCache(null)).lookup("A", null, 1.0, 1.0)!!.authority)

        val down = Fake("official") { throw InspectionFetchException("down") }
        assertEquals("agg", FoodInspections(listOf(down, agg), InspectionCache(null)).lookup("B", null, 1.0, 1.0)!!.authority)
    }

    // ---- Oivakartta (Finland)

    @Test fun finnishGradesKeepTheirWordsAndHistory() {
        val list = OivakarttaSource(noHttp).parse(Json.parseToJsonElement(text("oivakartta_helsinki.json")))
        assertEquals(3, list.size) // the place without an Oiva record is not a premises
        val haru = list.first { it.first.name == "Haru Plus Sushi" }.second
        assertEquals("Needs fixing", haru.headline)
        assertEquals(InspectionStatus.CONDITIONAL, haru.status)
        assertEquals(listOf("2026-09-22", "2024-11-12"), haru.history.map { it.date })
        assertEquals(InspectionStatus.PASS, haru.history[1].status)
        assertEquals("Finnish Food Authority", haru.authority)
        assertEquals("Oivakartta", haru.via)
        assertTrue(haru.sourceUrl!!.startsWith("https://www.oivahymy.fi/"))
        assertEquals(InspectionStatus.PASS, list.first { it.first.name == "10. Kerros" }.second.status)
    }

    @Test fun oivakarttaLookupMatchesByPositionAndName() = runBlocking {
        val log = mutableListOf<String>()
        val src = OivakarttaSource(fakeHttp("/api/places?lat=" to text("oivakartta_helsinki.json"), log = log))
        assertTrue(src.covers(60.1699, 24.9384, null))
        assertFalse(src.covers(59.4370, 24.7536, null)) // Tallinn
        assertNotNull(src.lookup("Haru Plus Sushi", "Annankatu 6, Helsinki", 60.16353, 24.94138))
        assertTrue(log[0], log[0].contains("lat=60.163530&lon=24.941380"))
        assertNull(src.lookup("Pizzeria Unknown", null, 60.16353, 24.94138))
        assertNull(src.lookup("Haru Plus Sushi", null, 60.1670, 24.9414)) // 390 m away
    }

    @Test fun aFailureAnywhereIsNotCachedAsAMiss() = runBlocking {
        val down = Fake("official") { throw InspectionFetchException("down") }
        val none = Fake("agg") { null }
        val repo = FoodInspections(listOf(down, none), InspectionCache(null))
        assertNull(repo.lookup("A", null, 1.0, 1.0))
        assertNull(repo.lookup("A", null, 1.0, 1.0))
        assertEquals(2, none.calls)
        val clean = FoodInspections(listOf(Fake("o") { null }, none), InspectionCache(null))
        assertNull(clean.lookup("A", null, 1.0, 1.0))
        assertNull(clean.lookup("A", null, 1.0, 1.0))
        assertEquals(3, none.calls)
    }

    @Test fun vancouverInfractionsAndClosureHistory() {
        val d = PassOrFailSource(noHttp).parseDetail(text("pof_vancouver.html"), "https://passorfail.ca/vancouver/restaurants/torafuku-958-main")!!
        val r = d.record
        assertEquals("Vancouver Coastal Health (VCH)", r.authority)
        assertEquals("Has Infractions", r.headline)
        assertEquals(InspectionStatus.CONDITIONAL, r.status)
        assertEquals("2026-11-26", r.lastDate)
        assertEquals(10, r.history.size)
        assertEquals(6, r.history.first().violations)
        assertTrue(r.history.any { it.status == InspectionStatus.CLOSED })
        assertEquals("Pass or Fail", r.via)
        assertEquals(49.275863, d.lat, 1e-6)
        assertEquals(-123.099783, d.lng, 1e-6)
    }

    @Test fun ottawaColorsKeepTheOfficialWords() {
        val r = PassOrFailSource(noHttp).parseDetail(text("pof_ottawa.html"), "u")!!.record
        assertEquals("Ottawa Public Health", r.authority)
        assertEquals("Green", r.headline)
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals(9, r.history.size)
        assertEquals("2026-07-03", r.lastDate)
        assertEquals(7, r.history.first().violations)
    }

    @Test fun interiorHealthPassThenInfractionsThenPass() {
        val r = PassOrFailSource(noHttp).parseDetail(text("pof_kelowna.html"), "u")!!.record
        assertEquals("Interior Health (IHA)", r.authority)
        assertEquals(listOf("No Infractions", "Has Infractions", "No Infractions"), r.history.map { it.result })
        assertEquals(listOf(0, 1, 0), r.history.map { it.violations })
        assertEquals(listOf(InspectionStatus.PASS, InspectionStatus.CONDITIONAL, InspectionStatus.PASS), r.history.map { it.status })
    }

    @Test fun complianceSchemeFailsOnNotInCompliance() {
        val r = PassOrFailSource(noHttp).parseDetail(text("pof_saskatoon.html"), "u")!!.record
        assertEquals("Saskatchewan Health Authority", r.authority)
        assertEquals("Not in Compliance", r.headline)
        assertEquals(InspectionStatus.FAIL, r.status)
        assertEquals(5, r.history.first().violations)
    }

    @Test fun hazardRatingIsNotAVisitResult() {
        assertNull(PassOrFailSource(noHttp).parseDetail(text("pof_victoria.html"), "u"))
    }

    @Test fun searchCards() {
        val cards = PassOrFailSource(noHttp).parseCards(text("pof_search_torafuku.html"))
        assertEquals(1, cards.size)
        assertEquals("/vancouver/restaurants/torafuku-958-main", cards[0].path)
        assertEquals("Torafuku", cards[0].name)
        assertEquals("958 Main St, Vancouver BC V6A 2W1", cards[0].address)
    }

    @Test fun lookupSearchesTheCityThenReadsOnePage() = runBlocking {
        val log = mutableListOf<String>()
        val http = fakeHttp(
            "/search?q=Torafuku&city=vancouver" to text("pof_search_torafuku.html"),
            "/vancouver/restaurants/torafuku-958-main" to text("pof_vancouver.html"), log = log,
        )
        val r = PassOrFailSource(http).lookup("Torafuku", "958 Main St, Vancouver, BC V6A 2W1, Canada", 49.27586, -123.09978)!!
        assertEquals("Has Infractions", r.headline)
        assertEquals(2, log.size)
    }

    @Test fun lookupWithoutAddressNeedsThePositionToMatch() = runBlocking {
        val http = fakeHttp(
            "/search?q=Torafuku" to text("pof_search_torafuku.html"),
            "/vancouver/restaurants/torafuku-958-main" to text("pof_vancouver.html"),
        )
        assertNotNull(PassOrFailSource(http).lookup("Torafuku", null, 49.27590, -123.09980))
        // the same name 300 m away is another premises
        assertNull(PassOrFailSource(http).lookup("Torafuku", null, 49.2785, -123.0998))
    }

    @Test fun aTypographicApostropheIsSearchedAsAStraightOne() = runBlocking {
        val log = mutableListOf<String>()
        val http = fakeHttp("/search?q=" to text("pof_search_torafuku.html"), log = log)
        assertNull(PassOrFailSource(http).lookup("Joe’s Kitchen", null, 49.2400, -123.0300))
        assertTrue(log[0], log[0].contains("q=Joe%27s%20Kitchen&city="))
    }

    @Test fun lookupRejectsADifferentNameWithoutFetchingAPage() = runBlocking {
        val log = mutableListOf<String>()
        val http = fakeHttp("/search?q=" to text("pof_search_chain.html"), log = log)
        assertNull(PassOrFailSource(http).lookup("Pret A Manger", "2505 Granville St, Vancouver, BC", 49.2400, -123.0300))
        assertEquals(2, log.size)
    }

    @Test fun cityCatalogAnswersOnlyCoveredCities() {
        val src = PassOrFailSource(noHttp)
        assertTrue(src.covers(49.2827, -123.1207, null))
        assertTrue(src.covers(45.4215, -75.6972, null))
        assertTrue(src.covers(49.888, -119.496, null))
        assertFalse(src.covers(47.6062, -122.3321, null)) // Seattle
        assertFalse(src.covers(34.0522, -118.2437, null)) // Los Angeles
        assertFalse(src.covers(49.8951, -97.1384, null)) // Winnipeg
        assertFalse(src.covers(44.6488, -63.5752, null)) // Halifax
        assertFalse(src.covers(45.5019, -73.5674, null)) // Montreal: convictions only, not in the catalog
        assertEquals(listOf("richmond", "vancouver").sorted(), PofCities.near(49.2000, -123.1400).map { it.slug }.sorted())
    }

    @Test fun aBranchSuffixIsDroppedFromTheSearchAndAnEmptyAnswerTriesTheFirstWords() = runBlocking {
        assertEquals(listOf("Pizzeria Libretto", "pizzeria libretto"), PassOrFailSource(noHttp).searchTexts("Pizzeria Libretto - Ossington"))
        assertEquals(listOf("Joe's Kitchen", "joes kitchen"), PassOrFailSource(noHttp).searchTexts("Joe’s Kitchen"))
        val log = mutableListOf<String>()
        val http = object : InspectionHttp {
            override suspend fun get(url: String): String? {
                log.add(url)
                return if (url.contains("q=Pizzeria%20Libretto&")) "<html><body></body></html>" else text("pof_search_chain.html")
            }
        }
        PassOrFailSource(http).lookup("Pizzeria Libretto - Ossington", null, 49.2400, -123.0300)
        assertTrue(log.toString(), log[0].contains("q=Pizzeria%20Libretto&city=") && log[1].contains("q=pizzeria%20libretto&city="))
    }

    @Test fun wordsMapToTheFourLevels() {
        assertEquals(InspectionStatus.PASS, canadianStatus("In Compliance"))
        assertEquals(InspectionStatus.CONDITIONAL, canadianStatus("Conditional Pass"))
        assertEquals(InspectionStatus.FAIL, canadianStatus("Not in Compliance"))
        assertEquals(InspectionStatus.CLOSED, canadianStatus("Closed"))
        assertNull(canadianStatus("Moderate"))
        assertNull(canadianStatus("Convicted"))
        assertEquals("2026-11-05", usDate("Nov 5, 2026"))
        assertEquals("2026-07-03", usDate("July 3, 2026"))
        assertNull(usDate("Nov 2026"))
    }
}
