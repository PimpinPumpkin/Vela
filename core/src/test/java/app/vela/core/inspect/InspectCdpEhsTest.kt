package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * North Carolina counties and Salt Lake County on the CDP EHS portals (us-nc-cdpehs, us-ut-slco). The fixtures are the portals' replies saved 2026-12-06
 * (scripts, view state and the inspector and phone fields trimmed); the places are Charlotte and Salt Lake City restaurants. No network: the transport is a fake that counts
 * requests and answers a postback from the fixture its fields name.
 */
class InspectCdpEhsTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()

    private fun decode(s: String) = java.net.URLDecoder.decode(s, "UTF-8")

    private class Fake(val onGet: (String) -> String?, val onPost: (String, String) -> String?) : InspectionHttp, InspectionForm {
        val gets = ArrayList<String>()
        val posts = ArrayList<Pair<String, String>>()
        override suspend fun get(url: String): String? { gets.add(url); return onGet(url) }
        override suspend fun post(url: String, body: String, contentType: String): String? {
            val d = java.net.URLDecoder.decode(body, "UTF-8")
            posts.add(url to d)
            return onPost(url, d)
        }
    }

    // ---- North Carolina ----

    /** Answers a filter postback from the fixture the address (and name) filter names. */
    private fun ncFake(extra: (String) -> String? = { null }) = Fake({ null }) { _, b ->
        extra(b) ?: when {
            "SearchText=516 N GRAHAM" in b && "PREMISE_NAMEFilter=freshwaters" in b -> text("nc_freshwaters.html")
            "SearchText=317 S CHURCH" in b && "PREMISE_NAMEFilter=valhalla" in b -> text("nc_valhalla.html")
            "SearchText=201 W TRADE" in b && "PREMISE_NAMEFilter=mico" in b -> text("nc_mico_name.html")
            "SearchText=201 W TRADE" in b && "PREMISE_NAMEFilter" !in b -> text("nc_trade_address.html")
            else -> text("nc_aura_empty.html")
        }
    }

    private fun ncAsk(f: Fake, name: String, addr: String, lat: Double = 35.2270, lng: Double = -80.8430) = runBlocking { CdpNcSource(f).lookup(name, addr, lat, lng) }

    @Test fun charlotteFindsTheRestaurantByAddressAndNameInOneRequest() {
        val f = ncFake()
        val r = ncAsk(f, "Freshwaters Southern New Orleans", "516 N Graham St, Charlotte, NC 28202", 35.2340, -80.8418)!!
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("RESULT", r.kind)
        assertEquals("Grade A, score 95", r.headline)
        assertEquals("A", r.grade)
        assertEquals("2026-08-14", r.lastDate)
        assertEquals(listOf("2026-08-14", "2026-01-22", "2025-10-23"), r.history.take(3).map { it.date })
        assertEquals("Grade A, score 97.5", r.history[1].result)
        assertEquals(10, r.history.size)
        assertEquals("https://public.cdpehs.com/NCENVPBL/ESTABLISHMENT/ShowESTABLISHMENTTablePage.aspx?ESTTST_CTY=60", r.sourceUrl)
        assertEquals(1, f.posts.size)
        assertEquals(0, f.gets.size)
        val (url, body) = f.posts[0]
        assertEquals(r.sourceUrl, url)
        assertTrue(body, "ctl00\$PageContent\$FilterButton\$_Button" in body && "__EVENTTARGET=" in body)
        assertEquals("freshwaters", InspectionMatcher.lastMatch?.name?.lowercase()?.split(' ')?.first())
    }

    @Test fun anotherCharlotteRestaurantReadsItsOwnScore() {
        val r = ncAsk(ncFake(), "Valhalla Pub & Eatery", "317 S Church St, Charlotte, NC 28202", 35.2261, -80.8469)!!
        assertEquals("Grade A, score 96", r.headline)
        assertEquals("2026-08-06", r.lastDate)
        assertEquals("Grade A, score 90", r.history.last().result)
    }

    @Test fun aPermitUnderAnotherWordOfTheNameIsFoundByTheNameFilter() {
        val r = ncAsk(ncFake(), "Mico Restaurant", "201 W Trade St, Charlotte, NC 28202", 35.2282, -80.8445)!!
        assertEquals("Grade A, score 98.5", r.headline)
        assertEquals("2026-07-10", r.lastDate)
    }

    @Test fun whenTheNameFilterFindsNoMatchTheAddressAloneIsAskedAndTheNameStillDecides() {
        // the name filter answers an empty page; the address-only reply lists the five permits of the hotel and the matcher takes the one that is this business
        val f = ncFake { b -> if ("PREMISE_NAMEFilter=mico" in b) text("nc_aura_empty.html") else null }
        val r = ncAsk(f, "Mico Restaurant", "201 W Trade St, Charlotte, NC 28202", 35.2282, -80.8445)!!
        assertEquals("Grade A, score 98.5", r.headline)
        assertEquals(2, f.posts.size)
        assertTrue("PREMISE_NAMEFilter" !in f.posts[1].second)
        assertTrue("SearchText=201 W TRADE" in f.posts[1].second)
    }

    @Test fun anotherBusinessAtTheSameAddressGetsNothing() {
        val f = ncFake()
        assertNull(ncAsk(f, "Zorba Greek Grill", "201 W Trade St, Charlotte, NC 28202", 35.2282, -80.8445))
        // the hotel's other permits (banquet kitchen, Starbucks, the hotel itself) are not a Greek grill
        assertEquals(2, f.posts.size) // the name filter of a word nobody holds is empty, then the address alone
    }

    @Test fun anEmptyReplyIsNoRecordAfterBothAsks() {
        val f = ncFake()
        assertNull(ncAsk(f, "Aura", "124 E Brooklyn Vlg Ave, Charlotte, NC 28202", 35.2227, -80.8479))
        assertEquals(2, f.posts.size)
    }

    @Test fun anAddressWithNoHouseNumberAsksNothing() {
        val f = ncFake()
        assertNull(ncAsk(f, "Luce", "Truist Center, Charlotte, NC 28202", 35.2280, -80.8409))
        assertEquals(0, f.posts.size)
    }

    @Test fun aReplyThatIsNotThePortalIsAskedAgainWithTheFormStateOfAFreshPage() {
        var first = true
        val page = """<form name="aspnetForm" action="./ShowESTABLISHMENTTablePage.aspx?ESTTST_CTY=60"><input type="hidden" name="__VIEWSTATE" id="__VIEWSTATE" value="abc==" />
            <input type="hidden" name="__EVENTVALIDATION" value="ev&amp;1" /><input name="ctl00${'$'}PageContent${'$'}SearchText" type="text" value="" />
            <select name="ctl00${'$'}PageContent${'$'}GRADEFilter"><option value="">All</option><option selected="selected" value="A">A</option></select>
            <input type="image" name="ctl00${'$'}PageContent${'$'}PDFButton" value="x" /></form>"""
        val f = Fake({ page }) { _, _ -> if (first) { first = false; "<html>Service unavailable</html>" } else text("nc_valhalla.html") }
        val r = ncAsk(f, "Valhalla Pub & Eatery", "317 S Church St, Charlotte, NC 28202", 35.2261, -80.8469)!!
        assertEquals("Grade A, score 96", r.headline)
        assertEquals(1, f.gets.size)
        assertEquals(2, f.posts.size)
        val body = f.posts[1].second
        assertTrue(body, "__VIEWSTATE=abc==" in body)
        assertTrue(body, "__EVENTVALIDATION=ev&1" in body)
        assertTrue(body, "GRADEFilter=A" in body)
        assertFalse(body, "PDFButton" in body)
        assertTrue(body, "SearchText=317 S CHURCH" in body)
    }

    @Test fun aSecondNonPortalReplyIsAFailureNotAMiss() {
        val f = Fake({ "<html></html>" }) { _, _ -> "<html>no</html>" }
        try {
            ncAsk(f, "Valhalla Pub & Eatery", "317 S Church St, Charlotte, NC 28202", 35.2261, -80.8469)
            throw AssertionError("expected a fetch failure")
        } catch (e: InspectionFetchException) {
            assertEquals("no table", e.message)
        }
    }

    @Test fun theAddressFilterIsHouseNumberDirectionAndStreetName() {
        val s = CdpNcSource { null }
        assertEquals("516 N GRAHAM", s.addressFilter("516 N Graham St, Charlotte, NC 28202"))
        assertEquals("101 S TRYON", s.addressFilter("101 S Tryon St #130, Charlotte, NC 28280"))
        assertEquals("401 W 9TH", s.addressFilter("401 W 9th St, Charlotte, NC 28202"))
        assertEquals("525 S TRYON", s.addressFilter("525 S Tryon St Ste 160, Charlotte, NC 28202"))
        assertEquals("333 W TRADE", s.addressFilter("Unit 101, 333 W Trade St, Charlotte, NC 28202"))
        assertEquals("231 N GRAHAM", s.addressFilter("231 North Graham Street, Charlotte, NC 28202"))
        assertEquals("231 N GRAHAM", s.addressFilter("231 N Graham St B, Charlotte, NC 28202")) // as the map writes it
        assertEquals("100 AVENUE B", s.addressFilter("100 Avenue B, Charlotte, NC 28202"))
        assertNull(s.addressFilter("Truist Center, Charlotte, NC"))
        assertNull(s.addressFilter(null))
    }

    @Test fun gradesAndScoresMapToStatuses() {
        val s = CdpNcSource { null }
        fun row(grade: String, score: String) = CdpNcSource.Row("1", "N", "1 MAIN ST", "CHARLOTTE, NC 28202", "2026-01-02", "1 - Restaurant", score, grade)
        assertEquals(InspectionStatus.PASS, s.status(row("A", "95")))
        assertEquals(InspectionStatus.CONDITIONAL, s.status(row("B", "85")))
        assertEquals(InspectionStatus.FAIL, s.status(row("C", "75.5")))
        assertNull(s.status(row("N/A", "92")))
        assertEquals("Inspection score 92 of 100", s.text(row("N/A", "92.00")))
        assertEquals("Grade B, score 85.5", s.text(row("B", "85.50")))
    }

    @Test fun theNcCountiesAreTheTwentyTwoAndTheBoxesFollowThem() {
        val s = CdpNcSource { null }
        assertEquals(22, CdpNcSource.COUNTIES.size)
        assertEquals(22, CdpNcSource.COUNTIES.map { it.n }.toSet().size)
        assertTrue(s.covers(35.2270, -80.8430, null)) // Charlotte
        assertTrue(s.covers(36.0726, -79.7920, null)) // Greensboro
        assertFalse(s.covers(35.7796, -78.6382, null)) // Raleigh has its own source
        assertFalse(s.covers(35.5951, -82.5515, null)) // Asheville is not on the portal
        assertFalse(s.covers(38.9, -77.0, null))
        assertEquals(60, CdpNcSource.COUNTIES.first { it.name == "Mecklenburg" }.n)
    }

    @Test fun aFormStateIsReadAsABrowserWouldSendIt() {
        val h = """<input type="hidden" name="a" value="1&amp;2"/><input name="b" type="text" value="x&quot;y" /><input type="text" name="c" />
            <input type="checkbox" name="d" value="on" /><input type="submit" name="e" value="Go" /><input type="image" name="f" />
            <select name="g"><option value="p">P</option><option value="q">Q</option></select>"""
        val f = aspFormFields(h)
        assertEquals(mapOf("a" to "1&2", "b" to "x\"y", "c" to "", "g" to "p"), f)
    }

    // ---- Salt Lake County ----

    private val session = text("slco_session.txt")
    private val sessionId = Regex("""\(S\(([a-z0-9]+)\)\)""").find(session)!!.groupValues[1]

    private class SlcoFake(val t: (String) -> String, val clock: LongArray = longArrayOf(0L)) {
        var sessions = 0
        var lapse = 0
        val http = Fake({ null }) { url, body ->
            when {
                body.startsWith("__ASYNCPOST=true") -> { sessions++; "1|#||4|93|pageRedirect||%2fUTEnvPbl%2f(S(" + (if (sessions == 1) "firstsession" else "secondsession") + "))%2fVW_EST_PUBLIC%2fShowVW_EST_PUBLICTablePage.aspx|" }
                "InspButton" in body -> {
                    val idx = Regex("""ctl(\d\d)\${'$'}InspButton""").find(body)!!.groupValues[1]
                    t("history$idx")
                }
                else -> {
                    val term = Regex("""VW_EST_PUBLICSearch=([^&]*)""").find(body)!!.groupValues[1]
                    if (lapse > 0) { lapse--; t("bare") } else t("search:$term")
                }
            }
        }
    }

    private fun slcoFixture(key: String): String = when {
        key == "bare" -> text("slco_nothing_search.html").replace(Regex("""(VW_EST_PUBLICSearch" type="text" value=")[^"]*"""), "$1")
        key.startsWith("search:") -> {
            val term = key.removePrefix("search:")
            val base = when (term) {
                "copper", "common" -> text("slco_copper_search.html")
                "cevicheria" -> text("slco_cevicheria_search.html")
                "culinary", "dropout" -> text("slco_dropout_search.html")
                else -> text("slco_nothing_search.html")
            }
            // the real server echoes the searched word in its box
            base.replace(Regex("""(VW_EST_PUBLICSearch" type="text" value=")[^"]*"""), "$1$term")
        }
        key == "history03" -> text("slco_copper_history.html")
        key == "history01" -> text("slco_cevicheria_history.html")
        key == "history00" -> text("slco_dropout_history.html")
        else -> ""
    }

    private fun slco(f: SlcoFake) = CdpSlcoSource(f.http) { f.clock[0] }

    private fun slcoAsk(s: CdpSlcoSource, name: String, addr: String) = runBlocking { s.lookup(name, addr, 40.7609, -111.8866) }

    @Test fun saltLakeFindsACopperCommonHistoryInThreeRequests() {
        val f = SlcoFake(::slcoFixture)
        val r = slcoAsk(slco(f), "Copper Common", "111 E Broadway Suite 190, Salt Lake City, UT 84111")!!
        assertNull(r.status)
        assertEquals("COUNT", r.kind)
        assertEquals("18 demerit points, 2 critical violations", r.headline)
        assertEquals("2026-10-26", r.lastDate)
        assertEquals(10, r.history.size)
        assertEquals("Routine: 18 demerit points, 2 critical violations, 6 non-critical violations", r.history[0].result)
        assertEquals(8, r.history[0].violations)
        assertEquals("Routine: 5 demerit points, 0 critical violations, 5 non-critical violations", r.history.first { it.date == "2024-04-09" }.result)
        assertEquals("Salt Lake County Health Department", r.authority)
        assertEquals("COPPER COMMON", InspectionMatcher.lastMatch?.name)
        val posts = f.http.posts
        assertEquals(3, posts.size)
        assertEquals("https://public.cdpehs.com/UTEnvPbl/VW_EST_PUBLIC/ShowVW_EST_PUBLICTablePage.aspx", posts[0].first)
        assertEquals("https://public.cdpehs.com/UTEnvPbl/(S(firstsession))/VW_EST_PUBLIC/ShowVW_EST_PUBLICTablePage.aspx", posts[1].first)
        assertEquals(posts[1].first, posts[2].first)
        assertTrue(posts[1].second, "CODE_DESCRIPTIONFilter=Food Service" in posts[1].second && "VW_EST_PUBLICSearch=copper" in posts[1].second)
        // the history button is sent with the view state of the search reply and the search box it came from
        assertTrue(posts[2].second, "ctl00\$PageContent\$VW_EST_PUBLICTableControlRepeater\$ctl03\$InspButton\$_Button" in posts[2].second)
        assertTrue(posts[2].second, "__VIEWSTATE=VIEWSTATE-TRIMMED" in posts[2].second)
        assertTrue(posts[2].second, "VW_EST_PUBLICSearch=copper" in posts[2].second)
    }

    @Test fun theSessionIsKeptForTheNextPlaceAndRenewedAfterItsTime() {
        val f = SlcoFake(::slcoFixture)
        val s = slco(f)
        slcoAsk(s, "Copper Common", "111 E Broadway Suite 190, Salt Lake City, UT 84111")!!
        assertEquals(1, f.sessions)
        val r = slcoAsk(s, "La Cevichería", "123 E 200 S, Salt Lake City, UT 84111")!!
        assertEquals(1, f.sessions)
        assertEquals("46 demerit points, 6 critical violations", r.headline)
        assertEquals("2026-09-03", r.lastDate)
        assertEquals(5, r.history.size)
        assertEquals(5, f.http.posts.size) // session, search, history, search, history
        f.clock[0] = CdpSlcoSource.SESSION_MS + 1
        slcoAsk(s, "Copper Common", "111 E Broadway Suite 190, Salt Lake City, UT 84111")!!
        assertEquals(2, f.sessions)
        assertTrue(f.http.posts.last().first, "(S(secondsession))" in f.http.posts.last().first)
    }

    @Test fun aLapsedSessionIsRenewedOnceAndThenTheSearchRuns() {
        val f = SlcoFake(::slcoFixture)
        f.lapse = 1
        val r = slcoAsk(slco(f), "Copper Common", "111 E Broadway Suite 190, Salt Lake City, UT 84111")
        assertNotNull(r)
        assertEquals(2, f.sessions)
    }

    @Test fun aSessionThatLapsesTwiceIsAFailure() {
        val f = SlcoFake(::slcoFixture)
        f.lapse = 2
        try {
            slcoAsk(slco(f), "Copper Common", "111 E Broadway Suite 190, Salt Lake City, UT 84111")
            throw AssertionError("expected a fetch failure")
        } catch (e: InspectionFetchException) {
            assertEquals("session lost", e.message)
        }
    }

    @Test fun aListedPermitWithNoInspectionsAndAnUnlistedNameShowNothing() {
        val f = SlcoFake(::slcoFixture)
        assertNull(slcoAsk(slco(f), "Culinary Dropout", "765 S 400 W Suite 100, Salt Lake City, UT 84101")) // listed, no inspection yet
        assertNull(slcoAsk(slco(f), "Zzqxj Cafe", "100 S Main St, Salt Lake City, UT 84101")) // nothing listed
    }

    @Test fun anotherBranchOfTheSameNameIsOnlyTakenAtItsOwnAddress() {
        val f = SlcoFake(::slcoFixture)
        // La Cevicheria has a branch on another street: the asked address picks its own row (ctl02), and the fake holds no history for that one
        val s = slco(f)
        assertNull(slcoAsk(s, "La Cevichería", "7797 S Gardner Stop Way, West Jordan, UT 84084"))
        assertTrue(f.http.posts.last().second, "\$ctl02\$InspButton" in f.http.posts.last().second)
        assertNotNull(slcoAsk(s, "La Cevichería", "123 E 200 S, Salt Lake City, UT 84111"))
        assertTrue(f.http.posts.last().second, "\$ctl01\$InspButton" in f.http.posts.last().second)
    }

    @Test fun aHistoryOfAnotherPermitThanTheOneClickedIsRefused() {
        val f = SlcoFake(t = { k -> if (k == "history03") text("slco_dropout_history.html") else slcoFixture(k) })
        assertNull(slcoAsk(slco(f), "Copper Common", "111 E Broadway Suite 190, Salt Lake City, UT 84111"))
    }

    @Test fun saltLakeCoverageIsTheCountyAndTheSessionIdIsReadFromTheRedirect() {
        val s = CdpSlcoSource(InspectionHttp { null })
        assertTrue(s.covers(40.7609, -111.8866, null))
        assertTrue(s.covers(40.5649, -111.9390, null)) // South Jordan
        assertFalse(s.covers(40.2338, -111.6585, null)) // Provo
        assertFalse(s.covers(40.6461, -111.4980, null)) // Park City
        assertEquals(sessionId, s.sessionId(session))
        assertNull(s.sessionId("<html></html>"))
    }

    @Test fun theSearchRowsAndTheHistoryRowsAreReadFromTheSavedPages() {
        val s = CdpSlcoSource(InspectionHttp { null })
        val rows = s.rows(text("slco_copper_search.html"))
        assertEquals(38, rows.size)
        assertEquals("COPPER COMMON", rows[3].name)
        assertEquals("111 E BROADWAY ST", rows[3].street)
        assertEquals("SALT LAKE CITY", rows[3].city)
        assertEquals(3, rows[3].index)
        assertEquals("COPPER CREEK PUB & GRUB", rows.first { it.index == 8 }.name)
        assertEquals(0, s.rows(text("slco_nothing_search.html")).size)
        val v = s.visits(text("slco_copper_history.html"))
        assertEquals(10, v.size)
        assertEquals(listOf("2026-10-26", "2026-03-25", "2025-04-22"), v.take(3).map { it.date })
        assertEquals(0, v.first { it.date == "2024-04-09" }.critical) // a blank cell is none
        assertEquals(24, v.last().points)
        assertEquals("Routine", v[0].type)
    }
}
