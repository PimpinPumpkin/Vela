package app.vela.ui.map

import android.content.Context
import app.vela.R
import app.vela.core.data.MapDataSource
import app.vela.core.location.LocationProvider
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
import app.vela.core.nav.NavSession
import app.vela.core.voice.VoiceGuide
import app.vela.service.NavigationService
import app.vela.voice.PiperSynth
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The nav side of the map screen, carved out of MapViewModel (issue #417, refactor 3, step 1):
 * starting, stopping, demo drives and trip replays, the nav-state observer that mirrors
 * [NavSession] into [MapUiState], tunnel dead reckoning, the per-route corridor fetches (controls,
 * speed cameras), the spoken warnings, the route bar and resume-after-process-death.
 *
 * State stays in the shared [MapUiState] flow the view model owns; what the nav code needs from
 * the rest of the view model (live GPS on/off, status cards, the speed-limit badge, route naming)
 * comes through [Host], so this class never reaches into the view model. Construct it ABOVE the
 * view model's `init`: [bind] launches the observer, whose first pass runs inline.
 */
internal class NavController(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val _state: MutableStateFlow<MapUiState>,
    private val navSession: NavSession,
    private val locationProvider: LocationProvider,
    private val dataSource: MapDataSource,
    private val tripStore: app.vela.replay.TripStore,
    private val voice: VoiceGuide,
    private val diag: app.vela.core.diag.DiagLog,
    private val http: okhttp3.OkHttpClient,
    private val host: Host,
) {
    /** What the nav code needs from the view model. */
    interface Host {
        var destination: LatLng?
        /** How good the fix the shown routes started from was, in meters (`NavSession.start`'s
         *  `originAccuracyM`): infinite for no usable fix, null for a chosen start. */
        val routeOriginAccuracyM: Double?
        /** How good the live fix [s] carries is, the worse of the dot's filtered accuracy and the
         *  last fix's own (`MapViewModel.originFixAccuracyM`). */
        fun liveOriginAccuracyM(s: MapUiState): Double?
        var controlsBox: DoubleArray?
        /** Cancel a viewport controls fetch that is still inside its settle (see refreshNavRouteControls). */
        fun cancelViewportControls()
        /** Stop the route chooser's background fetches (the other modes' times): a drive is starting. */
        fun cancelChooserPrefetch()
        var autoStartOnRoute: Boolean
        fun startLocation()
        fun pauseLiveLocation()
        fun restartStaleTimer()
        fun flashStatus(msg: String, millis: Long = 4500L)
        fun showStatus(msg: String, voiceAction: Boolean = false)
        fun updateSpeedLimit(here: LatLng)
        /** A list's sound for a place this fix is passing (a simulated drive's fixes skip the live handler). */
        fun passAlert(here: LatLng, speedMps: Double?)
        fun clearSpeedLimit()
        fun clearSelection()
        fun neuralSynthFor(engineId: String?): PiperSynth?
        suspend fun nameIfNeeded(route: Route): Route
        suspend fun roadFeaturesCoverRoute(poly: List<LatLng>): MapViewModel.RoadCover
        fun sanePosition(here: LatLng, prev: LatLng?, lastSpeed: Float?, dt: Double, outlierStreak: IntArray): LatLng
        fun gateMeasuredSpeed(raw: Float, dt: Double): Float?
        fun onNavRoadLatin(map: Map<String, String>)
        /** A route's own Latin names (`Route.roadNamesLatin`), which win over the tiles'. */
        fun onRouteRoadLatin(map: Map<String, String>)
        fun clearRouteLatin()
        /** Drop saved drives past their days, when that setting is on. */
        fun pruneOldTrips()
        /** A drive is starting: stop a running location test and close its trip, so the drive
         *  never records into it. */
        fun endLocationTest()
        /** A blocking posted-limit lookup (km/h or null) for points near [near], the badge's sources. */
        suspend fun roadLimitLookup(near: LatLng): (LatLng) -> Double?
    }

    private val settingsPrefs = appContext.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)

    private var replayJob: Job? = null
    /** True while [stopNav] ends the drive itself, so the session's own end is not taken for one
     *  that came from the notification or the car screen. */
    private var endingNav = false
    /** Set by a phone start ([launchNav], [resumeNav]) before it starts the session, and taken by
     *  the observer's first pass of that drive, so a drive the session reports with no phone start
     *  is known for the car screen's. */
    private var phoneStartPending = false
    private var replayOwnsNav = false // a replay auto-started the nav session → tear it down on end/supersede
    private var runUpGen = 0 // counts replayTrip calls: the newest one owns the run-up's mute
    /** The route the recording's last block holds ([syncTripRoute]). */
    private var lastTripRoute: app.vela.core.model.Route? = null

    /**
     * Write the drive's route into the recording as a new block when it changed (a reroute, a
     * faster route taken). Called by the state collector and, before each engine input is
     * written, by the location path, so an input never lands in the file ahead of the route it
     * ran against (the collector can run a fix late). The start route is written by [startNav];
     * the same line handed back with more on it (lights) is the same block.
     */
    fun syncTripRoute(route: app.vela.core.model.Route? = navSession.state.value.route, navigating: Boolean = navSession.state.value.navigating) {
        if (!navigating || route == null) return
        val last = lastTripRoute
        if (route === last) return
        if (last != null && route.polyline !== last.polyline) tripStore.saveRoute(route, navSession.lastSwapReason)
        // The same line with more on it (its lights marked, the arrival's side): the steps that
        // changed, as MU lines under the block already written.
        else tripStore.updateRoute(route, navSession.lastSwapReason)
        lastTripRoute = route
    }

    private var lastRecordedRoute: app.vela.core.model.Route? = null // last route block written to the
                                                                     // active trip (route swaps append)
    // Nav resume across process death: persist just the DESTINATION (+ label/mode) when nav starts, so if
    // the OS reaps the backgrounded process mid-drive (Android-14 FGS-location limits on GrapheneOS), the
    // next launch can offer to resume - re-fetching a FRESH route from wherever you are now. Route isn't
    // serialized; re-routing from the current fix is simpler + handles the distance you covered while away.
    private val navResumePrefs = appContext.getSharedPreferences("vela_nav_resume", Context.MODE_PRIVATE)
    private var resumeDest: LatLng? = null   // stashed target for resumeNav() after maybeOfferResume()
    private var resumeMode: TravelMode = TravelMode.DRIVE
    private var lastNavHeartbeatMs = 0L       // last time we refreshed the persisted-nav "at" timestamp (see MapViewModel.NAV_HEARTBEAT_MS)
    private var persistedStops: List<NavSession.NavStop>? = null // the stops ahead as last written to the resume record
    // One speeding timing for the process: the look ahead with no route runs it too (DriveAlerts).
    private val speeding = app.vela.ui.DriveAlerts.speeding

    private var drProgressM = Double.NaN
    private var drSpeed = 0.0
    private var drTotalM = 0.0
    private var drCapM = Double.MAX_VALUE // along-route meters the reckoning will not pass: short of the next turn
    private var drLastMs = 0L
    /** Last time a guidance-quality fix fed navSession; the view model's location collector writes it,
     *  the tunnel dead-reckon loop reads it to detect a quiet feed. */
    @Volatile var lastNavFedMs = 0L

    private var stripAtMs = 0L

    /** Save the map along the drive's route while there is signal ([app.vela.offline.OfflineMaps.saveRouteStrip]):
     *  at the start, then for a new route at most every [STRIP_GAP_MS]. */
    private fun saveRouteStrip(route: app.vela.core.model.Route, first: Boolean) {
        if (_state.value.offline || route.polyline.size < 2) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!first && now - stripAtMs < STRIP_GAP_MS) return
        stripAtMs = now
        app.vela.offline.OfflineMaps.saveRouteStrip(appContext, _state.value.styleUri, route.polyline)
    }

    /** Whether a route-corridor controls fetch owns [MapUiState.trafficControls] for this drive. */
    val corridorControlsActive: Boolean get() = navControlsKey != null

    /** Launch the observers. Called once from the view model's init; the nav-state observer's first
     *  pass runs inline, so everything it touches is declared above this call. */
    fun bind() {
        // The alerts that run from the fixes with no route (driving mode, the car screen) live in a
        // process-wide holder; while this controller lives it adds the phone's card and the trip
        // notes, and keeps a drive's alerts here.
        app.vela.ui.DriveAlerts.bind(appContext, navSession, voice)
        val phoneSide = object : app.vela.ui.DriveAlerts.PhoneSide {
            override fun card(msg: String) = host.flashStatus(msg, 6000L)
            override fun note(line: String) = tripStore.note("K", line)
        }
        app.vela.ui.DriveAlerts.attachPhone(phoneSide)
        scope.launch {
            try { kotlinx.coroutines.awaitCancellation() } finally { app.vela.ui.DriveAlerts.detachPhone(phoneSide) }
        }
        // Tunnel dead reckoning: keeps nav estimating along the route when GPS drops (see the
        // loop's own comment). Runs for the process lifetime; every tick self-gates on nav state.
        scope.launch { tunnelDeadReckonLoop() }
        // While this controller lives it fills CarBridge, so the car makes no Overpass request of its own.
        scope.launch {
            app.vela.car.CarBridge.phoneControllers.incrementAndGet()
            try { kotlinx.coroutines.awaitCancellation() } finally { app.vela.car.CarBridge.phoneControllers.decrementAndGet() }
        }
        scope.launch {
            navSession.state.collect { ns ->
                // Persist the recorded trip the instant we arrive, so it survives even if
                // the user never taps "Done" on the arrival card. finishTrip is idempotent,
                // so the later Done → stopNav → finishTrip is a harmless no-op.
                val justArrived = ns.arrived && !_state.value.arrived
                val navStarted = ns.navigating && !_state.value.navigating
                // A drive ended outside the phone's End: the notification's End or the car screen's,
                // which stop the session itself. The phone's own teardown runs at the end of this
                // pass, as stopNav does, so the trip closes and stops taking fixes, the resume offer
                // goes and the route leaves the map.
                val endedElsewhere = !ns.navigating && _state.value.navigating && !ns.arrived &&
                    !endingNav && !replayOwnsNav && !_state.value.replaying
                // An arrival ended elsewhere (Done on the car's arrival card, the notification's End):
                // the phone's arrival card goes too, as with its own Done.
                val arrivalEndedElsewhere = !ns.navigating && !ns.arrived && _state.value.arrived &&
                    !endingNav && !replayOwnsNav && !_state.value.replaying
                // A drive begun elsewhere (the car screen, a replay) ends a location test first, so
                // the drive records its own trip. A drive started on the car screen, which starts the
                // session itself, is then recorded and kept for a resume as a phone start is, before
                // the route sync below writes to it.
                if (navStarted) {
                    host.endLocationTest()
                    if (startedOnCar(phoneStartPending, _state.value.replaying)) adoptCarDrive(ns)
                    phoneStartPending = false
                }
                // Record LIVE route swaps (reroute / accepted faster route) into the active trip
                // as a new RP/RD/M block at the current fix position - without this the saved trip
                // held only the start route while the drive continued on another, and a replay/
                // audit diffed the trace against a route the driver wasn't on ("arrow on another
                // street"). TripLog parses the blocks as segments; replay swaps at the same spot.
                val nsRoute = ns.route
                // The same line with its traffic lights marked (lightCues) is the same route: no
                // trip block, no second look for what lies along it.
                if (ns.navigating && nsRoute != null && nsRoute !== lastRecordedRoute && nsRoute.polyline === lastRecordedRoute?.polyline) {
                    lastRecordedRoute = nsRoute
                }
                syncTripRoute(nsRoute, ns.navigating)
                if (ns.navigating && nsRoute != null && nsRoute !== lastRecordedRoute) {
                    val first = lastRecordedRoute == null
                    // A re-drive's routes reach logcat when asked for (VelaRC at DEBUG): no file
                    // is written in a replay, and the routes it switched to are what is compared.
                    if (_state.value.replaying && nsRoute.polyline !== lastRecordedRoute?.polyline && android.util.Log.isLoggable("VelaRC", android.util.Log.DEBUG)) {
                        android.util.Log.d("VelaRC", "driven," + app.vela.core.replay.TripLog.candidatePayload(navSession.lastSwapReason, nsRoute.source.name.lowercase(), emptyList(), nsRoute))
                    }
                    lastRecordedRoute = nsRoute
                    // Never in a recorded-trip replay (no live lookups); a simulated drive is a drive.
                    if (!_state.value.replaying || _state.value.demoDriving) lightCues(nsRoute, first)
                    // A route brings its roads' Latin aliases along (an obf route's name:en, Google's
                    // names for streets in another script); the tile path adds more as nav tiles
                    // load, and nav end resets the dictionary.
                    if (nsRoute.roadNamesLatin.isNotEmpty()) host.onRouteRoadLatin(nsRoute.roadNamesLatin)
                    // Controls (lights/stop signs) for the WHOLE route in one corridor fetch (issue
                    // #248) - never during a recorded-trip replay (hermetic, no live fetches), but a
                    // DEMO drive keeps it: demoDriving ⟹ replaying under the hood, yet it's presented
                    // as real nav and does live fetches (device-caught 2026-08-08: the bare !replaying
                    // guard silently skipped the fetch on every simulated drive).
                    val vs = _state.value
                    val allowLive = !(vs.replaying && !vs.demoDriving)
                    app.vela.car.CarBridge.liveCorridorAllowed = allowLive
                    // A replay draws the route's signs too, from the file on the phone: without
                    // them it fell back to every sign in view, which is not what the drive showed.
                    // It still makes no live request for them (no Overpass, no camera lookups).
                    if (!allowLive) refreshNavRouteControls(nsRoute, liveFetch = false)
                    if (!vs.replaying) saveRouteStrip(nsRoute, first)
                    if (allowLive) {
                        refreshNavRouteControls(nsRoute)
                        refreshRouteSpeedCams(nsRoute) // spoken camera warnings (issue #229)
                        refreshRouteWazePolice(nsRoute) // Waze police reports along route
                        refreshRouteFlock(nsRoute) // plate-camera card / voice alerts
                        refreshRouteBridges(nsRoute) // bridge openings in the Netherlands (NDW)
                    }
                }
                if (!ns.navigating) {
                    lastRecordedRoute = null
                    lastTripRoute = null
                    clearNavRouteControls()
                    routeCamMeters = emptyList(); routeCamKey = null; spokenCams = emptySet()
                    routePoliceMeters = emptyList(); routePoliceKey = null; spokenPolice = emptySet()
                    checkedPoliceAlertIds.clear(); lastLivePoliceEvadeMs = 0L; livePoliceEvadeJob?.cancel()
                    app.vela.car.CarBridge.clear()
                    clearRouteFlock()
                    clearRouteBridges()
                    speeding.reset()
                    clearLimitDrops()
                    announcedDropPoints = emptyList()
                }
                // Mirror the drive into the theme holder: the "day and night while navigating"
                // setting (issue #262) is the one theme input that is not a preference.
                app.vela.ui.theme.AppTheme.navigating.value = ns.navigating
                // The drive's look on the map (DriveLive), written here so it is right in the
                // background, where the map does not recompose.
                app.vela.ui.map.DriveLive.set(ns.navigating, ns.paused)
                // The next maneuver's point for the drive camera's zoom to the next turn (SPEC 4.7,
                // Framing). Change-gated on the route and the step inside.
                NavTurnTarget.update(if (ns.navigating) nsRoute else null, ns.nav.stepIndex)
                // The arrows on the route at the turns ahead (issue #804), same gating, and up to
                // the next stop.
                app.vela.ui.TurnArrows.update(if (ns.navigating) nsRoute else null, ns)
                // The next stop's figures for the bottom bar, beside the whole trip's.
                val toStop = ns.nextStop
                app.vela.ui.nav.NavLegFigures.leg.value =
                    if (ns.navigating && toStop != null) app.vela.ui.nav.NavLegFigures.Leg(toStop, ns.nav.remainingDistance, ns.nav.remainingDuration) else null
                // Speak an approach warning for a camera coming up (issue #229). Cheap per tick:
                // a scan of a short list; the projection was done once when the route landed.
                if (ns.navigating) { maybeWarnCamera(ns); maybeWarnPolice(ns); maybeWarnFlock(ns); maybeWarnSpeeding(); maybeWarnBridge(ns); maybeWarnLimitDrop(ns) }
                _state.update {
                    val route = if (ns.navigating && ns.route != null) ns.route else it.activeRoute
                    val was = it.activeRoute
                    it.copy(
                        navigating = ns.navigating,
                        navPaused = ns.paused,
                        // Every drive starts in the chosen orientation (heading-up unless
                        // Settings > Navigation says north-up, or Settings > Map keeps north up).
                        // The compass toggle is per-drive.
                        navNorthUp = if (navStarted) app.vela.ui.NavNorthUp.on.value || app.vela.ui.NorthLock.on.value else it.navNorthUp,
                        arrived = ns.arrived,
                        nav = ns.nav,
                        maneuverText = ns.maneuverText,
                        activeRoute = route,
                        // A route with other steps (a reroute, a faster route, a stop) ends a
                        // swiped-ahead preview: its index would show the new route's step of that
                        // number and fly the camera there. Lights or traffic added keep it.
                        previewStepIndex = it.previewStepIndex?.takeIf {
                            route === was || (route != null && was != null && app.vela.core.nav.CardSteps.sameSteps(was.maneuvers, route.maneuvers))
                        },
                        tripAhead = ns.tripAhead,
                        fasterRoute = ns.fasterRoute,
                        fasterSavingSeconds = ns.fasterSavingSeconds,
                        fasterPoliceAvoided = ns.fasterPoliceAvoided,
                        arrivedLabel = ns.destinationLabel,
                        navDestAddress = ns.destinationAddress,
                        arrivedDistanceMeters = ns.tripDistanceMeters,
                        arrivedSeconds = ns.tripElapsedSeconds,
                    ).acrossDriveEdge(started = ns.navigating && !it.navigating, ended = !ns.navigating && it.navigating)
                }
                // Local-only nav breadcrumbs (no-op unless Diagnostics is opted in): a
                // start/arrival trail + per-drive distance & time, so an exported session shows
                // what the nav engine did - the tuning signal that pairs with the raw GPS trip
                // trace. Rides the existing opt-in; never uploaded.
                if (navStarted) diag.record("nav", "start → ${ns.destinationLabel.ifBlank { "host.destination" }}")
                // Route bar (issue #228). Two clocks on purpose: the MARKS are projected onto the
                // route once per route (O(marks x polyline), far too heavy for a progress tick),
                // while the model itself is rebuilt from the cached marks every tick, which is
                // just arithmetic. Nav-end clears both.
                if (_state.value.routeBarEnabled) updateRouteBar(ns) else if (_state.value.routeBar != null) {
                    _state.update { it.copy(routeBar = null) }
                }
                // Heartbeat the resume timestamp while a REAL drive is under way (skip replay/demo, which
                // don't persist) so the resume window measures time since the INTERRUPTION, not since nav
                // start - else a drive longer than MapViewModel.RESUME_MAX_AGE_MS could never be resumed (audit 2026-07-06).
                if (ns.navigating && !_state.value.replaying && navResumePrefs.contains("lat")) {
                    val now = System.currentTimeMillis()
                    if (now - lastNavHeartbeatMs > MapViewModel.NAV_HEARTBEAT_MS) {
                        lastNavHeartbeatMs = now
                        navResumePrefs.edit().putLong("at", now).apply()
                    }
                    // The stops still ahead, written when a stop is passed or the list is edited, so
                    // a resumed drive neither skips one nor goes back to one already reached.
                    val ahead = navSession.stopsAhead()
                    if (ahead != persistedStops) {
                        persistedStops = ahead
                        navResumePrefs.edit().putString("stops", app.vela.core.nav.ResumeStops.encode(ahead)).apply()
                    }
                }
                if (justArrived) {
                    tripStore.finishTrip()
                    if (!_state.value.replaying || _state.value.demoDriving) offerDrivenRoute()
                    // Don't touch the resume pref on a REPLAY/DEMO arrival - those never persisted one, and a
                    // real drive could be paused underneath (a replay riding an active nav); only a genuine
                    // live arrival should clear it (audit 2026-07-07).
                    if (!_state.value.replaying) clearPersistedNav()
                    // NavEvent.Arrived fires only at the FINAL host.destination, so this is safe for multi-stop trips.
                    diag.record(
                        "nav",
                        "arrived → ${ns.destinationLabel.ifBlank { "host.destination" }}",
                        String.format(
                            java.util.Locale.US, "drove %.2f mi in %.0f min",
                            ns.tripDistanceMeters / 1609.34, ns.tripElapsedSeconds / 60.0,
                        ),
                    )
                }
                if (endedElsewhere) stopNav() else if (arrivalEndedElsewhere) finishNav()
            }
        }
        // Flipping "Warn me out loud" on MID-DRIVE fetches the current route's cameras right away;
        // before, the fetch only ran on a route change, so the toggle did nothing until the next
        // reroute (review 2026-09-12). Flipping it off clears the list through the same function.
        scope.launch {
            androidx.compose.runtime.snapshotFlow { app.vela.ui.SpeedCamWarn.on.value && app.vela.ui.SpeedCams.on.value }
                .collect { on ->
                    val r = navSession.state.value.route ?: return@collect
                    val vs = _state.value
                    if (on && vs.replaying && !vs.demoDriving) return@collect
                    if (on) routeCamKey = null // force the fetch even for the same route
                    refreshRouteSpeedCams(r)
                }
        }
        scope.launch {
            androidx.compose.runtime.snapshotFlow { app.vela.ui.WazeAlertsPrefs.masterOn.value }
                .collect { on ->
                    val r = navSession.state.value.route ?: return@collect
                    if (on) routePoliceKey = null
                    refreshRouteWazePolice(r)
                }
        }
        // Same for the plate-camera alerts: turning either one on mid-drive projects the current
        // route's cameras now; turning both off clears them.
        scope.launch {
            androidx.compose.runtime.snapshotFlow { app.vela.ui.FlockNavAlert.card.value || app.vela.ui.FlockNavAlert.voice.value }
                .collect { on ->
                    val r = navSession.state.value.route ?: return@collect
                    if (!navSession.state.value.navigating) return@collect
                    val vs = _state.value
                    if (vs.replaying && !vs.demoDriving) return@collect
                    if (on) routeFlockKey = null // force the projection even for the same route
                    refreshRouteFlock(r)
                }
        }
        // Same for bridge openings: on mid-drive asks NDW now, off clears the list.
        scope.launch {
            androidx.compose.runtime.snapshotFlow { app.vela.ui.BridgeAlert.on.value }
                .collect { on ->
                    val r = navSession.state.value.route ?: return@collect
                    if (!navSession.state.value.navigating) return@collect
                    val vs = _state.value
                    if (vs.replaying && !vs.demoDriving) return@collect
                    if (on) routeBridgeKey = null
                    refreshRouteBridges(r)
                }
        }
    }

    private var navStartJob: kotlinx.coroutines.Job? = null

    fun startNav() {
        host.autoStartOnRoute = false // an explicit Start supersedes any pending auto-start
        val route = _state.value.activeRoute ?: return
        // RE-ENTRANCY GUARD (user 2026-07-16: multiple "Starting navigation" from double-tapping
        // while start was slow): ignore Start while a start is already in flight or nav is running.
        if (navStartJob?.isActive == true || _state.value.navigating) return
        host.cancelChooserPrefetch()
        // The pre-nav search's results are stale junk once driving - and the nav bottom slot
        // yields to a NON-EMPTY results list (the in-nav along-route flow), so leftovers from
        // planning made the chooser's Start bar render over a live drive (device 2026-07-14).
        // A step looked at in the chooser is not carried into the drive, which would open on it.
        _state.update { it.copy(results = emptyList(), query = "", resultsCollapsed = false, previewStepIndex = null) }
        navStartJob = scope.launch {
            // If they hit Start before a picked alternate finished naming, name it first (this IS
            // on the critical path - the route isn't drivable until it's named - but it's a fast
            // OSRM snap, not the 25 s Overpass fetch that used to block here).
            val named = if (route.provisional) host.nameIfNeeded(route).also { _state.update { s -> s.copy(activeRoute = it) } } else route
            // Google-style courtesy: warn once, card + voice, when this drive lands within an hour
            // of the host.destination's closing time (or after it).
            maybeWarnClosingSoon(named)
            // START IMMEDIATELY. The traffic lights for the "pass the light, then turn" cue are
            // looked up after the drive has begun (lightCues, from the route observer): waiting
            // for them here once kept Start dead for up to 20 s.
            if (settingsPrefs.getBoolean("demo_drive", false)) startDemoDrive(named) else launchNav(named)
        }
    }

    /** Warn at nav start when the trip reaches a place within an hour of its closing, or after it,
     *  so nobody drives forty minutes to a place that locks its doors on arrival. Checks every stop
     *  still ahead (issue #606), then the destination; one warning, the earliest problem first,
     *  flashed, spoken and sent to the car. Closing time comes from the place's own localized status
     *  text ([app.vela.core.data.ClosingTime]); no parsable status, no warning. */
    private fun maybeWarnClosingSoon(route: app.vela.core.model.Route) {
        for ((stop, eta) in stopArrivals(route, _state.value.directionsWaypoints)) {
            closingMessage(stop, eta)?.let { warnClosing(it); return }
        }
        val sel = _state.value.selected ?: return
        val end = route.polyline.lastOrNull() ?: return
        if (sel.location.distanceTo(end) > 200.0) return // the selected place isn't this trip's host.destination
        closingMessage(sel, route.durationInTrafficSeconds ?: route.durationSeconds)?.let { warnClosing(it) }
    }

    /** Seconds from now to each of [stops] along [route]: the route's own leg times up to the
     *  stop when it carries them ([app.vela.core.nav.NavEngine.legSecondsTo]), else the trip's
     *  time less the steps' pro-rated time past the stop's mark
     *  ([app.vela.core.nav.NavEngine.secondsBeyond]); the figure the bar starts the stop on. A
     *  stop the line does not pass near ([app.vela.core.nav.NavEngine.stopMarks]) is skipped. */
    private fun stopArrivals(route: app.vela.core.model.Route, stops: List<Place>): List<Pair<Place, Double>> {
        if (stops.isEmpty() || route.polyline.size < 2) return emptyList()
        val total = route.durationInTrafficSeconds ?: route.durationSeconds
        val marks = app.vela.core.nav.NavEngine.stopMarks(route, stops.map { it.location })
        return stops.indices.mapNotNull { i ->
            marks[i]?.let { m ->
                val toStop = app.vela.core.nav.NavEngine.legSecondsTo(route, m) ?: (total - app.vela.core.nav.NavEngine.secondsBeyond(route, m))
                stops[i] to toStop.coerceIn(0.0, total.coerceAtLeast(0.0))
            }
        }
    }

    /** A stop added during the drive (issue #606): once the replanned route is in, the stop's place
     *  along it gives its arrival, and the same check runs on it. Waits up to 20 s for the new route. */
    private fun warnClosingForAddedStop(p: Place) {
        if (p.statusText.isNullOrBlank()) return
        val before = navSession.state.value.route
        scope.launch {
            val fresh = kotlinx.coroutines.withTimeoutOrNull(20_000L) {
                navSession.state.first { it.route != null && it.route !== before }.route
            } ?: return@launch
            val eta = stopArrivals(fresh, listOf(p)).firstOrNull()?.second ?: return@launch
            closingMessage(p, eta)?.let { warnClosing(it) }
        }
    }

    /** "X closes at 9:00 PM and you arrive around 8:40 PM" when [p] closes within an hour of an
     *  arrival [etaSec] from now, or before it; null otherwise or when its hours are unknown. */
    private fun closingMessage(p: Place, etaSec: Double): String? {
        val closing = app.vela.core.data.ClosingTime.closingMinuteOfDay(p.statusText, p.openNow) ?: return null
        val cal = java.util.Calendar.getInstance()
        val nowMin = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        // A closing that reads EARLIER than now is past midnight ("Closes 1 AM" seen at 11 PM).
        val closeAbs = if (closing < nowMin) closing + 24 * 60 else closing
        val arriveMin = nowMin + (etaSec / 60.0).toInt()
        val gap = closeAbs - arriveMin
        if (gap >= 60) return null
        return appContext.getString(
            if (gap < 0) R.string.mapvm_closing_before_arrival else R.string.mapvm_closing_soon,
            p.name,
            formatMinuteOfDay(closeAbs % 1440),
            formatMinuteOfDay(arriveMin % 1440),
        )
    }

    private fun warnClosing(msg: String) {
        host.flashStatus(msg, 15_000L)
        voice.speak(msg)
        app.vela.car.CarBridge.toast(msg)
    }

    /** A minute-of-day on the clock chosen in Settings, in the app's language. */
    private fun formatMinuteOfDay(min: Int): String =
        java.time.LocalTime.of(min / 60, min % 60).format(app.vela.ui.clockTimeFormatter())

    /** Drive [route] as a synthetic GPS trace ([DemoTrace] → the recorded-trip [LocationProvider.replay]
     *  path), so navigation runs with NO real fix - for demos, screenshots and testing nav anywhere.
     *  Reuses the replay machinery wholesale (hermetic nav, puck physics, camera, voice); the synthetic
     *  fixes are clean (monotonic time, real speed/bearing) so they skip the outlier/standstill gating a
     *  recorded trace needs. Ends like a replay: live GPS resumes, the route/dot reset. */
    private fun startDemoDrive(route: app.vela.core.model.Route) {
        val dest = host.destination ?: route.polyline.lastOrNull() ?: return
        val fixes = app.vela.core.location.DemoTrace.fromRoute(route)
        if (fixes.size < 2) { host.flashStatus(appContext.getString(R.string.mapvm_no_track_to_replay)); return }
        beginDriveTrace(route)
        replayJob?.cancel()
        if (replayOwnsNav) { navSession.stop(); replayOwnsNav = false; host.destination = null }
        host.pauseLiveLocation() // live GPS (and its stale timer) pause while the trace owns the puck
        val resumeLoc = _state.value.myLocation
        _state.update { it.copy(replaying = true, demoDriving = true, navCameraDetached = false) }
        val label = _state.value.selected?.name.orEmpty()
        val job = scope.launch {
            try {
                host.destination = dest
                val engine = _state.value.selectedEngine?.packageName
                host.neuralSynthFor(engine)?.let { voice.neural = it }
                navSession.replayMode = true
                // Pass the REAL travel mode: haptics are per-mode (bike buzzes by default, driving
                // doesn't), so a demo of a bike route must buzz like the real ride would. And the
                // stops (2026-09-14): a demo used to start the session without them, so per-stop
                // cues and the mid-drive stops editor (#402) had nothing to work with.
                val demoStops = navStopsFor(route, _state.value.directionsWaypoints)
                navSession.start(route, dest, label, engine, demoStops, _state.value.travelMode)
                replayOwnsNav = true
                // Demo mode presents as REAL nav, so the ongoing turn notification is part of
                // what's being demoed (and how it gets verified without a drive).
                NavigationService.start(appContext)
                // `adb shell setprop debug.vela.tune.demoSpeedup 3` runs the demo at a trip replay's
                // speed, so playback-only behavior can be reproduced without a recorded trip.
                var sawNav = false
                // The demo drives the route the drive is ON. A stop added or the stops edited
                // mid-drive replans from where the car is, and the trace is drawn again along the
                // new line; it used to carry on down the old one, off the route it was showing.
                var driven = route
                var trace = fixes
                while (true) {
                    var replanned: app.vela.core.model.Route? = null
                    locationProvider.replay(trace, speedup = demoSpeedup()).takeWhile { replanned == null }.collect { loc ->
                        if (replayJob !== coroutineContext[Job]) return@collect // superseded
                        // Ended somewhere else (the car's End button): the trace stops with the drive.
                        if (navSession.state.value.navigating) sawNav = true
                        else if (sawNav) { coroutineContext[Job]?.cancel(); return@collect }
                        val here = LatLng(loc.latitude, loc.longitude)
                        _state.update {
                            it.copy(
                                myLocation = here, myBearing = loc.bearing, mySpeed = loc.speed,
                                mySpeedRaw = loc.speed, center = here, myLocationStale = false,
                            )
                        }
                        navSession.onSimulatedFix(here, app.vela.ui.Units.imperial.value, loc.speed, loc.bearing, loc.accuracy)
                        recordDriveFix(here)
                        host.updateSpeedLimit(here)
                        host.passAlert(here, loc.speed.toDouble())
                        val now = navSession.state.value.route
                        if (now != null && now !== driven && navSession.state.value.navigating) {
                            if (demoReplanned(driven, now, here)) replanned = now else driven = now
                        }
                    }
                    val next = replanned ?: break
                    driven = next
                    trace = app.vela.core.location.DemoTrace.fromRoute(next, startMps = (_state.value.mySpeed ?: 0f).toDouble().coerceAtLeast(1.0))
                    if (trace.size < 2) break
                }
            } finally {
                if (replayJob === coroutineContext[Job]) {
                    replayJob = null
                    navSession.replayMode = false
                    // A demo that drove to its end stops on the arrival card, as a real drive
                    // does, and Done ends it through stopNav. One that was ended early is torn
                    // down here.
                    val arrived = replayOwnsNav && navSession.state.value.arrived
                    if (replayOwnsNav && !arrived) { navSession.stop(); host.destination = null }
                    replayOwnsNav = false
                    if (!arrived) NavigationService.stop(appContext)
                    host.clearSpeedLimit()
                    _state.update {
                        if (arrived) {
                            // The driven route stays under the card. The chooser and its other
                            // routes do not come back.
                            it.copy(
                                replaying = false, demoDriving = false, speedLimitKmh = null,
                                routes = emptyList(), directionsOpen = false, showSteps = false, previewStepIndex = null,
                                myLocation = resumeLoc ?: it.myLocation, mySpeed = null, mySpeedRaw = null,
                            )
                        } else it.copy(
                            replaying = false, demoDriving = false, speedLimitKmh = null,
                            routes = emptyList(), activeRoute = null, directionsOpen = false,
                            showSteps = false, previewStepIndex = null,
                            myLocation = resumeLoc ?: it.myLocation,
                            // The last simulated speed otherwise outlives the drive: parked with
                            // sim-location on, no fresh fix ever zeroes it, so the speed readout
                            // (movingFree keys on mySpeed) stuck on screen (device 2026-07-13).
                            mySpeed = null, mySpeedRaw = null,
                        )
                    }
                    host.startLocation()
                }
            }
        }
        replayJob = job
    }

    /** Fold traffic-light landmark clauses into [route]'s turns. Standard behavior since 2026-07-17
     *  (the Advanced toggle it hid behind was cut - "pass the light, then turn right" when a turn is
     *  ambiguous is just better guidance, exactly when Google says it); the enrichment itself stays
     *  conservative (1-2 lights, plain surface-street turns only) and is a NO-OP in languages whose
     *  NavStrings table doesn't implement passLights (currently all but English). Best-effort + IO;
     *  a fetch miss just leaves the route unchanged. */
    /**
     * Settings > Navigation "Lights and stop signs in directions" (pref `nav_traffic_lights`, on
     * by default, [NAV_TRAFFIC_LIGHTS_DEFAULT]): mark the lights and stop signs before each turn of [route], the one just taken
     * up by the drive, and the turns at one, and hand the marked copy to the session, which speaks
     * "Go past this light, then ...", "At the light, ..." and "At the stop sign, ..." from it.
     * Nothing is looked up with the switch off or in a language with none of the phrases. Both
     * come from the road features file of the region, which downloads by itself. Where the catalog
     * has no region, the public Overpass server is asked for the lights of the [first] route of a
     * drive only, never for each reroute.
     */
    private fun lightCues(route: app.vela.core.model.Route, first: Boolean) {
        if (!settingsPrefs.getBoolean("nav_traffic_lights", NAV_TRAFFIC_LIGHTS_DEFAULT)) return
        // A car's landmark: nothing is looked up, Overpass included, for a walk.
        if (!app.vela.core.nav.WalkDials.lightCues(navSession.travelMode)) return
        val words = app.vela.core.i18n.NavStringsRegistry.current()
        if (words.passLights(1).isBlank() && words.atLight("") == null && words.atStop("") == null) return
        scope.launch {
            val lit = runCatching { enrichLights(route, overpass = first) }.getOrNull() ?: return@launch
            // Counts only: which turns, and where, stays off the log.
            runCatching {
                android.util.Log.i("VelaDirections", "light cues: ${lit.maneuvers.count { it.lightsBeforeM.isNotEmpty() }} of ${lit.maneuvers.size} step(s) have a light before them, ${lit.maneuvers.count { it.lightAtTurn }} turn at one; ${lit.maneuvers.count { it.stopsBeforeM.isNotEmpty() }} have a stop sign before them, ${lit.maneuvers.count { it.stopAtTurn }} turn at one")
            }
            if (lit !== route) navSession.applyEnrichedRoute(route, lit)
        }
    }

    private suspend fun enrichLights(route: app.vela.core.model.Route, overpass: Boolean): app.vela.core.model.Route {
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            // The level crossings too: a signal that guards one is no junction's light.
            val all = when (host.roadFeaturesCoverRoute(route.polyline)) {
                MapViewModel.RoadCover.LOADED -> withContext(Dispatchers.Default) {
                    app.vela.data.RoadFeatures.controlsAlong(route.polyline, app.vela.data.RoadFeatures.SIGNALS_ALONG_M)
                }
                MapViewModel.RoadCover.FAILED -> emptyList()
                MapViewModel.RoadCover.NONE -> if (overpass) app.vela.core.data.OverpassTrafficSignals.fetchAlong(http, route.polyline) else emptyList()
            }
            val stops = all.filter { it.kind == app.vela.core.data.TrafficControl.Kind.STOP }
            val signals = all.filter { it.kind == app.vela.core.data.TrafficControl.Kind.SIGNAL }.map { it.loc }
            val crossings = all.filter { it.kind == app.vela.core.data.TrafficControl.Kind.RAIL_CROSSING }.map { it.loc }
            app.vela.core.data.RouteGeometry.enrichWithLights(route, signals, stops, crossings)
        }
    }

    // ---- The way you drove (issue #622): kept in memory for the drive, one point per
    // DRIVE_TRACE_STEP_M; on arrival it is offered for saving when it left the planned route.
    private val driveTrace = ArrayList<LatLng>()
    private var drivePlanned: List<LatLng> = emptyList()

    private fun beginDriveTrace(route: app.vela.core.model.Route) {
        driveTrace.clear()
        drivePlanned = route.polyline
        _state.update { it.copy(drivenRouteOffer = null) }
    }

    fun recordDriveFix(p: LatLng) {
        if (!_state.value.navigating) return
        val last = driveTrace.lastOrNull()
        if (last == null || last.distanceTo(p) >= DRIVE_TRACE_STEP_M) driveTrace += p
    }

    private fun offerDrivenRoute() {
        val trace = driveTrace.toList()
        val planned = drivePlanned
        // The drive is over, so its trace is too. A drive begun where this controller did not see
        // it start never came through beginDriveTrace, and went on adding to this one.
        driveTrace.clear()
        drivePlanned = emptyList()
        if (planned.size < 2) return
        val forced = app.vela.ui.AppTune.local("drivenOfferAlways")?.let { it >= 0.5 } == true
        scope.launch {
            val own = withContext(Dispatchers.Default) { app.vela.core.nav.SavedRoutes.droveOwnWay(trace, planned) }
            if ((own || forced) && trace.size >= 2) _state.update { it.copy(drivenRouteOffer = trace) }
        }
    }

    private fun launchNav(route: app.vela.core.model.Route) {
        val dest = host.destination ?: route.polyline.lastOrNull() ?: return
        host.endLocationTest() // before the drive's trip starts, so it is the drive's own
        host.startLocation() // make sure live fixes are flowing - they drive the nav loop
        // Stops are stored in travel order (swapDirections reverses the list itself) → per-stop arrival
        // cues + reroute-through-remaining.
        val s = _state.value
        val stops = navStopsFor(route, s.directionsWaypoints)
        // Robust host.destination lines for the ARRIVE step: name, else address, else the raw
        // coordinates (offline routing can have any of those missing); the address rides along
        // only when it says something the primary line doesn't.
        val (destName, destAddr) = NavSession.destinationDisplay(s.selected?.name, s.selected?.address, dest)
        // Where the car is now, for a start away from the route (NavSession.START_REPLAN_M): a live,
        // usable fix only, and a course only while moving.
        val from = s.myLocation?.takeIf { !s.myLocationStale && (s.myAccuracyM ?: 0f) <= app.vela.core.location.StartFix.MAX_ACC_M }
        val course = app.vela.core.location.StartFix.course(s.myBearing, s.mySpeed)
        // "Avoid tolls this trip" (issue #909), or a start on the "No tolls" row, rides with this
        // drive's reroutes and rechecks; NavSession.stop clears it.
        app.vela.core.data.RoutingPrefs.tripAvoidTolls = app.vela.core.data.RoutingPrefs.tripAvoidsTolls(s.avoidTolls, s.avoidTollsTrip, route)
        phoneStartPending = true
        navSession.start(
            route, dest, destName, s.selectedEngine?.packageName, stops, s.travelMode,
            destinationAddress = destAddr.orEmpty(), from = from, fromCourseDeg = course,
            addressAt = s.selected?.takeIf { it.location == dest }?.addressAt,
            originAccuracyM = host.routeOriginAccuracyM,
        )
        if (!navSession.state.value.navigating) phoneStartPending = false // nothing started for the observer to take
        navSession.plannedWayName = route.savedName // a saved route: leaving it is said once (NavSession.reroute)
        beginDriveTrace(route)
        NavigationService.start(appContext)
        persistNav(dest, s.selected?.name.orEmpty(), s.travelMode) // so a process-kill mid-drive can resume
        if (_state.value.resumeNavLabel != null) _state.update { it.copy(resumeNavLabel = null) } // starting fresh clears any stale offer
        startTripRecording(route, dest, _state.value.selected?.name)
        // If the phone has no voice engine, say so once instead of going silent - with a pill
        // straight to the voice library. Not when spoken directions are OFF: silence is chosen.
        if (voice.availableEngines().isEmpty() && !voice.muted) {
            host.showStatus(appContext.getString(R.string.mapvm_no_voice_engine), voiceAction = true)
        }
    }

    /** Record this drive's GPS trace for later replay, if the user opted in (the pref is read
     *  directly so it works before Settings has been opened), and point a resume at its file. */
    private fun startTripRecording(route: app.vela.core.model.Route, dest: LatLng, label: String?) {
        var tripId: String? = null
        if (settingsPrefs.getBoolean("trip_recording_on", false)) {
            host.pruneOldTrips()
            tripId = tripStore.startTrip(label ?: appContext.getString(R.string.mapvm_trip_default_name), dest, System.currentTimeMillis())
                ?: tripStore.activeId
            // Save the blue line + maneuvers so a replay drives THIS route: the session's copy of
            // it, which has the arrival's side.
            tripStore.saveRoute(navSession.state.value.route?.takeIf { it.polyline === route.polyline } ?: route, "start")
        }
        // A resumed drive records into this drive's trip, never an older drive's (null removes it).
        navResumePrefs.edit().putString("trip", tripId).apply()
    }

    /** A drive the car screen started ([startedOnCar]): the phone records it, keeps it for a resume
     *  after a process kill, and traces the way it is driven, as for a drive started here. Only while
     *  this controller lives: a drive started with the phone's map never opened has none. */
    private fun adoptCarDrive(ns: NavSession.State) {
        val route = ns.route ?: return
        val dest = route.polyline.lastOrNull() ?: return
        beginDriveTrace(route)
        persistNav(dest, ns.destinationLabel, TravelMode.DRIVE)
        if (_state.value.resumeNavLabel != null) _state.update { it.copy(resumeNavLabel = null) }
        startTripRecording(route, dest, ns.destinationLabel.ifBlank { null })
    }

    fun stopNav() {
        // A replay OR a demo drive owns nav through the replay job - "End" (and the back gesture, which
        // also routes here) must end the REPLAY, not run live-nav teardown: stopReplay cancels replayJob
        // whose finally does the full owned-nav teardown (replayMode off, navSession.stop, route/dot/camera
        // restore, live-GPS resume) and never clears a real drive's persisted resume prefs. Covers demo
        // (demoDriving ⟹ replaying && replayOwnsNav). Was demoDriving-only, so a recorded-trip replay's End
        // ran live teardown and left the replay job running (audit 2026-07-06).
        if (_state.value.replaying && replayOwnsNav) { stopReplay(); return }
        endingNav = true
        try { endNav() } finally { endingNav = false }
    }

    private fun endNav() {
        NavigationService.stop(appContext)
        navSession.stop()
        app.vela.core.data.TrackRide.clear() // a GPX track's ride is over (see clearRoute)
        val recorded = tripStore.finishTrip() // close + persist the recorded trip (drops too-short ones)
        // Offer to name it while the drive is still in mind - a trip auto-named after the
        // host.destination is fine for one drive and useless once there are twenty of the same one.
        // Only when the user asked for the prompt, and only for a trip that actually survived
        // (finishTrip drops ones too short to be worth keeping).
        if (recorded != null && settingsPrefs.getBoolean("trip_name_on_save", false)) _state.update { it.copy(tripToName = recorded) }
        host.clearSpeedLimit() // clear the speed-limit badge for the next drive
        driveTrace.clear(); drivePlanned = emptyList() // an ended drive's trace is not the next drive's
        clearPersistedNav() // this drive is over → don't offer to resume it next launch
        _state.update {
            it.copy(
                showSteps = false, previewStepIndex = null, navCameraDetached = false, inNavOverview = false, speedLimitKmh = null,
                // The drive is over: drop the route + chooser leftovers too. The nav observer
                // deliberately KEEPS activeRoute when navigating flips false (the arrival card
                // still shows the route), so the explicit end is where it clears - Ending a
                // drive used to leave the blue line drawn on the bare map (user 2026-07-14).
                activeRoute = null, routes = emptyList(), directionsOpen = false,
                directionsWaypoints = emptyList(), flockOnRoute = emptyList(), wazeOnRoute = emptyList(),
                // The next drive starts a fresh dictionary: an obf route brings its roads' Latin
                // aliases with it and the nav tiles add the rest as they load (issue #184).
                roadNameLatin = emptyMap(),
            )
        }
        voice.roadNameLatin = emptyMap()
        host.clearRouteLatin()
    }

    /** User panned the map during navigation → detach the follow-camera so they
     *  can look around (a "Re-center" button reattaches it). Ignored mid step-
     *  preview, where the banner swipe already drives the camera. */
    fun onNavPanned() {
        val s = _state.value
        if (s.navigating && s.previewStepIndex == null && !s.navCameraDetached) {
            _state.update { it.copy(navCameraDetached = true) }
        }
        if (s.inNavOverview) _state.update { it.copy(inNavOverview = false) } // a pan leaves the overview
    }

    /** Re-center on the vehicle and resume follow (the in-nav Re-center button). */
    /** Re-attach the follow-camera AND snap the maneuver banner back to the current
     *  step - so recenter undoes both a manual pan and a swipe-ahead step preview. */
    fun recenterNav() = _state.update { it.copy(navCameraDetached = false, previewStepIndex = null, inNavOverview = false) }

    /** The in-nav whole-route overview (Google's fly-over). CAMERA ONLY - guidance, voice and the
     *  moving puck are untouched; marking the camera detached makes the follow step aside and puts
     *  the Re-center button up, which glides straight back into the follow. The view layer does the
     *  actual bounds fit off MapScreen's overview tick. */
    fun navOverview() = _state.update { it.copy(navCameraDetached = true, previewStepIndex = null, inNavOverview = true) }

    /** The in-nav compass button: toggle the follow camera between heading-up and north-up.
     *  "Keep north up" holds it north-up. */
    fun toggleNavNorthUp() {
        if (app.vela.ui.NorthLock.on.value) {
            _state.update { it.copy(navNorthUp = true) }
            return
        }
        _state.update { it.copy(navNorthUp = !it.navNorthUp) }
    }

    fun navStopsForEditor(): List<Place> {
        val known = _state.value.directionsWaypoints
        return navSession.remainingStops().map { st ->
            known.firstOrNull { it.location == st.location }
                ?: Place(id = "stop:${st.location.lat},${st.location.lng}", name = st.label, location = st.location)
        }
    }

    /** The labels of the stops still ahead, for the nav sheet's Stops row. */
    fun navRemainingStopLabels(): List<String> = navSession.remainingStops().map { it.label }

    /** The drive's stop list for [route]: the user's stops, or, for a route the camera pass built
     *  through side-street points (issue #600), its whole waypoint plan with those points as SILENT
     *  stops, so a traffic re-check keeps the detour instead of routing back past the cameras. */
    private fun navStopsFor(route: Route, waypoints: List<app.vela.core.model.Place>): List<NavSession.NavStop> =
        if (route.detourPlan.isEmpty()) waypoints.map { NavSession.NavStop(it.location, it.name) }
        else route.detourPlan.map { p ->
            waypoints.firstOrNull { it.location == p }?.let { NavSession.NavStop(it.location, it.name) }
                ?: NavSession.NavStop(p, "", silent = true)
        }
    fun navRemainingStops(): List<app.vela.core.nav.NavSession.NavStop> = navSession.remainingStops()

    /** In-nav stop insert: hand the pick to the session (it replans the drive through it) and
     *  clear the search chrome so the nav view is what's on screen again. The chooser's waypoint
     *  list gains it too, so ending nav back into the panel shows the real trip. The stop goes
     *  last; the stops editor drags it into place. */
    fun addStopDuringNav(p: Place) {
        val loc = _state.value.myLocation ?: return
        warnClosingForAddedStop(p)
        navSession.addStop(app.vela.core.nav.NavSession.NavStop(p.location, p.name), loc, atEnd = true)
        _state.update {
            it.copy(
                directionsWaypoints = it.directionsWaypoints + p,
                results = emptyList(), query = "", suggestions = emptyList(), localSuggestions = emptyList(),
                selected = null, alongRouteDest = null, resultsCollapsed = false,
            )
        }
    }

    /** Whether the drive's route changed to a NEW line that starts where the demo's car is (a
     *  replan from here), as against the same line handed back with more on it (lights, names). */
    private fun demoReplanned(driven: app.vela.core.model.Route, now: app.vela.core.model.Route, here: LatLng): Boolean {
        val a = driven.polyline; val b = now.polyline
        if (a === b || (a.size == b.size && a.firstOrNull() == b.firstOrNull() && a.lastOrNull() == b.lastOrNull())) return false
        val start = b.firstOrNull() ?: return false
        return start.distanceTo(here) <= DEMO_REPLAN_NEAR_M
    }

    /** A demo drive's clock multiplier: 1, or the debug dial `demoSpeedup` (playback testing). */
    internal fun demoSpeedup(): Float = app.vela.ui.AppTune.local("demoSpeedup")?.toFloat()?.takeIf { it > 1f } ?: 1f

    private var replayMeta: app.vela.replay.TripMeta? = null

    /** Jump to [fraction] of the replayed drive: the replay starts over and runs silently to there. */
    fun seekReplay(fraction: Float) {
        val meta = replayMeta ?: return
        if (!_state.value.replaying || _state.value.demoDriving) return
        replayTrip(meta, fraction.coerceIn(0f, 0.999f))
    }

    fun replayTrip(meta: app.vela.replay.TripMeta, from: Float = 0f) {
        replayMeta = meta
        val fixes = tripStore.load(meta.id)
        if (fixes.size < 2) { host.flashStatus(appContext.getString(R.string.mapvm_no_track_to_replay)); return }
        replayJob?.cancel()
        // A superseded replay's stale finally no-ops (the job guard fails below), so tear
        // down any nav IT auto-started here, before this new replay starts its own.
        if (replayOwnsNav) { navSession.stop(); replayOwnsNav = false; host.destination = null }
        host.pauseLiveLocation() // live GPS (and its stale timer) pause while the trace owns the puck
        // Also kill any pending stale-location timer armed by the last live fix - otherwise it can fire
        // ~seconds into the replay and flip myLocationStale=true, briefly graying the replay puck / hiding
        // its arrow until the next trace fix clears it. The replay collector sets stale=false per fix.
        // The user's real position BEFORE the trace took over - restored on teardown so exiting the replay
        // snaps the dot back off the trace's end point to (approximately) where they are; the resumed live
        // GPS refines it on the next fix.
        val resumeLoc = _state.value.myLocation
        val startAt = (from * fixes.size).toInt().coerceIn(0, fixes.size - 2)
        val totalS = ((fixes.last().t - fixes.first().t) / 1000L).toInt().coerceAtLeast(1)
        _state.update { it.copy(replaying = true, navCameraDetached = false, replayPaused = false, replayTotalS = totalS, replayProgress = from) }
        if (startAt == 0) host.flashStatus(appContext.getString(R.string.mapvm_replaying, meta.label), 3000L)
        // Running up to a later moment: no voice and no buzzes until it gets there. Then the voice
        // takes the mode the speaker button shows, which a tap during the run-up may have changed.
        // Set either way, so a replay that replaces one still running up does not inherit its
        // silence, and only the newest replay gives the voice back ([runUpGen]).
        val gen = ++runUpGen
        if (startAt > 0) { voice.muted = true; navSession.silent = true }
        else { voice.muted = _state.value.voiceMuted; navSession.silent = false }
        val fixIdxSeen = intArrayOf(0)
        val job = scope.launch {
            try {
                // Drive turn-by-turn during the replay without manually starting nav first.
                // Prefer the route SAVED with the trip (the exact blue line the user drove) so the
                // cards/voice replay identically and any divergence is real, not a re-route
                // artifact; fall back to a fresh route for older trips that predate route-saving.
                // Best-effort (the replay still plays if both fail), skipped if nav's already active.
                // Segment-aware: the trip records every route the drive actually used (start +
                // each reroute/faster-route swap as its own RP/RD/M block). The replay starts on
                // the FIRST route and swaps at the recorded fix positions - HERMETICALLY: no live
                // fetches (replayMode suppresses reroute + the faster-route recheck; a live fetch
                // used to swap the route mid-replay and match the trace against a route the
                // driver never drove - arrow on another street, faster-route sheet over a replay).
                val parsed = tripStore.rawCsv(meta.id)?.let { app.vela.core.replay.TripLog.parse(it) }
                val segments = parsed?.segments.orEmpty()
                // WHAT THE ENGINE WAS HANDED (TripLog `N` lines): a file that has them feeds the
                // engine exactly those, the positions, speeds, accuracies and headings the drive's
                // engine got, the fixes its position filter refused and its dead-reckoned points between fixes, so the
                // replay goes off route and speaks where the drive did. The fixes still move the
                // dot. An older file derives the inputs from the fixes as the drive would have.
                val inputs = parsed?.inputs.orEmpty()
                val points = parsed?.points
                val exact = inputs.isNotEmpty() && points?.size == fixes.size
                // The drive's units, from its routing note (the current setting for an older file).
                val imperial = parsed?.let { app.vela.core.replay.TripLog.recordedImperial(it.events) } ?: app.vela.ui.Units.imperial.value
                // RE-DRIVE (debug dial `replayLive`): the same inputs through today's code with live
                // rerouting, at the drive's own pace, and none of the recorded swaps: how a change to
                // rerouting is tried on the wrong turn that showed the problem.
                val live = (app.vela.ui.AppTune.local("replayLive") ?: 0.0) > 0.0
                if (!navSession.state.value.navigating) {
                    val saved = segments.firstOrNull()?.route
                    val route = saved ?: meta.dest?.let { d ->
                        val from = LatLng(fixes.first().lat, fixes.first().lng)
                        runCatching { dataSource.directions(from, d, TravelMode.DRIVE) }.getOrNull()?.firstOrNull()
                    }
                    val dest = meta.dest ?: route?.polyline?.lastOrNull()
                    if (route != null && dest != null) {
                        host.destination = dest
                        // Replay must speak through the SAME engine as live nav - the user's selected
                        // voice (e.g. the Vela neural voice), not null → which fell back to the system
                        // TTS while still applying the voice-speed pref (the "GrapheneOS voice at 0.8×"
                        // bug). Wire the neural synth too, in case the pick changed since launch.
                        val engine = _state.value.selectedEngine?.packageName
                        host.neuralSynthFor(engine)?.let { voice.neural = it }
                        navSession.replayMode = !live
                        if (live) android.util.Log.i("VelaTrip", "replay: re-drive, rerouting live")
                        navSession.start(route, dest, meta.label, engine)
                        replayOwnsNav = true
                    }
                }
                // reason -> chime: only wrong-turn reroutes chime in replay; faster/heal/
                // stop-added swaps were quiet live. Old reason-less recordings chime for all.
                val swapAt = segments.withIndex().drop(1).associateBy({ it.value.fromPoint }, { it.index })
                var curSeg = 0
                // Play back the drive's own route swaps: at the fix where each block was written,
                // or in an exact file at the first input that ran on it, whichever comes first.
                fun swapTo(seg: Int, at: Int) {
                    if (live || seg <= curSeg || !replayOwnsNav) return
                    val chime = (curSeg + 1..seg).any { (segments.getOrNull(it)?.reason ?: "reroute") == "reroute" } && at >= startAt
                    segments.getOrNull(seg)?.let { navSession.replaySetRoute(it.route, chime = chime, startReplan = it.reason == "start-replan") }
                    curSeg = seg
                }
                // The paced stream: every fix, and in an exact file each dead-reckoned input at its
                // moment between them. An item is a fix index, or -(input index + 1).
                val items = ArrayList<Int>(fixes.size)
                val pts = ArrayList<app.vela.core.location.ReplayFix>(fixes.size)
                val byFix = HashMap<Int, MutableList<Int>>()
                val reckonedAfter = HashMap<Int, MutableList<Int>>()
                if (exact) inputs.forEachIndexed { k, inp ->
                    (if (inp.kind == 'd') reckonedAfter else byFix).getOrPut(inp.afterFix.coerceAtLeast(0)) { ArrayList() }.add(k)
                }
                fixes.forEachIndexed { i, f ->
                    items += i
                    pts += app.vela.core.location.ReplayFix(f.lat, f.lng, f.t, f.bearing, f.speed)
                    reckonedAfter[i]?.forEach { k ->
                        val inp = inputs[k]
                        val nextT = fixes.getOrNull(i + 1)?.t ?: Long.MAX_VALUE
                        items += -(k + 1)
                        pts += app.vela.core.location.ReplayFix(inp.lat, inp.lng, (f.t + inp.msSinceFix).coerceIn(f.t, nextT - 1), 0f, (inp.speed ?: 0.0).toFloat())
                    }
                }
                val streamStart = items.indexOf(startAt).coerceAtLeast(0)
                var item = 0
                var lastReplayT = 0L
                var fixIdx = 0
                val posOutlierStreak = intArrayOf(0)
                val fixFilter = app.vela.core.location.PositionFilter() // steers as live does
                val t0 = fixes.first().t
                // A re-drive runs at the drive's pace: a reroute takes the time it takes, and at
                // three times the speed the car would be three times as far down the road by then.
                locationProvider.replay(pts, { if (_state.value.replayPaused) 0f else if (live) 1f else _state.value.replaySpeed }, streamStart).collect { loc ->
                    val it0 = items[item++]
                    if (it0 < 0) {
                        // A point the drive's engine was handed between fixes (dead-reckoned).
                        val inp = inputs[-it0 - 1]
                        swapTo(inp.segment, fixIdx)
                        _state.update { it.copy(myLocation = inp.latLng, mySpeed = inp.speed?.toFloat(), mySpeedRaw = null, center = inp.latLng, myLocationStale = false) }
                        navSession.onLocation(inp.latLng, imperial, inp.speed, inp.accuracyM, inp.bearing, fromFix = false)
                        return@collect
                    }
                    val fi = fixIdx
                    swapAt[fi]?.let { swapTo(it, fi) }
                    fixIdx += 1
                    fixIdxSeen[0] = fixIdx
                    if (fixIdx == startAt + 1 && startAt > 0) { voice.stop(); voice.muted = _state.value.voiceMuted; navSession.silent = false }
                    if (fixIdx >= startAt) ((loc.time - t0) / 1000f / totalS).coerceIn(0f, 1f).let { p ->
                        if (kotlin.math.abs(p - _state.value.replayProgress) >= 0.004f) _state.update { it.copy(replayProgress = p) }
                    }
                    val rawHere = LatLng(loc.latitude, loc.longitude)
                    val prev = _state.value.myLocation
                    val dt = if (lastReplayT > 0L) (loc.time - lastReplayT) / 1000.0 else -1.0
                    lastReplayT = loc.time
                    // Same outlier-reject + standstill-hold as live, so a recorded NETWORK leap
                    // doesn't jump the dot / distance / mph on replay either.
                    val here = host.sanePosition(rawHere, prev, _state.value.mySpeed, dt, posOutlierStreak)
                    val bearing = if (loc.hasBearing() && loc.speed > 0.5f) loc.bearing else _state.value.myBearing
                    // Same symmetric plausibility gate as live GPS - recorded traces carry the raw
                    // glitches (35→157 hops AND one-fix dropouts to 0), and the old one-sided
                    // filter here had no escape at all: one recorded down-glitch latched the
                    // whole rest of the replay at 0 (dead Kalman, camera pinned zoomed-in).
                    val measured = if (loc.hasSpeed()) host.gateMeasuredSpeed(loc.speed, dt.coerceAtLeast(0.0)) else null
                    val speed = measured ?: _state.value.mySpeed
                    _state.update {
                        it.copy(
                            myLocation = here, myBearing = bearing, mySpeed = speed,
                            // Replay fixes carry the recorded doppler - feed the puck Kalman the
                            // same way live does, or the replay puck never seeds (no gliding,
                            // no speed-scaled zoom/gates: replays looked worse than real drives).
                            mySpeedRaw = measured,
                            center = here, myLocationStale = false,
                        )
                    }
                    if (exact) {
                        byFix[fi]?.forEach { k ->
                            val inp = inputs[k]
                            swapTo(inp.segment, fi)
                            navSession.onLocation(inp.latLng, imperial, inp.speed, inp.accuracyM, inp.bearing, fromFix = inp.fromFix)
                        }
                    } else {
                        // As the drive would have: GPS only and 50 m or better steers, with the
                        // fix's accuracy and a heading only while moving (a recorded 0 is none).
                        val pm = points?.getOrNull(fi)
                        val acc = pm?.accuracyM?.toDouble()
                        if ((pm?.provider == null || pm.provider == android.location.LocationManager.GPS_PROVIDER) && (acc == null || acc <= 50.0)) {
                            val sp = loc.speed
                            val wide = (acc ?: 0.0) > app.vela.core.location.Stillness.ACC_TRUST_M
                            val course = loc.bearing.takeIf { b -> b != 0f && sp > 0.5f && (!wide || sp >= app.vela.core.location.Stillness.SLOW_MPS) }
                            // Steered by the position filter, as live: the low-pass is the dot's.
                            val fused = fixFilter.update(
                                rawHere, loc.time / 1000.0, acc, sp.toDouble(), pm?.speedAccuracy?.toDouble(),
                                if (sp > 0.5f) loc.bearing.toDouble() else null, pm?.bearingAccuracy?.toDouble(), still = pm?.still == true,
                            )
                            navSession.onLocation(fused.position, imperial, speed?.toDouble(), accuracyM = acc, bearingDeg = course?.toDouble(), fromFix = fused.accepted)
                        }
                    }
                    host.updateSpeedLimit(here) // posted-limit badge during replay too (local graph read)
                }
            } finally {
                // Stopped mid run-up, and no newer replay has taken the voice over.
                if (gen == runUpGen && startAt > 0 && fixIdxSeen[0] <= startAt) { voice.muted = _state.value.voiceMuted; navSession.silent = false }
                // Only the current replay tears down: a superseded one was already stopped
                // above, so this stale finally (job guard false) no-ops.
                if (replayJob === coroutineContext[Job]) {
                    replayJob = null
                    navSession.replayMode = false
                    val ownedNav = replayOwnsNav
                    if (replayOwnsNav) { navSession.stop(); replayOwnsNav = false; host.destination = null }
                    host.clearSpeedLimit() // mirror stopNav - don't leak the replay's last limit into the next drive
                    _state.update {
                        if (ownedNav) {
                            // The replay owned the route + drove the dot. Tear BOTH down: drop the replayed
                            // blue line (the navSession→state observer keeps activeRoute once nav stops, so it
                            // must be nulled here or the line stayed drawn), clear the step preview, and snap
                            // the dot/camera back to the user's real pre-replay location off the trace's end.
                            it.copy(
                                replaying = false, speedLimitKmh = null,
                                routes = emptyList(), activeRoute = null, directionsOpen = false,
                                showSteps = false, previewStepIndex = null,
                                myLocation = resumeLoc ?: it.myLocation,
                                center = resumeLoc ?: it.center,
                                // Same stale-speed hole the demo teardown had: the trace's last
                                // speed outlives the replay when no fresh fix follows to zero it.
                                mySpeed = null, mySpeedRaw = null,
                            )
                        } else {
                            // Replay rode an already-active nav session - leave its route/location alone.
                            it.copy(replaying = false, speedLimitKmh = null)
                        }
                    }
                    host.startLocation() // resume live GPS
                }
            }
        }
        replayJob = job
    }

    /** Stop a running replay; its finally clears the flag and resumes live GPS. */
    fun stopReplay() {
        if (!_state.value.replaying) return
        replayJob?.cancel()
    }

    fun finishNav() {
        stopNav()
        host.clearSelection()
    }

    // --- nav resume across process death -----------------------------------------------------------
    /** Persist the active drive's DESTINATION so the next launch can offer to resume if the process was
     *  reaped mid-drive. Called on start + kept fresh through a resumed session. */
    private fun persistNav(dest: LatLng, label: String, mode: TravelMode) {
        val ahead = navSession.stopsAhead()
        persistedStops = ahead
        // The place the destination stands for (DestinationPlaces), so the resumed route ends at
        // its entrance too, and a saved route's name, said once when the drive leaves it.
        val place = app.vela.core.data.DestinationPlaces.at(dest)
        navResumePrefs.edit()
            .putFloat("lat", dest.lat.toFloat()).putFloat("lng", dest.lng.toFloat())
            .putString("label", label).putString("mode", mode.name)
            .putBoolean("trip_avoid_tolls", app.vela.core.data.RoutingPrefs.tripAvoidTolls)
            .putString("stops", app.vela.core.nav.ResumeStops.encode(ahead))
            .putString("place_text", place?.text).putString("place_fid", place?.featureId)
            .putString("way_name", navSession.plannedWayName)
            .putLong("at", System.currentTimeMillis())
            .apply()
    }

    /** A resumed drive records into the trip the killed process left, or into a new one when
     *  there is none (recording was off then, or the file is gone). Before [NavSession.start],
     *  so the drive's opening notes land in it. */
    private fun resumeTrip(route: app.vela.core.model.Route, dest: LatLng, label: String) {
        if (!settingsPrefs.getBoolean("trip_recording_on", false)) return
        val prior = navResumePrefs.getString("trip", null)
        if (prior != null && tripStore.resumeTrip(prior)) {
            tripStore.note("K", "resumed: the app was restarted mid-drive")
        } else {
            host.pruneOldTrips()
            val id = tripStore.startTrip(label.ifBlank { appContext.getString(R.string.mapvm_trip_default_name) }, dest, System.currentTimeMillis())
                ?: tripStore.activeId
            navResumePrefs.edit().putString("trip", id).apply()
        }
        tripStore.saveRoute(route, "resume")
    }

    /** Nav ended (stopped/arrived/dismissed) → forget the resume target so it isn't offered next launch. */
    private fun clearPersistedNav() {
        resumeDest = null
        lastNavHeartbeatMs = 0L // next drive's heartbeat starts fresh
        persistedStops = null
        navResumePrefs.edit().clear().apply()
        if (_state.value.resumeNavLabel != null) _state.update { it.copy(resumeNavLabel = null) }
    }

    /** On launch: a nav session persisted recently (process reaped mid-drive) → stash it + raise the
     *  "Resume navigation?" prompt. Stale (older than [MapViewModel.RESUME_MAX_AGE_MS], i.e. that drive is long over) →
     *  clear it silently. Called from init. */
    fun maybeOfferResume() {
        val at = navResumePrefs.getLong("at", 0L)
        if (at == 0L) return
        if (System.currentTimeMillis() - at > MapViewModel.RESUME_MAX_AGE_MS) { clearPersistedNav(); return }
        val lat = navResumePrefs.getFloat("lat", Float.NaN); val lng = navResumePrefs.getFloat("lng", Float.NaN)
        if (lat.isNaN() || lng.isNaN()) { clearPersistedNav(); return }
        resumeDest = LatLng(lat.toDouble(), lng.toDouble())
        resumeMode = runCatching { TravelMode.valueOf(navResumePrefs.getString("mode", null) ?: "DRIVE") }
            .getOrDefault(TravelMode.DRIVE)
        _state.update { it.copy(resumeNavLabel = navResumePrefs.getString("label", "") ?: "") }
    }

    /** User tapped "Resume": re-route from the CURRENT fix to the saved host.destination + start nav afresh
     *  (a fresh route handles however far you drove while the app was gone, and any traffic since). */
    fun resumeNav() {
        val dest = resumeDest ?: return
        val label = _state.value.resumeNavLabel.orEmpty()
        val mode = resumeMode
        if (_state.value.myLocation == null) { host.showStatus(appContext.getString(R.string.mapvm_resume_waiting_gps)); return }
        _state.update { it.copy(resumeNavLabel = null) }
        val atTap = _state.value
        scope.launch {
            // Route from a FRESH fix, not the launch seed. A cold start shows the LAST KNOWN
            // position first (where the process died, minutes and miles ago), and routing from it
            // drew the blue line from there over the road already driven since (user 2026-09-19,
            // "resuming redraws the blue line over the entirety of the route"). Wait for the first
            // fix that arrives after the tap, briefly; past the wait the seed is what there is.
            host.startLocation()
            val seedFix = _state.value.myFixRaw
            val fresh = kotlinx.coroutines.withTimeoutOrNull(RESUME_FRESH_FIX_WAIT_MS) {
                _state.first { it.myFixRaw != null && it.myFixRaw != seedFix }
            }
            val origin = fresh?.myLocation ?: _state.value.myLocation
            val originState = if (fresh?.myLocation != null) fresh else _state.value
            if (origin == null) { host.showStatus(appContext.getString(R.string.mapvm_resume_waiting_gps)); return@launch }
            // How good that fix was: a route planned from a poor one waits for a good fix (PoorStart).
            val originAcc = when {
                app.vela.ui.SimLocation.point.value != null -> null
                originState.myLocationStale -> Double.POSITIVE_INFINITY
                else -> host.liveOriginAccuracyM(originState)
            }
            // The killed drive's avoids: the saved toggles and "Avoid tolls this trip" (issue #909).
            val prefs = app.vela.core.data.RoutingPrefs
            prefs.tripAvoidTolls = navResumePrefs.getBoolean("trip_avoid_tolls", false)
            // The killed drive's stops still ahead, the silent points of its saved route or camera
            // detour included, and the place its destination stands for.
            val stops = app.vela.core.nav.ResumeStops.decode(navResumePrefs.getString("stops", null))
            val placeFid = navResumePrefs.getString("place_fid", null)
            val placeText = navResumePrefs.getString("place_text", null)
            if (placeFid != null && placeText != null) app.vela.core.data.DestinationPlaces.remember(dest, placeText, placeFid)
            val wayName = navResumePrefs.getString("way_name", null)
            val routes = runCatching {
                dataSource.directions(origin, dest, mode, stops.map { it.location }, prefs.avoidTollsNow, prefs.avoidHighways, prefs.avoidFerries)
            }.getOrDefault(emptyList())
            var route = routes.firstOrNull()
            if (route?.provisional == true) route = host.nameIfNeeded(route)
            if (route == null) { host.showStatus(appContext.getString(R.string.mapvm_resume_failed)); clearPersistedNav(); return@launch }
            // The wait for a fix and the route take seconds. A driver who has gone on to plan
            // something else in them (a search, a place, directions, another drive) has moved on:
            // the resumed drive started under that and left the route sheet over it.
            if (ResumeYield.movedOn(atTap, _state.value)) { clearPersistedNav(); return@launch }
            host.destination = dest
            _state.update { it.copy(activeRoute = route, routes = routes) }
            // No address survives a process kill (only the label was persisted); destinationDisplay
            // still guarantees SOMETHING shows on the arrive step (label, else the coordinates).
            val (resumedName, _) = NavSession.destinationDisplay(label, null, dest)
            resumeTrip(route, dest, label)
            phoneStartPending = true
            navSession.start(route, dest, resumedName, _state.value.selectedEngine?.packageName, stops, mode, originAccuracyM = originAcc)
            if (!navSession.state.value.navigating) phoneStartPending = false
            navSession.plannedWayName = wayName
            NavigationService.start(appContext)
            persistNav(dest, label, mode) // keep it persisted through the resumed drive
        }
    }

    /** User dismissed the resume prompt - forget it. */
    fun dismissResume() = clearPersistedNav()

    fun acceptFasterRoute(byTimer: Boolean = false) =
        navSession.acceptFasterRoute(if (byTimer) app.vela.core.nav.NavSession.FasterBy.COUNTDOWN else app.vela.core.nav.NavSession.FasterBy.TAP)

    fun dismissFasterRoute(byTimer: Boolean = false) =
        navSession.dismissFasterRoute(if (byTimer) app.vela.core.nav.NavSession.FasterBy.COUNTDOWN else app.vela.core.nav.NavSession.FasterBy.TAP)

    private suspend fun tunnelDeadReckonLoop() {
        while (true) {
            // Sleep until a drive is on: this loop used to wake every second for the whole life of
            // the view model, backgrounded or not (audit 2026-09-29).
            if (!_state.value.navigating) {
                drProgressM = Double.NaN
                _state.first { it.navigating }
            }
            delay(1_000)
            val s = _state.value
            val route = s.activeRoute
            val now = android.os.SystemClock.elapsedRealtime()
            val sinceFix = now - lastNavFedMs
            if (!tunnelReckonEligible(s, lastNavFedMs, now) || route == null) {
                drProgressM = Double.NaN
                continue
            }
            if (drProgressM.isNaN()) {
                // The feed just went quiet: seed from the engine's along-route progress + the
                // last shown speed. A standstill at signal loss never starts reckoning.
                drSpeed = (s.mySpeed ?: 0f).toDouble()
                if (drSpeed < MapViewModel.DR_MIN_SPEED) continue
                drProgressM = s.nav.traveledM
                // Never through the next turn blindly (issue #745): a feed that stalls at a
                // junction used to carry the puck down the turn the driver may not take. The
                // reckoning holds short of the maneuver until a fix says where the car went, and
                // short of where the engine takes a point as at the turn: from there it said the
                // turn and moved to the next step for a car it could not see.
                drCapM = MapViewModel.drCapM(s.nav.traveledM, s.nav.distanceToNextManeuver, drSpeed, app.vela.ui.AppTune.on("tunnelHoldScaled", true))
                drTotalM = 0.0
                drLastMs = now
                continue
            }
            val dt = ((now - drLastMs) / 1000.0).coerceIn(0.5, 3.0)
            drLastMs = now
            drSpeed *= kotlin.math.exp(-dt / MapViewModel.DR_DECAY_S)
            if (drSpeed < MapViewModel.DR_MIN_SPEED || drTotalM > MapViewModel.DR_MAX_M) continue // hold position, stay honest
            if (drProgressM >= drCapM) continue // at the turn: hold
            val step = minOf(drSpeed * dt, (drCapM - drProgressM).coerceAtLeast(0.0))
            drProgressM += step
            drTotalM += step
            val pt = pointAlongPolyline(route.polyline, drProgressM) ?: continue
            _state.update {
                it.copy(
                    myLocation = pt, mySpeed = drSpeed.toFloat(), mySpeedRaw = null,
                    center = pt, myLocationStale = false,
                    navStarved = it.navStarved || sinceFix > MapViewModel.NAV_STARVED_MS,
                )
            }
            host.restartStaleTimer() // keep the dot/arrow blue while the estimate runs
            syncTripRoute()
            tripStore.recordInput('d', pt, drSpeed, null, null) // the drive's record (TripLog `N`)
            navSession.onLocation(pt, app.vela.ui.Units.imperial.value, drSpeed, fromFix = false)
        }
    }

    /** The point [m] meters along [poly] (clamped to the ends). Linear walk - called at 1 Hz. */
    private fun pointAlongPolyline(poly: List<LatLng>, m: Double): LatLng? {
        if (poly.size < 2) return null
        if (m <= 0.0) return poly.first()
        var acc = 0.0
        for (i in 1 until poly.size) {
            val seg = poly[i - 1].distanceTo(poly[i])
            if (seg <= 0.0) continue
            if (acc + seg >= m) {
                val f = ((m - acc) / seg).coerceIn(0.0, 1.0)
                return LatLng(
                    poly[i - 1].lat + (poly[i].lat - poly[i - 1].lat) * f,
                    poly[i - 1].lng + (poly[i].lng - poly[i - 1].lng) * f,
                )
            }
            acc += seg
        }
        return poly.last()
    }

    private var navControlsJob: Job? = null
    private var navControlsKey: String? = null // set only after a corridor fetch SUCCEEDED

    /**
     * Issue #248: fetch the traffic lights + stop signs along the ROUTE CORRIDOR once per driven route
     * (nav start + every reroute/faster-route swap) and serve [MapUiState.trafficControls] from that set
     * for the whole drive - the viewport-box path refetched every time the moving camera neared its
     * cached box edge, and the churn (against mirrors that are sometimes down) made the icons appear
     * rarely and vanish quickly during nav. Same cluster-per-intersection pass as the box path.
     */
    // Marks projected onto the CURRENT route, cached by that route's identity so a progress tick
    // never re-walks the polyline. Null route key = nothing cached.
    private var routeBarKey: String? = null
    private var routeBarMarks: List<Pair<app.vela.core.nav.RouteBar.Mark, Double>> = emptyList()
    private var routeBarTotalM: Double? = null // the polyline's own length, the axis the marks are measured on

    /** Recompute the route bar for this nav tick (see the call site for why the work is split). */
    private fun updateRouteBar(ns: app.vela.core.nav.NavSession.State) {
        val route = ns.route
        if (!ns.navigating || route == null || route.polyline.size < 2) {
            if (_state.value.routeBar != null || routeBarKey != null) {
                routeBarKey = null
                routeBarMarks = emptyList()
                _state.update { it.copy(routeBar = null) }
            }
            return
        }
        // Keyed on the route's endpoints + length and on the IDENTITY of the mark lists (a
        // replaced set with the same count used to keep stale marks; review 2026-09-12).
        val key = "${route.polyline.first()}|${route.polyline.last()}|${route.distanceMeters.toInt()}|" +
            "${System.identityHashCode(_state.value.trafficControls)}|${System.identityHashCode(_state.value.flockCameras)}|" +
            "${System.identityHashCode(_state.value.speedCameras)}|${System.identityHashCode(_state.value.wazePolice)}"
        if (key != routeBarKey) {
            routeBarKey = key
            val poly = route.polyline
            val cum = app.vela.core.nav.RouteBar.cumulative(poly)
            val controls = _state.value.trafficControls
            val cams = _state.value.flockCameras
            val speedCams = _state.value.speedCameras
            val policeAlerts = _state.value.wazePolice
            scope.launch(Dispatchers.Default) {
                val marks = buildList {
                    for (c in controls) {
                        val m = app.vela.core.nav.RouteBar.alongMeters(poly, cum, c.loc) ?: continue
                        add(
                            when (c.kind) {
                                app.vela.core.data.TrafficControl.Kind.SIGNAL -> app.vela.core.nav.RouteBar.Mark.SIGNAL
                                app.vela.core.data.TrafficControl.Kind.STOP -> app.vela.core.nav.RouteBar.Mark.STOP
                                app.vela.core.data.TrafficControl.Kind.RAIL_CROSSING -> app.vela.core.nav.RouteBar.Mark.RAIL_CROSSING
                                app.vela.core.data.TrafficControl.Kind.SPEED_HUMP -> app.vela.core.nav.RouteBar.Mark.SPEED_HUMP
                            } to m,
                        )
                    }
                    // Fixed speed cameras get a badge too (they were only ever on the map, never
                    // on the bar). No direction in the data, so distance to the route is the test.
                    for (c in speedCams) {
                        val m = app.vela.core.nav.RouteBar.alongMeters(poly, cum, c.loc) ?: continue
                        add(app.vela.core.nav.RouteBar.Mark.CAMERA to m)
                    }
                    for (c in cams) {
                        // Direction-aware like the route counts: a camera aimed across the road
                        // does not read this route's plates, so it is not a mark on it.
                        val facing = app.vela.core.nav.CameraFacing.parse(c.direction)
                        if (!app.vela.core.nav.CameraFacing.onRoute(poly, c.loc, facing, 40.0)) continue
                        val m = app.vela.core.nav.RouteBar.alongMeters(poly, cum, c.loc) ?: continue
                        add(app.vela.core.nav.RouteBar.Mark.CAMERA to m)
                    }
                    for (p in policeAlerts) {
                        val m = app.vela.core.nav.RouteBar.alongMeters(poly, cum, p.loc, 60.0) ?: continue
                        val mark = if (p.isCamera()) {
                            app.vela.core.nav.RouteBar.Mark.CAMERA
                        } else {
                            when (p.category()) {
                                app.vela.core.data.WazeAlertCategory.ACCIDENT -> app.vela.core.nav.RouteBar.Mark.ACCIDENT
                                app.vela.core.data.WazeAlertCategory.HAZARD -> app.vela.core.nav.RouteBar.Mark.HAZARD
                                app.vela.core.data.WazeAlertCategory.ROAD_CLOSED -> app.vela.core.nav.RouteBar.Mark.CLOSURE
                                app.vela.core.data.WazeAlertCategory.JAM -> app.vela.core.nav.RouteBar.Mark.JAM
                                app.vela.core.data.WazeAlertCategory.POLICE,
                                app.vela.core.data.WazeAlertCategory.OTHER -> app.vela.core.nav.RouteBar.Mark.POLICE
                            }
                        }
                        add(mark to m)
                    }
                }
                withContext(Dispatchers.Main) {
                    // Guard against a route swap landing while this was computing.
                    if (routeBarKey == key) {
                        routeBarMarks = marks
                        routeBarTotalM = cum.last()
                        _state.update { it.copy(routeBar = app.vela.core.nav.RouteBar.build(route, ns.nav.traveledM, marks, totalM = routeBarTotalM, limitDrops = barLimitDrops(route))) }
                    }
                }
            }
            return
        }
        _state.update { it.copy(routeBar = app.vela.core.nav.RouteBar.build(route, ns.nav.traveledM, routeBarMarks, totalM = routeBarTotalM, limitDrops = barLimitDrops(route))) }
    }

    /** The limit drops for the bar: already in meters along the route, so they need no projection
     *  and are read every tick. Only while they belong to [route]'s line. */
    private fun barLimitDrops(route: Route): List<app.vela.core.nav.LimitDrops.Drop> =
        if (route.polyline === limitPoly) limitDrops else emptyList()

    /** Hide the route bar while its window holds nothing (pref `route_bar_hide_empty`). */
    fun setRouteBarHideEmpty(on: Boolean) {
        app.vela.ui.RouteBarPref.setHideEmpty(appContext, on)
        _state.update { it.copy(routeBarHideEmpty = on) }
    }

    /** Show or hide the route bar (pref `route_bar`). */
    fun setRouteBar(on: Boolean) {
        app.vela.ui.RouteBarPref.set(appContext, on)
        _state.update { it.copy(routeBarEnabled = on, routeBar = if (on) it.routeBar else null) }
    }

    // Speed cameras projected onto the CURRENT route, in ascending along-route meters, plus the
    // indices already announced. Keyed like the controls corridor fetch so a same-course heal does
    // not refetch or re-arm warnings the driver already heard.
    private var routeCamKey: String? = null
    private var routeCamMeters: List<Double> = emptyList()
    private var spokenCams: Set<Int> = emptySet()
    private var routeCamJob: kotlinx.coroutines.Job? = null

    /** One corridor fetch of speed cameras per driven route, projected onto it for the spoken
     *  approach warning (issue #229). No-op unless the layer AND the spoken warning are on. */
    // Flipping "Warn me out loud" on MID-DRIVE fetches the current route's cameras right away;
    // before, the fetch only ran on a route change, so the toggle did nothing until the next
    // reroute (review 2026-09-12). Flipping it off clears the list through the same function.

    private fun routeCorridorKey(poly: List<LatLng>, distanceMeters: Double): String {
        val f = poly.first(); val l = poly.last()
        return String.format(
            java.util.Locale.US, "%.4f,%.4f|%.4f,%.4f|%d",
            f.lat, f.lng, l.lat, l.lng, (distanceMeters / 500).toInt(),
        )
    }

    private fun refreshRouteSpeedCams(route: app.vela.core.model.Route) {
        if (!app.vela.ui.SpeedCams.on.value || !app.vela.ui.SpeedCamWarn.on.value) {
            routeCamKey = null; routeCamMeters = emptyList(); spokenCams = emptySet()
            routeCamJob?.cancel(); routeCamJob = null
            app.vela.car.CarBridge.speedCameras.value = null to emptyList()
            return
        }
        val poly = route.polyline
        if (poly.size < 2) return
        val key = routeCorridorKey(poly, route.distanceMeters)
        if (key == routeCamKey) {
            app.vela.car.CarBridge.rebindRoutePolyline(app.vela.car.CarBridge.speedCameras, poly)
            return
        }
        routeCamKey = key
        spokenCams = emptySet() // a genuinely new route: nothing has been announced on it yet
        // And nothing is KNOWN on it yet: a reroute resets traveledM to 0 on the new route, so
        // the old route's distances compared against it would announce a camera you left
        // kilometers behind, every tick until the fetch lands (or forever if it fails).
        routeCamMeters = emptyList()
        app.vela.car.CarBridge.speedCameras.value = null to emptyList()
        routeCamJob?.cancel()
        routeCamJob = scope.launch {
            val cams = when (host.roadFeaturesCoverRoute(poly)) {
                MapViewModel.RoadCover.LOADED -> withContext(Dispatchers.Default) { app.vela.data.RoadFeatures.camerasAlong(poly, 150.0) }
                MapViewModel.RoadCover.FAILED -> null
                MapViewModel.RoadCover.NONE -> runCatching {
                    withContext(Dispatchers.IO) {
                        app.vela.core.data.OverpassSpeedCameras.fetchAlongCorridor(http, poly)
                    }
                }.getOrNull()
            } ?: run {
                // Leave the key set: a failed fetch means no warnings this route rather than a
                // retry storm mid-drive. The map layer still draws from the viewport path.
                android.util.Log.i("VelaSpeedCam", "route corridor camera fetch FAILED (all endpoints)")
                return@launch
            }
            val meters = withContext(Dispatchers.Default) {
                val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
                cams.mapNotNull { app.vela.core.nav.RouteProjection.alongMeters(poly, cum, it.loc) }.sorted()
            }
            val activeRoute = navSession.state.value.route
            if (routeCamKey == key && activeRoute != null && routeCorridorKey(activeRoute.polyline, activeRoute.distanceMeters) == key) {
                // One warning per spot: a pair of cameras covering both directions of one road
                // is 30 m apart along the line and warned twice, a second apart.
                routeCamMeters = app.vela.core.nav.CameraAlerts.group(meters).map { it.atM }
                app.vela.car.CarBridge.speedCameras.value = activeRoute.polyline to cams.map { it.loc }
                diag.record("speedcam", "${meters.size} camera(s) on route", "corridor")
                android.util.Log.i("VelaSpeedCam", "${meters.size} camera(s) on route in ${routeCamMeters.size} spot(s)")
            }
        }
    }

    private var routePoliceKey: String? = null
    private var routePoliceMeters: List<Double> = emptyList()
    private var spokenPolice: Set<Int> = emptySet()
    private var routePoliceJob: kotlinx.coroutines.Job? = null
    private var routeWazeAlertsList: List<app.vela.core.data.WazePoliceAlert> = emptyList()
    private var routePoliceLastFetchMs: Long = 0L
    private val ROUTE_POLICE_REFRESH_MS = 60_000L
    private val checkedPoliceAlertIds = HashSet<String>()
    private var lastLivePoliceEvadeMs = 0L
    private var livePoliceEvadeJob: kotlinx.coroutines.Job? = null

    /** Reset mid-drive police bypass cooldown/memory so the next/current route checks for bypasses. */
    fun resetPoliceEvade() {
        checkedPoliceAlertIds.clear()
        lastLivePoliceEvadeMs = 0L
        livePoliceEvadeJob?.cancel()
        routePoliceKey = null
        routePoliceJob?.cancel()
    }

    /** Corridor fetch of Waze reports per driven route, refreshed every minute to pick up new/expired alerts. */
    private fun refreshRouteWazePolice(route: app.vela.core.model.Route) {
        if (!app.vela.ui.WazeAlertsPrefs.masterOn.value) {
            routePoliceKey = null; routePoliceMeters = emptyList(); spokenPolice = emptySet(); routeWazeAlertsList = emptyList()
            return
        }
        val poly = route.polyline
        if (poly.size < 2) return
        val f = poly.first(); val m = poly[poly.size / 2]; val l = poly.last()
        val key = String.format(
            java.util.Locale.US, "%.4f,%.4f|%.4f,%.4f|%.4f,%.4f|%d",
            f.lat, f.lng, m.lat, m.lng, l.lat, l.lng, (route.distanceMeters / 500).toInt(),
        )
        if (key == routePoliceKey) return
        routePoliceKey = key
        spokenPolice = emptySet()
        routePoliceMeters = emptyList()
        routeWazeAlertsList = emptyList()
        routePoliceLastFetchMs = 0L
        routePoliceJob?.cancel()
        routePoliceJob = scope.launch {
            while (routePoliceKey == key) {
                val nowMs = System.currentTimeMillis()
                if (nowMs - routePoliceLastFetchMs >= ROUTE_POLICE_REFRESH_MS) {
                    fetchAndProjectRoutePolice(key, route)
                }
                kotlinx.coroutines.delay(60_000L)
            }
        }
    }

    private suspend fun fetchAndProjectRoutePolice(key: String, route: app.vela.core.model.Route) {
        val poly = route.polyline
        val allowed = app.vela.ui.WazeAlertsPrefs.enabledCategories()
        if (app.vela.ui.GoogleFree.on.value || allowed.isEmpty()) {
            routePoliceMeters = emptyList()
            routeWazeAlertsList = emptyList()
            app.vela.car.CarBridge.wazePolice.value = emptyList()
            return
        }
        val alerts = withContext(Dispatchers.IO) {
            val list = runCatching {
                app.vela.core.data.WazePoliceAlerts.fetchAlongCorridor(http, poly)?.filter { it.category() in allowed }
            }.getOrNull()
            withContext(Dispatchers.Main) { app.vela.ui.WazeAlertsPrefs.syncStatusFromClient() }
            list
        } ?: run {
            android.util.Log.i("VelaWazePolice", "route corridor waze fetch FAILED")
            return
        }
        routePoliceLastFetchMs = System.currentTimeMillis()
        val projected = withContext(Dispatchers.Default) {
            val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
            alerts.mapNotNull { a ->
                app.vela.core.nav.RouteProjection.alongMeters(poly, cum, a.loc, 45.0)?.let { m -> m to a }
            }.sortedBy { it.first }
        }
        if (routePoliceKey == key) {
            val meters = projected.map { it.first }
            val grouped = app.vela.core.nav.CameraAlerts.group(meters)
            routePoliceMeters = grouped.map { it.atM }
            routeWazeAlertsList = grouped.mapNotNull { g ->
                projected.minByOrNull { kotlin.math.abs(it.first - g.atM) }?.second
            }
            app.vela.car.CarBridge.wazePolice.value = alerts
            val nowMs = System.currentTimeMillis()
            _state.update { s ->
                val combined = (alerts + s.wazePolice)
                    .distinctBy { it.id }
                    .filter { !it.isExpired(nowMs) && it.category() in allowed }
                    .take(600)
                s.copy(wazePolice = combined)
            }
            updateRouteBar(navSession.state.value)
            diag.record("wazepolice", "${meters.size} waze alert(s) on route", "corridor")
            android.util.Log.i("VelaWazePolice", "${meters.size} waze alert(s) on route in ${routePoliceMeters.size} spot(s)")
            maybeLaunchLivePoliceEvade(route, projected)
        }
    }

    /** When Evade police is active mid-drive and a new police alert appears ahead on [route],
     *  look for an alternate or targeted side-street bypass within budget and offer it. */
    private fun maybeLaunchLivePoliceEvade(
        route: app.vela.core.model.Route,
        projected: List<Pair<Double, app.vela.core.data.WazePoliceAlert>>,
    ) {
        val evadeOn = app.vela.core.data.RoutingPrefs.tripEvadePolice ?: app.vela.ui.WazeAlertsPrefs.evadePoliceEffective()
        if (!evadeOn || !app.vela.ui.AppTune.on("wazeEvadePolice", true)) return
        val (car, dest, heading) = navSession.bypassContext() ?: return
        val ns = navSession.state.value
        if (ns.route !== route) return
        val eta0 = ns.remainingDuration
        if (!eta0.isFinite() || eta0 <= 0.0) return
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        if (nowElapsed - lastLivePoliceEvadeMs < LIVE_POLICE_EVADE_COOLDOWN_MS) return

        val traveled = ns.nav.traveledM
        val aheadPolice = projected.filter { (atM, a) ->
            a.category() == app.vela.core.data.WazeAlertCategory.POLICE &&
                (atM - traveled) >= LIVE_POLICE_MIN_AHEAD_M &&
                (atM - traveled) <= LIVE_POLICE_MAX_AHEAD_M &&
                atM <= route.distanceMeters - LIVE_POLICE_END_MARGIN_M
        }
        if (aheadPolice.isEmpty() || aheadPolice.none { (_, a) -> a.id !in checkedPoliceAlertIds }) return
        if (livePoliceEvadeJob?.isActive == true) return

        lastLivePoliceEvadeMs = nowElapsed
        aheadPolice.forEach { (_, a) -> checkedPoliceAlertIds += a.id }

        livePoliceEvadeJob = scope.launch {
            val share = app.vela.ui.AppTune.value("wazeEvadeShare", 0.25).coerceIn(0.0, 1.0)
            val maxS = app.vela.ui.AppTune.value("wazeEvadeMaxS", 600.0).coerceIn(0.0, 3600.0)
            val cap = minOf(eta0 * share, maxS)
            val currentAheadCount = aheadPolice.size
            val visibleStops = navSession.remainingStops().map { it.location }
            val prefs = app.vela.core.data.RoutingPrefs
            val basePolice = _state.value.wazePolice.filter {
                !it.isExpired() && it.category() == app.vela.core.data.WazeAlertCategory.POLICE
            }

            fun isUsable(r: app.vela.core.model.Route): Boolean {
                if (!r.drivable || !NavSession.reaches(r, dest)) return false
                if (route.hasLiveTraffic && !r.hasLiveTraffic) return false
                if (visibleStops.isNotEmpty() && app.vela.core.nav.NavEngine.stopMarks(r, visibleStops).any { it == null }) return false
                if (app.vela.core.data.RouteGeometry.doublesBack(r.polyline, r.legs.firstOrNull()?.distanceMeters ?: 1500.0)) return false
                val rEta = r.durationInTrafficSeconds ?: r.durationSeconds
                return app.vela.core.nav.CameraDetour.withinBudget(rEta, eta0, cap)
            }

            var best: app.vela.core.model.Route? = null
            var bestCount = currentAheadCount
            var bestEta = Double.MAX_VALUE

            // Stage 1: check direct alternates from current position
            val directs = runCatching {
                dataSource.directions(
                    car, dest, TravelMode.DRIVE, visibleStops,
                    prefs.avoidTollsNow, prefs.avoidHighwaysNow, prefs.avoidFerriesNow,
                    departBearingDeg = heading,
                )
            }.getOrDefault(emptyList())
            if (navSession.state.value.route !== route || navSession.bypassContext() == null) return@launch

            for (r in directs) {
                if (!isUsable(r)) continue
                val n = withContext(Dispatchers.Default) {
                    app.vela.core.data.WazePoliceAlerts.policeAlongMeters(basePolice, r.polyline, 45.0, LIVE_POLICE_END_MARGIN_M).size
                }
                val rEta = r.durationInTrafficSeconds ?: r.durationSeconds
                if (n < bestCount || (n == bestCount && best != null && rEta < bestEta)) {
                    best = r; bestCount = n; bestEta = rEta
                }
            }

            // Stage 2: targeted side-street probe around nearest upcoming police cluster if no direct alternate improved
            if (best == null) {
                val poly = route.polyline
                val cum = withContext(Dispatchers.Default) { app.vela.core.nav.RouteProjection.cumulative(poly) }
                val cand = withContext(Dispatchers.Default) {
                    app.vela.core.nav.CameraDetour.candidates(poly, aheadPolice.map { it.first }, maxClusters = 1).firstOrNull()
                }
                if (cand != null) {
                    val stopAt = visibleStops.map { app.vela.core.nav.RouteProjection.alongMeters(poly, cum, it, 250.0) to it }
                    val probes = ArrayList<LatLng>(4).apply {
                        add(cand.left); add(cand.right)
                        app.vela.core.nav.CameraDetour.widerPair(poly, cum, cand.atM)?.let { (wl, wr) -> add(wl); add(wr) }
                    }
                    var probesUsed = 0
                    for (via in probes) {
                        if (probesUsed >= LIVE_POLICE_MAX_PROBES) break
                        if (navSession.state.value.route !== route || navSession.bypassContext() == null) return@launch
                        val plan = app.vela.core.nav.CameraDetour.mergePlan(stopAt, listOf(cand.atM to via))
                        probesUsed++
                        val r = runCatching {
                            dataSource.directions(
                                car, dest, TravelMode.DRIVE, plan,
                                prefs.avoidTollsNow, prefs.avoidHighwaysNow, prefs.avoidFerriesNow,
                                departBearingDeg = heading,
                            )
                        }.getOrDefault(emptyList()).firstOrNull() ?: continue
                        if (navSession.state.value.route !== route || navSession.bypassContext() == null) return@launch
                        if (!isUsable(r)) continue
                        val n = withContext(Dispatchers.Default) {
                            app.vela.core.data.WazePoliceAlerts.policeAlongMeters(basePolice, r.polyline, 45.0, LIVE_POLICE_END_MARGIN_M).size
                        }
                        val rEta = r.durationInTrafficSeconds ?: r.durationSeconds
                        if (n < bestCount || (n == bestCount && best != null && rEta < bestEta)) {
                            best = r.copy(detourPlan = plan); bestCount = n; bestEta = rEta
                            if (n == 0) break
                        }
                    }
                }
            }

            val candidate = best ?: return@launch
            // Verify candidate corridor against live Waze feed if it diverges onto another street
            val verifiedCount = if (app.vela.core.data.RouteGeometry.divergent(route, candidate, 250.0)) {
                val fresh = withContext(Dispatchers.IO) {
                    runCatching {
                        app.vela.core.data.WazePoliceAlerts.fetchAlongCorridor(http, candidate.polyline, 250.0)
                            ?.filter { !it.isExpired() && it.category() == app.vela.core.data.WazeAlertCategory.POLICE }
                    }.getOrNull()
                }
                if (fresh != null) {
                    val merged = (fresh + basePolice).distinctBy { it.id }
                    withContext(Dispatchers.Default) {
                        app.vela.core.data.WazePoliceAlerts.policeAlongMeters(merged, candidate.polyline, 45.0, LIVE_POLICE_END_MARGIN_M).size
                    }
                } else bestCount
            } else bestCount

            if (verifiedCount >= currentAheadCount) return@launch
            val avoided = currentAheadCount - verifiedCount
            val deltaSeconds = eta0 - bestEta
            val offerVoice = appContext.resources.getQuantityString(R.plurals.nav_police_bypass_voice_offer, avoided, avoided)
            val acceptVoice = appContext.getString(R.string.nav_police_bypass_voice_accept)
            val offered = navSession.offerPoliceBypass(route, candidate, avoided, deltaSeconds, car, offerVoice, acceptVoice)
            android.util.Log.i("VelaWazePolice", "live evade: ahead=$currentAheadCount -> $verifiedCount offered=$offered delta=${deltaSeconds.toInt()}s")
        }
    }

    private companion object {
        const val LIVE_POLICE_EVADE_COOLDOWN_MS = 120_000L
        const val LIVE_POLICE_MIN_AHEAD_M = 600.0
        const val LIVE_POLICE_MAX_AHEAD_M = 20_000.0
        const val LIVE_POLICE_END_MARGIN_M = 200.0
        const val LIVE_POLICE_MAX_PROBES = 3
    }

    // Plate (Flock / ALPR) camera groups on the CURRENT route, ascending along-route meters, and
    // the groups already announced. Keyed exactly like the speed-camera corridor so a same-course
    // heal neither re-projects nor re-arms an alert the driver already had.
    private var routeFlockKey: String? = null
    private var routeFlockGroups: List<app.vela.core.nav.CameraAlerts.Group> = emptyList()
    private var routeFlockMeters: List<Double> = emptyList()
    private var alertedFlock: Set<Int> = emptySet()
    private var routeFlockJob: kotlinx.coroutines.Job? = null

    private fun clearRouteFlock() {
        routeFlockJob?.cancel()
        routeFlockKey = null; routeFlockGroups = emptyList(); routeFlockMeters = emptyList(); alertedFlock = emptySet()
    }

    /** Project the plate cameras that can see this route onto it, once per driven route. The
     *  bundled dataset is in memory, so this is local work, no network. Only cameras that face
     *  along the route count ([app.vela.data.FlockCameras.along]); ones within 40 m of each other
     *  along the route become one announcement. No-op unless either alert is on. */
    private fun refreshRouteFlock(route: app.vela.core.model.Route) {
        if (!app.vela.ui.FlockNavAlert.any) { clearRouteFlock(); return }
        val poly = route.polyline
        if (poly.size < 2) return
        val f = poly.first(); val l = poly.last()
        val key = String.format(
            java.util.Locale.US, "%.4f,%.4f|%.4f,%.4f|%d",
            f.lat, f.lng, l.lat, l.lng, (route.distanceMeters / 500).toInt(),
        )
        if (key == routeFlockKey) return
        routeFlockJob?.cancel()
        routeFlockKey = key
        // A genuinely new route: nothing announced on it, and nothing known on it yet (a reroute
        // resets traveledM, so the old route's distances would point at cameras left behind).
        alertedFlock = emptySet(); routeFlockGroups = emptyList(); routeFlockMeters = emptyList()
        routeFlockJob = scope.launch {
            // The dataset parses off the main thread at launch; a drive started in the first
            // seconds waits for it rather than silently getting no alerts for the whole route.
            var waited = 0
            while (!app.vela.data.FlockCameras.isLoaded && waited < 60) { kotlinx.coroutines.delay(1000); waited++ }
            if (!app.vela.data.FlockCameras.isLoaded) return@launch
            val groups = withContext(Dispatchers.Default) {
                val cams = app.vela.data.FlockCameras.along(poly)
                val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
                val meters = cams.mapNotNull { app.vela.core.nav.RouteProjection.alongMeters(poly, cum, it.loc, 45.0) }.sorted()
                app.vela.core.nav.CameraAlerts.group(meters)
            }
            if (routeFlockKey == key) {
                routeFlockGroups = groups
                routeFlockMeters = groups.map { it.atM }
                diag.record("flock", "${groups.sumOf { it.count }} plate camera(s) on route in ${groups.size} group(s)", "bundled")
            }
        }
    }

    /** Announce the plate-camera group coming up, once each: a heads-up card, a spoken line, or
     *  both, per the two settings. Timing is the speed-camera warning's ([CameraAlerts.due]). */
    private fun maybeWarnFlock(ns: app.vela.core.nav.NavSession.State) {
        if (routeFlockMeters.isEmpty() || !app.vela.ui.FlockNavAlert.any) return
        val i = app.vela.core.nav.CameraAlerts.due(
            routeFlockMeters, ns.nav.traveledM, (_state.value.mySpeed ?: 0f).toDouble(), alertedFlock,
            customLeadM = app.vela.ui.AlertDistancePrefs.flockLeadM(),
        ) ?: return
        alertedFlock = alertedFlock + i
        val msg = appContext.getString(
            if (routeFlockGroups[i].count > 1) R.string.nav_flock_cameras_ahead else R.string.nav_flock_camera_ahead,
        )
        if (app.vela.ui.FlockNavAlert.card.value) host.flashStatus(msg, 6000L)
        if (app.vela.ui.FlockNavAlert.voice.value) alert(msg)
        app.vela.car.CarBridge.toast(msg)
    }

    /** Say so when you have been over the posted limit for a few seconds (issue #404, opt-in).
     *  The limit is the one the speed badge shows: the offline graph's maxspeed, else the online
     *  overlay under the puck. Timing (hold, re-arm, minimum gap) lives in :core [SpeedingAlerts]. */
    private fun maybeWarnSpeeding() {
        if (!app.vela.ui.SpeedingAlert.on.value) return
        val st = _state.value
        val limit = st.speedLimitKmh ?: st.speedLimitOverlayKmh
        val speedKmh = st.mySpeed?.let { it.toDouble() * 3.6 }
        if (!speeding.update(speedKmh, limit, android.os.SystemClock.elapsedRealtime())) return
        alert(appContext.getString(R.string.nav_speeding_alert))
        app.vela.car.CarBridge.toast(appContext.getString(R.string.nav_speeding_alert))
        tripStore.note("K", "speeding alert: ${speedKmh?.toInt()} km/h, limit ${limit?.toInt()}")
    }

    // Speed limit drops on the CURRENT route (issue #857): the limits read along it so far, the
    // drops found in them, and the ones already announced. Keyed on the polyline's identity, the
    // line traveledM is measured along. A route that carries its own limits (the obf router) is
    // read whole; any other is sampled a chunk at a time ahead of the car.
    private var limitPoly: List<LatLng>? = null
    private var limitCum = DoubleArray(0)
    private var limitTurnsM: List<Double>? = null
    private var limitSpans: List<app.vela.core.model.LimitSpan> = emptyList()
    private var limitScannedToM = 0.0
    private var limitThresholdKmh = Double.NaN
    private var limitDrops: List<app.vela.core.nav.LimitDrops.Drop> = emptyList()
    private var announcedDrops: Set<Long> = emptySet()
    // Where announced drops sit, for the whole drive: a reroute or a heal onto the same road is a
    // new polyline, and the same drop must not be said twice.
    private var announcedDropPoints: List<LatLng> = emptyList()
    private var limitScanJob: Job? = null

    /** Re-evaluate route-ahead speed limit alerts and upcoming preview when settings change. */
    fun refreshRouteLimits() {
        val ns = navSession.state.value
        if (ns.navigating) maybeWarnLimitDrop(ns) else clearLimitDrops()
    }

    private fun clearUpcomingLimit() {
        val st = _state.value
        if (st.upcomingSpeedLimitKmh != null || st.upcomingSpeedLimitDistM != null) {
            _state.update { it.copy(upcomingSpeedLimitKmh = null, upcomingSpeedLimitDistM = null) }
        }
        app.vela.car.CarBridge.upcomingSpeedLimit.value = null
    }

    private fun updateUpcomingLimit(traveledM: Double) {
        if (!app.vela.ui.SpeedDisplay.on.value || !app.vela.ui.SpeedDisplay.upcomingOn.value) {
            clearUpcomingLimit()
            return
        }
        val vs = _state.value
        val currentKmh = vs.speedLimitKmh ?: vs.speedLimitOverlayKmh
        val next = app.vela.core.nav.LimitDrops.nextChange(
            limitSpans,
            traveledM,
            app.vela.ui.SpeedDisplay.upcomingMeters.value.toDouble(),
            currentKmh,
        )
        val distM = next?.let { (it.atM - traveledM).coerceAtLeast(1.0) }
        if (next?.kmh != vs.upcomingSpeedLimitKmh || distM != vs.upcomingSpeedLimitDistM) {
            _state.update { it.copy(upcomingSpeedLimitKmh = next?.kmh, upcomingSpeedLimitDistM = distM) }
        }
        val poly = limitPoly
        app.vela.car.CarBridge.upcomingSpeedLimit.value =
            if (next != null && poly != null) app.vela.car.CarBridge.UpcomingLimit(poly, next.kmh, next.atM) else null
    }

    private fun clearLimitDrops() {
        clearUpcomingLimit()
        if (limitPoly == null && limitScanJob == null) return
        limitScanJob?.cancel(); limitScanJob = null
        limitPoly = null; limitCum = DoubleArray(0); limitTurnsM = null
        limitSpans = emptyList(); limitScannedToM = 0.0; limitThresholdKmh = Double.NaN
        limitDrops = emptyList(); announcedDrops = emptySet()
        app.vela.car.CarBridge.limitDrops.value = null to emptyList()
    }

    /** Warn once before each sharp drop in the posted limit ahead (issue #857, opt-in) and keep the
     *  upcoming speed-limit preview current along the route. Both share [limitSpans] and :core [app.vela.core.nav.LimitDrops]. */
    private fun maybeWarnLimitDrop(ns: NavSession.State) {
        val route = ns.route
        val vs = _state.value
        val wantDrop = app.vela.ui.LimitDropAlert.on.value
        val wantUpcoming = app.vela.ui.SpeedDisplay.on.value && app.vela.ui.SpeedDisplay.upcomingOn.value
        // Never in a recorded-trip replay: the samples are live lookups.
        if (!ns.navigating || (!wantDrop && !wantUpcoming) || route == null || route.polyline.size < 2 || (vs.replaying && !vs.demoDriving)) {
            clearLimitDrops()
            return
        }
        if (route.polyline !== limitPoly) {
            clearLimitDrops()
            limitPoly = route.polyline
            limitCum = app.vela.core.nav.RouteProjection.cumulative(route.polyline)
            val total = limitCum.last()
            val own = route.limitSpans
            // The router's own spans, when they are measured on this line.
            if (own.isNotEmpty() && own.maxOf { it.startMeters + it.lengthMeters } <= total + 50.0) {
                limitSpans = own
                limitScannedToM = total
            }
        }
        val traveled = ns.nav.traveledM
        if (limitScanJob?.isActive != true && limitScannedToM < limitCum.last() &&
            traveled + LIMIT_SCAN_AHEAD_M > limitScannedToM
        ) {
            scanLimitsAhead(route, traveled)
        }
        if (wantUpcoming) updateUpcomingLimit(traveled) else clearUpcomingLimit()
        if (!wantDrop) {
            limitDrops = emptyList()
            limitThresholdKmh = Double.NaN
            app.vela.car.CarBridge.limitDrops.value = null to emptyList()
            return
        }
        val threshold = app.vela.ui.LimitDropAlert.thresholdKmh()
        if (threshold != limitThresholdKmh) {
            limitThresholdKmh = threshold
            limitDrops = app.vela.core.nav.LimitDrops.find(limitSpans, threshold)
            app.vela.car.CarBridge.limitDrops.value = limitPoly to limitDrops
        }
        val speedMps = (vs.mySpeed ?: 0f).toDouble()
        val drop = app.vela.core.nav.LimitDrops.due(limitDrops, traveled, speedMps, announcedDrops) ?: return
        announcedDrops = announcedDrops + drop.key
        val at = app.vela.core.nav.RouteProjection.pointAt(route.polyline, limitCum, drop.atM)
        if (announcedDropPoints.any { it.distanceTo(at) < LIMIT_SAME_DROP_M }) return
        announcedDropPoints = announcedDropPoints + at
        val note = "limit drop: ${drop.fromKmh.toInt()} to ${drop.toKmh.toInt()} km/h, ${(drop.atM - traveled).toInt()} m ahead at ${(speedMps * 3.6).toInt()} km/h"
        if (app.vela.core.nav.LimitDrops.alreadySlow(drop, speedMps * 3.6)) {
            tripStore.note("K", "$note, not said: already slow")
            return
        }
        val (n, unit) = app.vela.ui.formatSpeedLimit(drop.toKmh)
        val card = appContext.getString(R.string.nav_limit_drop_card, n, unit)
        host.flashStatus(card, 6000L)
        if (app.vela.ui.LimitDropAlert.voice.value) {
            alert(appContext.getString(if (app.vela.ui.Units.imperial.value) R.string.nav_limit_drop_spoken_mph else R.string.nav_limit_drop_spoken_kmh, n))
        }
        app.vela.car.CarBridge.toast(card)
        tripStore.note("K", note)
    }

    /** Read the limits along the next [LIMIT_SCAN_CHUNK_M] of [route] past what is read, off the
     *  main thread, and refresh the drops when they land on the same line. */
    private fun scanLimitsAhead(route: Route, traveledM: Double) {
        val poly = route.polyline
        val cum = limitCum
        val from = maxOf(limitScannedToM, traveledM)
        val to = minOf(cum.last(), from + LIMIT_SCAN_CHUNK_M)
        val known = limitTurnsM
        limitScanJob = scope.launch(Dispatchers.IO) {
            val turns = known ?: route.maneuvers
                .mapNotNull { app.vela.core.nav.RouteProjection.alongMeters(poly, cum, it.location) }
            val lookup = runCatching { host.roadLimitLookup(app.vela.core.nav.RouteProjection.pointAt(poly, cum, from)) }.getOrNull()
            val job = coroutineContext[Job]
            val spans = if (lookup == null) emptyList() else runCatching {
                app.vela.core.nav.LimitDrops.sample(poly, cum, from, to, turns) { p ->
                    // A route swap cancels the job; the lookups left answer nothing.
                    if (job?.isActive == false) null else lookup(p)
                }
            }.getOrDefault(emptyList())
            withContext(Dispatchers.Main) {
                if (limitPoly !== poly) return@withContext
                limitTurnsM = turns
                limitSpans = limitSpans + spans
                limitScannedToM = to
                if (app.vela.ui.LimitDropAlert.on.value) {
                    limitDrops = app.vela.core.nav.LimitDrops.find(limitSpans, limitThresholdKmh)
                    app.vela.car.CarBridge.limitDrops.value = poly to limitDrops
                }
                if (app.vela.ui.SpeedDisplay.on.value && app.vela.ui.SpeedDisplay.upcomingOn.value) {
                    updateUpcomingLimit(navSession.state.value.nav.traveledM)
                }
                android.util.Log.d("VelaLimitDrop", "read ${from.toInt()}-${to.toInt()} m: ${spans.size} spans, ${limitDrops.size} drops")
            }
        }
    }

    /** Announce the camera coming up, once each. Timing lives in :core [CameraAlerts]. */
    private fun maybeWarnCamera(ns: app.vela.core.nav.NavSession.State) {
        if (routeCamMeters.isEmpty()) return
        if (!app.vela.ui.SpeedCams.on.value || !app.vela.ui.SpeedCamWarn.on.value) return
        val i = app.vela.core.nav.CameraAlerts.due(
            routeCamMeters, ns.nav.traveledM, (_state.value.mySpeed ?: 0f).toDouble(), spokenCams,
            customLeadM = app.vela.ui.AlertDistancePrefs.speedCamLeadM(),
        ) ?: return
        spokenCams = spokenCams + i
        android.util.Log.i("VelaSpeedCam", "warning ${i + 1} of ${routeCamMeters.size}")
        val msg = appContext.getString(R.string.nav_speed_camera_ahead)
        // The card as well as the voice (issue #696): a muted drive got nothing, and the map icon
        // is small at speed.
        host.flashStatus(msg, 6000L)
        alert(msg)
        app.vela.car.CarBridge.toast(msg)
    }

    /** Announce a reported police presence, accident, or hazard coming up on the route, once each. */
    private fun maybeWarnPolice(ns: app.vela.core.nav.NavSession.State) {
        if (routePoliceMeters.isEmpty()) return
        if (!app.vela.ui.WazeAlertsPrefs.masterOn.value) return
        val i = app.vela.core.nav.CameraAlerts.due(
            routePoliceMeters, ns.nav.traveledM, (_state.value.mySpeed ?: 0f).toDouble(), spokenPolice,
            leadMAt = { idx ->
                val alert = routeWazeAlertsList.getOrNull(idx)
                app.vela.ui.AlertDistancePrefs.wazeAlertLeadM(alert)
            },
        ) ?: return
        spokenPolice = spokenPolice + i
        val alert = routeWazeAlertsList.getOrNull(i)
        val cat = alert?.category() ?: app.vela.core.data.WazeAlertCategory.POLICE
        val isCam = alert?.isCamera() == true || alert?.subtype?.uppercase(java.util.Locale.US)?.contains("SPEED") == true
        val shouldWarn = when {
            isCam -> app.vela.ui.SpeedCamWarn.on.value || app.vela.ui.WazeAlertsPrefs.policeWarnOn.value
            cat == app.vela.core.data.WazeAlertCategory.POLICE -> app.vela.ui.WazeAlertsPrefs.policeWarnOn.value
            cat == app.vela.core.data.WazeAlertCategory.ACCIDENT -> app.vela.ui.WazeAlertsPrefs.accidentsWarnOn.value
            cat == app.vela.core.data.WazeAlertCategory.HAZARD -> app.vela.ui.WazeAlertsPrefs.hazardsWarnOn.value
            cat == app.vela.core.data.WazeAlertCategory.ROAD_CLOSED -> app.vela.ui.WazeAlertsPrefs.closuresWarnOn.value
            cat == app.vela.core.data.WazeAlertCategory.JAM -> app.vela.ui.WazeAlertsPrefs.jamsWarnOn.value
            else -> false
        }
        if (!shouldWarn) return
        val sub = alert?.subtype?.uppercase(java.util.Locale.US) ?: ""
        val msg = when {
            isCam -> appContext.getString(R.string.nav_speed_camera_ahead)
            cat == app.vela.core.data.WazeAlertCategory.ACCIDENT -> appContext.getString(R.string.nav_accident_ahead)
            cat == app.vela.core.data.WazeAlertCategory.HAZARD -> when {
                alert?.isPothole() == true -> appContext.getString(R.string.nav_pothole_ahead)
                "CONSTRUCTION" in sub || "WORKS" in sub -> appContext.getString(R.string.nav_construction_ahead)
                else -> appContext.getString(R.string.nav_hazard_ahead)
            }
            cat == app.vela.core.data.WazeAlertCategory.ROAD_CLOSED -> appContext.getString(R.string.nav_closure_ahead)
            cat == app.vela.core.data.WazeAlertCategory.JAM -> appContext.getString(R.string.nav_jam_ahead)
            else -> appContext.getString(R.string.nav_police_ahead)
        }
        android.util.Log.i("VelaWazePolice", "warning $cat ${i + 1} of ${routePoliceMeters.size}")
        host.flashStatus(msg, 6000L)
        alert(msg)
        app.vela.car.CarBridge.toast(msg)
    }

    /** A speeding, camera, Flock or bridge alert: spoken, or a chime in "Alerts only", or nothing with the
     *  voice off (issue 735). The chime checks the mode itself. */
    private fun alert(msg: String) {
        if (voice.muted) voice.alertChime() else voice.speak(msg)
    }

    // Movable bridges on the CURRENT route with their NDW openings, ascending along-route meters,
    // and the alerts already given. Keyed like the camera corridor so a same-course heal neither
    // refetches nor re-arms what the driver already heard.
    private var routeBridgeKey: String? = null
    private var routeBridges: List<app.vela.core.data.BridgeAlerts.OnRoute> = emptyList()
    private var bridgeAlerted: Set<String> = emptySet()
    private var routeBridgeJob: kotlinx.coroutines.Job? = null

    private fun clearRouteBridges() {
        routeBridgeJob?.cancel()
        routeBridgeKey = null; routeBridges = emptyList(); bridgeAlerted = emptySet()
    }

    /** Ask NDW for the bridge openings when the route enters the Netherlands, keep the bridges
     *  within 30 m of the line, and ask again every [BRIDGE_REFRESH_MS] for the whole drive: the
     *  feed says which bridges are open now, and it lists only bridges with an opening, so a
     *  route with none at the first ask may have one planned later. */
    private fun refreshRouteBridges(route: app.vela.core.model.Route) {
        if (!app.vela.ui.BridgeAlert.on.value) { clearRouteBridges(); return }
        val poly = route.polyline
        if (poly.size < 2 || poly.none { app.vela.core.data.NdwBridgeOpenings.inNetherlands(it) }) { clearRouteBridges(); return }
        val f = poly.first(); val l = poly.last()
        val key = String.format(
            java.util.Locale.US, "%.4f,%.4f|%.4f,%.4f|%d",
            f.lat, f.lng, l.lat, l.lng, (route.distanceMeters / 500).toInt(),
        )
        if (key == routeBridgeKey) return
        clearRouteBridges()
        routeBridgeKey = key
        routeBridgeJob = scope.launch {
            val cum = withContext(Dispatchers.Default) { app.vela.core.nav.RouteProjection.cumulative(poly) }
            while (routeBridgeKey == key) {
                val all = withContext(Dispatchers.IO) { app.vela.core.data.NdwBridgeOpenings.fetch(http) }
                if (all == null) {
                    android.util.Log.i("VelaBridge", "NDW bridge feed fetch FAILED")
                } else {
                    val onRoute = withContext(Dispatchers.Default) {
                        all.groupBy { it.loc }.mapNotNull { (loc, openings) ->
                            app.vela.core.nav.RouteProjection.alongMeters(poly, cum, loc, 30.0)
                                ?.let { app.vela.core.data.BridgeAlerts.OnRoute(it, openings) }
                        }.sortedBy { it.atM }
                    }
                    if (routeBridgeKey != key) return@launch
                    routeBridges = onRoute
                    diag.record("bridge", "${onRoute.size} bridge(s) on route", "ndw")
                }
                kotlinx.coroutines.delay(BRIDGE_REFRESH_MS)
            }
        }
    }

    /** Announce a bridge on the route that is open, or due to open as you reach it, once each.
     *  Timing lives in :core [app.vela.core.data.BridgeAlerts]. */
    private fun maybeWarnBridge(ns: app.vela.core.nav.NavSession.State) {
        if (routeBridges.isEmpty() || !app.vela.ui.BridgeAlert.on.value) return
        val now = System.currentTimeMillis()
        val alert = app.vela.core.data.BridgeAlerts.due(
            routeBridges, ns.nav.traveledM, ns.nav.remainingDistance, ns.nav.remainingDuration, now, bridgeAlerted,
        ) ?: return
        val (msg, kind) = when (alert) {
            is app.vela.core.data.BridgeAlerts.Alert.OpenNow -> {
                bridgeAlerted = bridgeAlerted + app.vela.core.data.BridgeAlerts.key(routeBridges[alert.index], true)
                appContext.getString(R.string.nav_bridge_open_ahead) to "open"
            }
            is app.vela.core.data.BridgeAlerts.Alert.Planned -> {
                bridgeAlerted = bridgeAlerted + app.vela.core.data.BridgeAlerts.key(routeBridges[alert.index], false)
                // The planned start itself, also when it has just passed: clamped to now, an
                // opening that began two minutes ago read as one that had not begun. Formatted
                // from the timestamp, not now plus seconds, which dropped a minute.
                val clock = app.vela.ui.formatClock(alert.startMs)
                appContext.getString(R.string.nav_bridge_opening_ahead, clock) to "planned"
            }
        }
        android.util.Log.i("VelaBridge", "alert $kind for bridge ${alert.index + 1} of ${routeBridges.size}")
        host.flashStatus(msg, 6000L)
        alert(msg) // a chime in Alerts only, like the camera alerts
        app.vela.car.CarBridge.toast(msg)
    }

    private fun refreshNavRouteControls(route: app.vela.core.model.Route, liveFetch: Boolean = true) {
        app.vela.car.CarBridge.liveCorridorAllowed = liveFetch
        val poly = route.polyline
        if (poly.size < 2) return
        // Key on endpoints + coarse length: a same-course heal (stepsUpgrade/trafficUpgrade swaps the
        // route OBJECT, not the drive) must not refetch; a real reroute moves the start point and an
        // accepted faster route changes the length.
        val f = poly.first()
        val key = routeCorridorKey(poly, route.distanceMeters)
        if (key == navControlsKey) {
            app.vela.car.CarBridge.rebindRoutePolyline(app.vela.car.CarBridge.controls, poly)
            return
        }
        app.vela.car.CarBridge.controls.value = null to emptyList()
        navControlsJob?.cancel()
        navControlsJob = scope.launch {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val res = when (host.roadFeaturesCoverRoute(poly)) {
                MapViewModel.RoadCover.LOADED -> withContext(Dispatchers.Default) { app.vela.data.RoadFeatures.controlsAlong(poly, 120.0) }
                    .also { android.util.Log.i("VelaControls", "baked route controls=${it.size} pts=${poly.size} in ${android.os.SystemClock.elapsedRealtime() - t0} ms") }
                MapViewModel.RoadCover.FAILED -> {
                    android.util.Log.i("VelaControls", "route road-features download FAILED")
                    app.vela.diag.TripNote.add("signs: the route's file did not load, falling back to what is in view")
                    return@launch
                }
                MapViewModel.RoadCover.NONE -> if (!liveFetch) return@launch else runCatching {
                    withContext(Dispatchers.IO) {
                        app.vela.core.data.OverpassTrafficSignals.fetchControlsAlongCorridor(http, poly)
                    }
                }.getOrNull() ?: run {
                    // Key stays unset → the viewport-box path keeps serving as the fallback (fetch-fail
                    // honesty, same contract as the box fetch: never cache a failure as "no controls").
                    android.util.Log.i("VelaControls", "route corridor fetch FAILED (all endpoints)")
                    return@launch
                }
            }
            val merged = withContext(Dispatchers.Default) {
                // A STOP SIGN counts when its node is ON the route and its road runs the way you
                // are going (RouteProjection.stopIsOnRoute, on the raw nodes, before clustering).
                // OSM maps one sign per approach, so the 120 m corridor also holds the sign for the
                // street that ENTERS your road (right place, wrong direction) and every sign on
                // the parallel street a block over (right direction, wrong place); the direction
                // test alone kept the second kind (user drive 2026-10-01).
                val onRoute = controlsOnRoute(route, res)
                onRoute.groupBy { it.kind }.flatMap { (kind, group) ->
                    app.vela.core.data.MapDeclutter.cluster(group, MapViewModel.CONTROLS_CLUSTER_M) { it.loc }
                        .map { c -> app.vela.core.data.TrafficControl(c.centroid, kind) }
                }
            }
            val kept = if (merged.size <= MapViewModel.CONTROLS_ROUTE_CAP) merged else {
                val lngScale = kotlin.math.cos(Math.toRadians(f.lat))
                merged.sortedBy {
                    val dLat = it.loc.lat - f.lat; val dLng = (it.loc.lng - f.lng) * lngScale
                    dLat * dLat + dLng * dLng
                }.take(MapViewModel.CONTROLS_ROUTE_CAP)
            }
            val activeRoute = navSession.state.value.route
            val activePoly = if (activeRoute != null && routeCorridorKey(activeRoute.polyline, activeRoute.distanceMeters) == key) {
                activeRoute.polyline
            } else {
                return@launch
            }
            android.util.Log.i("VelaControls", "route corridor fetched=${res.size} merged=${merged.size} kept=${kept.size}")
            navControlsKey = key
            app.vela.diag.TripNote.add("signs: route set, ${kept.size} on the route of ${res.size} near it")
            host.controlsBox = null // the box cache is superseded; the post-nav viewport refresh repaints fresh
            host.cancelViewportControls() // and kill a box fetch still inside its settle, or it lands on top of this
            _state.update { it.copy(trafficControls = kept) }
            app.vela.car.CarBridge.controls.value = activePoly to kept
        }
    }

    /** Nav ended - drop the corridor set's ownership so browse viewport fetches repaint the layer. */
    private fun clearNavRouteControls() {
        if (navControlsKey == null && navControlsJob == null) return
        navControlsJob?.cancel(); navControlsJob = null
        navControlsKey = null
        host.controlsBox = null
    }

}

