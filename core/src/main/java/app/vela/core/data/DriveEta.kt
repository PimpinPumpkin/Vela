package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * The drive time on a place's page (SPEC 3.7, Place sheet): what the open router answered, kept per place and per 200 m cell of where you
 * are, so opening the page again or walking a block costs no request.
 */
object DriveEta {
    /** The origin is rounded to a cell this wide. */
    const val CELL_M = 200.0

    /** The router's answer "no road joins the two points", kept like a time. */
    const val NO_ROAD = -1.0

    /** Farther than this in a straight line there is an ocean between nearly every pair: nothing is asked. */
    const val MAX_DRIVE_M = 4_000_000.0

    /** No drive is faster than this over the straight line, km/h: such an answer is no road between the two points. */
    const val MAX_STRAIGHT_KMH = 140.0

    /** From a day on no time is shown. */
    const val DAY_S = 86_400.0

    /** Nearer than this nobody drives. */
    const val MIN_M = 150.0

    /** Farther than this in a straight line no walk is asked for. */
    const val MAX_WALK_M = 30_000.0

    private const val CACHE_SIZE = 32
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = object : LinkedHashMap<String, Double>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Double>?) = size > CACHE_SIZE
    }

    /** The key an answer is kept under: [placeId], the [origin]'s cell, and whether it is a walk. */
    fun key(placeId: String, origin: LatLng, onFoot: Boolean = false): String {
        val latStep = CELL_M / 111_320.0
        val lngStep = latStep / cos(Math.toRadians(origin.lat)).coerceAtLeast(0.01)
        return placeId + "|" + floor(origin.lat / latStep).toLong() + "|" + floor(origin.lng / lngStep).toLong() + if (onFoot) "|walk" else ""
    }

    /** The answer kept for [key], [NO_ROAD] included. */
    fun kept(key: String): Double? = synchronized(cache) { cache[key] }

    fun keep(key: String, seconds: Double) { synchronized(cache) { cache[key] = seconds } }

    /** Whether a drive from [origin] to [dest], or a walk with [onFoot], is worth asking for. */
    fun worthAsking(origin: LatLng, dest: LatLng, onFoot: Boolean = false): Boolean =
        origin.distanceTo(dest) in MIN_M..(if (onFoot) MAX_WALK_M else MAX_DRIVE_M)

    /** [seconds] when it can be a road between the two points, else [NO_ROAD]. A ferry's slower time passes. */
    fun accepted(origin: LatLng, dest: LatLng, seconds: Double): Double =
        if (seconds <= 0.0 || origin.distanceTo(dest) / seconds * 3.6 > MAX_STRAIGHT_KMH) NO_ROAD else seconds

    /** The whole minutes to show, null when there is no time to show. */
    fun minutes(seconds: Double?): Int? =
        if (seconds == null || seconds <= 0.0 || seconds >= DAY_S) null else (seconds / 60.0).roundToInt().coerceAtLeast(1)

    /** The time in an OSRM reply, [NO_ROAD] when it says that no road joins the points, null when it says neither. */
    fun parse(httpCode: Int, body: String): Double? = try {
        val o = json.parseToJsonElement(body).jsonObject
        when {
            httpCode == 200 -> o["routes"]?.jsonArray?.firstOrNull()?.jsonObject?.get("duration")?.jsonPrimitive?.doubleOrNull?.takeIf { it > 0.0 }
            httpCode == 400 && o["code"]?.jsonPrimitive?.contentOrNull == "NoRoute" -> NO_ROAD
            else -> null
        }
    } catch (e: Exception) {
        null
    }
}
