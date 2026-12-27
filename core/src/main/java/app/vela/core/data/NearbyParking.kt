package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import okhttp3.OkHttpClient
import kotlin.math.max
import kotlin.math.roundToInt

/** What kind of car park the map says it is. [OTHER] when it does not say. */
enum class ParkingKind { GARAGE, UNDERGROUND, ROOFTOP, LOT, OTHER }

/** One public car park. [name] is null when the map has none, and the list then names its [kind].
 *  [fee] is null when the map does not say whether it costs money. */
data class ParkingLot(
    val name: String?,
    val location: LatLng,
    val distanceMeters: Double,
    val walkMinutes: Int,
    val kind: ParkingKind = ParkingKind.OTHER,
    val capacity: Int? = null,
    val fee: Boolean? = null,
)

/**
 * Public garages and lots around a point, from OpenStreetMap by one Overpass query
 * ([OverpassEndpoints], so its mirrors, its minute of quiet and its off switch apply). Asked only
 * when the person opens the "Parking nearby" list. A point's answer is kept while the app runs.
 */
object NearbyParking {
    /** How far around the point the query looks. */
    private const val SEARCH_RADIUS_M = 550

    /** What must stand this close for the list to show anything ([rank]). */
    private const val NEAR_M = 450.0

    /** Rows in the list. */
    const val MOST_LOTS = 8

    /** The straight line times this is about the walk, at [WALK_M_PER_MIN]. */
    private const val WALK_FACTOR = 1.25
    private const val WALK_M_PER_MIN = 80.0

    private const val MAX_CACHE = 64
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = object : LinkedHashMap<String, List<ParkingLot>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ParkingLot>>?): Boolean = size > MAX_CACHE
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
    private data class OvResp(val elements: List<OvElement> = emptyList())

    /** The point on a grid of about 55 m: two openings of the list on one spot ask once. */
    fun cacheKey(at: LatLng): String = "${Math.round(at.lat * 2000.0)},${Math.round(at.lng * 2000.0)}"

    /** The kept answer for [at], or null when it was not asked yet. */
    fun peek(at: LatLng): List<ParkingLot>? = synchronized(cache) { cache[cacheKey(at)] }

    /** The car parks around [at], best first, at most [MOST_LOTS]. Null when no server answered,
     *  and that is not kept. Blocking: call it off the main thread. */
    @OptIn(ExperimentalSerializationApi::class)
    fun fetch(http: OkHttpClient, at: LatLng): List<ParkingLot>? {
        peek(at)?.let { return it }
        val elements = OverpassEndpoints.run(http, query(at)) { body ->
            json.decodeFromStream<OvResp>(body.byteStream()).elements
        } ?: return null
        val lots = rank(
            elements.mapNotNull { el ->
                val lat = el.lat ?: el.center?.lat ?: return@mapNotNull null
                val lng = el.lon ?: el.center?.lon ?: return@mapNotNull null
                parseLot(LatLng(lat, lng), el.tags, at)
            },
        )
        synchronized(cache) { cache[cacheKey(at)] = lots }
        return lots
    }

    private val RESTRICTED_ACCESS = setOf(
        "private", "no", "permit", "customers", "customer", "employees", "employee",
        "staff", "residents", "resident", "delivery", "disabled", "agricultural", "forestry",
    )
    private val STREET_KINDS = setOf("street_side", "lane", "layby", "half_on_kerb", "on_kerb", "shoulder")

    /** Parking along a street and closed car parks are left out by the server already, so a dense
     *  downtown does not use up the reply with them. */
    internal fun query(at: LatLng): String =
        "[out:json][timeout:10];nwr[\"amenity\"=\"parking\"]" +
            "[\"access\"!~\"^(${RESTRICTED_ACCESS.joinToString("|")})$\"]" +
            "[\"parking\"!~\"^(${STREET_KINDS.joinToString("|")})$\"]" +
            "(around:$SEARCH_RADIUS_M,${at.lat},${at.lng});out center 200;"

    /** A name that says the car park is not for everybody, or that it is for riders of a train. */
    private val NOT_PUBLIC_NAME = Regex(
        """\b(customers?|staff|employees?|residents?|permit|private|park\s*(?:&|and)\s*ride)\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * One `amenity=parking` element as a car park to walk from to [dest], or null when it is not
     * one: closed to the public, along a street, a park and ride, or a surface lot that has
     * neither a name nor a fee. The last are the lots of shops, which a map draws by the hundred.
     */
    internal fun parseLot(pos: LatLng, tags: Map<String, String>, dest: LatLng): ParkingLot? {
        fun tag(key: String) = tags[key]?.trim()?.lowercase()?.ifEmpty { null }
        if (tag("access") in RESTRICTED_ACCESS) return null
        if ((tag("park_ride") ?: "no") !in setOf("no", "false")) return null
        val shape = tag("parking")
        if (shape in STREET_KINDS) return null
        val kind = when (shape) {
            "multi-storey", "multi_storey" -> ParkingKind.GARAGE
            "underground" -> ParkingKind.UNDERGROUND
            "rooftop" -> ParkingKind.ROOFTOP
            "surface" -> ParkingKind.LOT
            else -> ParkingKind.OTHER
        }
        val name = (tags["name"]?.trim()?.ifEmpty { null } ?: tags["operator"]?.trim()?.ifEmpty { null })
        if (name != null && NOT_PUBLIC_NAME.containsMatchIn(name)) return null
        val fee = when (tag("fee")) {
            "yes", "true", "interval" -> true
            "no", "false" -> false
            else -> null
        }
        if (name == null && !kind.building && fee != true) return null
        val meters = pos.distanceTo(dest)
        return ParkingLot(name, pos, meters, walkMinutes(meters), kind, tags["capacity"]?.trim()?.toIntOrNull()?.takeIf { it > 0 }, fee)
    }

    private val ParkingKind.building get() = this == ParkingKind.GARAGE || this == ParkingKind.UNDERGROUND || this == ParkingKind.ROOFTOP

    /** The walk in whole minutes, one at least. */
    internal fun walkMinutes(straightMeters: Double): Int = max(1, (straightMeters * WALK_FACTOR / WALK_M_PER_MIN).roundToInt())

    /**
     * [raw] without the same car park twice, best first. Empty unless the area has parking meant
     * for visitors: a garage, a paid lot or two lots with a name within [NEAR_M]. One free lot
     * with a name is a shop's.
     */
    internal fun rank(raw: List<ParkingLot>): List<ParkingLot> {
        val out = ArrayList<ParkingLot>(raw.size)
        for (lot in raw.sortedWith(compareBy({ score(it) }, { it.distanceMeters }))) {
            val twice = out.any { other ->
                val m = other.location.distanceTo(lot.location)
                m < 35.0 || (lot.name == null && m < 55.0) || (lot.name != null && lot.name.equals(other.name, ignoreCase = true) && m < 120.0)
            }
            if (!twice) out.add(lot)
        }
        val near = out.filter { it.distanceMeters <= NEAR_M }
        val forVisitors = near.any { it.kind.building || it.fee == true } || near.count { it.name != null } >= 2
        return if (forVisitors) out.take(MOST_LOTS) else emptyList()
    }

    /** Meters, less a head start for a name, for a building and for many spaces. */
    private fun score(lot: ParkingLot): Double =
        lot.distanceMeters - (if (lot.name != null) 90 else 0) - (if (lot.kind.building) 65 else 0) - (if ((lot.capacity ?: 0) >= 80) 50 else 0)
}
