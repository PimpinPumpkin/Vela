package app.vela.core.safety

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** Counts what stands around a place, the exposure proxy for "how many people and how much activity the offences came from". */
fun interface ExposureSource {
    suspend fun at(lat: Double, lng: Double, radiusM: Int): Exposure?
}

/**
 * Overpass `out count` over three sets inside the radius: amenity and shop nodes, building ways, transit stop nodes.
 * One request to the first mirror that answers, at most [maxAttempts] mirrors; null when none does (the scorer then
 * uses the city's typical circle and says the exposure adjustment was not applied). Overpass often times out, so a
 * short timeout lives in the [fetcher] the caller passes.
 */
class OverpassExposure(
    private val fetcher: SafetyFetcher,
    private val mirrors: List<String> = MIRRORS,
    private val maxAttempts: Int = 2,
) : ExposureSource {
    fun query(lat: Double, lng: Double, r: Int): String {
        val a = "around:$r,${"%.5f".format(java.util.Locale.ROOT, lat)},${"%.5f".format(java.util.Locale.ROOT, lng)}"
        return "[out:json][timeout:12];(node($a)[amenity];node($a)[shop];);out count;" +
            "way($a)[building];out count;" +
            "(node($a)[highway=bus_stop];node($a)[railway~\"station|tram_stop|subway_entrance\"];node($a)[public_transport=stop_position];);out count;"
    }

    override suspend fun at(lat: Double, lng: Double, radiusM: Int): Exposure? {
        val q = enc(query(lat, lng, radiusM))
        for (mirror in mirrors.take(maxAttempts)) {
            val body = fetcher.get("$mirror?data=$q") ?: continue
            parse(body)?.let { return it }
        }
        return null
    }

    fun parse(body: String): Exposure? {
        val els = parseObject(body)?.get("elements") as? JsonArray ?: return null
        val totals = els.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            if (o.s("type") != "count") return@mapNotNull null
            ((o["tags"] as? JsonObject)?.s("total"))?.toIntOrNull()
        }
        if (totals.size < 3) return null
        return Exposure(pois = totals[0], buildings = totals[1], stops = totals[2])
    }

    companion object {
        val MIRRORS = listOf(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter",
            "https://overpass.private.coffee/api/interpreter",
        )
    }
}
