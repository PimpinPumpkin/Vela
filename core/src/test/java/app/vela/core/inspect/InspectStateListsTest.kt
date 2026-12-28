package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whole states on the authorities' own replies, saved on 2026-12-25 (cut to the fields that are read; no phone, mail or inspector). */
class InspectStateListsTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()

    /** Answers a request whose address or body contains the key; a request nobody expected fails the test. */
    private class Fake(private val replies: List<Pair<String, String>>) : InspectionHttp, InspectionForm {
        val asked = ArrayList<String>()
        private fun answer(what: String): String { asked.add(what); return replies.firstOrNull { it.first in what }?.second ?: throw AssertionError("not expected: $what") }
        override suspend fun get(url: String): String = answer(url)
        override suspend fun post(url: String, body: String, contentType: String): String = answer("$url $body")
    }

    private val states = Json.parseToJsonElement(text("states.json")) as JsonObject

    private fun page(k: String) = states[k].prim()!!

    private val form = "<input type=\"hidden\" name=\"__VIEWSTATE\" value=\"abc\" /><select name=\"pick\"><option value=\"1\">x</option></select>"

    /** Forms: the first GET gives [form], a POST the reply saved from the state. */
    private class FormFake(private val page: String, private val replies: List<String>) : InspectionHttp, InspectionForm {
        val posts = ArrayList<Pair<String, String>>()
        override suspend fun get(url: String): String = page
        override suspend fun post(url: String, body: String, contentType: String): String { posts.add(url to body); return replies[minOf(posts.size, replies.size) - 1] }
        override suspend fun landing(url: String): String = url + "(S(abc))/default.aspx"
    }

    /** The map writes a branch behind a dash or in brackets, a list never does: such a word finds nothing ("district", Oklahoma City, 2026-12-26). */
    @Test fun aSearchIsMadeWithTheNameNotWithItsBranch() {
        for ((name, word) in listOf(
            "Burger Punk - Paseo Arts District" to "punk", "Starbucks (Bricktown Canal)" to "starbucks", "Chick-fil-A \u2013 Memorial Road" to "chick", "A&W - Interstate" to "a&w",
            "McDonald's" to "mcdonald", "The Saint John Alehouse" to "alehouse", "Pizza - Grill" to "pizza",
        )) assertEquals(name, word, nameWord(name))
    }

    @Test fun pennsylvaniaSaysInComplianceAndArkansasCountsObservations() = runBlocking {
        val pa = FormFake(form, listOf(page("pa")))
        val r = stateFormSources(pa).first { it.id == "us-pa-pda" }.lookup("Mama's Famous Pizza", "69 East Penn Avenue, Wernersville, PA 19565", 40.33, -76.08)!!
        assertEquals("In compliance", r.headline)
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("2026-12-21", r.lastDate)
        assertEquals("Change of Owner: in compliance, 1 violation", r.history[0].result)
        assertTrue(pa.posts[0].second, "txtEstablistmentName=famous" in pa.posts[0].second && "txtStreetAddress=69" in pa.posts[0].second && "__VIEWSTATE=abc" in pa.posts[0].second)
        val ar = stateFormSources(FormFake(form, listOf(page("ar")))).first { it.id == "us-ar-adh" }.lookup("Sizzlin Skillet", "108 Glen Bailey Dr, West Memphis, AR 72301", 35.16, -90.19)!!
        assertEquals("2 observations", ar.headline)
        assertNull(ar.status)
        assertEquals(listOf("2026-12-17", "2026-06-24", "2025-12-17", "2025-01-22"), ar.history.map { it.date })
    }

    @Test fun vermontShowsTheStatesScoreAndOnlyForTheNewestVisit() = runBlocking {
        val s = stateFormSources(FormFake(form, listOf(page("vt")))).first { it.id == "us-vt-doh" }
        assertTrue(s.covers(44.4759, -73.2121, null)) // Burlington
        val r = s.lookup("May Day", "258 North Winooski Avenue, Burlington, VT 05401", 44.4870, -73.2090)!!
        assertEquals("Inspection score 97 of 100", r.headline)
        assertNull(r.status)
        assertEquals("2026-12-11", r.lastDate)
        assertEquals("Inspected", r.history[1].result)
        assertEquals("Opening: inspected", r.history[4].result)
        val sd = stateFormSources(FormFake(form, listOf(page("sd")))).first { it.id == "us-sd-doh" }.lookup("Great Wall Restaurant", "315 East North Street, Rapid City, SD 57701", 44.0870, -103.2230)!!
        assertEquals("Inspection score 93 of 100", sd.headline)
        assertEquals("Inspection score 93 of 100, 5 violations", sd.history[0].result)
        assertEquals("Reinspect: 9 violations", sd.history[1].result)
    }

    @Test fun maineListsEveryVisitWithPassOrFail() = runBlocking {
        val http = FormFake("<form method='post'><input type='hidden' name='_csrf' value='tok=1'/><input name='name'/><select name=\"licenseType\"><option value=\"\">Select</option></select></form>", listOf(page("me")))
        val s = stateFormSources(http).first { it.id == "us-me-hip" }
        assertTrue(s.covers(43.6591, -70.2568, null))
        val r = s.lookup("McDonald's", "665 Hogan Rd, Bangor, ME 04401", 44.8370, -68.7450)!! // another stands at 665 Bath Road in Wiscasset
        assertEquals("Pass", r.headline)
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("2025-12-31", r.lastDate)
        assertEquals(4, r.history.size)
        assertEquals("2016-06-29", r.history.last().date)
        assertTrue(http.posts[0].second, "_csrf=tok%3D1" in http.posts[0].second && "name=mcdonald" in http.posts[0].second && "street=665" in http.posts[0].second)
        assertTrue(stateFormSources(http).first { it.id == "us-nd-hhs" }.covers(47.9330, -97.0900, null)) // Grand Forks
    }

    @Test fun oklahomaCountsWhatItMarksAsLinkedToIllness() = runBlocking {
        val http = FormFake(form, listOf(page("ok_list"), page("ok_page")))
        val s = stateFormSources(http).first { it.id == "us-ok-osdh" }
        val r = s.lookup("85 Asian Fusion", "14371 NE 23rd St, Choctaw, OK 73020", 35.4930, -97.2700)!!
        assertEquals("2026-05-12", r.lastDate)
        assertEquals("9 violations, 1 linked to foodborne illness", r.headline)
        assertEquals("No violations", r.history[1].result)
        assertTrue(http.posts[0].second, "cmbCounties=55" in http.posts[0].second && "txtSearch=%25fusion%25" in http.posts[0].second)
        assertTrue("__EVENTTARGET=dgRestaurants%24ctl03%24lbDetails" in http.posts[1].second)
        assertEquals("mcdonald", nameWord("McDonald's"))
        assertEquals("laja", nameWord("La Laja Mexican Restaurant"))
    }

    @Test fun alabamaIsPostedToItsSessionAddress() = runBlocking {
        val http = FormFake(form, listOf(page("al")))
        val s = stateFormSources(http).first { it.id == "us-al-adph" }
        assertTrue(s.covers(34.7304, -86.5861, null)) // Huntsville
        assertFalse(s.covers(33.5186, -86.8104, null)) // Birmingham's county keeps its own list
        val r = s.lookup("Burger King", "2331 Jordan Ln NW, Huntsville, AL 35816, USA", 34.7600, -86.6300)!!
        assertEquals("Inspection score 88 of 100", r.headline)
        assertEquals("2026-11-10", r.lastDate)
        assertEquals("https://foodscores.state.al.us/(S(abc))/default.aspx", http.posts[0].first)
        assertTrue("txtCity=Huntsville" in http.posts[0].second)
    }

    /** A reply that is no list is a failure, which is asked again, and never "not on the list", which is kept for a day. */
    @Test fun wisconsinsRefusalIsNoMiss() = runBlocking {
        for (reply in listOf("{\"error\":\"busy\"}", "<html>Forbidden</html>")) {
            val r = runCatching { WisconsinSource(InspectionHttp { reply }).lookup("Qdoba", "1150 N Water St, Milwaukee, WI 53202", 43.0450, -87.9110) }
            assertTrue(reply, r.exceptionOrNull() is InspectionFetchException)
        }
    }

    @Test fun wisconsinAsksTheDepartmentOfTheCityAndStopsAtAHumanCheck() = runBlocking {
        val saved = Json.parseToJsonElement(text("wisconsin.json")) as JsonObject
        val http = Fake(listOf("query=qdoba" to saved["list"].toString(), "formFacility.xsp?id=B1A7E1838088943488258160006E0D1E" to saved["page"].prim()!!))
        val s = WisconsinSource(http)
        assertTrue(s.covers(43.0389, -87.9065, null)) // Milwaukee
        assertFalse(s.covers(43.0731, -89.4012, null)) // Madison keeps a list of its own
        val r = s.lookup("Qdoba", "1150 N Water St, Milwaukee, WI 53202", 43.0450, -87.9110)!!
        assertEquals("City of Milwaukee Health Department", r.authority)
        assertEquals("No violations", r.headline)
        assertEquals("2026-01-26", r.lastDate)
        assertEquals("2 violations (2 core)", r.history[1].result)
        assertEquals("4 violations (1 priority, 3 core)", r.history[3].result) // "1 repeat" is one of the four
        assertEquals("Wauwatosa/Web.nsf", s.sitesFor("55079", "7700 W State St, Wauwatosa, WI 53213").first().path)
        assertEquals(listOf("hooligan", "the hooligan"), s.terms("Hooligan's"))
        var now = 0L
        val asked = ArrayList<String>()
        val shut = WisconsinSource(InspectionHttp { url -> asked.add(url); throw InspectionFetchException("http 405") }) { now }
        for (day in listOf(0L, 1L, 23L * 3600_000, 25L * 3600_000)) {
            now = day
            try { shut.lookup("Qdoba", "1150 N Water St, Milwaukee, WI 53202", 43.0450, -87.9110); throw IllegalStateException("no refusal seen") } catch (e: InspectionFetchException) { }
        }
        assertEquals(2, asked.size) // once, silence for a day, once more
    }
}
