package app.vela.core.data.transit

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * The GTFS-Realtime service alert feeds that need no key, from the resource `alert_feeds.json`: the Mobility Database's
 * alert feeds and Transitous' feed list, each with the box its schedule covers and the schedule its ids belong to.
 * `scripts/check-alert-feeds.py` asks every one and drops the dead ones.
 */
object AlertFeeds {
    data class Feed(
        val id: String,
        val provider: String,
        val country: String,
        val url: String,
        /** The schedule the alerts' route and stop ids belong to; empty when none is known. */
        val scheduleUrl: String,
        val south: Double, val west: Double, val north: Double, val east: Double,
        /** When true, [url] is a Mobility Database catalog JSON whose `urls.direct_download` gives the feed URL at runtime. */
        val catalog: Boolean = false,
    ) {
        fun contains(lat: Double, lng: Double) = lat in south..north && lng in west..east
        fun meets(s: Double, w: Double, n: Double, e: Double) = s <= north && n >= south && w <= east && e >= west
    }

    private const val RESOURCE = "/app/vela/core/data/transit/alert_feeds.json"

    /** The shipped feeds, read once; empty when the resource cannot be read. */
    val shipped: List<Feed> by lazy {
        runCatching { AlertFeeds::class.java.getResourceAsStream(RESOURCE)!!.use { parse(it.readBytes().toString(Charsets.UTF_8)) } }.getOrDefault(emptyList())
    }

    /** `[{"id","p"(rovider),"c"(ountry),"u"(rl),"s"(chedule),"b":[south,west,north,east]},...]`; a row that is not that shape is skipped. */
    fun parse(json: String): List<Feed> {
        val rows = runCatching { Json.parseToJsonElement(json) as? JsonArray }.getOrNull() ?: return emptyList()
        return rows.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val b = (o["b"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.takeIf(Double::isFinite) }.orEmpty()
            if (b.size != 4 || b[2] < b[0] || b[3] < b[1] || !s("u").startsWith("https://")) return@mapNotNull null
            val cat = (o["cat"] as? JsonPrimitive)?.contentOrNull == "true"
            Feed(s("id"), s("p"), s("c"), s("u"), s("s").takeIf { it.startsWith("https://") }.orEmpty(), b[0], b[1], b[2], b[3], cat)
        }
    }

    /** Extracts a public HTTPS feed URL from a Mobility Database catalog JSON entry (`authentication_type` 0 or omitted). */
    fun parseCatalogUrl(json: String): String? {
        val root = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return null
        val urls = root["urls"] as? JsonObject ?: return null
        val auth = (urls["authentication_type"] as? JsonPrimitive)?.intOrNull
        if (auth != null && auth != 0) return null
        return (urls["direct_download"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.startsWith("https://") }
    }

    /** The feeds whose box holds the point, the smallest first (a city's before a whole country's), with the remote settings'
     *  addresses ([moved], by feed id, SPEC 11) put in; an empty address leaves the feed out. */
    fun at(lat: Double, lng: Double, feeds: List<Feed> = shipped, moved: Map<String, String> = emptyMap()): List<Feed> =
        smallestFirst(feeds.filter { it.contains(lat, lng) }, moved)

    /** The same for the feeds whose box meets a map view. */
    fun meeting(south: Double, west: Double, north: Double, east: Double, feeds: List<Feed> = shipped, moved: Map<String, String> = emptyMap()): List<Feed> =
        smallestFirst(feeds.filter { it.meets(south, west, north, east) }, moved)

    private fun smallestFirst(feeds: List<Feed>, moved: Map<String, String>) = feeds.sortedBy { (it.north - it.south) * (it.east - it.west) }
        .mapNotNull { f -> moved[f.id]?.let { if (it.isEmpty()) null else f.copy(url = it, catalog = false) } ?: f.takeIf { f.id !in moved } }
}
