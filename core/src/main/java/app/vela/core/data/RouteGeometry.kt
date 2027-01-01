package app.vela.core.data

import app.vela.core.VelaConfig
import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.Lane
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.TrafficSpan
import app.vela.core.model.RoundaboutGeometry
import app.vela.core.model.RouteLeg
import app.vela.core.model.TravelMode
import app.vela.core.model.bearingTo
import app.vela.core.model.distanceTo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The drawn route line.
 *
 * Calibration (2026-06-15) established that Google's `/maps/preview/directions`
 * response carries NO decodable overview polyline — the web client renders the
 * line from vector tiles. So Vela sources the *geometry* from an open router
 * (OSRM, whose geometry is a standard E5 polyline [PolylineCodec] decodes
 * directly) while Google still provides the ETA, live traffic and maneuvers.
 * Same split the offline build will use, just with Valhalla as the engine.
 *
 * NOTE: [OSRM_BASE] is the FOSSGIS community server (fair-use, no key). It hosts
 * a separate backend per travel mode — `routed-car` / `routed-bike` /
 * `routed-foot` — which is why walk/bike get *their own* path-following line and
 * not a car route. (The old router.project-osrm.org demo only had the car
 * profile.) Point it at a self-hosted OSRM/Valhalla before any real release.
 */
object RouteGeometry {
    /** The compiled server; a bundle's `osrmBaseUrl` replaces it ([OpenServiceDials.osrmBase]). */
    internal const val OSRM_BASE = "https://routing.openstreetmap.de"
    /** We ask OSRM for `geometries=polyline6`. The default `polyline` is 1e5-scaled, i.e. a
     *  1.11 m latitude grid — every vertex of a physically straight road snapped to a meter-ish
     *  step, which the nav puck then has to smooth back out (issue #251). Verified supported by
     *  the FOSSGIS community server: same vertex count, same distance, ten times the resolution. */
    private const val OSRM_PRECISION = 6
    // FOSSGIS community server blips on mobile; a miss = nameless Google fallback. The dial
    // `osrmTries` ([OpenServiceDials.osrmTries]) caps every request's tries below it.
    internal const val OSRM_TRIES = 3
    // Max gap (m) between an exit ramp and a following fork/merge for them to count as ONE exit complex
    // (consolidateExits). Generous enough for a long ramp, short enough that a genuine km-away fork isn't folded.
    private const val EXIT_COMPLEX_GAP_M = 500.0
    // Traffic-light landmark guidance (enrichWithLights): lights are marked this far back from the turn, the
    // furthest out a cue is spoken (NavEngine.LIGHT_SPEAK_MAX_M), and must be within LIGHT_SNAP_M of the driven
    // line to count as on-route.
    internal const val LIGHT_APPROACH_M = 800.0
    private const val LIGHT_SNAP_M = 25.0
    // One physical junction is often several OSM nodes (one traffic_signals node per approach/carriageway,
    // ~15-30 m apart) — cluster matched signals within this radius so we count INTERSECTIONS, not nodes.
    private const val LIGHT_CLUSTER_M = 30.0
    /** A signal this close to a railway level crossing on the driven line guards the crossing and is
     *  no junction's light ([enrichWithLights]). A crossing's road signal stands at its stop line, at
     *  least 15 ft (4.6 m) from the nearest rail, so across two or three tracks it is within about
     *  15 m of the crossing's node, a few meters more where the road crosses at a slant. A junction's
     *  own signal is at that junction's stop line, so a junction 25 m or more past the tracks keeps
     *  its light. */
    internal const val CROSSING_SIGNAL_M = 25.0
    // A stop sign the route stops at this far before a turn, or this far past it (a sign on the
    // junction's own node lands either side of the vertex), is the turn's own: a stop line sits
    // a few meters to a lane's width short of the junction's middle.
    internal const val STOP_AT_TURN_M = 30.0
    internal const val STOP_PAST_TURN_M = 5.0
    /** A sign with no known road counts past the turn this far: the radius the map takes for a
     *  junction's own node (`RouteProjection.STOP_JUNCTION_NODE_M`). Such a sign is on the
     *  junction's node or is an all-way stop, and either holds the car too; the route's corner can
     *  sit a few meters off the node, so a tighter limit dropped signs the map draws at the corner.
     *  The `stopNoRoadPastM` dial. */
    internal const val STOP_NO_ROAD_PAST_M = 5.0
    internal fun stopNoRoadPastM(): Double =
        app.vela.core.config.CalibrationStore.latest.tune("stopNoRoadPastM", STOP_NO_ROAD_PAST_M).takeIf { it.isFinite() }?.coerceIn(0.0, STOP_PAST_TURN_M) ?: STOP_NO_ROAD_PAST_M
    private val json = Json { ignoreUnknownKeys = true }

    /** The FOSSGIS OSRM backend for each mode. Transit has none → null geometry. */
    private fun backend(mode: TravelMode): String? = when (mode) {
        TravelMode.DRIVE -> "routed-car"
        TravelMode.BICYCLE -> "routed-bike"
        TravelMode.WALK -> "routed-foot"
        TravelMode.TRANSIT -> null
    }

    /** Path-following polyline for origin→dest in [mode], or null on any failure. */
    fun fetch(http: OkHttpClient, origin: LatLng, dest: LatLng, mode: TravelMode): List<LatLng>? =
        fetchAll(http, origin, dest, mode, alternatives = false).firstOrNull()