/** How long a resume waits for a fix newer than the launch seed before routing from the seed. */
private const val RESUME_FRESH_FIX_WAIT_MS = 8_000L

/** The drive's own screen state as a drive starts ([started]) or ends ([ended], an arrival
 *  included), whoever started or ended it: the phone, the notification, the car screen, a simulated
 *  drive, a trip replay or a resume. Every drive starts with the camera following the car: a pan or
 *  the overview left over from a simulated drive or a replay ended while the map was moved started
 *  the next drive with the camera loose. A place offered as a stop goes with the drive it was
 *  priced for: left up at the end, the next drive opened on its card and pin, and Add put it on the
 *  new trip. */
internal fun MapUiState.acrossDriveEdge(started: Boolean, ended: Boolean): MapUiState = when {
    started -> copy(navCameraDetached = false, inNavOverview = false, navTapCandidate = null, navTapDetourMin = null)
    ended -> copy(navTapCandidate = null, navTapDetourMin = null)
    else -> this
}

/** A drive that has just started came from the car screen, which starts the session itself: no
 *  phone start was pending ([phoneStartPending]) and no simulated drive or replay owns it. */
internal fun startedOnCar(phoneStartPending: Boolean, replaying: Boolean): Boolean = !phoneStartPending && !replaying

/** Tunnel dead reckoning runs ([NavController.tunnelDeadReckonLoop]): a live drive on its route, not
 *  paused, whose guidance feed ([lastNavFedMs]) has been quiet longer than
 *  [MapViewModel.DR_START_MS] at [nowMs]. A pause holds the drive's progress where it began, so
 *  reckoning from there would put the dot back on the route while the car is parked off it, and
 *  Resume would take that point for where the car is. */
