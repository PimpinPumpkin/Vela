package app.vela.core.nav

import app.vela.core.data.LowDataMode
import app.vela.core.data.OverpassEndpoints
import app.vela.core.data.PaintedRoads
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.distanceTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * The OpenStreetMap ways [LaneSources] reads, fetched ONCE for the route being driven: one Overpass request covering only the approaches of the plain turns the
 * open router gave no lanes (a [RADIUS_M] circle centered [CENTER_BACK_M] before each), off the critical path. The drive starts at once and lane rows appear when
 * this lands. No such turn, no request. A failure, a timeout or a body over [MAX_BYTES] is followed by up to [PAUSES] more tries. Skipped under Low data and with
 * the dial `laneRows` at 0.
 */
object LaneCorridor {
    const val CENTER_BACK_M = 40.0
    const val RADIUS_M = 45
    const val MAX_BYTES = 300 * 1024
    const val TIMEOUT_MS = 25_000L
    /** At most this many approaches per request: a dense city costs about 7 KB of reply per approach
     *  (recorded drives: 31 to 117 KB for 8 to 16 steps), so 30 stay well under [MAX_BYTES]. A longer
     *  route fetches its next 30 as the drive reaches them ([fromStep]). */
    const val MAX_STEPS = 30
    /** A reroute whose line leaves the fetched corridor for more than this share of its length fetches again. */
    const val REFETCH_SHARE = 0.30

    /** The wait before each new try after a failure. */
    val PAUSES = longArrayOf(5_000L, 15_000L, 30_000L, 60_000L)

