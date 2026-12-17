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
 * Stockholm, the City's food inspection e-service (sp-foodeurope-1202). The replies are the service's own, saved 2026-12-02 (reduced to the fields the source reads);
 * the places are real restaurants as the map's search returned them.
 */
class InspectStockholmTest {
    private val replies = Json.parseToJsonElement(
        InspectStockholmTest::class.java.getResourceAsStream("/app/vela/core/inspect/se_measure.json")!!.bufferedReader(Charsets.UTF_8).readText(),
    ).jsonObject["replies"]!!.jsonObject
    private val posts = ArrayList<String>()
    private val http = object : InspectionHttp, InspectionForm {
        override suspend fun get(url: String): String? = error("no GET expected")
        override suspend fun post(url: String, body: String, contentType: String): String? = postLarge(url, body, contentType, 600_000)
        override suspend fun postLarge(url: String, body: String, contentType: String, maxBytes: Long): String? {
            posts.add(url)
            val head = Json.parseToJsonElement(body).jsonObject["FoodPlaceAddress"]!!.toString().trim('"')
            return (replies[head] ?: Json.parseToJsonElement("[]")).toString()
        }
    }
    private val src = StockholmFoodSource(http)
    private fun ask(name: String, addr: String?) = runBlocking { src.lookup(name, addr, 59.33, 18.06) }

    @Test fun inspectedRestaurantsGetTheirResult() {
        val cases = listOf(
            Triple("Frantz\u00e9n", "Klara Norra kyrkogata 26, 111 22 Stockholm, Sweden", InspectionStatus.PASS),
            Triple("Krogen Soldaten Svejk", "\u00d6stg\u00f6tagatan 35, 116 25 Stockholm, Sweden", InspectionStatus.PASS),
            Triple("Restaurang Kvarnen", "Tj\u00e4rhovsgatan 4, 116 21 Stockholm, Sweden", InspectionStatus.PASS),
            Triple("The Swan", "Nio\u00f6rtsv\u00e4gen 36, 117 63 Stockholm, Sweden", InspectionStatus.CONDITIONAL),
            Triple("Sj\u00f6viks pizzeria", "Sj\u00f6viksv\u00e4gen 32, 117 76 Stockholm, Sweden", InspectionStatus.PASS),
            Triple("Brod\u00e4rnas", "Sj\u00f6vikskajen 24, 117 43 Stockholm, Sweden", InspectionStatus.PASS),
        )
        for ((n, a, st) in cases) {
            val r = ask(n, a)
            assertNotNull("no row for $n", r)
            assertEquals("RESULT", r!!.kind)
            assertEquals(n, st, r.status)
            assertTrue(r.headline, r.headline == "No issues found" || r.headline.startsWith("Issues found"))
            assertTrue(r.history.size >= 2)
            assertFalse((listOf(r.headline, r.authority) + r.history.map { it.result }).any { c -> c.any { it in "\u00e5\u00e4\u00f6" } })
        }
        assertEquals("2026-09-18", ask("The Swan", "Nio\u00f6rtsv\u00e4gen 36, 117 63 Stockholm, Sweden")!!.lastDate)
    }

    @Test fun anotherBusinessOrAnotherAddressGetsNothing() {
        // the building of the Rockin Grill (two premises are registered there): a third business gets nothing
        assertNotNull(ask("Rockin Grill Djurg\u00e5rdsstaden", "L\u00f6v\u00e4ngsgatan 14, 115 42 Stockholm, Sweden"))
        assertNull(ask("Hamburger Palace", "L\u00f6v\u00e4ngsgatan 14, 115 42 Stockholm, Sweden"))
        // the same name at another number, a street that is not in the register, and a place with no street address
        assertNull(ask("Frantz\u00e9n", "Klara Norra kyrkogata 28, 111 22 Stockholm, Sweden"))
        assertNull(ask("Frantz\u00e9n", "Kungsgatan 99, 111 22 Stockholm, Sweden"))
        assertNull(ask("Frantz\u00e9n", "Stockholm, Sweden"))
        assertNull(ask("Frantz\u00e9n", null))
    }

    @Test fun oneRequestPerPlace() {
        posts.clear()
        ask("Restaurang Kvarnen", "Tj\u00e4rhovsgatan 4, 116 21 Stockholm, Sweden")
        assertEquals(listOf(StockholmFoodSource.URL), posts)
        assertTrue(src.covers(59.33, 18.06, null))
        assertFalse(src.covers(57.70, 11.97, null))
    }

    @Test fun aPlaceNotInspectedYetShowsNothing() {
        val body = """[{"Id":"x","Name":"Nytt Cafe","Address":"Testgatan 1","InspectionList":[]}]"""
        val s = StockholmFoodSource(object : InspectionHttp, InspectionForm {
            override suspend fun get(url: String): String? = null
            override suspend fun post(url: String, body: String, contentType: String): String? = null
            override suspend fun postLarge(url: String, body: String, contentType: String, maxBytes: Long): String? = body.let { """[{"Id":"x","Name":"Nytt Cafe","Address":"Testgatan 1","InspectionList":[]}]""" }
        })
        assertNull(runBlocking { s.lookup("Nytt Cafe", "Testgatan 1, 111 11 Stockholm", 59.33, 18.06) })
        assertEquals(1, s.places(body).size)
    }
}
