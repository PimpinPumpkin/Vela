package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * sp-hyg-b2-1206: Durham, Grand Erie, Vancouver Coastal, Windsor-Essex, Interior Health and Eastern Ontario. The fixtures (core/src/test/resources/inspect/hy2_*) are the portals' own replies
 * saved 2026-12-06 a few seconds apart, trimmed to the rows these tests ask about; owner, phone and inspector fields are blank or dropped. No network.
 */
class InspectHyg2Test {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()

    /** A Hedgerow portal: every search or list POST gets one body; the other calls get the route whose key the URL contains. */
    private class Hedgerow(val body: String, val routes: Map<String, String> = emptyMap()) : InspectionHttp, InspectionForm {
        val posts = ArrayList<String>()
        val gets = ArrayList<String>()
        override suspend fun get(url: String): String? { gets.add(url); return routes.entries.firstOrNull { it.key in url }?.value }
        override suspend fun post(url: String, body: String, contentType: String): String? { posts.add("$url $body"); return this.body }
        override suspend fun postLarge(url: String, body: String, contentType: String, maxBytes: Long): String? { posts.add("$url $body"); return this.body }
    }

    /** A Hedgehog or Drupal portal: the disclaimer page until the Accept button is posted (when [disclaimer] is set), then the route whose key the URL contains. */
    private class Portal(val routes: Map<String, String>, val disclaimer: String? = null) : InspectionHttp, InspectionForm {
        val gets = ArrayList<String>()
        val posts = ArrayList<String>()
        private var accepted = disclaimer == null
        override suspend fun get(url: String): String? {
            gets.add(url)
            if (!accepted) return disclaimer
            return routes.entries.firstOrNull { it.key in url }?.value
        }
        override suspend fun post(url: String, body: String, contentType: String): String? { posts.add("$url $body"); accepted = true; return "" }
    }

    // ---- Durham Region

    @Test fun durhamShowsItsHazardRatingFromOneSearch() = runBlocking {
        val server = Hedgerow(text("hy2_durham_bond.json"))
        val s = HedgerowSource(Hyg2Sites.durham, server)
        assertTrue(s.covers(43.8971, -78.8658, null)) // Oshawa
        assertFalse(s.covers(43.6532, -79.3832, null)) // Toronto
        val r = s.lookup("AHJUSSI", "31 Bond St E, Oshawa, ON L1G 1A8, Canada", 43.8986, -78.8628)
        assertNotNull(r)
        r!!
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Low hazard rating", r.headline)
        assertEquals("2026-09-01", r.lastDate)
        assertEquals("RESULT", r.kind)
        assertEquals("Durham Region Health Department", r.authority)
        assertEquals(1, server.posts.size)
        assertTrue(server.posts[0], server.posts[0].startsWith("https://healthinspections.durham.ca/api/v0/portal/disclosure/program/facilities "))
        assertTrue(server.posts[0].lowercase().contains("\"criteria\":\"ahjussi\""))
        val c = s.lookup("Ciao Amici", "8 Bond St W, Oshawa, ON L1G 1A2, Canada", 43.8985, -78.8645)!!
        assertEquals("2026-11-03", c.lastDate)
        assertNull(s.lookup("Nowhere Noodle Bar", "9 Bond St W, Oshawa, ON L1G 1A2, Canada", 43.8985, -78.8645))
    }

    // ---- Grand Erie

