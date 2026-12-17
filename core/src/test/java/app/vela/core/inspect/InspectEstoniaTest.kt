package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * Estonia, the Agriculture and Food Board's precepts (sp-eepta-1203). The fixture is the register's reply shape with invented business names and real Tallinn
 * and Tartu street names; the person fields it carries (a register number, initials, the finding text) are fake values. No network: the transport is a fake.
 */
class InspectEstoniaTest {
    private val fixture = InspectEstoniaTest::class.java.getResourceAsStream("/app/vela/core/inspect/ee_pta_fixture.json")!!.bufferedReader(Charsets.UTF_8).readText()
    private val now = Instant.parse("2026-12-03T12:00:00Z").toEpochMilli()

    private class Fake(val cookieValue: String? = "tok-1", val reply: (String) -> String?) : InspectionHttp, InspectionForm {
        val posts = ArrayList<String>()
        val searches = ArrayList<Triple<String, String, Map<String, String>>>()
        override suspend fun get(url: String): String? = null
        override suspend fun post(url: String, body: String, contentType: String): String? { posts.add(body); return null } // the bare first POST: 404
        override suspend fun postWith(url: String, body: String, contentType: String, headers: Map<String, String>, maxBytes: Long): String? {
            searches.add(Triple(url, body, headers))
            return reply(body)
        }
        override suspend fun cookie(url: String, name: String): String? = if (name == "XSRF-TOKEN") cookieValue else null
    }

    private val http = Fake { fixture }
    private val src = EstoniaOrdersSource(http) { now }
    private fun ask(name: String, addr: String?, lat: Double = 59.4370, lng: Double = 24.7536) = runBlocking { src.lookup(name, addr, lat, lng) }

    @Test fun parsesTheReplyAndKeepsOnlyTheFourFields() {
        val r = src.parse(fixture)
        assertEquals(10, r.total)
        assertEquals(10, r.data.size)
        assertEquals("Kohvik Hall Kajakas", r.data[0].tegevuskohaNimi)
        assertEquals("01-425-26/201-1", r.data[0].ettekirjutuseDokumendiNr)
        assertEquals(Instant.parse("2026-11-24T09:30:00Z").toEpochMilli(), r.data[0].ettekirjutuseLoomiseAeg)
        assertNull(r.data[9].tegevuskohaNimi)
        assertNull(r.data[9].aadressTekst)
    }

    @Test fun addressTextIsNormalized() {
        val s = EstoniaOrdersSource.Companion::street
        assertEquals("Telliskivi street 60a", s("Telliskivi tn 60a/5, Põhja-Tallinna linnaosa, Tallinn, Harju maakond")!!.first)
        assertEquals(listOf("Põhja-Tallinna linnaosa", "Tallinn", "Harju maakond"), s("Telliskivi tn 60a/5, Põhja-Tallinna linnaosa, Tallinn, Harju maakond")!!.second)
        assertEquals("Sõpruse boulevard 201", s("Harju maakond, Tallinn, Mustamäe linnaosa, Sõpruse pst 201")!!.first)
        assertEquals("Pärnu road 125", s("Harju maakond, Tallinn, Kesklinna linnaosa, Pärnu mnt 125")!!.first)
        assertEquals("Taevavärava road 4a", s("Harju maakond, Rae vald, Lehmja küla, Taevavärava tee 4a")!!.first)
        assertEquals("Rüütli street 12", s("Tartu maakond, Tartu linn, Tartu linn, Rüütli tn 12")!!.first)
        assertEquals("Tartu street 5", s("Tartu tänav 5")!!.first)
        // the map writes the street first and a postcode after it
        assertEquals("Telliskivi 60a", s("Telliskivi 60a, 10412 Tallinn, Estonia")!!.first)
        // a village without a house number, a postcode alone and nothing: no street
        assertNull(s("Lääne-Viru maakond, Vinni vald, Põlula küla, Lauda"))
        assertNull(s("10412 Tallinn, Estonia"))
        assertNull(s(null))
        // the register's and the map's spellings of one address are one address, with and without the Estonian letters
        val reg = s("Harju maakond, Tallinn, Mustamäe linnaosa, Sõpruse pst 201")!!.first
        assertTrue(InspectionMatcher.sameAddress(reg, s("Sopruse pst 201, 12915 Tallinn")!!.first))
        assertEquals("oaousz", InspectionMatcher.fold("õäöüšž"))
        assertTrue(InspectionMatcher.sameAddress(s("Telliskivi tn 60a/5")!!.first, s("Telliskivi 60A, Tallinn")!!.first))
        assertFalse(InspectionMatcher.sameAddress(s("Telliskivi tn 60a/5")!!.first, s("Telliskivi tn 60")!!.first))
    }

