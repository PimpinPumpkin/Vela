package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/**
 * Hits of the European sources over real restaurants as the app's own search returned them (sp-foodeurope-1202): 30 in a capital and 30 in a second city for each
 * bundled list and for Belgium (replies saved from the agency's page on 2026-12-02), 30 inner and 30 outer for Stockholm (replies saved from the e-service the same day).
 * Prints one `EUM|` line per hit and pins the hits, so a wrong record (another business's) shows as a line to read: every pinned hit was read by hand.
 */
class InspectEuropeMeasureTest {
    private fun res(n: String) = InspectEuropeMeasureTest::class.java.getResourceAsStream("/app/vela/core/inspect/$n")!!.bufferedReader(Charsets.UTF_8).readText()
    private val measure = Json.parseToJsonElement(res("eu_measure.json")).jsonObject
    private val day = LocalDate.parse("2026-12-02")

    private fun lists(id: String, areas: List<String>): List<String> {
        val src = OrdersListSource(InspectionEuropeLists.all.first { it.id == id }, today = { day })
        val hits = ArrayList<String>()
        runBlocking {
            for (area in areas) for ((i, e) in measure[area]!!.jsonArray.withIndex()) {
                val o = e.jsonObject
                val name = o["name"]!!.jsonPrimitive.content
                val addr = o["addr"]!!.jsonPrimitive.content
                InspectionMatcher.lastMatch = null
                val r = src.lookup(name, addr, 0.0, 0.0)
                val listed = if (r != null) InspectionMatcher.lastMatch?.name else null
                if (r != null) println("EUM|$id|$area|$i|$name|$addr|$listed|${r.headline}")
                if (r != null) hits.add("$area|$name|$listed")
            }
        }
        return hits
    }

    /** Ten premises taken from each list itself, asked the way the map writes their address: every one finds its own order. */
    private fun selfCheck(id: String): Pair<Int, Int> {
        val src = OrdersListSource(InspectionEuropeLists.all.first { it.id == id }, today = { day })
        val rows = src.listed().filter { InspectionMatcher.addressKey(streetFirst(it.street)) != null && it.date >= day.minusDays(150).toString() }
            .distinctBy { it.key }.take(10)
        var found = 0
        for (r in rows) {
            val got = runBlocking { src.lookup(r.name, r.street + ", " + r.town, 0.0, 0.0) }
            if (got != null && got.history.any { it.date == r.date }) found++ else println("EUM|self-miss|$id|${r.name}|${r.street}")
        }
        return rows.size to found
    }

    @Test fun listedPremisesFindThemselves() {
        for (id in listOf("ie-fsai-orders", "de-lfgb40", "hu-nebih-violations")) {
            val (n, found) = selfCheck(id)
            assertEquals("$id sample", 10, n)
            assertEquals("$id self matches", n, found)
        }
    }

    @Test fun irelandHits() = assertEquals(PINNED_IE, lists("ie-fsai-orders", listOf("Dublin", "Cork")))

    @Test fun germanyHits() = assertEquals(PINNED_DE, lists("de-lfgb40", listOf("Munich", "Nuremberg", "BerlinPankow")))

    @Test fun hungaryHits() = assertEquals(PINNED_HU, lists("hu-nebih-violations", listOf("Budapest", "Debrecen")))

    @Test fun stockholmHits() {
        val replies = Json.parseToJsonElement(res("se_measure.json")).jsonObject
        val http = object : InspectionHttp, InspectionForm {
            override suspend fun get(url: String): String? = null
            override suspend fun post(url: String, body: String, contentType: String): String? = postLarge(url, body, contentType, 0)
            override suspend fun postLarge(url: String, body: String, contentType: String, maxBytes: Long): String? {
                val head = Json.parseToJsonElement(body).jsonObject["FoodPlaceAddress"]!!.jsonPrimitive.content
                return (replies["replies"]!!.jsonObject[head] ?: Json.parseToJsonElement("[]")).toString()
            }
        }
        val src = StockholmFoodSource(http)
        val hits = ArrayList<String>()
        runBlocking {
            for ((group, arr) in replies["places"]!!.jsonObject) for ((i, e) in arr.jsonArray.withIndex()) {
                val o = e.jsonObject
                val name = o["name"]!!.jsonPrimitive.content
                val addr = o["addr"]!!.jsonPrimitive.content
                InspectionMatcher.lastMatch = null
                val r = src.lookup(name, addr, 59.33, 18.06)
                val listed = if (r != null) InspectionMatcher.lastMatch?.name else null
                if (r != null) println("EUM|se-stockholm|$group|$i|$name|$addr|$listed|${r.headline}")
                if (r != null) hits.add("$group|$name|$listed")
            }
        }
        assertEquals(PINNED_SE, hits)
    }

