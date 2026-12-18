package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Bermuda Scores on the Doors and the Punjab Food Authority star rating (sp-bmpk-1203). The fixtures are trimmed copies of the two documents' shapes: invented
 * business names, real Hamilton (Bermuda) street names and real Lahore area names. No network: the transport is a fake that counts its requests.
 */
class InspectBmPkTest {
    private fun res(name: String) = InspectBmPkTest::class.java.getResourceAsStream("/app/vela/core/inspect/$name")!!.bufferedReader(Charsets.UTF_8).readText()
    private val list = res("bm_scores_list_fixture.html")
    private val pk = res("pk_pfa_star_fixture.json")

    /** The shape of a premises page (the site's own markup, reduced), one per id. */
    private fun page(name: String, street: String, parish: String, current: String, vararg hist: Pair<String, String>) = buildString {
        append("""<h1 class="h2 mb-1">$name</h1><p class="text-muted mb-0"><i class="bi bi-geo-alt me-1"></i>$street
                  , $parish
                  </p><div class="rating-badge rating-badge-$current">$current</div><h5>Inspection History</h5><table><tbody>""")
        for ((d, g) in hist) append("""<tr><td class="ps-4">$d</td><td class="text-center"><span class="rating-badge rating-badge-$g">$g</span></td></tr>""")
        append("</tbody></table>")
    }

    private val pages = mapOf(
        "101" to res("bm_scores_detail_fixture.html"),
        "102" to page("CORAL LADLE BISTRO", "9 MIDDLE ROAD", "DEVONSHIRE", "B", "02 Mar 2026" to "B"),
        "103" to page("SALT PETREL GRILL", "30 FRONT STREET", "CITY OF HAMILTON", "D", "11 Feb 2026" to "D", "01 Aug 2025" to "C"),
        "104" to page("TIDE TABLE PIZZA", "3 BURNABY STREET", "HAMILTON", "S", "20 Jan 2026" to "S"),
        "105" to page("MARLIN QUAY DELI", "14 QUEEN STREET", "CITY OF HAMILTON", "P", "01 Jul 2026" to "P"),
        "106" to page("HOLLOW BELL TAVERN", "1 DUKE OF KENT STREET", "ST. GEORGE&#039;S", "R", "30 Nov 2025" to "R"),
        "107" to page("GREY CORMORANT BAKERY", "5 COURT STREET", "CITY OF HAMILTON", "C", "14 Apr 2026" to "C"),
        "108" to page("SMITH &amp; DAUGHTERS FISH BAR", "4 PITTS BAY ROAD", "PEMBROKE", "A", "05 May 2026" to "A"),
    )

    private class Fake(val list: String, val pages: Map<String, String>, val pk: String) : InspectionHttp, InspectionLargeGet, InspectionForm {
        val gets = ArrayList<String>()
        val large = ArrayList<String>()
        val posts = ArrayList<String>()
        override suspend fun get(url: String): String? { gets.add(url); return if ("/establishments/" in url) pages[url.substringAfterLast('/')] else null }
        override suspend fun getLarge(url: String, maxBytes: Long): String? { large.add(url); return if (url == BermudaScoresSource.URL) list else null }
        override suspend fun post(url: String, body: String, contentType: String): String? { posts.add(body); return if (url == PunjabStarSource.URL) pk else null }
    }

    private var now = 1_000_000_000_000L
    private val http = Fake(list, pages, pk)
    private val bm = BermudaScoresSource(http) { now }
    private val pj = PunjabStarSource(http) { now }

    private fun askBm(name: String, addr: String?) = runBlocking { bm.lookup(name, addr, 32.2942, -64.7839) }
    private fun askPk(name: String, lat: Double, lng: Double) = runBlocking { pj.lookup(name, "Lahore, Punjab, Pakistan", lat, lng) }

    // ---- Bermuda

    @Test fun bermudaParsesTheListAndAPage() {
        val rows = bm.parseList(list)
        assertEquals(8, rows.size)
        val r = rows.first { it.id == "101" }
        assertEquals("CORAL LADLE BISTRO", r.name)
        assertEquals("CITY OF HAMILTON", r.parish)
        assertEquals("A", r.grade)
        assertEquals("2026-06-10", r.date)
        assertEquals("SMITH & DAUGHTERS FISH BAR", rows.first { it.id == "108" }.name)
        assertEquals("ST. GEORGE'S", rows.first { it.id == "106" }.parish)
        val d = bm.parseDetail(pages.getValue("101"))!!
        assertEquals("7 REID STREET", d.street)
        assertEquals(listOf("2026-06-10" to "A", "2025-12-12" to "B"), d.history)
        assertNull(bm.parseDetail("<html>maintenance</html>"))
    }

