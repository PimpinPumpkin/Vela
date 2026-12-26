package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Counties and cities on the authorities' own replies, saved on 2026-12-25 (cut to the fields that are read; no phone, mail or inspector). */
class InspectCountyListsTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()

    /** Answers a request whose address or body contains the key; a request nobody expected fails the test. */
    private class Fake(private val replies: List<Pair<String, String>>) : InspectionHttp, InspectionForm {
        val asked = ArrayList<String>()
        private fun answer(what: String): String { asked.add(what); return replies.firstOrNull { it.first in what }?.second ?: throw AssertionError("not expected: $what") }
        override suspend fun get(url: String): String = answer(url)
        override suspend fun post(url: String, body: String, contentType: String): String = answer("$url $body")
    }

    private val counties = Json.parseToJsonElement(text("counties.json")) as JsonObject

    @Test fun snohomishCountsTheViolationsNotThePoints() = runBlocking {
        val http = Fake(listOf("searchFacilities" to counties["search"].toString(), "/programs?" to counties["programs"].toString(), "ProgramId=PR0002233" to counties["inspections"].toString()))
        val s = countyVendorSources(http).first { it.id == "us-wa-snohomish" }
        assertTrue(s.covers(47.9790, -122.2021, null)) // Everett
        assertFalse(s.covers(47.6062, -122.3321, null)) // Seattle
        assertTrue(countyVendorSources(http).first { it.id == "us-ca-ventura" }.covers(34.2805, -119.2945, null))
        val r = s.lookup("Subway", "305 SE Everett Mall Way, Everett, WA 98208", 47.9120, -122.2100)!!
        assertEquals("2 violations", r.headline) // its "30" is penalty points
        assertEquals("2026-12-18", r.lastDate)
        assertEquals(listOf("2026-12-18", "2026-07-09", "2025-12-05", "2025-03-28"), r.history.map { it.date })
        assertEquals("No violations", r.history[2].result)
    }

    @Test fun michiganIsAskedByStreetNumberAndStreet() = runBlocking {
        val http = Fake(listOf("action=get_locations" to counties["mi_places"].toString(), "action=get_inspections" to counties["mi_visits"].toString(), "header_id=885129" to counties["mi_details"].toString()))
        val s = MichiganSource(http) { java.time.LocalDate.of(2026, 12, 25) }
        val r = s.lookup("Red Olive Family Restaurants", "1212 West 14 Mile Road, Clawson, MI 48017", 42.5330, -83.1560)!!
        assertEquals("3 violations, 3 critical", r.headline)
        assertEquals("2026-12-09", r.lastDate)
        assertTrue(http.asked[0], "County=65&Address=1212%20%2514%25" in http.asked[0])
        assertNull(MichiganSource(http) { java.time.LocalDate.of(2031, 12, 25) }.lookup("Red Olive", "1212 West 14 Mile Road, Clawson, MI 48017", 42.5330, -83.1560)) // too old to say anything
    }

    @Test fun houstonReadsTheEstablishmentsRowInsideItsSession() = runBlocking {
        val saved = Json.parseToJsonElement(text("houston.json")) as JsonObject
        val asked = ArrayList<String>()
        val http = object : InspectionHttp, InspectionForm {
            override suspend fun get(url: String): String { asked.add(url); return " ".repeat(2000) }
            override suspend fun post(url: String, body: String, contentType: String): String? = null
            override suspend fun getWith(url: String, headers: Map<String, String>): String {
                asked.add(url)
                assertEquals("https://houston-tx.healthinspections.us/media/search.cfm", headers["Referer"])
                return saved[if ("q=s" in url) "list" else "page"].prim()!!
            }
        }
        val r = HoustonSource(http) { java.time.LocalDate.of(2026, 12, 25) }.lookup("Hartz Chicken Buffet", "11121 Fondren Rd, Houston, TX 77096", 29.6600, -95.5100)!!
        assertEquals("18 violations", r.headline)
        assertEquals("2026-11-10", r.lastDate)
        assertEquals(listOf("2026-11-10", "2026-09-10"), r.history.map { it.date })
        assertTrue(r.history[0].result, "6-301.12(A) Each HANDWASHING SINK" in r.history[0].result)
        assertTrue(asked[1], "e=chicken" !in asked[1] && "e=hartz&" in asked[1] && "z=77096" in asked[1] && "sd=12/25/2023" in asked[1])
        val busy = object : InspectionHttp, InspectionForm {
            override suspend fun get(url: String): String = "The service is unavailable."
            override suspend fun post(url: String, body: String, contentType: String): String? = null
        }
        try {
            HoustonSource(busy).lookup("Hartz Chicken", "11121 Fondren Rd, Houston, TX 77096", 29.6600, -95.5100)
            throw IllegalStateException("a busy site is no miss")
        } catch (e: InspectionFetchException) {
            assertEquals("busy", e.message)
        }
    }

    private val big = Json.parseToJsonElement(text("bigcounties.json")) as JsonObject

    @Test fun sanBernardinoGivesTheLetterOfTheLowestPermit() = runBlocking {
        val one = SanBernardinoSource(Fake(listOf("getFacilityList" to big["sanb"].toString())))
        assertTrue(one.covers(34.0556, -117.1825, null)) // Redlands
        assertFalse(one.covers(34.0522, -118.2437, null)) // Los Angeles
        val r = one.lookup("Starbucks", "1755 W Lugonia Ave, Redlands, CA 92374", 34.0700, -117.2000)!!
        assertEquals("Grade A, score 93 of 100", r.headline)
        assertEquals("2026-10-28", r.lastDate)
        assertTrue("\"searchFor\":\"starbucks 1755 Lugonia\"" in one.ask("starbucks 1755 Lugonia"))
        val two = SanBernardinoSource(Fake(listOf("getFacilityList" to big["sanb2"].toString()))).lookup("Starbucks", "580 E Highland Ave, San Bernardino, CA 92404", 34.1360, -117.2760)!!
        assertEquals("Grade B, scores 99, 80 of 100", two.headline)
        // the register's "BASELINE" is Base Line Road: the same name at the same number and city is the place, in another city it is not
        val base = JsonObject(mapOf("d" to JsonPrimitive(big["sanb"].let { (it as JsonObject)["d"].prim()!! }.replace("1755 LUGONIA", "9608 BASELINE").replace("REDLANDS", "RANCHO CUCAMONGA").replace("STARBUCKS COFFEE COMPANY", "FAT BURRITO"))))
        val near = SanBernardinoSource(Fake(listOf("getFacilityList" to base.toString())))
        assertNotNull(near.lookup("Fat Burrito", "9608 Base Line Rd, Rancho Cucamonga, CA 91730", 34.1210, -117.5980))
        assertNull(near.lookup("Fat Burrito", "9608 Base Line Rd, Fontana, CA 92335", 34.1210, -117.4500))
        assertEquals(InspectionStatus.CONDITIONAL, two.status)
    }

    @Test fun elPasoReadsEveryScoreOfThePermit() = runBlocking {
        val s = ElPasoSource(Fake(listOf("index.php" to big["elpaso"].prim()!!))) { java.time.LocalDate.of(2026, 12, 25) }
        assertTrue(s.covers(31.7619, -106.4850, null))
        val r = s.lookup("Starbucks", "6669 Gateway Blvd W, El Paso, TX 79925", 31.7780, -106.3900)!!
        assertEquals("Inspection score 100 of 100", r.headline)
        assertEquals("2026-11-18", r.lastDate)
        assertEquals("2024-07-08", r.history.last().date)
        assertEquals("Inspection score 94 of 100", r.history.last().result)
        assertNull(s.lookup("Taco Bell", "6669 Gateway Blvd W, El Paso, TX 79925", 31.7780, -106.3900))
    }

    @Test fun tucsonIsReadByTheHedgerowReaderInTheCountysWords() = runBlocking {
        val s = bigCountySources(Fake(listOf("disclosure/program/facilities" to big["pima"].toString()))).first { it.id == "us-az-pima" }
        assertTrue(s.covers(32.2226, -110.9747, null))
        assertFalse(s.covers(31.3340, -110.9400, null)) // Nogales, Santa Cruz County
        assertEquals("Excellent", s.lookup("Eclectic Cafe", "7053 E Tanque Verde Rd, Tucson, AZ 85715", 32.2521, -110.8416)!!.headline)
        assertEquals(InspectionStatus.CONDITIONAL, s.lookup("Filiberto's Mexican Food", "8555 E Broadway Blvd, Tucson, AZ 85710", 32.2210, -110.8090)!!.status)
        assertTrue(s.openedOnly)
        val oakland = bigCountySources(Fake(listOf("disclosure/program/facilities" to big["pima"].toString().replace("\"Satisfactory\"", "\"Conditional Pass/Yellow\"")))).first { it.id == "us-ca-alameda-deh" }
        assertTrue(oakland.covers(37.8044, -122.2712, null))
        assertFalse(oakland.covers(37.7793, -122.4193, null)) // San Francisco
        assertEquals("Yellow placard", oakland.lookup("Filiberto's Mexican Food", "8555 E Broadway Blvd, Tucson, AZ 85710", 32.2210, -110.8090)!!.headline)
    }

    @Test fun lubbockIsAskedByTheWordBeforeTheApostrophe() = runBlocking {
        val http = Fake(listOf("\"criteria\":\"denny\"" to big["lubbock"].toString())) // "dennys" finds nothing there: the list writes "Denny's #6676"
        val s = bigCountySources(http).first { it.id == "us-tx-lubbock" }
        assertTrue(s.covers(33.5779, -101.8552, null))
        val r = s.lookup("Denny's", "4718 Slide Rd, Lubbock, TX 79414", 33.5480, -101.9200)!!
        assertEquals("Grade A", r.headline)
        assertEquals(InspectionStatus.PASS, r.status)
        assertTrue(bigCountySources(http).first { it.id == "us-tx-wichitafalls" }.covers(33.9137, -98.4934, null))
    }

    @Test fun macombIsAskedByZipAndAnEmptyTableIsNoInspection() = runBlocking {
        val page = big["mac_page"].prim()!!
        suspend fun ask(report: String) = MacombSource(Fake(listOf("ZipCode=48066" to big["mac_zip"].prim()!!, "InspectionReport.aspx" to report)))
            .lookup("Jimmy John's", "29016 N Gratiot Ave, Roseville, MI 48066", 42.4960, -82.9300)
        assertTrue(MacombSource(InspectionHttp { null }).covers(42.4973, -82.9371, null)) // Roseville
        val r = ask(page)!!
        assertEquals("1 priority violation", r.headline)
        assertEquals("2026-08-12", r.lastDate)
        assertTrue(r.history[0].result, r.history[0].result.startsWith("1 priority violation: 5-402.11 Except as otherwise allowed"))
        assertEquals("No priority violations", ask(page.substring(0, page.indexOf("<table")))!!.headline) // a visit that found none has no table
        assertNull(ask(page.replace(Regex("<tr>\\s*<td width=\"33%\">\\s*<font size=1.*?</tr>", RegexOption.DOT_MATCHES_ALL), "")))
    }

    @Test fun kansasCityIsAskedByNameAndOnlyInTheCity() = runBlocking {
        val http = Fake(listOf("SearchEstabMS" to big["kc_list"].prim()!!, "RestrictToCategory=1352802F8C35AF8F8625733D00489597" to big["kc_page"].prim()!!))
        val s = OnlineSource(OnlineSites.all.first { it.id == "us-mo-kansascity" }, http)
        assertTrue(s.covers(39.0997, -94.5786, null))
        assertFalse(s.covers(39.1141, -94.6275, null)) // Kansas City, Kansas
        val r = s.lookup("Subway", "4209 Blue Pkwy, Kansas City, MO 64130", 39.0360, -94.5290)!!
        assertEquals("No critical violations", r.headline)
        assertEquals(listOf("2026-09-11", "2026-04-15", "2025-09-11", "2025-03-31"), r.history.map { it.date })
        assertEquals("1 critical violation", r.history[1].result)
        assertEquals("Follow-Up: No critical violations", r.history[3].result)
        assertNull(s.lookup("The Combine", "2999 Troost Ave, Kansas City, MO 64109", 39.0720, -94.5710)) // "Skyline at the Combine" is a tenant of it
        val asked = http.asked.size
        assertNull(s.lookup("Subway", "4209 Main St, Independence, MO 64055", 39.0500, -94.4100))
        assertEquals(asked, http.asked.size)
        // Clay County, on the same product, writes "1 RFI" for a risk factor violation
        val clay = OnlineSource(OnlineSites.all.first { it.id == "us-mo-clay" }, Fake(listOf("SearchEstabMS" to big["kc_list"].prim()!!, "RestrictToCategory" to big["kc_page"].prim()!!.replace(" critical<", " RFI<"))))
        assertEquals("1 risk factor violation", clay.lookup("Subway", "4209 Blue Pkwy, Kansas City, MO 64130", 39.2460, -94.4190)!!.history[1].result)
    }
}