    @Test fun grandErieShowsItsLetterOnTheColorTheSiteDraws() = runBlocking {
        val server = Hedgerow(text("hy2_grand_erie_list.json"))
        val s = HedgerowSource(Hyg2Sites.grandErie, UnitLeadHttp(server))
        assertTrue(s.covers(43.1394, -80.2644, null)) // Brantford
        assertTrue(s.covers(42.8392, -80.3038, null)) // Simcoe
        assertFalse(s.covers(43.6532, -79.3832, null)) // Toronto
        val a = s.lookup("A&W", "30 Lynden Rd, Brantford, ON N3R 8A4, Canada", 43.1215, -80.2290)!!
        assertEquals(InspectionStatus.PASS, a.status)
        assertEquals("Rating A (green)", a.headline)
        assertEquals("A", a.statusText)
        assertEquals("2026-08-05", a.lastDate)
        val b = s.lookup("Hakka Hut", "48 Dalhousie St, Brantford, ON N3T 2H8, Canada", 43.1394, -80.2644)!!
        assertEquals(InspectionStatus.PASS, b.status)
        assertEquals("Rating B (light green)", b.headline)
        val c = s.lookup("Rangoli - Flavors of South", "265 King George Rd, Brantford, ON N3R 5L4, Canada", 43.1560, -80.2450)!!
        assertEquals(InspectionStatus.CONDITIONAL, c.status)
        assertEquals("Rating C (yellow)", c.headline)
        assertEquals("2026-11-17", c.lastDate)
        val x = s.lookup("Tandoori Nation", "61 Lynden Rd, Brantford, ON N3R 7J9, Canada", 43.1230, -80.2290)!!
        assertEquals(InspectionStatus.CLOSED, x.status)
        assertEquals("Closure", x.headline)
        assertEquals("2026-11-23", x.lastDate)
        // the whole unit list is one POST, kept for the next places
        assertEquals(1, server.posts.size)
        assertFalse(server.posts[0].contains("criteria"))
        assertTrue(server.posts[0].contains("42635db8-42d9-47bb-b797-0bed66de3b46"))
    }

    // ---- Vancouver Coastal Health

    @Test fun vancouverCoastalShowsDatesAndCriticalCountsBecauseTheRatingIsRedacted() = runBlocking {
        val id = "fa467418-3902-4e83-ab5e-ccc6334b73e8"
        val server = Hedgerow(text("hy2_vch_chicken.json"), mapOf("/facility/$id/inspectionDetails/" to text("hy2_vch_dave_details.json")))
        val s = VchSource(server)
        assertTrue(s.covers(49.2827, -123.1207, null)) // Vancouver
        assertFalse(s.covers(49.2488, -122.9805, null)) // Burnaby, Fraser Health
        val r = s.lookup("Dave's Hot Chicken", "901 Granville St, Vancouver, BC V6Z 1L3, Canada", 49.2799, -123.1239)
        assertNotNull(r)
        r!!
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("RESULT", r.kind)
        assertEquals("No critical infractions", r.headline)
        assertEquals("2026-10-06", r.lastDate)
        assertEquals("Vancouver Coastal Health", r.authority)
        assertEquals(listOf("2026-10-06", "2026-08-05", "2026-06-17"), r.history.map { it.date })
        assertTrue(r.history.all { it.status == InspectionStatus.PASS })
        assertEquals(1, server.posts.size)
        assertEquals(1, server.gets.size)
        assertEquals("https://inspections.vch.ca/api/v0/portal/disclosure/program/bfecaebb-8c76-43aa-be0d-6a00092ac5f1/facility/$id/inspectionDetails/", server.gets[0])
    }

    @Test fun vancouverCoastalCountsEveryInspectionNewestFirst() {
        val s = VchSource(Hedgerow(""))
        val r = s.record("79017519-12c0-40c3-b3d9-766cda12036c", text("hy2_vch_aw_details.json"))!!
        assertEquals(16, r.history.size)
        assertEquals(listOf("2026-10-16", "2026-07-31", "2026-07-23"), r.history.take(3).map { it.date })
        assertEquals("2 critical infractions", r.history[2].result)
        assertEquals(2, r.history[2].violations)
        assertEquals(InspectionStatus.CONDITIONAL, r.history[2].status)
        assertEquals(InspectionStatus.PASS, r.history[0].status)
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("1 critical infraction", r.history[5].result)
        assertEquals(InspectionStatus.CONDITIONAL, r.history[5].status)
        // a critical infraction on the latest inspection makes the row amber
        val amber = s.record("x", """[{"inspectionDate":"2026-11-02T10:00:00-07:00","criticalInfractionCount":1},{"inspectionDate":"2026-05-02T10:00:00-07:00","criticalInfractionCount":0},{"inspectionDate":"2026-01-02T10:00:00-07:00"}]""")!!
        assertEquals(InspectionStatus.CONDITIONAL, amber.status)
        assertEquals("RESULT", amber.kind)
        assertEquals(null, amber.history[2].status) // no count: neutral
        assertNull(s.record("x", "[]"))
        assertNull(s.record("x", "not json"))
    }