    @Test fun bermudaLevels() {
        val levels = mapOf("A" to InspectionStatus.PASS, "B" to InspectionStatus.PASS, "C" to InspectionStatus.CONDITIONAL, "D" to InspectionStatus.FAIL, "S" to InspectionStatus.CLOSED, "R" to InspectionStatus.CLOSED)
        for ((g, s) in levels) assertEquals(g, s, BermudaScoresSource.status(g))
        assertNull(BermudaScoresSource.status("P")) // provisional: neutral, no green, amber or red
        assertEquals(7, BermudaScoresSource.LABELS.size)
    }

    @Test fun bermudaRowReadsLikeTheOtherGradeRows() {
        val r = askBm("Coral Ladle Bistro", "7 Reid St, Hamilton HM 11, Bermuda")!!
        assertEquals("Food hygiene grade: A (Good)", r.headline)
        assertEquals("A", r.grade)
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("2026-06-10", r.lastDate)
        assertEquals("Government of Bermuda, Department of Health", r.authority)
        assertEquals("https://www.scoresonthedoors.bm/establishments/101", r.sourceUrl)
        assertEquals("RESULT", r.kind)
        assertEquals(
            listOf(InspectionEntry("2026-06-10", "Food hygiene grade: A (Good)", InspectionStatus.PASS, null), InspectionEntry("2025-12-12", "Food hygiene grade: B (Satisfactory)", InspectionStatus.PASS, null)),
            r.history,
        )
        // the list and one page: the list through the larger-cap read, the page through the plain one
        assertEquals(listOf(BermudaScoresSource.URL), http.large)
        assertEquals(listOf("https://www.scoresonthedoors.bm/establishments/101"), http.gets)
    }

    @Test fun bermudaEveryGradeThroughTheWholeLookup() {
        val d = askBm("Salt Petrel Grill", "30 Front St, Hamilton HM 12, Bermuda")!!
        assertEquals("Food hygiene grade: D (Poor)", d.headline)
        assertEquals(InspectionStatus.FAIL, d.status)
        assertEquals(listOf("2026-02-11", "2025-08-01"), d.history.map { it.date })
        assertEquals(InspectionStatus.CLOSED, askBm("Tide Table Pizza", "3 Burnaby St, Hamilton, Bermuda")!!.status)
        assertEquals("Food hygiene grade: S (Suspended)", askBm("Tide Table Pizza", "3 Burnaby St, Hamilton, Bermuda")!!.headline)
        val p = askBm("Marlin Quay Deli", "14 Queen St, Hamilton, Bermuda")!!
        assertEquals("Food hygiene grade: P (Provisional)", p.headline)
        assertNull(p.status)
        assertEquals(InspectionStatus.CONDITIONAL, askBm("Grey Cormorant Bakery", "5 Court St, Hamilton, Bermuda")!!.status)
        val r = askBm("Hollow Bell Tavern", "1 Duke of Kent St, St George's, Bermuda")!!
        assertEquals(InspectionStatus.CLOSED, r.status)
        assertEquals("Food hygiene grade: R (Revoked)", r.headline)
        assertEquals(InspectionStatus.PASS, askBm("Smith and Daughters Fish Bar", "4 Pitts Bay Rd, Pembroke, Bermuda")!!.status)
    }

