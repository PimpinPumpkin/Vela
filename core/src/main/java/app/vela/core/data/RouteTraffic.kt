package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.distanceTo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min

/** One traffic-aware trip answer: live seconds, the source's road meters when it says them, and who answered. */
data class TrafficTrip(val liveSeconds: Double, val distanceMeters: Double?, val source: EtaSource)

fun interface TripFetch { suspend fun fetch(origin: LatLng, dest: LatLng): TrafficTrip? }

/**
 * Live traffic for the drive route list without Google ("Use Vela without Google"): one trip request per list open,
 * turned into a ratio against our own free-flow seconds and laid over every alternative, so the rows show live traffic
 * times and colors (`trafficRatio` drives the color and the traffic word). Pure logic; the network sits behind [TripFetch].
 */
object RouteTraffic {
    /** The scale never goes past this (a stale or odd reply must not triple the list). */
    const val MAX_RATIO = 3.0
    /** An answer is kept this long per origin/destination bucket. */
    const val TTL_MS = 5 * 60_000L
    /** A failed lookup is kept briefly so a redraw does not ask again, but a blip does not hide traffic for five minutes. */
    const val FAIL_TTL_MS = 60_000L
    /** Origin and destination are snapped to cells of about this size for the cache key. */
    const val BUCKET_M = 200.0
    /** Each source gets this long; the lookup runs beside the router, so this is not added to the wait unless the router is faster. */
    const val SOURCE_TIMEOUT_MS = 2_500L
    /** The route nearest the source's road length counts only within this share of that length; farther off, the first route is used. */
    const val MATCH_TOLERANCE = 0.25

    private const val M_PER_DEG = 111_320.0

    /** The cache key: both ends snapped to a [BUCKET_M] grid. */
    fun key(origin: LatLng, dest: LatLng): String = "${cell(origin)}>${cell(dest)}"

    private fun cell(p: LatLng): String {
        val dLat = BUCKET_M / M_PER_DEG
        val dLng = dLat / maxOf(0.01, cos(Math.toRadians(p.lat)))
        return "${floor(p.lat / dLat).toLong()},${floor(p.lng / dLng).toLong()}"
    }

    /** The route whose road length is closest to [tripMeters] when that is within [MATCH_TOLERANCE] of it; else the first route. */
    fun baseRoute(routes: List<Route>, tripMeters: Double?): Route {
        if (tripMeters == null || !tripMeters.isFinite() || tripMeters <= 0.0) return routes.first()
        val best = routes.minByOrNull { abs(it.distanceMeters - tripMeters) } ?: return routes.first()
        return if (abs(best.distanceMeters - tripMeters) <= MATCH_TOLERANCE * tripMeters) best else routes.first()
    }

    /** Live seconds over our free-flow seconds, capped at [MAX_RATIO]; null when either is unusable. */
    fun ratio(liveSeconds: Double, freeFlowSeconds: Double): Double? {
        if (!liveSeconds.isFinite() || liveSeconds <= 0.0 || !freeFlowSeconds.isFinite() || freeFlowSeconds <= 0.0) return null
        return min(MAX_RATIO, liveSeconds / freeFlowSeconds)
    }

    /**
     * Every route's `durationInTrafficSeconds` becomes its own seconds times the trip's ratio, so each row's `trafficRatio` is that
     * ratio. The list is returned untouched when it is empty, already carries live traffic, or the ratio cannot be made; an on-device route keeps its plain time.
     */
    fun apply(routes: List<Route>, trip: TrafficTrip): List<Route> {
        if (routes.isEmpty() || routes.any { it.hasLiveTraffic }) return routes
        val r = ratio(trip.liveSeconds, baseRoute(routes, trip.distanceMeters).durationSeconds) ?: return routes
        return routes.map { if (it.durationSeconds > 0.0 && !it.isOffline) it.copy(durationInTrafficSeconds = it.durationSeconds * r) else it }
    }
}

/**
 * The trip lookup with its cache and timeout. A repeat inside [RouteTraffic.TTL_MS] for the same
 * origin and destination bucket is a cache hit, and a failed lookup is cached for [RouteTraffic.FAIL_TTL_MS].
 */
class RouteTrafficSource(
    private val bing: TripFetch?,
    /** Asked first; Bing is asked when it gives nothing. */
    private val apple: TripFetch? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Entry(val trip: TrafficTrip?, val expiresMs: Long)
    private val cache = HashMap<String, Entry>()
    /** Source requests spent so far (for tests and the log line). */
    var requests = 0
        private set

    suspend fun trip(origin: LatLng, dest: LatLng, log: (String) -> Unit = {}): TrafficTrip? {
        val key = RouteTraffic.key(origin, dest)
        val now = clock()
        synchronized(cache) { cache[key]?.takeIf { it.expiresMs > now } }?.let { return it.trip }
        val straight = origin.distanceTo(dest)
        var got: TrafficTrip? = null
        for (f in listOfNotNull(apple, bing)) {
            if (got != null) break
            requests++
            val t = withTimeoutOrNull(RouteTraffic.SOURCE_TIMEOUT_MS) {
                try { f.fetch(origin, dest) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            }
            if (t != null && EtaSanity.plausible(t.liveSeconds, straight)) got = t
        }
        val ttl = if (got != null) RouteTraffic.TTL_MS else RouteTraffic.FAIL_TTL_MS
        synchronized(cache) { cache[key] = Entry(got, clock() + ttl) }
        log("routeTraffic source=${got?.source?.label ?: "none"}") // no coordinate
        return got
    }
}