    @Test fun vancouverCoastalAPlaceNotInTheSearchAsksNoHistory() = runBlocking {
        val server = Hedgerow(text("hy2_vch_chicken.json"))
        val s = VchSource(server)
        assertNull(s.lookup("Nowhere Noodle Bar", "999 Granville St, Vancouver, BC", 49.2787, -123.1232))
        assertEquals(0, server.gets.size)
        assertEquals(3, server.posts.size) // each name word of three letters or more is tried, three at most
        val rows = s.rows(text("hy2_vch_chicken.json"))
        assertEquals(5, rows.size)
        assertEquals("Dave's Hot Chicken", rows.first { it.id == "fa467418-3902-4e83-ab5e-ccc6334b73e8" }.name)
        assertEquals(listOf("bar", "noodle", "nowhere"), s.words("Nowhere Noodle Bar", "999 Granville St, Vancouver, BC").map { it.lowercase() }.sorted())
    }

    // ---- Windsor-Essex County

    private fun windsor(p: Portal) = HedgehogCellsSource(Hyg2Sites.windsor, p)

    private val windsorRoutes get() = mapOf(
        "/Search?SearchText=" to text("hy2_win_search_keifuku.html"),
        "/Facility/Details/6cc94134-f4c4-4059-9b51-a75a28dd6598" to text("hy2_win_fac_keifuku.html"),
        "/Inspection/Details/93c0a148-8779-4277-9d9c-00243af2bc77" to text("hy2_win_insp_clean.html"),
    )

    @Test fun windsorShowsSatisfactoryFromTheLatestInspectionPage() = runBlocking {
        val p = Portal(windsorRoutes, text("hy2_win_disclaimer.html"))
        val s = windsor(p)
        assertTrue(s.covers(42.3149, -83.0364, null)) // Windsor
        assertFalse(s.covers(43.6532, -79.3832, null))
        val r = s.lookup("Keifuku Sushi Restaurant", "532 Pelissier St, Windsor, ON N9A 4L1, Canada", 42.3145, -83.0381)
        assertNotNull(r)
        r!!
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Satisfactory, no infractions noted", r.headline)
        assertEquals("2026-09-25", r.lastDate)
        assertEquals("RESULT", r.kind)
        assertEquals("Windsor-Essex County Health Unit", r.authority)
        assertEquals("https://disclosure55.wechu.org/disclosure/Facility/Details/6cc94134-f4c4-4059-9b51-a75a28dd6598", r.sourceUrl)
        // the disclaimer: the search, the Accept post, the search again, then the facility and its latest inspection
        assertEquals(listOf("https://disclosure55.wechu.org/disclosure/?returnUrl=%2Fdisclosure%2FFoodSafety%2FSearch%3FSearchText%3Dkeifuku%2520windsor%26viewMode%3DTable AcceptDisclaimerButton="), p.posts)
        assertEquals(4, p.gets.size)
        assertTrue(p.gets[0], p.gets[0].startsWith("https://disclosure55.wechu.org/disclosure/FoodSafety/Search?SearchText="))
        assertTrue(p.gets.last().endsWith("/disclosure/Inspection/Details/93c0a148-8779-4277-9d9c-00243af2bc77"))
    }

    @Test fun windsorListRowsAndFacilityPageAreReadByCellClass() {
        val s = windsor(Portal(emptyMap()))
        val rows = s.cards(text("hy2_win_search_keifuku.html"), "Facility")
        assertEquals(1, rows.size)
        assertEquals("Keifuku Sushi Restaurant", rows[0]["facilityName"])
        assertEquals("532 Pelissier St, Windsor ON N9A 4L1", rows[0]["siteAddress"])
        assertEquals("Restaurant (Full Service)", rows[0]["facilityType"])
        assertEquals("25-Sep-2026", rows[0]["lastInspectionDate"])
        val visits = s.cards(text("hy2_win_fac_keifuku.html"), "Inspection")
        assertEquals(3, visits.size)
        assertEquals(listOf("2026-09-25", "2026-04-17", "2025-04-15"), visits.map { s.cardDay(it["inspectionDate"]) })
        assertEquals("Required", visits[0]["inspectionType"])
    }

