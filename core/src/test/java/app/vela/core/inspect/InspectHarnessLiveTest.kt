package app.vela.core.inspect

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.core.safety.OkHttpSafetyHttp
import app.vela.core.safety.SafetyFetcher
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assume
import org.junit.Test

/**
 * Hit-rate harness (sp-inspect5): runs the real sources and the real matcher against restaurants a job saved as the test resource
 * /inspect5/harness_in.json ({area: [{name, addr, lat, lng, native}]}). Skipped when the resource is absent, so normal runs never touch
 * the network. One line per (restaurant, source) on stdout, "H5|" and a JSON object: the matched premises or null, and the candidates the
 * matcher saw that resemble the place (same address, within 120 m, or a shared name word), for the classifier script to judge.
 */
class InspectHarnessLiveTest {
    private fun obj(p: Premises?) = if (p == null) JsonNull else buildJsonObject {
        put("name", p.name); put("addr", p.address ?: ""); put("lat", p.lat); put("lng", p.lng)
    }

    @Test fun run() {
        val text = InspectHarnessLiveTest::class.java.getResourceAsStream("/inspect5/harness_in.json")?.bufferedReader(Charsets.UTF_8)?.readText()
        Assume.assumeTrue(text != null)
        val input = Json.parseToJsonElement(text!!).jsonObject
        val only = System.getenv("H5_ONLY")?.split(',')?.filter { it.isNotBlank() }
        val http = OkInspectionHttp()
        val sources = FoodInspections.all(SafetyFetcher(OkHttpSafetyHttp(maxBytes = 2L * 1024 * 1024)), http)
        runBlocking {
            for ((area, arr) in input) {
                if (only != null && only.none { area.contains(it) }) continue
                for ((i, r) in arr.jsonArray.withIndex()) {
                    val o = r.jsonObject
                    val name = o["name"]!!.jsonPrimitive.content
                    val addr = o["addr"]?.jsonPrimitive?.contentOrNull
                    val lat = o["lat"]!!.jsonPrimitive.doubleOrNull!!
                    val lng = o["lng"]!!.jsonPrimitive.doubleOrNull!!
                    val nat = (o["native"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
                    val at = LatLng(lat, lng)
                    val areaId = area.substringBefore(' ')
                    for (src in sources.filter { it.id.startsWith(areaId) && it.covers(lat, lng, null) }) {
                        var seen: List<Premises> = emptyList()
                        var picked: Premises? = null
                        InspectionMatcher.trace = { _, _, _, c, f -> seen = c; picked = f }
                        InspectionMatcher.lastMatch = null
                        var rec: InspectionRecord? = null
                        var err: String? = null
                        var usedNative = false
                        try {
                            rec = src.lookup(name, addr, lat, lng)
                            if (rec == null && nat != null && !nat.equals(name, true)) {
                                seen = emptyList(); picked = null
                                rec = src.lookup(nat, addr, lat, lng); usedNative = rec != null
                            }
                        } catch (e: Exception) {
                            err = e.javaClass.simpleName + " " + (e.message ?: "").take(60)
                        }
                        InspectionMatcher.trace = null
                        val near = seen.filter { c ->
                            InspectionMatcher.sameAddress(addr, c.address) || (!c.lat.isNaN() && at.distanceTo(LatLng(c.lat, c.lng)) <= 120) ||
                                InspectionMatcher.nameSimilarity(name, c.name) >= 0.34 || (nat != null && InspectionMatcher.nameSimilarity(nat, c.name) >= 0.34)
                        }.take(6)
                        val line = buildJsonObject {
                            put("area", area); put("i", i); put("src", src.id); put("name", name); put("addr", addr ?: ""); put("lat", lat); put("lng", lng)
                            put("native", nat ?: "")
                            put("hit", if (rec == null) JsonNull else buildJsonObject {
                                put("authority", rec.authority); put("headline", rec.headline); put("kind", rec.kind); put("date", rec.lastDate)
                                put("status", rec.status?.name); put("native", usedNative)
                            })
                            put("matched", obj(picked))
                            put("lm", InspectionMatcher.lastMatch.let { m -> if (m == null) JsonNull else buildJsonObject { put("name", m.name); put("addr", m.address ?: ""); put("score", m.score) } })
                            put("seen", seen.size)
                            put("near", buildJsonArray { near.forEach { add(obj(it)) } })
                            put("err", err ?: "")
                        }
                        println("H5|$line")
                        Thread.sleep(1100)
                    }
                }
            }
        }
    }
}
