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
 * New South Wales penalty notices against real places (sp-foodasia-1202): "general" = 240 Sydney restaurants from the app's own search (twelve points, 20 per
 * point); "listed" = the app's search for the trade names on the register (top three results of each). Prints one `NSM|` line per place with the register name
 * it matched and pins the hits a person reviewed.
 */
class InspectNswMeasureTest {
    private fun res(n: String) = InspectNswMeasureTest::class.java.getResourceAsStream("/app/vela/core/inspect/$n")!!.bufferedReader(Charsets.UTF_8).readText()

    @Test fun hitsOverRealSydneyPlaces() {
        val src = NswPenaltySource({ NswPenaltySource::class.java.getResourceAsStream(NswPenaltySource.RESOURCE) }, { LocalDate.parse("2026-12-02") })
        val hits = ArrayList<String>()
        runBlocking {
            for ((group, arr) in Json.parseToJsonElement(res("au_measure.json")).jsonObject) {
                for ((i, e) in arr.jsonArray.withIndex()) {
                    val o = e.jsonObject
                    val name = o["name"]!!.jsonPrimitive.content
                    val addr = o["addr"]!!.jsonPrimitive.content
                    val native = o["native"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull
                    InspectionMatcher.lastMatch = null
                    val r = src.lookup(name, addr, -33.87, 151.2) ?: native?.let { src.lookup(it, addr, -33.87, 151.2) }
                    val listed = if (r != null) InspectionMatcher.lastMatch?.name else null
                    println("NSM|$group|$i|$name|$addr|$listed|${r?.statusText}")
                    if (listed != null) hits.add("$group|$name|$listed")
                }
            }
        }
        assertEquals(PINNED, hits)
    }

    private val PINNED: List<String> = listOf(
        "general|Indigo Double Bay|INDIGO DOUBLE BAY",
        "general|Fujiyama Noodle Bar|FUJIYAMA NOODLE BAR",
        "listed|Top Impression Bakery Mascot|TOP IMPRESSION BAKERY CAFE",
        "register|Delicasella|DELICASELLA",
        "register|Milk flower|MILK FLOWER BLACKTOWN",
        "register|Damee Chaowei Restaurant Campsie|DAMEE CHAOWEI RESTAURANT CAMPSIE",
        "register|Goji Penrith|GOJI PENRITH",
        "register|PICO DE GALLO - Eastern Creek|PICO DE GALLO",
        "register|Yemendi Restaurant|YEMENDI",
        "register|Shalvey Bakery|SHALVEY BAKERY",
        "register|咱家（Homeway) Burwood|HOMEWAY",
        "register|Sehaj Indian Food and sweets|SEHAJ INDIAN FOODS AND SWEETS",
    )
}
