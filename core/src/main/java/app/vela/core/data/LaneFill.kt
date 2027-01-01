package app.vela.core.data

import app.vela.core.VelaConfig
import app.vela.core.config.CalibrationStore
import app.vela.core.model.Lane
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.bearingTo
import app.vela.core.model.distanceTo
import app.vela.core.nav.NavEngine
import app.vela.core.nav.RouteProjection
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The lanes of the steps the open router was never asked about, fetched once the drive has its
 * route.
 *
 * Only the open router knows lanes. Where Google's line leaves the open router's own route, the
 * steps come from the map matcher, the map tiles or the line's bends, which carry none. A planned
 * route leads the open router along a matched stretch with a point in the middle of each step
 * (`laneDetail`), but on a long step one point does not hold it to the line: it may take another
 * ramp, drive round and come back, and the step is missing from its answer. A stretch named from
 * the tiles or from its bends is never asked about, nor is a reroute's, which cannot wait.
 *
 * Here each step with [Maneuver.lanesKnown] false is asked about by itself: the open router drives
 * from [beforeM] before it to [afterM] after it, with the line's heading at both, and its lanes at
 * that junction are the step's. All the steps go in one request, each a pair of points, and only
 * the leg between a pair is read.
 */
object LaneFill {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Dial `laneFill` (on): steps without lane advice are asked about once the drive has the route. */
    fun on(): Boolean = CalibrationStore.latest.tune("laneFill", 1.0) >= 0.5

    private fun Double.within(lo: Double, hi: Double, def: Double) = if (isFinite()) coerceIn(lo, hi) else def

    /** How far before a step the open router is led onto the line, and how far past it off again. */
    internal fun beforeM(): Double = CalibrationStore.latest.tune("laneFillBeforeM", 120.0).within(40.0, 400.0, 120.0)
    internal fun afterM(): Double = CalibrationStore.latest.tune("laneFillAfterM", 120.0).within(40.0, 400.0, 120.0)

    /** The most steps asked about in one go, from the nearest. */
    internal fun maxSteps(): Int = CalibrationStore.latest.tune("laneFillMax", 20.0).within(1.0, 40.0, 20.0).toInt()

    /** The open router's step this near Vela's is the same junction. */
    internal fun atM(): Double = CalibrationStore.latest.tune("laneFillAtM", 30.0).within(10.0, 60.0, 30.0)

    /** A point this far from the road it was put on is not on that road. */
    private const val SNAP_M = 15.0
    /** The open router's way between a pair of points is Vela's line when it is this much longer or
     *  shorter at most: the larger of a length and a share. */
    private const val LENGTH_SLACK_M = 25.0
    private const val LENGTH_SLACK_SHARE = 0.12
    /** A pair closer to the step than this on either side does not hold the router to the line. */
    private const val MIN_SIDE_M = 20.0
    /** The heading at a point is the line's over this far either side of it, past any short kink. */
    private const val HEADING_SPAN_M = 10.0
    /** Requests in one fill: the whole set, then halves of a set the router refuses. */
    private const val MAX_REQUESTS = 6
    private const val REQUEST_GAP_MS = 1_000L
    private const val TIMEOUT_MS = 8_000L

    private val SIDED = setOf(
        ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT,
        ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT, ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT,
        ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT, ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT,
        ManeuverType.UTURN,
    )

    /** One step to ask about: its place in [Route.maneuvers], the points either side of it with the
     *  line's heading there, and the line's length between them. */
    internal data class Ask(val step: Int, val at: LatLng, val type: ManeuverType, val a: LatLng, val aDeg: Double?, val b: LatLng, val bDeg: Double?, val lengthM: Double)

    /** What the open router said: how many steps it was asked about and the lanes of each it
     *  answered for, by step (empty where it has none). */
    class Found(val asked: Int, val lanes: Map<Int, List<Lane>>) {
        /** For the trip's notes: counts only. */
        override fun toString() = "lanes: asked about $asked step(s), ${lanes.size} answered, ${lanes.values.count { it.isNotEmpty() }} with lanes"
    }

    /** The steps of [route] to ask about, nearest first, at most [maxSteps]. */
    internal fun asks(route: Route): List<Ask> {
        val line = route.polyline
        val steps = route.maneuvers
        if (route.offline || line.size < 2 || steps.none { !it.lanesKnown && it.lanes.isEmpty() && it.type in SIDED }) return emptyList()
        val cum = RouteProjection.cumulative(line)
        val total = cum.last()
        val places = NavEngine.placeSteps(route, cum)
        return steps.indices.filter { !steps[it].lanesKnown && steps[it].lanes.isEmpty() && steps[it].type in SIDED }.mapNotNull { i ->
            val m = places[i]
            val from = (m - beforeM()).coerceAtLeast(0.0)
            val to = (m + afterM()).coerceAtMost(total)
            if (m - from < MIN_SIDE_M || to - m < MIN_SIDE_M) return@mapNotNull null
            fun heading(x: Double): Double? {
                val p = RouteProjection.pointAt(line, cum, x - HEADING_SPAN_M)
                val q = RouteProjection.pointAt(line, cum, x + HEADING_SPAN_M)
                return if (p.distanceTo(q) < 1.0) null else p.bearingTo(q)
            }
            Ask(i, steps[i].location, steps[i].type, RouteProjection.pointAt(line, cum, from), heading(from), RouteProjection.pointAt(line, cum, to), heading(to), to - from)
        }.take(maxSteps())
    }