    @Test fun bermudaNeverMatchesOnAnythingWeaker() {
        // same street, another business: no premises of that name is listed, so nothing is asked of any page
        http.gets.clear()
        assertNull(askBm("Blue Anchor Pizzeria", "7 Reid St, Hamilton, Bermuda"))
        assertTrue(http.gets.isEmpty())
        // a listed name at a street that is not its page's street: the page decides, and it disagrees
        assertNull(askBm("Salt Petrel Grill", "7 Reid St, Hamilton, Bermuda"))
        assertNull(askBm("Coral Ladle Bistro", "9 Reid St, Hamilton, Bermuda")) // another house number
        assertNull(askBm("Coral Ladle Bistro", "7 Church St, Hamilton, Bermuda")) // another street, the same number
        // the name in the wrong parish (the address names Paget; the premises are in Hamilton and Devonshire): no page is read
        http.gets.clear()
        assertNull(askBm("Coral Ladle Bistro", "7 Reid St, Paget, Bermuda"))
        assertTrue(http.gets.isEmpty())
        // a name alone, or an address with no house number: nothing is fetched at all
        val fresh = Fake(list, pages, pk)
        val s = BermudaScoresSource(fresh) { now }
        assertNull(runBlocking { s.lookup("Coral Ladle Bistro", "Reid Street, Hamilton, Bermuda", 32.29, -64.78) })
        assertNull(runBlocking { s.lookup("Coral Ladle Bistro", "Hamilton, Bermuda", 32.29, -64.78) })
        assertNull(runBlocking { s.lookup("Coral Ladle Bistro", null, 32.29, -64.78) })
        assertTrue(fresh.large.isEmpty() && fresh.gets.isEmpty())
    }

    @Test fun bermudaAsksAtMostTwoPagesAndKeepsEverythingSevenDays() {
        // two premises of one name (Hamilton and Devonshire) and no parish named: both pages are read, never a third
        http.gets.clear()
        assertNull(askBm("Coral Ladle Bistro", "11 Middle Rd, Bermuda"))
        assertEquals(2, http.gets.size)
        // the second premises answers to its own street
        assertEquals("Food hygiene grade: B (Satisfactory)", askBm("Coral Ladle Bistro", "9 Middle Rd, Bermuda")!!.headline)
        // the list once, each page once, until the week is out
        assertEquals(1, http.large.size)
        assertEquals(2, http.gets.size)
        now += 6L * 24 * 3600 * 1000
        askBm("Coral Ladle Bistro", "7 Reid St, Hamilton, Bermuda")
        assertEquals(1, http.large.size)
        now += 2L * 24 * 3600 * 1000
        askBm("Coral Ladle Bistro", "7 Reid St, Hamilton, Bermuda")
        assertEquals(2, http.large.size)
        assertEquals(3, http.gets.size)
    }

    @Test fun bermudaParishesFromAnAddress() {
        assertEquals(setOf("hamilton", "cityofhamilton"), BermudaScoresSource.parishesNamed("7 Reid St, Hamilton HM 11, Bermuda"))
        assertEquals(setOf("cityofhamilton"), BermudaScoresSource.parishesNamed("7 Reid St, City of Hamilton, Bermuda"))
        assertEquals(setOf("stgeorges"), BermudaScoresSource.parishesNamed("1 Duke of Kent St, St. George's, Bermuda"))
        assertEquals(setOf("stgeorges"), BermudaScoresSource.parishesNamed("1 Duke of Kent St, Saint George's, Bermuda"))
        assertEquals(setOf("paget"), BermudaScoresSource.parishesNamed("7 Reid St, Paget Parish HM 05, Bermuda"))
        assertTrue(BermudaScoresSource.parishesNamed("7 Reid St, Bermuda").isEmpty())
        assertEquals("stgeorges", BermudaScoresSource.parishKey("ST. GEORGE'S"))
        assertEquals("sandys", BermudaScoresSource.parishKey("SANDY'S"))
    }

    @Test fun bermudaFailureIsAnErrorAndANotFoundIsAMiss() {
        val broken = BermudaScoresSource({ throw InspectionFetchException("http 503") }) { now }
        try { runBlocking { broken.lookup("Coral Ladle Bistro", "7 Reid St, Hamilton, Bermuda", 32.29, -64.78) }; throw AssertionError("expected a failure") } catch (e: InspectionFetchException) { /* not cached */ }
        assertNull(runBlocking { BermudaScoresSource({ null }) { now }.lookup("Coral Ladle Bistro", "7 Reid St, Hamilton, Bermuda", 32.29, -64.78) })
        val junk = BermudaScoresSource({ "<html>maintenance</html>" }) { now }
        try { runBlocking { junk.lookup("Coral Ladle Bistro", "7 Reid St, Hamilton, Bermuda", 32.29, -64.78) }; throw AssertionError("expected a failure") } catch (e: InspectionFetchException) { /* not cached */ }
    }

    // ---- Punjab

