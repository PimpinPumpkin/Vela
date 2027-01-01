package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The MyHealthDepartment sites (Dallas, Multnomah County, Colorado state, El Paso County). The fixtures are the site's own
 * JSON replies from the keyless search (fetched live 2026-12-01, three or four places per site).
 */
class InspectMhdTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()
    private val cases = (Json.parseToJsonElement(text("mhd_cases.json")) as JsonArray).map { it as JsonObject }
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    private fun site(id: String) = MhdSites.all.first { it.id == id }
    private fun center(id: String) = site(id).box.let { (it[0] + it[2]) / 2 to (it[1] + it[3]) / 2 }

    private class Fake(val body: String, val posts: MutableList<String> = ArrayList()) : InspectionHttp, InspectionForm {
        override suspend fun get(url: String): String? = null
        override suspend fun post(url: String, body: String, contentType: String): String? { posts.add(body); return this.body }
    }

    @Test fun everySiteReadsItsOwnWords() = runBlocking {
        assertTrue(cases.size >= 140)
        for (c in cases) {
            val id = c.s("id")!!
            val fake = Fake(text(c.s("fixture")!!))
            val s = MhdSource(site(id), fake) { "2026-12-01" }
            val (lat, lng) = center(id)
            assertTrue("$id covers", s.covers(lat, lng, null))
            val r = s.lookup(c.s("name")!!, c.s("address"), lat, lng)
            assertNotNull("$id ${c.s("fixture")} matched", r)
            r!!
            assertEquals(c.s("date"), r.lastDate)
            if (site(id).mode == "SCORE") {
                assertNull("$id neutral", r.status)
                assertEquals("COUNT", r.kind)
                assertEquals("Inspection score ${c.s("score")} of 100", r.headline)
            } else {
                val (st, title) = when (c.s("word")!!.trim().lowercase()) {
                    "pass", "passed" -> InspectionStatus.PASS to "Passed inspection"
                    "a" -> InspectionStatus.PASS to "Grade A"
                    "b" -> InspectionStatus.CONDITIONAL to "Grade B"
                    "c" -> InspectionStatus.FAIL to "Grade C"
                    "fail", "failed" -> InspectionStatus.FAIL to "Failed inspection"
                    else -> InspectionStatus.CONDITIONAL to "Reinspection required"
                }
                assertEquals("$id status", st, r.status)
                assertEquals("$id headline", title, r.headline)
                assertEquals("RESULT", r.kind)
            }
            assertTrue("$id one post at most per term", fake.posts.size in 1..3)
        }
    }

    @Test fun theHouseNumberAndStreetAreAskedFirstThenTheName() = runBlocking {
        val s = MhdSource(site("us-tx-dallas"), Fake("[]")) { "2026-12-01" }
        val t = s.terms("Big O Pizza & Pasta", "13531 Montfort Dr Ste 117, Dallas, TX 75240")
        assertEquals(listOf("13531 montfort", "Big O Pizza & Pasta", "pizza"), t)
        val body = Json.parseToJsonElement(s.searchBody("13531 montfort")) as JsonObject
        assertEquals("searchInspections", body.s("task"))
        assertEquals("dallas", ((body["data"] as JsonObject).s("path")))
    }

    @Test fun aDifferentBusinessIsNotMatched() = runBlocking {
        for (c in cases) {
            val id = c.s("id")!!
            val (lat, lng) = center(id)
            assertNull(MhdSource(site(id), Fake(text(c.s("fixture")!!))) { "2026-12-01" }.lookup("Zzyzx Qwerty Lounge", c.s("address"), lat, lng))
        }
    }

    @Test fun noFormSeamMeansNoLookup() = runBlocking {
        val s = MhdSource(site("us-tx-dallas"), InspectionHttp { null })
        assertNull(s.lookup("Anything Cafe", "1 Main St, Dallas, TX", 32.78, -96.8))
    }

    @Test fun eachSiteIsAskedOnlyInsideItsOwnArea() {
        for (d in MhdSites.all) {
            val s = MhdSource(d, InspectionHttp { null })
            assertFalse(d.id, s.covers(51.5, -0.12, null))
            assertFalse(d.id, s.covers(0.0, 0.0, null))
        }
    }

    @Test fun placerCountyPlacardsMapToInspectionStatus() = runBlocking {
        val body = """
            [
              {"permitID":"P1","establishmentName":"Roseville Coffee","addressLine1":"101 Main St","city":"Roseville","zip":"95678","programName":"Retail Food","inspectionDate":"2026-11-12","InspectionOutcome":"Green Placard"},
              {"permitID":"P2","establishmentName":"Auburn Grill","addressLine1":"202 High St","city":"Auburn","zip":"95603","programName":"Retail Food","inspectionDate":"2026-11-10","InspectionOutcome":"Yellow Placard"},
              {"permitID":"P3","establishmentName":"Rocklin Diner","addressLine1":"303 Oak St","city":"Rocklin","zip":"95677","programName":"Retail Food","inspectionDate":"2026-11-09","InspectionOutcome":"Red Placard"}
            ]
        """.trimIndent()
        val s = MhdSource(site("us-ca-placer"), Fake(body)) { "2026-12-01" }
        assertTrue(s.covers(38.7521, -121.2880, null))
        val g = s.lookup("Roseville Coffee", "101 Main St, Roseville, CA 95678", 38.7521, -121.2880)!!
        assertEquals("Green Placard", g.headline)
        assertEquals(InspectionStatus.PASS, g.status)
        val y = s.lookup("Auburn Grill", "202 High St, Auburn, CA 95603", 38.8966, -121.0769)!!
        assertEquals("Yellow Placard", y.headline)
        assertEquals(InspectionStatus.CONDITIONAL, y.status)
        val r = s.lookup("Rocklin Diner", "303 Oak St, Rocklin, CA 95677", 38.7907, -121.2358)!!
        assertEquals("Red Placard", r.headline)
        assertEquals(InspectionStatus.CLOSED, r.status)
    }
}
