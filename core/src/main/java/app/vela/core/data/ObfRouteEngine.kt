package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.TravelMode
import net.osmand.binary.BinaryMapIndexReader
import net.osmand.data.LatLon
import net.osmand.binary.RouteDataObject
import net.osmand.router.RoutePlannerFrontEnd
import net.osmand.router.RoutingContext
import net.osmand.router.RouteSegmentResult
import net.osmand.router.RoutingConfiguration
import net.osmand.router.TurnType
import net.osmand.util.MapUtils
import org.json.JSONArray
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap

/**
 * On-device routing from OsmAnd `.obf` region files - the successor to [GraphHopperRouteEngine]
 * (issue #214: a whole-country GraphHopper graph + place pack landed at ~8 GB; the obf routing
 * section for the same data measures ~4x smaller, and one obf will eventually also carry the POI +
 * address search the place packs do today). The router is OsmAnd's own pure-Java engine (GPLv3,
 * vendored jars in `core/libs`, fetched from the `obf-runtime` release in CI), which computes
 * routes DYNAMICALLY from attributes in the file - so avoid-tolls / avoid-motorways work offline
 * with no precomputed profiles, and bicycle/pedestrian come free from the same file.
 *
 * [obfRoot] holds `<regionId>.obf` files plus an `index.json` (`[{id, bbox:[S,W,N,E]}]`) written by
 * the app-side store on install; per trip the engine picks the smallest region covering BOTH
 * endpoints, same rule as GraphHopper (an obf routes only within itself; cross-region falls back
 * online). Readers are opened once per region and cached; the actual route calc is serialized on
 * one lock - the routing context is single-use and offline routing is one-at-a-time in practice.
 *
 * The trade against GraphHopper CH is calc time: no precomputed shortcuts, so a cross-city route
 * costs seconds instead of ~200 ms. Offline is Vela's FALLBACK router (online OSRM is primary), so
 * download size wins over calc speed here (user call, 2026-07-23). OsmAnd's HH precomputed mode is
 * a prerequisite for long offline routes, not an optimization: without it a long route can exceed
 * [MEMORY_MB] and fail outright, so until the bake generates HH, offline obf routing is a
 * city/metro feature.
 */
class ObfRouteEngine(private val obfRootOf: () -> File) : RouteEngine {
    constructor(root: File) : this({ root })
    private val obfRoot: File get() = obfRootOf()

    private data class Region(val id: String, val s: Double, val w: Double, val n: Double, val e: Double) {
        fun covers(p: LatLng) = OfflinePhrases.inBox(s, w, n, e, p.lat, p.lng)
        val box get() = doubleArrayOf(s, w, n, e)
    }

    private val readers = ConcurrentHashMap<String, BinaryMapIndexReader>()
    private val failed = ConcurrentHashMap.newKeySet<String>()
    private val routeLock = Any()

    init {
        // OsmAnd logs through commons-logging, whose runtime DISCOVERY NPEs on Android (it probes
        // system properties that are null on ART) - which broke BinaryMapIndexReader's static init
        // and with it every obf open. Pinning the implementation skips discovery entirely.
        if (System.getProperty(JCL_LOG_PROP) == null) {
            System.setProperty(JCL_LOG_PROP, "org.apache.commons.logging.impl.SimpleLog")
        }
        // searchRoute unconditionally asks PlatformUtil for the world-regions index (its
        // missing-maps suggestion feature, which Vela has no UI for) and the default lazy init
        // opens regions.ocbf off the working directory - on Android that is / and read-only, so
        // EROFS killed every route. Pre-seed the holder with the no-file constructor and keep the
        // feature off so the empty index is never consulted.
        RoutePlannerFrontEnd.CALCULATE_MISSING_MAPS = false
        // The highway-hierarchy router also asks it which OsmAnd download regions hold the trip's
        // ends, and a regions object with no index throws ("Reader == null"). Answering "none"
        // is what HH reads as "no restriction" (containsStartEndRegion), so the stub says that.
        runCatching {
            net.osmand.PlatformUtil.setOsmandRegions(object : net.osmand.map.OsmandRegions(false) {
                override fun getRegionsToDownload(lat: Double, lon: Double): MutableList<net.osmand.binary.BinaryMapDataObject> = mutableListOf()
            })
        }
    }

    override fun isReady(mode: TravelMode): Boolean =
        profileFor(mode) != null && regions().any { it.id !in failed && hasObf(it.id) }

    override fun covers(origin: LatLng, destination: LatLng, mode: TravelMode): Boolean =
        profileFor(mode) != null && candidatesFor(origin, destination, regions(), log = false) != null

    /** The installed regions a trip can route over, or null when their union does not cover both
     *  ends. MULTI-FILE routing (2026-08-03): OsmAnd's router reads across obf files natively (the
     *  OsmAnd app itself ships one file per region and routes over all of them), so the router gets
     *  EVERY installed region that intersects the trip's padded bounding box rather than one file
     *  covering both endpoints. This is what lets big countries ship as CI-bakeable sub-region
     *  pieces behind a single country button: a route across a Land border pulls road tiles from
     *  both files. The pad (a quarter of the span, floored at ~30 km) covers detours that bow
     *  outside the endpoints' box. Both early outs log: a silent empty here read as "No drive route
     *  found" with nothing to go on (2026-09-14, a simulated origin outside the region looked like
     *  a broken file). */
    private fun candidatesFor(origin: LatLng, destination: LatLng, all: List<Region>, log: Boolean = true): List<Region>? {
        val boxes = all.filter { it.id !in failed }.map { it.box }
        val keep = tripCandidates(boxes, origin, destination)
        val cands = all.filter { it.id !in failed }.filterIndexed { i, _ -> i in keep }
        if (!log) return cands.takeIf { c -> c.isNotEmpty() && c.any { it.covers(origin) } && c.any { it.covers(destination) } }
        android.util.Log.d(TAG, "route: ${all.size} installed, ${cands.size} intersecting trip box")
        val originIn = cands.any { it.covers(origin) }
        val destIn = cands.any { it.covers(destination) }
        if (!originIn || !destIn) {
            android.util.Log.d(TAG, "route: endpoint outside installed data (origin in=$originIn, destination in=$destIn)")
            return null
        }
        return cands
    }

