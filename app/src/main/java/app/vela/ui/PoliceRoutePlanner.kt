package app.vela.ui

import android.content.Context
import app.vela.R
import app.vela.core.data.MapDataSource
import app.vela.core.data.RouteGeometry
import app.vela.core.data.WazeAlertCategory
import app.vela.core.data.WazePoliceAlert
import app.vela.core.data.WazePoliceAlerts
import app.vela.core.data.WazeRouteAlertCounts
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.nav.CameraDetour
import app.vela.core.nav.NavEngine
import app.vela.core.nav.NavSession
import app.vela.core.nav.RouteProjection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.Locale

/**
 * Shared route-evasion, corridor-warning, and live-bypass logic for both the phone UI
 * (`MapViewModel`, `NavController`) and Android Auto (`RoutePreviewCarScreen`, `VelaCarSession`).
 */
internal object PoliceRoutePlanner {

    const val CORRIDOR_M = 45.0
    const val END_MARGIN_M = 200.0
    const val LIVE_COOLDOWN_MS = 120_000L
    const val LIVE_MIN_AHEAD_M = 600.0
    const val LIVE_MAX_AHEAD_M = 20_000.0
    const val LIVE_MAX_PROBES = 3

    data class PreviewResult(
        val routes: List<Route>,
        val counts: List<WazeRouteAlertCounts>,
        val changed: Boolean,
    )

    data class LiveBypass(
        val candidate: Route,
        val avoided: Int,
        val deltaSeconds: Double,
    )

    /** Localized warning string for [alert] if the user enabled warnings for its category, else null. */
    fun wazeAlertWarning(context: Context, alert: WazePoliceAlert?): String? {
        val cat = alert?.category() ?: WazeAlertCategory.POLICE
        val isCam = alert?.isCamera() == true || alert?.subtype?.uppercase(Locale.US)?.contains("SPEED") == true
        val shouldWarn = when {
            isCam -> SpeedCamWarn.on.value || WazeAlertsPrefs.policeWarnOn.value
            cat == WazeAlertCategory.POLICE -> WazeAlertsPrefs.policeWarnOn.value
            cat == WazeAlertCategory.ACCIDENT -> WazeAlertsPrefs.accidentsWarnOn.value
            cat == WazeAlertCategory.HAZARD -> WazeAlertsPrefs.hazardsWarnOn.value
            cat == WazeAlertCategory.ROAD_CLOSED -> WazeAlertsPrefs.closuresWarnOn.value
            cat == WazeAlertCategory.JAM -> WazeAlertsPrefs.jamsWarnOn.value
            else -> false
        }
        if (!shouldWarn) return null
        val sub = alert?.subtype?.uppercase(Locale.US) ?: ""
        return when {
            isCam -> context.getString(R.string.nav_speed_camera_ahead)
            cat == WazeAlertCategory.ACCIDENT -> context.getString(R.string.nav_accident_ahead)
            cat == WazeAlertCategory.HAZARD -> when {
                alert?.isPothole() == true -> context.getString(R.string.nav_pothole_ahead)
                "CONSTRUCTION" in sub || "WORKS" in sub -> context.getString(R.string.nav_construction_ahead)
                else -> context.getString(R.string.nav_hazard_ahead)
            }
            cat == WazeAlertCategory.ROAD_CLOSED -> context.getString(R.string.nav_closure_ahead)
            cat == WazeAlertCategory.JAM -> context.getString(R.string.nav_jam_ahead)
            else -> context.getString(R.string.nav_police_ahead)
        }
    }

    /** Bounding box around [routes] grown by [degPad] degrees: `[south, west, north, east]`. */
    fun routesBox(routes: List<Route>, degPad: Double = 0.02): DoubleArray? {
        val polylines = routes.map { it.polyline }.filter { it.size >= 2 }
        if (polylines.isEmpty()) return null
        val allLats = polylines.flatten().map { it.lat }
        val allLngs = polylines.flatten().map { it.lng }
        return doubleArrayOf(
            allLats.min() - degPad,
            allLngs.min() - degPad,
            allLats.max() + degPad,
            allLngs.max() + degPad,
        )
    }

