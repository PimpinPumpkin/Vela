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
                        // No deadline means the caller has nothing else to show (the offline fallback):
                        // that search keeps a larger budget even on a constrained phone, since failing
                        // it is no route at all.
                        RoutingConfiguration.RoutingMemoryLimits(routeMemoryMb(LowRamMode.enabled, soleAnswer = maxMs == null), NATIVE_MEMORY_MB),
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

    /** The posted limit (km/h) of the road nearest [lat],[lng] from the installed obf files, or
     *  null when no file covers the point, no road lies within [LIMIT_SNAP_M], the way carries no
     *  maxspeed, or it is derestricted (`maxspeed=none`, which OsmAnd stores as
     *  [RouteDataObject.NONE_MAX_SPEED]; a wrong number on an autobahn is worse than a blank).
     *  Forward direction, like the GraphHopper lookup: few ways tag a directional limit. */
    override fun currentRoadLimit(lat: Double, lng: Double): Double? {
        val p = LatLng(lat, lng)
        val cands = regions().filter { it.id !in failed && it.covers(p) }.sortedBy { (it.n - it.s) * (it.e - it.w) }
        if (cands.isEmpty()) return null
        val readers = cands.mapNotNull { reader(it) }
        if (readers.isEmpty()) return null
        return runCatching {
            synchronized(routeLock) {
                val key = cands.joinToString(",") { it.id }
                val ctx = limitCtx?.takeIf { limitCtxKey == key } ?: RoutePlannerFrontEnd().buildRoutingContext(
                    builder().build(
                        profileFor(TravelMode.DRIVE)!!,
                        RoutingConfiguration.RoutingMemoryLimits(LIMIT_MEMORY_MB, NATIVE_MEMORY_MB),
                        emptyMap(),
                    ),
                    null, readers.toTypedArray(), RoutePlannerFrontEnd.RouteCalculationMode.NORMAL,
                ).also { limitCtx = it; limitCtxKey = key }
                val seg = RoutePlannerFrontEnd().findRouteSegment(lat, lng, ctx, null) ?: return@synchronized null
                // distToProj is the SQUARED distance in meters from the point to its projection.
                if (seg.distToProj > LIMIT_SNAP_M * LIMIT_SNAP_M) return@synchronized null
                obfKmh(seg.road, true)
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
            readers.values.forEach { runCatching { it.close() } }
            readers.clear()
            readerStamps.clear()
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

    /** The file each cached reader was opened on, as its modified time and length. */
    private val readerStamps = ConcurrentHashMap<String, String>()

    private fun stampOf(f: File) = "${f.lastModified()}|${f.length()}"

    private fun reader(region: Region): BinaryMapIndexReader? {
        val f = File(obfRoot, "${region.id}.obf")
        // A file replaced on disk (a region's Update or the automatic pass) drops every reader: the
        // cached one still holds the old file open, deleted, so routes and limits kept reading it and
        // its space stayed in use until the app restarted.
        readers[region.id]?.let { r -> if (readerStamps[region.id] == stampOf(f)) return r else shutdown() }
        if (region.id in failed) return null
        synchronized(routeLock) {
            readers[region.id]?.let { return it }
            if (!f.exists()) return null
            return try {
                val stamp = stampOf(f)
                BinaryMapIndexReader(RandomAccessFile(f, "r"), f).also { readers[region.id] = it; readerStamps[region.id] = stamp }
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

        val segs = segments.map { seg ->
            val obj = seg.`object`
            val forward = seg.startPointIndex <= seg.endPointIndex
            val name = obj.getName()?.takeIf { it.isNotBlank() }
            val ref = runCatching { obj.getRef(null, false, forward) }.getOrNull()
                ?.takeIf { it.isNotBlank() }?.split(';', ',')?.first()?.trim()?.takeIf { it.isNotEmpty() }
                .let { app.vela.core.nav.signedRef(it) }
            Seg(
                turn = seg.turnType,
                ferry = runCatching { obj.getRoute() == "ferry" }.getOrDefault(false),
                road = app.vela.core.nav.instructionRoad(name, ref),
                ref = ref,
                dest = runCatching { obj.getDestinationName(null, false, forward) }.getOrNull()?.takeIf { it.isNotBlank() },
                at = LatLng(
                    MapUtils.get31LatitudeY(obj.getPoint31YTile(seg.startPointIndex)),
                    MapUtils.get31LongitudeX(obj.getPoint31XTile(seg.startPointIndex)),
                ),
                distance = seg.distance.toDouble(),
                time = seg.segmentTime.toDouble(),
            )
        }
        val folded = maneuversOf(segs, poly)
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

    /** One router segment as [maneuversOf] reads it: OsmAnd's turn at its start (null where the
     *  router puts none), whether its way is a ferry (`route=ferry`), the road it enters, where it
     *  starts, and its length and time. */
    internal class Seg(
        val turn: TurnType?,
        val ferry: Boolean,
        val road: String?,
        val ref: String?,
        val dest: String?,
        val at: LatLng,
        val distance: Double,
        val time: Double,
    )

    internal companion object {
        /** The switch `obfFerry` (SPEC 11.5): a ferry leg is its own step. */
        internal fun ferrySteps(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("obfFerry", 1.0) >= 0.5

        /**
         * The steps of a route from its segments [segs] and line [poly]: a departure, a step at each
         * segment with a turn, then the arrival at the line's end, each carrying the distance and
         * time to the next (the OSRM convention), folded by the passes the other routers' steps take.
         *
         * With [ferrySteps], a ferry leg is phrased as the other routers phrase it (SPEC 4.2, Step
         * fixes; 4.5): where the route boards, a STRAIGHT step with the language's `ferry()` phrase
         * ("Take the ferry") that names the ferry, whatever turn OsmAnd put there; no step while on
         * board; and where it leaves, a CONTINUE onto the road ashore, which folds into the ferry
         * step as a rename, unless OsmAnd turns there. OsmAnd puts no turn where a crossing goes
         * straight on, and gives a ferry boarded from a pier the turn it takes there ("Make a
         * U-turn onto" the ferry's name).
         */
        internal fun maneuversOf(segs: List<Seg>, poly: List<LatLng>, ferrySteps: Boolean = ferrySteps()): List<Maneuver> {
            val ferryPhrase = app.vela.core.i18n.NavStringsRegistry.current().ferry()
            val maneuvers = ArrayList<Maneuver>()
            var pendingDist = 0.0
            var pendingTime = 0.0
            segs.forEachIndexed { i, s ->
                val prevFerry = i > 0 && segs[i - 1].ferry
                val boards = ferrySteps && i > 0 && s.ferry && !prevFerry
                val aboard = ferrySteps && s.ferry && prevFerry
                val ashore = ferrySteps && !s.ferry && prevFerry
                if (i == 0 || boards || ashore || (s.turn != null && !aboard)) {
                    // Close out the previous maneuver's distance: each maneuver's distance is the road
                    // driven FROM it to the next one, same convention as the OSRM/GraphHopper paths.
                    if (maneuvers.isNotEmpty()) {
                        val last = maneuvers.removeAt(maneuvers.size - 1)
                        maneuvers.add(last.copy(distanceMeters = pendingDist, durationSeconds = pendingTime))
                    }
                    pendingDist = 0.0
                    pendingTime = 0.0
                    val turn = s.turn
                    val type = when {
                        i == 0 -> ManeuverType.DEPART
                        boards -> ManeuverType.STRAIGHT
                        turn == null -> ManeuverType.CONTINUE // ashore with no turn
                        else -> spokenType(turn)
                    }
                    val rbExit = if (boards) null else turn?.takeIf { it.isRoundAbout }?.exitOut?.takeIf { it > 0 }
                    maneuvers.add(
                        Maneuver(
                            type = type,
                            instruction = if (boards) ferryPhrase else OfflinePhrases.phrase(type, s.road, rbExit, s.dest, null),
                            instructionNoRoad = if (boards) ferryPhrase else OfflinePhrases.phrase(type, null, rbExit, s.dest, null),
                            roundaboutExit = rbExit,
                            location = s.at,
                            distanceMeters = 0.0,
                            durationSeconds = 0.0,
                            road = s.road,
                            ref = s.ref,
                        ),
                    )
                }
                pendingDist += s.distance
                pendingTime += s.time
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
            return RouteGeometry.exitTowardNext(RouteGeometry.stayOnForks(RouteGeometry.foldTurnLanes(poly, RouteGeometry.rampTurns(RouteGeometry.foldSameRoadMerges(RouteGeometry.foldRenames(maneuvers))))))
        }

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
        const val LIMIT_MEMORY_MB = 32 // the lookup context only ever holds the tiles around the puck
        private const val TAG = "VelaObf"
        private const val JCL_LOG_PROP = "org.apache.commons.logging.Log"

        // Route-calc heap budget passed to the OsmAnd router (the plain search's; a highway-hierarchy
        // route stays far under it: 30 to 80 MB for 70 to 256 km on a dense network). Modest on purpose: the browse map
        // already runs near the ceiling (CLAUDE.md memory rules) and the router allocates within
        // this bound, spilling to more tile loads instead of OOMing.
        private const val MEMORY_MB = 256

        /** The same budget on a constrained phone ([LowRamMode]), for a search that runs beside an
         *  online route (it carries a deadline). On a 32-bit process with a ~480 MB heap the map
         *  already shares, a few route plans in a row let the plain search grow toward 256 MB each:
         *  the live heap climbed from 25 MB to almost 400 MB in two minutes, the collector stalled
         *  allocations for up to 5 s and the app froze (ANR). A highway-hierarchy route needs 30 to
         *  80 MB and still fits; a plain search past this gives up with "not enough memory", which
         *  is caught and leaves the online route in charge. */
        internal const val LOW_RAM_MEMORY_MB = 96

        /** The constrained-phone budget when the on-device route is the only answer (no signal, no
         *  deadline). 96 MB would fail a plain search of a few tens of km on a file without the
         *  highway hierarchy, or a trip across two files, and offline that leaves no route at all.
         *  One search at a time (routeLock), so this is a single bound. */
        internal const val LOW_RAM_SOLE_MEMORY_MB = 160

        internal fun routeMemoryMb(lowRam: Boolean, soleAnswer: Boolean = false): Int = when {
            !lowRam -> MEMORY_MB
            soleAnswer -> LOW_RAM_SOLE_MEMORY_MB
            else -> LOW_RAM_MEMORY_MB
        }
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
         *  angle is what the router measured; a real left is tens of degrees.
         *  A sharp turn (OsmAnd's, from 120 degrees) under [RouteGeometry.SHARP_TURN_DEG] of
         *  measured turn is a plain left or right, as the online router's steps are. */
        internal fun spokenType(t: TurnType): ManeuverType = when {
            t.isRoundAbout -> obfType(t)
            t.isSkipToSpeak -> ManeuverType.CONTINUE
            (t.value == TurnType.TL || t.value == TurnType.TR) && kotlin.math.abs(t.turnAngle) < STRAIGHT_TURN_DEG -> ManeuverType.CONTINUE
            (t.value == TurnType.TSHL || t.value == TurnType.TSHR) && t.turnAngle != 0f &&
                kotlin.math.abs(t.turnAngle) < RouteGeometry.SHARP_TURN_DEG ->
                if (t.value == TurnType.TSHL) ManeuverType.TURN_LEFT else ManeuverType.TURN_RIGHT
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
