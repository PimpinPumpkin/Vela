package app.vela.core.inspect

import app.vela.core.safety.OkHttpSafetyHttp
import app.vela.core.safety.SafetyFetcher
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assume
import org.junit.Test

/**
 * sp-hyg-b2-1206 side-by-side reader: asks named sources (by exact id) about named places and prints each full record (status, kind, headline, every history entry) as one "H2|" JSON line, so two
 * sources that cover the same city can be compared on the same restaurants. Input is the test resource /inspect5/hyg2_in.json, a list of {src, name, addr, lat, lng}; skipped when it is absent,
 * so normal runs never touch the network.
 */
class InspectHyg2LiveTest {
    @Test fun run() {
        val text = InspectHyg2LiveTest::class.java.getResourceAsStream("/inspect5/hyg2_in.json")?.bufferedReader(Charsets.UTF_8)?.readText()
        Assume.assumeTrue(text != null)
        val input = Json.parseToJsonElement(text!!).jsonArray
        val sources = FoodInspections.all(SafetyFetcher(OkHttpSafetyHttp(maxBytes = 2L * 1024 * 1024)), OkInspectionHttp()).associateBy { it.id }
        runBlocking {
            for (e in input) {
                val o = e.jsonObject
                val src = sources[o["src"]!!.jsonPrimitive.content] ?: continue
                val name = o["name"]!!.jsonPrimitive.content
                val addr = o["addr"]!!.jsonPrimitive.content
                val lat = o["lat"]!!.jsonPrimitive.doubleOrNull!!
                val lng = o["lng"]!!.jsonPrimitive.doubleOrNull!!
                var err = ""
                var rec: InspectionRecord? = null
                val t0 = System.currentTimeMillis()
                InspectionMatcher.lastMatch = null
                try { rec = src.lookup(name, addr, lat, lng) } catch (ex: Exception) { err = ex.javaClass.simpleName + " " + (ex.message ?: "").take(60) }
                val ms = System.currentTimeMillis() - t0
                val line = buildJsonObject {
                    put("src", src.id); put("name", name); put("addr", addr); put("ms", ms); put("err", err)
                    put("matched", InspectionMatcher.lastMatch?.name ?: "")
                    if (rec != null) {
                        put("status", rec.status?.name ?: ""); put("kind", rec.kind); put("headline", rec.headline); put("date", rec.lastDate); put("via", rec.via ?: "")
                        put("history", buildJsonArray {
                            rec.history.forEach { h -> add(buildJsonObject { put("d", h.date); put("s", h.status?.name ?: ""); put("r", h.result); put("n", h.violations ?: -1) }) }
                        })
                    }
                }
                println("H2|$line")
                Thread.sleep(1100)
            }
        }
    }
}