    /** Greedy pass over alert/camera clusters on [route], shared by camera detour and police evasion. */
    suspend fun tryClusterDetour(
        logTag: String,
        dataSource: MapDataSource,
        route: Route,
        routeCount: Int,
        eta0: Double,
        cap: Double,
        origin: LatLng,
        dest: LatLng,
        mode: TravelMode,
        stops: List<LatLng>,
        avoidTolls: Boolean,
        avoidHighways: Boolean,
        avoidFerries: Boolean,
        tried: MutableList<LatLng>,
        takeDetourRequest: () -> Boolean,
        stillValid: () -> Boolean,
        alongMeters: suspend (List<LatLng>) -> List<Double>,
        countOn: suspend (List<LatLng>) -> Int,
        tryWiderUpstream: Boolean = false,
    ): Pair<Route, Int>? {
        val eta = { r: Route -> r.durationInTrafficSeconds ?: r.durationSeconds }
        val poly = route.polyline
        val cum = RouteProjection.cumulative(poly)
        val cands = withContext(Dispatchers.Default) {
            CameraDetour.untried(CameraDetour.candidates(poly, alongMeters(poly)), tried)
        }
        if (cands.isEmpty()) return null
        val stopAt = stops.map { RouteProjection.alongMeters(poly, cum, it, 250.0) to it }
        var vias = emptyList<Pair<Double, LatLng>>()
        var best: Route? = null
        var bestCount = routeCount
        var requests = 0
        outer@ for (c in cands) {
            tried += c.at
            val probes = ArrayList<LatLng>(4).apply {
                add(c.left); add(c.right)
                if (tryWiderUpstream) {
                    CameraDetour.widerPair(poly, cum, c.atM)?.let { (wl, wr) -> add(wl); add(wr) }
                }
            }
            for (via in probes) {
                if (!stillValid()) return null
                if (requests >= CameraDetour.MAX_REQUESTS_PER_ROUTE || !takeDetourRequest()) break@outer
                val trial = vias + (c.atM to via)
                val plan = CameraDetour.mergePlan(stopAt, trial)
                requests++
                val r = runCatching { dataSource.directions(origin, dest, mode, plan, avoidTolls, avoidHighways, avoidFerries) }
                    .getOrDefault(emptyList()).firstOrNull() ?: continue
                if (!stillValid()) return null
                if (RouteGeometry.doublesBack(r.polyline, r.legs.firstOrNull()?.distanceMeters ?: 1500.0)) continue
                val n = withContext(Dispatchers.Default) { countOn(r.polyline) }
                if (n < bestCount && CameraDetour.withinBudget(eta(r), eta0, cap)) {
                    vias = trial
                    best = r.copy(detourPlan = plan)
                    bestCount = n
                    break
                }
            }
        }
        android.util.Log.i(logTag, "detour: clusters=${cands.size} requests=$requests kept=${best != null} count $routeCount -> $bestCount")
        return best?.let { it to bestCount }
    }