    @Test fun belgiumHits() {
        val data = Json.parseToJsonElement(res("be_measure.json")).jsonObject
        val http = InspectionHttp { url ->
            val q = java.net.URLDecoder.decode(url.substringAfter("q=").substringBefore("&"), "UTF-8")
            data["replies"]!!.jsonObject[q]?.jsonPrimitive?.content ?: ""
        }
        val src = FasfcSource(http)
        val hits = ArrayList<String>()
        runBlocking {
            for ((group, arr) in data["places"]!!.jsonObject) for ((i, e) in arr.jsonArray.withIndex()) {
                val o = e.jsonObject
                val name = o["name"]!!.jsonPrimitive.content
                val addr = o["addr"]!!.jsonPrimitive.content
                InspectionMatcher.lastMatch = null
                val r = src.lookup(name, addr, 50.85, 4.35)
                val listed = if (r != null) InspectionMatcher.lastMatch?.name else null
                if (r != null) println("EUM|be-fasfc|$group|$i|$name|$addr|$listed|${r.headline}")
                if (r != null) hits.add("$group|$name|$listed")
            }
        }
        assertEquals(PINNED_BE, hits)
    }

    private companion object {
        val PINNED_IE: List<String> = emptyList()
        val PINNED_DE: List<String> = listOf(
            "Nuremberg|Boteco - Brazilian restaurant & bar|Boteca Brazilian Bar & Food",
        )
        val PINNED_SE: List<String> = listOf(
            "inner|Frantzén|Restaurant Frantzén",
            "inner|Bistro Bestick City|Bistro Bestick",
            "inner|Salon Terminal|Thon Hotel Vasa, Salon Terminal",
            "inner|Restaurant Waipo|Waipo Stockholm/ EAT Market",
            "inner|Bistro Tartine|Bistro Tartine",
            "inner|Olli Ristorante|Ristorante Olli",
            "inner|Belgobaren|Belgobaren",
            "inner|Barrels Burger & Beer (City)|Barrels",
            "inner|Mae Thai Hötorget|Maethai, Hötorget",
            "inner|Krogen Soldaten Svejk|Krogen Soldaten Svejk",
            "inner|Aleks y Filip - Spansk restaurang|Aleks Y Filip",
            "inner|Restaurang Kvarnen|Restaurang Kvarnen",
            "inner|Viet Kitchen|Viet Kitchen, Götgatan 78",
            "inner|Stavros Taverna|Stavros Taverna",
            "inner|Florentine - Italian Restaurant|Florentine",
            "outer|Restaurant Kransen|Restaurang Kransen",
            "outer|Magic Masala|Magic Masala Indien Restaurang",
            "outer|Let's eat sushi - Liljeholmen|Lets Eat Sushi",
            "outer|BankOmat Seaside|Restaurang BankOmat Sea Side",
            "outer|Indian Garden|Indian Garden Sjövikstorget 10",
            "outer|Wong Kee Restaurang|Restaurang Wong Kee",
            "outer|The Swan|Restaurang The Swan",
            "outer|Del Mare Restaurang & Pizzeria|Pizzeria Del Mare",
            "outer|Sjöviks pizzeria|Sjöviks pizzeria",
            "outer|Pizzeria Pino|Pizzeria Pino",
            "outer|Brödernas|Brödernas Liljeholmskajen",
            "outer|https://www.beirutsbrygga.se/|Beiruts Brygga",
            "outer|Matkafé Mätarhuset|Matkafe Mätarhuset",
            "outer|Palak Paneer|Palak Paneer Indisk & Bengalisk Restaurang",
            "outer|Basilico|Basilico – Norra Djurgårdsstaden",
            "outer|Asia Wang|Wang Asia sushi dumplings",
            "outer|Selma Deli|Selma Deli.",
            "outer|Akasaka Sushi|Akasaka Sushi",
            "outer|Rockin Grill Djurgårdsstaden|Rockin Grill",
        )
        val PINNED_BE: List<String> = listOf(
            "Brussels|Rustic|RUSTIC",
            "Brussels|La Vigne|VIGNE",
            "Brussels|Emirdağ Köftecisi|EMIRDAG KOFTECISI 2",
            "Antwerp|Amvrosia cousina|AMVROSIA",
            "Antwerp|Souvlakeri \uD83C\uDDEC\uD83C\uDDF7|SOUVLAKERI",
            "Antwerp|Fish A'Gogo|Fish à GoGo",
            "Antwerp|The BBQ|The BBQ",
            "Antwerp|Zilte|Zilte",
            "Antwerp|No worries|No Worries",
            "Antwerp|Marcel|Restaurant Marcel",
            "Antwerp|'t Oud Clooster|'t Oud Klooster",
            "Antwerp|De Witte Leeuw | Gent|De Witte Leeuw",
        )
        val PINNED_HU: List<String> = emptyList()
    }
}