    fun on(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("laneRows", 1.0) >= 0.5

    /** Google's street tiles on the phone; set by the app. Reads files: never called on the main thread. */
    interface Held {
        /** Counts up when something came. */
        val arrivals: kotlinx.coroutines.flow.Flow<Int>
        /** One of Google's street tiles ([LanePaint]), or null. */
        fun tile(key: app.vela.core.gtiles.GTileKey): ByteArray?
        /** The street tiles of the turns ahead that could still get a row from them. */
        fun want(tiles: List<app.vela.core.gtiles.GTileKey>)
    }
    @Volatile var held: Held? = null

    /** The street tiles for the turns from [fromStep] on that have no lanes, or only a count, at most [MAX_STEPS] of them. */
    fun paintTiles(route: Route, fromStep: Int): List<app.vela.core.gtiles.GTileKey> {
        val poly = route.polyline
        if (poly.size < 2) return emptyList()
        val cum = RouteProjection.cumulative(poly)
        return turns(route, cum, fromStep).flatMap { (_, here) ->
            LanePaint.tiles(RouteProjection.pointAt(poly, cum, here), LaneSources.headingInto(poly, cum, here))
        }.distinct()
    }

    /** The app's shared client; null = never fetch. */
    @Volatile var http: OkHttpClient? = null

    private const val HIGHWAY = "^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street)(_link)?$"

    /** The Overpass query for [route]'s junction approaches, or null when it has no turn to look at. */
    fun query(route: Route, fromStep: Int = 0): String? {
        val centers = centers(route, fromStep)
        if (centers.isEmpty()) return null
        val parts = centers.joinToString("") { String.format(Locale.US, "way(around:%d,%.5f,%.5f);", RADIUS_M, it.second.lat, it.second.lng) }
        return "[out:json][timeout:25];($parts)->.a;way.a[\"highway\"~\"$HIGHWAY\"];out tags geom;"
    }

    /** One circle center per such turn from [fromStep] on, [CENTER_BACK_M] before it along the line (at most
     *  [MAX_STEPS]), with the maneuver's index. */
    internal fun centers(route: Route, fromStep: Int = 0): List<Pair<Int, LatLng>> {
        val poly = route.polyline
        if (poly.size < 2) return emptyList()
        val cum = RouteProjection.cumulative(poly)
        return turns(route, cum, fromStep).map { (i, here) -> i to RouteProjection.pointAt(poly, cum, here - minOf(CENTER_BACK_M, here / 2)) }
    }

    /** The plain turns from [fromStep] on without lanes, at most [MAX_STEPS], each with its place along the line. */
    private fun turns(route: Route, cum: DoubleArray, fromStep: Int): List<Pair<Int, Double>> {
        var at = 0.0
        val out = ArrayList<Pair<Int, Double>>()
        for ((i, m) in route.maneuvers.withIndex()) {
            val here = LaneSources.alongOf(route.polyline, cum, m.location, at)
            at += m.distanceMeters
            if (i < fromStep || here < 20.0 || out.size >= MAX_STEPS) continue
            if (!LaneSources.wants(m)) continue
            out += i to here
        }
        return out
    }

    @Serializable private data class Geom(val lat: Double, val lon: Double)
    @Serializable private data class El(val type: String = "", val tags: Map<String, String>? = null, val geometry: List<Geom>? = null)
    @Serializable private data class Resp(val elements: List<El> = emptyList())

    private val json = Json { ignoreUnknownKeys = true }
    /** The tags the lane reader looks at; everything else is dropped at the parse. */
    private val KEEP = setOf("highway", "oneway", "junction", "lanes", "lanes:forward", "lanes:backward", "lanes:both_ways",
        "turn:lanes", "turn:lanes:forward", "turn:lanes:backward")

    /** The ways in an Overpass reply, or null when it is not one. */
    fun parse(body: ByteArray): List<PaintedRoads.Way>? = runCatching {
        json.decodeFromString(Resp.serializer(), body.toString(Charsets.UTF_8)).elements.mapNotNull { e ->
            val g = e.geometry?.takeIf { e.type == "way" && it.size >= 2 } ?: return@mapNotNull null
            PaintedRoads.Way(e.tags.orEmpty().filterKeys { it in KEEP }, g.map { LatLng(it.lat, it.lon) })
        }
    }.getOrNull()

    /** One fetch's outcome, for the `VelaLanes` line (counts only). */
    data class Fetched(val ways: List<PaintedRoads.Way>, val bytes: Int, val ms: Long)

    /** Fetch the approaches of [route]: one request, capped and bounded in time; null on any failure. */
    suspend fun fetch(route: Route, fromStep: Int = 0): Fetched? {
        val client = http ?: return null
        if (LowDataMode.enabled) return null
        val q = query(route, fromStep) ?: return null
        val t0 = System.currentTimeMillis()
        val slow = client.newBuilder().connectTimeout(5, TimeUnit.SECONDS).callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS).readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
        val bytes = withTimeoutOrNull(TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                OverpassEndpoints.run(slow, q) { body -> body.source().let { if (it.request(MAX_BYTES + 1L)) throw java.io.IOException("over cap") else it.readByteArray() } }
            }
        } ?: return null
        val ways = parse(bytes) ?: return null
        return Fetched(ways, bytes.size, System.currentTimeMillis() - t0)
    }

    /** The share of [line]'s length that runs more than 30 m from [fetchedFor] (sampled every 50 m, at most 400 times). */
    fun changedShare(line: List<LatLng>, fetchedFor: List<LatLng>): Double {
        if (line.size < 2 || fetchedFor.size < 2) return 1.0
        val cum = RouteProjection.cumulative(line)
        val fCum = RouteProjection.cumulative(fetchedFor)
        val step = maxOf(50.0, cum.last() / 400) // a long drive is sampled at most 400 times
        var off = 0; var n = 0; var m = 0.0
        while (m <= cum.last()) {
            val p = RouteProjection.pointAt(line, cum, m)
            val g = LaneSources.alongOf(fetchedFor, fCum, p, 0.0, Double.MAX_VALUE)
            if (RouteProjection.pointAt(fetchedFor, fCum, g).distanceTo(p) > 30.0) off++
            n++; m += step
        }
        return if (n == 0) 1.0 else off.toDouble() / n
    }
}