    @Test fun theOrderIsFoundByNameAndAddressInOneRequest() {
        val r = ask("Kohvik Hall Kajakas", "Telliskivi 60a, 10412 Tallinn, Estonia")
        assertNotNull(r)
        assertEquals("Official order (Estonia, Agriculture and Food Board): 24 Nov 2026", r!!.headline)
        assertEquals("PENALTY", r.kind)
        assertNull(r.status)
        assertEquals("2026-11-24", r.lastDate)
        // two documents in the last 3 years (the first has two findings and counts once), the 2022 one is out
        assertEquals("2 official orders in the last 3 years, newest no. 01-425-26/201-1", r.statusText)
        assertEquals(listOf("2026-11-24" to "Official order no. 01-425-26/201-1", "2025-03-10" to "Official order no. 01-425-25/090-1"), r.history.map { it.date to it.result })
        assertEquals("https://jvis.agri.ee/jvis/avalik.html", r.sourceUrl)
        // the session POST, then one search with the token as a header, the longest whole word of the name and the 3-year start date
        assertEquals(1, http.posts.size)
        assertEquals(1, http.searches.size)
        val (url, body, headers) = http.searches[0]
        assertEquals("https://jvis.agri.ee/jvis/api/avalik/ettekirjutused/otsing", url)
        assertEquals("tok-1", headers["X-XSRF-TOKEN"])
        assertEquals("XMLHttpRequest", headers["X-Requested-With"])
        val b = Json.parseToJsonElement(body).jsonObject
        assertEquals("Kajakas", b["filter"]!!.jsonObject["tegevuskohaNimi"]!!.jsonPrimitive.content)
        assertEquals(Instant.parse("2023-12-02T22:00:00Z").toEpochMilli(), b["filter"]!!.jsonObject["ettekirjutuseLoomiseAegAlgusKp"]!!.jsonPrimitive.content.toLong())
        assertEquals(1, b["page"]!!.jsonObject["number"]!!.jsonPrimitive.int)
        // the token is kept: the next place sends no second session POST
        assertNotNull(ask("Restoran Sinine Hobu", "Pärnu mnt 125, 10141 Tallinn, Estonia"))
        assertEquals(1, http.posts.size)
        assertEquals(2, http.searches.size)
        // a Tartu place
        assertEquals("Official order (Estonia, Agriculture and Food Board): 5 May 2026", ask("Pubi Punane Rebane", "Rüütli 12, 51006 Tartu, Estonia", 58.3785, 26.7290)!!.headline)
    }

    @Test fun sameStreetOtherNameAndNameAloneShowNothing() {
        assertNull(ask("Fika Maja", "Telliskivi 60a, 10412 Tallinn, Estonia"))
        assertNull(ask("Kohvik Hall Kajakas", "Telliskivi 62, 10412 Tallinn, Estonia"))
        assertNull(ask("Kohvik Hall Kajakas", "Narva mnt 5, 10117 Tallinn, Estonia"))
        assertNull(ask("Kohvik Hall Kajakas", "Telliskivi, 10412 Tallinn, Estonia"))
        // another premises with the same word at another address is not this one
        assertNull(ask("Kajakas Kohvik", "Narva mnt 5, 10117 Tallinn, Estonia"))
        // a premises of the same name served on a private person has no name or address to match
        assertNull(ask("J. T.", "Telliskivi 60a, 10412 Tallinn, Estonia"))
    }

    @Test fun aPlaceWithoutAStreetAndHouseNumberAsksNothing() {
        val n = http.searches.size + http.posts.size
        assertNull(ask("Kohvik Hall Kajakas", "Tallinn, Estonia"))
        assertNull(ask("Kohvik Hall Kajakas", null))
        assertEquals(n, http.searches.size + http.posts.size)
    }