    /**
     * Re-rank alternates and probe side-street bypasses for a driving route list when Evade police
     * is enabled. Used by both phone route preview (`MapViewModel`) and Android Auto (`RoutePreviewCarScreen`).
     */
    suspend fun evadePreviewRoutes(
        dataSource: MapDataSource,
        routes: List<Route>,
        alerts: List<WazePoliceAlert>,
        origin: LatLng,
        dest: LatLng,
        stops: List<LatLng>,
        avoidTolls: Boolean,
        avoidHighways: Boolean,
        avoidFerries: Boolean,
        keepSaved: Boolean,
        takeDetourRequest: () -> Boolean,
        stillValid: () -> Boolean,
    ): PreviewResult {
        val counts = withContext(Dispatchers.Default) {
            routes.map { r -> WazePoliceAlerts.summarizeAlongRoute(alerts, r.polyline, 60.0) }
        }
        if (routes.isEmpty() || !WazeAlertsPrefs.evadePoliceEffective() || !AppTune.on("wazeEvadePolice", true)) {
            return PreviewResult(routes, counts, changed = false)
        }
        val eta = { r: Route -> r.durationInTrafficSeconds ?: r.durationSeconds }
        val eta0 = routes.map { eta(it) }.filter { it.isFinite() && it >= 0.0 }.minOrNull()
            ?: return PreviewResult(routes, counts, changed = false)
        val share = AppTune.value("wazeEvadeShare", 0.25).coerceIn(0.0, 1.0)
        val maxS = AppTune.value("wazeEvadeMaxS", 600.0).coerceIn(0.0, 3600.0)
        val cap = minOf(eta0 * share, maxS)

        var curRoutes = routes
        var curCounts = counts
        var changed = false

        var evadeCounts = withContext(Dispatchers.Default) {
            curRoutes.map { r -> WazePoliceAlerts.policeAlongMeters(alerts, r.polyline, CORRIDOR_M, END_MARGIN_M).size }
        }
        if (evadeCounts.any { it > 0 } && !keepSaved && curRoutes.firstOrNull()?.detourPlan?.isEmpty() != false) {
            val best = CameraDetour.choose(
                curRoutes.indices.map { CameraDetour.Option(evadeCounts[it], eta(curRoutes[it])) },
                eta0,
                cap,
            )
            if (best != null && best != 0) {
                val order = listOf(best) + curRoutes.indices.filter { it != best }
                curRoutes = order.map { curRoutes[it] }
                curCounts = order.map { curCounts[it] }
                evadeCounts = order.map { evadeCounts[it] }
                changed = true
            }
        }

        if (evadeCounts.any { it > 0 }) {
            val tried = ArrayList<LatLng>()
            val results = ArrayList<Pair<Route, Int>>()
            for (i in curRoutes.indices) {
                if (curRoutes[i].detourPlan.isNotEmpty() || evadeCounts[i] <= 0 || (keepSaved && curRoutes[i].savedName != null)) continue
                val r = tryClusterDetour(
                    logTag = "VelaWazePolice",
                    dataSource = dataSource,
                    route = curRoutes[i],
                    routeCount = evadeCounts[i],
                    eta0 = eta0,
                    cap = cap,
                    origin = origin,
                    dest = dest,
                    mode = TravelMode.DRIVE,
                    stops = stops,
                    avoidTolls = avoidTolls,
                    avoidHighways = avoidHighways,
                    avoidFerries = avoidFerries,
                    tried = tried,
                    takeDetourRequest = takeDetourRequest,
                    stillValid = stillValid,
                    alongMeters = { poly -> WazePoliceAlerts.policeAlongMeters(alerts, poly, CORRIDOR_M, END_MARGIN_M) },
                    countOn = { poly -> WazePoliceAlerts.policeAlongMeters(alerts, poly, CORRIDOR_M, END_MARGIN_M).size },
                    tryWiderUpstream = true,
                )
                if (!stillValid()) return PreviewResult(curRoutes, curCounts, changed)
                if (r != null) results += r
            }
            if (results.isNotEmpty()) {
                val options = listOf(CameraDetour.Option(evadeCounts[0], eta(curRoutes[0]))) +
                    results.map { (r, n) -> CameraDetour.Option(n, eta(r)) }
                val pick = CameraDetour.choose(options, eta0, cap)
                android.util.Log.i("VelaWazePolice", "detour pick: ${results.size} result(s), police ${results.map { it.second }}, leader ${evadeCounts[0]} -> ${pick?.let { options[it].cameras } ?: evadeCounts[0]}")
                if (pick != null && stillValid()) {
                    val (kept, _) = results[pick - 1]
                    val keptCounts = withContext(Dispatchers.Default) {
                        WazePoliceAlerts.summarizeAlongRoute(alerts, kept.polyline, 60.0)
                    }
                    val at = if (keepSaved) 1 else 0
                    curRoutes = curRoutes.toMutableList().apply { add(minOf(at, size), kept) }
                    curCounts = curCounts.toMutableList().apply { add(minOf(at, size), keptCounts) }
                    changed = true
                }
            }
        }
        return PreviewResult(curRoutes, curCounts, changed)
    }

