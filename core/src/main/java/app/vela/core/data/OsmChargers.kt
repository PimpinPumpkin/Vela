package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.source.ChargerNow
import app.vela.core.source.ChargerPlugs
import app.vela.core.source.PlaceMatcher
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import okhttp3.OkHttpClient

/**
 * Connector types, power and plug counts for an EV charging station from OpenStreetMap via one
 * Overpass query ([OverpassEndpoints], so its mirror failover, refusal cooldown and remote off
 * switch apply). Used worldwide as a fallback when ChargePoint has no live plug status for a
 * station (SPEC 5.20). A point's reply is kept while the app runs and cleared with history.
 */
object OsmChargers {
    private const val SEARCH_RADIUS_M = 75
    private const val NEAR_FALLBACK_M = 45.0
    private const val MAX_CACHE = 64
    private const val MAX_KW = 2000.0

    private val json = Json { ignoreUnknownKeys = true }
    private val cache = object : LinkedHashMap<String, List<Station>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Station>>?): Boolean = size > MAX_CACHE
    }

    @Serializable
    private data class OvPoint(val lat: Double? = null, val lon: Double? = null)

    @Serializable
    private data class OvElement(
        val lat: Double? = null,
        val lon: Double? = null,
        val center: OvPoint? = null,
        val tags: Map<String, String> = emptyMap(),
    )

    @Serializable
    private data class OvResp(val elements: List<OvElement> = emptyList(), val remark: String? = null)

    internal data class Station(
        val location: LatLng,
        val name: String?,
        val brand: String?,
        val operator: String?,
        val street: String?,
        val plugs: List<ChargerPlugs>,
    )

    private val RESTRICTED_ACCESS = setOf("private", "no")
    /** A number with a power unit, or a number alone: "32 A" and "400 V" are not power. */
    private val POWER_PART = Regex("""(\d+(?:[.,]\d+)?)\s*(kwh?|kva|w)\b|^\s*(\d+(?:[.,]\d+)?)\s*$""", RegexOption.IGNORE_CASE)

    private val SOCKET_LABELS = mapOf(
        "type1_combo" to "CCS1",
        "type2_combo" to "CCS2",
        "ccs" to "CCS",
        "nacs" to "NACS",
        "tesla_supercharger" to "Tesla",
        "tesla_standard" to "Tesla",
        "tesla_destination" to "Tesla",
        "chademo" to "CHAdeMO",
        "type2" to "Type 2",
        "type2_cable" to "Type 2",
        "type2_cableless" to "Type 2",
        "type1" to "J1772",
        "gb_dc" to "GB/T DC",
        "gb_ac" to "GB/T AC",
        "schuko" to "Schuko",
        "cee_blue" to "CEE",
        "cee_red_16a" to "CEE",
        "cee_red_32a" to "CEE",
        "nema_14_50" to "NEMA",
        "nema_5_15" to "NEMA",
        "nema_5_20" to "NEMA",
    )

    /** Grid cell of about 55 m so reopening the same station asks once. */
    fun cacheKey(at: LatLng): String = "${Math.round(at.lat * 2000.0)},${Math.round(at.lng * 2000.0)}"

    /** Clears all cached Overpass replies (called on "Clear history"). */
    fun clear() = synchronized(cache) { cache.clear() }

    /** Overpass query for public charging stations within [SEARCH_RADIUS_M] of [at]. */
    internal fun query(at: LatLng): String =
        "[out:json][timeout:10];nwr[\"amenity\"=\"charging_station\"][\"access\"!~\"^(private|no)$\"]" +
            "(around:$SEARCH_RADIUS_M,${at.lat},${at.lng});out center tags 20;"

    /**
     * Fetches OpenStreetMap plug details for [place], or null when no mirror answered or no nearby
     * station lists connector tags. Blocking: call off the main thread.
     */
    @OptIn(ExperimentalSerializationApi::class)
    fun fetch(http: OkHttpClient, place: Place): ChargerNow? {
        val key = cacheKey(place.location)
        val cached = synchronized(cache) { cache[key] }
        val stations = cached ?: run {
            val elements = OverpassEndpoints.run(http, query(place.location)) { body ->
                // An empty list with a remark is a query that ran out of time, not a spot without a station: the next mirror is asked.
                json.decodeFromStream<OvResp>(body.byteStream()).also { check(it.remark == null || it.elements.isNotEmpty()) }.elements
            } ?: return null
            val parsed = elements.mapNotNull { el ->
                val lat = el.lat ?: el.center?.lat ?: return@mapNotNull null
                val lng = el.lon ?: el.center?.lon ?: return@mapNotNull null
                parseStation(LatLng(lat, lng), el.tags)
            }
            synchronized(cache) { cache[key] = parsed }
            parsed
        }
        return match(stations, place)
    }

    /**
     * A station cars may use, with or without plug tags: one without them still takes part in the match, so a
     * neighbor's plugs are not shown as its own.
     */
    internal fun parseStation(location: LatLng, tags: Map<String, String>): Station? {
        if (!forCars(tags)) return null
        val plugs = parseSockets(tags)
        val house = tags["addr:housenumber"]?.trim()?.ifEmpty { null }
        val streetName = tags["addr:street"]?.trim()?.ifEmpty { null }
        val street = listOfNotNull(house, streetName).joinToString(" ").ifEmpty { null }
        return Station(
            location = location,
            name = tags["name"]?.trim()?.ifEmpty { null },
            brand = tags["brand"]?.trim()?.ifEmpty { null },
            operator = tags["operator"]?.trim()?.ifEmpty { null },
            street = street,
            plugs = plugs,
        )
    }

    private fun forCars(tags: Map<String, String>): Boolean {
        fun tag(k: String) = tags[k]?.trim()?.lowercase()?.ifEmpty { null }
        return tag("access") !in RESTRICTED_ACCESS && !(tag("motorcar") == "no" && tag("bicycle") in setOf("yes", "designated"))
    }

    /** Parses `socket:*` and `socket:*:output` tags from an OSM `amenity=charging_station`. */
    internal fun parseSockets(tags: Map<String, String>): List<ChargerPlugs> {
        if (!forCars(tags)) return emptyList()

        val raw = ArrayList<Triple<String, Double, Int>>()
        val fallbackKw = parsePowerKw(tags["output"] ?: tags["capacity:output"])
        for ((k, v) in tags) {
            if (!k.startsWith("socket:")) continue
            if (k.indexOf(':', startIndex = 7) >= 0) continue
            val label = SOCKET_LABELS[k.substring(7).lowercase()] ?: continue
            val value = v.trim().lowercase()
            val count = when {
                value == "no" || value == "0" -> continue
                value == "yes" -> 0
                else -> value.toIntOrNull()?.takeIf { it > 0 } ?: continue
            }
            val kw = parsePowerKw(tags["$k:output"]).takeIf { it > 0.0 } ?: fallbackKw
            raw.add(Triple(label, kw, count))
        }
        if (raw.isEmpty()) return emptyList()

        // When one connector type is tagged only as "yes", station capacity gives its plug count.
        val capacity = tags["capacity"]?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 0
        val resolved = if (raw.size == 1 && raw[0].third == 0 && capacity > 0) {
            listOf(Triple(raw[0].first, raw[0].second, capacity))
        } else {
            raw
        }
        return mergePlugs(resolved.map { ChargerPlugs(it.first, it.second, free = 0, known = it.third) })
    }

    /** Parses an OSM power string like `"250"`, `"150 kW"`, `"50 kW; 150 kW"` or `"11000 W"` into kW. */
    internal fun parsePowerKw(raw: String?): Double {
        if (raw.isNullOrBlank()) return 0.0
        var best = 0.0
        for (part in raw.split(';', '/')) {
            val m = POWER_PART.find(part) ?: continue
            val num = m.groupValues[1].ifEmpty { m.groupValues[3] }.replace(',', '.').toDoubleOrNull() ?: continue
            val unit = m.groupValues[2].lowercase()
            val kw = if (unit == "w") num / 1000.0 else num
            if (kw > 0.0 && kw <= MAX_KW && kw > best) best = kw
        }
        return best
    }

    internal fun match(stations: List<Station>, place: Place): ChargerNow? {
        val near = stations
            .map { it to it.location.distanceTo(place.location) }
            .filter { it.second <= SEARCH_RADIUS_M }
            .sortedBy { it.second }
        if (near.isEmpty()) return null

        val normPlace = PlaceMatcher.normalizeName(place.name)
        val matched = near.firstOrNull { (s, _) ->
            PlaceMatcher.sameStreet(place.address, s.street) ||
                listOf(s.brand, s.operator, s.name).any { candidate ->
                    candidate != null && PlaceMatcher.normalizeName(candidate).let { n ->
                        n.length > 3 && (n in normPlace || (normPlace.length > 3 && normPlace in n))
                    }
                }
        }?.first

        val chosen = if (matched != null) {
            val keyOrg = (matched.brand ?: matched.operator ?: matched.name)?.let(PlaceMatcher::normalizeName)?.takeIf { it.length > 3 }
            near.map { it.first }.filter { s ->
                s === matched ||
                    (matched.street != null && s.street != null && PlaceMatcher.sameStreet(matched.street, s.street)) ||
                    (keyOrg != null && listOf(s.brand, s.operator, s.name).any { it != null && PlaceMatcher.normalizeName(it) == keyOrg })
            }
        } else {
            listOfNotNull(near.firstOrNull { it.second <= NEAR_FALLBACK_M }?.first)
        }
        val plugs = mergePlugs(chosen.flatMap { it.plugs })
        if (plugs.isEmpty()) return null
        return ChargerNow(label = "OpenStreetMap", plugs = plugs, atMs = 0L, live = false)
    }

    private fun mergePlugs(plugs: List<ChargerPlugs>): List<ChargerPlugs> =
        plugs.groupBy { it.plug to it.kw }
            .map { (key, list) -> ChargerPlugs(key.first, key.second, free = 0, known = list.sumOf { it.known }) }
            .sortedWith(compareByDescending<ChargerPlugs> { it.kw }.thenBy { it.plug })
}
