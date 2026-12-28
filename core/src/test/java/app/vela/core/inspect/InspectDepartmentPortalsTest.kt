package app.vela.core.inspect

import app.vela.core.safety.OkHttpSafetyHttp
import app.vela.core.safety.SafetyFetcher
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The department portals on the authorities' own replies, saved on 2026-12-25 (cut to the fields that are read; no phone, mail or inspector). */
class InspectDepartmentPortalsTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()

    /** Answers a request whose address or body contains the key; a request nobody expected fails the test. */
    private class Fake(private val replies: List<Pair<String, String>>) : InspectionHttp, InspectionForm {
        val asked = ArrayList<String>()
        private fun answer(what: String): String { asked.add(what); return replies.firstOrNull { it.first in what }?.second ?: throw AssertionError("not expected: $what") }
        override suspend fun get(url: String): String = answer(url)
        override suspend fun post(url: String, body: String, contentType: String): String = answer("$url $body")
    }

    @Test fun aCountyIsFoundInsideItsOutlineAndNotAcrossTheBorder() {
        assertEquals("51013", UsCounties.at(38.8816, -77.0910)) // Arlington, Virginia
        assertEquals("11001", UsCounties.at(38.8977, -77.0365)) // Washington
        assertEquals("22071", UsCounties.at(29.9558, -90.0650)) // New Orleans
        assertEquals("15003", UsCounties.at(21.2793, -157.8292)) // Honolulu
        assertEquals("39035", UsCounties.at(41.4993, -81.6944)) // Cleveland
        assertNull(UsCounties.at(51.5074, -0.1278))
        // downtown Grand Forks, North Dakota: 300 m from the river, on Minnesota's side in the simplified outline
        assertEquals(setOf("27119", "38035"), UsCounties.around(47.9253, -97.0329))
        assertEquals(setOf("38035"), UsCounties.around(47.9330, -97.0900))
        assertTrue(UsArea("38*").has(47.9253, -97.0329))
        assertFalse(UsArea("27*").has(47.9253, -97.0329, "311 DeMers Ave, Grand Forks, ND 58201"))
        assertNull(UsCounties.at(25.6866, -100.3161)) // Monterrey, Mexico
    }

    @Test fun everySiteOfTheNetworkHasAnAreaAndAKnownMode() {
        val all = MhdNetSource.SITES
        assertTrue("sites ${all.size}", all.size >= 170)
        assertEquals(all.size, all.map { it.path }.distinct().size)
        assertTrue(all.all { it.mode in setOf("V", "V*", "S") && it.authority.isNotBlank() })
        fun at(lat: Double, lng: Double) = all.filter { it.area.has(lat, lng) }.map { it.path }
        assertEquals(listOf("va-arlington"), at(38.8816, -77.0910))
        assertEquals(listOf("tennessee"), at(36.1627, -86.7816))
        assertEquals(listOf("oh_cleveland", "ccbh"), at(41.4993, -81.6944))
        assertEquals(listOf("soh"), at(21.2793, -157.8292))
        assertEquals(listOf("island-health"), at(48.4284, -123.3656))
        assertTrue(at(47.6062, -122.3321).isEmpty()) // Seattle has its own source
    }

    @Test fun theViolationsOfTheNewestInspectionAreCounted() = runBlocking {
        val http = Fake(listOf("901 N Pollard" to text("mhdnet_arlington.json"), "/va-arlington/inspection/?inspectionID=F4F07059" to text("mhdnet_arlington.html")))
        val r = MhdNetSource(http, { "2026-12-26" }).lookup("Andy's Pizza", "901 North Pollard St, Arlington, VA 22203", 38.8816, -77.1070)!!
        assertEquals("7 violations", r.headline)
        assertNull(r.status)
        assertEquals("COUNT", r.kind)
        assertEquals("2026-02-03", r.lastDate)
        assertEquals("Arlington County Public Health (Virginia)", r.authority)
        assertTrue(r.history[0].result, r.history[0].result.startsWith("7 violations: (10) 5-203.11 Observed the new ice cream counter"))
        assertEquals(2, http.asked.size)
    }

    @Test fun aNeighborOfTheSamePhraseIsNotTaken() = runBlocking {
        val http = Fake(listOf("searchInspections" to text("mhdnet_arlington.json")))
        assertNull(MhdNetSource(http, { "2026-12-26" }).lookup("Zzyzx Lounge", "901 North Pollard St, Arlington, VA 22203", 38.8816, -77.1070))
    }

    @Test fun tennesseeShowsItsOwnScore() = runBlocking {
        val r = MhdNetSource(Fake(listOf("371 Monroe" to text("mhdnet_tennessee.json"))), { "2026-12-26" }).lookup("312 Pizza Company", "371 Monroe St, Nashville, TN 37208", 36.1773, -86.7868)!!
        assertEquals("Inspection score 98 of 100", r.headline)
        assertNull(r.status)
        assertEquals("2026-11-23", r.lastDate)
    }

    @Test fun aPageSaysNoViolationsOnlyWithItsChecklist() {
        val s = MhdNetSource(InspectionHttp { null })
        assertEquals("Green placard" to InspectionStatus.PASS, s.result(text("mhdnet_hawaii.html")).let { it.text to it.status })
        assertEquals("No violations", s.result(text("mhdnet_clean.html")).text)
        assertEquals("Inspected", s.result(text("mhdnet_scan.html")).text) // a scanned report behind a link: what it says is not known here
        assertEquals("2325 S Eads", MhdNetSource.street("Suite 4, 2325 South Eads Street, Arlington, VA"))
    }

    @Test fun aSisterAtTheSameAddressIsNotTaken() {
        val list = listOf(Premises("COCHON RESTAURANT", "930 TCHOUPITOULAS ST NEW ORLEANS", Double.NaN, Double.NaN, "1"), Premises("BUTCHER/CALCASIEU", "930 TCHOUPITOULAS ST NEW ORLEANS", Double.NaN, Double.NaN, "2"))
        assertNull(matchAlone("Cochon Butcher", "930 Tchoupitoulas St, New Orleans, LA 70130", 29.9420, -90.0670, list))
        assertEquals("1", matchAlone("Cochon", "930 Tchoupitoulas St, New Orleans, LA 70130", 29.9420, -90.0670, list)!!.key)
    }

    private val portal = Json.parseToJsonElement(text("tyler_portal.json")) as JsonObject

    private fun part(k: String, w: String): JsonElement = (portal[k] as JsonObject)[w]!!

    @Test fun louisianaAddsTheKitchensOfOneVisitTogether() = runBlocking {
        val http = Fake(listOf("/search/" to part("brennans", "search").toString(), "/inspectionsData/" to part("brennans", "visits").toString()))
        val s = tylerPortalSources(http).first { it.id == "us-la-ldh" }
        assertTrue(s.covers(29.9558, -90.0650, null))
        assertFalse(s.covers(30.3674, -89.0928, null)) // Gulfport, Mississippi
        val r = s.lookup("Brennan's", "417 Royal St, New Orleans, LA 70130", 29.9563, -90.0667)!!
        assertEquals("5 violations, 4 critical", r.headline) // 3 + 0 ("None") + 2
        assertNull(r.status)
        assertEquals("2026-08-20", r.lastDate)
        assertEquals("2025-12-05", r.history[1].date)
        assertNull(s.lookup("Brennan's", null, 29.9563, -90.0667)) // a name alone is never enough
    }

    @Test fun champaignShowsItsPlacard() = runBlocking {
        val http = Fake(listOf("/search/" to part("champaign", "search").toString(), "/inspectionsData/" to part("champaign", "visits").toString()))
        val r = tylerPortalSources(http).first { it.id == "us-il-champaign" }.lookup("Filippo's Pizza", "2012-A Tin Cup Rd, Mahomet, IL 61853", 40.1950, -88.3900)!!
        assertEquals("Green placard", r.headline)
        assertEquals(InspectionStatus.PASS, r.status)
    }

    @Test fun aRefusalSilencesTheSourceForADayAcrossARestart() = runBlocking {
        class Refusing(val message: String) : FoodInspectionSource {
            var asked = 0
            override val id = "us-test"
            override val openedOnly get() = true
            override fun covers(lat: Double, lng: Double, country: String?) = true
            override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? { asked++; throw InspectionFetchException(message) }
        }
        val dir = java.nio.file.Files.createTempDirectory("inspect").toFile()
        try {
            var now = 1_000_000_000_000L
            val src = Refusing("http 403")
            suspend fun openApp() = FoodInspections(listOf(src), InspectionCache(dir) { now }).lookup("Corner Cafe", "1 High Street", 51.5, -0.1)
            openApp()
            openApp() // a new start of the app: silent
            assertEquals(1, src.asked)
            now += 25L * 3600 * 1000
            openApp()
            assertEquals(2, src.asked)
            for (message in listOf("io", "http 500", "http 502", "http 503", "http 504", "bad json", "no body")) { // slow, broken or busy is no refusal: asked again at once
                val slow = Refusing(message)
                val app = FoodInspections(listOf(slow), InspectionCache(null))
                repeat(2) { app.lookup("Corner Cafe", "1 High Street", 51.5, -0.1) }
                assertEquals(message, 2, slow.asked)
            }
            for (message in listOf("http 403", "http 405", "http 429", "human check")) {
                val shut = Refusing(message)
                val app = FoodInspections(listOf(shut), InspectionCache(null))
                repeat(2) { app.lookup("Corner Cafe", "1 High Street", 51.5, -0.1) }
                assertEquals(message, 1, shut.asked)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun theNewSourcesStandInTheCatalogBeforeTheAggregators() {
        val ids = FoodInspections.catalog(SafetyFetcher(OkHttpSafetyHttp()), InspectionHttp { null }).map { it.id }
        assertTrue(ids.indexOf("us-mhd-net") in 0 until ids.indexOf("passorfail"))
        assertTrue(ids.containsAll(listOf("us-la-ldh", "us-ri-doh")))
        assertEquals(44, MhdNetSource.SITES.count { it.proven })
    }
}
