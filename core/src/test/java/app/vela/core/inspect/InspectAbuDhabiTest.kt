package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Abu Dhabi's Zadna rating on the authority's own reply, saved on 2026-12-25 (cut to the fields that are read; no phone, mail or inspector). */
class InspectAbuDhabiTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()

    /** Answers a request whose address or body contains the key; a request nobody expected fails the test. */
    private class Fake(private val replies: List<Pair<String, String>>) : InspectionHttp, InspectionForm {
        val asked = ArrayList<String>()
        private fun answer(what: String): String { asked.add(what); return replies.firstOrNull { it.first in what }?.second ?: throw AssertionError("not expected: $what") }
        override suspend fun get(url: String): String = answer(url)
        override suspend fun post(url: String, body: String, contentType: String): String = answer("$url $body")
    }

    private val zadna = Json.parseToJsonElement(text("zadna_abudhabi.json")) as JsonObject

    @Test fun abuDhabiIsMatchedByNameAndPlace() = runBlocking {
        val http = Fake(listOf("House of Tea" to zadna["House of Tea"].toString(), "La Brioche" to zadna["La Brioche"].toString(), "Zuma" to zadna["Zuma"].toString(), "\"house\"" to "[]"))
        val s = ZadnaSource(http)
        assertTrue(s.covers(24.4964, 54.3829, null))
        assertFalse(s.covers(25.1972, 55.2744, null)) // Dubai
        val tea = s.lookup("House of Tea", null, 24.4125, 54.5053)!!
        assertEquals("Food safety rating: Excellent", tea.headline)
        assertEquals(InspectionStatus.PASS, tea.status)
        assertEquals("2026-06-23", tea.lastDate)
        assertNull(s.lookup("House of Tea", null, 24.6000, 54.7500)) // a branch the authority does not list there
        // Zuma's row has no position: the area the map's address names and the same name decide
        assertNotNull(s.lookup("Zuma Abu Dhabi", "The Galleria, Al Maryah Island, Abu Dhabi", 24.5018, 54.3905))
        assertNull(s.lookup("Zuma Abu Dhabi", "Corniche Road, Al Bateen, Abu Dhabi", 24.4560, 54.3300))
        assertEquals("BROCCOLI PIZZA & PASTA", s.tidy("BROCCOLI PIZZA & PASTA - BRANCH OF ABU DHABI 1"))
        assertFalse(zadna.toString().contains("Mobile_Number"))
    }
}