    @Test fun eachSearchTextIsOneNameWordWithTheCityAndTheRarerWordsAreTriedToo() {
        val t = windsor(Portal(emptyMap())).terms("Keifuku Japanese Restaurant", "532 Pelissier St, Windsor, ON N9A 4L1, Canada")
        assertTrue(t.toString(), t.size in 2..3)
        assertTrue(t.toString(), t.all { it.endsWith(" Windsor") })
        assertTrue(t.toString(), t.any { it.startsWith("keifuku", ignoreCase = true) })
        assertEquals(listOf("Bamboo"), windsor(Portal(emptyMap())).terms("Bamboo", null).map { it.substringBefore(' ') }.map { it.replaceFirstChar(Char::uppercase) })
    }

    @Test fun windsorAnItemListedIsANeutralCountNotAVerdict() {
        val s = windsor(Portal(emptyMap()))
        val key = "/disclosure/Facility/Details/x"
        val a = s.resultRecord(key, "2026-03-02", text("hy2_win_insp_noncompliant.html"))!!
        assertNull(a.status)
        assertEquals("COUNT", a.kind)
        assertEquals("1 infraction", a.headline)
        val b = s.resultRecord(key, "2026-03-02", text("hy2_win_insp_corrected.html"))!!
        assertNull(b.status)
        assertEquals("1 infraction", b.headline)
        assertNull(s.resultRecord(key, "2026-03-02", "<html>nothing here</html>"))
    }

    // ---- Interior Health

    private val interiorRoutes get() = mapOf(
        "/Food/Search?SearchText=" to text("hy2_ih_search_antico.html"),
        "/Facility/Details/b57fb7a8-d5a0-432d-80b0-18e26ca33a77" to text("hy2_ih_fac_antico.html"),
    )

    @Test fun interiorHealthShowsInfractionCountsFromTheFacilityPageInTwoRequests() = runBlocking {
        val disclaimer = """<form action="/" method="post"><input class="button" type="submit" value="Accept" name="AcceptDisclaimerButton" /></form>"""
        val p = Portal(interiorRoutes, disclaimer)
        val s = HedgehogCellsSource(Hyg2Sites.interior, p)
        assertTrue(s.covers(49.8880, -119.4960, null)) // Kelowna
        assertFalse(s.covers(49.2827, -123.1207, null)) // Vancouver
        assertFalse(s.covers(38.5449, -121.7405, null)) // Davis, CA
        val r = s.lookup("Antico Pizza Napoletana", "347 Bernard Ave, Kelowna, BC V1Y 6N6, Canada", 49.8870, -119.4960)
        assertNotNull(r)
        r!!
        assertEquals(InspectionStatus.PASS, r.status) // only non-critical infractions
        assertEquals("RESULT", r.kind)
        assertEquals("3 non-critical infractions", r.headline)
        assertEquals("2026-08-13", r.lastDate)
        assertEquals("3", r.grade)
        assertEquals("Interior Health", r.authority)
        assertEquals(7, r.history.size)
        assertEquals("No infractions", r.history[1].result)
        assertEquals("1 critical and 1 non-critical infractions", r.history[2].result)
        assertEquals(2, r.history[2].violations)
        assertEquals(InspectionStatus.CONDITIONAL, r.history[2].status) // one critical infraction
        assertEquals(InspectionStatus.PASS, r.history[1].status) // none
        assertEquals(listOf("https://hedgehogportal.interiorhealth.ca/ AcceptDisclaimerButton="), p.posts)
        assertEquals("https://hedgehogportal.interiorhealth.ca/Facility/Details/b57fb7a8-d5a0-432d-80b0-18e26ca33a77", r.sourceUrl)
        // search, accept, search again, facility: no inspection page is needed because the counts are on the facility page
        assertEquals(3, p.gets.size)
    }

    // ---- Eastern Ontario

    private val eohuRoutes get() = mapOf(
        "?keyword=esca" to text("hy2_eohu_search_esca.html"),
        "/en/facility/CD69E99E-C26C-4435-94A5-B402B711BEC8" to text("hy2_eohu_fac_esca.html"),
    )

