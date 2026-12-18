package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Singapore's SAFE grades (sp-foodasia-1202). The replies are the track-record API's own answers for real postal codes (saved 2026-12-02), the places real
 * restaurants as the map's search returned them.
 */
class InspectSingaporeTest {
    private val replies = Json.parseToJsonElement(
        InspectSingaporeTest::class.java.getResourceAsStream("/app/vela/core/inspect/sg_replies.json")!!.bufferedReader(Charsets.UTF_8).readText(),
    ).jsonObject
    private val urls = ArrayList<String>()
    private val src = SfaSafeSource(InspectionHttp { url -> urls.add(url); replies[url.substringAfter("postal_cd=")]?.let { """{"trackRecords":$it}""" } })
    private fun ask(name: String, addr: String) = runBlocking { src.lookup(name, addr, 1.3, 103.85) }

    @Test fun listedRestaurantsGetTheirGrade() {
        val cases = listOf(
            Triple("Les Amis", "1 Scotts Rd, #01 - 16 Shaw Centre, Singapore 228208", "LES AMIS RESTAURANT"),
            Triple("Poulet + Brasserie - ION Orchard", "2 Orchard Turn, #B3-21 ION Orchard, Singapore 238801", "Poulet + Brasserie"),
            Triple("Luke's Oyster Bar & Chop House", "22 Gemmill Ln, Singapore 069257", "LUKE'S OYSTER BAR AND CHOP HOUSE"),
            Triple("OPPA Bibimbap", "10 Tampines Central 1, #02-05, Singapore 529536", "OPPA BIBIMBAP"),
            Triple("Tiong Bahru Bakery", addrOf("Tiong Bahru Bakery"), "TIONG BAHRU BAKERY"),
            Triple("Warung Leko", "162 Rochor Rd, Singapore 188437", "WARUNG LEKO"),
        )
        for ((n, a, listed) in cases) {
            InspectionMatcher.lastMatch = null
            val r = ask(n, a)
            assertNotNull("no row for $n", r)
            assertEquals(listed, InspectionMatcher.lastMatch?.name)
            assertTrue(r!!.headline.startsWith("SAFE grade"))
            assertEquals("RESULT", r.kind)
        }
        assertTrue(urls.all { it.startsWith("https://www.sfa.gov.sg/api/track-record/search?postal_cd=") })
    }

    private fun addrOf(prefix: String): String {
        val text = InspectSingaporeTest::class.java.getResourceAsStream("/app/vela/core/inspect/sg_measure.json")!!.bufferedReader(Charsets.UTF_8).readText()
        return Json.parseToJsonElement(text).jsonObject.getValue("Singapore").let { it as kotlinx.serialization.json.JsonArray }
            .map { it.jsonObject }.first { it.getValue("name").toString().contains(prefix) }.getValue("addr").toString().trim('"')
    }

    @Test fun aVenueNamedInTheTitleIsNotTheVenueLicense() {
        // the Gardens by the Bay license is another business than the restaurant inside it; the restaurant has its own license
        InspectionMatcher.lastMatch = null
        assertNotNull(ask("Foura (Gardens By The Bay)", "18 Marina Gardens Dr, #01-23 IMBA Theatre, Singapore 018953"))
        assertEquals("Foura", InspectionMatcher.lastMatch?.name)
        // PS.Cafe and Roberta's at the Sands are not the Sands' own license (Marina Bay Sands Pte Ltd)
        assertNull(ask("PS.Cafe Marina Bay Sands", "10 Bayfront Ave, B2-119-120A, Singapore 018956"))
        assertNull(ask("Roberta’s Marina Bay Sands", "2 Bayfront Ave, B1-45, Singapore 018972"))
        assertTrue(src.sameHead("Marina Bay Sands Singapore", "Marina Bay Sands Pte Ltd"))
        assertFalse(src.sameHead("PS.Cafe Marina Bay Sands", "Marina Bay Sands Pte Ltd"))
    }

    @Test fun anotherBusinessOrAnotherAddressGetsNothing() {
        val addr = "10 Tampines Central 1, #02-05, Singapore 529536"
        assertNotNull(ask("OPPA Bibimbap", addr))
        assertNull(ask("OPPA Burger Bar", addr))
        assertNull(ask("OPPA Bibimbap", "12 Tampines Central 1, #02-05, Singapore 529536"))
        // no postal code, no request
        urls.clear()
        assertNull(ask("OPPA Bibimbap", "Tampines Central 1, Singapore"))
        assertTrue(urls.isEmpty())
    }

    @Test fun gradesAreInEnglishAndByTheAgencysScale() {
        val a = src.toRecord(Json.parseToJsonElement("""{"grade":"A","sus_start_date":"NA"}""").jsonObject)!!
        assertEquals(InspectionStatus.PASS, a.status); assertEquals("A", a.grade)
        assertEquals(InspectionStatus.FAIL, src.toRecord(Json.parseToJsonElement("""{"grade":"C","sus_start_date":"NA"}""").jsonObject)!!.status)
        val n = src.toRecord(Json.parseToJsonElement("""{"grade":"New","sus_start_date":"NA"}""").jsonObject)!!
        assertNull(n.status); assertNull(n.grade)
        assertEquals(InspectionStatus.CLOSED, src.toRecord(Json.parseToJsonElement("""{"grade":"B","sus_start_date":"2026-11-01"}""").jsonObject)!!.status)
        assertNull(src.toRecord(Json.parseToJsonElement("""{"grade":"Not Under SAFE","sus_start_date":"NA"}""").jsonObject))
    }
}
