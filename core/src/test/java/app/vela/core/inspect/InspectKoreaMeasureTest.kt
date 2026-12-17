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
 * The hit rate of the Korea matcher over real restaurants as the map's own search returned them (sp-foodkorea-1202): 160 in Seoul and 160 in Busan
 * (eight points each, 20 per point, "restaurants"). Prints one `KRM|` line per restaurant with the listed name it matched, and pins the hits a person
 * reviewed as the same business, so a looser matcher that adds a record fails here until its new pairs are read.
 */
class InspectKoreaMeasureTest {
    @Test fun hitsOverRealSeoulAndBusanRestaurants() {
        val text = InspectKoreaMeasureTest::class.java.getResourceAsStream("/app/vela/core/inspect/kr_measure.json")!!.bufferedReader(Charsets.UTF_8).readText()
        val src = KoreaHygieneSource()
        val hits = ArrayList<String>()
        runBlocking {
            for ((area, arr) in Json.parseToJsonElement(text).jsonObject) {
                for ((i, e) in arr.jsonArray.withIndex()) {
                    val o = e.jsonObject
                    val name = o["name"]!!.jsonPrimitive.content
                    val addr = o["addr"]!!.jsonPrimitive.content
                    val native = o["native"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull
                    val r = src.lookup(name, addr, 37.5, 127.0) ?: native?.let { src.lookup(it, addr, 37.5, 127.0) }
                    val listed = if (r != null) InspectionMatcher.lastMatch?.name else null
                    println("KRM|$area|$i|$name|$listed")
                    if (listed != null) hits.add("$area|$name|$listed")
                }
            }
        }
        assertEquals(PINNED, hits)
    }

    /** Each pair read by a person: the same business at the same building (Yomenya Goemon is listed under "고에몬", The Pairing as "더 페어링", Gatten Sushi as "갓텐스시"). */
    private val PINNED: List<String> = listOf(
        "Seoul|국밥생각 강남역점|국밥생각",
        "Seoul|Yomenya Goemon|고에몬",
        "Seoul|Sam Sam Sam|쌤쌤쌤 롯데월드몰점",
        "Seoul|THE PAIRING|더 페어링",
        "Seoul|Marugame Udon|마루가메우동 잠실롯데월드몰점",
        "Seoul|Gatten Sushi|갓텐스시 롯데월드몰",
        "Seoul|Bills Jamsil|빌즈(bills)",
        "Seoul|The Place|더플레이스영등포타임스퀘어점",
        "Busan|Nampo Seolleongtang|남포설렁탕",
        "Busan|장군시오야끼 부산1호점|장군시오야끼(부산1호점)",
    )
}
