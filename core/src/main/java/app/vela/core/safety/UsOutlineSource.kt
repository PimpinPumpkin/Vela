package app.vela.core.safety

import app.vela.core.VelaConfig
import app.vela.core.data.NominatimGate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The boundary of the US city or county a close view's figure is for, from OpenStreetMap through Nominatim: the figure is tinted
 * over the city itself instead of a circle around its center. Asked once per place while the app runs (a miss is kept too), and
 * never for a state, whose figure stands for the view center only.
 */
class UsOutlineSource(private val fetcher: SafetyFetcher) {
    private val kept = HashMap<String, List<DoubleArray>>()

    /** The rings of [l]'s boundary as flat lat/lng pairs, largest first; empty when there is none or the request failed. */
    suspend fun rings(l: UsLocal): List<DoubleArray> {
        if (l.scope == UsScope.STATE) return emptyList()
        val key = "${l.scope.word}|${l.name}|${fmt(l.item.lat)}|${fmt(l.item.lng)}"
        synchronized(kept) { kept[key] }?.let { return it }
        val body = NominatimGate.SHARED.pass { fetcher.get(url(l), mapOf("User-Agent" to VelaConfig.VELA_UA)) } ?: return emptyList()
        return parse(body).also { synchronized(kept) { kept[key] = it } }
    }

    internal fun url(l: UsLocal): String {
        val d = if (l.scope == UsScope.COUNTY) 1.0 else 0.4
        val name = if (l.scope == UsScope.COUNTY && !l.name.contains("county", ignoreCase = true)) l.name + " County" else l.name
        return "https://nominatim.openstreetmap.org/search?format=json&limit=1&polygon_geojson=1&polygon_threshold=0.001&countrycodes=us" +
            "&bounded=1&viewbox=${fmt(l.item.lng - d)},${fmt(l.item.lat + d)},${fmt(l.item.lng + d)},${fmt(l.item.lat - d)}" +
            (if (l.scope == UsScope.CITY) "&featureType=city" else "") + "&q=${enc(name)}"
    }

    internal fun parse(body: String): List<DoubleArray> {
        val hit = parseObject("{\"r\":$body}")?.get("r") as? JsonArray ?: return emptyList()
        val geo = (hit.firstOrNull() as? JsonObject)?.get("geojson") as? JsonObject ?: return emptyList()
        val polygons: List<JsonElement> = when (geo.s("type")) {
            "Polygon" -> listOf(geo["coordinates"] ?: return emptyList())
            "MultiPolygon" -> (geo["coordinates"] as? JsonArray).orEmpty()
            else -> return emptyList()
        }
        return polygons.mapNotNull { p ->
            val outer = (p as? JsonArray)?.firstOrNull() as? JsonArray ?: return@mapNotNull null
            val flat = outer.flatMap { c -> (c as? JsonArray)?.let { listOf(it.getOrNull(1).num(), it.getOrNull(0).num()) }.orEmpty() }
            if (flat.size < 6 || flat.any { it == null }) null else flat.filterNotNull().toDoubleArray()
        }.sortedByDescending { it.size }
    }

    private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.dbl()
    private fun fmt(v: Double) = "%.4f".format(java.util.Locale.ROOT, v)
}