    /** The lanes of the steps of [route] the open router was not asked about, or null when there is
     *  none to ask about. Blocking; a request a second at most. [put] puts them on the route. */
    fun find(http: OkHttpClient, route: Route): Found? {
        val asks = if (on() && !OpenServiceDials.openRouterOff()) asks(route) else emptyList()
        if (asks.isEmpty()) return null
        val client = http.newBuilder().callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
        val got = HashMap<Int, List<Lane>>()
        val sets = ArrayDeque(listOf(asks))
        var requests = 0
        while (sets.isNotEmpty() && requests < MAX_REQUESTS) {
            val set = sets.removeFirst()
            if (requests++ > 0) runCatching { Thread.sleep(REQUEST_GAP_MS) }
            when (val r = ask(client, set)) {
                is Reply.Routed -> got += read(r.body, set)
                // One point with no road under its heading refuses the whole request.
                Reply.Refused -> if (set.size > 1) { sets += set.take(set.size / 2); sets += set.drop(set.size / 2) }
                Reply.Failed -> sets.clear()
            }
        }
        return Found(asks.size, got)
    }

    private sealed interface Reply {
        class Routed(val body: JsonObject) : Reply
        object Refused : Reply
        object Failed : Reply
    }

    internal fun url(asks: List<Ask>): String {
        val pts = asks.flatMap { listOf(it.a, it.b) }.joinToString(";") { "${it.lng},${it.lat}" }
        return "${OpenServiceDials.osrmBase()}/routed-car/route/v1/driving/$pts?overview=false&steps=true" +
            RouteGeometry.waypointBearingsParam(asks.flatMap { listOf(it.aDeg, it.bDeg) })
    }

    private fun ask(client: OkHttpClient, asks: List<Ask>): Reply = runCatching {
        client.newCall(Request.Builder().url(url(asks)).header("User-Agent", VelaConfig.VELA_UA).build()).execute().use { resp ->
            when {
                resp.code == 400 -> Reply.Refused
                !resp.isSuccessful -> Reply.Failed
                else -> Reply.Routed(json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject)
            }
        }
    }.getOrElse { Reply.Failed }

    /** The lanes [body], the reply to [asks], gives at each step it answers for, by step. */
    internal fun read(body: JsonObject, asks: List<Ask>): Map<Int, List<Lane>> = runCatching {
        val legs = body["routes"]?.jsonArray?.firstOrNull()?.jsonObject?.get("legs")?.jsonArray ?: return emptyMap()
        val snaps = body["waypoints"]?.jsonArray?.map { it.jsonObject["distance"]?.jsonPrimitive?.doubleOrNull ?: Double.MAX_VALUE } ?: return emptyMap()
        val out = HashMap<Int, List<Lane>>()
        asks.forEachIndexed { k, a ->
            val leg = legs.getOrNull(2 * k)?.jsonObject ?: return@forEachIndexed
            if ((snaps.getOrNull(2 * k) ?: Double.MAX_VALUE) > SNAP_M || (snaps.getOrNull(2 * k + 1) ?: Double.MAX_VALUE) > SNAP_M) return@forEachIndexed
            val len = leg["distance"]?.jsonPrimitive?.doubleOrNull ?: return@forEachIndexed
            if (kotlin.math.abs(len - a.lengthM) > maxOf(LENGTH_SLACK_M, a.lengthM * LENGTH_SLACK_SHARE)) return@forEachIndexed
            RouteGeometry.legLanes(leg, a.at, a.type, atM())?.let { out[a.step] = it }
        }
        out
    }.getOrDefault(emptyMap())

    /** [route] with the lanes [found] for its steps, narrowed toward the fork after each
     *  ([RouteGeometry.lanesToNextFork]). It is no longer short of lanes ([Route.lanesShort]) once
     *  every step asked about was answered for. The same route when there is nothing to put in.
     *  [route] has the steps [find] was given, which may have gained their lights since. */
    fun put(route: Route, found: Found): Route {
        if (found.lanes.isEmpty()) return route
        var i = 0
        val legs = route.legs.map { leg ->
            leg.copy(maneuvers = leg.maneuvers.map { m -> found.lanes[i++]?.let { m.copy(lanes = it, lanesKnown = true) } ?: m })
        }
        return RouteGeometry.lanesToNextFork(route.copy(legs = legs, lanesShort = route.lanesShort && found.lanes.size < found.asked))
    }
}
