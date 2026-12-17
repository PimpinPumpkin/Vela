package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * sp-foodworld3-1201: Nova Scotia Environment's inspection reports. The fixtures are the form page's hidden fields, the search result table and
 * the details page of three establishments in three towns (fetched live 2026-12-01, trimmed).
 */
class InspectNovaScotiaTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()
    private val cases = (Json.parseToJsonElement(text("ns_cases.json")) as JsonArray).map { it as JsonObject }
    private fun JsonObject.s(k: String) = (this[k] as JsonPrimitive).contentOrNull!!
    private fun JsonObject.d(k: String) = (this[k] as JsonPrimitive).doubleOrNull!!

    private class Server(val n: Int, val read: (String) -> String) : InspectionHttp, InspectionForm {
        val gets = ArrayList<String>()
        val posts = ArrayList<String>()
        override suspend fun get(url: String): String? {
            gets.add(url)
            return if ("Details.aspx" in url) read("ns_detail_$n.html") else read("ns_form.html")
        }

        override suspend fun post(url: String, body: String, contentType: String): String? { posts.add(body); return read("ns_search_$n.html") }
    }

    @Test fun threeEstablishmentsShowTheirNewestInspectionAsACountNeutral() = runBlocking {
        assertEquals(3, cases.size)
        for (c in cases) {
            val n = c.s("n").toInt()
            val server = Server(n, ::text)
            val s = NovaScotiaSource(server)
            assertTrue(s.covers(c.d("lat"), c.d("lng"), null))
            val r = s.lookup(c.s("name"), c.s("address"), c.d("lat"), c.d("lng"))
            assertNotNull("case $n", r)
            r!!
            val k = c.s("deficiencies").toInt()
            assertEquals(c.s("date"), r.lastDate)
            assertEquals(if (k == 0) "No violations" else if (k == 1) "1 violation" else "$k violations", r.headline)
            assertNull(r.status)
            assertEquals("COUNT", r.kind)
            assertEquals(2, server.gets.size)
            assertEquals(1, server.posts.size)
            assertTrue(server.posts[0], "TxtEstablishmentStreetNo=${c.s("no")}" in server.posts[0] && "__VIEWSTATE=" in server.posts[0])
            assertTrue(r.history.size >= 1)
        }
    }

    @Test fun anotherBusinessAtThatNumberIsNotMatched() = runBlocking {
        val server = Server(2, ::text)
        assertNull(NovaScotiaSource(server).lookup("Zzyzx Qwerty Lounge", "28 Titus St, Halifax, NS", 44.652, -63.640))
        assertEquals(1, server.gets.size)
    }

    @Test fun theSearchWordIsTheLongestWordAsWritten() {
        val s = NovaScotiaSource(InspectionHttp { null })
        assertEquals("Alexandra", s.searchWord("Alexandra's Pizza"))
        assertEquals("Subway", s.searchWord("Subway #7645"))
        assertFalse(s.searchWord("A B") != null)
    }

    @Test fun anAreaOutsideTheProvinceIsNotAsked() {
        val s = NovaScotiaSource(InspectionHttp { null })
        assertFalse(s.covers(51.5, -0.12, null))
        assertFalse(s.covers(45.50, -73.57, null))
    }
}
