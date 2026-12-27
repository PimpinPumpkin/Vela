package app.vela.car

import android.content.Intent
import android.net.Uri
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.CarToast
import androidx.car.app.Session
import app.vela.car.screen.ActiveNavCarScreen
import app.vela.car.screen.RoutePreviewCarScreen
import app.vela.car.screen.SearchCarScreen
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.vela.car.screen.CarDeps
import app.vela.car.screen.MainCarScreen
import app.vela.car.screen.MapReloadCarScreen
import app.vela.core.model.LatLng
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One car projection session. Owns a location collector that feeds [app.vela.core.nav.NavSession]
 * while the car UI is alive — so navigation runs off the car's own GPS feed, independent of the
 * phone Activity/ViewModel (which is stopped during projection).
 *
 * Phase-1 minimal-arbiter note: the phone [app.vela.ui.map.MapViewModel] is the other feeder of the
 * shared [NavSession] singleton. They don't run at once in projection (the phone UI is stopped), and
 * `NavSession.onLocation`/`state.update` are atomic, so a stray double-feed can't crash — it's just
 * redundant. A dedicated `NavCoordinator` arbiter (sole feeder/owner) is the clean follow-up.
 */
class VelaCarSession(private val deps: CarDeps) : Session(), DefaultLifecycleObserver {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var feedJob: Job? = null
    private var lastFixSpeedMps = 0.0
    private var carWazeKey: String? = null
    private var carWazeJob: Job? = null
    private var carWazeLastFetchMs = 0L
    private var carWazeMeters: List<Double> = emptyList()
    private var carWazeAlerts: List<app.vela.core.data.WazePoliceAlert> = emptyList()
    private var carSpokenWaze: Set<Int> = emptySet()
    private val carCheckedPoliceIds = HashSet<String>()
    private var carLastEvadeMs = 0L
    private var carLiveEvadeJob: Job? = null
    private var lastBypassOfferRoute: app.vela.core.model.Route? = null

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        CarBridge.live = true
        app.vela.diag.TripNote.add("car: screen up")
        // The car's text in Vela's language, and in a new one picked on the phone while the car is
        // up: the screen on top draws again (SPEC 9.4). The first pass runs here, inline.
        scope.launch {
            var first = true
            app.vela.ui.AppLocale.changes.collect {
                ManeuverMapper.bannedNote = runCatching { carContext.appString(app.vela.R.string.nav_turn_may_be_banned_short) }.getOrDefault("")
                if (!first) runCatching { carContext.getCarService(ScreenManager::class.java).top.invalidate() }
                first = false
            }
        }
        // Feed live GPS into NavSession while the car session is alive. Mirrors the phone's fix gate:
        // GPS fixes with accuracy ≤ 50 m drive guidance; coarser fixes are ignored for nav.
        // Cancel any prior collector first so a re-delivered onCreate can't leak a second one.
        feedJob?.cancel()
        // Spoken alerts (cameras, speeding, closing soon) as a car toast too: a muted car heard
        // nothing of them, and the toast is the template's one transient surface.
        scope.launch {
            CarBridge.toasts.collect { msg ->
                runCatching { CarToast.makeText(carContext, msg, CarToast.LENGTH_LONG).show() }
            }
        }
        // A drive started anywhere, on this screen or on the phone, opens the drive screen. This
        // is the only place that pushes it.
        scope.launch {
            deps.navSession.state.map { it.navigating && !it.arrived }.distinctUntilChanged().collect { on ->
                if (on) showDriveScreen()
                // Before the first line: the car app's own spoken turns stay quiet even while
                // Vela is muted.
                if (on) launch(Dispatchers.IO) { CarVoiceHandoff.claim() }
                if (!on) clearCarWaze()
            }
        }
        // Surface a toast when a live police bypass offer appears on the car strip.
        scope.launch {
            deps.navSession.state.collect { ns ->
                val faster = ns.fasterRoute
                if (faster != null && ns.fasterPoliceAvoided > 0 && faster !== lastBypassOfferRoute) {
                    lastBypassOfferRoute = faster
                    CarBridge.toast(carContext.appString(app.vela.R.string.car_police_bypass_toast))
                } else if (faster == null) {
                    lastBypassOfferRoute = null
                }
                if (ns.navigating && !ns.arrived && !ns.paused && !CarBridge.phoneNav) {
                    ns.route?.let { ensureCarWazeCorridor(it) }
                    maybeWarnCarWaze(ns)
                }
            }
        }
        // Re-check immediately if Evade police is toggled on from CarSettingsScreen mid-drive.
        scope.launch {
            androidx.compose.runtime.snapshotFlow {
                app.vela.ui.WazeAlertsPrefs.masterOn.value to app.vela.ui.WazeAlertsPrefs.evadePoliceOn.value
            }.distinctUntilChanged().collect { (master, evade) ->
                if (CarBridge.phoneNav) return@collect
                if (!master) {
                    clearCarWaze()
                    CarBridge.wazePolice.value = emptyList()
                } else {
                    carCheckedPoliceIds.clear()
                    carLastEvadeMs = 0L
                    carWazeLastFetchMs = 0L
                    carWazeKey = null
                    val ns = deps.navSession.state.value
                    if (ns.navigating && !ns.arrived && evade) ns.route?.let { ensureCarWazeCorridor(it) }
                }
            }
        }
        // A map surface left stuck by a dead Vela process: a moment off the map gets a new one.
        val renderer = deps.mapRenderer(carContext)
        renderer.onSurfaceStuck = {
            carContext.getCarService(ScreenManager::class.java).push(MapReloadCarScreen(carContext, renderer))
        }
        CarLocationAccess.check(carContext)
        // The guidance voice, as the phone's map starts it: a process the car started has no map,
        // and a voice never started holds every line (GuidanceVoiceSetup).
        app.vela.voice.GuidanceVoiceSetup.ensure(carContext.applicationContext, deps.voiceGuide, deps.piperSynth)
        // A car app that takes Vela's own voice plays it on the car's directions channel.
        CarVoiceHandoff.attach(carContext, runCatching { carContext.hostInfo?.packageName }.getOrNull())
        // The camera and speeding alerts that run from the fixes, which this feed hands in too, so
        // the car gets them with the phone locked and the app never opened (DriveAlerts).
        app.vela.ui.DriveAlerts.bind(carContext.applicationContext, deps.navSession, deps.voiceGuide)
        feedJob = scope.launch {
            // Wait for the permission: the landing screen asks for it when the car connected
            // before Vela was set up on the phone.
            CarLocationAccess.granted.first { it }
            // The car card's location service, so the car map keeps its fixes with the phone
            // locked (NavigationService.holdForCar). It goes when the session does.
            app.vela.service.NavigationService.holdForCar(carContext.applicationContext)
            deps.locationProvider.updates().collect { loc ->
                // The simulated position counts as a fix. A demo drive's fixes do not: the phone
                // feeds those to the session itself.
                val gps = loc.provider == android.location.LocationManager.GPS_PROVIDER ||
                    loc.provider == app.vela.core.location.SIM_PROVIDER
                if (gps && (!loc.hasAccuracy() || loc.accuracy <= 50f)) carFix(loc)
            }
        }
    }

    /**
     * One fix from the car screen's own feed, steered like the phone's: through the shared
     * position filter ([app.vela.core.location.GuidanceFix]) with the fix's accuracy, a course
     * only while moving, and a crawl read as 0 on a wide fix or with the phone at rest. While the
     * phone's feed runs it is the drive's, and this one stands down, so each fix reaches the
     * engine once. The fix then goes to the look-ahead alerts ([app.vela.ui.DriveAlerts]).
     */
    private fun carFix(loc: android.location.Location) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (loc.provider == android.location.LocationManager.GPS_PROVIDER && (!loc.hasAccuracy() || loc.accuracy <= 50f)) {
            val t = (if (loc.elapsedRealtimeNanos != 0L) loc.elapsedRealtimeNanos else loc.time * 1_000_000L) / 1e9
            app.vela.ui.AutoParking.onFix(t, LatLng(loc.latitude, loc.longitude), if (loc.hasSpeed()) loc.speed.toDouble() else null)
        }
        if (app.vela.core.location.GuidanceFix.phoneFeeding(now)) return
        val acc = if (loc.hasAccuracy()) loc.accuracy.toDouble() else null
        val sp = if (loc.hasSpeed()) loc.speed.toDouble() else null
        val wide = (acc ?: 0.0) > app.vela.core.location.Stillness.ACC_TRUST_M
        val slow = app.vela.core.location.Stillness.SLOW_MPS
        val still = app.vela.core.location.Stillness.still
        val course = if (loc.hasBearing() && sp != null && sp > 0.5 && (!wide || sp >= slow)) loc.bearing.toDouble() else null
        val speed = sp?.let { if (it < slow && (wide || still)) 0.0 else it }
        val tSec = (if (loc.elapsedRealtimeNanos != 0L) loc.elapsedRealtimeNanos else loc.time * 1_000_000L) / 1e9
        val take = app.vela.core.location.GuidanceFix.take(
            LatLng(loc.latitude, loc.longitude), tSec, acc, sp,
            if (loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond.toDouble() else null,
            if (loc.hasBearing()) loc.bearing.toDouble() else null,
            if (loc.hasBearingAccuracy()) loc.bearingAccuracyDegrees.toDouble() else null,
            still,
        )
        if (!take.fresh) return
        lastFixSpeedMps = speed ?: 0.0
        deps.navSession.onLocation(
            take.out.position, app.vela.ui.Units.imperial.value, speed,
            accuracyM = acc, bearingDeg = course, fromFix = take.out.accepted,
        )
        app.vela.ui.DriveAlerts.onCarFix(take.out.position, tSec, speed, course)
    }

    private fun clearCarWaze() {
        carWazeJob?.cancel()
        carLiveEvadeJob?.cancel()
        carWazeKey = null
        carWazeLastFetchMs = 0L
        carWazeMeters = emptyList()
        carWazeAlerts = emptyList()
        carSpokenWaze = emptySet()
        carCheckedPoliceIds.clear()
        carLastEvadeMs = 0L
    }

    private fun ensureCarWazeCorridor(route: app.vela.core.model.Route) {
        if (!app.vela.ui.WazeAlertsPrefs.masterOn.value || !CarBridge.liveCorridorAllowed) {
            clearCarWaze()
            return
        }
        val poly = route.polyline
        if (poly.size < 2) return
        val f = poly.first(); val m = poly[poly.size / 2]; val l = poly.last()
        val key = String.format(
            java.util.Locale.US, "%.4f,%.4f|%.4f,%.4f|%.4f,%.4f|%d",
            f.lat, f.lng, m.lat, m.lng, l.lat, l.lng, (route.distanceMeters / 500).toInt(),
        )
        if (key == carWazeKey) return
        carWazeKey = key
        carSpokenWaze = emptySet()
        carWazeMeters = emptyList()
        carWazeAlerts = emptyList()
        carWazeLastFetchMs = 0L
        carWazeJob?.cancel()
        carWazeJob = scope.launch {
            while (carWazeKey == key && !CarBridge.phoneNav) {
                val nowMs = System.currentTimeMillis()
                if (nowMs - carWazeLastFetchMs >= 60_000L) {
                    fetchCarWazeCorridor(key, route)
                }
                delay(60_000L)
            }
        }
    }

    private suspend fun fetchCarWazeCorridor(key: String, route: app.vela.core.model.Route) {
        val poly = route.polyline
        val allowed = app.vela.ui.WazeAlertsPrefs.enabledCategories()
        if (app.vela.ui.GoogleFree.on.value || allowed.isEmpty()) {
            carWazeMeters = emptyList()
            carWazeAlerts = emptyList()
            CarBridge.wazePolice.value = emptyList()
            return
        }
        val alerts = withContext(Dispatchers.IO) {
            val list = runCatching {
                app.vela.core.data.WazePoliceAlerts.fetchAlongCorridor(deps.http, poly)?.filter { it.category() in allowed }
            }.getOrNull()
            withContext(Dispatchers.Main) { app.vela.ui.WazeAlertsPrefs.syncStatusFromClient() }
            list
        } ?: return
        carWazeLastFetchMs = System.currentTimeMillis()
        val projected = withContext(Dispatchers.Default) {
            val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
            alerts.mapNotNull { a ->
                app.vela.core.nav.RouteProjection.alongMeters(poly, cum, a.loc, app.vela.ui.PoliceRoutePlanner.CORRIDOR_M)?.let { m -> m to a }
            }.sortedBy { it.first }
        }
        if (carWazeKey != key || CarBridge.phoneNav) return
        val meters = projected.map { it.first }
        val grouped = app.vela.core.nav.CameraAlerts.group(meters)
        carWazeMeters = grouped.map { it.atM }
        carWazeAlerts = grouped.mapNotNull { g -> projected.minByOrNull { kotlin.math.abs(it.first - g.atM) }?.second }
        CarBridge.wazePolice.value = alerts
        maybeLaunchCarPoliceEvade(route, projected, alerts)
    }

    private fun maybeWarnCarWaze(ns: app.vela.core.nav.NavSession.State) {
        if (carWazeMeters.isEmpty() || !app.vela.ui.WazeAlertsPrefs.masterOn.value) return
        val i = app.vela.core.nav.CameraAlerts.due(
            carWazeMeters, ns.nav.traveledM, lastFixSpeedMps, carSpokenWaze,
            leadMAt = { idx -> app.vela.ui.AlertDistancePrefs.wazeAlertLeadM(carWazeAlerts.getOrNull(idx)) },
        ) ?: return
        carSpokenWaze = carSpokenWaze + i
        val msg = app.vela.ui.PoliceRoutePlanner.wazeAlertWarning(carContext.applicationContext, carWazeAlerts.getOrNull(i)) ?: return
        if (deps.voiceGuide.muted) deps.voiceGuide.alertChime() else deps.voiceGuide.speak(msg)
        CarBridge.toast(msg)
    }

    private fun maybeLaunchCarPoliceEvade(
        route: app.vela.core.model.Route,
        projected: List<Pair<Double, app.vela.core.data.WazePoliceAlert>>,
        baseAlerts: List<app.vela.core.data.WazePoliceAlert>,
    ) {
        val evadeOn = app.vela.core.data.RoutingPrefs.tripEvadePolice ?: app.vela.ui.WazeAlertsPrefs.evadePoliceEffective()
        if (!evadeOn || !app.vela.ui.AppTune.on("wazeEvadePolice", true)) return
        val (car, dest, heading) = deps.navSession.bypassContext() ?: return
        val ns = deps.navSession.state.value
        if (ns.route !== route) return
        val eta0 = ns.remainingDuration
        if (!eta0.isFinite() || eta0 <= 0.0) return
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        if (nowElapsed - carLastEvadeMs < app.vela.ui.PoliceRoutePlanner.LIVE_COOLDOWN_MS) return

        val traveled = ns.nav.traveledM
        val aheadPolice = projected.filter { (atM, a) ->
            a.category() == app.vela.core.data.WazeAlertCategory.POLICE &&
                (atM - traveled) >= app.vela.ui.PoliceRoutePlanner.LIVE_MIN_AHEAD_M &&
                (atM - traveled) <= app.vela.ui.PoliceRoutePlanner.LIVE_MAX_AHEAD_M &&
                atM <= route.distanceMeters - app.vela.ui.PoliceRoutePlanner.END_MARGIN_M
        }
        if (aheadPolice.isEmpty() || aheadPolice.none { (_, a) -> a.id !in carCheckedPoliceIds }) return
        if (carLiveEvadeJob?.isActive == true) return

        carLastEvadeMs = nowElapsed
        aheadPolice.forEach { (_, a) -> carCheckedPoliceIds += a.id }

        carLiveEvadeJob = scope.launch {
            val prefs = app.vela.core.data.RoutingPrefs
            val basePolice = baseAlerts.filter { !it.isExpired() && it.category() == app.vela.core.data.WazeAlertCategory.POLICE }
            val bypass = app.vela.ui.PoliceRoutePlanner.findLiveBypass(
                http = deps.http,
                dataSource = deps.mapDataSource,
                route = route,
                aheadPoliceMeters = aheadPolice.map { it.first },
                car = car,
                dest = dest,
                eta0 = eta0,
                visibleStops = deps.navSession.remainingStops().map { it.location },
                heading = heading,
                avoidTolls = prefs.avoidTollsNow,
                avoidHighways = prefs.avoidHighwaysNow,
                avoidFerries = prefs.avoidFerriesNow,
                basePolice = basePolice,
                stillValid = { !CarBridge.phoneNav && deps.navSession.state.value.route === route && deps.navSession.bypassContext() != null },
            ) ?: return@launch

            val offerVoice = carContext.appQuantityString(app.vela.R.plurals.nav_police_bypass_voice_offer, bypass.avoided, bypass.avoided)
            val acceptVoice = carContext.appString(app.vela.R.string.nav_police_bypass_voice_accept)
            val offered = deps.navSession.offerPoliceBypass(route, bypass.candidate, bypass.avoided, bypass.deltaSeconds, car, offerVoice, acceptVoice)
            android.util.Log.i("VelaWazePolice", "car live evade: ahead=${aheadPolice.size} avoided=${bypass.avoided} offered=$offered")
        }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        // The car's screen going away with the car stopped after a drive: the driver is leaving it.
        app.vela.ui.AutoParking.leave("car screen disconnected")
        CarBridge.live = false
        CarVoiceHandoff.detach()
        app.vela.diag.TripNote.add("car: screen gone")
        clearCarWaze()
        feedJob?.cancel()
        scope.cancel()
        deps.stopMapRenderer() // the shared map renderer lives for the session; stop its collector here
    }

    override fun onCreateScreen(intent: Intent): Screen {
        // Launched via a navigation intent (assistant "navigate to X" / another app)? Go straight to
        // the route preview for that destination; otherwise the normal landing screen.
        parseNavDest(intent)?.let { (dest, name) ->
            return RoutePreviewCarScreen(carContext, deps, name, dest)
        }
        val home = MainCarScreen(carContext, deps)
        // A place name ("navigate to Starbucks") opens the search on it, with the landing screen under it.
        parseNavQuery(intent)?.let { query ->
            carContext.getCarService(ScreenManager::class.java).push(home)
            return SearchCarScreen(carContext, deps, query)
        }
        // Connected in the middle of a drive: the drive screen, with the landing screen under it.
        val nav = deps.navSession.state.value
        if (nav.navigating && !nav.arrived) {
            carContext.getCarService(ScreenManager::class.java).push(home)
            return ActiveNavCarScreen(carContext, deps)
        }
        return home
    }

    private fun showDriveScreen() {
        val screens = carContext.getCarService(ScreenManager::class.java)
        // Before the first screen exists, onCreateScreen decides.
        if (screens.stackSize == 0 || screens.top is ActiveNavCarScreen) return
        // A host that is already gone throws here (see ActiveNavCarScreen).
        try {
            screens.popToRoot()
            screens.push(ActiveNavCarScreen(carContext, deps))
        } catch (e: androidx.car.app.HostException) {
            android.util.Log.i("VelaCar", "car host call failed: ${e.message}")
        }
    }

    /** A navigation intent delivered while the app is already running (the host reuses the session). */
    override fun onNewIntent(intent: Intent) {
        val screens = carContext.getCarService(ScreenManager::class.java)
        parseNavDest(intent)?.let { (dest, name) ->
            screens.push(RoutePreviewCarScreen(carContext, deps, name, dest))
            return
        }
        parseNavQuery(intent)?.let { screens.push(SearchCarScreen(carContext, deps, it)) }
    }

    /** Parse an `androidx.car.app.action.NAVIGATE` intent's `geo:` URI into a destination. Handles
     *  `geo:lat,lng` and `geo:0,0?q=lat,lng(Label)`; a free-text `q=` (needs geocoding) returns null
     *  (the app just opens normally). NB `geo:` URIs are OPAQUE (non-hierarchical), so `Uri
     *  .getQueryParameter()` THROWS ("This isn't a hierarchical URI") — we parse the scheme-specific
     *  part by hand instead. */
    private fun parseNavDest(intent: Intent): Pair<LatLng, String>? {
        if (intent.action != CarContext.ACTION_NAVIGATE) return null
        val uri: Uri = intent.data ?: return null
        val ssp = uri.schemeSpecificPart ?: return null
        val coordRe = Regex("""(-?\d+\.?\d*)\s*,\s*(-?\d+\.?\d*)\s*(?:\((.*)\))?""")
        // Prefer a `q=` payload (geo:0,0?q=lat,lng(Label)); else the bare `geo:lat,lng` coords.
        val qVal = ssp.substringAfter("q=", "").takeIf { it.isNotBlank() }
        val target = qVal ?: ssp.substringBefore('?')
        coordRe.find(target)?.let { m ->
            val lat = m.groupValues[1].toDoubleOrNull(); val lng = m.groupValues[2].toDoubleOrNull()
            // Reject the placeholder 0,0 only when it came from the bare coords (a real q= 0,0 is unheard of).
            if (lat != null && lng != null && !(qVal == null && lat == 0.0 && lng == 0.0)) {
                return LatLng(lat, lng) to m.groupValues[3].ifBlank { "Destination" }
            }
        }
        return null
    }

    /** The free-text `q=` of a NAVIGATE intent (`geo:0,0?q=Starbucks`), which [parseNavDest]
     *  leaves alone; null when there is none. The search runs near the car, like a typed one. */
    private fun parseNavQuery(intent: Intent): String? {
        if (intent.action != CarContext.ACTION_NAVIGATE) return null
        if (parseNavDest(intent) != null) return null
        return navQueryOf(intent.data?.schemeSpecificPart ?: return null)
    }
}

/** The free-text `q=` of a `geo:` URI's scheme-specific part (`0,0?q=Pizza+place&z=10`), decoded
 *  after the split (some senders percent-encode it); null when there is none. A coordinate `q=`
 *  never reaches this: `parseNavDest` takes it first. */
internal fun navQueryOf(schemeSpecificPart: String): String? {
    val raw = schemeSpecificPart.substringAfter("q=", "").substringBefore('&').replace('+', ' ')
    val query = runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
    return query.trim().takeIf { it.isNotEmpty() }
}
