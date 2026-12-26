package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** A country's reference rates from the same source and definitions as its cities, so a city ratio never mixes two sources. */
class CityPeer(val iso2: String, val name: String, val ratesPer100k: Map<SafetyCategory, Double>)

/** The bundled city table: rows plus per-country peers. */
class CityTable(val cities: List<WorldCity>, val peers: Map<String, CityPeer>)

/**
 * The compact bundled city/borough table (`cw_cities.json`, built by the generator in the job folder from open
 * police and statistics feeds). Counts are stored per category key with the population they were taken over, so the
 * rate per 100,000 is computed here; a category a source does not publish is simply absent ("Not tracked here").
 */
object SafetyCities {
    private const val RESOURCE = "/app/vela/core/safety/cw_cities.json"

    /** Rate per 100,000 people; 0 when the population is unknown. */
    fun ratePer100k(count: Int, population: Long): Double = if (population > 0) count * 100_000.0 / population else 0.0

    val bundled: CityTable by lazy {
        val body = try {
            SafetyCities::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        } catch (e: Exception) { "" }
        parse(body)
    }

    private fun counts(o: JsonObject?): Map<SafetyCategory, Int> {
        val out = LinkedHashMap<SafetyCategory, Int>()
        for (c in SafetyCategory.entries) o?.get(c.key).dbl()?.toInt()?.takeIf { it >= 0 }?.let { out[c] = it }
        return out
    }

    private fun rates(counts: Map<SafetyCategory, Int>, pop: Long): Map<SafetyCategory, Double> =
        counts.mapValues { ratePer100k(it.value, pop) }

    fun parse(body: String): CityTable {
        val root = try { SAFETY_JSON.parseToJsonElement(body) as? JsonObject } catch (e: Exception) { null } ?: return CityTable(emptyList(), emptyMap())
        val sources = root["sources"] as? JsonObject
        val peers = LinkedHashMap<String, CityPeer>()
        (root["peers"] as? JsonObject)?.forEach { (iso, v) ->
            val o = v as? JsonObject ?: return@forEach
            val pop = o["p"].dbl()?.toLong() ?: return@forEach
            val r = rates(counts(o["ct"] as? JsonObject), pop)
            if (r.isNotEmpty()) peers[iso] = CityPeer(iso, o.s("n") ?: iso, r)
        }
        val cities = ArrayList<WorldCity>()
        for (e in (root["cities"] as? JsonArray) ?: JsonArray(emptyList())) {
            val o = e as? JsonObject ?: continue
            val name = o.s("n") ?: continue
            val pop = o["p"].dbl()?.toLong() ?: continue
            val ct = counts(o["ct"] as? JsonObject)
            if (pop <= 0 || ct.isEmpty()) continue
            val src = sources?.get(o.s("s") ?: "") as? JsonObject
            val ring = (o["g"] as? JsonArray)?.mapNotNull { it.dbl() }?.takeIf { it.size >= 6 && it.size % 2 == 0 }?.toDoubleArray()
            cities += WorldCity(
                name, (o.s("c") ?: continue).uppercase(), o["la"].dbl() ?: continue, o["lo"].dbl() ?: continue, o["r"].dbl() ?: 5.0,
                o["y"].dbl()?.toInt(), rates(ct, pop), ct, pop, borough = o.s("k") == "b",
                sourceName = src?.s("n") ?: "", sourceUrl = o.s("u") ?: src?.s("u") ?: "", ring = ring,
                homicides = o["hom"].dbl()?.toInt(),
            )
        }
        return CityTable(cities, peers)
    }

    /**
     * The row holding [p]: a borough whose outline (or circle) holds it first, else the city whose circle holds it with the
     * smallest distance relative to its radius. A point in no circle (between two cities, in the country) is null.
     */
    fun match(cities: List<WorldCity>, p: LatLng): WorldCity? {
        var best: WorldCity? = null
        var bestScore = Double.MAX_VALUE
        for (pass in 0..1) {
            for (c in cities) {
                if (c.borough != (pass == 0)) continue
                val d = SafetyScorer.distanceM(p.lat, p.lng, c.lat, c.lng)
                val inside = if (c.ring != null) inRing(c.ring, p.lat, p.lng) else d <= c.radiusKm * 1000.0
                if (!inside) continue
                val score = if (c.ring != null) d else d / (c.radiusKm * 1000.0)
                if (score < bestScore) { best = c; bestScore = score }
            }
            if (best != null) return best
        }
        return null
    }

    /** Ray-casting point-in-polygon over a flat (lat, lng, lat, lng, ...) ring. */
    fun inRing(ring: DoubleArray, lat: Double, lng: Double): Boolean {
        var inside = false
        val n = ring.size / 2
        var j = n - 1
        for (i in 0 until n) {
            val yi = ring[2 * i]; val xi = ring[2 * i + 1]; val yj = ring[2 * j]; val xj = ring[2 * j + 1]
            if ((yi > lat) != (yj > lat) && lng < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }
}