    override fun route(origin: LatLng, destination: LatLng, mode: TravelMode, avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, departBearingDeg: Double?, maxMs: Long?): List<Route> {
        val profile = profileFor(mode) ?: return emptyList()
        val cands = candidatesFor(origin, destination, regions()) ?: return emptyList()
        val readers = cands.mapNotNull { reader(it) }
        if (readers.isEmpty()) {
            android.util.Log.w(TAG, "route $mode: no readable file among ${cands.map { it.id }} (failed=${failed})")
            return emptyList()
        }
        run {
            val startMs = System.currentTimeMillis()
            val progress = net.osmand.router.RouteCalculationProgress()
            try {
                val segments = synchronized(routeLock) {
                    // The wait for the lock counts: a caller that has already given up gets nothing started.
                    val leftMs = maxMs?.let { it - (System.currentTimeMillis() - startMs) }
                    if (leftMs != null && leftMs <= 0) return emptyList()
                    val params = buildMap {
                        // routing.xml parameter ids - the router excludes matching roads at
                        // calc time, no baked profiles needed (unlike the GraphHopper CH pair).
                        if (avoidTolls) put("avoid_toll", "true")
                        if (avoidHighways) put("avoid_motorway", "true") // the car profile's id (avoid_highway is horse riding only)
                        // `avoid_ferries` is the car profile parameter id in the vendored
                        // routing.xml. DRIVE only, like the chip.
                        if (avoidFerries && mode == TravelMode.DRIVE) put("avoid_ferries", "true")
                    }
                    val config = builder().build(
                        profile,
                        RoutingConfiguration.RoutingMemoryLimits(MEMORY_MB, NATIVE_MEMORY_MB),
                        params,
                    )
                    // A reroute starts the way the car is pointing (issue #557 fallback). OsmAnd's
                    // own app sets this from Location.getBearing() / 180 * PI: compass radians,
                    // clockwise from north, which is what RouteDataObject.directionRoute returns
                    // (checked in the vendored bytecode). A soft preference, not a hard filter.
                    if (departBearingDeg != null) config.initialDirection = departBearingDeg / 180.0 * Math.PI
                    val fe = RoutePlannerFrontEnd()
                    // Highway hierarchy (SPEC 4.5): a region baked with it routes a long trip over
                    // precomputed shortcuts in well under a second and a fraction of the memory,
                    // where the plain search runs out of MEMORY_MB on a dense network. Car and bike
                    // (the bake builds both profiles; walking has none). With an avoid too: the bake adds a set for
                    // avoid_motorway and the router filters the default set for tolls and ferries;
                    // a file baked before the avoid set costs about a second before it falls back.
                    // A file without HH, or a trip across two files, falls back to the plain
                    // search inside searchRoute on its own.
                    if (mode == TravelMode.DRIVE || mode == TravelMode.BICYCLE) fe.setDefaultHHRoutingConfig()
                    val ctx = fe.buildRoutingContext(
                        config, null, readers.toTypedArray(),
                        RoutePlannerFrontEnd.RouteCalculationMode.NORMAL,
                    )
                    // Both planners poll this flag; setting it ends the search with an exception.
                    ctx.calculationProgress = progress
                    // A region's BOX can hold the trip while its DATA does not (Northern
                    // California's box reaches across Nevada): the router then snaps each end to
                    // the nearest road it has, tens of kilometers off, and answers a 6 km trip
                    // with a 235 km route between those, or runs out of memory trying. No road
                    // near an end means this file does not cover the trip.
                    for (p in listOf(origin, destination)) {
                        val seg = runCatching { fe.findRouteSegment(p.lat, p.lng, ctx, null) }.getOrNull()
                        if (seg != null && seg.distToProj > ENDPOINT_SNAP_M * ENDPOINT_SNAP_M) {
                            android.util.Log.d(TAG, "route $mode: no road within ${ENDPOINT_SNAP_M.toInt()} m of an end in the installed data (nearest ${"%.0f".format(Math.sqrt(seg.distToProj))} m)")
                            return emptyList()
                        }
                    }
                    val stop = leftMs?.let { ms -> stopper.schedule({ progress.isCancelled = true }, ms, java.util.concurrent.TimeUnit.MILLISECONDS) }
                    try {
                        fe.searchRoute(ctx, LatLon(origin.lat, origin.lng), LatLon(destination.lat, destination.lng), null)
                            ?.list.orEmpty()
                    } finally {
                        stop?.cancel(false)
                    }
                }
                android.util.Log.d(TAG, "route over ${readers.size} file(s): ${segments.size} segments in ${System.currentTimeMillis() - startMs} ms")
                if (segments.isNotEmpty()) {
                    val route = toRoute(segments)
                    // The same rule on the answer, for an end the snap lookup could not place.
                    val a = route.polyline.firstOrNull(); val b = route.polyline.lastOrNull()
                    if (a == null || b == null || a.distanceTo(origin) > ENDPOINT_SNAP_M || b.distanceTo(destination) > ENDPOINT_SNAP_M) {
                        android.util.Log.d(TAG, "route $mode: the route found does not start and end at the trip's ends; the installed data does not cover it")
                        return emptyList()
                    }
                    return listOf(route)
                }
            } catch (e: Throwable) {
                if (progress.isCancelled) {
                    android.util.Log.d(TAG, "route $mode: stopped after ${System.currentTimeMillis() - startMs} ms, the caller's ${maxMs} ms were up")
                    return emptyList()
                }
                // Log loudly; a corrupt file latches failed via reader(). Silent swallowing made
                // a routing failure un-diagnosable on a release build (canary 2026-07-23).
                android.util.Log.w(TAG, "route over ${readers.size} file(s) failed", e)
            }
        }
        return emptyList()
    }