    @Test fun easternOntarioShowsItsPassAndTheHistoryOfTheFacility() = runBlocking {
        val p = Portal(eohuRoutes)
        val s = EohuSource(Hyg2Sites.eohu, p)
        assertTrue(s.covers(45.0213, -74.7289, null)) // Cornwall
        assertFalse(s.covers(45.4215, -75.6972, null)) // Ottawa
        val r = s.lookup("Esca Gourmet Pizza + Bar", "317 Pitt St, Cornwall, ON K6J 3R1, Canada", 45.0213, -74.7289)
        assertNotNull(r)
        r!!
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Passed inspection", r.headline)
        assertEquals("Pass", r.statusText)
        assertEquals("2026-09-10", r.lastDate)
        assertEquals("RESULT", r.kind)
        assertEquals("Eastern Ontario Health Unit", r.authority)
        assertEquals(listOf("2026-09-10", "2026-04-13", "2025-12-16", "2025-03-12"), r.history.map { it.date })
        assertTrue(r.history.all { it.status == InspectionStatus.PASS })
        assertEquals("https://www.eohu.ca/en/facility/CD69E99E-C26C-4435-94A5-B402B711BEC8", r.sourceUrl)
        // the longest words found nothing and the third word found the place: three searches, one facility page, no disclaimer
        assertTrue(p.gets.toString(), p.gets.size in 2..4)
        assertEquals(0, p.posts.size)
    }

    @Test fun easternOntarioListAndHistoryRowsAreRead() {
        val s = EohuSource(Hyg2Sites.eohu, Portal(emptyMap()))
        val rows = s.rows(text("hy2_eohu_search_esca.html"))
        assertEquals(3, rows.size)
        assertEquals("L'ESCALE RESTAURANT", rows[0].name)
        assertEquals("1027 Main Street East, Hawkesbury, K6A 1B5", rows[0].address)
        assertEquals("2026-10-29", rows[0].date)
        assertEquals("Pass", rows[0].result)
        assertEquals("/en/facility/CD69E99E-C26C-4435-94A5-B402B711BEC8", rows[1].href)
    }

    @Test fun easternOntarioAClosureIsRedAndTheFacilityKeepsItsNewerPass() {
        val s = EohuSource(Hyg2Sites.eohu, Portal(emptyMap()))
        val v = s.visits(text("hy2_eohu_fac_closure.html"))
        assertEquals(6, v.size)
        val row = EohuSource.Row("/en/facility/EA17E9A0-AE6D-4EB5-8E65-83613B588751", "MARY BROWN'S", "1718 Vincent Massey Drive, Ontario, K6H 5R6", "2026-11-02", "Pass")
        val r = s.record(row, v)!!
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("2026-11-02", r.lastDate)
        val closure = r.history.single { it.date == "2026-10-05" }
        assertEquals(InspectionStatus.CLOSED, closure.status)
        assertEquals("Closure", closure.result)
        // an inspection that closed the place and nothing newer is red
        val last = s.record(row, v.filter { it.date <= "2026-10-05" })!!
        assertEquals(InspectionStatus.CLOSED, last.status)
        assertEquals("Closure", last.statusText)
    }

    @Test fun easternOntarioWordsMapToTheStatusColors() {
        val s = EohuSource(Hyg2Sites.eohu, Portal(emptyMap()))
        assertEquals(InspectionStatus.PASS, s.status("Pass").first)
        assertEquals(InspectionStatus.CONDITIONAL, s.status("Conditional Pass").first)
        assertEquals(InspectionStatus.CLOSED, s.status("Closure").first)
        assertNull(s.status("Unrated").first)
        assertEquals("Unrated", s.status("Unrated").second)
    }

    // ---- unit leads of Hedgerow addresses