    /**
     * Find a live mid-drive bypass around [currentAheadCount] police reports ahead on [route],
     * trying direct alternates first and up to [LIVE_MAX_PROBES] side-street / upstream probes.
     */
    suspend fun findLiveBypass(
        http: OkHttpClient,
        dataSource: MapDataSource,
        route: Route,
        aheadPoliceMeters: List<Double>,
        car: LatLng,
        dest: LatLng,
        eta0: Double,
        visibleStops: List<LatLng>,
        heading: Double?,
        avoidTolls: Boolean,
        avoidHighways: Boolean,
        avoidFerries: Boolean,
        basePolice: List<WazePoliceAlert>,
        stillValid: () -> Boolean,
    ): LiveBypass? {
        if (aheadPoliceMeters.isEmpty()) return null
        val share = AppTune.value("wazeEvadeShare", 0.25).coerceIn(0.0, 1.0)
        val maxS = AppTune.value("wazeEvadeMaxS", 600.0).coerceIn(0.0, 3600.0)
        val cap = minOf(eta0 * share, maxS)
        val currentAheadCount = aheadPoliceMeters.size

        fun isUsable(r: Route): Boolean {
            if (!r.drivable || !NavSession.reaches(r, dest)) return false
            if (route.hasLiveTraffic && !r.hasLiveTraffic) return false
            if (visibleStops.isNotEmpty() && NavEngine.stopMarks(r, visibleStops).any { it == null }) return false
            if (RouteGeometry.doublesBack(r.polyline, r.legs.firstOrNull()?.distanceMeters ?: 1500.0)) return false
            val rEta = r.durationInTrafficSeconds ?: r.durationSeconds
            return CameraDetour.withinBudget(rEta, eta0, cap)
        }

        var best: Route? = null
        var bestCount = currentAheadCount
        var bestEta = Double.MAX_VALUE

        val directs = runCatching {
            dataSource.directions(
                car, dest, TravelMode.DRIVE, visibleStops,
                avoidTolls, avoidHighways, avoidFerries,
                departBearingDeg = heading,
            )
        }.getOrDefault(emptyList())
        if (!stillValid()) return null

        for (r in directs) {
            if (!isUsable(r)) continue
            val n = withContext(Dispatchers.Default) {
                WazePoliceAlerts.policeAlongMeters(basePolice, r.polyline, CORRIDOR_M, END_MARGIN_M).size
            }
            val rEta = r.durationInTrafficSeconds ?: r.durationSeconds
            if (n < bestCount || (n == bestCount && best != null && rEta < bestEta)) {
                best = r; bestCount = n; bestEta = rEta
            }
        }

        if (best == null) {
            val poly = route.polyline
            val cum = withContext(Dispatchers.Default) { RouteProjection.cumulative(poly) }
            val cand = withContext(Dispatchers.Default) {
                CameraDetour.candidates(poly, aheadPoliceMeters, maxClusters = 1).firstOrNull()
            }
            if (cand != null) {
                val stopAt = visibleStops.map { RouteProjection.alongMeters(poly, cum, it, 250.0) to it }
                val probes = ArrayList<LatLng>(4).apply {
                    add(cand.left); add(cand.right)
                    CameraDetour.widerPair(poly, cum, cand.atM)?.let { (wl, wr) -> add(wl); add(wr) }
                }
                var probesUsed = 0
                for (via in probes) {
                    if (probesUsed >= LIVE_MAX_PROBES) break
                    if (!stillValid()) return null
                    val plan = CameraDetour.mergePlan(stopAt, listOf(cand.atM to via))
                    probesUsed++
                    val r = runCatching {
                        dataSource.directions(
                            car, dest, TravelMode.DRIVE, plan,
                            avoidTolls, avoidHighways, avoidFerries,
                            departBearingDeg = heading,
                        )
                    }.getOrDefault(emptyList()).firstOrNull() ?: continue
                    if (!stillValid()) return null
                    if (!isUsable(r)) continue
                    val n = withContext(Dispatchers.Default) {
                        WazePoliceAlerts.policeAlongMeters(basePolice, r.polyline, CORRIDOR_M, END_MARGIN_M).size
                    }
                    val rEta = r.durationInTrafficSeconds ?: r.durationSeconds
                    if (n < bestCount || (n == bestCount && best != null && rEta < bestEta)) {
                        best = r.copy(detourPlan = plan); bestCount = n; bestEta = rEta
                        if (n == 0) break
                    }
                }
            }
        }

        val candidate = best ?: return null
        val verifiedCount = if (RouteGeometry.divergent(route, candidate, 250.0)) {
            val fresh = withContext(Dispatchers.IO) {
                runCatching {
                    WazePoliceAlerts.fetchAlongCorridor(http, candidate.polyline, 250.0)
                        ?.filter { !it.isExpired() && it.category() == WazeAlertCategory.POLICE }
                }.getOrNull()
            }
            if (fresh != null) {
                val merged = (fresh + basePolice).distinctBy { it.id }
                withContext(Dispatchers.Default) {
                    WazePoliceAlerts.policeAlongMeters(merged, candidate.polyline, CORRIDOR_M, END_MARGIN_M).size
                }
            } else bestCount
        } else bestCount

        if (verifiedCount >= currentAheadCount) return null
        return LiveBypass(candidate, currentAheadCount - verifiedCount, eta0 - bestEta)
    }
}