internal fun tunnelReckonEligible(s: MapUiState, lastNavFedMs: Long, nowMs: Long): Boolean {
    val route = s.activeRoute ?: return false
    return s.navigating && !s.navPaused && !s.replaying && route.polyline.size >= 2 &&
        !s.nav.offRoute && lastNavFedMs > 0L && nowMs - lastNavFedMs > MapViewModel.DR_START_MS
}

/** One point of the driven trace per this much travel ("save the way you drove"). */
private const val DRIVE_TRACE_STEP_M = 15.0
/** A route that starts within this of the demo's car is a replan from where it is. */
private const val DEMO_REPLAN_NEAR_M = 150.0

/** The road furniture that is the driver's own: a stop sign whose node is ON the route with its
 *  road running the route's way and not on the far side of a junction (the other direction's,
 *  `RouteProjection.stopsNotFarSide`), and a light, hump or crossing within reach of the line.
 *  Used for the drive's corridor set AND for the whole-view fallback during a drive, so that
 *  whichever path fills the layer, nothing off the route is ever drawn while navigating. */
internal fun controlsOnRoute(route: app.vela.core.model.Route, all: List<app.vela.core.data.TrafficControl>): List<app.vela.core.data.TrafficControl> {
    val poly = route.polyline
    if (poly.size < 2) return emptyList()
    val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
    val near = app.vela.core.nav.RouteProjection.stopsNotFarSide(poly, cum, all, app.vela.core.nav.RouteProjection.cornersAlong(route, poly, cum))
    return near.filter { c ->
        when (c.kind) {
            app.vela.core.data.TrafficControl.Kind.STOP ->
                app.vela.core.nav.RouteProjection.stopIsOnRoute(poly, cum, c.loc, c.roadBearingDeg)
            else -> app.vela.core.nav.RouteProjection.signalIsOnRoute(poly, cum, c.loc)
        }
    }
}

/** How often the bridge feed is asked again while a bridge is on the route. */
private const val BRIDGE_REFRESH_MS = 5 * 60_000L

/** A new route during a drive saves the map along it at most this often ([NavController.saveRouteStrip]). */
private const val STRIP_GAP_MS = 60_000L

/** The speed limit drop warning's read ahead (issue #857): a new chunk is read once the car is
 *  within [LIMIT_SCAN_AHEAD_M] of the end of what is read, which covers the 1 km lead and the
 *  150 m a lower limit must hold. A drop within [LIMIT_SAME_DROP_M] of one already said on this
 *  drive is the same drop on a new line. */
private const val LIMIT_SCAN_AHEAD_M = 1500.0
private const val LIMIT_SCAN_CHUNK_M = 2000.0
private const val LIMIT_SAME_DROP_M = 100.0

/** "Lights and stop signs in directions" is on until switched off. A switch already set either way
 *  keeps its value. */
internal const val NAV_TRAFFIC_LIGHTS_DEFAULT = true