    @Test fun aSecondPageIsAskedOnlyWhenTheFirstHoldsNoMatchAndNeverAThird() {
        val first = Json.parseToJsonElement(fixture).jsonObject["data"] as JsonArray
        val others = JsonArray(first.filter { it.jsonObject["tegevuskohaNimi"]?.jsonPrimitive?.content?.contains("Hobu") != true && it.jsonObject["tegevuskohaNimi"]?.jsonPrimitive?.content?.contains("Rebane") != true })
        val pages = HashMap<Int, String>()
        fun page(total: Int, rows: JsonArray) = JsonObject(mapOf("total" to kotlinx.serialization.json.JsonPrimitive(total), "data" to rows)).toString()
        val hobu = JsonArray(first.filter { it.jsonObject["tegevuskohaNimi"]?.jsonPrimitive?.content?.contains("Hobu") == true })
        pages[1] = page(450, others)
        pages[2] = page(450, hobu)
        val fake = Fake { body -> pages[Json.parseToJsonElement(body).jsonObject["page"]!!.jsonObject["number"]!!.jsonPrimitive.int] }
        val s = EstoniaOrdersSource(fake) { now }
        val r = runBlocking { s.lookup("Restoran Sinine Hobu", "Pärnu mnt 125, 10141 Tallinn, Estonia", 59.43, 24.75) }
        assertNotNull(r)
        assertEquals(2, fake.searches.size)
        // no match on either page: two searches, never three
        val none = Fake { body -> page(450, others) }
        val s2 = EstoniaOrdersSource(none) { now }
        assertNull(runBlocking { s2.lookup("Restoran Sinine Hobu", "Pärnu mnt 125, 10141 Tallinn, Estonia", 59.43, 24.75) })
        assertEquals(2, none.searches.size)
        // the filter found everything on the first page: no second search
        val small = Fake { page(3, others) }
        assertNull(runBlocking { EstoniaOrdersSource(small) { now }.lookup("Restoran Sinine Hobu", "Pärnu mnt 125, 10141 Tallinn, Estonia", 59.43, 24.75) })
        assertEquals(1, small.searches.size)
    }

    @Test fun noTokenIsAFetchFailureNotAMiss() {
        val s = EstoniaOrdersSource(Fake(null) { fixture }) { now }
        try {
            runBlocking { s.lookup("Kohvik Hall Kajakas", "Telliskivi 60a, 10412 Tallinn, Estonia", 59.437, 24.75) }
            org.junit.Assert.fail("expected a fetch failure")
        } catch (e: InspectionFetchException) {
            assertEquals("no token", e.message)
        }
        // a refused search drops the token so the next place sets the session up again
        val refused = Fake { null }
        val s2 = EstoniaOrdersSource(refused) { now }
        for (i in 1..2) {
            try {
                runBlocking { s2.lookup("Kohvik Hall Kajakas", "Telliskivi 60a, 10412 Tallinn, Estonia", 59.437, 24.75) }
                org.junit.Assert.fail("expected a fetch failure")
            } catch (e: InspectionFetchException) {
                assertEquals("search refused", e.message)
            }
        }
        assertEquals(2, refused.posts.size)
    }

    @Test fun privateFieldsAreNotInTheModelOrTheRow() {
        for (c in listOf(EePrecept::class.java, EeReply::class.java)) {
            val names = c.declaredFields.map { it.name.lowercase() }
            assertFalse(c.simpleName, names.any { n -> listOf("isikukood", "kaitleja", "eesnimi", "perenimi", "allkirjasta", "tuvastatud", "resolutsioon", "isiku").any { it in n } })
        }
        fun fields(c: Class<*>) = c.declaredFields.filter { !it.isSynthetic && !java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.name }.toSet()
        assertEquals(setOf("tegevuskohaNimi", "aadressTekst", "ettekirjutuseDokumendiNr", "ettekirjutuseLoomiseAeg"), fields(EePrecept::class.java))
        assertEquals(setOf("total", "data"), fields(EeReply::class.java))
        val r = ask("Kohvik Hall Kajakas", "Telliskivi 60a, 10412 Tallinn, Estonia")!!
        val text = listOf(r.authority, r.statusText, r.headline, r.sourceUrl.orEmpty()) + r.history.map { it.result }
        for (secret in listOf("00000000000", "INVENTED", "Invented finding", "Test", "Person")) assertFalse(secret, text.any { secret in it })
        // the fixture does carry them, so the model, not the data, is what keeps them out
        assertTrue("00000000000" in fixture)
    }

    @Test fun coverageIsEstoniaOnly() {
        for ((lat, lng) in listOf(59.4370 to 24.7536, 58.3780 to 26.7290, 58.2500 to 22.4850)) assertTrue("$lat,$lng", src.covers(lat, lng, null))
        // Helsinki, Riga, Ivangorod on the Russian side of the Narva river
        for ((lat, lng) in listOf(60.1699 to 24.9384, 56.9496 to 24.1052, 59.3745 to 28.2200)) assertFalse("$lat,$lng", src.covers(lat, lng, null))
    }
}