    @Test fun aUnitWrittenBeforeTheStreetNumberIsDroppedAndNothingElse() {
        assertEquals("39 King George Rd, Brantford Ontario N3R 5K1", stripUnitLead("9 39 King George Rd, Brantford Ontario N3R 5K1"))
        assertEquals("265 King George Rd, Brantford ON N3R 5L4", stripUnitLead("101B 265 King George Rd, Brantford ON N3R 5L4"))
        assertEquals("360 Conklin Road, Brantford ON", stripUnitLead("E-1 360 Conklin Road, Brantford ON"))
        assertEquals("50 Market Street South, Brantford ON", stripUnitLead("210-F3 50 Market Street South, Brantford ON"))
        assertEquals("230 Shellard Lane, Brantford ON", stripUnitLead("C3 230 Shellard Lane, Brantford ON"))
        assertEquals("61 Lynden Rd, Brantford ON", stripUnitLead("B5B 61 Lynden Rd, Brantford ON"))
        assertEquals("225 Henry St, Brantford ON", stripUnitLead("Unit 2B 225 Henry St, Brantford ON"))
        assertEquals("320 Colborne Street W, Brantford ON", stripUnitLead("2 320 Colborne Street W, Brantford ON"))
        assertEquals("272 Bernard Ave, Kelowna BC", stripUnitLead("1-272 Bernard Ave, Kelowna BC"))
        assertEquals("80 King St W, Toronto", stripUnitLead("Suite 5 - 80 King St W, Toronto"))
        assertEquals("609 Granville St, Vancouver BC", stripUnitLead("101 609 Granville St, Vancouver BC"))
        for (keep in listOf("48 Dalhousie St, Brantford ON", "10 20 Street NW, Springfield", "22 11th Street, Brantford ON", "1000 5 Ave SW, Springfield", "1 Yonge St, Toronto ON", "42 1/2 Market St, Brantford ON", "A & W")) {
            assertEquals(keep, stripUnitLead(keep))
        }
    }

    @Test fun aWholeListReplyHasEverySiteAddressFixedAndNothingElseTouched() {
        val reply = text("hy2_grand_erie_list.json")
        val fixed = UnitLeadHttp(InspectionHttp { null }).fix(reply)
        assertTrue(fixed.contains("\"siteAddress\":\"265 King George Rd, Brantford ON N3R 5L4\""))
        assertFalse(fixed.contains("101B 265"))
        assertTrue(fixed.contains("\"siteAddress\":\"61 Lynden Rd, Brantford ON N3R 7J9\""))
        assertTrue(fixed.contains("\"siteAddress\":\"48 Dalhousie St, Brantford ON N3T 2H8\"")) // a plain address is left as it is
    }

    // ---- San Antonio (batch 1): every score neutral

    @Test fun sanAntonioShowsEveryScoreNeutral() {
        val s = HealthScoresSource(HsSites.all.first { it.id == "us-tx-sanantonio" }, InspectionHttp { null })
        assertNull(s.status(30))
        assertNull(s.status(69))
        val r = s.record("9", listOf(HealthScoresSource.Visit("2026-11-01", 64), HealthScoresSource.Visit("2026-05-01", 91)))!!
        assertNull(r.status)
        assertEquals("COUNT", r.kind)
        assertEquals("Inspection score 64 of 100", r.headline)
        assertEquals("Inspection score 91 of 100", r.history[1].result)
        assertTrue(r.history.all { it.status == null })
    }

    // ---- which sources of the whole catalog answer where, in the order the catalog asks them

    private val places = listOf(
        "Oshawa" to (43.8971 to -78.8658), "Ajax" to (43.8509 to -79.0204), "Pickering" to (43.8384 to -79.0868), "Brantford" to (43.1394 to -80.2644), "Simcoe" to (42.8392 to -80.3038),
        "Hamilton" to (43.2557 to -79.8711), "Windsor" to (42.3149 to -83.0364), "Amherstburg" to (42.1000 to -83.1000), "Cornwall" to (45.0213 to -74.7289), "Hawkesbury" to (45.6000 to -74.6000),
        "Rockland" to (45.5456 to -75.2863), "Vancouver" to (49.2827 to -123.1207), "Richmond" to (49.1666 to -123.1336), "North Vancouver" to (49.3200 to -123.0700), "West Vancouver" to (49.3280 to -123.1600),
        "Whistler" to (50.1163 to -122.9574), "Squamish" to (49.7016 to -123.1558), "Sechelt" to (49.4742 to -123.7547), "Burnaby" to (49.2488 to -122.9805), "Surrey" to (49.1900 to -122.8490),
        "Kelowna" to (49.8880 to -119.4960), "Kamloops" to (50.6745 to -120.3273), "Vernon" to (50.2670 to -119.2720), "Penticton" to (49.4991 to -119.5937), "Osoyoos" to (49.0320 to -119.4680),
        "Nelson" to (49.4928 to -117.2948), "Cranbrook" to (49.5097 to -115.7688), "Revelstoke" to (51.0000 to -118.1960), "Banff" to (51.1784 to -115.5708), "Davis" to (38.5449 to -121.7405), "Albany" to (42.6526 to -73.7562), "Buffalo" to (42.8864 to -78.8784),
    )

