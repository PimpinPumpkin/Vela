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

/**
 * The hit rate of the Taipei matcher over 200 real restaurants as the map's own search returned them (sp-foodasia-1202; ten points, 20 per point,
 * "restaurants"). Prints one `TWM|` line per restaurant with the listed name it matched, and pins the hits a person reviewed as the same business.
 */
class InspectTaiwanMeasureTest {
    @Test fun hitsOverRealTaipeiRestaurants() {
        val text = InspectTaiwanMeasureTest::class.java.getResourceAsStream("/app/vela/core/inspect/tw_measure.json")!!.bufferedReader(Charsets.UTF_8).readText()
        val src = TaiwanHygieneSource()
        val hits = ArrayList<String>()
        runBlocking {
            for ((area, arr) in Json.parseToJsonElement(text).jsonObject) {
                for ((i, e) in arr.jsonArray.withIndex()) {
                    val o = e.jsonObject
                    val name = o["name"]!!.jsonPrimitive.content
                    val addr = o["addr"]!!.jsonPrimitive.content
                    val native = o["native"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull
                    InspectionMatcher.lastMatch = null
                    val r = src.lookup(name, addr, 25.04, 121.55) ?: native?.let { src.lookup(it, addr, 25.04, 121.55) }
                    val listed = if (r != null) InspectionMatcher.lastMatch?.name else null
                    println("TWM|$area|$i|$name|$listed")
                    if (listed != null) hits.add("$area|$name|$listed")
                }
            }
        }
        println("TWM|SIZE|" + src.size())
        assertEquals(PINNED.map { java.text.Normalizer.normalize(it, java.text.Normalizer.Form.NFC) }, hits.map { java.text.Normalizer.normalize(it, java.text.Normalizer.Form.NFC) })
    }

    private val PINNED: List<String> = listOf(
        "Taipei|Wulao Xinyi|無老鍋-台北信義店",
        "Taipei|The Ukai Taipei|the ukai taipei",
        "Taipei|Taïrroir|Taïrroir 態芮",
        "Taipei|La Vie by Thomas Bühner 餐廳|La Vie by Thomas Bühner",
        "Taipei|Tempura Sugimura|天婦羅 杉村",
        "Taipei|Dian Shui Lou|點水樓 - 大直店",
    )
}