    /** Up to a few real road-following geometries (best-first) — OSRM's fastest
     *  plus, when [alternatives] is on, its alternates. Used to give EVERY Google
     *  route a real line (paired by order) instead of letting the non-fastest ones
     *  fall back to a scattered-point guess that doubled back on itself. Empty on
     *  any failure. */
    fun fetchAll(
        http: OkHttpClient,
        origin: LatLng,
        dest: LatLng,
        mode: TravelMode,
        alternatives: Boolean = true,
    ): List<List<LatLng>> = try {
        // The "/driving/" service keyword is fixed in OSRM's URL grammar; the real
        // transport profile is chosen by which backend (routed-car/bike/foot) we hit.
        val backend = backend(mode) ?: return emptyList()
        val url = "${OpenServiceDials.osrmBase()}/$backend/route/v1/driving/" +
            "${origin.lng},${origin.lat};${dest.lng},${dest.lat}" +
            "?overview=full&geometries=polyline6" + if (alternatives) "&alternatives=3" else ""
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", VelaConfig.VELA_UA)
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            json.parseToJsonElement(resp.body?.string().orEmpty())
                .jsonObject["routes"]?.jsonArray
                ?.mapNotNull { it.jsonObject["geometry"]?.jsonPrimitive?.contentOrNull }
                ?.map { PolylineCodec.decode(it, OSRM_PRECISION) }
                ?.filter { it.size >= 2 }
                ?: emptyList()
        }
    } catch (e: Exception) {
        emptyList()
    }

    /** Copy of [route] drawn along [polyline], maneuvers repositioned along it
     *  by cumulative step distance. Google's distances/durations are kept. */
    fun reposition(route: Route, polyline: List<LatLng>): Route {
        if (polyline.size < 2) return route
        // Use the polyline's own length (not the summed step distances) as the
        // denominator so each turn lands at its true cumulative distance — see the
        // note in DirectionsParser.placeManeuvers.
        val total = (0 until polyline.size - 1)
            .sumOf { polyline[it].distanceTo(polyline[it + 1]) }
            .coerceAtLeast(1.0)
        // Place each maneuver at the START of its step (cum BEFORE adding the step's distance) —
        // a maneuver's distanceMeters is the travel AFTER it, the convention placeManeuvers/OSRM
        // use everywhere else. Adding first put every turn one full step LATE along the line
        // (10+ km on a highway step). The final ARRIVE pins to the end of the line.
        var cum = 0.0
        val placed = route.maneuvers.mapIndexed { i, m ->
            val frac = if (i == route.maneuvers.lastIndex) 1.0 else (cum / total).coerceIn(0.0, 1.0)
            cum += m.distanceMeters
            m.copy(location = pointAlong(polyline, frac))
        }
        val legs = route.legs.mapIndexed { i, leg -> if (i == 0) leg.copy(maneuvers = placed) else leg }
        // Limit spans are meters along the old line; the drive samples the new one instead.
        return route.copy(polyline = polyline, legs = legs, limitSpans = emptyList())
    }

    private fun pointAlong(poly: List<LatLng>, frac: Double): LatLng {
        val seg = DoubleArray(poly.size - 1) { poly[it].distanceTo(poly[it + 1]) }
        val target = seg.sum() * frac
        var acc = 0.0
        for (i in seg.indices) {
            if (acc + seg[i] >= target) {
                val f = if (seg[i] == 0.0) 0.0 else (target - acc) / seg[i]
                val a = poly[i]
                val b = poly[i + 1]
                return LatLng(a.lat + (b.lat - a.lat) * f, a.lng + (b.lng - a.lng) * f)
            }
            acc += seg[i]
        }
        return poly.last()
    }

    // --- full open-source routing (PRIMARY turn-by-turn) ----------------------

    /** Complete route(s) for [origin]→[dest] in [mode] from the open router (OSRM `steps=true`):
     *  real road geometry AND every turn, with street names. This is the PRIMARY directions source
     *  — Google's keyless endpoint hands back ABBREVIATED steps for longer routes (a 6-mi route
     *  came back with 2 of ~10 turns), whereas OSRM gives them all. Free-flow duration only (no
     *  traffic — Google is queried separately for the live ETA and overlaid). Empty on any failure
     *  → caller falls back to the Google scrape. */
    fun route(
        http: OkHttpClient,
        origin: LatLng,
        dest: LatLng,
        mode: TravelMode,
        avoidTolls: Boolean = false,
        avoidHighways: Boolean = false,
        avoidFerries: Boolean = false,
        tries: Int = OSRM_TRIES,
        departBearingDeg: Double? = null,
        // Bounded fetches (a mid-drive reroute, issue #557): the per-try call timeout and the
        // stage's overall budget. The defaults keep a planning fetch exactly as it was.
        callTimeoutMs: Long? = null,
        budget: RouteBudget = RouteBudget.NONE,
        onFailure: ((String) -> Unit)? = null,
    ): List<Route> =
        routeOsrm(
            http, listOf(origin, dest), mode, alternatives = true, avoidTolls, avoidHighways, avoidFerries, tries, departBearingDeg,
            callTimeoutMs = callTimeoutMs, budget = budget, onFailure = onFailure,
        )

    /** OSRM forced THROUGH [waypoints] (origin, vias…, dest) — used to follow Google's
     *  traffic-smart path with OSRM's full street-named steps (option 3: traffic-aware routing).
     *  No alternatives (OSRM doesn't return them for multi-waypoint routes). */
    fun routeVia(
        http: OkHttpClient,
        waypoints: List<LatLng>,
        mode: TravelMode,
        avoidTolls: Boolean = false,
        avoidHighways: Boolean = false,
        avoidFerries: Boolean = false,
        departBearingDeg: Double? = null,
        // True only for the traffic SNAP (vias sampled off Google's line, which must sit on the
        // road): a via that snapped far away is refused. A user's STOP is routinely set back
        // from the road (a mall lot, a driveway), so the multi-stop router must not use this.
        strictVias: Boolean = false,
        // Indices into [waypoints] that are the user's REAL stops inside a strict snap (2026-09-21):
        // they are exempt from the snap-distance refusal, because a stop set back in a lot is a
        // stop, while a sampled point that snapped far is the appendix the check exists to catch.
        looseVias: Set<Int> = emptySet(),
        tries: Int = OSRM_TRIES,
        callTimeoutMs: Long? = null,
        budget: RouteBudget = RouteBudget.NONE,
        onFailure: ((String) -> Unit)? = null,
        // The heading the route should have AT each waypoint (same size as [waypoints], null =
        // any). A via on a two-way or divided road otherwise snaps to whichever side is nearer,
        // and the router answers with a U-turn to get back (the spur the shape check refuses).
        waypointBearings: List<Double?>? = null,
    ): List<Route> =
        if (waypoints.size < 2) emptyList()
        else routeOsrm(
            http, waypoints, mode, alternatives = false, avoidTolls, avoidHighways, avoidFerries, tries = tries,
            departBearingDeg = departBearingDeg, strictVias = strictVias, looseVias = looseVias,
            callTimeoutMs = callTimeoutMs, budget = budget, onFailure = onFailure, waypointBearings = waypointBearings,
        )

    /** OSRM's car route for just one turn ([app.vela.core.data.naming.TurnBans]): from [a] heading [ha] to [b] heading
     *  [hb], each end snapped no farther than [app.vela.core.data.naming.TurnBans.PROBE_RADIUS_M]. Null on any failure,
     *  and when no road lies there (OSRM answers NoSegment). */
    internal fun probeTurn(http: OkHttpClient, a: LatLng, ha: Double, b: LatLng, hb: Double, timeoutMs: Long): app.vela.core.data.naming.TurnBans.Probe? = runCatching {
        fun deg(h: Double) = (((h % 360.0) + 360.0) % 360.0).toInt()
        val tol = app.vela.core.data.naming.TurnBans.PROBE_HEADING_TOL_DEG
        val r = app.vela.core.data.naming.TurnBans.PROBE_RADIUS_M.toInt()
        val url = "${OpenServiceDials.osrmBase()}/routed-car/route/v1/driving/${a.lng},${a.lat};${b.lng},${b.lat}" +
            "?overview=full&geometries=polyline$OSRM_PRECISION&steps=false&alternatives=false" +
            "&bearings=${deg(ha)},$tol;${deg(hb)},$tol&radiuses=$r;$r"
        val client = http.newBuilder().callTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS).build()
        client.newCall(Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).build()).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            val route = root["routes"]?.jsonArray?.firstOrNull()?.jsonObject ?: return@use null
            val line = route["geometry"]?.jsonPrimitive?.contentOrNull?.let { PolylineCodec.decode(it, OSRM_PRECISION) }
                ?.takeIf { it.size >= 2 } ?: return@use null
            val snap = root["waypoints"]?.jsonArray?.maxOfOrNull { it.jsonObject["distance"]?.jsonPrimitive?.doubleOrNull ?: 999.0 } ?: 999.0
            app.vela.core.data.naming.TurnBans.Probe(
                line, route["distance"]?.jsonPrimitive?.doubleOrNull ?: return@use null,
                route["duration"]?.jsonPrimitive?.doubleOrNull ?: 0.0, snap,
            )
        }
    }.getOrNull()

    /** OSRM `bearings=` with one entry per waypoint: "<deg>,<tolerance>" where a heading is given,
     *  empty where not. The count must equal the waypoint count or OSRM rejects the request. */
    internal fun waypointBearingsParam(bearings: List<Double?>): String {
        if (bearings.all { it == null }) return ""
        return "&bearings=" + bearings.joinToString(";") { b ->
            if (b == null) "" else "${(((b % 360.0) + 360.0) % 360.0).toInt()},$BEARING_TOLERANCE_DEG"
        }
    }

    /** The heading of [line] where it passes nearest [p] (degrees 0-359), or null for a line too
     *  short to have one. */
    internal fun headingOnLine(line: List<LatLng>, p: LatLng): Double? {
        if (line.size < 2) return null
        val i = line.indices.minByOrNull { line[it].distanceTo(p) } ?: return null
        val a = line[(i - 1).coerceAtLeast(0)]; val b = line[(i + 1).coerceAtMost(line.size - 1)]
        if (a.distanceTo(b) < 1.0) return null
        val dy = b.lat - a.lat
        val dx = (b.lng - a.lng) * kotlin.math.cos(Math.toRadians((a.lat + b.lat) / 2))
        return (Math.toDegrees(kotlin.math.atan2(dx, dy)) + 360.0) % 360.0
    }

    /**
     * OSRM `bearings=`, constraining only the FIRST waypoint to the direction the car is actually
     * pointing (real-drive report, 2026-08-17: after a wrong turn the reroute kept answering "go
     * back the way you came").
     *
     * Unconstrained, a reroute computed a few tens of meters down the wrong road is perfectly
     * entitled to reply with a U-turn - from there, rejoining the old route often IS the fastest
     * path - so the driver is told to turn around, carries on instead, and gets told to turn around
     * again. Pinning the departure heading makes the router answer the question the driver is
     * actually asking: given that I am going THIS way, what now. Google does the same.
     *
     * [TOLERANCE_DEG] either side: wide enough to absorb GPS heading noise and a car mid-turn, narrow
     * enough that a 180 degree answer is excluded. Every later waypoint is left unconstrained (an
     * empty entry) - only the departure is a fact about the car; the stops are just places.
     * Null bearing (stationary, no fix heading) sends nothing at all.
     */
    internal fun departBearingParam(bearingDeg: Double?, waypoints: Int): String {
        if (bearingDeg == null || waypoints < 2) return ""
        val b = ((bearingDeg % 360.0) + 360.0) % 360.0
        return "&bearings=${b.toInt()},$BEARING_TOLERANCE_DEG" + ";".repeat(waypoints - 1)
    }

    internal const val BEARING_TOLERANCE_DEG = 65

    /** How far (m) an interior via may snap from where it was asked before the via route is
     *  refused as unreliable (see routeOsrm). Google's polyline points sit on the carriageway;
     *  a snap beyond this landed on some other road. */
    private const val VIA_SNAP_MAX_M = 40.0

    private fun routeOsrm(
        http: OkHttpClient,
        points: List<LatLng>,
        mode: TravelMode,
        alternatives: Boolean,
        avoidTolls: Boolean = false,
        avoidHighways: Boolean = false,
        avoidFerries: Boolean = false,
        tries: Int = OSRM_TRIES,
        departBearingDeg: Double? = null,
        strictVias: Boolean = false,
        looseVias: Set<Int> = emptySet(),
        callTimeoutMs: Long? = null,
        budget: RouteBudget = RouteBudget.NONE,
        onFailure: ((String) -> Unit)? = null,
        waypointBearings: List<Double?>? = null,
    ): List<Route> {
        val backend = backend(mode) ?: return emptyList()
        val coords = points.joinToString(";") { "${it.lng},${it.lat}" }
        val url = "${OpenServiceDials.osrmBase()}/$backend/route/v1/driving/$coords" +
            "?overview=full&geometries=polyline6&steps=true" +
            (if (alternatives) "&alternatives=3" else "") +
            (waypointBearings?.takeIf { it.size == points.size }
                ?.let { wb -> waypointBearingsParam(listOf(departBearingDeg ?: wb[0]) + wb.drop(1)) }
                ?: departBearingParam(departBearingDeg, points.size)) +
            excludeParam(mode, avoidTolls, avoidHighways, avoidFerries)
        val req = Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).build()
        // The FOSSGIS community OSRM transiently 5xx/429/resets on mobile, and each miss otherwise drops
        // nav to Google's ABBREVIATED (nameless) steps — the "why aren't these street names?" bug. So retry
        // a couple times with a short backoff. A SUCCESSFUL response (even an empty route list = genuine
        // "no route") returns immediately; only transport/5xx failures retry.
        var lastFailure = "no attempt"
        val asks = tries.coerceAtMost(OpenServiceDials.osrmTries())
        repeat(asks) { attempt ->
            // A bounded fetch (issue #557) never starts an attempt it cannot finish, and each
            // attempt gets only what is left: a hung FOSSGIS used to hold a reroute for the shared
            // client's 12 s per try, three times over, before any fallback was asked.
            val left = budget.remainingMs()
            if (!RouteBudget.canTry(left)) {
                onFailure?.invoke("$lastFailure; budget spent after ${budget.elapsedMs()} ms")
                return emptyList()
            }
            val client = RouteBudget.tryTimeoutMs(callTimeoutMs, left)?.let { RouteBudget.bounded(http, it) } ?: http
            try {
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                        // A via that OSRM had to snap far from where it was asked for is the
                        // "appendix": the route runs out to a side road and back, and the puck then
                        // drives that spur while the car goes straight (real drive, 2026-09-06). The
                        // vias are points sampled off Google's own line, so a big snap distance means
                        // the sample landed near a frontage road or ramp, not on the course. Refuse
                        // the whole via route; the caller falls back to the plain route.
                        if (strictVias && points.size > 2) {
                            val wps = body["waypoints"]?.jsonArray
                            val badVia = wps != null && wps.size == points.size && (1 until wps.size - 1).any { i ->
                                i !in looseVias && (wps[i].jsonObject["distance"]?.jsonPrimitive?.doubleOrNull ?: 0.0) > VIA_SNAP_MAX_M
                            }
                            if (badVia) return emptyList()
                        }
                        val routes = body["routes"]?.jsonArray
                        if (routes != null) return routes.mapNotNull { parseOsrmRoute(it.jsonObject) }
                        lastFailure = "reply without routes"
                    }
                    // A 4xx is deterministic (e.g. FOSSGIS answers InvalidValue for exclude=
                    // classes its profile wasn't built with - probed 2026-07-11): retrying can't
                    // help, bail to the fallback chain immediately.
                    if (resp.code in 400..499) {
                        onFailure?.invoke("HTTP ${resp.code}")
                        return emptyList()
                    }
                    // unsuccessful (5xx / 429 rate-limit) — fall through to retry
                    if (!resp.isSuccessful) lastFailure = "HTTP ${resp.code}"
                }
            } catch (e: Exception) {
                // network blip / timeout — fall through to retry
                lastFailure = if (e is java.io.InterruptedIOException) "timeout" else e.javaClass.simpleName
            }
            if (attempt < asks - 1) {
                val backoff = app.vela.core.util.Jitter.around(200L * (attempt + 1), 0.5)
                val after = budget.remainingMs()
                if (after != null && after - backoff < RouteBudget.MIN_TRY_MS) {
                    onFailure?.invoke("$lastFailure x${attempt + 1}; budget spent after ${budget.elapsedMs()} ms")
                    return emptyList()
                }
                runCatching { Thread.sleep(backoff) }
            }
        }
        onFailure?.invoke("$lastFailure x$asks after ${budget.elapsedMs()} ms")
        return emptyList()
    }

    /** True when [OSRM_BASE] honors `exclude=` for toll/motorway. The FOSSGIS community
     *  server does NOT (probed 2026-07-11: InvalidValue - its profiles were built without
     *  excludable classes), and sending the param 400s the WHOLE request, losing the clean
     *  named-turn route too. Flip this on a self-hosted OSRM built with the exclude classes. */
    private const val OSRM_SUPPORTS_EXCLUDE = false

    /** OSRM `exclude=` classes for the avoid toggles (drive only; an unknown class makes
     *  OSRM 400 the whole request). Empty while [OSRM_SUPPORTS_EXCLUDE] is off - the
     *  on-device avoid profiles are the real avoid router until then. */
    private fun excludeParam(mode: TravelMode, avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean): String {
        if (!OSRM_SUPPORTS_EXCLUDE || mode != TravelMode.DRIVE) return ""
        val classes = buildList {
            if (avoidTolls) add("toll")
            if (avoidHighways) add("motorway")
            if (avoidFerries) add("ferry")
        }
        return if (classes.isEmpty()) "" else "&exclude=" + classes.joinToString(",")
    }

    internal fun parseOsrmRoute(r: JsonObject): Route? {
        val poly = r["geometry"]?.jsonPrimitive?.contentOrNull?.let { PolylineCodec.decode(it, OSRM_PRECISION) }
            ?.takeIf { it.size >= 2 } ?: return null
        val dist = r["distance"]?.jsonPrimitive?.doubleOrNull ?: return null
        val dur = r["duration"]?.jsonPrimitive?.doubleOrNull ?: 0.0
        val cum by lazy { app.vela.core.nav.RouteProjection.cumulative(poly) }
        var along = 0.0 // where the step sits on the line: the steps of every leg tile it in order
        // Steps at a node where no other road the car may take meets the route: a rename there is
        // the road's own bend ([bentRenames]).
        val curveOnly = HashSet<LatLng>()
        val straightNodes = HashMap<LatLng, Double>() // [straightBends]
        val raw = (r["legs"]?.jsonArray ?: return null).flatMap { leg ->
            val steps: List<JsonObject> =
                leg.jsonObject["steps"]?.jsonArray?.map { it.jsonObject } ?: emptyList()
            // Roundabout geometry needs BOTH steps of the pair (OSRM splits a roundabout into an
            // enter step and an exit step), so it is filled in a pass over the raw step objects
            // rather than inside osrmStep, which only ever sees one.
            val geoms = roundaboutGeometries(steps)
            steps.mapIndexedNotNull { i, s ->
                val here = along
                along += s["distance"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                val prevRef = app.vela.core.nav.signedRefList(steps.getOrNull(i - 1)?.get("ref")?.jsonPrimitive?.contentOrNull)
                osrmStep(s, geoms[i], prevRef, steps.getOrNull(i - 1)) { cornerAt(poly, cum, here) }
                    ?.let { m -> geoms[i]?.let { m.copy(roundabout = it) } ?: m }
                    ?.also { m ->
                        if (junctionRoads(s["intersections"]?.jsonArray?.firstOrNull()?.jsonObject)?.isEmpty() == true) curveOnly += m.location
                        straightNode(s)?.let { straightNodes[m.location] = it }
                    }
            }
        }
        // A multi-waypoint (via) route splits into legs, inserting a spurious "arrive"+"depart" at
        // each via. Drop those so it reads as one continuous trip — keep only the first DEPART and
        // the final ARRIVE — but FOLD each dropped step's distance into the last kept maneuver:
        // step distances must keep TILING the polyline. NavEngine locates each maneuver by a
        // prefix-sum of step lengths (its wrong-pass protection), and a via-boundary DEPART
        // carries the real via→next-turn travel — on a traffic-snapped route (~12 vias) silently
        // dropping those shifted every later estimate kilometers short.
        val last = raw.lastIndex
        val maneuvers = mutableListOf<Maneuver>()
        raw.forEachIndexed { i, m ->
            val spuriousVia = (m.type == ManeuverType.DEPART && i != 0) ||
                (m.type == ManeuverType.ARRIVE && i != last)
            if (!spuriousVia) {
                maneuvers += m
            } else if (maneuvers.isNotEmpty() && (m.distanceMeters > 0.0 || m.durationSeconds > 0.0)) {
                // Its time too: the remaining-time figure is the sum of the steps ahead, and a
                // via's DEPART carries the minutes from the stop to the next turn (a trip through
                // one stop ran a fifth short, 2026-10-10).
                val prev = maneuvers.removeAt(maneuvers.lastIndex)
                maneuvers += foldVia(prev, m)
            }
        }
        val consolidated = lanesToNextFork(exitTowardNext(stayOnForks(straightBends(poly, foldTurnLanes(poly, rampTurns(foldSameRoadMerges(foldRenames(consolidateExits(bentRenames(poly, maneuvers, curveOnly)))))), straightNodes))))
        maneuvers.clear(); maneuvers.addAll(consolidated)
        if (maneuvers.size < 2) return null
        return Route(
            source = app.vela.core.model.RouteSource.OSRM,
            polyline = poly,
            legs = listOf(RouteLeg(dist, dur, null, maneuvers)),
            distanceMeters = dist,
            durationSeconds = dur,
            durationInTrafficSeconds = null, // filled by the Google traffic overlay
            summary = maneuvers.filter { it.road != null }.maxByOrNull { it.distanceMeters }?.road,
            diverges = r["legs"]?.jsonArray?.flatMap { leg ->
                leg.jsonObject["steps"]?.jsonArray?.flatMap { divergesOf(it.jsonObject) }.orEmpty()
            }.orEmpty(),
            passLanes = r["legs"]?.jsonArray?.flatMap { leg ->
                leg.jsonObject["steps"]?.jsonArray?.flatMap { passLanesOf(it.jsonObject) }.orEmpty()
            }.orEmpty(),
        )
    }

    /**
     * [route] with the side said in each exit that leaves on the other side than exits do in that
     * country ([app.vela.core.nav.DrivingSide]): "Take the exit on the left toward ..." where
     * traffic keeps right. An exit with no side is taken to be on the usual one, and a driver in
     * the outer lanes misses it. Google says the side too, or the lanes, which stand in for it
     * when they are known ([app.vela.core.i18n.NavStrings.useLanesToDo]). An exit Google's reply
     * puts on the usual side near there is left alone, and so is every exit where the country is
     * not known.
     */
    fun farSideExits(route: Route): Route {
        if (app.vela.core.config.CalibrationStore.latest.tune("exitSide", 1.0) < 0.5) return route
        val nav = app.vela.core.i18n.NavStringsRegistry.current()
        val known = HashMap<Pair<Int, Int>, Boolean?>() // one answer per tenth of a degree
        var changed = false
        val legs = route.legs.map { leg ->
            leg.copy(maneuvers = leg.maneuvers.map { m ->
                val left = when (m.type) { ManeuverType.RAMP_LEFT -> true; ManeuverType.RAMP_RIGHT -> false; else -> return@map m }
                val said = nav.exitSide(m.instruction, left)
                if (said == m.instruction) return@map m
                val usualLeft = known.getOrPut((m.location.lat * 10).toInt() to (m.location.lng * 10).toInt()) {
                    app.vela.core.nav.DrivingSide.leftAt?.invoke(m.location)
                } ?: return@map m
                if (left == usualLeft || route.exitSigns.any { it.left == usualLeft && it.at.distanceTo(m.location) <= SIDE_SIGN_M }) return@map m
                changed = true
                m.copy(instruction = said, instructionNoRoad = m.instructionNoRoad?.let { nav.exitSide(it, left) })
            })
        }
        return if (changed) route.copy(legs = legs) else route
    }

    /** One of Google's exits this near a step is the same exit. */
    private const val SIDE_SIGN_M = 60.0

    /**
     * [prev] with a via's dropped step [m] folded in: its length and time, so the steps keep tiling
     * the line, and for a departure, the road it leaves the via on as a name change at the via
     * (with its own name changes after it) where that is not the road [prev] ends on. A stop at a
     * corner left the router's next leg departing on the road round the corner, and dropped with
     * the departure, that road was lost: the step and the road pill kept the road before the stop.
     */
    internal fun foldVia(prev: Maneuver, m: Maneuver): Maneuver {
        val at = prev.distanceMeters
        val (road, ref) = prev.roadAt(at)
        fun key(x: String?) = x?.uppercase()?.filter { it.isLetterOrDigit() }?.takeIf { it.isNotEmpty() }
        val named = !m.road.isNullOrBlank() || !m.ref.isNullOrBlank()
        val same = (!road.isNullOrBlank() && road.equals(m.road, ignoreCase = true)) || (key(ref) != null && key(ref) == key(m.ref)) ||
            (road.isNullOrBlank() && m.road.isNullOrBlank() && key(ref) == key(m.ref))
        val turnsOff = m.type == ManeuverType.DEPART && named && !same
        val after = if (m.type == ManeuverType.DEPART) m.renames.map { it.copy(atMeters = it.atMeters + at) } else emptyList()
        return prev.copy(
            distanceMeters = prev.distanceMeters + m.distanceMeters,
            durationSeconds = prev.durationSeconds + m.durationSeconds,
            renames = prev.renames + (if (turnsOff) listOf(app.vela.core.model.RoadRename(at, m.road, m.ref, m.refHeading)) else emptyList()) + after,
        )
    }

    /**
     * The roads that leave the route's road at the junctions a step passes, after its own (OSRM's
     * `intersections[1..]`): each road other than the ones in and out that the car may enter
     * (`entry`) and that leaves within 90 degrees of straight on, on the side its bearing lies
     * from the road out. An on-ramp joining the freeway points back and cannot be entered, so it
     * is not one. [app.vela.core.model.Diverge.freeway] where the road out is a motorway
     * (`classes`); the FOSSGIS server sends no classes, and there [freewayDiverges] reads the
     * junction's road class from the matcher's road pieces instead.
     */
    internal fun divergesOf(step: JsonObject): List<app.vela.core.model.Diverge> {
        val ixs = step["intersections"]?.jsonArray ?: return emptyList()
        val out = ArrayList<app.vela.core.model.Diverge>()
        for (k in 1 until ixs.size) {
            val ix = ixs[k] as? JsonObject ?: continue
            val motorway = ix["classes"]?.jsonArray?.any { it.jsonPrimitive.contentOrNull == "motorway" } == true
            val loc = ix["location"]?.jsonArray ?: continue
            val lat = loc.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: continue
            val lng = loc.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: continue
            val bearings = ix["bearings"]?.jsonArray?.map { it.jsonPrimitive.doubleOrNull ?: Double.NaN } ?: continue
            val inAt = ix["in"]?.jsonPrimitive?.intOrNull ?: continue
            val outAt = ix["out"]?.jsonPrimitive?.intOrNull ?: continue
            if (inAt !in bearings.indices || outAt !in bearings.indices) continue
            val entry = ix["entry"]?.jsonArray?.map { it.jsonPrimitive.booleanOrNull }
            val ahead = bearings[inAt] + 180.0
            for (b in bearings.indices) {
                if (b == inAt || b == outAt || entry?.getOrNull(b) != true || bearings[b].isNaN()) continue
                if (kotlin.math.abs(bearingDelta(ahead, bearings[b])) >= 90.0) continue
                out += app.vela.core.model.Diverge(LatLng(lat, lng), left = bearingDelta(bearings[outAt], bearings[b]) < 0.0, freeway = motorway)
            }
        }
        return out
    }

    /**
     * [diverges] with each one not yet on a freeway marked as one where the matcher's road piece
     * that begins at its junction, within [reachM], is in Valhalla's `motorway` class ([edges], the
     * pieces under the open route's own line, asked for its turn names: `ValhallaRouter.edges`).
     * Valhalla puts a link between two motorways in that class too, as OSRM's `motorway` class
     * does, and a link to any other road in that road's class. A junction with no piece beginning
     * near it stays as it was. Off ([on], dial `divergeEdges`), only the open router's own classes
     * count. A road piece's class is the road the route stays on there, so a town street's
     * junctions stay off the lane advice.
     */
    internal fun freewayDiverges(
        diverges: List<app.vela.core.model.Diverge>, edges: List<ValhallaRouter.Edge>,
        on: Boolean = divergeEdges(), reachM: Double = divergeEdgeM(),
    ): List<app.vela.core.model.Diverge> {
        if (!on || diverges.all { it.freeway } || edges.none { it.roadClass != null }) return diverges
        // The pieces' starts in cells at least [reachM] across all along the route (sized at its
        // junction farthest from the equator), so a junction's piece is in its own cell or one
        // beside it.
        val farLat = diverges.maxOf { kotlin.math.abs(it.at.lat) }
        val cellLat = reachM / 111_320.0
        val cellLng = reachM / (111_320.0 * kotlin.math.cos(Math.toRadians(farLat)).coerceAtLeast(0.05))
        fun key(i: Long, j: Long) = (i shl 32) xor (j and 0xffffffffL)
        val cells = HashMap<Long, MutableList<Int>>()
        edges.forEachIndexed { k, e ->
            cells.getOrPut(key(kotlin.math.floor(e.begin.lat / cellLat).toLong(), kotlin.math.floor(e.begin.lng / cellLng).toLong())) { ArrayList(1) } += k
        }
        return diverges.map { d ->
            if (d.freeway) return@map d
            val ci = kotlin.math.floor(d.at.lat / cellLat).toLong(); val cj = kotlin.math.floor(d.at.lng / cellLng).toLong()
            var best: ValhallaRouter.Edge? = null; var bestD = reachM
            for (di in -1L..1L) for (dj in -1L..1L) cells[key(ci + di, cj + dj)]?.forEach { k ->
                val dist = edges[k].begin.distanceTo(d.at)
                if (dist <= bestD) { best = edges[k]; bestD = dist }
            }
            if (best?.roadClass == FREEWAY_CLASS) d.copy(freeway = true) else d
        }
    }

    /** Valhalla's `edge.road_class` for a motorway and the links between motorways ([freewayDiverges]). */
    internal const val FREEWAY_CLASS = "motorway"
    /** How far a junction may be from the start of the road piece that leaves it ([freewayDiverges]). */
    const val DIVERGE_EDGE_M = 15.0

    /** Dial `divergeEdges` (on): the matcher's road class marks the open router's freeway
     *  junctions where the router gives none ([freewayDiverges]). */
    internal fun divergeEdges(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("divergeEdges", 1.0) >= 0.5

    /** Dial `divergeEdgeM` ([DIVERGE_EDGE_M], 2 to 50). */
    internal fun divergeEdgeM(): Double =
        app.vela.core.config.CalibrationStore.latest.tune("divergeEdgeM", DIVERGE_EDGE_M).takeIf { it.isFinite() }?.coerceIn(2.0, 50.0) ?: DIVERGE_EDGE_M

    /**
     * The lanes at the junctions step [step] passes through after its own (OSRM's
     * `intersections[1..]`, [ixLanes]), where at least two lanes are given and some go the route's
     * way and some do not. A freeway split the map draws as ramps off a main line that runs
     * straight on has no step, and its lanes are only here.
     */
    internal fun passLanesOf(step: JsonObject): List<app.vela.core.model.PassLanes> {
        val ixs = step["intersections"]?.jsonArray ?: return emptyList()
        val out = ArrayList<app.vela.core.model.PassLanes>()
        for (k in 1 until ixs.size) {
            val ix = ixs[k] as? JsonObject ?: continue
            val lanes = ixLanes(ix)
            if (lanes.size < 2 || lanes.none { it.valid } || lanes.all { it.valid }) continue
            val loc = ix["location"]?.jsonArray ?: continue
            val lat = loc.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: continue
            val lng = loc.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: continue
            out += app.vela.core.model.PassLanes(LatLng(lat, lng), lanes)
        }
        return out
    }

    /** A turn onto a NAMELESS road that a merge onto a named one follows within [RAMP_TURN_MAX_M]
     *  is the turn onto that road's on-ramp: the ramp carries no name or sign in the data, so the
     *  step read as a bare "Turn left" with the freeway only named a step later. It takes the
     *  language's own ramp phrase toward the merge's road ("Take the ramp on the left toward
     *  I 80"); the arrow, the lanes and the nameless spoken form are left alone. */
    internal fun rampTurns(list: List<Maneuver>): List<Maneuver> = list.mapIndexed { i, m ->
        val next = list.getOrNull(i + 1)
        val side = when (m.type) {
            ManeuverType.TURN_LEFT, ManeuverType.SLIGHT_LEFT, ManeuverType.SHARP_LEFT -> "left"
            ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_RIGHT, ManeuverType.SHARP_RIGHT -> "right"
            else -> null
        }
        val toward = next?.takeIf { it.type == ManeuverType.MERGE }?.let { it.ref?.takeIf(String::isNotBlank) ?: it.road?.takeIf(String::isNotBlank) }
        if (side == null || toward == null || !m.road.isNullOrBlank() || !m.ref.isNullOrBlank() || m.distanceMeters > RAMP_TURN_MAX_M) m
        else m.copy(instruction = osrmPhrase("on ramp", side, null, toward, null, null))
    }

    private const val RAMP_TURN_MAX_M = 600.0

    /**
     * A turn split in two by a turn lane mapped as its own way: a short unnamed slight turn where
     * the lane peels off the road, then the turn onto the street, the same way. A real drive heard
     * "Turn slight right, then turn slight right onto" a street for one right turn at a divided
     * corner, four times on the way in. A slip lane that joins the street going straight ("Turn
     * slight right", then "Continue onto" the street 80 m on) is the same turn, and its lane may
     * leave the road at any angle. The pair becomes one turn at the first step's place, where
     * the lane is taken, onto the second step's road, worded "Turn left" or "Turn right" by how far
     * the line turns across both. Only when the first step bends the line [TURN_LANE_PEEL_DEG] or
     * less and runs at most [TURN_LANE_MAX_M], and the line turns [TURN_LANE_MIN_DEG] to
     * [TURN_LANE_MAX_DEG] across the two, so two real turns a block apart stay two. A turn into a
     * nameless way (a driveway, a parking lot) through a median's turn pocket folds the same way,
     * to a plain "Turn left", when the pocket runs at most [TURN_LANE_POCKET_MAX_M] and bends the
     * line at most [TURN_LANE_POCKET_PEEL_DEG]. [poly] is the line the steps tile.
     */
    internal fun foldTurnLanes(poly: List<LatLng>, list: List<Maneuver>): List<Maneuver> {
        if (poly.size < 2 || list.size < 3) return list
        val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
        val along = DoubleArray(list.size)
        for (i in 1 until list.size) along[i] = along[i - 1] + list[i - 1].distanceMeters
        val out = ArrayList<Maneuver>(list.size)
        var i = 0
        while (i < list.size) {
            val b = list.getOrNull(i + 1)
            val one = b?.let { turnLane(poly, cum, list[i], along[i], it, along[i + 1]) }
            if (one != null) { out += one; i += 2; continue }
            val split = if (out.isEmpty()) null else b?.let { splitTurn(poly, cum, list[i], along[i], it, along[i + 1]) }
            if (split != null) {
                // The pair becomes one turn at the second step, where the street begins: the step
                // before it runs on over the connector.
                val a = list[i]
                val prev = out.removeAt(out.lastIndex)
                out += prev.copy(distanceMeters = prev.distanceMeters + a.distanceMeters, durationSeconds = prev.durationSeconds + a.durationSeconds)
                out += split; i += 2; continue
            }
            out += list[i]; i++
        }
        return out
    }

    /**
     * One turn the map splits in two at a curving connector, where a [turnLane] fold does not
     * apply: an unnamed step that leaves the road straight ("Continue"), or a turn onto the
     * connector (unnamed, or named as the next step's road), then the turn or straight onto the
     * street. Russell Boulevard to B
     * Street in Davis bends 77 degrees over 80 m of connector, and came out as "Continue" and
     * "Continue onto B Street", or as "Turn right onto B Street" twice 48 m apart, where Google
     * says "Turn right onto B St" once. Only when the first step runs at most [TURN_LANE_MAX_M] and
     * bends the line at most [TURN_LANE_PEEL_DEG], the line turns [TURN_LANE_MIN_DEG] to
     * [TURN_LANE_MAX_DEG] across both, and any turn the steps name is to that side.
     */
    private fun splitTurn(poly: List<LatLng>, cum: DoubleArray, a: Maneuver, atA: Double, b: Maneuver, atB: Double): Maneuver? {
        val road = (b.road ?: b.ref)?.takeIf { it.isNotBlank() } ?: return null
        val aRoad = (a.road ?: a.ref)?.takeIf { it.isNotBlank() }
        val straight = setOf(ManeuverType.STRAIGHT, ManeuverType.CONTINUE)
        val firstStraight = a.type in straight && aRoad == null
        val firstTurn = a.type in RIGHT_TURNS + LEFT_TURNS && (aRoad == null || aRoad.equals(road, ignoreCase = true))
        if (!firstStraight && !firstTurn) return null
        if (b.type !in RIGHT_TURNS + LEFT_TURNS + straight || a.renames.isNotEmpty()) return null
        // The way out is read past the curve's end: the second step can start mid-curve (B Street
        // at 693 m of a bend that ends at 735 m), where the next 30 m still turn.
        val outFrom = atB + minOf(TURN_LANE_LOOK_M, b.distanceMeters / 2)
        val outTo = atB + minOf(2 * TURN_LANE_LOOK_M, b.distanceMeters - 3.0)
        if (a.distanceMeters > TURN_LANE_MAX_M || atA < TURN_LANE_LOOK_M || outTo - outFrom < 10.0 || outTo > cum.last()) return null
        val before = headingAlong(poly, cum, atA - TURN_LANE_LOOK_M, atA - 3.0)
        val whole = turnDeg(before, headingAlong(poly, cum, outFrom, outTo))
        // The connector leaves the road gently, as a lane does: a first step that bends more is a
        // real turn of its own.
        val peel = turnDeg(before, headingAlong(poly, cum, atA + 3.0, maxOf(atA + 6.0, atB - 3.0)))
        val right = whole > 0
        if (listOf(a.type, b.type).any { (it in RIGHT_TURNS && !right) || (it in LEFT_TURNS && right) }) return null
        val fold = kotlin.math.abs(peel) <= TURN_LANE_PEEL_DEG && kotlin.math.abs(whole) in TURN_LANE_MIN_DEG..TURN_LANE_MAX_DEG
        onTurnLane?.invoke(a, b, peel, whole, fold)
        if (!fold) return null
        val mod = if (right) "right" else "left"
        return b.copy(
            type = if (right) ManeuverType.TURN_RIGHT else ManeuverType.TURN_LEFT,
            instruction = osrmPhrase("turn", mod, road, null, null, null),
            instructionNoRoad = osrmPhrase("turn", mod, null, null, null, null),
            lanes = b.lanes.ifEmpty { a.lanes },
            laneHint = b.laneHint ?: a.laneHint,
        )
    }

    /** The line's heading in degrees between two distances along it (0 north, 90 east). */
    private fun headingAlong(poly: List<LatLng>, cum: DoubleArray, from: Double, to: Double): Double {
        val p = app.vela.core.nav.RouteProjection.pointAt(poly, cum, from)
        val q = app.vela.core.nav.RouteProjection.pointAt(poly, cum, to)
        return Math.toDegrees(kotlin.math.atan2((q.lng - p.lng) * kotlin.math.cos(Math.toRadians(p.lat)), q.lat - p.lat))
    }

    /** The turn from heading [h1] to [h2], -180 to 180, right positive. */
    private fun turnDeg(h1: Double, h2: Double) = ((h2 - h1 + 540.0) % 360.0) - 180.0

    private fun turnLane(poly: List<LatLng>, cum: DoubleArray, a: Maneuver, atA: Double, b: Maneuver, atB: Double): Maneuver? {
        val right = when (a.type) {
            ManeuverType.SLIGHT_RIGHT -> true
            ManeuverType.SLIGHT_LEFT -> false
            else -> return null
        }
        val sameSide = if (right) b.type in RIGHT_TURNS else b.type in LEFT_TURNS
        // A slip lane that joins the street running straight on: the whole turn is in the lane.
        val joins = b.type == ManeuverType.STRAIGHT || b.type == ManeuverType.CONTINUE
        val road = (b.road ?: b.ref)?.takeIf { it.isNotBlank() }
        if (!(sameSide || joins) || !a.road.isNullOrBlank() || !a.ref.isNullOrBlank()) return null
        // A turn into a nameless way (a driveway, a parking lot) folds only from a turn pocket: a
        // short lane that runs beside the road, as one in a median does.
        val pocket = road == null
        if (pocket && (joins || a.distanceMeters > TURN_LANE_POCKET_MAX_M)) return null
        if (a.distanceMeters > TURN_LANE_MAX_M || atA < TURN_LANE_LOOK_M || atB + TURN_LANE_LOOK_M > cum.last()) return null
        fun heading(from: Double, to: Double) = headingAlong(poly, cum, from, to)
        fun turn(h1: Double, h2: Double) = turnDeg(h1, h2)
        val before = heading(atA - TURN_LANE_LOOK_M, atA - 3.0)
        val lane = heading(atA + 3.0, maxOf(atA + 6.0, atB - 3.0))
        val after = heading(atB + 3.0, atB + TURN_LANE_LOOK_M)
        val sign = if (right) 1.0 else -1.0
        val peel = turn(before, lane) * sign
        val whole = turn(before, after) * sign
        val peelMax = if (pocket) TURN_LANE_POCKET_PEEL_DEG else TURN_LANE_PEEL_DEG
        val fold = (joins || peel <= peelMax && peel >= -TURN_LANE_PEEL_DEG / 2) && whole >= TURN_LANE_MIN_DEG && whole <= TURN_LANE_MAX_DEG
        onTurnLane?.invoke(a, b, peel, whole, fold)
        if (!fold) return null
        val mod = if (right) "right" else "left"
        return b.copy(
            type = if (right) ManeuverType.TURN_RIGHT else ManeuverType.TURN_LEFT,
            instruction = osrmPhrase("turn", mod, road, null, null, null),
            instructionNoRoad = osrmPhrase("turn", mod, null, null, null, null),
            location = a.location,
            distanceMeters = a.distanceMeters + b.distanceMeters,
            // The time too, or the remaining time runs short.
            durationSeconds = a.durationSeconds + b.durationSeconds,
            lanes = a.lanes.ifEmpty { b.lanes },
            laneHint = a.laneHint ?: b.laneHint,
            renames = a.renames + b.renames.map { it.copy(atMeters = it.atMeters + a.distanceMeters) },
            lightsBeforeM = a.lightsBeforeM,
        )
    }

    /**
     * A rename where the line turns [RENAME_TURN_DEG] or more is a turn. OSRM marks a rename with a
     * straight or slight modifier read at the node, so a street that curves into another ("L Street
     * becomes 2nd Street" round a 90 degree corner) came out as a silent rename while Google says
     * "Turn left onto 2nd St", and a left from one street onto another read "straight" and went
     * unsaid. Measured on [poly], which the steps tile, as the most the line turns within
     * [RENAME_TURN_REACH_M] of the step. A curve that keeps its name stays silent, and so does a
     * rename at a node no other road meets, whichever way it runs ([curveOnly], from the step's
     * intersection; dial `renameCurveOnly`): there Google writes "X turns left and becomes Y".
     */
    internal fun bentRenames(poly: List<LatLng>, list: List<Maneuver>, curveOnly: Set<LatLng> = emptySet()): List<Maneuver> {
        if (poly.size < 2 || list.size < 3) return list
        val curveQuiet = renameCurveOnly()
        val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
        val total = cum.last()
        var along = 0.0
        return list.mapIndexed { i, m ->
            val here = along
            along += m.distanceMeters
            val prev = list.getOrNull(i - 1)
            val road = m.road ?: m.ref
            if (i == 0 || i == list.lastIndex || m.type != ManeuverType.CONTINUE || road.isNullOrBlank() || prev == null ||
                app.vela.core.model.continueHasGenuineFork(m.lanes) || here < RENAME_TURN_REACH_M || here > total - RENAME_TURN_REACH_M ||
                road.equals(prev.road ?: prev.ref, ignoreCase = true)) return@mapIndexed m
            // No other road meets it there: the road bends and takes another name, which Google
            // writes "X turns left and becomes Y" and does not say as a turn.
            // A ramp's end (an unnamed step before) keeps its turn.
            if (curveQuiet && m.location in curveOnly && (prev.road ?: prev.ref) != null) return@mapIndexed m
            val bend = cornerAt(poly, cum, here) ?: return@mapIndexed m
            if (kotlin.math.abs(bend) < RENAME_TURN_DEG) return@mapIndexed m
            val sharp = kotlin.math.abs(bend) >= RENAME_SHARP_DEG
            val mod = (if (sharp) "sharp " else "") + if (bend > 0) "right" else "left"
            m.copy(
                type = osrmType("turn", mod),
                instruction = osrmPhrase("turn", mod, road, null, null, null),
                instructionNoRoad = osrmPhrase("turn", mod, null, null, null, null),
            )
        }
    }

    /**
     * A turn OSRM calls straight, where the line turns [straightBendDeg] degrees or more at the
     * step ([cornerAt]), is a turn to that side: "Turn slight left onto" a street, not "Continue
     * onto" it. OSRM reads the angle at the node itself and calls up to 40 degrees straight at some
     * junctions, and 10 at a corner whose bend starts a few meters on. Slight under [TURN_DEG],
     * sharp from [SHARP_TURN_DEG]. [nodes] is how far OSRM's own bearings turn at each such step,
     * by its place: a step with none is left alone, and so is one where they turn to the other
     * side. Run after [foldTurnLanes], which takes a straight second half of a split turn.
     */
    internal fun straightBends(poly: List<LatLng>, list: List<Maneuver>, nodes: Map<LatLng, Double>): List<Maneuver> {
        if (poly.size < 2 || nodes.isEmpty() || !straightBend()) return list
        val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
        val least = straightBendDeg()
        var along = 0.0
        return list.map { m ->
            val here = along
            along += m.distanceMeters
            val node = if (m.type == ManeuverType.STRAIGHT) nodes[m.location] else null
            val bend = (if (node != null) cornerAt(poly, cum, here) else null) ?: return@map m
            if (kotlin.math.abs(bend) < least || node!! * bend < 0) return@map m
            val side = if (bend > 0) "right" else "left"
            val mod = when {
                kotlin.math.abs(bend) >= SHARP_TURN_DEG -> "sharp $side"
                kotlin.math.abs(bend) >= TURN_DEG -> side
                else -> "slight $side"
            }
            m.copy(
                type = osrmType("turn", mod),
                instruction = osrmPhrase("turn", mod, m.road, null, null, null),
                instructionNoRoad = osrmPhrase("turn", mod, null, null, null, null),
            )
        }
    }

    /** From this many degrees a turn is said without "slight" ([straightBends], `LineNamer.classify`). */
    const val TURN_DEG = 55.0
    /** Google words a corner where the line turns 27 degrees or more as a turn, and one of 19 or
     *  less as "Continue onto", or gives it no step. */
    const val STRAIGHT_BEND_DEG = 25.0

    private fun isFerry(s: JsonObject): Boolean = s["mode"]?.jsonPrimitive?.contentOrNull == "ferry" ||
        s["intersections"]?.jsonArray?.any { i -> i.jsonObject["classes"]?.jsonArray?.any { it.jsonPrimitive.contentOrNull == "ferry" } == true } == true

    /** How far OSRM's own bearings turn at step [s] when it is a "turn" or "end of road" it calls
     *  straight, else null. */
    private fun straightNode(s: JsonObject): Double? {
        val man = s["maneuver"]?.jsonObject ?: return null
        val type = man["type"]?.jsonPrimitive?.contentOrNull
        if ((type != "turn" && type != "end of road") || man["modifier"]?.jsonPrimitive?.contentOrNull != "straight" || isFerry(s)) return null
        val before = man["bearing_before"]?.jsonPrimitive?.doubleOrNull ?: return 0.0
        val after = man["bearing_after"]?.jsonPrimitive?.doubleOrNull ?: return 0.0
        return bearingDelta(before, after)
    }

    /** The most the line turns within [RENAME_TURN_REACH_M] of [at] meters along it, signed
     *  ([app.vela.core.nav.StepAudit.bendAt]), or null that close to either end of the line. */
    private fun cornerAt(poly: List<LatLng>, cum: DoubleArray, at: Double): Double? {
        if (poly.size < 2 || at < RENAME_TURN_REACH_M || at > cum.last() - RENAME_TURN_REACH_M) return null
        var bend = 0.0
        var o = -RENAME_TURN_REACH_M
        while (o <= RENAME_TURN_REACH_M) {
            val b = app.vela.core.nav.StepAudit.bendAt(poly, cum, at + o)
            if (kotlin.math.abs(b) > kotlin.math.abs(bend)) bend = b
            o += 10.0
        }
        return bend
    }

    /** How far a rename's corner must turn the line to be said as a turn (degrees). */
    /** A turn is said "sharp" from this many degrees of turn, whichever router made the step
     *  ([sharpMod], `ObfRouteEngine.spokenType`, `LineNamer.classify`, [bentRenames]). OSRM and
     *  OsmAnd call a turn sharp from 120. Google, on 75 fixture trips (San Francisco, Sacramento,
     *  Davis), said "Turn" at 14 of 15 turns between 115 and 140 degrees, and "Turn" at all 7
     *  corners OSRM called sharp. */
    const val SHARP_TURN_DEG = 135.0
    const val RENAME_TURN_DEG = 60.0
    private const val RENAME_SHARP_DEG = SHARP_TURN_DEG
    /** The corner is read this close to the rename's node. A road that changes its name and then
     *  curves (an underpass ramping onto a parkway, the bend 30 m on) is not a turn. */
    private const val RENAME_TURN_REACH_M = 10.0

    private val RIGHT_TURNS = setOf(ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_RIGHT, ManeuverType.SHARP_RIGHT)
    private val LEFT_TURNS = setOf(ManeuverType.TURN_LEFT, ManeuverType.SLIGHT_LEFT, ManeuverType.SHARP_LEFT)

    /** Desk studies only (NamingStudyTest): every pair [foldTurnLanes] measures, with the lane's
     *  bend, the turn across both, and whether it folded. */
    @Volatile internal var onTurnLane: ((first: Maneuver, second: Maneuver, peelDeg: Double, wholeDeg: Double, folded: Boolean) -> Unit)? = null

    /** The lane before the turn is at most this long. */
    const val TURN_LANE_MAX_M = 120.0
    /** The lane leaves the road at no more than this angle (degrees). */
    const val TURN_LANE_PEEL_DEG = 45.0
    /** Across both steps the line turns at least this far, and at most [TURN_LANE_MAX_DEG]. */
    const val TURN_LANE_MIN_DEG = 60.0
    const val TURN_LANE_MAX_DEG = 135.0
    /** A turn pocket before a turn into a nameless way is at most this long... */
    const val TURN_LANE_POCKET_MAX_M = 90.0
    /** ...and leaves the road at no more than this angle (degrees). */
    const val TURN_LANE_POCKET_PEEL_DEG = 25.0
    /** The headings are read over this much line before the first step and after the second. */
    private const val TURN_LANE_LOOK_M = 30.0

    /** Fold the MERGE steps of an EXIT / interchange complex into the step before them. OSRM splits
     *  leaving a highway into a ramp step plus trailing fork/merge steps. A merge is no decision, so a
     *  ramp's or a fork's IMMEDIATELY-following, SHORT-gapped merges are folded into it: its instruction
     *  is kept and the distances and times SUMMED, so the step lengths still tile the polyline (NavEngine
     *  locates each maneuver by a prefix-sum of step distances). A fork on the ramp is where the ramp
     *  splits and is kept as its own step ("Keep left toward ..."): folded, the exit was said and the
     *  split never was. One close to the ramp rides on the ramp's line ("Take exit 18, then keep left",
     *  NavEngine.chainedNext). The complex stops at the first real turn / next ramp / continue / arrive,
     *  and at a > [EXIT_COMPLEX_GAP_M] gap. */
    internal fun consolidateExits(list: List<Maneuver>): List<Maneuver> {
        val out = mutableListOf<Maneuver>()
        val isFork = { m: Maneuver -> m.type == ManeuverType.FORK_LEFT || m.type == ManeuverType.FORK_RIGHT }
        var i = 0
        var inComplex = false
        while (i < list.size) {
            var m = list[i]
            // A bare turn (no road, no ref) just past the start of a ramp is where the ramp splits,
            // inside a loop ramp's curve: "Turn right" there read as a turn off the ramp. It is
            // a fork of the same side ("Keep right").
            val prev = out.lastOrNull()
            if (prev != null && (prev.type == ManeuverType.RAMP_LEFT || prev.type == ManeuverType.RAMP_RIGHT) &&
                prev.distanceMeters < RAMP_SPLIT_MAX_M && m.road.isNullOrBlank() && m.ref.isNullOrBlank()
            ) {
                val left = when (m.type) {
                    ManeuverType.TURN_LEFT, ManeuverType.SLIGHT_LEFT, ManeuverType.SHARP_LEFT -> true
                    ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_RIGHT, ManeuverType.SHARP_RIGHT -> false
                    else -> null
                }
                if (left != null) {
                    val keep = osrmPhrase("fork", if (left) "left" else "right", null, null, null, null)
                    m = m.copy(type = if (left) ManeuverType.FORK_LEFT else ManeuverType.FORK_RIGHT, instruction = keep, instructionNoRoad = keep)
                }
            }
            val isRamp = m.type == ManeuverType.RAMP_LEFT || m.type == ManeuverType.RAMP_RIGHT
            if (!isRamp && !(inComplex && isFork(m))) {
                inComplex = false
                out += m
                i++
                continue
            }
            var j = i + 1
            var folded = m.distanceMeters
            var foldedS = m.durationSeconds // the time too, or the remaining time runs short
            while (j < list.size && list[j].type == ManeuverType.MERGE && list[j - 1].distanceMeters < EXIT_COMPLEX_GAP_M) {
                folded += list[j].distanceMeters
                foldedS += list[j].durationSeconds
                j++
            }
            val merged = list.subList(i + 1, j).lastOrNull { it.instruction.isNotBlank() }
            // The shared ramp's sign often lists BOTH directions of the target highway ("99 North,
            // 99 South" - one onramp splitting later). The fork just after it is the branch actually
            // taken, so its instruction disambiguates: the ramp's line drops the not-taken direction
            // (voice + shield chips both read it, user 2026-07-16).
            val branch = if (!isRamp) null else run {
                var k = i + 1
                var found: Maneuver? = null
                while (k < list.size && (isFork(list[k]) || list[k].type == ManeuverType.MERGE) && list[k - 1].distanceMeters < EXIT_COMPLEX_GAP_M) {
                    if (list[k].instruction.isNotBlank()) found = list[k]
                    k++
                }
                found
            }
            val hint = branch ?: merged
            // A bare "Take the exit" (no number, no sign) is a ramp with nothing to say where it
            // goes: the road it leads to sat on the fork or merge after it, said once the car was
            // already on the ramp. It becomes "Take the ramp toward" that road.
            val bareTo = if (isRamp && isBareExit(m.instruction)) hint?.let { it.ref?.takeIf(String::isNotBlank) ?: it.road?.takeIf(String::isNotBlank) } else null
            val rampLine = bareTo?.let { osrmPhrase("on ramp", null, null, it, null, null) }
            out += m.copy(
                distanceMeters = folded,
                durationSeconds = foldedS,
                instruction = rampLine ?: disambiguateDest(m.instruction, hint?.instruction),
                // The nameless twin gets the same surgery, or with spoken street names off the
                // voice would go back to announcing BOTH directions of the split (issue #596).
                instructionNoRoad = rampLine ?: m.instructionNoRoad?.let { disambiguateDest(it, hint?.instruction) },
                lanes = m.lanes.ifEmpty { merged?.lanes.orEmpty() },
                laneHint = m.laneHint ?: merged?.laneHint,
                // The road ENTERED by a folded merge is the merge's (a ramp is nameless/ref-less):
                // without it the bottom bar's highway shield never appeared on the freeway past a
                // folded on-ramp (device 2026-07-17).
                road = m.road ?: merged?.road,
                ref = m.ref ?: merged?.ref,
            )
            inComplex = folded < EXIT_COMPLEX_GAP_M
            i = j
        }
        return foldRepeatedExits(out)
    }

    /** A ramp step that says what the ramp step before it said (the same exit number or sign, on
     *  the same side, within [REPEATED_EXIT_MAX_M]) is the same exit: OpenStreetMap can sign the
     *  exit lane and the ramp past it alike, and the map matcher then says the exit twice, 400 m
     *  apart. It folds into the first, which keeps its place and takes the second's length and
     *  time. The road the second leads to is the road the exit leads to: the first takes it when it
     *  has none, and its renames follow. A bare ramp line is never folded: two of them can be two
     *  ramps. */
    internal fun foldRepeatedExits(list: List<Maneuver>): List<Maneuver> {
        val out = mutableListOf<Maneuver>()
        for (m in list) {
            val prev = out.lastOrNull()
            val ramp = m.type == ManeuverType.RAMP_LEFT || m.type == ManeuverType.RAMP_RIGHT
            val signed = m.instruction.any(Char::isDigit) || m.instruction.contains(" toward ")
            if (ramp && signed && prev != null && prev.type == m.type && prev.distanceMeters <= REPEATED_EXIT_MAX_M &&
                prev.instruction.equals(m.instruction, ignoreCase = true)
            ) {
                val named = prev.road != null || prev.ref != null
                out[out.lastIndex] = prev.copy(
                    distanceMeters = prev.distanceMeters + m.distanceMeters,
                    durationSeconds = prev.durationSeconds + m.durationSeconds,
                    road = if (named) prev.road else m.road,
                    ref = if (named) prev.ref else m.ref,
                    refHeading = if (named) prev.refHeading else m.refHeading,
                    renames = prev.renames + (if (named && (m.road != prev.road || m.ref != prev.ref) && (m.road != null || m.ref != null))
                        listOf(app.vela.core.model.RoadRename(prev.distanceMeters, m.road, m.ref, m.refHeading)) else emptyList()) +
                        m.renames.map { it.copy(atMeters = it.atMeters + prev.distanceMeters) },
                )
            } else {
                out += m
            }
        }
        return out
    }

    /** The farthest a repeated exit sign is from the first ([foldRepeatedExits]). */
    const val REPEATED_EXIT_MAX_M = 1000.0

    /** A bare turn this soon after a ramp starts is the ramp splitting ([consolidateExits]). */
    private const val RAMP_SPLIT_MAX_M = 200.0

    /** The language's exit phrase with no number and no sign ("Take the exit"). */
    private fun isBareExit(instruction: String): Boolean =
        listOf(null, "right", "left", "slight right", "slight left").any { instruction == osrmPhrase("off ramp", it, null, null, null, null) }

    /**
     * Drop the not-taken direction from a ramp's sign, with the folded branch's instruction
     * ([branch]) as the tiebreak. Only the sign after the language's marker is read
     * ([app.vela.core.i18n.NavStrings.signDestination]); a language without one keeps its text,
     * and the words before the sign always stay. It acts when the sign's routes name two
     * directions of one route and the branch names exactly one of them. A branch whose own sign
     * names that direction gives the ramp its sign, towns included: the towns after the ramp's
     * colon go with either direction and cannot be told apart. A branch with no sign of its own
     * keeps the taken direction's routes and drops the towns. Anything else leaves the
     * instruction as it is.
     */
    internal fun disambiguateDest(ramp: String, branch: String?): String {
        if (branch.isNullOrBlank()) return ramp
        val nav = app.vela.core.i18n.NavStringsRegistry.current()
        val mine = nav.signDestination(ramp)?.takeIf { ramp.endsWith(it) } ?: return ramp
        val head = ramp.substring(0, ramp.length - mine.length)
        fun routesOf(dest: String) = dest.substringBefore(':').split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val parts = routesOf(mine)
        val ways = parts.map(::signWay)
        val twoWay = ways.filterNotNull().groupBy({ it.first }, { it.second }).filterValues { it.toSet().size >= 2 }.keys
        if (twoWay.isEmpty()) return ramp
        val said = signWords(branch)
        val taken = ways.filterNotNull().filter { w -> w.first in twoWay && said.windowed(w.third.size).any { it == w.third } }
            .map { it.first to it.second }.toSet()
        if (taken.isEmpty() || taken.groupBy { it.first }.values.any { it.size != 1 }) return ramp
        val theirs = nav.signDestination(branch)
        if (theirs != null && routesOf(theirs).mapNotNull(::signWay).any { (it.first to it.second) in taken }) return head + theirs
        val decided = taken.map { it.first }.toSet()
        val kept = parts.filterIndexed { k, _ -> ways[k].let { w -> w == null || w.first !in decided || (w.first to w.second) in taken } }
        return head + kept.joinToString(", ")
    }

    /** A sign part that is a route and a direction ("I 5 North", "I-5 N", "99 South"): the route
     *  as its folded letters and digits, the direction's letter, and the part's words with the
     *  direction as its letter, for finding the same route and direction in other text. Null for a
     *  town or a route with no direction. */
    private fun signWay(part: String): Triple<String, String, List<String>>? {
        val w = signWords(part)
        if (w.size < 2) return null
        val letter = w.last().takeIf { it in COMPASS_LETTERS } ?: return null
        val route = w.dropLast(1)
        if (route.none { t -> t.any { it.isDigit() } }) return null
        return Triple(route.joinToString(""), letter.uppercase(), w)
    }
    /** [text]'s words, lowercased, with a compass word as its letter ("North" is "n"). */
    private fun signWords(text: String): List<String> =
        text.lowercase().split(NOT_SIGN_WORD).filter { it.isNotEmpty() }.map { COMPASS_AS_LETTER[it] ?: it }
    private val NOT_SIGN_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val COMPASS_AS_LETTER = mapOf("north" to "n", "south" to "s", "east" to "e", "west" to "w")
    private val COMPASS_LETTERS = setOf("n", "s", "e", "w")

    /** A road name or ref folded for comparison: "I 5", "I-5" and "i5" are one road. */
    private fun roadKey(s: String?): String? =
        s?.lowercase()?.filter { it.isLetterOrDigit() }?.takeIf { it.isNotEmpty() }

    /** "toward I 80 West: Davis" -> the destination text after the last "toward", lowercased. */
    private val TOWARD = Regex("""\btoward\s+(.+)$""", RegexOption.IGNORE_CASE)

    /**
     * Fold a MERGE onto the road the driver is already on into the PRECEDING maneuver (silent, its
     * length added so the steps still tile the line). "Already on" = the road or ref the earlier
     * steps entered (renames included) is the merge's, or the step before pointed TOWARD it and has
     * run more than [EXIT_COMPLEX_GAP_M] since: you have been on that road a while. A router reads
     * a lane joining the freeway (an express-lane exit) as a merge onto the freeway; 12 km after
     * the real merge, the banner said "Merge onto" the freeway it had been on the whole time (real
     * drive 2026-10-02). The merge at the end of a ramp, just after its fork, is kept.
     */
    internal fun foldSameRoadMerges(list: List<Maneuver>): List<Maneuver> {
        val out = mutableListOf<Maneuver>()
        var onRoads = emptySet<String>()
        for (m in list) {
            val targets = setOfNotNull(roadKey(m.ref), roadKey(m.road))
            val prev = out.lastOrNull()
            val sameRoad = m.type == ManeuverType.MERGE && prev != null && targets.isNotEmpty() && (
                targets.any { it in onRoads } ||
                    (prev.distanceMeters > EXIT_COMPLEX_GAP_M && TOWARD.find(prev.instruction)?.groupValues?.get(1)
                        ?.let { dest -> val d = roadKey(dest).orEmpty(); targets.any { d.startsWith(it) } } == true)
                )
            if (sameRoad && prev != null) {
                out[out.lastIndex] = prev.copy(
                    distanceMeters = prev.distanceMeters + m.distanceMeters,
                    durationSeconds = prev.durationSeconds + m.durationSeconds,
                    road = prev.road ?: m.road,
                    ref = prev.ref ?: m.ref,
                    refHeading = if (prev.ref != null) prev.refHeading else m.refHeading,
                    renames = prev.renames + m.renames.map { it.copy(atMeters = it.atMeters + prev.distanceMeters) },
                )
                onRoads = onRoads + targets
                continue
            }
            out += m
            val entered = setOfNotNull(roadKey(m.ref), roadKey(m.road)) +
                m.renames.flatMap { listOfNotNull(roadKey(it.ref), roadKey(it.road)) }
            onRoads = entered
        }
        return out
    }

    /** Fold a pure-rename CONTINUE into the PRECEDING maneuver so it never becomes its own banner card / step.
     *  OSRM emits a `continue`/`new name` step wherever the road merely renames under you ("Olive Dr
     *  becomes Richards Blvd") — NavEngine already SILENCES its voice, but it still surfaced as a "Continue
     *  onto X" card, which reads as noise when there's no decision to make (Google shows nothing there, just
     *  the next real turn — user 2026-07-06). Drop it and add its distance/time to the previous step so the
     *  step lengths still tile the polyline (NavEngine locates each maneuver by a prefix-sum of step
     *  distances). A CONTINUE that is a GENUINE fork (lanes show an off-lane that also goes straight, "use the
     *  left 2 lanes to stay on I-80") is KEPT — it's a real decision and IS spoken. Never folds the first
     *  maneuver. STRAIGHT (a junction straight-through, a real intersection) is left alone; one that keeps
     *  the route number arrives here as a CONTINUE already (sameRouteReclass). */
    /** A fork or keep whose sign's first route is the road the car is already on says so: "Keep
     *  left to stay on I 80 West". Read as "toward I 80 West" it sounded like a road to join, not
     *  the one being driven. The road the car is on is the one the step before it ends on (its last
     *  rename). A fork or keep with no sign onto that road ([stayOnKeep]) and a ramp onto it
     *  ([stayOnRamp]) say the same. Run by each router on its own steps, by LineNamer on the tile
     *  steps and by HybridRoute.stitch on the stitched list, where the step before can come from
     *  another source. A step that already says "stay on" is left as it is, so a second run changes
     *  nothing. Languages without a "stay on" line keep their text. */
    internal fun stayOnForks(list: List<Maneuver>): List<Maneuver> {
        val nav = app.vela.core.i18n.NavStringsRegistry.current()
        return list.mapIndexed { i, m ->
            val ramp = m.type == ManeuverType.RAMP_LEFT || m.type == ManeuverType.RAMP_RIGHT
            if (i == 0 || (m.type !in STAY_ON_TYPES && !ramp) || saysStayOn(nav, m.instruction)) return@mapIndexed m
            val prev = list[i - 1]
            val (name, ref) = prev.roadAt(prev.distanceMeters)
            if (name.isNullOrBlank() && ref.isNullOrBlank()) return@mapIndexed m
            // By route and the words after its number: "I 80 West" is I 80, "I 80 Business" is not.
            val on = listOfNotNull(ref, name).flatMap { it.split(';', '/') }
                .mapNotNull { app.vela.core.nav.routeKeyWithRest(it) }.toSet()
            val first = nav.signParts(m.instruction).firstOrNull { app.vela.core.nav.routeKey(it) != null }
            val out = when {
                ramp -> stayOnRamp(m, ref, name, first, nav)
                first != null -> if (app.vela.core.nav.routeKeyWithRest(first) in on) nav.stayOn(m.instruction, first)?.let { m.copy(instruction = it) } else null
                else -> stayOnKeep(m, ref, name, nav)
            } ?: return@mapIndexed m
            onStayOn?.invoke(m, out)
            out
        }
    }
    private val STAY_ON_TYPES = setOf(
        ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT, ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT,
    )

    /** Whether [text] already says "stay on" in the language's own words ([NavStrings.stayOn]). */
    private fun saysStayOn(nav: app.vela.core.i18n.NavStrings, text: String): Boolean {
        val t = nav.stayOn("\u0001", "\u0002") ?: return false
        val mid = t.substringAfter('\u0001', "").substringBefore('\u0002', "")
        return mid.isNotBlank() && mid in text
    }

    /**
     * The road [m] enters, as it is to be said, when it is the road the car is on ([onRef] and
     * [onName], the end of the step before). The road entered is the one [m]'s line names, its
     * road; a step with none enters no known road. Its ref is not read on its own: the tile namer
     * gives an exit the ref of the highway it leaves ("Take the exit onto Mace Boulevard" off I 80
     * carries I 80). By route number when both have one, the road against [onRef], [onName] and
     * each part of them, with the same words after the number ("I 80 West" is I 80, "I 80
     * Business" is not), and [m]'s ref is said when it is that route, else its road. Else by name
     * ([roadKey]: case and punctuation aside), and the name is said, or the number of an Interstate
     * or a named freeway as every other line says it ([app.vela.core.nav.instructionRoad]). Null
     * for another road, or one not known.
     */
    private fun enteredSame(m: Maneuver, onRef: String?, onName: String?): String? {
        fun parts(s: String?) = s.orEmpty().split(';', '/').map { it.trim() }.filter { it.isNotEmpty() }
        fun key(s: String) = app.vela.core.nav.routeKeyWithRest(s)
        val name = m.road?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val onRoutes = (listOfNotNull(onName?.trim()) + parts(onRef) + parts(onName)).mapNotNull(::key).toSet()
        val route = key(name)
        if (onRoutes.isNotEmpty() && route != null) {
            if (route !in onRoutes) return null
            return parts(m.ref).firstOrNull { key(it) == route } ?: name
        }
        if (roadKey(name)?.equals(roadKey(onName)) != true) return null
        // The same road by name, known by its number ([signedByNumber]): the number both have.
        val number = parts(m.ref).firstOrNull { r -> key(r)?.let { it in parts(onRef).mapNotNull(::key) } == true }
        return app.vela.core.nav.instructionRoad(name, number)
    }

    /**
     * [stayOnForks] for ramp [m], a route leaving its own through lanes by a ramp. Said as a ramp
     * ("Take the ramp on the left onto I 80") it named the road being driven as one to join. When
     * the road it enters is the car's ([enteredSame]) it becomes a keep, "Keep left to stay on
     * I 80", with a keep's type (the car screen's keep, a fork's lane rule) and "Keep left" as its
     * form without the street. The route said is the sign's first route ([sign]) when there is one,
     * else the ramp's road, with the direction either gives. A numbered exit keeps its number and
     * type: "Take exit 52 to stay on I 80". A nameless ramp enters the road of the merge
     * [consolidateExits] folded into it. A ramp whose sign does not name the road first keeps its
     * words. Null for no change.
     */
    private fun stayOnRamp(m: Maneuver, onRef: String?, onName: String?, sign: String?, nav: app.vela.core.i18n.NavStrings): Maneuver? {
        val signed = nav.signParts(m.instruction).isNotEmpty()
        val road = enteredSame(m, onRef, onName) ?: return null
        if (signed && (sign == null || app.vela.core.nav.routeKeyWithRest(sign) != app.vela.core.nav.routeKeyWithRest(road))) return null
        val route = sign ?: road
        if (app.vela.core.nav.ExitLabel.of(m.instruction) != null) {
            val head = m.instructionNoRoad ?: return null
            return nav.stayOn(head, route)?.let { m.copy(instruction = it) }
        }
        val left = m.type == ManeuverType.RAMP_LEFT
        val keep = osrmPhrase("fork", if (left) "left" else "right", null, null, null, null)
        val said = nav.stayOn(keep, route) ?: return null
        return m.copy(type = if (left) ManeuverType.KEEP_LEFT else ManeuverType.KEEP_RIGHT, instruction = said, instructionNoRoad = keep)
    }

    /**
     * [stayOnForks] for a fork or keep [m] with no sign, said "Keep right onto" a road: when that
     * road is the car's ([enteredSame]) it is "Keep right to stay on" it. A tile-named link off a
     * freeway and back onto it, and a router's fork with no sign, read as joining the road being
     * driven. Only the language's plain fork line onto the step's road is rewritten; the type and
     * the form without the street stay. Null for no change.
     */
    private fun stayOnKeep(m: Maneuver, onRef: String?, onName: String?, nav: app.vela.core.i18n.NavStrings): Maneuver? {
        val side = if (m.type == ManeuverType.FORK_LEFT || m.type == ManeuverType.KEEP_LEFT) "left" else "right"
        val roads = listOfNotNull(m.road, m.ref, app.vela.core.nav.instructionRoad(m.road, m.ref)).distinct()
        val plain = roads.any { r -> listOf(side, "slight $side", "sharp $side").any { m.instruction == osrmPhrase("fork", it, r, null, null, null) } }
        if (!plain) return null
        val road = enteredSame(m, onRef, onName) ?: return null
        return nav.stayOn(osrmPhrase("fork", side, null, null, null, null), road)?.let { m.copy(instruction = it) }
    }

    /** Study hook: each step [stayOnForks] rewrote, before and after. */
    @Volatile internal var onStayOn: ((before: Maneuver, after: Maneuver) -> Unit)? = null

    /**
     * An exit or fork whose sign names both directions of one route ("Take exit 4A toward I 5
     * North, I 5 South: Redding, Los Angeles") takes the sign of the fork right after it on the
     * ramp when that one names a single direction of the same route ("Keep slight left toward I 5
     * North: Redding"): the card, the step list, the "Then" line and the voice then name the way
     * the route goes, as Google's do. The fork must start within [BOTH_WAYS_FORK_M] of the exit.
     * Languages without a sign marker keep their text.
     */
    internal fun exitTowardNext(list: List<Maneuver>): List<Maneuver> {
        val nav = app.vela.core.i18n.NavStringsRegistry.current()
        val steps = list
        return steps.mapIndexed { i, m ->
            val next = steps.getOrNull(i + 1) ?: return@mapIndexed m
            if (m.type !in BOTH_WAYS_TYPES || next.type !in BOTH_WAYS_TYPES || m.distanceMeters > BOTH_WAYS_FORK_M) return@mapIndexed m
            val mine = nav.signDestination(m.instruction) ?: return@mapIndexed m
            val theirs = nav.signDestination(next.instruction) ?: return@mapIndexed m
            val ways = nav.signParts(m.instruction).mapNotNull(::routeWay)
            val bothWays = ways.groupBy({ it.first }, { it.second }).filterValues { w -> w.filter { it.isNotEmpty() }.toSet().size >= 2 }.keys
            if (bothWays.isEmpty()) return@mapIndexed m
            val nextWays = nav.signParts(next.instruction).mapNotNull(::routeWay)
            val taken = nextWays.filter { it.first in bothWays && it.second.isNotEmpty() }
            if (taken.isEmpty() || taken.map { it.second }.toSet().size != 1) return@mapIndexed m
            fun swap(text: String?): String? = text?.let { t ->
                if (t.endsWith(mine)) t.substring(0, t.length - mine.length) + theirs else t
            }
            onExitToward?.invoke(m, next, swap(m.instruction)!!)
            m.copy(instruction = swap(m.instruction)!!, instructionNoRoad = swap(m.instructionNoRoad))
        }
    }

    /** A sign part's route and the words after its number ("I 5 North" to (I, 5) and "north"). */
    private fun routeWay(part: String): Pair<Pair<String, String>, String>? {
        val key = app.vela.core.nav.routeKey(part) ?: return null
        val way = part.trim().replace(ROUTE_NUMBER_LEAD, "").trim().lowercase()
        return key to way
    }

    /**
     * A fork or keep on an exit's ramp that only follows the exit's own sign is part of the exit,
     * as Google's steps have it: the exit, ramp, fork or keep [m] is signed toward one direction of
     * a route ("Take the exit toward I 5 South: Stockton, Pocket Rd"), and the fork or keep after it,
     * [EXIT_COMPLEX_GAP_M] to [BOTH_WAYS_FORK_M] on, is signed toward that route the same way and
     * names nothing the exit's sign did not ("Keep left toward I 5 South: Stockton"). The fork is
     * dropped and its length, time and renames go to the exit, with a rename onto the fork's road
     * where it differs, so the steps still tile the line. It stays when it is a choice: its sign
     * names places only (one of the exit's places, as Google says too), a route the exit did not
     * name, or one the exit named both ways ([exitTowardNext] takes that sign), or not every route
     * the exit named (it picks between them), when it has an exit number of its own, or says it
     * stays on the road. One under [EXIT_COMPLEX_GAP_M] stays too:
     * it rides on the exit's line and its lanes narrow the exit's ([lanesToNextFork]). Languages
     * without a sign marker keep every step.
     *
     * The signs cannot tell such a fork from one Google says ("use the middle lane to take the
     * ramp" at a ramp split signed like the exit), so only a fork Google's own steps pass over is
     * folded: [googleSilent] is asked for each fork's index in [list], and a route with no Google
     * steps folds nothing (`HybridRoute.stitch` is the one caller).
     */
    internal fun foldSignedForks(list: List<Maneuver>, googleSilent: (Int) -> Boolean): List<Maneuver> {
        val nav = app.vela.core.i18n.NavStringsRegistry.current()
        fun items(sign: String) = sign.split(':', ',', ';', '/').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        fun follows(m: Maneuver, f: Maneuver): Boolean {
            if (m.type !in BOTH_WAYS_TYPES || f.type !in STAY_ON_TYPES) return false
            if (m.distanceMeters < EXIT_COMPLEX_GAP_M || m.distanceMeters > BOTH_WAYS_FORK_M) return false
            if (app.vela.core.nav.ExitLabel.of(f.instruction) != null || saysStayOn(nav, f.instruction)) return false
            val mine = nav.signDestination(m.instruction) ?: return false
            val theirs = nav.signDestination(f.instruction) ?: return false
            val ways = nav.signParts(m.instruction).mapNotNull(::routeWay)
            val forkWays = nav.signParts(f.instruction).mapNotNull(::routeWay)
            if (forkWays.isEmpty()) return false
            // The same routes: a fork toward one of two routes the exit served picks between them.
            if (ways.map { it.first }.toSet() != forkWays.map { it.first }.toSet()) return false
            for ((route, way) in forkWays) {
                if (way.isEmpty() || ways.filter { it.first == route }.map { it.second }.toSet() != setOf(way)) return false
            }
            return items(mine).containsAll(items(theirs))
        }
        val out = ArrayList<Maneuver>(list.size)
        for ((i, f) in list.withIndex()) {
            val m = out.lastOrNull()
            if (m == null || !follows(m, f) || !googleSilent(i)) { out += f; continue }
            onSignedFork?.invoke(m, f)
            out[out.lastIndex] = foldFork(m, f)
        }
        return out
    }

    /** [m] with the fork [f] after it folded in: its length, time and renames, and a rename onto
     *  the fork's road where that is not the road [m] ends on, so the steps still tile the line. */
    private fun foldFork(m: Maneuver, f: Maneuver): Maneuver {
        val (road, ref) = m.roadAt(m.distanceMeters)
        val onto = if ((f.road != null || f.ref != null) && (f.road != road || f.ref != ref)) {
            listOf(app.vela.core.model.RoadRename(m.distanceMeters, f.road, f.ref, f.refHeading))
        } else emptyList()
        return m.copy(
            distanceMeters = m.distanceMeters + f.distanceMeters,
            durationSeconds = m.durationSeconds + f.durationSeconds,
            renames = m.renames + onto + f.renames.map { it.copy(atMeters = it.atMeters + m.distanceMeters) },
        )
    }

    /**
     * [route] without the forks and keeps the car only drives on through: Google's own steps have
     * none there and the route's way is the road going on. The open router gives a step wherever a
     * road leaves ("Keep left" where one lane exits right), and said, it sounds like a move to make.
     *
     * Google has none: no point of its steps ([Route.stepPoints]) within [forkQuietM] along the line
     * that is nearer to the fork than to another step. A route with no Google steps keeps every fork.
     * The road goes on: every lane there goes the route's way, or more than half do and the router's
     * bearings do not say the route bends off ([Maneuver.runsOn]), or, with no lanes, the bearings
     * say it runs straight on. A fork with an exit number stays, and so does one whose lanes narrow
     * the lanes of the step before it ([lanesToNextFork]).
     *
     * The road that leaves there goes into [Route.diverges], so the lanes for a later exit wait
     * until it is passed.
     */
    fun foldPassedForks(route: Route): Route {
        if (route.stepPoints.isEmpty() || route.polyline.size < 2 || app.vela.core.config.CalibrationStore.latest.tune("forkQuiet", 1.0) < 0.5) return route
        fun goesOn(m: Maneuver): Boolean = when {
            m.type !in STAY_ON_TYPES || app.vela.core.nav.ExitLabel.of(m.instruction) != null -> false
            m.lanes.isEmpty() -> m.runsOn == true
            m.lanes.all { it.valid } -> true
            else -> m.lanes.count { it.valid } * 2 > m.lanes.size && m.runsOn != false
        }
        if (route.maneuvers.none(::goesOn)) return route
        val grid = SegmentGrid(route.polyline, app.vela.core.nav.RouteProjection.cumulative(route.polyline))
        val google = route.stepPoints.mapNotNull { grid.along(it, FORK_ON_LINE_M) }.ifEmpty { return route }
        val steps = route.maneuvers.map { grid.along(it.location, FORK_ON_LINE_M) }
        val placed = steps.filterNotNull()
        val reach = app.vela.core.config.CalibrationStore.latest.tune("forkQuietM", FORK_QUIET_M).coerceIn(100.0, 1_000.0)
        fun googleSaysIt(at: Double) = google.any { g ->
            val d = kotlin.math.abs(g - at)
            d <= reach && placed.none { kotlin.math.abs(g - it) < d }
        }
        val passed = ArrayList<app.vela.core.model.Diverge>()
        var k = 0
        val legs = route.legs.map { leg ->
            val out = ArrayList<Maneuver>(leg.maneuvers.size)
            for (m in leg.maneuvers) {
                val at = steps[k++]
                val prev = out.lastOrNull()
                val narrows = prev != null && prev.distanceMeters < EXIT_COMPLEX_GAP_M && prev.lanes.any { it.awayFromNext }
                if (prev == null || at == null || narrows || !goesOn(m) || googleSaysIt(at)) { out += m; continue }
                onPassedFork?.invoke(prev, m)
                out[out.lastIndex] = foldFork(prev, m)
                val leavesLeft = laneSideOf(m.type) == app.vela.core.model.LaneSide.RIGHT
                if (route.diverges.none { it.freeway && it.left == leavesLeft && it.at.distanceTo(m.location) <= FORK_ON_LINE_M }) {
                    passed += app.vela.core.model.Diverge(m.location, left = leavesLeft)
                }
            }
            if (out.size == leg.maneuvers.size) leg else leg.copy(maneuvers = out)
        }
        return if (legs.indices.all { legs[it] === route.legs[it] }) route else route.copy(legs = legs, diverges = route.diverges + passed)
    }

    /** How near a fork one of Google's steps is the fork's own ([foldPassedForks]): the window an
     *  exit of Google's is matched to a step in (`HybridRoute`). */
    private const val FORK_QUIET_M = 400.0
    private const val FORK_ON_LINE_M = 40.0

    /** Study hook: each fork [foldPassedForks] dropped, and the step it went into. */
    @Volatile internal var onPassedFork: ((before: Maneuver, fork: Maneuver) -> Unit)? = null

    /** Study hook: each fork [foldSignedForks] folded into the exit before it. */
    @Volatile internal var onSignedFork: ((exit: Maneuver, fork: Maneuver) -> Unit)? = null

    /** Study hook: each exit [exitTowardNext] rewrote, the step that gave the sign, and the new text. */
    @Volatile internal var onExitToward: ((exit: Maneuver, next: Maneuver, rewritten: String) -> Unit)? = null
    private val BOTH_WAYS_TYPES = STAY_ON_TYPES + setOf(ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT)
    /** A sign part's route and number ("I 5", "I-80", "US 50"), ahead of its direction words. */
    private val ROUTE_NUMBER_LEAD = Regex("""^\S+[\s-]*\d{1,4}[A-Za-z]?\b""")
    /** How far along an exit the fork that picks its direction may come: a ramp to both ways of
     *  a route splits well within this (exit 4A's fork on the US 50 fixture is 322 m in). */
    private const val BOTH_WAYS_FORK_M = 2000.0

    /**
     * An exit, fork or keep followed under [EXIT_COMPLEX_GAP_M] (500 m) on by a fork or keep to
     * the same side keeps only the lanes that lead to that fork's lanes. The card, the car screen
     * and the voice all read [Lane.valid], so they agree: "Use the right lane to take exit 10".
     *
     * The data has no lane connections, so lanes are matched by position from that side: the
     * first step's usable lanes, counted from it, run on into the fork's lanes in the same order.
     * The first step keeps as many of its usable lanes, nearest that side, as the fork has usable
     * lanes, less one for each lane the road gains between the two steps (a gained lane may begin
     * on that side and push the first step's lanes away from it), and never fewer than one. Each
     * kept lane then leads to the fork's lanes wherever the road gains or loses a lane; when none
     * would, the lane nearest the side is still the closest to them.
     *
     * Nothing changes when the next step goes the other way, when either step has no lane advice
     * of its own (one lane, no usable lane, every lane usable, or usable lanes apart), when the
     * fork's usable lanes are not at its own side, or when the first step's are at the far edge.
     * 500 m is the gap within which [consolidateExits] counts a ramp and the fork after it as one
     * exit, and the furthest the voice calls a next step soon (`NavEngine.THEN_SOON_M`): about
     * 30 s at a ramp's 60 km/h. A fork further on gets its own lines, with its lanes, after the
     * first step, with road left to move over on.
     *
     * A U-turn keeps only the lanes it can be made from ([uturnLanes]), marked the same way.
     *
     * Steps are taken from the last, so a fork that keeps fewer lanes for the fork after it
     * passes that back. A dropped lane is marked [Lane.awayFromNext], and each run starts from
     * the router's own flags, so the pass can run again after steps are stitched or moved.
     */
    internal fun lanesToNextFork(list: List<Maneuver>): List<Maneuver> {
        if (list.none { it.lanes.isNotEmpty() }) return list
        val out = list.toMutableList()
        for (i in out.indices.reversed()) {
            val m = out[i]
            if (m.lanes.isEmpty()) continue
            val own = if (m.lanes.none { it.awayFromNext }) m.lanes
            else m.lanes.map { if (it.awayFromNext) it.copy(valid = true, awayFromNext = false) else it }
            val next = out.getOrNull(i + 1)
            val kept = if (m.type == ManeuverType.UTURN) uturnLanes(own) else next?.let { lanesToward(m.type, m.distanceMeters, own, it) }
            if (kept != null && next != null) onLanesToNext?.invoke(m.copy(lanes = own), next, kept)
            val lanes = kept ?: own
            if (lanes != m.lanes) out[i] = m.copy(lanes = lanes)
        }
        return out
    }

    /** The lanes [own] of a U-turn with only the ones it is made from: those with a U-turn arrow when
     *  some usable lane has one, else the one at the edge. OSRM marks every lane with an arrow that
     *  way ("use the left 2 lanes" beside a through-and-left lane), and only the edge lane can turn
     *  back. Null when that changes nothing. Dial `uturnLane`. */
    internal fun uturnLanes(own: List<Lane>, on: Boolean = app.vela.core.config.CalibrationStore.latest.tune("uturnLane", 1.0) >= 0.5): List<Lane>? {
        if (!on) return null
        val g = app.vela.core.model.laneGuidance(own)
        val usable = own.indices.filter { own[it].valid }
        if (usable.size < 2) return null
        val marked = usable.filter { "uturn" in own[it].indications }
        val keep = when {
            marked.isNotEmpty() -> marked
            g?.side == app.vela.core.model.LaneSide.LEFT -> usable.take(1)
            g?.side == app.vela.core.model.LaneSide.RIGHT -> usable.takeLast(1)
            else -> return null
        }
        if (keep.size == usable.size) return null
        return own.mapIndexed { k, l -> if (l.valid && k !in keep) l.copy(valid = false, awayFromNext = true) else l }
    }

    /** [route] with [lanesToNextFork] run on each leg; the same object when nothing changes. */
    internal fun lanesToNextFork(route: Route): Route {
        val legs = route.legs.map { leg -> lanesToNextFork(leg.maneuvers).let { if (it == leg.maneuvers) leg else leg.copy(maneuvers = it) } }
        return if (legs.indices.all { legs[it] === route.legs[it] }) route else route.copy(legs = legs)
    }

    /** The lanes [own] of a step of [type], [gapM] meters before [next], keeping only those that
     *  lead to [next]'s usable lanes ([lanesToNextFork]); null when the rule does not apply or
     *  keeps every usable lane. */
    private fun lanesToward(type: ManeuverType, gapM: Double, own: List<Lane>, next: Maneuver): List<Lane>? {
        if (type !in BOTH_WAYS_TYPES || next.type !in STAY_ON_TYPES || gapM >= EXIT_COMPLEX_GAP_M) return null
        val side = laneSideOf(type) ?: return null
        if (laneSideOf(next.type) != side) return null
        val mine = app.vela.core.model.laneGuidance(own) ?: return null
        val theirs = app.vela.core.model.laneGuidance(next.lanes) ?: return null
        val far = if (side == app.vela.core.model.LaneSide.RIGHT) app.vela.core.model.LaneSide.LEFT else app.vela.core.model.LaneSide.RIGHT
        if (theirs.side != side || mine.side == far) return null
        val usable = own.indices.filter { own[it].valid }
        val gained = (next.lanes.size - usable.size).coerceAtLeast(0)
        val keep = (theirs.count - gained).coerceAtLeast(1)
        if (keep >= usable.size) return null
        val kept = (if (side == app.vela.core.model.LaneSide.RIGHT) usable.takeLast(keep) else usable.take(keep)).toSet()
        return own.mapIndexed { k, l -> if (l.valid && k !in kept) l.copy(valid = false, awayFromNext = true) else l }
    }

    private fun laneSideOf(type: ManeuverType): app.vela.core.model.LaneSide? = when {
        type.name.endsWith("RIGHT") -> app.vela.core.model.LaneSide.RIGHT
        type.name.endsWith("LEFT") -> app.vela.core.model.LaneSide.LEFT
        else -> null
    }

    /** Study hook: each step [lanesToNextFork] kept fewer lanes on (with the router's lanes), the
     *  fork after it, and the lanes kept. */
    @Volatile internal var onLanesToNext: ((step: Maneuver, next: Maneuver, kept: List<Lane>) -> Unit)? = null


    internal fun foldRenames(list: List<Maneuver>): List<Maneuver> {
        val out = mutableListOf<Maneuver>()
        for (m in list) {
            val redundant = m.type == ManeuverType.CONTINUE &&
                !app.vela.core.model.continueHasGenuineFork(m.lanes)
            if (redundant && out.isNotEmpty()) {
                val prev = out.removeAt(out.lastIndex)
                // The rename is silent on the banner and the voice, but the road you are ON did
                // change its name at this point of the leg: keep that so the current-road pill
                // and shield follow it (real drive 2026-09-13: the pill stuck on the old name for
                // a mile because the leg only ever knew the road the turn entered).
                val renamed = if (m.road.isNullOrBlank() && m.ref.isNullOrBlank()) prev.renames
                    else prev.renames + app.vela.core.model.RoadRename(prev.distanceMeters, m.road, m.ref)
                out += prev.copy(
                    distanceMeters = prev.distanceMeters + m.distanceMeters,
                    durationSeconds = prev.durationSeconds + m.durationSeconds,
                    renames = renamed,
                )
            } else {
                out += m
            }
        }
        return out
    }

    /** How far from where the step lengths put a step its vertex is looked for ([enrichWithLights]),
     *  and how near that vertex must be to the step's point, in meters. */
    private const val STEP_PLACE_WINDOW_M = 150.0
    private const val STEP_PLACE_OFF_M = 30.0

    /** The turns a traffic-light or stop-sign cue is for: plain and sharp lefts and rights. */
    private val LIGHT_TURNS = setOf(ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT)

    /**
     * Mark the traffic lights and stop signs on the approach to each plain turn, for the spoken
     * landmark cues ("Go past this light, then turn left onto 5th Avenue", "At the light, ...",
     * "At the stop sign, ..."). Only surface-street left and right turns, sharp ones too (not
     * ramps, forks, merges, roundabouts or continues), and only what is within [LIGHT_APPROACH_M]
     * before the turn.
     *
     * Lights: [signals] within [LIGHT_SNAP_M] of the driven line (a light on a parallel street does
     * not count), one per junction ([LIGHT_CLUSTER_M]), as `Maneuver.lightsBeforeM`. A signal
     * within [LIGHT_CLUSTER_M] of the turn is the turn's own and sets `Maneuver.lightAtTurn`. Any
     * other signal within [CROSSING_SIGNAL_M] of a railway level crossing ([crossings]) on the
     * driven line guards the crossing and is not counted: a crossing's signal just before the
     * turn's junction read "Go past this light, then at the next one, turn right".
     *
     * Stop signs: the [stops] the route stops at, by the map's rule for a stop sign on the route
     * (`RouteProjection.stopIsOnRoute`: on the line, its road running the way the car comes in),
     * one per junction, as `Maneuver.stopsBeforeM`. One within [STOP_AT_TURN_M] before the turn,
     * or [STOP_PAST_TURN_M] past it (a sign on the junction's own node), sets
     * `Maneuver.stopAtTurn`. The sign holding the street the route turns onto sits past the turn
     * on a road across the approach, and is left out.
     *
     * The instruction text is left alone: the engine adds the clause when it speaks
     * (`NavEngine.lightCue`). The route itself comes back when no turn gains either.
     */
    fun enrichWithLights(route: Route, signals: List<LatLng>, stops: List<TrafficControl> = emptyList(), crossings: List<LatLng> = emptyList()): Route {
        val poly = route.polyline
        if ((signals.isEmpty() && stops.isEmpty()) || poly.size < 2) return route
        val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
        // The level crossings on the driven line.
        val onLine = if (crossings.isEmpty() || signals.isEmpty()) emptyList() else
            crossings.filter { app.vela.core.nav.RouteProjection.alongMeters(poly, cum, it, LIGHT_SNAP_M) != null }
        // Each step's vertex: the nearest one to its point within [STEP_PLACE_WINDOW_M] of where
        // the step lengths put it (scaled to the line's length), so a route that comes back along
        // the same road (out and back) finds each step on its own pass. Nothing that near: the
        // nearest vertex on the whole line.
        val stepSum = route.legs.sumOf { l -> l.maneuvers.sumOf { it.distanceMeters } }
        val scale = if (stepSum > 0.0) cum.last() / stepSum else 1.0
        fun nearestIdx(p: LatLng, expectM: Double): Int {
            var best = -1; var bd = Double.MAX_VALUE
            for (i in poly.indices) {
                if (kotlin.math.abs(cum[i] - expectM) > STEP_PLACE_WINDOW_M) continue
                val d = poly[i].distanceTo(p); if (d < bd) { bd = d; best = i }
            }
            if (best >= 0 && bd <= STEP_PLACE_OFF_M) return best
            best = 0; bd = Double.MAX_VALUE
            for (i in poly.indices) { val d = poly[i].distanceTo(p); if (d < bd) { bd = d; best = i } }
            return best
        }
        var marked = false
        val words = app.vela.core.i18n.NavStringsRegistry.current()
        val lotWords = setOf(words.intoLot(true), words.intoLot(false))
        var before = 0.0
        val legs = route.legs.map { leg ->
            val idx = leg.maneuvers.map { m -> nearestIdx(m.location, before * scale).also { before += m.distanceMeters } }
            // The turn into a parking lot (ParkingLotTurn.wordDestination) and every turn after it
            // take no stop sign: a sign by the entrance or between the aisles holds the lot's own
            // traffic, and Google's voice says none there.
            val lotFrom = leg.maneuvers.indexOfFirst { it.instruction in lotWords }.takeIf { it >= 0 } ?: Int.MAX_VALUE
            val newMans = leg.maneuvers.mapIndexed { i, m ->
                if (i == 0 || m.type !in LIGHT_TURNS) return@mapIndexed m
                val toIdx = idx[i]; val fromIdx = idx[i - 1]
                if (toIdx <= fromIdx) return@mapIndexed m
                // Walk BACK from the turn along the line up to LIGHT_APPROACH_M: each approach
                // point with its distance before the turn.
                val approach = ArrayList<Pair<LatLng, Double>>()
                var acc = 0.0; var k = toIdx
                while (k > fromIdx && acc < LIGHT_APPROACH_M) { approach.add(poly[k] to acc); acc += poly[k].distanceTo(poly[k - 1]); k-- }
                // A signal belonging to the turn's OWN junction is the one you're turning at, not one you
                // "pass" first. Exclude any signal within LIGHT_CLUSTER_M of the turn vertex, the SAME
                // radius the clustering below treats as one physical junction (one signal per approach can
                // sit 25-30 m before the junction-center vertex, so LIGHT_SNAP_M=25 was too tight and let
                // the turn's own light through). LIGHT_SNAP_M stays the on-the-driven-line snap tolerance.
                val turnPt = poly[toIdx]
                // The step before's corner: a light or stop sign there is that turn's, not this
                // one's, when the two corners are close (a lot entrance just round a corner).
                val prevPt = poly[fromIdx]
                // Cluster the matched nodes: OSM maps one traffic_signals node per approach/carriageway at a
                // junction, so counting raw nodes would say "pass 2 lights" for one physical intersection.
                val clusters = ArrayList<Pair<LatLng, Double>>()
                var atTurn = false
                for (s in signals) {
                    if (prevPt.distanceTo(s) < LIGHT_CLUSTER_M) continue
                    if (turnPt.distanceTo(s) < LIGHT_CLUSTER_M) { atTurn = true; continue }
                    if (onLine.any { it.distanceTo(s) < CROSSING_SIGNAL_M }) continue
                    val (at, before) = approach.minByOrNull { it.first.distanceTo(s) } ?: continue
                    if (at.distanceTo(s) >= LIGHT_SNAP_M) continue
                    if (clusters.none { it.first.distanceTo(s) < LIGHT_CLUSTER_M }) clusters.add(s to before)
                }
                var stopsBefore = emptyList<Double>()
                var stopAtTurn = false
                // At the step's own point on the line, which can lie between two vertices: measured
                // from the nearest vertex, a sign on the corner read as past it and was left out.
                val turnAlong = if (stops.isEmpty()) 0.0 else {
                    val lo = maxOf(fromIdx, toIdx - 1); val up = minOf(poly.size - 1, toIdx + 1)
                    app.vela.core.nav.RouteProjection.alongMeters(poly.subList(lo, up + 1), cum.copyOfRange(lo, up + 1), m.location, STEP_PLACE_OFF_M) ?: cum[toIdx]
                }
                // From STOP_AT_TURN_M past the step before: a sign just past a corner the car has
                // turned at holds the traffic coming the other way, or is that corner's.
                val fromAlong = if (stops.isEmpty()) 0.0 else maxOf(cum[fromIdx] + STOP_AT_TURN_M, turnAlong - LIGHT_APPROACH_M)
                if (stops.isNotEmpty() && fromAlong < turnAlong + STOP_PAST_TURN_M) {
                    // Projected onto this step's stretch and a little past the turn only, so a
                    // later stretch of the same line passing nearby cannot claim the sign. The whole
                    // stretch, so a sign outside the window lands outside it instead of on its end.
                    var hi = toIdx
                    while (hi < poly.size - 1 && cum[hi] < turnAlong + STOP_PAST_TURN_M + 1.0) hi++
                    val sub = poly.subList(fromIdx, hi + 1)
                    val subCum = cum.copyOfRange(fromIdx, hi + 1)
                    val stopClusters = ArrayList<Pair<LatLng, Double>>()
                    val noRoadPast = stopNoRoadPastM()
                    for (c in stops) {
                        if (c.kind != TrafficControl.Kind.STOP) continue
                        val reach = if (c.roadBearingDeg == null) app.vela.core.nav.RouteProjection.STOP_NO_BEARING_M else app.vela.core.nav.RouteProjection.STOP_ON_ROUTE_M
                        val at = app.vela.core.nav.RouteProjection.alongMeters(sub, subCum, c.loc, reach) ?: continue
                        if (at < fromAlong || at > turnAlong + STOP_PAST_TURN_M) continue
                        if (c.roadBearingDeg == null && at > turnAlong + noRoadPast) continue
                        // The approach's heading, also for a sign on the junction's own node.
                        val heading = app.vela.core.nav.RouteProjection.bearingAt(sub, subCum, minOf(at, turnAlong - 1.0))
                        if (c.roadBearingDeg != null && !app.vela.core.nav.RouteProjection.alignedWithRoad(heading, c.roadBearingDeg)) continue
                        val before = turnAlong - at
                        if (before <= STOP_AT_TURN_M) { stopAtTurn = true; continue }
                        if (stopClusters.none { it.first.distanceTo(c.loc) < LIGHT_CLUSTER_M }) stopClusters.add(c.loc to before)
                    }
                    stopsBefore = stopClusters.map { it.second }.sortedDescending()
                }
                if (i >= lotFrom) { stopsBefore = emptyList(); stopAtTurn = false }
                if (clusters.isEmpty() && !atTurn && stopsBefore.isEmpty() && !stopAtTurn) m else {
                    marked = true
                    m.copy(
                        lightsBeforeM = clusters.map { it.second }.sortedDescending(), lightAtTurn = atTurn,
                        stopsBeforeM = stopsBefore, stopAtTurn = stopAtTurn,
                    )
                }
            }
            leg.copy(maneuvers = newMans)
        }
        return if (marked) route.copy(legs = legs) else route
    }

    /** The bearings a roundabout pass needs off one OSRM step. Kept separate from the JSON so the
     *  pairing logic below is a pure function the unit tests can drive with real captured numbers. */
    internal data class RbStep(val type: String, val bearingBefore: Double?, val bearingAfter: Double?)

    private val RB_ENTER = setOf("roundabout", "rotary")
    private val RB_EXIT = setOf("exit roundabout", "exit rotary")

    /** Below this the entry turn is too small for its SIGN to mean anything (a roundabout you enter
     *  dead straight), so the driving side is genuinely unknown and we say so rather than guess -
     *  the glyph then draws its neutral form instead of claiming a direction of travel. */
    private const val RB_ENTRY_TURN_MIN_DEG = 5.0

    /** Signed angle in (-180, 180]: how far you turn going from bearing [from] to bearing [to],
     *  positive to the right. */
    internal fun bearingDelta(from: Double, to: Double): Double {
        var d = (to - from) % 360.0
        if (d > 180.0) d -= 360.0
        if (d <= -180.0) d += 360.0
        return d
    }

    /**
     * Fill in [RoundaboutGeometry] for the roundabout steps of one leg, indexed alongside [steps].
     *
     * OSRM splits a roundabout into an ENTER step and an EXIT step, and neither one alone describes
     * the maneuver: the enter step knows the road you came in on, the exit step knows the road you
     * leave on. Pair them and both facts fall out - the exit's direction relative to your approach,
     * and (from the sign of the entry turn, which always points into the circulating lane) which way
     * traffic goes round. BOTH steps get the same geometry, since both can be shown as a card.
     */
    internal fun roundaboutGeoms(steps: List<RbStep>): List<RoundaboutGeometry?> {
        val out = arrayOfNulls<RoundaboutGeometry>(steps.size)
        for (i in steps.indices) {
            if (steps[i].type !in RB_ENTER) continue
            val entryBefore = steps[i].bearingBefore ?: continue
            val entryAfter = steps[i].bearingAfter ?: continue
            // The matching exit step: the next one, but stop at another enter - two roundabouts in a
            // row (common on a distributor road) must not borrow each other's exit.
            var j = i + 1
            while (j < steps.size && steps[j].type !in RB_EXIT && steps[j].type !in RB_ENTER) j++
            if (j >= steps.size || steps[j].type !in RB_EXIT) continue
            val exitAfter = steps[j].bearingAfter ?: continue
            val entryTurn = bearingDelta(entryBefore, entryAfter)
            if (kotlin.math.abs(entryTurn) < RB_ENTRY_TURN_MIN_DEG) continue
            val g = RoundaboutGeometry(
                exitAngleDeg = bearingDelta(entryBefore, exitAfter),
                clockwise = entryTurn < 0,
            )
            out[i] = g
            out[j] = g
        }
        return out.toList()
    }

    private fun roundaboutGeometries(steps: List<JsonObject>): List<RoundaboutGeometry?> =
        roundaboutGeoms(
            steps.map { s ->
                val m = s["maneuver"]?.jsonObject
                RbStep(
                    type = m?.get("type")?.jsonPrimitive?.contentOrNull.orEmpty(),
                    bearingBefore = m?.get("bearing_before")?.jsonPrimitive?.doubleOrNull,
                    bearingAfter = m?.get("bearing_after")?.jsonPrimitive?.doubleOrNull,
                )
            },
        )

    /** The direction a roundabout pass actually takes, from the measured exit angle, not OSRM's
     *  modifier: at a roundabout entered heading 26 deg and left heading 246 deg (a 140 deg LEFT),
     *  OSRM said "straight", and the card read "go straight through" over a line turning left
     *  (real drive, 2026-10-03). With no measured geometry a "straight" is not trusted: the plain
     *  "take the Nth exit" is never wrong. Other step types keep OSRM's modifier. */
    internal fun roundaboutMod(type: String, osrmMod: String?, geom: app.vela.core.model.RoundaboutGeometry?): String? {
        if (type !in RB_ENTER && type !in RB_EXIT) return osrmMod
        val a = geom?.exitAngleDeg ?: return osrmMod?.takeIf { it != "straight" }
        return when {
            kotlin.math.abs(a) <= RB_STRAIGHT_DEG -> "straight"
            a > 0 -> if (a <= 60.0) "slight right" else if (a <= 150.0) "right" else "sharp right"
            else -> if (a >= -60.0) "slight left" else if (a >= -150.0) "left" else "sharp left"
        }
    }
    private const val RB_STRAIGHT_DEG = 30.0

    /** [mod] without "sharp" where OSRM's own bearings at the junction ([before], [after]) turn
     *  less than [SHARP_TURN_DEG]. Roundabouts, departures and arrivals keep their modifier. */
    internal fun sharpMod(type: String, mod: String?, before: Double?, after: Double?): String? {
        if (mod == null || !mod.startsWith("sharp ") || type == "depart" || type == "arrive" || type in RB_ENTER || type in RB_EXIT) return mod
        if (before == null || after == null) return mod
        val turn = kotlin.math.abs(((after - before + 540.0) % 360.0) - 180.0)
        return if (turn < SHARP_TURN_DEG) mod.removePrefix("sharp ") else mod
    }

    /** [corner] is how far the line turns at the step ([cornerAt]), read only for a step that may be a curve. */
    private fun osrmStep(
        s: JsonObject, rb: app.vela.core.model.RoundaboutGeometry? = null, prevRef: String? = null, prev: JsonObject? = null,
        corner: () -> Double? = { null },
    ): Maneuver? {
        val man = s["maneuver"]?.jsonObject ?: return null
        val type = man["type"]?.jsonPrimitive?.contentOrNull ?: return null
        val mod = sharpMod(
            type, roundaboutMod(type, man["modifier"]?.jsonPrimitive?.contentOrNull, rb),
            man["bearing_before"]?.jsonPrimitive?.doubleOrNull, man["bearing_after"]?.jsonPrimitive?.doubleOrNull,
        )
        val loc = man["location"]?.jsonArray ?: return null
        val lat = loc.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: return null
        val lng = loc.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: return null
        val name = s["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        // Highways identify by REF ("I 80"), not name — OSRM puts the name empty and the ref in `ref`.
        // Dropping it (the old bug) left highway steps nameless → generic "take the exit" AND no shield
        // (the banner parses shields out of the instruction text). `destinations` is where a ramp goes
        // ("I-80 East: Sacramento"). road = name ?: ref so surface streets read by name, highways by shield.
        // A road's ID among the numbers ("CO10000") is on no sign: it is left out (isRouteId).
        val ref = app.vela.core.nav.signedRefList(s["ref"]?.jsonPrimitive?.contentOrNull)
        val dest = s["destinations"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val exits = s["exits"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        // A road with several route numbers ("US 50;I 80 Business") is said by its first, the one
        // its shield shows: the list read "Merge onto US 50; I 80 Business".
        val road = app.vela.core.nav.instructionRoad(name, ref?.substringBefore(';')?.trim()?.ifEmpty { null })
        // Per-lane turn guidance for the Google-style diagram: the maneuver's own intersection
        // (intersections[0]) carries the approach lanes — each lane's allowed arrows + whether it
        // serves this turn (`valid`). Absent on most steps (only turns/exits with mapped lanes).
        val lanes = stepLanes(s, LatLng(lat, lng))
        // A ferry leg: the foot profile marks it with mode "ferry", the bicycle profile with the
        // intersection class "ferry" (its mode there is "pushing bike"). It is said as such, not as
        // a turn onto the ferry's name.
        val ferry = isFerry(s)
        val motorway = s["intersections"]?.jsonArray?.firstOrNull()?.jsonObject?.get("classes")?.jsonArray
            ?.any { it.jsonPrimitive.contentOrNull == "motorway" } == true
        val prevType = prev?.get("maneuver")?.jsonObject?.get("type")?.jsonPrimitive?.contentOrNull
        val prevDest = prev?.get("destinations")?.jsonPrimitive?.contentOrNull
        val joined = joinReclass(sameRouteReclass(rampReclass(type, mod, dest), mod, ref, prevRef), mod, prevType, prevDest, ref, motorway)
        val effType = when {
            ferry -> "ferry"
            joined == "continue" && mod in CURVE_MODS -> {
                val said = curveSaid(
                    sameStreet(name, ref, prev?.get("name")?.jsonPrimitive?.contentOrNull, prevRef),
                    rivalAhead(s["intersections"]?.jsonArray?.firstOrNull()?.jsonObject),
                    corner(),
                    app.vela.core.model.continueHasGenuineFork(lanes),
                )
                onCurve?.invoke(road, mod!!, LatLng(lat, lng), said)
                if (said == null) "new name" else joined
            }
            else -> joined
        }
        // A continue that turns a corner and keeps the street's own name says so.
        val stayOn = if (effType == "continue" && dest == null && name != null &&
            name.equals(prev?.get("name")?.jsonPrimitive?.contentOrNull, ignoreCase = true)) cornerStayOn(mod, road) else null
        return Maneuver(
            type = osrmType(effType, mod),
            instruction = stayOn ?: osrmPhrase(effType, mod, road, dest, exits, man["exit"]?.jsonPrimitive?.intOrNull),
            // The same template with the road left out, for the spoken-street-names switch.
            instructionNoRoad = osrmPhrase(if (stayOn != null) "turn" else effType, mod, null, dest, exits, man["exit"]?.jsonPrimitive?.intOrNull),
            roundaboutExit = man["exit"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 },
            side = if (type == "arrive" && mod != null) {
                when {
                    mod.contains("left") -> "left"
                    mod.contains("right") -> "right"
                    else -> null
                }
            } else null,
            location = LatLng(lat, lng),
            distanceMeters = s["distance"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
            durationSeconds = s["duration"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
            road = road,
            ref = ref?.substringBefore(";")?.trim(), // first ref → the shield (a road can have name AND ref)
            lanes = lanes,
            lanesKnown = true,
            runsOn = if (osrmType(effType, mod) in STAY_ON_TYPES) runsOn(s["intersections"]?.jsonArray?.firstOrNull()?.jsonObject) else null,
        )
    }

    /**
     * The lanes of step [s] for the lane diagram and the voice: its own intersection's
     * (`intersections[0]`). Turning across a divided road, OSRM puts the step on the first
     * carriageway, where every lane goes straight across and all count as valid, and gives the
     * turn's own split at the second carriageway a few meters on. With every lane valid at the
     * first, the first intersection within [DIVIDED_LANES_M] after it with the same number of
     * lanes and a split is taken instead, when it lies straight on from the approach (within
     * [DIVIDED_AHEAD_DEG] of the step's `bearing_before`). A junction on the road the step turns
     * onto is past the turn, and its lanes are for the next one.
     */
    private fun stepLanes(s: JsonObject, at: LatLng): List<Lane> {
        val ixs = s["intersections"]?.jsonArray ?: return emptyList()
        val man = s["maneuver"]?.jsonObject
        val forkSide = man?.get("modifier")?.jsonPrimitive?.contentOrNull?.takeIf { man["type"]?.jsonPrimitive?.contentOrNull in FORK_TYPES }
            ?.let { if (it.endsWith("left")) app.vela.core.model.LaneSide.LEFT else if (it.endsWith("right")) app.vela.core.model.LaneSide.RIGHT else null }
        fun lanesOf(ix: kotlinx.serialization.json.JsonElement): List<Lane> =
            (ix as? JsonObject)?.let { o -> ixLanes(o).let { l -> if (forkSide != null) outerLanes(l, o, forkSide) else l } }.orEmpty()
        val own = ixs.firstOrNull()?.let(::lanesOf).orEmpty()
        if (own.size < 2 || !own.all { it.valid }) return own
        val approach = man?.get("bearing_before")?.jsonPrimitive?.doubleOrNull ?: return own
        for (ix in ixs.drop(1)) {
            val loc = ix.jsonObject["location"]?.jsonArray ?: break
            val la = loc.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: break
            val lo = loc.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: break
            val p = LatLng(la, lo)
            if (at.distanceTo(p) > DIVIDED_LANES_M) break
            if (kotlin.math.abs(bearingDelta(approach, at.bearingTo(p))) > DIVIDED_AHEAD_DEG) break
            val l = lanesOf(ix)
            if (l.size == own.size && l.any { it.valid } && l.any { !it.valid }) return l
        }
        return own
    }

    private val FORK_TYPES = setOf("fork", "off ramp", "on ramp", "ramp")

    /**
     * [lanes] of a fork or ramp at junction [ix] with the lanes outside a usable one made usable
     * too, where the route takes the outermost way on at [side] of two or more. Lanes do not cross
     * at a junction, so a lane to the left of one that goes the leftmost way goes it as well. OSRM
     * reads each lane's painted arrow by itself: a left arrow painted for the light past the fork
     * ("left | through and right" at a ramp's fork, 45 m before the light), or a slight right beside
     * a "through and slight right" at an exit, came back unusable, and the voice sent the car to the
     * other lane. A lane marked for a U-turn alone stays as it is. Dial `outerLanes`.
     */
    internal fun outerLanes(lanes: List<Lane>, ix: JsonObject, side: app.vela.core.model.LaneSide, on: Boolean = outerLanesOn()): List<Lane> {
        if (!on || lanes.size < 2 || lanes.none { it.valid } || lanes.all { it.valid }) return lanes
        val bearings = ix["bearings"]?.jsonArray?.map { it.jsonPrimitive.doubleOrNull ?: return lanes } ?: return lanes
        val inAt = ix["in"]?.jsonPrimitive?.intOrNull?.takeIf { it in bearings.indices } ?: return lanes
        val outAt = ix["out"]?.jsonPrimitive?.intOrNull?.takeIf { it in bearings.indices } ?: return lanes
        val entry = ix["entry"]?.jsonArray?.map { it.jsonPrimitive.booleanOrNull }
        val ahead = bearings[inAt] + 180.0
        val mine = bearingDelta(ahead, bearings[outAt])
        val others = bearings.indices.filter { it != inAt && it != outAt && entry?.getOrNull(it) == true }.map { bearingDelta(ahead, bearings[it]) }
        val left = side == app.vela.core.model.LaneSide.LEFT
        if (others.isEmpty() || others.any { if (left) it <= mine else it >= mine }) return lanes
        val edge = if (left) lanes.indexOfLast { it.valid } else lanes.indexOfFirst { it.valid }
        return lanes.mapIndexed { i, l ->
            val outside = if (left) i < edge else i > edge
            if (outside && !l.valid && l.indications != listOf("uturn")) l.copy(valid = true) else l
        }
    }

    /** Dial `outerLanes` (on): [outerLanes]. */
    internal fun outerLanesOn(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("outerLanes", 1.0) >= 0.5

    /**
     * The lanes the open router gives at [at] on one [leg] of its reply, asked for a step of type
     * [type] named another way ([LaneFill]): those of its own step to the same side nearest [at],
     * within [reachM]; for a fork or keep it has no step for, those of the junction nearest [at]
     * that it passes straight through, when the lanes they light are a block at the fork's side.
     * Null when the reply has neither: the junction is not one the router's path goes through as
     * Vela's does. Empty when its step there has no lanes.
     */
    internal fun legLanes(leg: JsonObject, at: LatLng, type: ManeuverType, reachM: Double): List<Lane>? {
        val steps = leg["steps"]?.jsonArray?.mapNotNull { it as? JsonObject } ?: return null
        fun point(o: JsonObject?): LatLng? = o?.get("location")?.jsonArray?.let { l ->
            LatLng(l.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: return null, l.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: return null)
        }
        val side = laneSideOf(type)
        val own = steps.mapNotNull { s ->
            val man = s["maneuver"]?.jsonObject ?: return@mapNotNull null
            if (man["type"]?.jsonPrimitive?.contentOrNull.let { it == null || it == "depart" || it == "arrive" }) return@mapNotNull null
            val mod = man["modifier"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val same = if (type == ManeuverType.UTURN) mod == "uturn" else side != null && mod.endsWith(if (side == app.vela.core.model.LaneSide.LEFT) "left" else "right")
            val p = point(man) ?: return@mapNotNull null
            if (same && p.distanceTo(at) <= reachM) Triple(p.distanceTo(at), s, p) else null
        }.minByOrNull { it.first }
        if (own != null) return stepLanes(own.second, own.third).let { l -> if (l.any { it.valid }) l else emptyList() }
        if (type !in STAY_ON_TYPES) return null
        return steps.flatMap { passLanesOf(it) }
            .filter { it.at.distanceTo(at) <= reachM && app.vela.core.model.laneGuidance(it.lanes)?.side == side }
            .minByOrNull { it.at.distanceTo(at) }?.lanes
    }

    /** The lanes OSRM gives at junction [ix] (`lanes`), each valid where it goes the route's way. */
    private fun ixLanes(ix: JsonObject): List<Lane> =
        ix["lanes"]?.jsonArray?.mapNotNull { el ->
            val o = el.jsonObject
            val inds = o["indications"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?: return@mapNotNull null
            Lane(inds, o["valid"]?.jsonPrimitive?.booleanOrNull ?: false)
        }.orEmpty()

    /** How far past a step's first carriageway its second one is looked for, in meters. */
    private const val DIVIDED_LANES_M = 30.0
    /** The second carriageway lies within this of straight on from the approach, in degrees. */
    private const val DIVIDED_AHEAD_DEG = 30.0

    /** A SIGNLESS, DEAD-STRAIGHT "on ramp" is a divided-road transition, not a ramp (real-drive
     *  report 2026-07-21: "take the ramp" spoken while going straight on the same physical road
     *  through a rename, median and all). Where a dual carriageway continues straight and only
     *  changes name, the transition way is often tagged *_link in OSM and OSRM dutifully emits
     *  "on ramp" - but with NO destinations (there is no sign) and a straight modifier. A real
     *  freeway entrance virtually always carries sign destinations, and one you must steer onto
     *  carries a left/right/slight modifier. Reclassify the signless straight case as "new name"
     *  so it rides the rename path: CONTINUE on the banner, silent by voice, foldable by
     *  foldRenames - what Google does there. Deliberately NARROW (straight/null only): a signless
     *  SLIGHT ramp could still be a real unsigned entrance, and a wrongly silenced real ramp is
     *  worse than a wrongly spoken phantom one. */
    internal fun rampReclass(type: String, mod: String?, dest: String?): String =
        if ((type == "on ramp" || type == "ramp") && dest == null && (mod == null || mod == "straight")) "new name"
        else type

    /** The end of a ramp onto the freeway it leads to is a merge, as Google says it ("Merge onto I 5
     *  South"), where OSRM labels it a "turn" with a slight or straight modifier by the angle alone:
     *  a freeway-to-freeway connector joining from the left was "Turn slight left". The step comes
     *  right after a ramp or a fork ([prevType]) and is onto the route number the ramp's sign
     *  named ([prevDest], as whole words: "I 5" is not "I 580") or onto a numbered motorway-class
     *  road ([motorway]). A real turn ("left", "right") off a ramp stays a turn. */
    internal fun joinReclass(type: String, mod: String?, prevType: String?, prevDest: String?, ref: String?, motorway: Boolean): String {
        if (type != "turn" || mod !in JOIN_MODS || prevType !in AFTER_RAMP) return type
        val refs = ref.orEmpty().split(';').map { words(it) }.filter { it.isNotEmpty() }
        val sign = words(prevDest)
        val signed = refs.any { r -> (0..sign.size - r.size).any { i -> sign.subList(i, i + r.size) == r } }
        return if (signed || (motorway && refs.isNotEmpty())) "merge" else type
    }
    private val JOIN_MODS = setOf(null, "straight", "slight left", "slight right")
    private val AFTER_RAMP = setOf("on ramp", "off ramp", "ramp", "fork")
    private fun words(s: String?): List<String> =
        s.orEmpty().lowercase().split(' ', ',', ';', ':', '-', '/', '(', ')').filter { it.isNotEmpty() }

    /** A junction where the route number goes straight on under a new name ("turn" + "straight"
     *  from Crossover Drive onto Park Presidio Bypass Drive, both CA 1, in San Francisco) is read
     *  as a "new name": a silent rename that [foldRenames] folds into the step before, as Google's
     *  "Stay on CA-1 N" has no step there. [ref] and [prevRef] are the step's own refs and the one
     *  before it (OSRM's "CA 1;US 101" form); one route number in both is enough. */
    internal fun sameRouteReclass(type: String, mod: String?, ref: String?, prevRef: String?): String {
        if (type != "turn" || mod != "straight") return type
        return if (routeNums(ref).any { it in routeNums(prevRef) }) "new name" else type
    }
    /** The route numbers in OSRM's "CA 1;US 101" form, as [roadKey]s. */
    private fun routeNums(s: String?): Set<String> = s.orEmpty().split(';').mapNotNull { roadKey(it) }.toSet()

    /**
     * Why a "continue" with a slight modifier is said, or null when it is the street's own curve:
     * then it is a "new name", a silent CONTINUE that [foldRenames] folds into the step before with
     * its rename kept, as Google's directions have no step there. OSRM's guidance counts names that
     * differ only by a compass word at either end as one name ("West Covell Boulevard" and "East
     * Covell Boulevard", its profile's suffix list), so where such a street bends at a junction OSRM
     * does not call obvious it says "continue slight left". It is quiet when all of these hold,
     * and otherwise the first that fails is returned, for the naming study:
     * - the road after is the road before ([sameStreet]);
     * - the line turns less than [CURVE_QUIET_DEG] at the step ([bendDeg], from [cornerAt]);
     * - no other road the car may enter is a way on ([rivalAhead]): none leaves within
     *   [RIVAL_AHEAD_DEG] of straight on, where Google says "Slight left to stay on" the street,
     *   nor within [RIVAL_RATIO] times the route's own angle, a fork; a junction whose bearings
     *   cannot be read keeps the step;
     * - no lane that is not the route's goes straight on ([laneFork],
     *   [app.vela.core.model.continueHasGenuineFork]).
     */
    internal fun curveSaid(sameStreet: Boolean, rivalAhead: Boolean?, bendDeg: Double?, laneFork: Boolean): String? = when {
        !sameStreet -> "another street"
        bendDeg == null -> "no bend read"
        kotlin.math.abs(bendDeg) >= CURVE_QUIET_DEG -> "bends ${kotlin.math.abs(bendDeg).toInt()} deg"
        rivalAhead == null -> "no bearings"
        rivalAhead -> "another way on"
        laneFork -> "a lane goes on ahead"
        else -> null
    }
    private val CURVE_MODS = setOf("slight left", "slight right")
    /** A street's curve is quiet under this many degrees of turn on the line. OSRM's slight runs
     *  from 20 to 40 degrees at its own junction angle and the line reads the whole curve round the
     *  node, a few degrees more. It stays under [RENAME_TURN_DEG], where a rename becomes a turn. */
    const val CURVE_QUIET_DEG = 45.0
    /** A road the car may enter that leaves this close to straight on (degrees) is a way on, and
     *  the curve is said: a driver may take that road for the street. Kept under [RENAME_TURN_DEG]
     *  with room to spare, so a side road that is a plain turn (60 degrees off, on a street curving
     *  30 the other way, where Google gives no step) does not sit on the line. */
    const val RIVAL_AHEAD_DEG = 55.0
    /** So is one that leaves less than this many times as far from straight on as the route does
     *  at the junction: a fork whose branches bend about alike (45 degrees left, 60 right) is a
     *  choice. Under OSRM's own `DISTINCTION_RATIO` (2) for the same room: a 30 degree curve with
     *  a road 60 degrees the other way is the street's curve. */
    const val RIVAL_RATIO = 1.8

    /** Desk studies only (NamingStudyTest): every "continue" said slight, with the test that kept
     *  it said, or null when it went quiet. */
    @Volatile internal var onCurve: ((road: String?, mod: String, at: LatLng, said: String?) -> Unit)? = null

    /** The road after a step is the one before it: the same name apart from a compass word at
     *  either end ([streetCore]), or a route number both carry. */
    internal fun sameStreet(name: String?, ref: String?, prevName: String?, prevRef: String?): Boolean {
        val core = name?.let(::streetCore)
        if (core != null && core == prevName?.let(::streetCore)) return true
        return routeNums(ref).any { it in routeNums(prevRef) }
    }

    /** [name] lowercased, without a compass word at its start or end, its street word short:
     *  "West Covell Boulevard", "Covell Boulevard East" and "W Covell Blvd" are all "covell blvd".
     *  As on a sign ([app.vela.core.util.RoadNameShort]) a compass word is dropped only from a name
     *  of three words or more: "North Street" and "South Street" are two streets. */
    internal fun streetCore(name: String): String? {
        var words = name.trim().split(' ').filter { it.isNotEmpty() }.map { it.lowercase().removeSuffix(".") }
        if (words.size >= 3) {
            if (words.first() in COMPASS) words = words.drop(1)
            if (words.last() in COMPASS) words = words.dropLast(1)
        }
        if (words.isEmpty()) return null
        return app.vela.core.util.RoadNameShort.compareForm(words.joinToString(" ")).lowercase()
    }
    private val COMPASS = setOf(
        "north", "south", "east", "west", "northeast", "northwest", "southeast", "southwest",
        "n", "s", "e", "w", "ne", "nw", "se", "sw",
    )

    /** The headings, away from the junction, of the roads at a step's node other than the route's
     *  way in and way out, whichever way they run (a one-way street toward the node is one), from
     *  OSRM's `intersections[0]`: empty where the road only bends there. Null with no bearings or
     *  no way in or out. */
    internal fun junctionRoads(ix: JsonObject?): List<Double>? {
        val bearings = ix?.get("bearings")?.jsonArray?.map { it.jsonPrimitive.doubleOrNull ?: return null } ?: return null
        val inAt = ix["in"]?.jsonPrimitive?.intOrNull ?: return null
        val outAt = ix["out"]?.jsonPrimitive?.intOrNull ?: return null
        if (inAt !in bearings.indices || outAt !in bearings.indices) return null
        return bearings.indices.filter { k -> k != inAt && k != outAt }.map { bearings[it] }
    }

    /** Dial `straightBend` (on): a turn OSRM calls straight takes the side the line turns to
     *  ([straightBends]). */
    internal fun straightBend(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("straightBend", 1.0) >= 0.5

    /** Dial `straightBendDeg` ([STRAIGHT_BEND_DEG], 15 to 55): the least the line turns at such a step. */
    internal fun straightBendDeg(): Double =
        app.vela.core.config.CalibrationStore.latest.tune("straightBendDeg", STRAIGHT_BEND_DEG).coerceIn(15.0, 55.0)

    /** Dial `renameCurveOnly` (on): a rename where no other road meets the route stays a rename,
     *  however the road bends there ([bentRenames], `ValhallaRouter.carRenameBend`). */
    internal fun renameCurveOnly(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("renameCurveOnly", 1.0) >= 0.5

    /** Dial `renameSlightQuiet` (on): the map matcher's slight bend onto a road of another name,
     *  with no road going on ahead, is a rename (`ValhallaRouter.carRenameBend`). */
    internal fun renameSlightQuiet(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("renameSlightQuiet", 1.0) >= 0.5

    /** Dial `renameSlightMaxDeg` ([CURVE_QUIET_DEG], 10 to 59): the most a slight bend onto a road of
     *  another name may turn and still be a rename. Under [RENAME_TURN_DEG]. */
    internal fun renameSlightMaxDeg(): Double =
        app.vela.core.config.CalibrationStore.latest.tune("renameSlightMaxDeg", CURVE_QUIET_DEG).coerceIn(10.0, 59.0)

    /** Whether a road the car may enter, other than the route's, leaves the step's junction within
     *  [RIVAL_AHEAD_DEG] of straight on, or within [RIVAL_RATIO] times the route's own angle off
     *  straight on. Read from OSRM's `intersections[0]`: `bearings` point away from the junction,
     *  `in` is the road arrived on, `out` the one taken, and `entry` false marks a road the car may
     *  not take (one way toward it, a turn ban). Null with no bearings. */
    internal fun rivalAhead(ix: JsonObject?): Boolean? {
        val bearings = ix?.get("bearings")?.jsonArray?.map { it.jsonPrimitive.doubleOrNull ?: return null } ?: return null
        val inAt = ix["in"]?.jsonPrimitive?.intOrNull ?: return null
        val outAt = ix["out"]?.jsonPrimitive?.intOrNull ?: return null
        if (inAt !in bearings.indices || outAt !in bearings.indices) return null
        val entry = ix["entry"]?.jsonArray?.map { it.jsonPrimitive.booleanOrNull }
        val others = bearings.indices.filter { k -> k != inAt && k != outAt && entry?.getOrNull(k) != false }.map { bearings[it] }
        return rivalWayOn(bearings[inAt] + 180.0, bearings[outAt], others)
    }

    /** Whether the route's way out of junction [ix] (OSRM's `intersections[0]`) is the road running
     *  straight on: at most [RUNS_ON_DEG] off the way in, with every other road the car may enter at
     *  least [RUNS_ON_CLEAR_DEG] further off. Null with no bearings or no other road. */
    internal fun runsOn(ix: JsonObject?): Boolean? {
        val bearings = ix?.get("bearings")?.jsonArray?.map { it.jsonPrimitive.doubleOrNull ?: return null } ?: return null
        val inAt = ix["in"]?.jsonPrimitive?.intOrNull ?: return null
        val outAt = ix["out"]?.jsonPrimitive?.intOrNull ?: return null
        if (inAt !in bearings.indices || outAt !in bearings.indices) return null
        val entry = ix["entry"]?.jsonArray?.map { it.jsonPrimitive.booleanOrNull }
        fun off(k: Int) = kotlin.math.abs(bearingDelta(bearings[inAt] + 180.0, bearings[k]))
        val others = bearings.indices.filter { k -> k != inAt && k != outAt && entry?.getOrNull(k) != false }
        if (others.isEmpty()) return null
        return off(outAt) <= RUNS_ON_DEG && others.all { off(it) >= off(outAt) + RUNS_ON_CLEAR_DEG }
    }
    private const val RUNS_ON_DEG = 10.0
    private const val RUNS_ON_CLEAR_DEG = 8.0

    /** Whether one of [others] (the headings, away from the junction, of the roads the car may
     *  enter there other than the route's) leaves within [RIVAL_AHEAD_DEG] of straight on
     *  ([ahead], the heading the car arrives with), or within [RIVAL_RATIO] times the route's own
     *  angle ([out]) off straight on. [rivalAhead] for OSRM, `ValhallaRouter.NameCheck.rivalAhead`
     *  for the map matcher. */
    internal fun rivalWayOn(ahead: Double, out: Double, others: List<Double>): Boolean {
        val near = maxOf(RIVAL_AHEAD_DEG, RIVAL_RATIO * kotlin.math.abs(bearingDelta(ahead, out)))
        return others.any { kotlin.math.abs(bearingDelta(ahead, it)) < near }
    }

    /** OSRM `maneuver.type` + `modifier` → Vela [ManeuverType] (for the arrow + haptic). */
    internal fun osrmType(type: String, mod: String?): ManeuverType {
        fun byMod() = when (mod) {
            "left" -> ManeuverType.TURN_LEFT
            "right" -> ManeuverType.TURN_RIGHT
            "slight left" -> ManeuverType.SLIGHT_LEFT
            "slight right" -> ManeuverType.SLIGHT_RIGHT
            "sharp left" -> ManeuverType.SHARP_LEFT
            "sharp right" -> ManeuverType.SHARP_RIGHT
            "uturn" -> ManeuverType.UTURN
            else -> ManeuverType.STRAIGHT
        }
        return when (type) {
            "depart" -> ManeuverType.DEPART
            "arrive" -> ManeuverType.ARRIVE
            "merge" -> ManeuverType.MERGE
            // "continue"/"new name" going STRAIGHT = the same physical road (possibly renamed —
            // surface-street name changes and highway ref changes alike), no driver action →
            // CONTINUE, which NavEngine keeps on the banner but does NOT speak (Google is silent
            // there too). Any real bend keeps byMod(): OSRM's "continue left" is a 90° bend that
            // keeps the name — that's a TURN_LEFT and must still be spoken. NB "turn"+"straight"
            // below stays STRAIGHT (spoken): OSRM emits type "turn" only where an instruction is
            // warranted (going straight is an active choice at that junction). The exception, a
            // route number that carries straight on, is made a "new name" first (sameRouteReclass).
            // A "new name" step is JUST a road rename on the same physical road — OSRM often stamps a
            // few-degrees "slight left"/"slight right" bearing artifact on a dead-straight rename node, so
            // treat those as straight too → CONTINUE (silent, like Google). "Olive Dr becomes Richards
            // Way" going straight must NOT be announced. Keep "continue" NARROW: a "continue"+slight is more
            // plausibly a real gentle bend that keeps its name and should stay spoken. The exception, a
            // street that only curves with no other way on ahead, is made a "new name" first (curveSaid).
            "new name" -> if (mod == null || mod == "straight" || mod == "slight left" || mod == "slight right")
                ManeuverType.CONTINUE else byMod()
            "continue" -> if (mod == null || mod == "straight") ManeuverType.CONTINUE else byMod()
            "on ramp", "off ramp", "ramp" -> if (mod?.contains("left") == true) ManeuverType.RAMP_LEFT else ManeuverType.RAMP_RIGHT
            "fork" -> if (mod?.contains("left") == true) ManeuverType.FORK_LEFT else ManeuverType.FORK_RIGHT
            "roundabout", "rotary", "roundabout turn" -> ManeuverType.ROUNDABOUT
            // OSRM's TWO-STEP roundabout: an enter step ("roundabout") + an EXIT step ("exit roundabout"/
            // "exit rotary") — and it's the exit step that carries maneuver.exit (the exit NUMBER) and the
            // exit road name. Without this the exit step fell through to byMod() → a bland "Continue onto X"
            // and the "take the Nth exit" was silently dropped (the reported "didn't say which exit").
            "exit roundabout", "exit rotary" -> ManeuverType.EXIT_ROUNDABOUT
            // A change of travel mode on the same way (walking to pushing the bike, off a ferry).
            "notification" -> if (mod == null || mod == "straight") ManeuverType.CONTINUE else byMod()
            // Boarding a ferry: spoken, with the straight arrow.
            "ferry" -> ManeuverType.STRAIGHT
            "end of road", "turn" -> byMod()
            else -> byMod()
        }
    }

    /** A human instruction (OSRM ships no text; `osrm-text-instructions` is a JS lib we inline the
     *  gist of) — "Turn right onto Mace Blvd", "Continue onto I 80", "Take exit 15 toward Sacramento".
     *  [road] is the name-or-ref of the road being entered; [dest] is a ramp's sign destination
     *  ("I-80 East: Sacramento"); [exitNo] is a ramp's exit number; [rbExit] is a roundabout exit count. */
    /** A corner where the road keeps its name ([road], the road the car is on), as Google says it:
     *  "Turn left to stay on Main Street" ([app.vela.core.i18n.NavStrings.stayOn] after the bare
     *  turn). "Bear left onto" the street being driven read as a new road. Null for a slight or
     *  straight modifier, no road, or a language with no "stay on" line, which keep their words. */
    internal fun cornerStayOn(mod: String?, road: String?): String? {
        if (road.isNullOrBlank() || mod !in CORNER_MODS) return null
        return app.vela.core.i18n.NavStringsRegistry.current().stayOn(osrmPhrase("turn", mod, null, null, null, null), road)
    }
    private val CORNER_MODS = setOf("left", "right", "sharp left", "sharp right")

    // The instruction TEXT is localized: it delegates to the active NavStrings (English by default,
    // byte-identical to the original template set). This is the seam that lets nav be spoken/shown in
    // the app's language — the road/dest name passed in stays in its native local form. See core/i18n.
    internal fun osrmPhrase(typeIn: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val strings = app.vela.core.i18n.NavStringsRegistry.current()
        if (typeIn == "ferry") return strings.ferry()
        // A mode change is phrased as going on: it read "Turn straight onto <ferry name>".
        val type = if (typeIn == "notification") "continue" else typeIn
        // OSRM's arrive modifier says WHICH SIDE the destination is on — the banner + the
        // pre-arrival prompt become Google's "Your destination is on the right" instead of the
        // generic line (user 2026-07-11). A sideless arrive keeps the generic phrase.
        if (type == "arrive" && mod != null) {
            if (mod.contains("left")) return strings.destinationSide(left = true)
            if (mod.contains("right")) return strings.destinationSide(left = false)
        }
        // A U-turn is a U-turn whatever step type OSRM wraps it in: a "continue" or "turn" carrying
        // the uturn modifier read "Bear uturn onto ..." / "Turn uturn onto ..." (2026-09-25, seen on
        // a route that began facing away from the destination). Every language has a real phrase.
        if (mod?.trim() == "uturn" && type in setOf("continue", "new name", "turn", "end of road")) {
            return strings.phrase("uturn", null, road, dest, exitNo, rbExit)
        }
        // Straight on at a junction is not a turn: "Turn straight onto Mace Boulevard" (seen in a
        // step list, 2026-10-02). Every language has a continue phrase.
        if (mod?.trim() == "straight" && type in setOf("turn", "end of road")) {
            return strings.phrase("continue", "straight", road, dest, exitNo, rbExit)
        }
        return strings.phrase(type, mod, road, dest, exitNo, rbExit)
    }

    /**
     * Carry Google's congestion spans onto a route with DIFFERENT geometry (issue #403): every
     * stretch where the two routes share the road gets the color, the rest stays uncolored.
     * Before this, a route that diverged from Google's anywhere was painted entirely blue, and a
     * trip with stops never got colors at all, because the spans could only be mapped by
     * fraction along a same-course line.
     *
     * Each span's sub-polyline on [from] is sampled every ~[stepM]; each sample is projected onto
     * [to] through a cell grid (long routes have tens of thousands of vertices), and samples that
     * land within [tolM] of [to] mark that along-distance. Runs of marked distances with the same
     * level become spans; a gap over [gapM] or a short run under [minM] is dropped.
     */
    fun transferSpans(
        from: Route,
        to: Route,
        tolM: Double = 35.0,
        stepM: Double = 25.0,
        gapM: Double = 80.0,
        minM: Double = 40.0,
    ): List<TrafficSpan> {
        if (from.trafficSpans.isEmpty() || from.polyline.size < 2 || to.polyline.size < 2) return emptyList()
        val fromPoly = from.polyline
        val toPoly = to.polyline
        val cumFrom = app.vela.core.nav.RouteProjection.cumulative(fromPoly)
        val cumTo = app.vela.core.nav.RouteProjection.cumulative(toPoly)
        val proj = SegmentGrid(toPoly, cumTo)
        val out = ArrayList<TrafficSpan>()
        for (span in from.trafficSpans) {
            val start = span.startMeters
            val end = span.startMeters + span.lengthMeters
            if (end <= start) continue
            // Walk the span on [from] at stepM, projecting each sample onto [to].
            val marks = ArrayList<Double>()
            var d = start
            var i = 0
            while (d <= end) {
                while (i < cumFrom.size - 2 && cumFrom[i + 1] < d) i++
                val segLen = cumFrom[i + 1] - cumFrom[i]
                val t = if (segLen <= 0.0) 0.0 else ((d - cumFrom[i]) / segLen).coerceIn(0.0, 1.0)
                val a = fromPoly[i]; val b = fromPoly[i + 1]
                val p = LatLng(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t)
                proj.along(p, tolM)?.let { marks += it }
                d += stepM
            }
            if (marks.isEmpty()) continue
            marks.sort()
            var runStart = marks[0]
            var runEnd = marks[0]
            for (k in 1 until marks.size) {
                val m = marks[k]
                if (m - runEnd > gapM) {
                    if (runEnd - runStart + stepM >= minM) out += TrafficSpan(span.level, runStart, runEnd - runStart + stepM)
                    runStart = m
                }
                runEnd = m
            }
            if (runEnd - runStart + stepM >= minM) out += TrafficSpan(span.level, runStart, runEnd - runStart + stepM)
        }
        return out.sortedBy { it.startMeters }
    }

    /** Segments of a polyline bucketed into ~0.005 degree cells, so a point projects against a
     *  handful of segments instead of every one (a ten-hour route has tens of thousands). */
    internal class SegmentGrid(private val poly: List<LatLng>, private val cum: DoubleArray) {
        private val cell = 0.005
        private val map = HashMap<Long, MutableList<Int>>()
        init {
            for (i in 0 until poly.size - 1) {
                val a = poly[i]; val b = poly[i + 1]
                val x0 = Math.floor(minOf(a.lng, b.lng) / cell).toInt(); val x1 = Math.floor(maxOf(a.lng, b.lng) / cell).toInt()
                val y0 = Math.floor(minOf(a.lat, b.lat) / cell).toInt(); val y1 = Math.floor(maxOf(a.lat, b.lat) / cell).toInt()
                for (x in x0..x1) for (y in y0..y1) map.getOrPut(key(x, y)) { ArrayList() }.add(i)
            }
        }
        private fun key(x: Int, y: Int): Long = (x.toLong() shl 32) xor (y.toLong() and 0xffffffffL)

        /** Along-distance on the polyline of the nearest point to [p], or null if farther than [tolM]. */
        fun along(p: LatLng, tolM: Double): Double? {
            val cx = Math.floor(p.lng / cell).toInt(); val cy = Math.floor(p.lat / cell).toInt()
            val latScale = Math.cos(Math.toRadians(p.lat))
            var bestD = tolM
            var bestAlong: Double? = null
            for (x in cx - 1..cx + 1) for (y in cy - 1..cy + 1) {
                val segs = map[key(x, y)] ?: continue
                for (i in segs) {
                    val a = poly[i]; val b = poly[i + 1]
                    val bx = (b.lng - a.lng) * latScale; val by = b.lat - a.lat
                    val px = (p.lng - a.lng) * latScale; val py = p.lat - a.lat
                    val len2 = bx * bx + by * by
                    val t = if (len2 <= 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
                    val dM = Math.hypot(px - bx * t, py - by * t) * 111_320.0
                    if (dM < bestD) { bestD = dM; bestAlong = cum[i] + (cum[i + 1] - cum[i]) * t }
                }
            }
            return bestAlong
        }

        /** Along-distances of every pass of the polyline within [tolM] of [p], one per pass (the
         *  nearest point of each), in order. A pass ends where the line is [passGapM] or more along
         *  from the last near point. */
        fun allAlong(p: LatLng, tolM: Double, passGapM: Double = 60.0): List<Double> {
            val cx = Math.floor(p.lng / cell).toInt(); val cy = Math.floor(p.lat / cell).toInt()
            val latScale = Math.cos(Math.toRadians(p.lat))
            val hits = ArrayList<Pair<Double, Double>>() // along, distance
            val segsSeen = HashSet<Int>()
            for (x in cx - 1..cx + 1) for (y in cy - 1..cy + 1) {
                val segs = map[key(x, y)] ?: continue
                for (i in segs) {
                    if (!segsSeen.add(i)) continue
                    val a = poly[i]; val b = poly[i + 1]
                    val bx = (b.lng - a.lng) * latScale; val by = b.lat - a.lat
                    val px = (p.lng - a.lng) * latScale; val py = p.lat - a.lat
                    val len2 = bx * bx + by * by
                    val t = if (len2 <= 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
                    val dM = Math.hypot(px - bx * t, py - by * t) * 111_320.0
                    if (dM <= tolM) hits += (cum[i] + (cum[i + 1] - cum[i]) * t) to dM
                }
            }
            hits.sortBy { it.first }
            val passes = ArrayList<Pair<Double, Double>>()
            for (h in hits) {
                val last = passes.lastOrNull()
                if (last != null && h.first - last.first < passGapM) { if (h.second < last.second) passes[passes.lastIndex] = h }
                else passes += h
            }
            return passes.map { it.first }
        }
    }

    // --- traffic-aware routing (option 3) -------------------------------------

    /** True when [poly] sets off against [headingDeg]: its direction over the first
     *  [START_LOOK_M] is more than [AGAINST_DEG] off the way the car is traveling. A line too
     *  short to judge is not against anything. */
    internal fun startsAgainst(poly: List<LatLng>, headingDeg: Double): Boolean {
        if (poly.size < 2) return false
        val a = poly.first()
        // The point START_LOOK_M along the line, not the first vertex past it: Google's line
        // has few vertices, and "56 m back, then right" whose next vertex was a kilometer up the
        // new street read as setting off north from a car going east.
        val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
        val b = app.vela.core.nav.RouteProjection.pointAt(poly, cum, START_LOOK_M)
        if (a.distanceTo(b) < 15.0) return false
        val k = kotlin.math.cos(Math.toRadians(a.lat))
        val brg = (Math.toDegrees(kotlin.math.atan2((b.lng - a.lng) * k, b.lat - a.lat)) + 360.0) % 360.0
        val d = kotlin.math.abs((brg - headingDeg + 540.0) % 360.0 - 180.0)
        return d > AGAINST_DEG
    }
    private const val START_LOOK_M = 80.0
    private const val AGAINST_DEG = 120.0

    /**
     * True when [poly] takes the car back along the road it came by: within its first
     * [BACK_LOOK_M], [BACK_RUN_M] or more of it runs within [BACK_NEAR_M] of [behind] (the car's
     * own track, oldest first, ending where the car is) the opposite way. A U-turn does, and so
     * does the way round a block back to a missed turn. A loop ramp does not: it never comes back
     * onto the road the car drove. Its first [BACK_SKIP_M] is left out, where the line still
     * starts on the track.
     */
    internal fun goesBack(poly: List<LatLng>, behind: List<LatLng>): Boolean {
        if (poly.size < 2 || behind.size < 2) return false
        val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
        val end = minOf(cum.last(), BACK_LOOK_M)
        var run = 0.0
        var m = BACK_SKIP_M
        while (m + BACK_STEP_M <= end) {
            val p = app.vela.core.nav.RouteProjection.pointAt(poly, cum, m)
            val q = app.vela.core.nav.RouteProjection.pointAt(poly, cum, m + BACK_STEP_M)
            val dir = bearingDeg(p, q)
            // The nearest stretch of the track, and the way the car drove it.
            var best = Double.MAX_VALUE
            var trackDir = 0.0
            for (i in 1 until behind.size) {
                val a = behind[i - 1]; val b = behind[i]
                if (a.distanceTo(b) < 1.0) continue
                val d = distToSegment(p, a, b)
                if (d < best) { best = d; trackDir = bearingDeg(a, b) }
            }
            val opposite = best <= BACK_NEAR_M && angleBetween(dir, trackDir) > BACK_OPPOSITE_DEG
            run = if (opposite) run + BACK_STEP_M else 0.0
            if (run >= BACK_RUN_M) return true
            m += BACK_STEP_M
        }
        return false
    }
    /**
     * True when [poly] begins by backing up: a point of its first [BEHIND_LOOK_M] lies more than
     * [BEHIND_M] behind its start along [headingDeg]. A U-turn to the street just passed does,
     * however soon it turns off again; [startsAgainst] read 15 m back and then up a cross street
     * as setting off sideways. A turn at the junction the car is crossing lies a few meters
     * behind at most, and a loop ramp only comes back behind its start much further on.
     */
    internal fun startsBehind(poly: List<LatLng>, headingDeg: Double): Boolean {
        if (poly.size < 2) return false
        val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
        val a = poly.first()
        val k = kotlin.math.cos(Math.toRadians(a.lat)) * 111_320.0
        val hx = kotlin.math.sin(Math.toRadians(headingDeg)); val hy = kotlin.math.cos(Math.toRadians(headingDeg))
        var m = 0.0
        val end = minOf(cum.last(), BEHIND_LOOK_M)
        while (m <= end) {
            val p = app.vela.core.nav.RouteProjection.pointAt(poly, cum, m)
            val ahead = (p.lng - a.lng) * k * hx + (p.lat - a.lat) * 111_320.0 * hy
            if (ahead < -BEHIND_M) return true
            m += BACK_STEP_M
        }
        return false
    }
    private const val BEHIND_LOOK_M = 60.0
    private const val BEHIND_M = 12.0

    /**
     * True when [poly] turns round on itself within its first [SELF_LOOK_M], or by [upToM] (the
     * end of its first leg) when that comes first: [SELF_RUN_M] or more of it runs back within
     * [SELF_NEAR_M] of its own earlier line, the opposite way. A route that sends the car on to a
     * U-turn in the road, or up a side street to turn there and come back, does. [goesBack]
     * misses both: the road the route comes back along is one the car has not driven yet. The
     * line within [SELF_GAP_M] behind each point is left out, where it is the same stretch of
     * road. A switchback's legs part too soon to count.
     */
    internal fun doublesBack(poly: List<LatLng>, upToM: Double = Double.MAX_VALUE): Boolean {
        if (poly.size < 2) return false
        val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
        val end = minOf(cum.last(), SELF_LOOK_M, upToM)
        var run = 0.0
        var m = SELF_GAP_M
        while (m + BACK_STEP_M <= end) {
            val p = app.vela.core.nav.RouteProjection.pointAt(poly, cum, m)
            val q = app.vela.core.nav.RouteProjection.pointAt(poly, cum, m + BACK_STEP_M)
            val dir = bearingDeg(p, q)
            // The nearest stretch of the line up to SELF_GAP_M before this point, and its way.
            val limit = m - SELF_GAP_M
            var best = Double.MAX_VALUE
            var lineDir = 0.0
            for (i in 1 until poly.size) {
                if (cum[i - 1] >= limit) break
                val a = poly[i - 1]
                val b = if (cum[i] <= limit) poly[i] else app.vela.core.nav.RouteProjection.pointAt(poly, cum, limit)
                if (a.distanceTo(b) < 1.0) continue
                val d = distToSegment(p, a, b)
                if (d < best) { best = d; lineDir = bearingDeg(a, b) }
            }
            val opposite = best <= SELF_NEAR_M && angleBetween(dir, lineDir) > BACK_OPPOSITE_DEG
            run = if (opposite) run + BACK_STEP_M else 0.0
            if (run >= SELF_RUN_M) return true
            m += BACK_STEP_M
        }
        return false
    }
    private const val SELF_LOOK_M = 1500.0
    private const val SELF_GAP_M = 40.0
    private const val SELF_NEAR_M = 15.0
    private const val SELF_RUN_M = 50.0

    /**
     * True when [route] leaves its road and comes back onto it in a loop that starts within its
     * first [LOOP_LOOK_M], or by [upToM] (the end of its first leg) when that comes first:
     * - [LOOP_RUN_M] or more of its line runs over its own earlier line again the same way, within
     *   [LOOP_NEAR_M], at least [LOOP_GAP_M] along from it: off the road, round, and back onto it
     *   behind where it left.
     * - [LOOP_TURNS] or more plain turns, each within [LOOP_SHORT_M] of the one before, after which
     *   [LOOP_RUN_M] or more of the line, in the [LOOP_BACK_M] past the last of them, runs along its
     *   line from before the first, either way, within [LOOP_BACK_NEAR_M] and [LOOP_ALONG_DEG]:
     *   round a block and back onto the road it left. Back down the far side of a divided road,
     *   that turns the car round where one turn at the end of the ramp would; [doublesBack] reads
     *   [SELF_NEAR_M] only, and the carriageways lie further apart.
     * Either within [LOOP_SKIP_M] of the start is the way out of a lot or a drive, which every
     * route from there shares. A switchback, a loop ramp and one turn round at an interchange make
     * no such cluster, and none of them runs the same way twice. A road left and joined again
     * further on is a detour, not a loop, and is left to the times.
     */
    internal fun loopsBack(route: Route, upToM: Double = Double.MAX_VALUE): Boolean {
        val poly = route.polyline
        if (poly.size < 2) return false
        val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
        val look = minOf(cum.last(), LOOP_LOOK_M, upToM)
        if (look <= LOOP_GAP_M) return false
        val grid = SegmentGrid(poly, cum)
        return runsSameWayAgain(poly, cum, grid, look, minOf(cum.last(), upToM)) || turnsComeBack(route, poly, cum, grid, look, minOf(cum.last(), upToM))
    }

    /** [loopsBack]'s first shape: a stretch of the line from [LOOP_GAP_M] on, as far as [end],
     *  over its own line from [LOOP_SKIP_M] to [look] the same way. */
    private fun runsSameWayAgain(poly: List<LatLng>, cum: DoubleArray, grid: SegmentGrid, look: Double, end: Double): Boolean {
        var run = 0.0
        var m = LOOP_GAP_M
        val stop = minOf(end, look + LOOP_BACK_M)
        while (m + BACK_STEP_M <= stop) {
            val dir = lineDirAt(poly, cum, m)
            val limit = minOf(m - LOOP_GAP_M, look)
            val same = grid.allAlong(app.vela.core.nav.RouteProjection.pointAt(poly, cum, m), LOOP_NEAR_M)
                .any { a -> a in LOOP_SKIP_M..limit && angleBetween(dir, lineDirAt(poly, cum, a)) <= LOOP_ALONG_DEG }
            run = if (same) run + BACK_STEP_M else 0.0
            if (run >= LOOP_RUN_M) return true
            m += BACK_STEP_M
        }
        return false
    }

    /** [loopsBack]'s second shape: a cluster of short plain turns from [LOOP_SKIP_M] to [look]
     *  whose line after it, as far as [end], runs along its line before it. A step sits at the
     *  sum of the steps before it. */
    private fun turnsComeBack(route: Route, poly: List<LatLng>, cum: DoubleArray, grid: SegmentGrid, look: Double, end: Double): Boolean {
        val ms = route.maneuvers
        val turnsAt = ArrayList<Double>()
        var at = 0.0
        for (m in ms) {
            if (m.type in LOOP_TURN_TYPES) turnsAt += at
            at += m.distanceMeters
        }
        var i = 0
        while (i < turnsAt.size) {
            var j = i
            while (j + 1 < turnsAt.size && turnsAt[j + 1] - turnsAt[j] <= LOOP_SHORT_M) j++
            val first = turnsAt[i]
            if (j - i + 1 >= LOOP_TURNS && first in LOOP_SKIP_M..look && runsAlongBefore(poly, cum, grid, first, turnsAt[j], end)) return true
            i = j + 1
        }
        return false
    }

    /** Whether [LOOP_RUN_M] of the line from [from] on, at most [LOOP_BACK_M] and never past
     *  [end], runs along the line before [before], either way. */
    private fun runsAlongBefore(poly: List<LatLng>, cum: DoubleArray, grid: SegmentGrid, before: Double, from: Double, end: Double): Boolean {
        var run = 0.0
        var m = from
        val stop = minOf(end, from + LOOP_BACK_M)
        while (m + BACK_STEP_M <= stop) {
            val dir = lineDirAt(poly, cum, m)
            val along = grid.allAlong(app.vela.core.nav.RouteProjection.pointAt(poly, cum, m), LOOP_BACK_NEAR_M).any { a ->
                a <= before && angleBetween(dir, lineDirAt(poly, cum, a)).let { it <= LOOP_ALONG_DEG || it >= 180.0 - LOOP_ALONG_DEG }
            }
            run = if (along) run + BACK_STEP_M else 0.0
            if (run >= LOOP_RUN_M) return true
            m += BACK_STEP_M
        }
        return false
    }

    /** The way the line runs at [m] along it, over the next [BACK_STEP_M]. */
    private fun lineDirAt(poly: List<LatLng>, cum: DoubleArray, m: Double): Double {
        val a = app.vela.core.nav.RouteProjection.pointAt(poly, cum, minOf(m, cum.last() - BACK_STEP_M).coerceAtLeast(0.0))
        val b = app.vela.core.nav.RouteProjection.pointAt(poly, cum, minOf(m + BACK_STEP_M, cum.last()))
        return bearingDeg(a, b)
    }

    private val LOOP_TURN_TYPES = setOf(
        ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT,
        ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT, ManeuverType.UTURN,
    )
    /** A loop is judged when it starts this far along the route at most: the road the car is on,
     *  to the next interchange on a highway. */
    private const val LOOP_LOOK_M = 5000.0
    /** A stretch run again the same way is at least this far along from the first time. A loop
     *  round the smallest block is longer. */
    private const val LOOP_GAP_M = 100.0
    /** Run again the same way: within this of the first time, the same carriageway. */
    private const val LOOP_NEAR_M = 15.0
    /** How much of the line must run back over or along the road for a loop. */
    private const val LOOP_RUN_M = 50.0
    /** Plain turns in a cluster. Round a block takes three and the turn back onto the road. */
    private const val LOOP_TURNS = 4
    /** Each turn of a cluster within this of the one before it. */
    private const val LOOP_SHORT_M = 120.0
    /** A loop or a cluster nearer the start than this is the way out of where the car is. */
    private const val LOOP_SKIP_M = 100.0
    /** After a cluster, the line back along the road is looked for this far. */
    private const val LOOP_BACK_M = 1500.0
    /** Back along the road it left: within this of its line, the far side of a divided road. */
    private const val LOOP_BACK_NEAR_M = 25.0
    /** Along a road, either way: within this of its direction. */
    private const val LOOP_ALONG_DEG = 45.0

    /**
     * The part of the car's track [behind] (oldest first) driven since it last turned round: the
     * newest stretch more than [BACK_OPPOSITE_DEG] off the way it goes now ([headingDeg], else
     * the direction of its newest [TURN_REF_M]), and everything before it, is dropped. A car
     * that has made its own U-turn goes back along the road it came by, and a route on that way
     * does not turn it round again. A corner is kept.
     */
    internal fun sinceTurnRound(behind: List<LatLng>, headingDeg: Double? = null): List<LatLng> {
        if (behind.size < 3) return behind
        val ref = headingDeg ?: run {
            val last = behind.last()
            var i = behind.size - 2
            while (i > 0 && behind[i].distanceTo(last) < TURN_REF_M) i--
            if (behind[i].distanceTo(last) < TURN_MIN_SEG_M) return behind
            bearingDeg(behind[i], last)
        }
        for (i in behind.size - 1 downTo 1) {
            val a = behind[i - 1]; val b = behind[i]
            if (a.distanceTo(b) < TURN_MIN_SEG_M) continue
            if (angleBetween(bearingDeg(a, b), ref) > BACK_OPPOSITE_DEG) return behind.subList(i, behind.size)
        }
        return behind
    }

    /**
     * Whether a stopped car still points the way it was last going: [course], shown at [at], against
     * its [track] since (oldest first, ending where it is). Under the heading speed a car can crawl
     * round a corner or turn in the road and show no course. Once it is [HELD_TURN_CHECK_M] from
     * [at], the bearing of the newest [HELD_TURN_CHECK_M] of the track decides: more than
     * [HELD_TURN_MAX_DEG] off [course], the course is no longer the car's.
     */
    internal fun courseStillHeld(course: Double, at: LatLng, track: List<LatLng>): Boolean {
        val here = track.lastOrNull() ?: return true
        if (at.distanceTo(here) < HELD_TURN_CHECK_M) return true
        var i = track.size - 2
        while (i >= 0 && track[i].distanceTo(here) < HELD_TURN_CHECK_M) i--
        val from = if (i >= 0) track[i] else at
        if (from.distanceTo(here) < HELD_TURN_CHECK_M) return true
        return angleBetween(bearingDeg(from, here), course) <= HELD_TURN_MAX_DEG
    }
    const val HELD_TURN_CHECK_M = 10.0
    const val HELD_TURN_MAX_DEG = 45.0

    private const val TURN_REF_M = 15.0
    private const val TURN_MIN_SEG_M = 2.0

    private const val BACK_LOOK_M = 400.0
    private const val BACK_SKIP_M = 10.0
    private const val BACK_STEP_M = 5.0
    private const val BACK_NEAR_M = 25.0
    private const val BACK_RUN_M = 30.0
    private const val BACK_OPPOSITE_DEG = 135.0

    private fun bearingDeg(a: LatLng, b: LatLng): Double {
        val k = kotlin.math.cos(Math.toRadians(a.lat))
        return (Math.toDegrees(kotlin.math.atan2((b.lng - a.lng) * k, b.lat - a.lat)) + 360.0) % 360.0
    }
    private fun angleBetween(x: Double, y: Double): Double = kotlin.math.abs((x - y + 540.0) % 360.0 - 180.0)
    /** Meters from [p] to the segment [a]-[b], on a local flat projection. */
    private fun distToSegment(p: LatLng, a: LatLng, b: LatLng): Double {
        val k = kotlin.math.cos(Math.toRadians(a.lat)) * 111_320.0
        val bx = (b.lng - a.lng) * k; val by = (b.lat - a.lat) * 111_320.0
        val px = (p.lng - a.lng) * k; val py = (p.lat - a.lat) * 111_320.0
        val len2 = bx * bx + by * by
        val t = if (len2 <= 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
        return kotlin.math.hypot(px - t * bx, py - t * by)
    }

    /**
     * The routes a reroute may lead with, given the way the car is going: Google's (the list
     * [forwardChoice] keeps) and the open router's, reordered. A route [back] is one that turns
     * the car round ([startsAgainst] the heading, [goesBack] along its track, or [doublesBack]
     * on its own line), and [now] one
     * that does so where the car is rather than further on. A route that goes on beats one that
     * turns the car round further on (round a block, back from the next exit), which beats one
     * that turns it round where it is, while it costs no more than [FORWARD_MAX_EXTRA_S] or
     * [FORWARD_MAX_EXTRA_SHARE] over the best ([turnRank]). The open router's best can turn
     * round too, though it was asked with the heading: one of its alternates that turns round
     * less leads instead, and Google's best is set aside only for an open route that turns
     * round less than it.
     */
    internal fun forwardPick(
        google: List<Route>, open: List<Route>, back: (Route) -> Boolean, now: (Route) -> Boolean = { false },
    ): Pair<List<Route>, List<Route>> {
        val rank = { r: Route -> turnRank(r, back, now) }
        val top = open.firstOrNull()
        val lead = if (top != null && rank(top) > 0) open.filter { r ->
            rank(r) < rank(top) && r.durationSeconds - top.durationSeconds <= maxOf(FORWARD_MAX_EXTRA_S, top.durationSeconds * FORWARD_MAX_EXTRA_SHARE)
        }.minByOrNull(rank) else null
        val ordered = if (lead != null) listOf(lead) + open.filter { it !== lead } else open
        val openLead = ordered.firstOrNull()
        return forwardChoice(google, rank, openLead?.let(rank), openLead?.durationSeconds, openLead?.distanceMeters) to ordered
    }

    /** One router's [routes] for a reroute, reordered: when its first turns the car round, the
     *  route of the lowest [rank] ([turnRank]) that costs no more than the [forwardPick]
     *  allowance over it leads. For answers with no other router's to weigh them against: Google's
     *  with the open router out, the phone's. */
    internal fun leastTurning(routes: List<Route>, rank: (Route) -> Int): List<Route> {
        val top = routes.firstOrNull() ?: return routes
        if (rank(top) == 0) return routes
        fun eta(r: Route) = r.durationInTrafficSeconds ?: r.durationSeconds
        val allowance = maxOf(FORWARD_MAX_EXTRA_S, eta(top) * FORWARD_MAX_EXTRA_SHARE)
        val lead = routes.filter { rank(it) < rank(top) && eta(it) - eta(top) <= allowance }.minByOrNull(rank) ?: return routes
        return listOf(lead) + routes.filter { it !== lead }
    }

    /** How much [r] turns the car round: 0 it goes on, 1 it turns round further on, 2 it turns
     *  round where the car is ([back] and [now] as in [forwardPick]). */
    internal fun turnRank(r: Route, back: (Route) -> Boolean, now: (Route) -> Boolean): Int =
        if (!back(r)) 0 else if (now(r)) 2 else 1

    /** A reroute's [sorted] routes with the first of them that turns the car round no more than
     *  [lead], the route [forwardPick] chose, moved to the front. The sort is by time alone, and put
     *  a route that turns round a minute sooner ahead of the one that goes on. */
    internal fun leadFirst(sorted: List<Route>, lead: Route, rank: (Route) -> Int): List<Route> {
        val most = rank(lead)
        val first = sorted.firstOrNull { rank(it) <= most } ?: return sorted
        return if (first === sorted.first()) sorted else listOf(first) + sorted.filter { it !== first }
    }

    /** Going on instead of turning around may cost this much over Google's best route... */
    const val FORWARD_MAX_EXTRA_S = 180.0
    /** ...or this share of the best route's time, when that is more. */
    const val FORWARD_MAX_EXTRA_SHARE = 0.08

    /**
     * Which of Google's routes a reroute may follow, given the way the car is going. Google is
     * asked without a heading, so its best route can start back the way the car came, and a
     * route that tells a moving car to turn around is set aside for one that goes on
     * ([startsAgainst]). Only while going on costs little, though: past [FORWARD_MAX_EXTRA_S]
     * (or [FORWARD_MAX_EXTRA_SHARE] of the best time) turning around is the fast way. Without
     * the limit a forward alternate 20 minutes longer was taken over the best route.
     *
     * The result leads with the route to follow. Empty means the open router's own route, which
     * was asked WITH the heading and usually goes round the block: [openSeconds] is its time,
     * free of traffic, compared with the best route's time free of traffic. The open router's
     * clock runs fast, so with [openMeters] its time is first put on Google's: the route's
     * length at the best route's average speed, within the 0.5 to 3 the other rebasing uses.
     * Raw, a way round that was really nine minutes longer read as a minute shorter.
     */
    internal fun forwardChoice(google: List<Route>, headingDeg: Double, openSeconds: Double?, openMeters: Double? = null): List<Route> =
        forwardChoice(google, { startsAgainst(it.polyline, headingDeg) }, openSeconds, openMeters)

    /** [forwardChoice] with the test for a route that turns the car round given as [back]; a
     *  given [openSeconds] is an open route that goes on. */
    internal fun forwardChoice(google: List<Route>, back: (Route) -> Boolean, openSeconds: Double?, openMeters: Double? = null): List<Route> =
        forwardChoice(google, { if (back(it)) 1 else 0 }, if (openSeconds != null) 0 else null, openSeconds, openMeters)

    /** [forwardChoice] by [turnRank]: [rank] of each route, and [openRank] of the open router's
     *  route that leads. Google's best stands unless a route of a lower rank costs little more,
     *  Google's own first, then the open router's. */
    internal fun forwardChoice(google: List<Route>, rank: (Route) -> Int, openRank: Int?, openSeconds: Double?, openMeters: Double?): List<Route> {
        if (google.isEmpty()) return google
        fun eta(r: Route) = r.durationInTrafficSeconds ?: r.durationSeconds
        val best = google.minByOrNull { eta(it) }!!
        val bestRank = rank(best)
        if (bestRank == 0) return google.filter { rank(it) == 0 }
        val allowance = maxOf(FORWARD_MAX_EXTRA_S, eta(best) * FORWARD_MAX_EXTRA_SHARE)
        val openAffordable = openSeconds != null && openSeconds > 0.0 && run {
            val cal = if (openMeters != null && openMeters > 0.0 && best.distanceMeters > 0.0 && best.durationSeconds > 0.0)
                ((openMeters / openSeconds) / (best.distanceMeters / best.durationSeconds)).coerceIn(0.5, 3.0) else 1.0
            openSeconds * cal - best.durationSeconds <= allowance
        }
        for (tier in 0 until bestRank) {
            val affordable = google.filter { rank(it) == tier && eta(it) - eta(best) <= allowance }
            if (affordable.isNotEmpty()) return affordable
            if (openRank == tier && openAffordable) return emptyList()
        }
        return listOf(best) + google.filter { it !== best }
    }

    /** True if Google's traffic-aware route [google] takes a meaningfully DIFFERENT path than
     *  OSRM's free-flow [osrm] — i.e. Google rerouted around a jam. Samples points along Google's
     *  line and checks whether any strays > [thresholdM] from OSRM's line. */
    internal fun divergent(osrm: Route, google: Route, thresholdM: Double = 700.0): Boolean {
        val a = osrm.polyline
        val b = google.polyline
        if (a.size < 2 || b.size < 2) return false
        return (1..5).any { k ->
            val p = b[(b.size * k / 6).coerceIn(0, b.size - 1)]
            a.minOf { p.distanceTo(it) } > thresholdM
        }
    }

    /**
     * True when a point of [open], read every [stepM] meters along it, lies farther than [thresholdM]
     * from every segment of [google]: the other half of [divergent], which reads only Google's line.
     * An open route that runs out along a freeway one exit the wrong way and comes back stays near
     * Google's line at every point of Google's, so only this side sees it.
     */
    internal fun strays(open: List<LatLng>, google: List<LatLng>, thresholdM: Double, stepM: Double): Boolean {
        if (open.size < 2 || google.size < 2 || stepM <= 0.0) return false
        val cum = app.vela.core.nav.RouteProjection.cumulative(open)
        val total = cum.last()
        var hint = 0
        var m = 0.0
        while (m <= total) {
            val p = app.vela.core.nav.RouteProjection.pointAt(open, cum, m)
            hint = segmentWithin(google, p, thresholdM, hint) ?: return true
            m += stepM
        }
        return false
    }

    /** The index of a segment of [line] within [tolM] of [p], looked for outward from [hint]
     *  (the open route's points come in order, so the last match is usually next to the next
     *  one), or null when none is. */
    private fun segmentWithin(line: List<LatLng>, p: LatLng, tolM: Double, hint: Int): Int? {
        val n = line.size - 1
        val k = Math.cos(Math.toRadians(p.lat))
        val tolDeg = tolM / 111_320.0
        val tol2 = tolDeg * tolDeg
        fun near(i: Int): Boolean {
            val a = line[i]; val b = line[i + 1]
            val bx = (b.lng - a.lng) * k; val by = b.lat - a.lat
            val px = (p.lng - a.lng) * k; val py = p.lat - a.lat
            val len2 = bx * bx + by * by
            val t = if (len2 <= 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
            val dx = px - bx * t; val dy = py - by * t
            return dx * dx + dy * dy <= tol2
        }
        val h = hint.coerceIn(0, n - 1)
        for (d in 0 until n) {
            val up = h + d
            val down = h - d
            if (up < n && near(up)) return up
            if (d > 0 && down >= 0 && near(down)) return down
            if (up >= n && down < 0) break
        }
        return null
    }

    /** True when [candidate] runs on [current]'s roads all the way: every point read along it
     *  (every [STEP_M] or more, at most [SAME_ROAD_SAMPLES] of them, past its first
     *  [skipM]) lies within [tolM] of [current]'s line. [divergent]'s five samples at
     *  250 m cannot tell a parallel street from the same road; this can. */
    internal fun sameRoad(current: List<LatLng>, candidate: List<LatLng>, tolM: Double = SAME_ROAD_TOL_M, skipM: Double = SAME_ROAD_SKIP_M): Boolean {
        if (current.size < 2 || candidate.size < 2) return false
        val cumCur = app.vela.core.nav.RouteProjection.cumulative(current)
        val cumCand = app.vela.core.nav.RouteProjection.cumulative(candidate)
        val len = cumCand.last()
        if (len <= skipM) return true
        val step = maxOf(SAME_ROAD_STEP_M, (len - skipM) / SAME_ROAD_SAMPLES)
        var m = skipM
        while (m <= len) {
            val p = app.vela.core.nav.RouteProjection.pointAt(candidate, cumCand, m)
            if (app.vela.core.nav.RouteProjection.alongMeters(current, cumCur, p, tolM) == null) return false
            m += step
        }
        return true
    }
    private const val SAME_ROAD_TOL_M = 40.0
    private const val SAME_ROAD_STEP_M = 50.0
    private const val SAME_ROAD_SAMPLES = 400
    private const val SAME_ROAD_SKIP_M = 100.0

    /** Interior points spaced along [poly] to feed OSRM as via-waypoints so it follows that path.
     *  ~[count] of them: dense enough that OSRM's shortest path between consecutive vias IS the road
     *  Google took (a short jam-detour between two sparse vias would otherwise be skipped), yet not so
     *  dense that a via landing on a turn gets swallowed into a via arrive/depart and the turn is lost
     *  (measured ~1-in-10 named-turn loss at 60 vias; negligible at ~12). Only ever used on the
     *  divergent minority of routes, so the tradeoff rides on few requests. */
    /**
     * True when [route] contains a SPUR relative to [course]: a stretch where it keeps traveling
     * but makes little progress along the course, then comes back. That is what a via that snapped
     * onto a side street or off-ramp produces (real drive 2026-09-06, from the trip log: a 121 m
     * out-and-back off a state route, 56 m to the side, turn right / U-turn / turn right, while the
     * car went straight and never came within 47 m of its tip). Neither the snap distance nor the
     * extra length is large in that case, so those checks miss it; this one looks at the shape.
     *
     * Each route vertex is projected onto the course (windowed, both advance together). A stretch
     * begins wherever progress was last normal; over a stretch of at least [SPUR_MIN_M] meters of
     * route in which the best progress along the course is under [SPUR_PROGRESS_FRACTION] of the
     * distance traveled, the route has a spur. The first version of this reset the stretch on any
     * 15 m of forward projection, which a side street leaving at an angle supplies every vertex -
     * it missed the real one. The first and last [SPUR_END_SLACK_M] are exempt: the origin and
     * destination approaches legitimately differ from the course.
     */
    internal fun hasSpur(route: List<LatLng>, course: List<LatLng>): Boolean = spurAt(route, course) != null

    /** Meters along [route] where a spur was detected (see [hasSpur]), or null. */
    internal fun spurAt(route: List<LatLng>, course: List<LatLng>): Double? {
        if (route.size < 3 || course.size < 2) return null
        val cum = app.vela.core.nav.RouteBar.cumulative(course)
        val total = cum.last()
        if (total < SPUR_MIN_M * 3) return null
        // One latitude scale for the whole course (a route spans a few degrees at most): the
        // per-projection cos() was most of the cost on a long route (review 2026-09-06).
        val latScale = Math.cos(Math.toRadians(course[course.size / 2].lat))
        val rcum = app.vela.core.nav.RouteBar.cumulative(route)
        val rtotal = rcum.last()
        var seg = 0
        var stretchStartR = 0.0
        var stretchStartC = 0.0
        var maxC = 0.0
        for (i in route.indices) {
            val p = route[i]
            var best = Double.MAX_VALUE
            var bestAlong = 0.0
            fun scan(a: Int, b: Int) {
                for (k in a..b) {
                    val (along, d) = projectOnSegment(course[k], course[k + 1], cum[k], p, latScale)
                    if (d < best) { best = d; bestAlong = along; seg = k }
                }
            }
            scan((seg - 3).coerceAtLeast(0), (seg + 60).coerceAtMost(course.size - 2))
            if (best > SPUR_LOCAL_M) scan(0, course.size - 2)
            val r = rcum[i]
            if (r < SPUR_END_SLACK_M || r > rtotal - SPUR_END_SLACK_M) {
                stretchStartR = r; stretchStartC = bestAlong; maxC = bestAlong
                continue
            }
            if (bestAlong > maxC) maxC = bestAlong
            val traveled = r - stretchStartR
            val progress = maxC - stretchStartC
            if (traveled >= SPUR_MIN_M && progress < traveled * SPUR_PROGRESS_FRACTION) return r
            if (progress >= traveled * SPUR_NORMAL_FRACTION) {
                stretchStartR = r; stretchStartC = bestAlong; maxC = bestAlong
            }
        }
        return null
    }

    private fun projectOnSegment(a: LatLng, b: LatLng, cumA: Double, p: LatLng, latScale: Double): Pair<Double, Double> {
        val bx = (b.lng - a.lng) * latScale
        val by = b.lat - a.lat
        val px = (p.lng - a.lng) * latScale
        val py = p.lat - a.lat
        val len2 = bx * bx + by * by
        val t = if (len2 <= 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
        val dx = px - bx * t
        val dy = py - by * t
        val segLen = Math.sqrt(len2) * 111_320.0
        return (cumA + segLen * t) to Math.hypot(dx, dy) * 111_320.0
    }

    private const val SPUR_MIN_M = 80.0             // a stretch this long with too little progress is a spur
    private const val SPUR_PROGRESS_FRACTION = 0.45 // progress along the course below this share of distance traveled (a 45-degree stub lands at ~37%)
    private const val SPUR_NORMAL_FRACTION = 0.8    // progress at or above this share = normal driving, stretch resets
    private const val SPUR_END_SLACK_M = 300.0      // origin/destination approaches may differ from the course
    private const val SPUR_LOCAL_M = 200.0          // beyond this from the windowed match, search the whole course

    /**
     * The vias that snap the open router onto [poly] from [origin] (the naming of a provisional
     * Google route). With a departure heading, a sample within [VIA_ORIGIN_CLEAR_M] of the origin
     * is left out: it sits on Google's own start, which Google picked with no heading, and it held
     * a reroute's snap to it. On a real drive the snap began on a cross street, went round a block
     * and crossed the road the car was on.
     */
    internal fun snapVias(poly: List<LatLng>, origin: LatLng, departBearingDeg: Double?): List<LatLng> =
        sampleVias(poly).let { v -> if (departBearingDeg == null) v else v.filter { it.distanceTo(origin) >= VIA_ORIGIN_CLEAR_M } }

    /** See [snapVias]. */
    const val VIA_ORIGIN_CLEAR_M = 150.0

    internal fun sampleVias(poly: List<LatLng>, count: Int = 12): List<LatLng> {
        if (poly.size < 3) return emptyList() // need at least one interior point
        val interior = poly.size - 2
        val n = count.coerceAtMost(interior)
        return (1..n).map { poly[(1 + (interior - 1).toLong() * (it - 1) / (n - 1).coerceAtLeast(1)).toInt()] }
    }

    /** How far a stop may sit from Google's line before the reply is judged to have IGNORED it. A
     *  stop is routinely set back from the road (a mall lot, a driveway), so this is generous; the
     *  direct trip runs whole kilometers from a stop that was meant to bend it. */
    internal const val STOP_ON_LINE_M = 250.0

    /** The vertex of [poly] nearest each of [stops], in order, or null when a stop is farther than
     *  [tolM] from the line or the stops do not follow it in trip order. Google's geometry is dense
     *  (a vertex every few tens of meters), so nearest-vertex is within a pixel of a true projection
     *  and needs no per-segment math. */
    internal fun stopIndicesOn(poly: List<LatLng>, stops: List<LatLng>, tolM: Double = STOP_ON_LINE_M): List<Int>? {
        if (poly.size < 2) return null
        var from = 0
        val out = ArrayList<Int>(stops.size)
        for (stop in stops) {
            var best = -1; var bestD = Double.MAX_VALUE
            for (i in from until poly.size) {
                val d = poly[i].distanceTo(stop)
                if (d < bestD) { bestD = d; best = i }
            }
            if (best < 0 || bestD > tolM) return null
            out += best
            from = best
        }
        return out
    }

    /** Whether Google's reply actually went THROUGH the stops it was asked for (issue #600, 2026-09-21).
     *  A template drift that dropped the waypoint groups would hand back the direct trip and read as
     *  a valid route; this is the guard that turns that into the old direct-trip handling. */
    internal fun stopsOnLine(poly: List<LatLng>, stops: List<LatLng>, tolM: Double = STOP_ON_LINE_M): Boolean =
        stops.isEmpty() || stopIndicesOn(poly, stops, tolM) != null

    /** The via list for snapping the open router onto Google's line on a trip WITH stops: the
     *  samples of each leg of [poly] (split at the stops) with the real stop between them, so the
     *  snapped route bends where Google's did and still calls at every stop. Null when a stop is not
     *  on the line. The caller passes the stops' positions in the result as [routeVia]'s `looseVias`:
     *  only the SAMPLED points are on the carriageway by construction, and a stop that snaps far
     *  (a mall lot, a driveway) is a stop, not the appendix the strict check refuses. */
    internal fun sampleViasThrough(poly: List<LatLng>, stops: List<LatLng>, perLeg: Int = 12): List<LatLng>? {
        val idx = stopIndicesOn(poly, stops) ?: return null
        val out = ArrayList<LatLng>()
        var start = 0
        for ((k, at) in idx.withIndex()) {
            out += sampleVias(poly.subList(start, at + 1), perLeg)
            out += stops[k]
            start = at
        }
        out += sampleVias(poly.subList(start, poly.size), perLeg)
        return out
    }
}