    // Speed-limit lookup context: findRouteSegment wants a RoutingContext over the covering files.
    // Built once per set of covering regions and kept (it holds the road tiles around the puck, so
    // the next lookup 18 m on is a cache hit); a small memory limit so a long drive unloads behind
    // itself. Dropped with the readers in shutdown().
    // Ends a search whose caller has stopped waiting (one idle daemon thread).
    private val stopper = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "obf-route-stop").apply { isDaemon = true } }

    private var limitCtx: RoutingContext? = null
    private var limitCtxKey = ""
    @Volatile private var lastMatchedRoad: RouteDataObject? = null

    override fun clearRoadLimitContinuity() {
        lastMatchedRoad = null
    }

    private data class RoadSnap(
        val road: RouteDataObject,
        val segStart: Int,
        val segEnd: Int,
        val forward: Boolean,
        val preciseX: Int,
        val preciseY: Int,
        val dist2: Double,
    )

    private data class BranchCand(
        val road: RouteDataObject,
        val vertexIdx: Int,
        val forward: Boolean,
        val turnDeg: Double,
    )

    private fun getOrBuildLimitContext(readers: List<BinaryMapIndexReader>, key: String): RoutingContext =
        limitCtx?.takeIf { limitCtxKey == key } ?: RoutePlannerFrontEnd().buildRoutingContext(
            builder().build(
                profileFor(TravelMode.DRIVE)!!,
                RoutingConfiguration.RoutingMemoryLimits(LIMIT_MEMORY_MB, NATIVE_MEMORY_MB),
                emptyMap(),
            ),
            null, readers.toTypedArray(), RoutePlannerFrontEnd.RouteCalculationMode.NORMAL,
        ).also { limitCtx = it; limitCtxKey = key }

    /** Snap ([lat],[lng]) to the best matching drivable road within [LIMIT_SNAP_M], honoring
     *  [headingDeg] when known and preferring a road connected to [prevRoad] within [CONTINUITY_SNAP_M]
     *  to avoid brief swaps onto crossing bridges/underpasses. */
    private fun snapRoad(
        fe: RoutePlannerFrontEnd,
        ctx: RoutingContext,
        lat: Double,
        lng: Double,
        headingDeg: Double?,
        prevRoad: RouteDataObject?,
    ): RoadSnap? {
        val first = fe.findRouteSegment(lat, lng, ctx, null, true, false) ?: return null
        val router = ctx.router
        val profile = ctx.config.router.profile
        var bestAny: RoadSnap? = null
        var bestConnected: RoadSnap? = null
        val all = buildList {
            add(first)
            first.others?.let { addAll(it) }
        }
        for (c in all) {
            if (c.distToProj > LIMIT_SNAP_M * LIMIT_SNAP_M) break
            val r = c.road ?: continue
            if (!router.acceptLine(r) || r.hasPrivateAccess(profile)) continue
            val s0 = c.segmentStart.toInt()
            val s1 = c.segmentEnd.toInt()
            if (s0 !in 0 until r.pointsLength || s1 !in 0 until r.pointsLength || s0 == s1) continue
            val segFwdDeg = segmentBearing31(
                r.getPoint31XTile(s0), r.getPoint31YTile(s0),
                r.getPoint31XTile(s1), r.getPoint31YTile(s1),
            )
            val fwd = matchDirection(headingDeg, segFwdDeg, router.isOneWay(r), SNAP_BEARING_TOL_DEG) ?: continue
            val snap = RoadSnap(r, s0, s1, fwd, c.preciseX, c.preciseY, c.distToProj)
            if (bestAny == null) bestAny = snap
            if (bestConnected == null && prevRoad != null &&
                c.distToProj <= CONTINUITY_SNAP_M * CONTINUITY_SNAP_M &&
                roadsConnected31(prevRoad, r)
            ) {
                bestConnected = snap
                break
            }
        }
        return bestConnected ?: bestAny
    }

    /** The posted limit (km/h) of the road nearest [lat],[lng] matching [headingDeg] when known, or
     *  null when no file covers the point, no road lies within [LIMIT_SNAP_M], the way carries no
     *  maxspeed, or it is derestricted (`maxspeed=none`, which OsmAnd stores as
     *  [RouteDataObject.NONE_MAX_SPEED]; a wrong number on an autobahn is worse than a blank). */
    override fun currentRoadLimit(lat: Double, lng: Double, headingDeg: Double?, recordContinuity: Boolean): Double? {
        val p = LatLng(lat, lng)
        val cands = regions().filter { it.id !in failed && it.covers(p) }.sortedBy { (it.n - it.s) * (it.e - it.w) }
        if (cands.isEmpty()) return null
        val readers = cands.mapNotNull { reader(it) }
        if (readers.isEmpty()) return null
        return runCatching {
            synchronized(routeLock) {
                val key = cands.joinToString(",") { it.id }
                val ctx = getOrBuildLimitContext(readers, key)
                val prev = if (recordContinuity) lastMatchedRoad else null
                val snap = snapRoad(RoutePlannerFrontEnd(), ctx, lat, lng, headingDeg, prev)
                    ?: return@synchronized null
                if (recordContinuity) lastMatchedRoad = snap.road
                obfKmh(snap.road, snap.forward)
            }
        }.getOrNull()
    }

    override fun upcomingRoadLimit(
        poly: List<LatLng>,
        startMeters: Double,
        lookAheadMeters: Double,
        currentLimitKmh: Double?,
        limitSpans: List<app.vela.core.model.LimitSpan>,
    ): Pair<Double, Double>? {
        val base = currentLimitKmh ?: return null
        if (poly.size < 2 || lookAheadMeters < 20.0) return null
        if (limitSpans.isNotEmpty()) {
            return upcomingFromSpans(limitSpans, startMeters, lookAheadMeters, base)
        }
        val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
        val total = cum.last()
        if (startMeters >= total - 30.0) return null
        val startPt = app.vela.core.nav.RouteProjection.pointAt(poly, cum, startMeters)
        val cands = regions().filter { it.id !in failed && it.covers(startPt) }.sortedBy { (it.n - it.s) * (it.e - it.w) }
        if (cands.isEmpty()) return null
        val readers = cands.mapNotNull { reader(it) }
        if (readers.isEmpty()) return null
        return runCatching {
            synchronized(routeLock) {
                val key = cands.joinToString(",") { it.id }
                val ctx = getOrBuildLimitContext(readers, key)
                val fe = RoutePlannerFrontEnd()
                val startBrg = app.vela.core.nav.RouteProjection.bearingAt(poly, cum, startMeters)
                var prevRoad: RouteDataObject? = snapRoad(fe, ctx, startPt.lat, startPt.lng, startBrg, lastMatchedRoad)?.road
                fun limitAtSample(m: Double): Double? {
                    val pt = app.vela.core.nav.RouteProjection.pointAt(poly, cum, m)
                    val brg = app.vela.core.nav.RouteProjection.bearingAt(poly, cum, m)
                    val snap = snapRoad(fe, ctx, pt.lat, pt.lng, brg, prevRoad) ?: return null
                    prevRoad = snap.road
                    return obfKmh(snap.road, snap.forward)
                }
                val endM = minOf(total, startMeters + lookAheadMeters)
                var prevM = startMeters
                var d = startMeters + 15.0
                while (d <= endM) {
                    val kmh = limitAtSample(d)
                    if (kmh != null && kotlin.math.abs(kmh - base) >= 3.0) {
                        val confirmM = minOf(total, d + 25.0)
                        if (confirmM < d + 15.0) break
                        val confirmKmh = limitAtSample(confirmM)
                        if (confirmKmh != null && kotlin.math.abs(confirmKmh - kmh) < 3.0) {
                            var lo = prevM
                            var hi = d
                            while (hi - lo > 10.0) {
                                val mid = (lo + hi) * 0.5
                                val midKmh = limitAtSample(mid)
                                if (midKmh != null && kotlin.math.abs(midKmh - kmh) < 3.0) hi = mid
                                else lo = mid
                            }
                            return@synchronized kmh to maxOf(1.0, hi - startMeters)
                        }
                    }
                    prevM = d
                    d += 40.0
                }
                null
            }
        }.getOrNull()
    }

    override fun upcomingRoadLimitAhead(
        lat: Double,
        lng: Double,
        headingDeg: Double,
        lookAheadMeters: Double,
        currentLimitKmh: Double?,
    ): Pair<Double, Double>? {
        val base = currentLimitKmh ?: return null
        if (lookAheadMeters < 40.0) return null
        val startPt = LatLng(lat, lng)
        val cands = regions().filter { it.id !in failed && it.covers(startPt) }.sortedBy { (it.n - it.s) * (it.e - it.w) }
        if (cands.isEmpty()) return null
        val readers = cands.mapNotNull { reader(it) }
        if (readers.isEmpty()) return null
        return runCatching {
            synchronized(routeLock) {
                val key = cands.joinToString(",") { it.id }
                val ctx = getOrBuildLimitContext(readers, key)
                val fe = RoutePlannerFrontEnd()
                val start = snapRoad(fe, ctx, lat, lng, headingDeg, lastMatchedRoad) ?: return@synchronized null
                var road = start.road
                var forward = start.forward
                var curX = start.preciseX
                var curY = start.preciseY
                var nextIdx = if (forward) start.segEnd else start.segStart
                var prevBrg = headingDeg
                var distM = 0.0
                var pendingKmh: Double? = null
                var pendingAtM = 0.0
                var pendingSpanM = 0.0
                val visited = HashSet<Long>()
                visited.add((road.id shl 1) or (if (forward) 1L else 0L))

                while (distM <= lookAheadMeters + 30.0 && visited.size <= 24) {
                    val step = if (forward) 1 else -1
                    val kmh = obfKmh(road, forward)
                    while (nextIdx in 0 until road.pointsLength) {
                        val vx = road.getPoint31XTile(nextIdx)
                        val vy = road.getPoint31YTile(nextIdx)
                        val segLen = MapUtils.squareRootDist31(curX, curY, vx, vy)
                        if (segLen > 2.0) {
                            val segBrg = segmentBearing31(curX, curY, vx, vy)
                            if (directedAngleDiff(headingDeg, segBrg) > FREE_DRIVE_MAX_DRIFT_DEG ||
                                directedAngleDiff(prevBrg, segBrg) > FREE_DRIVE_MAX_TURN_DEG
                            ) {
                                return@synchronized if (pendingKmh != null && pendingSpanM >= 20.0) pendingKmh to pendingAtM else null
                            }
                            prevBrg = segBrg
                        }
                        if (kmh != null && kotlin.math.abs(kmh - base) >= 3.0) {
                            if (pendingKmh == null || kotlin.math.abs(kmh - pendingKmh) >= 3.0) {
                                if (distM > lookAheadMeters) return@synchronized null
                                pendingKmh = kmh
                                pendingAtM = maxOf(1.0, distM)
                                pendingSpanM = segLen
                            } else {
                                pendingSpanM += segLen
                            }
                            if (pendingSpanM >= 20.0) return@synchronized pendingKmh to pendingAtM
                        } else {
                            pendingKmh = null
                            pendingSpanM = 0.0
                        }
                        distM += segLen
                        curX = vx
                        curY = vy
                        if (distM > lookAheadMeters + 30.0) break
                        nextIdx += step
                    }
                    if (distM > lookAheadMeters + 30.0) break

                    val endLat = MapUtils.get31LatitudeY(curY)
                    val endLng = MapUtils.get31LongitudeX(curX)
                    val first = fe.findRouteSegment(endLat, endLng, ctx, null, true, false) ?: break
                    val router = ctx.router
                    val profile = ctx.config.router.profile
                    val branches = ArrayList<BranchCand>()
                    val seenCand = HashSet<Long>()
                    val near = buildList {
                        add(first)
                        first.others?.let { addAll(it) }
                    }
                    for (c in near) {
                        if (c.distToProj > 4.0) break
                        val cr = c.road ?: continue
                        if (!router.acceptLine(cr) || cr.hasPrivateAccess(profile)) continue
                        var matchK = -1
                        var bestKDist2 = 4.0001
                        for (k in 0 until cr.pointsLength) {
                            val d2 = MapUtils.squareDist31TileMetric(cr.getPoint31XTile(k), cr.getPoint31YTile(k), curX, curY)
                            if (d2 < bestKDist2) {
                                bestKDist2 = d2
                                matchK = k
                            }
                        }
                        if (matchK < 0) continue
                        val oneway = router.isOneWay(cr)
                        for (candFwd in listOf(true, false)) {
                            val candStep = if (candFwd) 1 else -1
                            val adjIdx = matchK + candStep
                            if (adjIdx !in 0 until cr.pointsLength) continue
                            if (candFwd && oneway < 0) continue
                            if (!candFwd && oneway > 0) continue
                            if (cr.id == road.id && candFwd == !forward) continue
                            val vKey = (cr.id shl 1) or (if (candFwd) 1L else 0L)
                            if (vKey in visited) continue
                            val dedupKey = (cr.id shl 12) or (matchK.toLong() shl 1) or (if (candFwd) 1L else 0L)
                            if (!seenCand.add(dedupKey)) continue

                            val kx = cr.getPoint31XTile(matchK)
                            val ky = cr.getPoint31YTile(matchK)
                            var probe = adjIdx
                            var ox = cr.getPoint31XTile(probe)
                            var oy = cr.getPoint31YTile(probe)
                            while (probe + candStep in 0 until cr.pointsLength &&
                                MapUtils.squareRootDist31(kx, ky, ox, oy) < 2.0
                            ) {
                                probe += candStep
                                ox = cr.getPoint31XTile(probe)
                                oy = cr.getPoint31YTile(probe)
                            }
                            if (MapUtils.squareRootDist31(kx, ky, ox, oy) < 0.5) continue
                            val outBrg = segmentBearing31(kx, ky, ox, oy)
                            val turnDeg = directedAngleDiff(prevBrg, outBrg)
                            if (turnDeg <= FREE_DRIVE_NODE_TURN_DEG &&
                                directedAngleDiff(headingDeg, outBrg) <= FREE_DRIVE_MAX_DRIFT_DEG
                            ) {
                                branches += BranchCand(cr, matchK, candFwd, turnDeg)
                            }
                        }
                    }

                    val chosen = when (branches.size) {
                        0 -> null
                        1 -> branches[0]
                        else -> branches.filter { sameRoadContinuation(road, forward, it.road, it.forward) }.singleOrNull()
                    } ?: break

                    road = chosen.road
                    forward = chosen.forward
                    curX = road.getPoint31XTile(chosen.vertexIdx)
                    curY = road.getPoint31YTile(chosen.vertexIdx)
                    nextIdx = chosen.vertexIdx + (if (forward) 1 else -1)
                    visited.add((road.id shl 1) or (if (forward) 1L else 0L))
                }
                if (pendingKmh != null && pendingSpanM >= 20.0) pendingKmh to pendingAtM else null
            }
        }.getOrNull()
    }

    /** The posted limit of [road] in km/h the way it was driven, or null: untagged, derestricted
     *  (`maxspeed=none`, stored as [RouteDataObject.NONE_MAX_SPEED]), or 150 or more, where a wrong
     *  number on an autobahn is worse than a blank. One rule for the badge and the route's spans. */
    private fun obfKmh(road: RouteDataObject, forward: Boolean): Double? {
        val mps = road.getMaximumSpeed(forward)
        if (mps <= 0f || mps >= RouteDataObject.NONE_MAX_SPEED - 0.5f) return null
        val kmh = mps * 3.6
        return if (kmh < 150.0) kmh else null
    }

    /** What the speed-limit lookup sees at a point, for the on-demand harness: which files cover it,
     *  the nearest road (name, highway class, distance) and its raw maxspeed, or the exception the
     *  lookup swallowed. Never called by the app. */
    internal fun probeRoadLimit(lat: Double, lng: Double): String {
        val p = LatLng(lat, lng)
        val cands = regions().filter { it.id !in failed && it.covers(p) }
        val readers = cands.mapNotNull { reader(it) }
        if (readers.isEmpty()) return "no readable file covers the point (regions=${regions().size}, covering=${cands.map { it.id }}, failed=$failed)"
        return try {
            synchronized(routeLock) {
                val ctx = RoutePlannerFrontEnd().buildRoutingContext(
                    builder().build(profileFor(TravelMode.DRIVE)!!, RoutingConfiguration.RoutingMemoryLimits(LIMIT_MEMORY_MB, NATIVE_MEMORY_MB), emptyMap()),
                    null, readers.toTypedArray(), RoutePlannerFrontEnd.RouteCalculationMode.NORMAL,
                )
                val seg = RoutePlannerFrontEnd().findRouteSegment(lat, lng, ctx, null)
                    ?: return@synchronized "no road segment found near the point"
                val r = seg.road
                "road=${r.getName()} highway=${r.getHighway()} distToProj=${"%.1f".format(seg.distToProj)} m^2 " +
                    "maxspeed fwd=${r.getMaximumSpeed(true)} m/s back=${r.getMaximumSpeed(false)} m/s"
            }
        } catch (e: Throwable) {
            "lookup threw ${e::class.java.name}: ${e.message}\n" + e.stackTrace.take(6).joinToString("\n") { "  at $it" }
        }
    }

    /** Drop cached readers (after an install/delete changes the set). */
    fun shutdown() {
        synchronized(routeLock) {
            limitCtx = null
            limitCtxKey = ""
            lastMatchedRoad = null
            readers.values.forEach { runCatching { it.close() } }
            readers.clear()
            failed.clear()
        }
    }

    private fun hasObf(id: String) = File(obfRoot, "$id.obf").let { it.exists() && it.length() > 0 }

    // The parsed index, kept until the file changes: the speed-limit lookup and the "is this point
    // covered" test ask several times a second during a drive, some of them on the main thread,
    // and each used to read and parse the file again.
    @Volatile private var regionsCache: Pair<String, List<Region>>? = null

    private fun regions(): List<Region> = runCatching {
        val f = File(obfRoot, "index.json")
        if (!f.exists()) return emptyList()
        val stamp = "${f.path}|${f.lastModified()}|${f.length()}"
        regionsCache?.let { if (it.first == stamp) return it.second }
        val arr = JSONArray(f.readText())
        val list = (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val b = o.getJSONArray("bbox")
            Region(o.getString("id"), b.getDouble(0), b.getDouble(1), b.getDouble(2), b.getDouble(3))
        }
        regionsCache = stamp to list
        list
    }.getOrDefault(emptyList())

    private fun reader(region: Region): BinaryMapIndexReader? {
        readers[region.id]?.let { return it }
        if (region.id in failed) return null
        synchronized(routeLock) {
            readers[region.id]?.let { return it }
            val f = File(obfRoot, "${region.id}.obf")
            if (!f.exists()) return null
            return try {
                BinaryMapIndexReader(RandomAccessFile(f, "r"), f).also { readers[region.id] = it }
            } catch (e: Throwable) {
                android.util.Log.w(TAG, "open ${f.name} failed", e)
                failed.add(region.id)
                null
            }
        }
    }

    /** Segment list -> Vela [Route]: polyline from the 31-bit tile coords, one [Maneuver] per turn
     *  (plus depart/arrive), phrased through the SAME localized token tables the OSRM and
     *  the online path uses ([OfflinePhrases.phrase]). */
    private fun toRoute(segments: List<RouteSegmentResult>): Route {
        val poly = ArrayList<LatLng>(segments.size * 4)
        // Each segment's first and last index in [poly] with its limit, turned into meters along
        // the line below, so the spans are measured the way the drive measures progress.
        val segLimits = ArrayList<Triple<Int, Int, Double>>()
        for (seg in segments) {
            val obj = seg.`object`
            val step = if (seg.startPointIndex <= seg.endPointIndex) 1 else -1
            val first = poly.size
            var i = seg.startPointIndex
            while (true) {
                poly.add(LatLng(MapUtils.get31LatitudeY(obj.getPoint31YTile(i)), MapUtils.get31LongitudeX(obj.getPoint31XTile(i))))
                if (i == seg.endPointIndex) break
                i += step
            }
            runCatching { obfKmh(obj, step > 0) }.getOrNull()?.let { segLimits.add(Triple(first, poly.size - 1, it)) }
        }
        val limitSpans = run {
            val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
            // A segment starts on the point the one before it ended on, so the join is counted
            // from the previous segment's end.
            segLimits.map { (a, b, kmh) ->
                val from = if (a > 0) cum[a - 1] else 0.0
                app.vela.core.model.LimitSpan(from, cum[b] - from, kmh)
            }.filter { it.lengthMeters > 0.0 }
        }
        val totalDist = segments.sumOf { it.distance.toDouble() }
        val totalTime = segments.sumOf { it.segmentTime.toDouble() }

        val maneuvers = ArrayList<Maneuver>()
        var pendingDist = 0.0
        var pendingTime = 0.0
        segments.forEachIndexed { i, seg ->
            val turn = seg.turnType
            val isFirst = i == 0
            if (isFirst || turn != null) {
                // Close out the previous maneuver's distance: each maneuver's distance is the road
                // driven FROM it to the next one, same convention as the OSRM/GraphHopper paths.
                if (maneuvers.isNotEmpty()) {
                    val last = maneuvers.removeAt(maneuvers.size - 1)
                    maneuvers.add(last.copy(distanceMeters = pendingDist, durationSeconds = pendingTime))
                }
                pendingDist = 0.0
                pendingTime = 0.0
                val obj = seg.`object`
                val forward = seg.startPointIndex <= seg.endPointIndex
                val name = obj.getName()?.takeIf { it.isNotBlank() }
                val ref = runCatching { obj.getRef(null, false, forward) }.getOrNull()
                    ?.takeIf { it.isNotBlank() }?.split(';', ',')?.first()?.trim()?.takeIf { it.isNotEmpty() }
                val dest = runCatching { obj.getDestinationName(null, false, forward) }.getOrNull()?.takeIf { it.isNotBlank() }
                val road = app.vela.core.nav.instructionRoad(name, ref)
                val type = if (isFirst) ManeuverType.DEPART else spokenType(turn!!)
                val rbExit = turn?.takeIf { it.isRoundAbout }?.exitOut?.takeIf { it > 0 }
                val at = LatLng(
                    MapUtils.get31LatitudeY(obj.getPoint31YTile(seg.startPointIndex)),
                    MapUtils.get31LongitudeX(obj.getPoint31XTile(seg.startPointIndex)),
                )
                maneuvers.add(
                    Maneuver(
                        type = type,
                        instruction = OfflinePhrases.phrase(type, road, rbExit, dest, null),
                        instructionNoRoad = OfflinePhrases.phrase(type, null, rbExit, dest, null),
                        roundaboutExit = rbExit,
                        location = at,
                        distanceMeters = 0.0,
                        durationSeconds = 0.0,
                        road = road,
                        ref = ref,
                    ),
                )
            }
            pendingDist += seg.distance
            pendingTime += seg.segmentTime
        }
        if (maneuvers.isNotEmpty()) {
            val last = maneuvers.removeAt(maneuvers.size - 1)
            maneuvers.add(last.copy(distanceMeters = pendingDist, durationSeconds = pendingTime))
        }
        // OsmAnd's last segment carries no arrive turn - append one at the route end, like both
        // other engines' outputs (NavEngine keys arrival off it).
        poly.lastOrNull()?.let { end ->
            maneuvers.add(
                Maneuver(
                    type = ManeuverType.ARRIVE,
                    instruction = OfflinePhrases.phrase(ManeuverType.ARRIVE, null),
                    location = end,
                    distanceMeters = 0.0,
                    durationSeconds = 0.0,
                    road = null,
                    ref = null,
                ),
            )
        }
        val folded = RouteGeometry.exitTowardNext(RouteGeometry.stayOnForks(RouteGeometry.foldTurnLanes(poly, RouteGeometry.rampTurns(RouteGeometry.foldSameRoadMerges(RouteGeometry.foldRenames(maneuvers))))))
        // Every road the route drives, local name -> Latin alias, from the file's own name:en /
        // name:latin tags (the obf keeps them per way, so no sidecar download is needed).
        val latin = LinkedHashMap<String, String>()
        for (seg in segments) {
            val obj = seg.`object`
            val local = obj.getName()?.takeIf { it.isNotBlank() } ?: continue
            if (local in latin) continue
            val alias = latinAlias(local, runCatching { obj.getName("en") }.getOrNull())
                ?: latinAlias(local, runCatching { obj.getName("latin") }.getOrNull())
                ?: continue
            latin[local] = alias
        }
        return Route(
            source = app.vela.core.model.RouteSource.OBF,
            roadNamesLatin = latin,
            polyline = poly,
            legs = listOf(RouteLeg(totalDist, totalTime, null, folded)),
            distanceMeters = totalDist,
            durationSeconds = totalTime,
            durationInTrafficSeconds = null, // offline: no live traffic
            summary = folded.asReversed().firstNotNullOfOrNull { it.road },
            limitSpans = app.vela.core.nav.LimitDrops.merge(limitSpans),
        )
    }

    internal companion object {
        /** The indices of [boxes] (each `[s, w, n, e]`) that intersect the trip's padded box: a quarter
         *  of the span each way, floored at ~30 km, so a detour that bows out of the endpoints' box
         *  still has its tiles. Pure, so the phone-first reroute's coverage test is unit-tested. */
        internal fun tripCandidates(boxes: List<DoubleArray>, origin: LatLng, destination: LatLng): Set<Int> {
            val padLat = kotlin.math.max(0.27, kotlin.math.abs(origin.lat - destination.lat) * 0.25)
            val padLng = kotlin.math.max(0.27, kotlin.math.abs(origin.lng - destination.lng) * 0.25)
            val bs = kotlin.math.min(origin.lat, destination.lat) - padLat
            val bn = kotlin.math.max(origin.lat, destination.lat) + padLat
            val bw = kotlin.math.min(origin.lng, destination.lng) - padLng
            val be = kotlin.math.max(origin.lng, destination.lng) + padLng
            return boxes.indices.filter { i -> val b = boxes[i]; b[0] < bn && b[2] > bs && b[1] < be && b[3] > bw }.toSet()
        }

        /** [alias] as the Latin form of [local], or null when it is missing, the same string, or
         *  carries a letter from another script (a non-Latin alias must never be stored as if it
         *  were romanized). Same rule as the tile path's `latinAliasOf` and the sidecar bake. */
        internal fun latinAlias(local: String, alias: String?): String? {
            val v = alias?.trim()
            if (v.isNullOrEmpty() || v == local) return null
            val hasLatinLetter = v.any { it in 'a'..'z' || it in 'A'..'Z' }
            val noForeignLetter = v.none { Character.isLetter(it) && Character.UnicodeScript.of(it.code) != Character.UnicodeScript.LATIN }
            return if (hasLatinLetter && noForeignLetter) v else null
        }
        const val LIMIT_SNAP_M = 25.0 // a fix farther than this from any road is off the network (a lot, a driveway)
        const val CONTINUITY_SNAP_M = 15.0
        const val SNAP_BEARING_TOL_DEG = 35.0
        const val FREE_DRIVE_MAX_DRIFT_DEG = 45.0
        const val FREE_DRIVE_MAX_TURN_DEG = 35.0
        const val FREE_DRIVE_NODE_TURN_DEG = 30.0
        const val LIMIT_MEMORY_MB = 32 // the lookup context only ever holds the tiles around the puck

        internal fun directedAngleDiff(aDeg: Double, bDeg: Double): Double =
            kotlin.math.abs(((aDeg - bDeg) % 360.0 + 540.0) % 360.0 - 180.0)

        internal fun segmentBearing31(x0: Int, y0: Int, x1: Int, y1: Int): Double {
            val lat0 = MapUtils.get31LatitudeY(y0)
            val lng0 = MapUtils.get31LongitudeX(x0)
            val lat1 = MapUtils.get31LatitudeY(y1)
            val lng1 = MapUtils.get31LongitudeX(x1)
            val dy = lat1 - lat0
            val dx = (lng1 - lng0) * kotlin.math.cos(Math.toRadians((lat0 + lat1) * 0.5))
            return (Math.toDegrees(kotlin.math.atan2(dx, dy)) + 360.0) % 360.0
        }

        /** Match travel heading [headingDeg] against a segment whose forward direction is
         *  [segFwdDeg] and one-way sense is [oneway] (`> 0` forward only, `< 0` reverse only, `0`
         *  both). Returns `true` for forward, `false` for backward, or `null` when rejected. */
        internal fun matchDirection(
            headingDeg: Double?,
            segFwdDeg: Double,
            oneway: Int,
            toleranceDeg: Double = SNAP_BEARING_TOL_DEG,
        ): Boolean? {
            if (headingDeg == null) return oneway >= 0
            val fwdDiff = if (oneway >= 0) directedAngleDiff(headingDeg, segFwdDeg) else Double.MAX_VALUE
            val bwdDiff = if (oneway <= 0) directedAngleDiff(headingDeg, (segFwdDeg + 180.0) % 360.0) else Double.MAX_VALUE
            val best = minOf(fwdDiff, bwdDiff)
            return if (best > toleranceDeg) null else fwdDiff <= bwdDiff
        }

        internal fun roadsConnected31(a: RouteDataObject, b: RouteDataObject): Boolean {
            if (a.id == b.id) return true
            for (i in 0 until a.pointsLength) {
                val ax = a.getPoint31XTile(i)
                val ay = a.getPoint31YTile(i)
                for (j in 0 until b.pointsLength) {
                    if (MapUtils.squareDist31TileMetric(ax, ay, b.getPoint31XTile(j), b.getPoint31YTile(j)) <= 4.0) {
                        return true
                    }
                }
            }
            return false
        }

        internal fun upcomingFromSpans(
            spans: List<app.vela.core.model.LimitSpan>,
            startMeters: Double,
            lookAheadMeters: Double,
            currentLimitKmh: Double,
        ): Pair<Double, Double>? {
            val endM = startMeters + lookAheadMeters
            var runStart = 0.0
            var runEnd = 0.0
            var runKmh = Double.NaN
            fun matchRun(): Pair<Double, Double>? =
                if (!runKmh.isNaN() &&
                    runEnd - runStart >= 20.0 &&
                    runStart > startMeters + 1.0 &&
                    runStart <= endM &&
                    kotlin.math.abs(runKmh - currentLimitKmh) >= 3.0
                ) runKmh to (runStart - startMeters) else null

            for (sp in spans) {
                val spEnd = sp.startMeters + sp.lengthMeters
                if (!runKmh.isNaN() && kotlin.math.abs(sp.kmh - runKmh) < 3.0 && sp.startMeters - runEnd <= 5.0) {
                    runEnd = maxOf(runEnd, spEnd)
                } else {
                    matchRun()?.let { return it }
                    runStart = sp.startMeters
                    runEnd = spEnd
                    runKmh = sp.kmh
                }
            }
            return matchRun()
        }

        private fun sameRoadContinuation(
            prev: RouteDataObject,
            prevForward: Boolean,
            cand: RouteDataObject,
            candForward: Boolean,
        ): Boolean {
            val pn = prev.getName()?.takeIf { it.isNotBlank() }
            val cn = cand.getName()?.takeIf { it.isNotBlank() }
            if (pn != null && cn != null) return pn.equals(cn, ignoreCase = true)
            val pr = runCatching { prev.getRef(null, false, prevForward) }.getOrNull()?.takeIf { it.isNotBlank() }
            val cr = runCatching { cand.getRef(null, false, candForward) }.getOrNull()?.takeIf { it.isNotBlank() }
            if (pr != null && cr != null) return pr.equals(cr, ignoreCase = true)
            val ph = prev.getHighway()
            val ch = cand.getHighway()
            return ph != null && ch != null && !ph.endsWith("_link") && ph == ch
        }
        private const val TAG = "VelaObf"
        private const val JCL_LOG_PROP = "org.apache.commons.logging.Log"

        // Route-calc heap budget passed to the OsmAnd router (the plain search's; a highway-hierarchy
        // route stays far under it: 30 to 80 MB for 70 to 256 km on a dense network). Modest on purpose: the browse map
        // already runs near the ceiling (CLAUDE.md memory rules) and the router allocates within
        // this bound, spilling to more tile loads instead of OOMing.
        private const val MEMORY_MB = 256
        /** An end of the trip farther than this from any road in the installed files is outside their data. */
        private const val ENDPOINT_SNAP_M = 2_000.0
        private const val NATIVE_MEMORY_MB = 64

        // routing.xml profile names.
        private fun profileFor(mode: TravelMode): String? = when (mode) {
            TravelMode.DRIVE -> "car"
            TravelMode.BICYCLE -> "bicycle"
            TravelMode.WALK -> "pedestrian"
            else -> null
        }

        // RoutingConfiguration.getDefault() parses the bundled routing.xml - cache the parsed
        // builder; config builds from it per call are cheap.
        @Volatile private var cachedBuilder: RoutingConfiguration.Builder? = null
        private fun builder(): RoutingConfiguration.Builder =
            cachedBuilder ?: RoutingConfiguration.getDefault().also { cachedBuilder = it }

        /** [obfType], except that a turn OsmAnd itself would not announce is a CONTINUE. The
         *  router sets `skipToSpeak` on a turn type it emitted for the road's own bend when there
         *  is nothing to choose at that point (the road curves left and changes its name, no side
         *  road worth the name), and OsmAnd's voice skips those. Vela mapped the bare type, so an
         *  offline drive said "turn left onto X" on a road that only renamed itself (user
         *  2026-09-19). As CONTINUE it folds into the previous maneuver as a rename
         *  (`RouteGeometry.foldRenames`), which is what the online routers produce there.
         *  Roundabouts keep their type: the exit is the instruction.
         *  And a LEFT or RIGHT with under [STRAIGHT_TURN_DEG] of actual turn is a rename too:
         *  probed on a real state file, OsmAnd emitted `Turn left` with a turn angle of 0.7 and
         *  0.005 degrees where a one-way carriageway joins its two-way continuation under lane
         *  markings (`+TL|C|C|C`), `skipToSpeak` false, and the drive is dead straight. The
         *  angle is what the router measured; a real left is tens of degrees. */
        internal fun spokenType(t: TurnType): ManeuverType = when {
            t.isRoundAbout -> obfType(t)
            t.isSkipToSpeak -> ManeuverType.CONTINUE
            (t.value == TurnType.TL || t.value == TurnType.TR) && kotlin.math.abs(t.turnAngle) < STRAIGHT_TURN_DEG -> ManeuverType.CONTINUE
            else -> obfType(t)
        }

        /** A left/right turn type carrying less actual turn than this is the road continuing. */
        const val STRAIGHT_TURN_DEG = 20f

        /** OsmAnd [TurnType] -> Vela [ManeuverType]. Roundabouts map by flag (value carries the
         *  exit); KL/KR are lane keeps = our KEEP_*; TU/TRU both read as a u-turn. */
        internal fun obfType(t: TurnType): ManeuverType = when {
            t.isRoundAbout -> ManeuverType.ROUNDABOUT
            else -> when (t.value) {
                TurnType.C -> ManeuverType.CONTINUE
                TurnType.TL -> ManeuverType.TURN_LEFT
                TurnType.TSLL -> ManeuverType.SLIGHT_LEFT
                TurnType.TSHL -> ManeuverType.SHARP_LEFT
                TurnType.TR -> ManeuverType.TURN_RIGHT
                TurnType.TSLR -> ManeuverType.SLIGHT_RIGHT
                TurnType.TSHR -> ManeuverType.SHARP_RIGHT
                TurnType.KL -> ManeuverType.KEEP_LEFT
                TurnType.KR -> ManeuverType.KEEP_RIGHT
                TurnType.TU, TurnType.TRU -> ManeuverType.UTURN
                TurnType.OFFR -> ManeuverType.UNKNOWN // off-road start: spoken, never silenced
                else -> ManeuverType.UNKNOWN
            }
        }
    }
}