    @Test fun punjabParsesTheListWithoutOwnersOrPhones() {
        val rows = pj.parse(pk)
        // eight rows, the one with no position is left out
        assertEquals(7, rows.size)
        val s = rows.first { it.name == "Saffron Lane Kitchen" && it.stars == 5 }
        assertEquals(31.512, s.lat, 1e-9)
        assertEquals(74.343, s.lng, 1e-9)
        assertEquals("2026-12-03", s.date)
        assertEquals("Extra Ordinary", s.title)
        assertEquals(91.0, s.score!!, 0.0)
        assertEquals(100.0, s.total!!, 0.0)
        // no field of the model, in the wire class or the parsed one, can hold an owner or a phone number, and no value does
        for (c in listOf(PkRow::class.java, PkPlace::class.java)) {
            assertFalse(c.simpleName, c.declaredFields.any { f -> listOf("owner", "contact", "phone", "mobile").any { it in f.name.lowercase() } })
        }
        val values = rows.joinToString("|") { p -> PkPlace::class.java.declaredFields.joinToString(",") { f -> f.isAccessible = true; "${f.get(p)}" } }
        assertFalse(values.contains("Invented"))
        assertFalse(values.contains("30012"))
        assertEquals(PunjabStarSource.BODY, """{"BuisnessName":"","DistrictId":0,"StarCount":0,"RestaurantCount":0,"CurrentPage":0}""")
    }

    @Test fun punjabLevels() {
        for (n in listOf(5, 4, 3)) assertEquals(InspectionStatus.PASS, PunjabStarSource.status(n))
        assertEquals(InspectionStatus.CONDITIONAL, PunjabStarSource.status(2))
        assertEquals(InspectionStatus.FAIL, PunjabStarSource.status(1))
        assertEquals(InspectionStatus.FAIL, PunjabStarSource.status(0))
        assertNull(PunjabStarSource.status(6))
    }

    @Test fun punjabMatchesByNameAndPosition() {
        val r = askPk("Saffron Lane Kitchen", 31.5121, 74.3431)!!
        assertEquals("Punjab Food Authority rating: 5 stars (score 91 of 100)", r.headline)
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("5", r.grade)
        assertEquals("Extra Ordinary", r.statusText)
        assertEquals("2026-12-03", r.lastDate)
        assertEquals("Punjab Food Authority", r.authority)
        assertEquals("https://starrating.pfa.gop.pk/", r.sourceUrl)
        assertEquals(listOf(InspectionEntry("2026-12-03", r.headline, InspectionStatus.PASS, null)), r.history)
        assertEquals("Punjab Food Authority rating: 4 stars (score 84.5 of 100)", askPk("Ravi Bank Grill", 31.4800, 74.4001)!!.headline)
        assertEquals(InspectionStatus.PASS, askPk("Anarkali Chai House", 31.5660, 74.3120)!!.status)
        val two = askPk("Model Town Bakers", 31.4830, 74.3250)!!
        assertEquals(InspectionStatus.CONDITIONAL, two.status)
        assertEquals("Punjab Food Authority rating: 2 stars (score 61 of 100)", two.headline)
        val one = askPk("Cantt Kebab Corner", 31.5200, 74.3800)!!
        assertEquals(InspectionStatus.FAIL, one.status)
        assertEquals("Punjab Food Authority rating: 1 star (score 40 of 100)", one.headline)
        // a near-identical name 130 m from the listed position is the lone twin the matcher takes out to 150 m
        assertNotNull(askPk("Saffron Lane Kitchen", 31.5132, 74.3430))
    }

    @Test fun punjabNeverMatchesOnAnythingWeaker() {
        // the same street and area, another business
        assertNull(askPk("Blue Anchor Pizzeria", 31.5120, 74.3430))
        assertNull(askPk("Johar Town Dastarkhwan Express Grill", 31.5120, 74.3430))
        // the name alone, a long way from every listed premises of that name
        assertNull(askPk("Saffron Lane Kitchen", 31.6000, 74.5000))
        // the same name 500 m from the listed position
        assertNull(askPk("Saffron Lane Kitchen", 31.5165, 74.3430))
        // a listed premises with no position never matches
        assertNull(askPk("No Position Dhaba", 31.5200, 74.3800))
        // the second branch of the name stands far away and is found only there
        assertEquals("Punjab Food Authority rating: 3 stars (score 78 of 100)", askPk("Saffron Lane Kitchen", 31.4001, 74.2001)!!.headline)
    }

