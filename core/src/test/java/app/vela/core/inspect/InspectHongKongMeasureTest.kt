package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/**
 * Hong Kong suspension list against real places (sp-foodasia-1202): "listed" = the app's own search for the shop signs on the list of 2026-12-02 (top four
 * results of each), "general" = 160 restaurants from eight points. Prints one `HKM|` line per place with the listed shop sign it matched and pins the hits.
 */
class InspectHongKongMeasureTest {
    private fun res(n: String) = InspectHongKongMeasureTest::class.java.getResourceAsStream("/app/vela/core/inspect/$n")!!.bufferedReader(Charsets.UTF_8).readText()

    @Test fun hitsOverRealHongKongPlaces() {
        val src = FehdSuspensionSource({ res("hk_suspended.html") }, { LocalDate.parse("2026-12-02") })
        val hits = ArrayList<String>()
        runBlocking {
            for ((group, arr) in Json.parseToJsonElement(res("hk_measure.json")).jsonObject) {
                for ((i, e) in arr.jsonArray.withIndex()) {
                    val o = e.jsonObject
                    val name = o["name"]!!.jsonPrimitive.content
                    val addr = o["addr"]!!.jsonPrimitive.content
                    val native = o["native"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull
                    InspectionMatcher.lastMatch = null
                    val r = src.lookup(name, addr, 22.3, 114.17) ?: native?.let { src.lookup(it, addr, 22.3, 114.17) }
                    val listed = if (r != null) InspectionMatcher.lastMatch?.name else null
                    println("HKM|$group|$i|$name|$addr|$listed|${r?.statusText}")
                    if (listed != null) hits.add("$group|$name|$listed")
                }
            }
        }
        assertEquals(PINNED, hits)
    }

    private val PINNED: List<String> = listOf(
        "listed|甄記冰室|甄記冰室",
        "listed|Kam Ming Chiu Chow Restaurant|金銘潮州炒麵餐廳",
        "listed|Kam Ming Chiu Chow Restaurant|金銘潮州炒麵餐廳",
        "listed|Hong Lin Restaurant|Hong Lin Restaurant",
        "listed|君戶鍋貼大王 (新蒲崗)|君戶鍋貼大王",
        "listed|My Cafe|MY Cafe",
        "listed|甄記冰室|甄記冰室",
        "listed|Kam Ming Chiu Chow Restaurant|金銘潮州炒麵餐廳",
        "listed|Kam Ming Chiu Chow Restaurant|金銘潮州炒麵餐廳",
        "listed|Biu Kee Lok Yuen|BIU KEE LOK YUEN CHIU CHAU NOODLES RESTAURANT",
        "listed|一冰廳（沙田石門）|一冰廳",
        "listed|至尊重慶雞煲|至尊重慶雞煲",
    )
}
