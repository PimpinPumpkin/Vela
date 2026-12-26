package app.vela.core.data

import app.vela.core.VelaConfig
import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.distanceTo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Bike routes that prefer bike lanes and quiet streets (issue #401), from the FOSSGIS Valhalla
 * server (fair use, no key, the OSRM backends' sibling).
 *
 * OSRM's bicycle profile weights speed, so it happily puts you on an arterial with no lane when
 * that is two minutes faster. Valhalla's bicycle costing has a `use_roads` knob: near zero it
 * hunts for signed cycle routes, cycleways, lanes and residential streets, the behavior people
 * describe as Google-like. Probed 2026-09-14 on the Davis fixture: the same trip came back as
 * 26 maneuvers along a cycleway corridor at 0.1 and as four turns down a county road at 0.9.
 *
 * Maneuvers are translated into the OSRM grammar ([RouteGeometry.osrmType], [RouteGeometry.osrmPhrase])
 * so the banner, the voice and the step list read exactly as they do for every other route,
 * localized by the active NavStrings rather than by Valhalla's own English text.
 */
object ValhallaRouter {
    /** The compiled server; a bundle's `valhallaBaseUrl` replaces it ([OpenServiceDials.valhallaBase]). */
    internal const val DEFAULT_BASE = "https://valhalla1.openstreetmap.de"
    /** Tries of a planning [route]. The dial `valhallaTries` ([OpenServiceDials.valhallaTries]) sets it. */
    internal const val TRIES = 2
    private fun at(action: String) = OpenServiceDials.valhallaBase() + "/" + action
    private const val PRECISION = 6 // Valhalla shapes are polyline6
    private val ROUTE_NUMBER = Regex("""^(I|US|SR|CR|CA|[A-Z]{1,3})[ -]?\d+""")

    /** Costing knobs. `use_roads` low is the whole point; `use_hills` middling so a flat detour
     *  is not taken to absurd lengths; a hybrid bike tolerates the odd gravel path. */
    private const val USE_ROADS = 0.1
    private const val USE_HILLS = 0.5
    private const val BICYCLE_TYPE = "Hybrid"

    private val json = Json { ignoreUnknownKeys = true }

    /** Safety-weighted bicycle route(s) through [points] (origin, stops, destination). Alternates
     *  only for a plain origin-to-destination trip, like OSRM. Empty on any failure. */
    fun route(http: OkHttpClient, points: List<LatLng>, alternates: Boolean, tries: Int = OpenServiceDials.valhallaTries()): List<Route> {
        if (points.size < 2) return emptyList()
        val body = buildJsonObject {
            putJsonArray("locations") {
                points.forEachIndexed { i, p ->
                    add(buildJsonObject {
                        put("lat", p.lat); put("lon", p.lng)
                        // Stops are places to pass through, not to stop at: "through" keeps the
                        // leg from ending with a U-turn back onto the same street.
                        if (i in 1 until points.lastIndex) put("type", "through")
                    })
                }
            }
            put("costing", "bicycle")
            putJsonObject("costing_options") {
                putJsonObject("bicycle") {
                    put("bicycle_type", BICYCLE_TYPE)
                    put("use_roads", USE_ROADS)
                    put("use_hills", USE_HILLS)
                }
            }
            put("units", "kilometers")
            if (alternates && points.size == 2) put("alternates", 2)
        }.toString()
        val req = Request.Builder()
            .url(at("route"))
            .header("User-Agent", VelaConfig.VELA_UA)
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        repeat(tries) { attempt ->
            try {
                http.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        return parse(resp.body?.string().orEmpty())
                    }
                    if (resp.code in 400..499) return emptyList()
                }
            } catch (e: Exception) {
                // network blip: retry
            }
            if (attempt < tries - 1) runCatching { Thread.sleep(200L * (attempt + 1)) }
        }
        return emptyList()
    }

    /** True when a DRIVE plan ended with fewer than two routes, so the open Valhalla is
     *  asked for driving alternates. Never for a reroute ([urgent]), a trip with stops, or an
     *  avoid (Valhalla would not honor it, so an alternate could cross a toll the user refused). */
    fun wantsDriveAlternates(mode: app.vela.core.model.TravelMode, offered: Int, hasStops: Boolean, avoidWanted: Boolean, urgent: Boolean): Boolean =
        mode == app.vela.core.model.TravelMode.DRIVE && offered == 1 && !hasStops && !avoidWanted && !urgent

    internal fun driveBody(origin: LatLng, destination: LatLng): String = buildJsonObject {
        putJsonArray("locations") {
            add(buildJsonObject { put("lat", origin.lat); put("lon", origin.lng) })
            add(buildJsonObject { put("lat", destination.lat); put("lon", destination.lng) })
        }
        put("costing", "auto")
        put("units", "kilometers")
        put("alternates", 2)
    }.toString()

    /** Driving routes (the main trip, then up to two alternates) for a trip whose other routers
     *  offered one route. One request, no retry, bounded by [timeoutMs], the honest Vela UA. Empty on
     *  any failure; the caller dedupes against the routes it already has. */
    fun driveAlternates(http: OkHttpClient, origin: LatLng, destination: LatLng, timeoutMs: Long = 3_000): List<Route> {
        val req = Request.Builder()
            .url(at("route"))
            .header("User-Agent", VelaConfig.VELA_UA)
            .post(driveBody(origin, destination).toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val client = http.newBuilder().callTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS).build()
        return try {
            client.newCall(req).execute().use { resp -> if (resp.isSuccessful) parse(resp.body?.string().orEmpty()) else emptyList() }
        } catch (e: Exception) { emptyList() }
    }

    /**
     * A car route from this service, for the trip the open router answered with a drive through
     * a farm track ([throughTrackM]). OSRM's car profile takes an unsigned track as a slow road;
     * in much of Europe it is closed to cars, and the mapper who left it untagged meant "a track".
     * This costing keeps off tracks unless the trip starts or ends on one. [points] are the
     * start, any stops, and the end. A reroute's [headingDeg] pins the start to the car's course,
     * as the open router's `bearings` do. One try inside [timeoutMs]; null on any failure, and the
     * caller keeps the route it has.
     */
    fun driveRoute(
        http: OkHttpClient, points: List<LatLng>,
        avoidTolls: Boolean = false, avoidHighways: Boolean = false, avoidFerries: Boolean = false, timeoutMs: Long = 4_000,
        headingDeg: Double? = null,
    ): Route? {
        val text = driveRouteText(http, points, avoidTolls, avoidHighways, avoidFerries, timeoutMs, headingDeg) ?: return null
        return runCatching { parse(text, null, car = true).firstOrNull() }.getOrNull()
    }

    /**
     * A car route that keeps off the asked road kinds, for a drive with Avoid set when Google gave
     * no route and no downloaded region answered: the open router cannot exclude anything. Null
     * when the route still uses one of them ([usesAvoided]) or on any failure.
     */
    fun driveRouteAvoiding(
        http: OkHttpClient, points: List<LatLng>,
        avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, timeoutMs: Long,
        headingDeg: Double? = null,
    ): Route? {
        val text = driveRouteText(http, points, avoidTolls, avoidHighways, avoidFerries, timeoutMs, headingDeg) ?: return null
        if (usesAvoided(text, avoidTolls, avoidHighways, avoidFerries)) return null
        return runCatching { parse(text, null, car = true).firstOrNull() }.getOrNull()
    }

    /** `use_highways` 0 and the like are a preference, the strongest the service has: it still
     *  takes a highway, toll or ferry when nothing else reaches. The trip summary's `has_*` flags
     *  say whether it did. No summary counts as used. */
    internal fun usesAvoided(text: String, tolls: Boolean, highways: Boolean, ferries: Boolean): Boolean {
        val s = runCatching { json.parseToJsonElement(text).jsonObject["trip"]?.jsonObject?.get("summary")?.jsonObject }.getOrNull()
            ?: return true
        fun has(k: String) = s[k]?.jsonPrimitive?.booleanOrNull ?: false
        return (tolls && has("has_toll")) || (highways && has("has_highway")) || (ferries && has("has_ferry"))
    }

    private fun driveRouteText(
        http: OkHttpClient, points: List<LatLng>,
        avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, timeoutMs: Long,
        headingDeg: Double? = null,
    ): String? {
        if (points.size < 2) return null
        val body = driveRouteBody(points, avoidTolls, avoidHighways, avoidFerries, headingDeg)
        val req = Request.Builder()
            .url(at("route"))
            .header("User-Agent", VelaConfig.VELA_UA)
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val client = http.newBuilder().callTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS).build()
        return runCatching {
            client.newCall(req).execute().use { resp -> if (resp.isSuccessful) resp.body?.string() else null }
        }.getOrNull()
    }

    /** The request [driveRouteText] posts. The first location carries [headingDeg] when given. */
    internal fun driveRouteBody(
        points: List<LatLng>, avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, headingDeg: Double?,
    ): String =
        buildJsonObject {
            putJsonArray("locations") {
                points.forEachIndexed { i, p ->
                    add(buildJsonObject {
                        put("lat", p.lat); put("lon", p.lng)
                        if (i == 0 && headingDeg != null) {
                            put("heading", (((headingDeg % 360.0) + 360.0) % 360.0).toInt())
                            put("heading_tolerance", RouteGeometry.BEARING_TOLERANCE_DEG)
                        }
                        // The points between are passed through, as in [route]: one leg, no U-turn.
                        if (i in 1 until points.lastIndex) put("type", "through")
                    })
                }
            }
            put("costing", "auto")
            putJsonObject("costing_options") {
                putJsonObject("auto") {
                    put("use_tracks", 0.0)
                    if (avoidTolls) put("use_tolls", 0.0)
                    if (avoidHighways) put("use_highways", 0.0)
                    if (avoidFerries) put("use_ferry", 0.0)
                }
            }
            put("units", "kilometers")
        }.toString()

    /**
     * MAP MATCHING (2026-10-02): the road network's own steps for a line that was drawn by
     * someone else (Google's route). `trace_route` snaps [shape] onto the graph and answers with
     * the maneuvers of the roads it matched, so a street name here is the name of the road the
     * line is on, not of the nearest label. Null on any failure, and null when the match does not
     * FOLLOW the line: the service answers a line shifted 40 m off the roads with a confident,
     * wrong route, so the result is kept only when it stays within [MATCH_OFF_M] of the input
     * both ways and its length agrees within [MATCH_LENGTH_SLACK]. One request, no retry (the
     * caller has a fallback), at most 200 km (the server's own limit; callers send stretches).
     */
    fun match(http: OkHttpClient, shape: List<LatLng>, costing: String = "auto", timeoutMs: Long = 3_000, ignoreOneways: Boolean = false): Route? =
        matchWithEdges(http, shape, costing, timeoutMs, ignoreOneways = ignoreOneways)?.route

    /** A test switch only adb can set (`debug.vela.tune.noMatch`, read at launch): no stretch is
     *  matched, so what a route does without the matcher can be seen on a phone. */
    @Volatile var matchOff = false

    /** A match and the edges its turn names were checked against (null = none came back). */
    class Match(val route: Route, val edges: List<Edge>?, val names: IntArray, val off: List<Pair<Double, Double>> = emptyList())

    /** The road pieces under [shape], for checking names from another router. Null on failure. */
    fun edges(http: OkHttpClient, shape: List<LatLng>, costing: String = "auto", timeoutMs: Long = 2_500): List<Edge>? {
        if (shape.size < 2) return null
        val client = http.newBuilder().callTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS).build()
        return matchedEdges(client, shape, costing)
    }

    /** Maneuver types whose road is a street turned onto. */
    private val TURN_MANEUVERS = setOf(
        ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT,
        ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT, ManeuverType.CONTINUE, ManeuverType.STRAIGHT,
    )

    /**
     * [maneuvers] (any router's) with each turn's street put through [checkedRoad] against
     * [edges]. A turn that cannot be found among the edges keeps its name when [keepUnplaced],
     * else loses it. [tally] counts kept, renamed, bare, unplaced.
     */
    fun recheck(maneuvers: List<Maneuver>, edges: List<Edge>, keepUnplaced: Boolean, tally: IntArray? = null): List<Maneuver> {
        val check = NameCheck(edges)
        return maneuvers.map { m ->
            val stated = m.road
            if (stated == null || m.type !in TURN_MANEUVERS) return@map m
            val r = check.road(stated, m.location, m.distanceMeters, unplaced = UNPLACED)
            when {
                r === UNPLACED -> { tally?.let { it[3]++ }; if (keepUnplaced) m else bare(m) }
                r == null -> { tally?.let { it[2]++ }; bare(m) }
                r.equals(stated, ignoreCase = true) -> { tally?.let { it[0]++ }; m }
                m.instruction.contains(stated) -> { tally?.let { it[1]++ }; m.copy(instruction = m.instruction.replace(stated, r), road = r, ref = null) }
                else -> { tally?.let { it[2]++ }; bare(m) }
            }
        }
    }

    /** [route] with its turns' streets checked against [edges], the road pieces under its own line,
     *  as above, and its junctions on a freeway marked from the same pieces
     *  ([RouteGeometry.freewayDiverges]). */
    fun recheck(route: Route, edges: List<Edge>, keepUnplaced: Boolean, tally: IntArray? = null): Route {
        val all = recheck(route.maneuvers, edges, keepUnplaced, tally)
        var k = 0
        return route.copy(
            legs = route.legs.map { leg -> leg.copy(maneuvers = all.subList(k, k + leg.maneuvers.size).toList()).also { k += leg.maneuvers.size } },
            diverges = RouteGeometry.freewayDiverges(route.diverges, edges),
        )
    }

    /**
     * Turns the service left out. Its step text treats staying on a NUMBERED route as going
     * straight on: "Turn right onto Commonwealth Avenue/MA 2. Continue on MA 2" covers a 90 degree
     * right onto the next street 200 m later, because MA 2 goes that way (end-to-end study,
     * 2026-10-02). So: wherever the matched line turns [UNSAID_BEND_DEG] or more with no step
     * within [UNSAID_NEAR_M], and the street's own name (not its number) changes there, a turn is
     * put in, named for the street the path then stays on [RENAME_HOLD_M], bare if none. A bend
     * where the name carries on is the road curving and is left alone, and so is a named street
     * bending into another that no other road meets within [ROADS_NEAR_M] ([roadsNear], dial
     * `renameCurveOnly`).
     */
    internal fun withUnsaidTurns(route: Route, edges: List<Edge>): Route {
        val line = route.polyline
        if (line.size < 2 || route.legs.size != 1) return route
        val cum = app.vela.core.nav.RouteProjection.cumulative(line)
        val total = cum.last()
        var ms = route.maneuvers
        fun starts(list: List<Maneuver>): List<Double> { var at = 0.0; return list.map { m -> at.also { at += m.distanceMeters } } }
        val edgeAt = DoubleArray(edges.size).also { for (i in 1 until edges.size) it[i] = it[i - 1] + edges[i - 1].lengthM }
        fun primary(e: Edge) = e.names.firstOrNull { !ROUTE_NUMBER.containsMatchIn(it) }
        var at = 50.0
        while (at <= total - 50.0) {
            val b = app.vela.core.nav.StepAudit.bendAt(line, cum, at)
            if (kotlin.math.abs(b) < UNSAID_BEND_DEG) { at += 10.0; continue }
            // The sharpest point of this corner.
            var peak = at; var peakB = b
            var x = at + 10.0
            while (x <= minOf(at + 60.0, total - 50.0)) {
                val bx = app.vela.core.nav.StepAudit.bendAt(line, cum, x)
                if (kotlin.math.abs(bx) > kotlin.math.abs(peakB)) { peak = x; peakB = bx }
                x += 10.0
            }
            at = peak + 60.0
            if (starts(ms).any { kotlin.math.abs(it - peak) <= UNSAID_NEAR_M }) continue
            val here = app.vela.core.nav.RouteProjection.pointAt(line, cum, peak)
            val ei = edges.indices.filter { kotlin.math.abs(edgeAt[it] - peak) <= 80.0 }.minByOrNull { edges[it].begin.distanceTo(here) } ?: continue
            if (edges[ei].begin.distanceTo(here) > 25.0) continue
            // The street a little way before the corner and a little way after it (the piece that
            // begins nearest the corner may be the second piece of the new street).
            fun edgeAtAlong(m: Double) = edges.indices.lastOrNull { edgeAt[it] <= m } ?: 0
            val bi = edgeAtAlong(peak - UNSAID_SIDE_M); val ai = edgeAtAlong(peak + UNSAID_SIDE_M)
            val before = (bi downTo maxOf(0, bi - 6)).firstNotNullOfOrNull { primary(edges[it]) }
            val afterFirst = (ai until minOf(edges.size, ai + 6)).firstNotNullOfOrNull { primary(edges[it]) }
            val after = checkedRoad("", total, edges.subList(ei, edges.size))?.takeIf { before == null || !it.equals(before, ignoreCase = true) }
            if (before != null && afterFirst != null && before.equals(afterFirst, ignoreCase = true)) continue // the road curving
            if (before == null && afterFirst == null) continue // unnamed both sides: a lot or a ramp bending
            // A named street that bends into another with no other road at the corner: the road
            // taking its new name, which Google writes "X turns left and becomes Y" with no turn
            // (dial renameCurveOnly). A ramp's unnamed end bending onto a street keeps its turn.
            if (before != null && afterFirst != null && RouteGeometry.renameCurveOnly() && roadsNear(edges, ei, ROADS_NEAR_M)?.isEmpty() == true) continue
            val mod = if (peakB > 0) "right" else "left"
            val s = starts(ms)
            val k = s.indexOfLast { it <= peak }.takeIf { it >= 0 && ms[it].type != ManeuverType.ARRIVE } ?: continue
            val first = peak - s[k]; val rest = ms[k].distanceMeters - first
            if (first < 0 || rest <= 0) continue
            val share = if (ms[k].distanceMeters > 0) first / ms[k].distanceMeters else 0.0
            val turn = Maneuver(
                type = RouteGeometry.osrmType("turn", mod),
                instruction = RouteGeometry.osrmPhrase("turn", mod, after, null, null, null),
                instructionNoRoad = RouteGeometry.osrmPhrase("turn", mod, null, null, null, null),
                location = edges[ei].begin,
                distanceMeters = rest,
                durationSeconds = ms[k].durationSeconds * (1 - share),
                road = after,
            )
            ms = ms.subList(0, k) + ms[k].copy(distanceMeters = first, durationSeconds = ms[k].durationSeconds * share) + turn + ms.subList(k + 1, ms.size)
        }
        if (ms === route.maneuvers) return route
        return route.copy(legs = listOf(route.legs.first().copy(maneuvers = ms)))
    }

    const val UNSAID_BEND_DEG = 60.0
    const val UNSAID_NEAR_M = 50.0
    const val UNSAID_SIDE_M = 45.0

    private fun bare(m: Maneuver) = m.copy(instruction = m.instructionNoRoad ?: m.instruction, road = null, ref = null)
    private val UNPLACED = String(charArrayOf('?'))

    fun matchWithEdges(
        http: OkHttpClient, shape: List<LatLng>, costing: String = "auto", timeoutMs: Long = 3_000,
        startSlackM: Double = 0.0, endSlackM: Double = 0.0, departSaid: Boolean = true,
        // A GPX track ride (TrackRide) follows the rider's own line: a one-way street it rides
        // against is matched as ridden, not looped around.
        ignoreOneways: Boolean = false,
        // A caller that asks the matcher again when this match fails (TrackRide's pedestrian
        // fallback) waits for the edges request to end first, so its next request does not
        // overlap this one's. The driving path falls back to the map tiles and does not wait.
        settleOnFailure: Boolean = false,
    ): Match? {
        if (shape.size < 2) return null
        val body = buildJsonObject {
            putJsonArray("shape") { shape.forEach { p -> add(buildJsonObject { put("lat", p.lat); put("lon", p.lng) }) } }
            put("costing", costing)
            if (ignoreOneways) oneWaysIgnored(costing)
            put("shape_match", "map_snap")
            put("units", "kilometers")
        }.toString()
        val req = Request.Builder()
            .url(at("trace_route"))
            .header("User-Agent", VelaConfig.VELA_UA)
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val client = http.newBuilder().callTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS).build()
        // The matched path's own edges, asked for alongside: every turn's street name is checked
        // against them (see [checkedRoad]). No edges = no street names on turns.
        val edgesAsync = java.util.concurrent.CompletableFuture.supplyAsync { matchedEdges(client, shape, costing, ignoreOneways) }
        val text = runCatching {
            client.newCall(req).execute().use { resp -> if (resp.isSuccessful) resp.body?.string() else { onMatchFail?.invoke("http ${resp.code} ${resp.body?.string()?.take(120)}"); null } }
        }.onFailure { onMatchFail?.invoke("no reply: ${it.javaClass.simpleName}") }.getOrNull() ?: run {
            if (settleOnFailure) runCatching { edgesAsync.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) }
            return null
        }
        val edges = runCatching { edgesAsync.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrNull()
        val check = NameCheck(edges)
        val matched = runCatching { parse(text, check, departSaid, car = costing == "auto").firstOrNull() }.getOrNull() ?: run { onMatchFail?.invoke("unreadable reply"); return null }
        // A match that leaves the line for a short way in the middle (the other side of a big
        // junction, a slip road) is still the match for the rest: throwing it away left 8 km of a
        // captured trip with bare turns over 90 m of disagreement. It is kept, and the caller is
        // told where it is off the line: the stitch says nothing of the match's there and reads
        // the turns off the line's own corners instead.
        val off = offLine(matched.polyline, shape, startSlackM, endSlackM) ?: run {
            onMatchFail?.invoke("off the line: " + offReport(matched.polyline, shape))
            return null
        }
        val said = if (edges != null) withUnsaidTurns(matched, edges) else matched
        return Match(said, edges, check.tally, off)
    }

    /**
     * Where [line] and [matched] are not the same path, as intervals along [line] (empty = the
     * same path throughout), or null when they differ too much to use the match at all: lengths
     * apart by more than the slack, any one interval over [OFF_RUN_MAX_M], or more than
     * [OFF_TOTAL_SHARE] of the line (400 m at least) in all. The trip-end slack is not counted.
     */
    internal fun offLine(matched: List<LatLng>, line: List<LatLng>, startSlackM: Double, endSlackM: Double): List<Pair<Double, Double>>? {
        if (matched.size < 2 || line.size < 2) return null
        fun cum(l: List<LatLng>) = DoubleArray(l.size).also { c -> for (i in 1 until l.size) c[i] = c[i - 1] + l[i - 1].distanceTo(l[i]) }
        val cm = cum(matched); val cl = cum(line)
        val lm = cm.last(); val ll = cl.last()
        if (ll <= 0.0 || lm <= 0.0) return null
        val gm = RouteGeometry.SegmentGrid(matched, cm); val gl = RouteGeometry.SegmentGrid(line, cl)
        val marks = ArrayList<Double>() // along the LINE
        var m = startSlackM
        while (m <= ll - endSlackM) {
            if (gm.along(app.vela.core.nav.RouteProjection.pointAt(line, cl, m), MATCH_OFF_M) == null) marks += m
            m += 30.0
        }
        m = 0.0
        while (m <= lm) {
            // The match's own strays, put on the line's scale by share of length.
            if (gl.along(app.vela.core.nav.RouteProjection.pointAt(matched, cm, m), MATCH_OFF_M) == null) {
                val onLine = m / lm * ll
                if (onLine >= startSlackM && onLine <= ll - endSlackM) marks += onLine
            }
            m += 30.0
        }
        marks.sort()
        val runs = ArrayList<Pair<Double, Double>>()
        for (x in marks) {
            val last = runs.lastOrNull()
            if (last != null && x - last.second <= 90.0) runs[runs.lastIndex] = last.first to x else runs += x to x
        }
        val padded = runs.map { (it.first - 40.0).coerceAtLeast(0.0) to (it.second + 40.0).coerceAtMost(ll) }
        val offTotal = padded.sumOf { it.second - it.first }
        if (padded.any { it.second - it.first > OFF_RUN_MAX_M } || offTotal > maxOf(400.0, ll * OFF_TOTAL_SHARE)) return null
        if (kotlin.math.abs(lm - ll) > ll * MATCH_LENGTH_SLACK + 30.0 + startSlackM + endSlackM + offTotal) return null
        return padded
    }

    const val OFF_RUN_MAX_M = 380.0
    const val OFF_TOTAL_SHARE = 0.08

    /** Valhalla's car route for just one turn ([app.vela.core.data.naming.TurnBans]): from [a] heading [ha] to [b]
     *  heading [hb], each end looked for within [app.vela.core.data.naming.TurnBans.PROBE_RADIUS_M]. Null on any
     *  failure or when no road lies there. The snap is how far the route's own ends are from the
     *  asked points. */
    internal fun probeTurn(http: OkHttpClient, a: LatLng, ha: Double, b: LatLng, hb: Double, timeoutMs: Long): app.vela.core.data.naming.TurnBans.Probe? = runCatching {
        val tol = app.vela.core.data.naming.TurnBans.PROBE_HEADING_TOL_DEG
        val r = app.vela.core.data.naming.TurnBans.PROBE_RADIUS_M.toInt()
        val body = buildJsonObject {
            putJsonArray("locations") {
                for ((p, h) in listOf(a to ha, b to hb)) add(buildJsonObject {
                    put("lat", p.lat); put("lon", p.lng)
                    put("heading", (((h % 360.0) + 360.0) % 360.0).toInt()); put("heading_tolerance", tol)
                    put("radius", r)
                })
            }
            put("costing", "auto")
            put("units", "kilometers")
        }.toString()
        val req = Request.Builder()
            .url(at("route"))
            .header("User-Agent", VelaConfig.VELA_UA)
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val client = http.newBuilder().callTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val trip = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["trip"]?.jsonObject ?: return@use null
            val summary = trip["summary"]?.jsonObject ?: return@use null
            val line = trip["legs"]?.jsonArray?.firstOrNull()?.jsonObject?.get("shape")?.jsonPrimitive?.contentOrNull
                ?.let { PolylineCodec.decode(it, PRECISION) }?.takeIf { it.size >= 2 } ?: return@use null
            app.vela.core.data.naming.TurnBans.Probe(
                line, (summary["length"]?.jsonPrimitive?.doubleOrNull ?: return@use null) * 1000.0,
                summary["time"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                maxOf(line.first().distanceTo(a), line.last().distanceTo(b)),
            )
        }
    }.getOrNull()

    /** For the studies and the log: why a match was not used. */
    @Volatile var onMatchFail: ((String) -> Unit)? = null

    private fun offReport(matched: List<LatLng>, line: List<LatLng>): String {
        fun cum(l: List<LatLng>) = DoubleArray(l.size).also { c -> for (i in 1 until l.size) c[i] = c[i - 1] + l[i - 1].distanceTo(l[i]) }
        val cm = cum(matched); val cl = cum(line)
        val gm = RouteGeometry.SegmentGrid(matched, cm); val gl = RouteGeometry.SegmentGrid(line, cl)
        fun worst(a: List<LatLng>, ca: DoubleArray, g: RouteGeometry.SegmentGrid): String {
            val off = (0..(ca.last() / 30).toInt()).filter { g.along(app.vela.core.nav.RouteProjection.pointAt(a, ca, it * 30.0), MATCH_OFF_M) == null }
            return if (off.isEmpty()) "none" else "${off.size} samples from ${off.first() * 30} m to ${off.last() * 30} m"
        }
        return "line ${cl.last().toInt()} m, matched ${cm.last().toInt()} m; line off the match: ${worst(line, cl, gm)}; match off the line: ${worst(matched, cm, gl)}"
    }

    /** One edge of the matched path: the names the road carries there, in travel order.
     *  [track] is a farm or forest track (`highway=track`). [beginHeading] and [endHeading] are the
     *  edge's compass headings, in travel order, where it leaves its first node and enters its last;
     *  [branches] the other roads at its last node (null when the reply gave no node data).
     *  [roadClass] is Valhalla's `road_class` ("motorway", "trunk", "primary" ...), null when the
     *  reply gave none ([RouteGeometry.freewayDiverges]). */
    data class Edge(
        val names: List<String>, val lengthM: Double, val begin: LatLng, val soft: Boolean, val track: Boolean = false,
        val beginHeading: Double? = null, val endHeading: Double? = null, val branches: List<Branch>? = null,
        val roadClass: String? = null,
    )

    /** A road leaving a node of the matched path that the path does not take: its compass heading
     *  away from the node, whether a car may drive onto it (Valhalla's `driveability` `forward` or
     *  `both`; a road given no driveability counts as one it may), and whether it is a road for
     *  cars at all, either way (`driveability` not `none`: a one-way street toward the node is one,
     *  a footpath is not). */
    data class Branch(val heading: Double, val drivable: Boolean, val road: Boolean = true)

    /**
     * Meters of farm or forest track a path drives THROUGH: track edges with an ordinary road
     * somewhere before them and somewhere after. A track the trip starts or ends on is not
     * counted, since that is the only way to or from the place.
     */
    fun throughTrackM(edges: List<Edge>): Double {
        val first = edges.indexOfFirst { !it.track }
        val last = edges.indexOfLast { !it.track }
        if (first < 0) return 0.0
        return edges.subList(first, last + 1).sumOf { if (it.track) it.lengthM else 0.0 }
    }

    /** `costing_options.<costing>.ignore_oneways`: the match may ride a one-way street either way. */
    private fun kotlinx.serialization.json.JsonObjectBuilder.oneWaysIgnored(costing: String) {
        putJsonObject("costing_options") { putJsonObject(costing) { put("ignore_oneways", true) } }
    }

    /** The edges `trace_attributes` matched [shape] to, or null. [Edge.soft] marks the pieces
     *  inside a junction (internal edges, turn channels), which carry whichever street's name
     *  the mapper gave them. */
    private fun matchedEdges(client: OkHttpClient, shape: List<LatLng>, costing: String, ignoreOneways: Boolean = false): List<Edge>? {
        val body = buildJsonObject {
            putJsonArray("shape") { shape.forEach { p -> add(buildJsonObject { put("lat", p.lat); put("lon", p.lng) }) } }
            put("costing", costing)
            if (ignoreOneways) oneWaysIgnored(costing)
            put("shape_match", "map_snap")
            putJsonObject("filters") {
                putJsonArray("attributes") {
                    // The headings and the other roads at each node are for the same-name slight
                    // bend a car is told to keep through ([NameCheck.rivalAhead]).
                    listOf(
                        "edge.names", "edge.length", "edge.begin_shape_index", "edge.internal_intersection", "edge.use", "shape",
                        "edge.begin_heading", "edge.end_heading", "node.intersecting_edge.begin_heading", "node.intersecting_edge.driveability",
                        // Which of the open router's junctions are on a freeway (RouteGeometry.freewayDiverges).
                        "edge.road_class",
                    ).forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                }
                put("action", "include")
            }
        }.toString()
        val req = Request.Builder()
            .url(at("trace_attributes"))
            .header("User-Agent", VelaConfig.VELA_UA)
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val text = runCatching {
            client.newCall(req).execute().use { resp -> if (resp.isSuccessful) resp.body?.string() else null }
        }.getOrNull() ?: return null
        return parseEdges(text)
    }

    /** Public for the parser test. */
    fun parseEdges(text: String): List<Edge>? = runCatching { parseEdgesOrThrow(text) }.getOrNull()

    private fun parseEdgesOrThrow(text: String): List<Edge>? {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val pts = root["shape"]?.jsonPrimitive?.contentOrNull?.let { PolylineCodec.decode(it, PRECISION) } ?: return null
        val raw = root["edges"]?.jsonArray?.map { it.jsonObject } ?: return null
        // A reply with node data gives each edge's end node, also one with no other road there; a
        // server that does not answer the node attributes gives none at all.
        val nodes = raw.any { "end_node" in it }
        val out = raw.mapNotNull { e ->
            val at = pts.getOrNull(e["begin_shape_index"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null) ?: return@mapNotNull null
            val branches = e["end_node"]?.jsonObject?.get("intersecting_edges")?.jsonArray?.mapNotNull { x ->
                val o = x.jsonObject
                val h = o["begin_heading"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val d = o["driveability"]?.jsonPrimitive?.contentOrNull
                Branch(h, d == null || d == "forward" || d == "both", road = d != "none")
            } ?: if (nodes) emptyList() else null
            Edge(
                names = e["names"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
                lengthM = (e["length"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000.0,
                begin = at,
                soft = e["internal_intersection"]?.jsonPrimitive?.contentOrNull == "true" || e["use"]?.jsonPrimitive?.contentOrNull == "turn_channel",
                track = e["use"]?.jsonPrimitive?.contentOrNull == "track",
                beginHeading = e["begin_heading"]?.jsonPrimitive?.doubleOrNull,
                endHeading = e["end_heading"]?.jsonPrimitive?.doubleOrNull,
                branches = branches,
                roadClass = e["road_class"]?.jsonPrimitive?.contentOrNull,
            )
        }
        return out.takeIf { it.isNotEmpty() }
    }

    /**
     * Checks a turn's street name against the road the matched path is on after the turn
     * (2026-10-02). The service's own step text skips junction pieces when it picks a name, so a
     * left onto a street that becomes a bridge 120 m on was "Turn left onto <the bridge>", and a
     * right onto a bridge off an embankment was "stay on <the embankment>" because the first 6 m
     * still carry that name. The edges say what the road is called where the car is.
     * No edges at all (the second request failed): turns go out without a street name.
     */
    internal class NameCheck(private val edges: List<Edge>?) {
        private var cursor = 0
        /** Turns kept, renamed, left bare (by the parser that uses this check). */
        val tally = IntArray(3)

        /** The name to say for a turn at [at] that the service calls [stated], or null for none. */
        fun road(stated: String, at: LatLng, stepLenM: Double, unplaced: String? = null): String? {
            val es = edges ?: return null
            // The edge that BEGINS at the turn: the nearest one going forward, not the first one
            // near it (the last piece of the street being left starts a few meters before).
            var best = -1; var bestD = EDGE_AT_M
            var i = cursor
            while (i < es.size) {
                val d = es[i].begin.distanceTo(at)
                if (d < bestD) { best = i; bestD = d } else if (best >= 0 && d > bestD + EDGE_PAST_M) break
                i++
            }
            if (best < 0) return unplaced
            cursor = best
            return checkedRoad(stated, stepLenM, es.subList(best, es.size))
        }

        /**
         * Whether a road the car may enter, other than the path's, leaves the node of a step at
         * [at] near straight on ([RouteGeometry.rivalWayOn]): the edge beginning there is the way
         * out, the one before it the way in, and the roads at that node the others. Null when
         * that cannot be read: no edges, no edge begins there, either side is a piece inside a
         * junction, or the reply has no headings or node data. Leaves the cursor where it is.
         */
        fun rivalAhead(at: LatLng): Boolean? {
            val j = junction(at) ?: return null
            return RouteGeometry.rivalWayOn(j.ahead, j.out, j.others)
        }

        /** The headings of the roads for cars that meet the path at the node of a step at [at], or at
         *  any node within [reachM] before or after it, other than the path's own, whichever way
         *  they run: empty where the road only bends there (a junction a few meters from where the
         *  name changes is still that turn's junction). Null when any of those nodes cannot be read,
         *  as for [rivalAhead]. Leaves the cursor where it is. */
        fun roadsAt(at: LatLng, reachM: Double = ROADS_NEAR_M): List<Double>? {
            val es = edges ?: return null
            return roadsNear(es, edgeAt(es, at), reachM)
        }

        private class Junction(val ahead: Double, val out: Double, val others: List<Double>)

        /** The edge that begins nearest [at], going forward from the cursor, or -1. */
        private fun edgeAt(es: List<Edge>, at: LatLng): Int {
            var best = -1; var bestD = EDGE_AT_M
            var i = cursor
            while (i < es.size) {
                val d = es[i].begin.distanceTo(at)
                if (d < bestD) { best = i; bestD = d } else if (best >= 0 && d > bestD + EDGE_PAST_M) break
                i++
            }
            return best
        }

        private fun junction(at: LatLng): Junction? {
            val es = edges ?: return null
            val best = edgeAt(es, at)
            if (best <= 0) return null
            val inE = es[best - 1]; val outE = es[best]
            if (inE.soft || outE.soft) return null
            val ahead = inE.endHeading ?: return null
            val out = outE.beginHeading ?: return null
            val others = inE.branches ?: return null
            return Junction(ahead, out, others.filter { it.drivable }.map { it.heading })
        }
    }

    /** [NameCheck.roadsAt] for the node where edge [best] begins: the headings of the roads for
     *  cars at that node and at every node within [reachM] before or after it, other than the
     *  path's own. Null when a node cannot be read. */
    internal fun roadsNear(es: List<Edge>, best: Int, reachM: Double): List<Double>? {
        if (best <= 0 || best > es.lastIndex) return null
        if (es[best - 1].soft || es[best].soft) return null
        val roads = ArrayList<Double>()
        fun node(k: Int): Boolean { roads += (es[k].branches ?: return false).filter { it.road }.map { it.heading }; return true }
        if (!node(best - 1)) return null
        var k = best - 1; var back = es[k].lengthM
        while (k > 0 && back < reachM) { if (!node(k - 1)) return null; k--; back += es[k].lengthM }
        var f = best; var ahead = es[f].lengthM
        while (f < es.lastIndex && ahead < reachM) { if (!node(f)) return null; f++; ahead += es[f].lengthM }
        return roads
    }

    private class Run(val names: List<String>, val startM: Double, var lenM: Double, var soft: Boolean) {
        val named get() = names.isNotEmpty()
        fun has(n: String) = names.any { it.equals(n, ignoreCase = true) }
        val primary get() = names.firstOrNull { !ROUTE_NUMBER.containsMatchIn(it) && it.any { c -> c.isLetter() } } ?: names.firstOrNull()
    }

    /**
     * [stated] if the path really is on that street after the turn: it starts within a short
     * lead-in (unnamed pieces, junction pieces, stubs under [STUB_M]) and holds [HOLD_M], or half
     * the step when the step is shorter. Otherwise the first street the path stays on for
     * [RENAME_HOLD_M] with nothing but stubs before it; otherwise null (say no name).
     */
    internal fun checkedRoad(stated: String, stepLenM: Double, after: List<Edge>): String? {
        val runs = ArrayList<Run>()
        var acc = 0.0
        for (e in after) {
            val last = runs.lastOrNull()
            val same = last != null && (if (last.named) last.primary?.let { p -> e.names.any { it.equals(p, ignoreCase = true) } } == true else e.names.isEmpty())
            if (same) { last!!.lenM += e.lengthM; last.soft = last.soft && e.soft } else runs += Run(e.names, acc, e.lengthM, e.soft)
            acc += e.lengthM
            if (acc > LOOK_M) break
        }
        val at = runs.indexOfFirst { it.has(stated) }
        if (at >= 0) {
            val lead = runs.subList(0, at)
            val namedLead = lead.filter { it.named }
            // The name has to begin inside this step's first half: a turn onto an unnamed lane
            // that reaches the street 100 m on, at the NEXT turn, is not a turn onto the street.
            // An unnamed turn lane or slip road (a junction piece) may run longer than an unnamed
            // road proper: a 125 m slip onto a boulevard is still the turn onto the boulevard.
            val softLead = lead.all { it.soft }
            val leadOk = runs[at].startM <= minOf(if (softLead) SOFT_LEAD_MAX_M else LEAD_MAX_M, stepLenM * 0.5) &&
                namedLead.all { it.soft || it.lenM <= STUB_M } && namedLead.sumOf { it.lenM } <= NAMED_LEAD_MAX_M
            if (leadOk && runs[at].lenM >= minOf(HOLD_M, stepLenM * 0.5)) return stated
        }
        fun told(out: String?): String? {
            onChanged?.invoke(stated, stepLenM, runs.joinToString(" > ") { "${it.names.joinToString("/").ifEmpty { "-" }}${if (it.soft) "*" else ""} ${it.lenM.toInt()}" }, out)
            return out
        }
        for (r in runs) {
            if (!r.named) continue
            if (r.lenM >= RENAME_HOLD_M && !r.has(stated)) return told(r.primary)
            if (r.lenM > STUB_M) return told(null)
        }
        return told(null)
    }

    /** For the studies: called whenever a stated name is not kept (stated, step length, the
     *  path's runs after the turn, what is said instead). */
    @Volatile internal var onChanged: ((String, Double, String, String?) -> Unit)? = null

    const val EDGE_AT_M = 12.0
    const val EDGE_PAST_M = 40.0
    const val LOOK_M = 300.0
    const val HOLD_M = 20.0
    const val RENAME_HOLD_M = 40.0
    const val STUB_M = 19.0
    const val LEAD_MAX_M = 60.0
    const val SOFT_LEAD_MAX_M = 150.0
    const val NAMED_LEAD_MAX_M = 40.0
    /** Valhalla maneuver types whose name is a street the car turns onto (not a ramp's
     *  destination, a merge, a roundabout or the start). */
    private val TURN_TYPES = setOf(7, 8, 9, 10, 11, 14, 15, 16, 22)
    /** A road that meets the path this close before or after a turn's node makes the turn a
     *  junction ([NameCheck.roadsAt]): the name can change a few meters past the crossing. */
    private const val ROADS_NEAR_M = 20.0

    /** How far a matched route may sit from the line it was matched to, and how much their
     *  lengths may differ. Two drawings of one road differ by a lane or two; another road does not. */
    const val MATCH_OFF_M = 22.0
    const val MATCH_LENGTH_SLACK = 0.06

    /** True when [matched] and [line] are the same path: lengths agree and each stays beside
     *  the other along its whole length (sampled every 30 m, both directions). */
    fun followsLine(matched: List<LatLng>, line: List<LatLng>, offM: Double = MATCH_OFF_M, startSlackM: Double = 0.0, endSlackM: Double = 0.0): Boolean {
        if (matched.size < 2 || line.size < 2) return false
        fun cum(l: List<LatLng>) = DoubleArray(l.size).also { c -> for (i in 1 until l.size) c[i] = c[i - 1] + l[i - 1].distanceTo(l[i]) }
        val cm = cum(matched); val cl = cum(line)
        val lm = cm.last(); val ll = cl.last()
        if (ll <= 0.0 || kotlin.math.abs(lm - ll) > ll * MATCH_LENGTH_SLACK + 30.0 + startSlackM + endSlackM) return false
        // The slack is for the LINE's own ends at the start and end of a trip: a line that begins
        // by circling a parking lot is matched to the street beside it (and the match may go
        // round by the street where the line cuts through the lot), and that is the same trip.
        // Past the slack both have to lie on each other everywhere.
        fun beside(a: List<LatLng>, ca: DoubleArray, b: List<LatLng>, cb: DoubleArray, skipStart: Double = 0.0, skipEnd: Double = 0.0): Boolean {
            val grid = RouteGeometry.SegmentGrid(b, cb)
            var m = skipStart
            while (m <= ca.last() - skipEnd) {
                if (grid.along(app.vela.core.nav.RouteProjection.pointAt(a, ca, m), offM) == null) return false
                m += 30.0
            }
            return true
        }
        return beside(matched, cm, line, cl, startSlackM, endSlackM) && beside(line, cl, matched, cm, startSlackM, endSlackM)
    }

    /** The main trip first, then any alternates. Public for the parser test. */
    fun parse(text: String): List<Route> = parse(text, null)

    /**
     * [check] set = a map match: turn names are checked against the matched edges. [departSaid]
     * false = the path is a piece cut from the middle of a trip, so its own first step ("Drive
     * east on X") is never said to the driver and does not count as having named the road.
     * [car]: a route for a car (costing `auto`), whose same-name slight bends follow [carSlight].
     */
    internal fun parse(text: String, check: NameCheck?, departSaid: Boolean = true, car: Boolean = false): List<Route> {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyList()
        val main = root["trip"]?.jsonObject?.let { parseTrip(it, check, departSaid, car) } ?: return emptyList()
        val alts = root["alternates"]?.jsonArray?.mapNotNull { it.jsonObject["trip"]?.jsonObject?.let { t -> parseTrip(t, car = car) } }.orEmpty()
        return listOf(main) + alts
    }

    private fun parseTrip(trip: JsonObject, check: NameCheck? = null, departSaid: Boolean = true, car: Boolean = false): Route? {
        val legs = trip["legs"]?.jsonArray?.map { it.jsonObject } ?: return null
        if (legs.isEmpty()) return null
        val polyline = ArrayList<LatLng>()
        val raw = ArrayList<Maneuver>()
        legs.forEachIndexed { li, leg ->
            val shape = leg["shape"]?.jsonPrimitive?.contentOrNull?.let { PolylineCodec.decode(it, PRECISION) } ?: return null
            if (shape.size < 2) return null
            // Legs share their joint point; drop the duplicate so the line stays clean.
            polyline.addAll(if (li == 0) shape else shape.drop(1))
            val mans = leg["maneuvers"]?.jsonArray?.map { it.jsonObject } ?: return null
            val steps = mans.map { m ->
                val vType = m["type"]?.jsonPrimitive?.intOrNull ?: 0
                RouteGeometry.RbStep(
                    type = osrmGrammar(vType, null, false).first,
                    bearingBefore = m["bearing_before"]?.jsonPrimitive?.doubleOrNull,
                    bearingAfter = m["bearing_after"]?.jsonPrimitive?.doubleOrNull,
                )
            }
            val geoms = RouteGeometry.roundaboutGeoms(steps)
            var prevRoad: String? = null // the road the path is on, by the map
            var toldRoad: String? = null // the last road a spoken step named to the driver
            mans.forEachIndexed { i, m ->
                val vType = m["type"]?.jsonPrimitive?.intOrNull ?: 0
                // The street AT the turn. When the road changes its name along the step, Valhalla puts
                // the name it starts with in `begin_street_names` and the one it carries on with in
                // `street_names` ("Turn right onto Atlantic Avenue. Continue on Commercial Street"):
                // the instruction has to name the first, or it names a street the driver is not
                // turning onto (found by the naming study, 2026-10-02).
                // At a roundabout the ENTER step carries the roundabout's own name and the exit
                // step the road taken: "take the 1st exit onto <the ring>" named the wrong thing
                // (end-to-end study, 2026-10-02). The enter step reads the exit step's names.
                val exitStep = if (vType == 26) mans.getOrNull(i + 1)?.takeIf { it["type"]?.jsonPrimitive?.intOrNull == 27 } else null
                val nameSrc = exitStep ?: m
                // A road's ID ("CO10000") is no name and no route number (isRouteId).
                val names = (nameSrc["begin_street_names"] ?: nameSrc["street_names"])?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
                    .filterNot { ROUTE_NUMBER.containsMatchIn(it) && app.vela.core.nav.isRouteId(it) }
                // A route number among the names ("US 50" beside "Capital City Freeway") is the
                // shield; the first real name is the road. A road with only a number keeps it.
                // (Not a heritage designation: "US 40 Historic" on a downtown street is on no sign.)
                val statedRef = names.firstOrNull { ROUTE_NUMBER.containsMatchIn(it) && !it.contains("historic", ignoreCase = true) }
                val stated = (names.firstOrNull { !ROUTE_NUMBER.containsMatchIn(it) } ?: names.firstOrNull())?.takeIf { it.isNotBlank() }
                val beginAt = shape.getOrNull(m["begin_shape_index"]?.jsonPrimitive?.intOrNull ?: 0) ?: shape.first()
                val road = if (check != null && stated != null && vType in TURN_TYPES)
                    check.road(stated, beginAt, (m["length"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000.0)
                        .also { check.tally[if (it == null) 2 else if (it == stated) 0 else 1]++ } else stated
                val ref = statedRef?.takeIf { road == stated }
                // The sign at a ramp or exit: its number, and where it says it goes (the route
                // numbers first, then the towns, the open router's "I 5 North: Redding" form).
                val sign = m["sign"]?.jsonObject
                fun texts(key: String) = sign?.get(key)?.jsonArray?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.orEmpty()
                val exitNo = texts("exit_number_elements").firstOrNull()
                val branch = texts("exit_branch_elements"); val toward = texts("exit_toward_elements")
                val dest = when {
                    branch.isNotEmpty() && toward.isNotEmpty() -> branch.joinToString(", ") + ": " + toward.joinToString(", ")
                    branch.isNotEmpty() -> branch.joinToString(", ")
                    toward.isNotEmpty() -> toward.joinToString(", ")
                    else -> null
                }
                val sameRoad = road != null && road == prevRoad
                val before = m["bearing_before"]?.jsonPrimitive?.doubleOrNull
                val after = m["bearing_after"]?.jsonPrimitive?.doubleOrNull
                val (grammar, mod) = when {
                    car && sameRoad && (vType == 9 || vType == 16) -> carSlight(vType, road, beginAt, before, after, check)
                    // From a named street only: a ramp's end (an unnamed step) bending onto a street keeps its turn.
                    car && !sameRoad && road != null && raw.lastOrNull()?.road != null ->
                        carRenameBend(vType, beginAt, before, after, check) ?: osrmGrammar(vType, road, sameRoad)
                    else -> osrmGrammar(vType, road, sameRoad)
                }
                // A straight ramp with no sign is a divided road's link, a rename, as the open
                // router's is (RouteGeometry.rampReclass).
                val type = RouteGeometry.rampReclass(grammar, mod, dest)
                val rbExit = m["roundabout_exit_count"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 && type == "roundabout" }
                // The exit step says the same thing as the enter step ("take the 2nd exit onto X"),
                // like the open router's pair, rather than "Enter the roundabout onto X".
                val rbSaid = rbExit ?: if (vType == 27) mans.getOrNull(i - 1)?.takeIf { it["type"]?.jsonPrimitive?.intOrNull == 26 }
                    ?.get("roundabout_exit_count")?.jsonPrimitive?.intOrNull?.takeIf { it > 0 } else null
                val begin = m["begin_shape_index"]?.jsonPrimitive?.intOrNull ?: 0
                val end = m["end_shape_index"]?.jsonPrimitive?.intOrNull ?: begin
                val at = shape.getOrNull(if (type == "arrive") end else begin) ?: shape.last()
                val side = if (type == "arrive") mod else null
                // A turn that keeps the road the car is on is said without the name: "onto X"
                // tells the driver the street changes, and a street that bends at three
                // junctions read as three new streets of the same name. The road the car is on,
                // for this, is the one the driver was last TOLD: a long road that takes the cross
                // street's name for its last block read "Turn right", bare, at that corner.
                val told = road != null && road == toldRoad
                val firstOfPiece = raw.isEmpty()
                // A keep made of a same-name slight bend ([carSlight]) names the guide sign when it
                // has no exit sign: "Keep right toward Terminal 2".
                val signText = if (dest == null && type == "fork" && car && sameRoad && (vType == 9 || vType == 16)) {
                    val gb = texts("guide_branch_elements"); val gt = texts("guide_toward_elements")
                    when {
                        gb.isNotEmpty() && gt.isNotEmpty() -> gb.joinToString(", ") + ": " + gt.joinToString(", ")
                        gb.isNotEmpty() -> gb.joinToString(", ")
                        gt.isNotEmpty() -> gt.joinToString(", ")
                        else -> null
                    }
                } else dest
                // An Interstate or a named freeway is said by its number (instructionRoad).
                val said = app.vela.core.nav.instructionRoad(road, ref)
                val text = RouteGeometry.osrmPhrase(type, mod, if (told && type == "turn") null else said, signText, exitNo, rbSaid)
                raw += Maneuver(
                    type = RouteGeometry.osrmType(type, mod),
                    instruction = text,
                    instructionNoRoad = RouteGeometry.osrmPhrase(type, mod, null, signText, exitNo, rbSaid),
                    ref = ref,
                    // The exit step carries its entry's number too: the car draws a roundabout
                    // arrow for it, and the number while in the ring.
                    roundaboutExit = rbSaid,
                    side = side,
                    location = at,
                    distanceMeters = (m["length"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000.0,
                    durationSeconds = m["time"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                    road = road,
                    roundabout = geoms.getOrNull(i),
                )
                if (road != null) {
                    prevRoad = road
                    // Not told by a rename with no turn, which the voice does not say, nor by
                    // the first step of a piece cut from mid-trip, which is never said at all,
                    // nor by a ramp or merge that says only its sign ("toward X").
                    val silent = type == "new name" || (type == "continue" && mod == "straight")
                    if (!silent && (departSaid || !firstOfPiece) && (text.contains(road) || (said != null && text.contains(said)))) toldRoad = road
                }
            }
        }
        if (polyline.size < 2) return null
        // Interior legs end with an arrive and begin with a depart; fold those into the previous
        // maneuver so the trip reads continuous and the step lengths keep tiling the polyline,
        // the same rule parseOsrmRoute applies to via boundaries.
        val last = raw.lastIndex
        val folded = mutableListOf<Maneuver>()
        raw.forEachIndexed { i, m ->
            val boundary = (m.type == ManeuverType.DEPART && i != 0) || (m.type == ManeuverType.ARRIVE && i != last)
            if (!boundary) {
                folded += m
            } else if (folded.isNotEmpty() && m.distanceMeters > 0.0) {
                val prev = folded.removeAt(folded.lastIndex)
                folded += RouteGeometry.foldVia(prev, m)
            }
        }
        val maneuvers = RouteGeometry.exitTowardNext(RouteGeometry.stayOnForks(RouteGeometry.foldTurnLanes(polyline, RouteGeometry.rampTurns(RouteGeometry.foldSameRoadMerges(RouteGeometry.foldRenames(RouteGeometry.consolidateExits(folded)))))))
        if (maneuvers.size < 2) return null
        // The steps' own sums, not the trip summary: Valhalla rounds each step to whole meters
        // and the summary separately, and NavEngine locates maneuvers by a prefix sum of steps,
        // so the route's length must be the one the steps tile (a few meters apart otherwise).
        val dist = maneuvers.sumOf { it.distanceMeters }
        // Summed BEFORE consolidateExits: it folds a ramp's follow-up steps into the ramp by distance
        // only, so the folded steps' time would vanish.
        val dur = folded.sumOf { it.durationSeconds }
        return Route(
            source = app.vela.core.model.RouteSource.VALHALLA,
            polyline = polyline,
            legs = listOf(RouteLeg(dist, dur, null, maneuvers)),
            distanceMeters = dist,
            durationSeconds = dur,
            durationInTrafficSeconds = null,
            summary = maneuvers.filter { it.road != null }.maxByOrNull { it.distanceMeters }?.road,
        )
    }

    /**
     * A car route's slight bend (Valhalla type 9 right, 16 left) that keeps the road's name, as
     * OSRM's same-street "continue slight" is judged ([RouteGeometry.curveSaid]): a road the car
     * may enter goes on near straight ahead at the node ([NameCheck.rivalAhead], null when the
     * match has no edges or node data, and on a route with no match at all), or the bend from
     * [before] to [after] is [RouteGeometry.CURVE_QUIET_DEG] or more, or cannot be read: a fork,
     * said as a keep ("Keep left to stay on X" by [RouteGeometry.stayOnForks], or "Keep right
     * toward" the sign when it has one). Otherwise the street's own curve: a silent "new name".
     */
    private fun carSlight(vType: Int, road: String?, at: LatLng, before: Double?, after: Double?, check: NameCheck?): Pair<String, String?> {
        val mod = if (vType == 9) "slight right" else "slight left"
        val bend = if (before != null && after != null) RouteGeometry.bearingDelta(before, after) else null
        val said = RouteGeometry.curveSaid(sameStreet = true, rivalAhead = check?.rivalAhead(at), bendDeg = bend, laneFork = false)
        RouteGeometry.onCurve?.invoke(road, mod, at, said)
        return if (said != null) "fork" to mod else "new name" to "straight"
    }

    /**
     * A car route's bend onto a road of another name that is the road going on, as Google reads it
     * ("Continue onto X", "X turns slightly left and becomes Y"): a silent "new name", or null to
     * keep Valhalla's turn.
     * - A slight bend (types 9, 16) under [RouteGeometry.renameSlightMaxDeg] from [before] to
     *   [after], with no road the car may take going on near straight ahead
     *   ([NameCheck.rivalAhead]). Dial `renameSlightQuiet`.
     * - A turn (types 10, 11, 14, 15) where no other road for cars meets the path, whichever way it
     *   runs, at its node or within [ROADS_NEAR_M] of it ([NameCheck.roadsAt] empty): the road only
     *   bends there. Dial `renameCurveOnly`.
     * A junction that cannot be read keeps the turn, and so does a step from an unnamed one (a
     * ramp's end).
     */
    private fun carRenameBend(vType: Int, at: LatLng, before: Double?, after: Double?, check: NameCheck?): Pair<String, String?>? {
        val quiet = when (vType) {
            9, 16 -> {
                val bend = if (before != null && after != null) RouteGeometry.bearingDelta(before, after) else null
                RouteGeometry.renameSlightQuiet() && bend != null && kotlin.math.abs(bend) < RouteGeometry.renameSlightMaxDeg() &&
                    check?.rivalAhead(at) == false
            }
            10, 11, 14, 15 -> RouteGeometry.renameCurveOnly() && check?.roadsAt(at)?.isEmpty() == true
            else -> false
        }
        return if (quiet) "new name" to "straight" else null
    }

    /**
     * Valhalla maneuver type -> OSRM (type, modifier), the grammar the rest of nav speaks.
     * A slight bend that keeps the road name is Valhalla's "bear left to stay on X": a rename-class
     * non-event, folded silent like OSRM's "new name", never a spoken turn, on a bicycle or foot
     * route. A car route judges it by [carSlight] instead. Numbers per Valhalla's TripDirections
     * maneuver enum.
     */
    internal fun osrmGrammar(vType: Int, road: String?, sameRoad: Boolean): Pair<String, String?> = when (vType) {
        1 -> "depart" to null
        2 -> "depart" to "right"
        3 -> "depart" to "left"
        4 -> "arrive" to null
        5 -> "arrive" to "right"
        6 -> "arrive" to "left"
        7 -> "new name" to "straight"      // becomes
        8 -> "continue" to "straight"
        9 -> if (sameRoad) "new name" to "straight" else "turn" to "slight right"
        10 -> "turn" to "right"
        11 -> "turn" to "sharp right"
        12 -> "turn" to "uturn"            // U-turn right
        13 -> "turn" to "uturn"            // U-turn left
        14 -> "turn" to "sharp left"
        15 -> "turn" to "left"
        16 -> if (sameRoad) "new name" to "straight" else "turn" to "slight left"
        17 -> "on ramp" to "straight"
        18 -> "on ramp" to "right"
        19 -> "on ramp" to "left"
        20 -> "off ramp" to "right"
        21 -> "off ramp" to "left"
        22 -> "continue" to "straight"     // stay straight
        23 -> "fork" to "slight right"
        24 -> "fork" to "slight left"
        25 -> "merge" to null
        26 -> "roundabout" to null
        27 -> "exit roundabout" to null
        37 -> "merge" to "slight right"
        38 -> "merge" to "slight left"
        28 -> "ferry" to null              // boarding a ferry; leaving one (29) is a plain continue
        else -> "continue" to "straight"   // transit, steps, elevators: nothing to steer
    }
}