    @Test fun punjabOnePostAndSevenDays() {
        askPk("Saffron Lane Kitchen", 31.5121, 74.3431)
        askPk("Ravi Bank Grill", 31.4800, 74.4001)
        assertEquals(listOf(PunjabStarSource.BODY), http.posts)
        now += 6L * 24 * 3600 * 1000
        askPk("Ravi Bank Grill", 31.4800, 74.4001)
        assertEquals(1, http.posts.size)
        now += 2L * 24 * 3600 * 1000
        askPk("Ravi Bank Grill", 31.4800, 74.4001)
        assertEquals(2, http.posts.size)
    }

    @Test fun punjabFailureIsAnErrorAndAnEmptyAnswerIsNot() {
        val plainOnly = PunjabStarSource({ "x" }) { now }
        assertNull(runBlocking { plainOnly.lookup("Saffron Lane Kitchen", null, 31.512, 74.343) }) // no POST transport: nothing asked
        val bad = object : InspectionHttp, InspectionForm {
            override suspend fun get(url: String): String? = null
            override suspend fun post(url: String, body: String, contentType: String): String? = "<html>maintenance</html>"
        }
        try { runBlocking { PunjabStarSource(bad) { now }.lookup("Saffron Lane Kitchen", null, 31.512, 74.343) }; throw AssertionError("expected a failure") } catch (e: InspectionFetchException) { /* not cached */ }
        val notFound = object : InspectionHttp, InspectionForm {
            override suspend fun get(url: String): String? = null
            override suspend fun post(url: String, body: String, contentType: String): String? = null
        }
        assertNull(runBlocking { PunjabStarSource(notFound) { now }.lookup("Saffron Lane Kitchen", null, 31.512, 74.343) })
    }

    // ---- both

    @Test fun coverage() {
        val places = mapOf(
            "Hamilton Bermuda" to (32.2942 to -64.7839), "St George's Bermuda" to (32.3800 to -64.6800), "Somerset Bermuda" to (32.3000 to -64.8700),
            "Lahore" to (31.5204 to 74.3587), "Islamabad" to (33.6844 to 73.0479), "Rawalpindi" to (33.5651 to 73.0169), "Faisalabad" to (31.4504 to 73.1350),
            "Karachi" to (24.8607 to 67.0011), "Delhi" to (28.6139 to 77.2090), "Amritsar" to (31.6340 to 74.8723), "Chandigarh" to (30.7333 to 76.7794),
            "Miami" to (25.7617 to -80.1918), "Halifax" to (44.6488 to -63.5752),
        )
        for ((n, p) in places) {
            val inBm = bm.covers(p.first, p.second, null)
            val inPk = pj.covers(p.first, p.second, null)
            when (n) {
                "Hamilton Bermuda", "St George's Bermuda", "Somerset Bermuda" -> { assertTrue(n, inBm); assertFalse(n, inPk) }
                "Lahore", "Islamabad", "Rawalpindi", "Faisalabad" -> { assertTrue(n, inPk); assertFalse(n, inBm) }
                else -> { assertFalse(n, inBm); assertFalse(n, inPk) }
            }
        }
    }

    @Test fun theCatalogAsksTheRightSourceOnly() {
        val all = FoodInspections(bermudaPunjabSources(http), InspectionCache(null) { now })
        val b = runBlocking { all.lookup("Coral Ladle Bistro", "7 Reid St, Hamilton HM 11, Bermuda", 32.2942, -64.7839) }!!
        assertEquals("bm-scores", b.sourceId)
        assertTrue(http.posts.isEmpty())
        val p = runBlocking { all.lookup("Saffron Lane Kitchen", "Gulberg III, Lahore", 31.5121, 74.3431) }!!
        assertEquals("pk-pfa-star", p.sourceId)
        assertEquals(1, http.large.size)
        assertEquals(1, http.posts.size)
        // the two are in the full catalog, after the islands
        val ids = FoodInspections.all(app.vela.core.safety.SafetyFetcher(app.vela.core.safety.SafetyHttp { _, _, _ -> null }), http).map { it.id }
        assertTrue(ids.indexOf("bm-scores") > ids.indexOf("gg-fhis"))
        assertTrue("pk-pfa-star" in ids)
    }
}