    private fun covering(name: String): List<String> {
        val p = places.first { it.first == name }.second
        return FoodInspections.all(app.vela.core.safety.SafetyFetcher(app.vela.core.safety.SafetyHttp { _, _, _ -> null }), InspectionHttp { null })
            .filter { it.covers(p.first, p.second, null) }.map { it.id }
    }

    @Test fun whereNoOlderCanadianSourceAnswersTheNewOneIsTheOnlyCanadianSource() {
        for ((city, mine) in listOf("Oshawa" to "ca-on-durham", "Brantford" to "ca-on-grand-erie", "Simcoe" to "ca-on-grand-erie", "Windsor" to "ca-on-windsor-essex", "Cornwall" to "ca-on-eohu", "Hawkesbury" to "ca-on-eohu", "Squamish" to "ca-bc-vch", "Nelson" to "ca-bc-interior-health", "Cranbrook" to "ca-bc-interior-health")) {
            val ids = covering(city)
            assertTrue("$city $ids", mine in ids)
            assertEquals("$city $ids", listOf(mine), ids.filter { it.startsWith("ca-") || it == "passorfail" })
        }
    }

    @Test fun whereTheAggregatorAlsoCoversACityTheAuthoritysOwnPortalIsAskedFirst() {
        for ((city, mine) in listOf("Vancouver" to "ca-bc-vch", "Richmond" to "ca-bc-vch", "North Vancouver" to "ca-bc-vch", "West Vancouver" to "ca-bc-vch", "Kelowna" to "ca-bc-interior-health",
            "Kamloops" to "ca-bc-interior-health", "Vernon" to "ca-bc-interior-health", "Penticton" to "ca-bc-interior-health", "Osoyoos" to "ca-bc-interior-health", "Revelstoke" to "ca-bc-interior-health",
            "Rockland" to "ca-on-eohu")) {
            val ids = covering(city)
            assertTrue("$city $ids", ids.indexOf(mine) in 0 until ids.indexOf("passorfail"))
        }
    }

    @Test fun grandErieDoesNotAskInHamiltonWhereItsOneMegabyteListHoldsNothing() {
        assertFalse(covering("Hamilton").toString(), "ca-on-grand-erie" in covering("Hamilton"))
        assertTrue("ca-on-grand-erie" in covering("Brantford"))
        assertTrue("ca-on-grand-erie" in covering("Simcoe"))
    }

    @Test fun newYorkSourcesDoNotAskInOntarioOrAnywhereOutsideTheUnitedStates() {
        for (city in listOf("Oshawa", "Ajax", "Pickering", "Brantford", "Windsor")) {
            val ids = covering(city)
            assertFalse("$city $ids", ids.any { it.startsWith("us-ny") })
        }
        for (city in listOf("Albany", "Buffalo")) {
            val ids = covering(city)
            assertTrue("$city $ids", "us-ny-doh" in ids && "us-ny-agmarkets" in ids)
        }
    }

    @Test fun noNewSourceAsksOutsideItsOwnHealthAuthority() {
        for (city in listOf("Burnaby", "Surrey", "Whistler", "Davis", "Sechelt")) {
            val ids = covering(city)
            assertEquals("$city $ids", emptyList<String>(), ids.filter { it in setOf("ca-on-durham", "ca-on-grand-erie", "ca-bc-vch", "ca-on-windsor-essex", "ca-bc-interior-health", "ca-on-eohu") })
        }
    }

    @Test fun theSixSourcesAreInTheCatalogWithUniqueIds() {
        val ids = hyg2Sources(InspectionHttp { null }).map { it.id }
        assertEquals(listOf("ca-on-durham", "ca-on-grand-erie", "ca-bc-vch", "ca-on-windsor-essex", "ca-bc-interior-health", "ca-on-eohu"), ids)
    }
}
