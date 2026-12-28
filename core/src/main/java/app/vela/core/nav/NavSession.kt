package app.vela.core.nav

import android.os.SystemClock
import app.vela.core.data.MapDataSource
import app.vela.core.data.RoutingPrefs
import app.vela.core.feedback.Haptics
import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.TrafficSpan
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
import app.vela.core.voice.VoiceGuide
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The single owner of an in-progress navigation. Held as a singleton so the
 * foreground [service][app.vela.core] (which feeds it location with the screen
 * off) and the UI ViewModel (which observes [state]) share exactly one nav loop
 * — no double voice prompts, no divergent state.
 *
 * Beyond turn-by-turn it runs a **live re-check**: every [RECHECK_INTERVAL_MS]
 * while underway it re-queries directions from the current position and, if the
 * fresh traffic-aware ETA beats the remaining time by a real margin, surfaces a
 * faster route the user can accept. That's the "is there a better way right now"
 * behavior traffic apps live on.
 */
/** Outcome of [NavSession.rerouteGate] - whether a reroute request may proceed. */
enum class RerouteGate { START, SKIP_IN_FLIGHT, SKIP_COOLDOWN, ABANDON_STUCK_AND_START }

@Singleton
class NavSession @Inject constructor(
    private val dataSource: MapDataSource,
    private val voice: VoiceGuide,
    private val haptics: Haptics,
    private val diag: app.vela.core.diag.DiagLog,
) {
    data class State(
        val navigating: Boolean = false,
        /**
         * The drive is HELD: the route, the stops and the remaining figures stay exactly as they
         * are, and every per-fix behavior stops - no engine update, no off-route detection, no
         * reroute, no voice, no stop cues, no live-traffic recheck or faster-route offer. The puck
         * still follows you (the map draws it from the raw fix), so pulling into a fuel station
         * does not make the app argue with you about it (user 2026-09-18).
         */
        val paused: Boolean = false,
        val arrived: Boolean = false,
        val route: Route? = null,
        val nav: NavState = NavState(),
        val maneuverText: String = "",
        val remainingDistance: Double = 0.0,
        val remainingDuration: Double = 0.0,
        val fasterRoute: Route? = null,
        val fasterSavingSeconds: Double = 0.0,
        /** The other ways still open from here ([LiveAlternates]); [acceptAlternate] takes one. */
        val alternates: List<LiveAlternates.Other> = emptyList(),
        // Trip summary, populated on arrival (and carried for the arrival card).
        val destinationLabel: String = "",
        // The destination's address line, when it adds anything beyond [destinationLabel]
        // (see [destinationDisplay]) — shown on the ARRIVE step in the banner + step list.
        val destinationAddress: String = "",
        val tripDistanceMeters: Double = 0.0,
        val tripElapsedSeconds: Double = 0.0,
        /** The figures to the next stop, while one is ahead and measurable on this route; null on
         *  a drive with no stops left. The bottom bar shows these as its main figures. */
        val nextStop: NextStop? = null,
        /** The last same-course re-check's figures for the trip ahead, which color the time left
         *  while fresh ([TripTraffic], [tripTraffic]). */
        val tripAhead: TripTraffic.Ahead? = null,
    ) {
        /** The grade of the trip ahead for the time left, the phone's and the car's
         *  ([TripTraffic.grade]); [stale]: [NavSession.trafficStale]. */
        fun tripTraffic(nowMs: Long, stale: Boolean): TripTraffic.Graded =
            TripTraffic.grade(route, tripAhead, nav.traveledM, nav.remainingDistance, nowMs, stale)
    }

    /** Distance and time to the next stop ([NavSession.nextStop]), the time carrying the same
     *  live-traffic calibration as the whole trip's, and the stop's mark (its place from
     *  [NavEngine.stopFigureMarks] when it has none): [atM] meters along the route's line, where
     *  the leg being driven ends (the turn arrows stop there). */
    data class NextStop(val label: String, val distanceM: Double, val seconds: Double, val atM: Double = Double.POSITIVE_INFINITY)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    // The voice says the drive's route's own Latin names (Route.roadNamesLatin) whatever screen is
    // open: with none on the phone, nothing else hands them over.
    init { voice.routeNameLatin = { _state.value.route?.roadNamesLatin.orEmpty() } }

    // Parked near the destination and walking off counts as arriving ([WalkAwayArrival]). The
    // flag says when the step sensor is wanted; the nav service runs it and calls [onWalkStep].
    private val walkAway = WalkAwayArrival()
    /** Boot-clock seconds, the step sensor's clock; a test sets its own. */
    internal var walkClockS: () -> Double = { SystemClock.elapsedRealtimeNanos() / 1e9 }
    private val _walkWatch = MutableStateFlow(false)
    val walkWatch: StateFlow<Boolean> = _walkWatch.asStateFlow()
    /** Called when a drive ends by the driver walking off: the app saves the parking spot. */
    @Volatile var onWalkedOff: (() -> Unit)? = null

    /** One step from the step sensor ([app.vela.core.location.WalkSense]), boot-clock seconds. */
    fun onWalkStep(tSec: Double) {
        val walked = synchronized(walkAway) { walkAway.onStep(tSec) }
        if (!walked) return
        val s = _state.value
        if (!s.navigating || s.arrived || s.paused) return
        // Quiet: the driver is out of the car and knows it; the arrival card and the trip end
        // are the same as an arrival at the door.
        note("arrived: parked near the destination and walked off")
        synchronized(walkAway) { walkAway.reset() }
        _walkWatch.value = false
        _state.update {
            it.copy(
                navigating = false,
                arrived = true,
                tripElapsedSeconds = (SystemClock.elapsedRealtime() - tripStartMs) / 1000.0,
            )
        }
        onWalkedOff?.invoke()
    }

    private fun updateWalkAway(loc: LatLng, speedMps: Double?) {
        val s = _state.value
        val dest = destination
        val toDest = if (dest != null && s.nextStop == null && mode == TravelMode.DRIVE && !replayMode) loc.distanceTo(dest) else null
        val watch = synchronized(walkAway) {
            walkAway.onFix(walkClockS(), speedMps, toDest)
            walkAway.watching
        }
        if (_walkWatch.value != watch) _walkWatch.value = watch
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var destination: LatLng? = null
    /** Where the destination's looked-up address stands, for the arrival's side (`Place.addressAt`). */
    private var addressAt: LatLng? = null
    private var lastRecheckMs = 0L
    private var recheckSpread = app.vela.core.util.Jitter.factor()
    // Fast-heal pacing for a DEGRADED route (abbreviated steps / no live traffic): reference of
    // the route the counter was armed for + how many short-interval rechecks it has spent.
    private var degradedRouteRef: Route? = null
    private var degradedFastRechecks = 0
    // Crawl watch (issue #973): the car's progress along the line, one (elapsed ms, traveled m)
    // per trusted fix over the last [CRAWL_WINDOW_MS], kept for the line it was measured on.
    private val crawlSamples = ArrayDeque<Pair<Long, Double>>()
    private var crawlLine: List<LatLng>? = null
    private var crawlFastRechecks = 0
    private var crawlSeenMs = 0L
    /** The last fix's crawl judgment with shown traffic counted too (`crawling(whereShown =
     *  true)`): the car's own evidence that the road under it is congested, for [trafficHold]. */
    @Volatile private var slowNow = false
    /** Keeps the congestion near the car steady across rechecks ([TrafficHold]). */
    private val trafficHold = TrafficHold()
    private var tripStartMs = 0L
    private var recheckJob: Job? = null
    // Reroute discipline: SINGLE-FLIGHT (two racing fetches used to swap the route twice, last
    // writer wins), a COOLDOWN between adoptions (no "Rerouting… Rerouting…" every 4 s while GPS
    // is biased toward a parallel road), the voice line rate-limited separately (a silent retry
    // shouldn't re-announce), and a GENERATION stamp so a fetch that completes after stop()/a new
    // start() can't resurrect the previous destination's route into the fresh session.
    /** The last fix we saw, paused or not: resume decides from it whether we are still on the
     *  route, and auto-resume needs somewhere to measure from. */
    @Volatile private var lastLoc: LatLng? = null
    @Volatile private var lastBearing: Double? = null
    /** The last fix that was the phone's own position and good enough to fetch from, and when. */
    @Volatile private var lastTrustedFix: LatLng? = null
    @Volatile private var lastTrustedFixMs = 0L
    @Volatile private var lastTrustedSpeedMps = 0.0
    /** The last course the car showed while moving, and where: a car stopped at a light still
     *  points that way, and a reroute from the stop keeps it ([heldCourse]). */
    @Volatile private var movingCourse: Double? = null
    @Volatile private var movingCourseAt: LatLng? = null
    /** The road the car drove, oldest first: the last [TRACK_KEEP_M] of trusted fixes, a point
     *  every [TRACK_STEP_M]. A reroute's route that runs back along it turns the car round. */
    private val track = ArrayDeque<LatLng>()
    private val trackLock = Any()
    /** The current route was adopted by a reroute that started inside the normal cooldown
     *  ([rerouteCooldownMs]): the next one waits the full time. */
    @Volatile private var lastAdoptQuick = false
    /** Consecutive paused fixes that are moving AND back on the route (see [maybeAutoResume]). */
    private var backOnRouteHits = 0
    /** Auto-resume is ARMED only once the stop has actually happened - a fix that is stationary or
     *  off the route. Without it, pausing while still rolling along the route resumed itself three
     *  fixes later, which is a pause button that does not pause (device, 2026-09-18). */
    private var autoResumeArmed = false

    private var rerouteJob: Job? = null
    /** Asks a reroute's route again once the car is past a first turn it could not make ([followLate]). */
    private var lateJob: Job? = null
    /** When the in-flight reroute started. @Volatile for the same reason as the two below: it is
     *  one of the four values rerouteGate reads, and a stale read there misjudges the age of the
     *  in-flight job. */
    @Volatile private var rerouteStartedMs = 0L
    /** Deadline the in-flight reroute is running under (see [rerouteAttempt]). */
    @Volatile private var rerouteDeadlineMs = REROUTE_FETCH_TIMEOUT_MS
    /** Consecutive reroute attempts that came back with nothing; reset on any adopted route. */
    @Volatile private var rerouteFailStreak = 0
    // @Volatile: written on the Default dispatcher (reroute coroutine) / caller thread and read
    // on the location thread — a stale read would defeat the cooldown or the generation guard.
    @Volatile private var lastRerouteAdoptMs = 0L
    /** WHY the current route was adopted - stamped at every swap site, read by the trip recorder
     *  so the file distinguishes a wrong-turn reroute from a chosen faster route or a silent
     *  heal: "start", "start-replan", "reroute", "faster", "heal", "stop-added". */
    @Volatile var lastSwapReason: String = "start"
    @Volatile private var lastRerouteSpokeMs = 0L

    /** A drive started away from its route ([START_REPLAN_M]) is planning again from where the car
     *  is: no chime, no "Rerouting", no turn prompts for the old line, and the opener is said for
     *  the route that lands (or for the old one if none does). */
    @Volatile private var quietStart = false
    /** The car has not been on its route since the drive started (or since a start's replan
     *  landed): a reroute asked meanwhile plans again quietly ([StartJoin.quietReplan]). */
    @Volatile private var startNeverOnRoute = false
    /** Where the drive's first fix put the car ([lotRoute]). */
    @Volatile private var startedAt: LatLng? = null
    /** The quiet replan in hand was asked by the drive, after its opener was said: a failed one
     *  says no opener again ([openQuietStart]). */
    @Volatile private var quietFromDrive = false
    /** Fixes the engine has had since the drive started, or since a start's replan landed: the
     *  window of a quiet replan is counted in fixes, as the start's grace is ([StartJoin]). */
    @Volatile private var fixesSinceStart = 0
    /** A quiet replan the drive asked has landed since the start: the next one says "Rerouting". */
    @Volatile private var quietReplanned = false
    /** The drive's start said nothing: its first fix may open it ([NavEngine.openingStepLine]). */
    @Volatile private var openPending = false
    /** The route was planned from a poor fix ([PoorStart]) and no good fix has placed the car yet:
     *  nothing of it is said, the opener included. A good fix on its line opens it; one off it
     *  plans again ([poorAct]), and the route that lands opens. */
    @Volatile private var poorStart = false
    /** The accuracy of the fix the route was planned from, for the notes (infinite: none). */
    @Volatile private var poorOriginM = Double.NaN
    /** Replans the poor start has asked ([PoorStart.asks]). */
    @Volatile private var poorAsks = 0
    /** The poor start's first note is written: on the first fix, once the trip is recording. */
    @Volatile private var poorNoted = false

    /** The units of the last fix, for a line spoken outside the per-fix loop ([resumeLine]). */
    @Volatile private var lastImperial = false
    @Volatile private var sessionGen = 0
    // A FAILED reroute must clear the engine's offRoute latch so it retries — but writing nav
    // state from the reroute coroutine races the in-flight onLocation frame (whose route-identity
    // guard can't catch it: a failed reroute doesn't swap the route). Instead the location
    // thread itself consumes this flag at the top of its next frame.
    private val pendingLatchClear = java.util.concurrent.atomic.AtomicBoolean(false)
    // Faster-route offer memory: don't re-offer (and re-speak) the candidate the user just
    // dismissed every recheck; a similar route must beat the dismissed saving by a real margin.
    private var dismissedFasterKey: Long = 0L
    private var dismissedFasterSaving = 0.0
    // Live ETA calibration for the CURRENT course. Each recheck fetches a fresh traffic-aware
    // route from the live position anyway; when that candidate follows the road we're already
    // driving, its ETA is the freshest read of the traffic ahead - so instead of discarding it
    // (the shown ETA used to ride the traffic ratio captured at the LAST route fetch for the
    // whole drive), the session keeps a multiplicative correction applied to every published
    // remaining duration. Reset to 1.0 whenever the route itself is swapped (start / reroute /
    // faster-route / replay) - a fresh route carries fresh traffic of its own. Volatile: written
    // by the recheck coroutine, read on the location thread's publish path.
    @Volatile private var etaScale = 1.0
    // Replay hermeticity: a trip REPLAY must be deterministic — no live reroute fetches, no
    // faster-route rechecks (a live fetch mid-replay swapped the route and the recorded fixes
    // were then matched against a route the driver never drove: arrow on another street, the
    // faster-route sheet popping up over a replay). Route swaps that happened in the REAL drive
    // are recorded in the trip and played back via [replaySetRoute].
    @Volatile var replayMode = false
    /** A replay running through fixes to reach a moment: no buzzes (the voice is muted by the caller). */
    @Volatile var silent = false
    // Settings -> Data & privacy -> "Live traffic re-checks". Each recheck sends the CURRENT
    // position to Google (that's what makes a from-here candidate possible), which is a periodic
    // in-drive location beacon on top of the origin already sent at start + on reroutes. Off =
    // no periodic requests: no faster-route offers, no live ETA recalibration, no
    // abbreviated-steps self-heal; reroutes still fire when off course (they're what nav IS).
    @Volatile var liveRechecks = true
    // Multi-stop: intermediate waypoints (in travel order), each with its along-route "pass mark" so we can
    // announce "you've reached <stop>" as progress passes it, and reroute through the REMAINING ones.
    // The whole plan (stops + marks + counter + the route the marks were measured on) is guarded by
    // [stopLock] and swapped ATOMICALLY with a new route: reroute() runs on Dispatchers.Default while
    // onLocation arrives on the location thread — without the lock (and the planRoute identity check in
    // announceStopsPassed) a fix still measured against the OLD route could be compared to the NEW marks,
    // firing every remaining cue at once and permanently dropping unvisited stops.
    private val stopLock = Any()
    private var mode: TravelMode = TravelMode.DRIVE
    /** A walk whose first fix is still to come ([NavEngine.passedAtStart]). */
    @Volatile private var walkStartPending = false
    /** The travel mode of the drive under way (or the last one). */
    val travelMode: TravelMode get() = mode
    private var stops: List<NavStop> = emptyList()
    private var stopMarks: List<Double?> = emptyList()
    private var passedStops = 0
    private var planRoute: Route? = null // the route [stopMarks] were computed against
    // The pins of the stops that had a mark on a route this drive followed: on a road, so never
    // reached by coming near the pin (see announceStopsPassed).
    private val markedPins = HashSet<LatLng>()
    private var trackGuide = TrackGuide.State() // where the rider stands on a GPX track ride (TrackRide)

    /** An intermediate stop on a multi-stop trip. */
    /** A stop on the drive. [silent] marks a side-street detour point the camera pass added (issue
     *  #600): routed through like a stop, so a recheck keeps the detour (a reroute after leaving it drops it), but never
     *  spoken, never listed, never a leg divider. A mid-drive stops EDIT hands back the VISIBLE
     *  list; [withSilentVias] puts the silent points still ahead back into it in route order. */
    data class NavStop(val location: LatLng, val label: String, val silent: Boolean = false)

    /**
     * Take [lit], a copy of [base] whose turns carry their traffic lights
     * (`RouteGeometry.enrichWithLights`), as the route being driven, after the drive has started:
     * Start never waits on the signal lookup. Same line, same maneuvers at the same places, so
     * progress carries over.
     *
     * The engine runs on `_state.route`, and the stop cues and the skipped-stop check act only
     * while that is the very object in [planRoute]. So the two are replaced together, with every
     * other reference to [base], or not at all: nothing happens unless both still are [base] (a
     * reroute, a stops edit or the end of the drive got there first).
     *
     * Nothing looks the lights up again for the same line, so a lookup that lands after [base]
     * was copied with fresher traffic, or while a reroute is out, is not thrown away: once no
     * reroute is in flight, the marks go onto the route being driven if it is still [base]'s line
     * with [base]'s steps ([withLightsOf]). A reroute that takes another line gets its own lookup.
     */
    fun applyEnrichedRoute(base: Route, lit: Route) {
        if (swapSameLine(base, lit)) return
        scope.launch {
            while (true) {
                val job = rerouteJob
                if (job != null && job.isActive) job.join() else break
            }
            val cur = _state.value.route ?: return@launch
            if (!_state.value.navigating) return@launch
            val carried = withLightsOf(cur, base, lit) ?: return@launch
            if (swapSameLine(cur, carried)) note("light cues: put on the route that replaced the one they were looked up for")
        }
    }

    /** Replace [base], the route being driven, with [next], a copy of it on the same line with
     *  more on it (its lights, fresher traffic), with every reference to [base]; or not at all
     *  when something else replaced [base] first. True when it was swapped. */
    private fun swapSameLine(base: Route, next: Route): Boolean {
        // A reroute in flight was asked from [base] and compares against it when it lands; the
        // route it brings gets its own lights and traffic.
        if (rerouteJob?.isActive == true) return false
        synchronized(stopLock) {
            if (planRoute !== base) return false
            var swapped = false
            _state.update { s ->
                swapped = s.navigating && s.route === base
                if (swapped) s.copy(route = next) else s
            }
            if (!swapped) return false
            planRoute = next
            if (progressRoute === base) progressRoute = next
            if (skipHoldRoute === base) skipHoldRoute = next
            if (marksHeldOn === base) marksHeldOn = next
        }
        if (partRetryOn === base) partRetryOn = next
        if (partWaitsFor === base) partWaitsFor = next
        // The same route for the re-check budgets too: each copy began the degraded route's fast
        // heal and the stand-in's waits again, so a route copied at every re-check never ran out.
        if (degradedRouteRef === base) degradedRouteRef = next
        if (standInTurnWaitsFor === base) standInTurnWaitsFor = next
        return true
    }

    fun start(
        route: Route,
        destination: LatLng,
        destinationLabel: String = "",
        voiceEngine: String? = null,
        stops: List<NavStop> = emptyList(),
        mode: TravelMode = TravelMode.DRIVE,
        destinationAddress: String = "",
        from: LatLng? = null,
        fromCourseDeg: Double? = null,
        addressAt: LatLng? = null,
        // The accuracy of the fix [route] was planned from, in meters: infinite for no usable fix
        // (a stale dot), null for a start at a chosen place, a simulated position or an unknown
        // accuracy. A poor one holds the drive's voice until a good fix places the car (PoorStart).
        originAccuracyM: Double? = null,
        // The routes the picker had on offer: the others stay on the map from the start
        // ([LiveAlternates]) instead of from the first re-check.
        offered: List<Route> = emptyList(),
    ) {
        // The arrival says its side whichever router made the route (NavEngine.withArrivalSide).
        @Suppress("NAME_SHADOWING") val route = NavEngine.withArrivalSide(route, destination, addressAt)
        this.destination = destination
        app.vela.core.data.DestinationPlaces.driveOver()
        keepDriveEnd(route)
        this.addressAt = addressAt
        this.mode = mode
        walkStartPending = mode == TravelMode.WALK && WalkDials.startPass()
        plannedWayName = null
        sessionGen += 1               // orphan any in-flight reroute/recheck from a previous session
        rerouteJob?.cancel()
        lateJob?.cancel()
        pendingLatchClear.set(false)  // a stale clear from the previous session must not leak in
        // Nor the last drive's failed offline reroute: its "No signal" showed on the new drive's
        // card until the car had moved along the new route.
        noSignalReroute = false
        backCum = null
        // A new drive starts lean: the previous drive's bad patch of coverage says nothing about
        // this one, and inheriting its streak would send the first reroute straight to the ladder.
        rerouteFailStreak = 0
        rerouteDeadlineMs = REROUTE_FETCH_TIMEOUT_MS
        // Nor do the last drive's reroute timers: a cooldown from it would skip this start's replan.
        rerouteStartedMs = 0L; lastRerouteAdoptMs = 0L; lastRerouteSpokeMs = 0L
        quietStart = false
        quietFromDrive = false
        fixesSinceStart = 0
        quietReplanned = false
        startNeverOnRoute = mode == TravelMode.DRIVE
        startedAt = null
        openPending = false
        poorStart = mode == TravelMode.DRIVE && !replayMode && !app.vela.core.data.TrackRide.isTrack(route) && PoorStart.poor(originAccuracyM)
        poorOriginM = originAccuracyM ?: Double.NaN
        poorAsks = 0
        poorNoted = false
        // The last drive's road and course say nothing about this one.
        synchronized(trackLock) { track.clear() }
        movingCourse = null; movingCourseAt = null; lastAdoptQuick = false
        // Nor do the last drive's held stretches or its crawl.
        trafficHold.reset(); slowNow = false
        dismissedFasterKey = 0L
        dismissedFasterSaving = 0.0
        etaScale = 1.0
        synchronized(stopLock) {
            this.stops = stops
            this.stopMarks = NavEngine.stopMarks(route, stops.map { it.location })
            this.passedStops = 0
            this.planRoute = route
            // Measured on this route just now: nothing is held for a stops edit.
            marksHeldOn = null
            markedPins.clear()
        }
        logRouteFigures("start", route)
        voice.init(voiceEngine)
        // A drive that starts on a stand-in route (planned on the phone's router because the
        // network failed while the route was fetched, as on leaving home Wi-Fi) asks again on its
        // first fix: the network is usually back by the time Start is tapped, and the fast-heal
        // wait kept Google's route away for 20 s (a real drive, 2026-11-20).
        lastRecheckMs = if (RouteHeal.degraded(route, mode)) 0L else SystemClock.elapsedRealtime()
        standInRetryAtMs = 0L
        tripStartMs = SystemClock.elapsedRealtime()
        synchronized(walkAway) { walkAway.reset() }
        _walkWatch.value = false
        // Google's markup gives "Head toward F St"; add the cardinal so guidance
        // says "Head east on F St" like Google's own voice.
        val first = Heading.withCardinal(route.maneuvers.firstOrNull()?.instruction.orEmpty(), route.polyline)
        // Seed the first turn's approach distance so the banner doesn't read "0 ft" (with
        // every distance gate momentarily open) until the first fix: the DEPART maneuver's
        // after-distance IS the distance to the first real turn.
        val seedNav = NavState(
            distanceToNextManeuver = route.maneuvers.firstOrNull()?.distanceMeters ?: 0.0,
            // Seed the trip totals so the ETA card reads the full route time/distance BEFORE the
            // first fix. The engine overwrites these per-fix, but until then a 0 here rendered
            // "<1 min / 10 ft" (worst while "Searching for GPS" holds off the first fix).
            remainingDistance = route.distanceMeters,
            remainingDuration = route.durationInTrafficSeconds ?: route.durationSeconds,
            // A drive started at a standstill may say its first road's "Continue on X for N" once
            // it is rolling (NavEngine.startContinueLine); a start already rolling does not.
            startContinue = !app.vela.core.data.TrackRide.isTrack(route),
            // A drive started off its line (a parking lot) is not rerouted until it has reached
            // the route or gone another way (StartJoin). The first fix on the line clears it.
            joinPending = mode == TravelMode.DRIVE && !app.vela.core.data.TrackRide.isTrack(route),
        )
        // The opener ([openerFor]) is the first thing the voice says on every drive, so it honors
        // the spoken-street-names switch too (issue #596). The BANNER keeps `first`: the switch is
        // about what is read aloud, never about what is shown.
        _state.value = State(
            navigating = true,
            route = route,
            nav = seedNav,
            nextStop = synchronized(stopLock) { nextStop(route, this.stops, stopMarks, passedStops, seedNav) },
            maneuverText = first,
            remainingDistance = route.distanceMeters,
            remainingDuration = route.durationInTrafficSeconds ?: route.durationSeconds,
            destinationLabel = destinationLabel,
            destinationAddress = destinationAddress,
            tripDistanceMeters = route.distanceMeters,
            alternates = othersOf(offered, route, LiveAlternates.etaS(route), null, stops, destination),
        )
        altLine = route.polyline
        altStep = -1
        // speakOpener (not speak): briefly hold the opener until the first road's real romanized name
        // has loaded from the map tiles, so a foreign street isn't read as an ICU skeleton at T=0 while
        // the nav-zoom tiles are still loading (issue #184). Falls through to speaking after a short cap.
        // A GPX track ride (TrackRide) says its opener on the first fix, which tells whether the
        // rider is on the line (TrackGuide): "Route started" and the first step, or "Go to the
        // start of the route". It is never planned again from where it starts.
        trackGuide = TrackGuide.State()
        val track = app.vela.core.data.TrackRide.isTrack(route)
        // Go pressed away from the route (planned before the car moved off, or from a stale fix): plan
        // again from here before saying anything, the way Google's Start does, instead of opening
        // on the old line and saying "Rerouting" a few seconds in.
        val away = !track && from != null && !replayMode && route.polyline.size >= 2 &&
            RouteProjection.alongMeters(route.polyline, RouteProjection.cumulative(route.polyline), from, START_REPLAN_M) == null
        if (away) {
            quietStart = true
            note("start: the car is over ${START_REPLAN_M.toInt()} m from the route, planning again from here")
            reroute(from!!, fromCourseDeg)
        } else if (poorStart) {
            // Planned from a poor fix (PoorStart): the route may start a street away. Nothing is said
            // until a good fix places the car ([poorAct]).
            diag.record("nav", "start: planned from ${PoorStart.originWords(poorOriginM)}, nothing said until a good fix")
        } else if (!track) {
            // Already rolling along the route: "Continue on X", or nothing when the departure names
            // no road, as Google does; "Starting navigation. Start your route" said at speed read
            // as being told to start what the car was already doing.
            val rolling = rollingOpener(route, from, fromCourseDeg, lastImperial)
            val opener = if (rolling == null) openerFor(route) else {
                note("start: already going the route's way")
                _state.update { s -> s.copy(nav = s.nav.copy(startContinue = false)) }
                rolling.takeIf { it.isNotEmpty() }
            }
            if (opener != null) voice.speakOpener(opener) else openPending = mode == TravelMode.DRIVE
        }
        diag.record(
            "nav",
            "start → ${destinationLabel.ifBlank { "destination" }} " +
                "(${route.distanceMeters?.toInt()} m, ${route.maneuvers.size} steps, " +
                "ETA ${route.durationInTrafficSeconds ?: route.durationSeconds}s)",
        )
    }

    /** A drive's own replan's opener, for a car not rolling along [route]: its first instruction
     *  with its compass heading, without the start phrase the drive already said; in English none
     *  when the first spoken step is near, as Google's. */
    private fun replanOpener(route: Route): String? {
        val first = Heading.withCardinal(route.maneuvers.firstOrNull()?.spokenInstruction().orEmpty(), route.polyline).ifBlank { return null }
        val near = (NavEngine.firstSpokenM(route) ?: Double.MAX_VALUE) < NavEngine.CONTINUE_MIN_M
        return if (near && app.vela.core.i18n.NavStringsRegistry.current().openerNearStep(first) == null) null else first
    }

    /** The line [start] opens a drive of [route] with: the start phrase and the first instruction,
     *  with its compass heading and the spoken-street-names switch applied. */
    fun openerFor(route: Route, imperial: Boolean = false): String? {
        if (app.vela.core.data.TrackRide.isTrack(route)) return trackStartLine(route, 0, 0.0, imperial).text
        val first = Heading.withCardinal(route.maneuvers.firstOrNull()?.spokenInstruction().orEmpty(), route.polyline)
        val words = app.vela.core.i18n.NavStringsRegistry.current()
        // A drive whose first spoken step comes before its "Continue for" line could: Google says
        // no "Head west on" there, and its first words are that step's own line.
        val near = mode == TravelMode.DRIVE && (NavEngine.firstSpokenM(route) ?: Double.MAX_VALUE) < NavEngine.CONTINUE_MIN_M
        return if (near) words.openerNearStep(first) else words.startNav(first)
    }

    /**
     * The opener for a drive started while the car is already going along [route]: on the line
     * near [from] and within [START_ROLLING_DEG] of its way ([courseDeg] is passed only while
     * moving). "Continue on X" for the road the departure names, empty when it names none (the
     * first turn's own prompt comes when it is due). Null when the car is not rolling along it.
     */
    internal fun rollingOpener(route: Route, from: LatLng?, courseDeg: Double?, imperial: Boolean): String? {
        if (from == null || courseDeg == null || mode != TravelMode.DRIVE) return null
        val path = route.polyline
        if (path.size < 2) return null
        val cum = RouteProjection.cumulative(path)
        val along = RouteProjection.alongMeters(path, cum, from, START_ROLLING_M) ?: return null
        val a = RouteProjection.pointAt(path, cum, along)
        val b = RouteProjection.pointAt(path, cum, (along + 15.0).coerceAtMost(cum.last()))
        if (a.distanceTo(b) < 1.0) return null
        if (kotlin.math.abs(RouteCorners.signedDelta(RouteCorners.bearing(a, b), courseDeg)) > START_ROLLING_DEG) return null
        val dep = route.maneuvers.firstOrNull()?.takeIf { it.type == ManeuverType.DEPART } ?: return null
        val road = (dep.road ?: dep.ref)?.takeIf { SpokenRoadNames.enabled && it.isNotBlank() } ?: return ""
        return app.vela.core.i18n.NavStringsRegistry.current().continueOn(road)
    }

    /** A track ride's start line, and the turn it announced ([step], -1 for none) at [toStepM]. */
    private class StartLine(val text: String, val step: Int = -1, val toStepM: Double = 0.0)

    /** "Route started" and what comes next on a track ride, from step [stepIndex] that is
     *  [toStepM] ahead: a departure that names its road is said with its heading ("Head east on
     *  X"); a bare one ("Start your route") is skipped for the turn after it, with its distance. */
    private fun trackStartLine(route: Route, stepIndex: Int, toStepM: Double, imperial: Boolean): StartLine {
        val words = app.vela.core.i18n.NavStringsRegistry.current()
        val ms = route.maneuvers
        val here = ms.getOrNull(stepIndex) ?: return StartLine(words.trackStarted())
        if (here.type == ManeuverType.DEPART && here.road != null) {
            return StartLine("${words.trackStarted()} ${Heading.withCardinal(here.spokenInstruction(), route.polyline)}")
        }
        val (k, toK) = if (here.type == ManeuverType.DEPART) (stepIndex + 1) to (toStepM + here.distanceMeters) else stepIndex to toStepM
        val turn = ms.getOrNull(k)
        if (turn == null || turn.type == ManeuverType.ARRIVE) return StartLine(words.trackStarted())
        return StartLine("${words.trackStarted()} ${words.inThen(words.spokenDistance(toK, imperial), turn.spokenInstruction())}", k, toK)
    }

    /** Prepare the first lines of a drive of [route] while it is only being previewed: the opener
     *  and the first turns' prompts at starting speed ([NavEngine.startPrompts]), so Start plays them
     *  without synthesizing while the camera flies in to the driving view. */
    fun prepareStart(route: Route, imperial: Boolean, onDone: () -> Unit = {}) {
        if (_state.value.navigating || route.maneuvers.isEmpty()) { onDone(); return }
        // In speaking order, so a start that cannot wait for all of them has the first ones.
        val lines = listOfNotNull(openerFor(route, imperial)) + NavEngine.startPrompts(route, imperial, trackRide = shortBands(route), cornerQuiet = mode == TravelMode.DRIVE) +
            listOfNotNull(app.vela.core.i18n.NavStringsRegistry.current().toTrackStart().takeIf { app.vela.core.data.TrackRide.isTrack(route) })
        val left = java.util.concurrent.atomic.AtomicInteger(lines.size)
        lines.forEach { voice.prepare(it) { if (left.decrementAndGet() == 0) onDone() } }
    }

    /**
     * Get the next lines ready while the road is quiet (2026-10-04): the turn in hand and the one
     * after, at the current speed's distances ([NavEngine.upcomingPrompts]). Asked again when the
     * turn, what has been said for it, or a distance band changes, and after every spoken line,
     * because speaking drops the voice's queued preparation. The voice keeps a line it already
     * has, so asking twice costs nothing.
     */
    private var prewarmKey: String? = null
    private fun prewarmPrompts(route: Route, nav: NavState, speedMps: Double, imperial: Boolean, spoke: Boolean) {
        if (nav.arrived || nav.offRoute) return
        val far = kotlin.math.round(speedMps * 35.0 / 50.0).toInt()
        val near = kotlin.math.round(speedMps * 10.0 / 50.0).toInt()
        // A quiet step in hand: the lines to come are the next step's, which the engine looks at
        // past it (NavState.aheadStep).
        val from = if (nav.aheadStep > nav.stepIndex) nav.aheadStep else nav.stepIndex
        val said = if (from != nav.stepIndex) nav.aheadSpoken else nav.spoken
        val toTurn = nav.distanceToNextManeuver + if (from != nav.stepIndex) NavEngine.gapAlong(route, nav.stepIndex, from) else 0.0
        // The far band the engine holds for this step while the car slows (NavState.farHeldM).
        val held = if (nav.farHeldStep == from) nav.farHeldM else 0.0
        val key = "${System.identityHashCode(route)}|$from|$said|$far|$near|${held.toInt()}|${nav.earlySaidStep}"
        if (key == prewarmKey && !spoke) return
        prewarmKey = key
        // After the events below are spoken: speak() runs first on the same worker.
        val lines = NavEngine.upcomingPrompts(route, from, said, speedMps, imperial, trackRide = shortBands(route), toTurnM = toTurn, chainedStep = nav.chainedStep, chainedStepBands = nav.chainedBands, cornerQuiet = mode == TravelMode.DRIVE, heldFarM = held, earlySaidStep = nav.earlySaidStep)
        // Then "Rerouting" and the distance clauses, kept for the drive (SpokenPieces).
        scope.launch { voice.prepareAll(lines, SpokenPieces.forDrive(imperial)) }
    }

    fun stop() {
        RoutingPrefs.clearTrip() // "Avoid tolls this trip" and the Drive options' choices end with the drive
        quietStart = false
        quietFromDrive = false
        poorStart = false
        openPending = false
        synchronized(walkAway) { walkAway.reset() }
        _walkWatch.value = false
        // A reroute canceled here ends without its own FAILED/adopted line, which made an export
        // read as one attempt hanging for minutes (issue #557). Say so.
        if (rerouteJob?.isActive == true) {
            diag.record("nav", "nav ended with a reroute in flight for ${SystemClock.elapsedRealtime() - rerouteStartedMs} ms")
        } else if (_state.value.navigating) {
            diag.record("nav", "nav ended")
        }
        sessionGen += 1 // orphan in-flight reroute/recheck — a late completion must not resurrect this session
        recheckJob?.cancel()
        rerouteJob?.cancel()
        lateJob?.cancel()
        pendingLatchClear.set(false)
        noSignalReroute = false
        backCum = null
        rerouteFailStreak = 0
        rerouteDeadlineMs = REROUTE_FETCH_TIMEOUT_MS
        voice.stop()
        destination = null
        app.vela.core.data.DestinationPlaces.driveOver()
        synchronized(stopLock) { stops = emptyList(); stopMarks = emptyList(); passedStops = 0; planRoute = null; markedPins.clear() }
        _state.value = State()
    }

    /** In-nav "search along route" pick: [stop] becomes the NEXT stop and the drive replans
     *  through it from [loc]. Same fetch shape as [reroute] minus the deviation bookkeeping -
     *  this reroute is USER-ORDERED, so no back-on-course discard, no cooldown, and it cancels
     *  any in-flight deviation reroute (the user's plan supersedes it). The stop joins the plan
     *  IMMEDIATELY (marks null until the new route lands), so even a failed fetch keeps it -
     *  the next reroute/recheck routes through it once the network recovers. */
    /** Add [stop] to the drive: after the stops still ahead with [atEnd] (the phone, where the
     *  stops editor can drag it into place), else before them as the next stop (the car, which
     *  has no editor). */
    fun addStop(stop: NavStop, loc: LatLng, atEnd: Boolean) {
        // VISIBLE stops only: setStops puts the silent detour vias back itself (withSilentVias), so
        // passing them here routed through every detour point twice.
        val remaining = synchronized(stopLock) { stops.drop(passedStops).filter { !it.silent } }
        // The count, not the label: the note goes into the trip file.
        setStops(if (atEnd) remaining + stop else listOf(stop) + remaining, loc, "add stop mid-nav, ${if (atEnd) "last" else "next"} of ${remaining.size + 1}", "stop-added")
    }

    /** [visible] (an edited stop list from the UI, which never sees silent stops) with the silent
     *  detour vias still ahead put back in, each where it falls along the current plan route
     *  relative to the visible stops (a visible stop not on that route keeps its list position).
     *  Without this the first stops edit of a drive silently threw the camera detour away. */
    private fun withSilentVias(visible: List<NavStop>): List<NavStop> {
        val (silent, plan) = synchronized(stopLock) { stops.drop(passedStops).filter { it.silent } to planRoute }
        if (silent.isEmpty()) return visible
        if (plan == null) return visible + silent
        val vMarks = NavEngine.stopMarks(plan, visible.map { it.location })
        val sMarks = NavEngine.stopMarks(plan, silent.map { it.location })
        val vias = silent.indices.mapNotNull { i -> sMarks[i]?.let { it to silent[i] } }
        return CameraDetour.mergeOrdered(visible.indices.map { i -> vMarks[i] to visible[i] }, vias)
    }

    /** The step list's Drive options changed what this drive avoids (issue #1121): one replan from
     *  [loc] through the stops still ahead, the user-ordered replan of a stops edit, which the
     *  fetch's avoid flags (RoutingPrefs) then shape. [rank] orders the router's answers before the
     *  first drivable one is taken (the cameras rule); null keeps the router's order. [keepVias]
     *  false drops the silent camera-detour vias still ahead. */
    fun replanForOptions(loc: LatLng, reason: String, rank: ((List<Route>) -> List<Route>)?, keepVias: Boolean) =
        setStops(remainingStops(), loc, reason, "options-changed", rank, keepVias)

    /** The stops still ahead on the drive, in order (the ones already passed are dropped). The
     *  VISIBLE ones: a silent detour via is routed through but is not a stop to anyone. */
    fun remainingStops(): List<NavStop> = synchronized(stopLock) { stops.drop(passedStops).filter { !it.silent } }

    /** Every stop still ahead, the silent ones too, in order: what a drive resumed after its
     *  process died routes through ([ResumeStops]). */
    fun stopsAhead(): List<NavStop> = synchronized(stopLock) { stops.drop(passedStops) }

    /** Replace the stops still ahead with [newRemaining] (the stops editor's Done during nav,
     *  issue #402: reorder, remove, add, then ONE replan from [loc]) and replan the drive through
     *  them. The same user-ordered reroute as [addStop]: no cooldown, no back-on-course discard,
     *  and the new list is the plan at once, so even a failed fetch keeps it for the next
     *  reroute/recheck. */
    fun setStops(
        newVisible: List<NavStop>, loc: LatLng, reason: String, swapReason: String = "stops-edited",
        rank: ((List<Route>) -> List<Route>)? = null, keepVias: Boolean = true,
    ) {
        val dest = destination ?: return
        val newRemaining = if (keepVias) withSilentVias(newVisible) else newVisible
        synchronized(stopLock) {
            stops = newRemaining
            stopMarks = List(newRemaining.size) { null } // measured against no route yet: cues hold
            marksHeldOn = planRoute
            passedStops = 0
        }
        // The bar stops naming the old next stop at once; the new one shows when its route lands.
        _state.update { it.copy(nextStop = null) }
        voice.speak(app.vela.core.i18n.NavStringsRegistry.current().rerouting(), interrupt = true)
        note(reason)
        // This replan takes over from a start's quiet replan ([quietStart]), which held every line
        // until it landed and is dropped here, and from a poor start's hold: the drive speaks again.
        quietStart = false
        quietFromDrive = false
        poorStart = false
        val gen = sessionGen
        rerouteJob?.cancel()
        lateJob?.cancel()
        // This replan is the in-flight job the reroute gate will judge: stamped like a reroute,
        // or an off-route fix during it reads the last reroute's start (0 on a drive with none),
        // calls it stuck and starts over. It is asked as a reroute is ([askReroute]): pinned to the
        // car's course, or the one it held when it stopped, with its track behind it and the
        // reroute's budget, so the new route goes the way the car is going and a route that turns
        // it round is weighed as on any reroute. A planning fetch from a two-way road could begin
        // back the way the car came.
        val started = SystemClock.elapsedRealtime()
        val attempt = rerouteAttempt(0)
        rerouteStartedMs = started
        rerouteDeadlineMs = attempt.timeoutMs
        val course = lastBearing ?: heldCourse(loc)
        rerouteJob = scope.launch {
            val fetch = askReroute(loc, dest, newRemaining, attempt.urgent, course, attempt.budgetMs, app.vela.core.data.TurnRoundVerdict(), rank) {
                attempt.timeoutMs - (SystemClock.elapsedRealtime() - started) - REROUTE_NAME_SLACK_MS
            }
            val r = kotlinx.coroutines.withTimeoutOrNull(attempt.timeoutMs) { fetch.await() } ?: run { fetch.cancel(); null }
            if (gen != sessionGen) return@launch
            if (r == null) {
                note("stops reroute FAILED, list kept, next reroute/recheck retries")
                // This job replaced any deviation reroute that was in flight, so if the driver is
                // off the line, only a cleared latch lets the next fix ask again.
                pendingLatchClear.set(true)
                return@launch
            }
            val marks = NavEngine.stopMarks(r, newRemaining.map { it.location })
            synchronized(stopLock) {
                stops = newRemaining
                stopMarks = marks
                passedStops = 0
                planRoute = r
            }
            keepDriveEnd(r)
            lastSwapReason = swapReason
            lastRecheckMs = SystemClock.elapsedRealtime()
            lastRerouteAdoptMs = SystemClock.elapsedRealtime()
            etaScale = 1.0 // the fresh route carries fresh traffic
            // A first turn the car can no longer make shows unsaid and is asked again past it, as
            // on a reroute ([followLate]).
            val lateCar = lastTrustedFix?.takeIf { SystemClock.elapsedRealtime() - lastTrustedFixMs <= TRUSTED_FIX_MAX_AGE_MS }
            val lateSpeed = lastTrustedSpeedMps
            val lateAhead = if (mode == TravelMode.DRIVE && lateCar != null) firstTurnAheadM(r, lateCar) else null
            val late = turnOutOfReach(lateAhead, lateSpeed)
            if (late) note("stops reroute: its first turn is ${lateAhead!!.toInt()} m ahead at ${lateSpeed.toInt()} m/s, shown unsaid, asking again past it")
            _state.update {
                it.copy(
                    route = r,
                    nav = lateQuiet(NavState(
                        distanceToNextManeuver = r.maneuvers.firstOrNull()?.distanceMeters ?: 0.0,
                        remainingDistance = r.distanceMeters,
                        remainingDuration = r.durationInTrafficSeconds ?: r.durationSeconds,
                        startContinue = !app.vela.core.data.TrackRide.isTrack(r),
                    ), r, late),
                    maneuverText = r.maneuvers.firstOrNull()?.instruction.orEmpty(),
                    remainingDistance = r.distanceMeters,
                    remainingDuration = r.durationInTrafficSeconds ?: r.durationSeconds,
                    fasterRoute = null,
                    nextStop = seededNextStop(r, r.durationInTrafficSeconds ?: r.durationSeconds),
                )
            }
            if (late) followLate(r, lateAhead!!, lateSpeed, gen, dest, newRemaining, course)
        }
    }

    /** A simulated drive's fix (`DemoTrace`), steered as a live GPS fix is: with its accuracy and,
     *  while it moves, its course. Without the course a stops edit or a reroute during a demo was
     *  asked with no heading and could plan a U-turn. */
    fun onSimulatedFix(loc: LatLng, imperial: Boolean, speedMps: Float, bearingDeg: Float, accuracyM: Float) =
        onLocation(loc, imperial, speedMps.toDouble(), accuracyM.toDouble(), bearingDeg.toDouble().takeIf { speedMps > SIM_COURSE_MIN_MPS })

    fun onLocation(
        loc: LatLng, imperial: Boolean = false, speedMps: Double? = null, accuracyM: Double? = null, bearingDeg: Double? = null,
        // False when [loc] is not this fix's own position: a dead-reckoned point, or the position
        // filter's model for a fix it refused. Such a point steers the drive but never starts a recheck.
        fromFix: Boolean = true,
    ) {
        val s = _state.value
        val route = s.route ?: return
        if (!s.navigating || s.arrived) return
        // PAUSED: remember where we are (resume needs it) and do nothing else. Returning before
        // the engine is what makes the hold total - events are what speak, reroute, count stops
        // and arrive, and they are all downstream of this call.
        lastLoc = loc
        lastImperial = imperial
        lastBearing = departCourse(bearingDeg, speedMps, accuracyM)
        lastBearing?.let { movingCourse = it; movingCourseAt = loc }
        val trusted = fromFix && (accuracyM == null || accuracyM <= RECHECK_MAX_ACC_M)
        if (trusted) {
            lastTrustedFix = loc; lastTrustedFixMs = SystemClock.elapsedRealtime(); lastTrustedSpeedMps = speedMps ?: 0.0
            synchronized(trackLock) {
                if (track.isEmpty() || track.last().distanceTo(loc) >= TRACK_STEP_M) {
                    track.addLast(loc)
                    var len = 0.0
                    for (i in track.size - 1 downTo 1) len += track.elementAt(i).distanceTo(track.elementAt(i - 1))
                    while (track.size > 2 && len > TRACK_KEEP_M) {
                        len -= track.elementAt(0).distanceTo(track.elementAt(1))
                        track.removeFirst()
                    }
                }
            }
        }
        if (s.paused) {
            // Whatever is driven during the hold was driven: the first fix after it is not a jump.
            synchronized(stopLock) { progressRoute = null }
            maybeAutoResume(loc, route, speedMps, accuracyM, bearingDeg)
            return
        }

        // Consume a failed-reroute latch clear HERE, on the location thread, so the engine
        // computes FROM the cleared state (4 more deviated fixes → natural retry) — clearing it
        // from the reroute coroutine raced this frame's state write and could be silently undone.
        // The car stays off the route while the hits rebuild (NavState.retryReroute): the card
        // keeps "Rerouting" and the old route's lines stay muted until the retry asks.
        val latched = if (pendingLatchClear.compareAndSet(true, false)) {
            s.nav.copy(offRouteHits = 0, retryReroute = s.nav.offRoute)
        } else {
            s.nav
        }
        // A walk's first fix: the turns the walker already stands past are passed without a word
        // (NavEngine.passedAtStart, switch `walkStartPass`).
        val nav = if (!walkStartPending) latched else {
            walkStartPending = false
            NavEngine.passedAtStart(route, latched, loc, NavEngine.offRouteCorridor(mode, accuracyM), WalkDials.startPassM(), WalkDials.startPassMinM())
                .also { if (it !== latched) note("start: the walker is past ${it.stepIndex - maxOf(1, latched.stepIndex)} turn(s), passed without a word") }
        }
        // "Stationary" is mode-relative: 2 m/s is parked for a car but faster than most walkers.
        val movingFloor = when (mode) {
            TravelMode.WALK -> 0.6
            TravelMode.BICYCLE -> 1.0
            else -> 2.0
        }
        // Off-route corridor is accuracy-scaled AND mode-relative: it widens with the GPS fix's own
        // reported accuracy (tight when clean, wide when noisy - like OsmAnd), and foot/bike ride
        // tighter than driving because the path is narrow. See NavEngine.offRouteCorridor.
        val offRoute = NavEngine.offRouteCorridor(mode, accuracyM)
        val farOff = NavEngine.farOffDistance(mode, offRoute)
        // The stop the drive is heading for, so the engine can say it is coming. Only while the
        // marks were measured on this very route (planRoute).
        val stopAhead = synchronized(stopLock) { if (route === planRoute) stopAheadFor(route, nav.traveledM) else null }
        // The course counts against the route only from a fix that can tell it (NavEngine.HEADING_*),
        // and a reroute pins its departure to it only then ([departCourse]).
        val course = bearingDeg.takeIf { accuracyM == null || accuracyM <= NavEngine.HEADING_MAX_ACC_M }
        val departCourse = lastBearing
        val (engineNext, engineEvents) = NavEngine.update(route, nav, loc, imperial, speedMps, movingFloor, offRoute, farOff, course, stopAhead, headingMinMps(),
            trackRide = shortBands(route), cornerQuiet = mode == TravelMode.DRIVE,
            headingRule = !(mode == TravelMode.WALK && WalkDials.distanceOnly()), accuracyM = accuracyM)
        if (fixesSinceStart == 0) startedAt = loc
        fixesSinceStart++
        // Beside the line on its way out of a lot is not on it yet, however wide the corridor.
        if (engineNext.onRouteStreak >= 1 && !engineNext.joinPending) startNeverOnRoute = false
        // A drive started off its line (StartJoin): when that began, and how it ended.
        if (nav.joinPending && nav.joinFixes == 0 && engineNext.joinPending) {
            note("start: off the route's line, no reroute until the car reaches it")
        } else if (nav.joinPending && nav.joinFixes > 0 && !engineNext.joinPending) {
            note(if (perpendicularToRouteM(route, loc) <= StartJoin.joinM()) "start: on the route's line, off-route rules on" else "start: away from the route's line, off-route rules on")
        }
        // A route planned from a poor fix (PoorStart): what this fix says about where the car is.
        // Until a good fix opens the route, or while the replan one asked is out, nothing is said
        // and nothing is marked said, so the lines come once the hold ends.
        val poor = poorVerdict(route, loc, accuracyM)
        val holding = poorStart && poor?.first != PoorStart.Verdict.ON_LINE && poor?.first != PoorStart.Verdict.NO_GOOD_FIX
        // A track ride (TrackRide) away from its line (TrackGuide.away): the engine still counts
        // from the track's start (or the last point reached), so its turns and distances are not
        // the rider's. The banner says to go to the start, or back to the route, with the distance
        // to it, and the turn prompts wait: they are dropped unsaid, so the first one is still
        // spoken on reaching the line. On the line the field is cleared, since the engine carries
        // the state it was given forward.
        var trackSay: TrackGuide.Say? = null
        val toTrackM = if (!app.vela.core.data.TrackRide.isTrack(route)) -1.0 else {
            val off = perpendicularToRouteM(route, loc)
            val (g, say) = TrackGuide.next(trackGuide, off <= offRoute)
            trackGuide = g; trackSay = say
            when (g.phase) {
                TrackGuide.Phase.TO_START -> loc.distanceTo(route.polyline.first())
                TrackGuide.Phase.OFF -> off
                else -> -1.0
            }
        }
        var next = if (toTrackM < 0) engineNext.copy(toTrackM = -1.0) else engineNext.copy(
            toTrackM = toTrackM, spoken = nav.spoken, chainedStep = nav.chainedStep, chainedBands = nav.chainedBands,
        )
        if (holding) next = PoorStart.unsaid(nav, next)
        // The fix the route starts on says one line: "Route started" and the engine's own prompt
        // for this fix, else the next step with its distance. Said apart, a near turn's prompt
        // (which interrupts) came out before "Route started".
        val starting = trackSay == TrackGuide.Say.STARTED || trackSay == TrackGuide.Say.STARTED_HERE
        val startLine = if (!starting) null else {
            val engineLines = engineEvents.filterIsInstance<NavEvent.Speak>().map { it.text }
            if (engineLines.isNotEmpty()) "${app.vela.core.i18n.NavStringsRegistry.current().trackStarted()} ${engineLines.joinToString(" ")}"
            else {
                // The engine said nothing here (it is silent on the departure step, which a drive
                // begun on the track is still on), so the line names the turn itself. The bands that
                // turn is already inside are recorded as said, as the engine records its own: left
                // unmarked, the engine said "In 30 meters, turn left" again on the next fix.
                val line = trackStartLine(route, next.stepIndex, next.distanceToNextManeuver, imperial)
                if (line.step >= 0) {
                    val said = NavEngine.bandsWithin(line.toStepM, speedMps ?: 0.0, trackRide = true)
                    next = if (line.step == next.stepIndex) next.copy(spoken = next.spoken + said)
                    else next.copy(chainedStep = line.step, chainedBands = said)
                }
                line.text
            }
        }
        // A drive whose start said nothing: on its first fix, the first step with its distance when
        // its own line is not due soon ([NavEngine.openingStepLine]), counted as that step's first line.
        var openEvents: List<NavEvent> = emptyList()
        if (openPending) {
            openPending = false
            if (toTrackM < 0 && engineEvents.none { it is NavEvent.Speak }) {
                NavEngine.openingStepLine(route, next.traveledM, speedMps ?: 0.0, imperial)?.let { (line, k) ->
                    openEvents = listOf(NavEvent.Speak(line))
                    next = if (k == next.stepIndex) next.copy(spoken = next.spoken + 0)
                    else next.copy(chainedStep = k, chainedBands = setOf(0))
                    note("start: the first step said with its distance")
                }
            }
        }
        val events = openEvents + when {
            toTrackM >= 0 -> engineEvents.filter { it !is NavEvent.Speak && it !is NavEvent.Haptic }
            starting -> engineEvents.filter { it !is NavEvent.Speak }
            else -> engineEvents
        }
        val maneuver = route.maneuvers.getOrNull(next.stepIndex)
        // The figures to the next stop, measured on this fix's progress. Only while the marks were
        // measured on this very route (planRoute): against another route they mean nothing.
        val scale = etaScale
        val toStop = synchronized(stopLock) { if (route === planRoute) nextStop(route, stops, stopMarks, passedStops, next, scale, planRoute !== marksHeldOn) else null }
        // Off the route with no signal and no way back planned: where the route is, for the banner.
        // Cleared by a real return to the line, not by the off-route latch a failed reroute lets
        // go so it can ask again.
        if (!offline || next.onRouteStreak >= BACK_ON_COURSE_HITS) noSignalReroute = false
        val back = if (noSignalReroute) {
            val cum = backCum?.takeIf { it.first === route.polyline }?.second
                ?: RouteProjection.cumulative(route.polyline).also { backCum = route.polyline to it }
            BackToRoute.of(route.polyline, cum, loc, course ?: lastBearing, next.traveledM - BACK_TO_ROUTE_BEHIND_M)
        } else null
        // Guard the write on route IDENTITY: a reroute/faster-route can swap route+NavState while
        // this update was computing on the OLD route — writing `next` (old-route traveledM /
        // stepIndex) onto the fresh route corrupted progress and could false-arrive right after
        // a reroute. Same pattern announceStopsPassed already uses; drop the stale frame whole.
        var applied = false
        _state.update {
            if (it.route !== route) it else {
                applied = true
                // The live-traffic ETA calibration (etaScale, set by the recheck) applies to the
                // PUBLISHED remaining time only - the engine's own value stays pristine (it never
                // reads it back; it recomputes from the route's step durations each fix).
                // A track ride (TrackRide) is never off route in the rerouting sense: away from the
                // line the latch is dropped before it is published, so no "Rerouting" shows and
                // guidance picks up when the rider reaches the line.
                val shown = if (next.offRoute && app.vela.core.data.TrackRide.isTrack(route)) next.copy(offRoute = false) else next
                val scaledNav = (if (scale == 1.0) shown else shown.copy(remainingDuration = shown.remainingDuration * scale))
                    .copy(backToRoute = back)
                it.copy(
                    nav = scaledNav,
                    maneuverText = when {
                        toTrackM < 0 -> maneuver?.instruction.orEmpty()
                        trackGuide.phase == TrackGuide.Phase.TO_START -> app.vela.core.i18n.NavStringsRegistry.current().toTrackStart()
                        else -> app.vela.core.i18n.NavStringsRegistry.current().backToTrack()
                    },
                    remainingDistance = next.remainingDistance,
                    remainingDuration = scaledNav.remainingDuration,
                    nextStop = toStop,
                )
            }
        }
        if (!applied) return
        // Before this fix's lines: a route the good fix places the car on opens first.
        poor?.let { (verdict, off) -> poorAct(route, loc, verdict, off, departCourse, engineSpoke = events.any { it is NavEvent.Speak }) }
        trackSay?.let { sayTrack(it, startLine) }
        // The stop just reached is said BEFORE this fix's turn lines: passing the mark and
        // coming within the next turn's announcing distance can land on one fix, and
        // "In 300 feet, turn left" before "You've reached the co-op" had them backwards. Not
        // before a line that interrupts (the turn itself, the arrival): that flushes the queue,
        // and the stop line would go unheard, so it follows such a line instead.
        // A jump past the next stop is a skip, not an arrival: hold the stops and reroute through
        // them (again each fix until a new route lands; the reroute gate paces the requests).
        // A SILENT stop is different. It is a point a saved route or a camera detour was built
        // through, not somewhere the driver asked to go: driving past the stretch it is on and
        // rejoining the route means that stretch was declined, so it counts as passed.
        val skipped = synchronized(stopLock) {
            val prev = if (route === progressRoute) progressM else null
            val nowMs = SystemClock.elapsedRealtime()
            // Only a jump no car makes is a skip. Progress that crossed the stop over a GPS gap
            // (a garage at the stop, a tunnel) was driven, however far it moved in one fix.
            val tooFast = prev != null && (next.traveledM - prev) / ((nowMs - progressAtMs) / 1000.0).coerceAtLeast(0.5) > STOP_SKIP_SPEED_MPS
            progressRoute = route
            progressM = next.traveledM
            progressAtMs = nowMs
            if (route === planRoute && prev != null && tooFast &&
                NavEngine.stopSkipped(stopMarks, stops.size, passedStops, prev, next.traveledM, STOP_ARRIVE_TOL_M, STOP_SKIP_JUMP_M) &&
                !NavEngine.onlySilentSkipped(stopMarks, stops.map { it.silent }, passedStops, prev, next.traveledM, STOP_ARRIVE_TOL_M)
            ) skipHoldRoute = route
            skipHoldRoute != null && skipHoldRoute === route
        }
        if (skipped) {
            if (!skipNoted) { note("progress jumped past a stop, not counting it: rerouting through the stops"); skipNoted = true }
            if (!replayMode) reroute(loc, departCourse) // replays play recorded swaps back instead
        }
        val interrupting = events.any { it is NavEvent.Speak && it.interrupt }
        if (!skipped) {
            skipNoted = false
            if (!interrupting) announceStopsPassed(route, next.traveledM, loc)
        }
        val spokeNow = events.any { it is NavEvent.Speak }
        events.forEach { ev ->
            when (ev) {
                // A start that is planning again says nothing about the old line.
                // A start that is planning again says nothing about the old line. A replan the drive
                // asked keeps the engine's lines: the engine mutes them itself while off the route,
                // and marks them said when it speaks them, so a car back on the line mid-fetch
                // would lose one.
                // A route planned from a poor fix says nothing until a good fix has placed the car.
                is NavEvent.Speak -> if ((!quietStart || quietFromDrive) && !holding) voice.speak(ev.text, ev.interrupt)
                is NavEvent.Haptic -> if (!silent && (!quietStart || quietFromDrive) && !holding) haptics.cue(ev.type, ev.approaching, mode)
                NavEvent.Arrived -> {
                    note("arrived (trip ${((SystemClock.elapsedRealtime() - tripStartMs) / 1000)}s)")
                    _state.update {
                        it.copy(
                            navigating = false,
                            arrived = true,
                            tripElapsedSeconds = (SystemClock.elapsedRealtime() - tripStartMs) / 1000.0,
                        )
                    }
                }
                NavEvent.RerouteNeeded -> if (!app.vela.core.data.TrackRide.isTrack(route)) {
                    diag.record("nav", "off-route → rerouting from ${loc.lat},${loc.lng} heading ${departCourse?.toInt()}"); onNote?.invoke("off-route -> rerouting, heading ${departCourse?.toInt() ?: "not pinned"}")
                    // Before the car has been on its route, a reroute plans again from it quietly, as a
                    // start away from the route does: no chime, no "Rerouting".
                    // One per start: a car that is still off the route the replan gave it hears the next.
                    // A route planned from a poor fix has said nothing yet: its reroute is quiet too.
                    reroute(loc, departCourse, quiet = poorStart || startNeverOnRoute && !quietReplanned && mode == TravelMode.DRIVE &&
                        fixesSinceStart <= StartJoin.graceFixes() + StartJoin.QUIET_SLACK_FIXES && StartJoin.quietReplan())
                }
            }
        }
        if (!skipped && interrupting) announceStopsPassed(route, next.traveledM, loc)
        if (_state.value.navigating) prewarmPrompts(route, next, speedMps ?: 0.0, imperial, spokeNow)
        if (_state.value.navigating && !_state.value.arrived) updateWalkAway(loc, speedMps)
        // A recheck starts from where the phone is, never from a dead-reckoned or held point, a
        // poor fix, or a fix the engine is already counting as off the line ([recheckFrom]).
        pruneAlternates(loc)
        if (recheckFrom(trusted, next.offRouteHits)) maybeRecheck(loc, next)
    }

    /** The next stop as the engine needs it for its approach cue: its mark, its name, which side
     *  of the road it is on ([NavEngine.stopSide]) and whether the turn before it enters its
     *  parking lot. Called under [stopLock] with [route] === [planRoute]. */
    private fun stopAheadFor(route: Route, traveledM: Double): StopAhead? {
        val i = nextStopIndex(stops.map { it.silent }, stopMarks, passedStops, traveledM)
        if (i < 0) return null
        val mark = stopMarks[i] ?: return null
        val s = stops[i]
        // The step after the stop waits for it (NavEngine's stop first), unless a signed push
        // turns that off.
        val cal = app.vela.core.config.CalibrationStore.latest
        return StopAhead(
            mark, s.label, NavEngine.stopSide(route, s.location, mark), lotTurn(route, mark),
            holdsNext = cal.tune("stopFirst", 1.0) >= 0.5,
            holdGapM = cal.tune("stopFirstGapM", NavEngine.STOP_FIRST_GAP_M).coerceIn(0.0, 1000.0),
        )
    }

    /** One map lookup per route and stop: which of the bare turns before the stop enters its
     *  parking lot ([NavEngine.lotTurnsBefore], [ParkingLotTurn]), checked in the order driven.
     *  It runs in the background and answers -1 (none) until it has looked; a turn is approached
     *  long before its prompt, and the tiles are cached by the map anyway. */
    private class LotLookup(val route: Route, val atM: Double) { @Volatile var lotTurn = -1 }
    @Volatile private var lotLookup: LotLookup? = null

    private fun lotTurn(route: Route, atM: Double): Int {
        lotLookup?.let { if (it.route === route && it.atM == atM) return it.lotTurn }
        val look = LotLookup(route, atM)
        lotLookup = look
        val turns = NavEngine.lotTurnsBefore(route, atM)
        if (turns.isEmpty()) return -1
        scope.launch {
            for ((i, t) in turns.withIndex()) {
                val (k, turnM, _) = t
                val yes = runCatching { kotlinx.coroutines.withTimeoutOrNull(LOT_LOOKUP_TIMEOUT_MS) { ParkingLotTurn.entersLot(route, turnM, atM) } }.getOrNull() == true
                if (yes) { look.lotTurn = k; note("next stop: turn ${i + 1} of ${turns.size} before it enters a parking lot"); break }
            }
        }
        return -1
    }

    // The progress seen on the last fix, for the jump check above (guarded by stopLock).
    private var progressRoute: Route? = null
    private var progressM = 0.0
    private var progressAtMs = 0L
    // The route the marks were cleared on by a stops edit, until the route for the new list lands.
    private var marksHeldOn: Route? = null
    private var skipHoldRoute: Route? = null
    private var skipNoted = false

    /** The next-stop figures for a route the drive has just swapped to (a reroute, a stops edit,
     *  a faster route, a healed one), measured from its start, so the bar is right before the
     *  first fix on it instead of showing the old route's stop for a second. Null unless [route]
     *  is the plan the marks were measured on. */
    private fun seededNextStop(route: Route, tripSeconds: Double): NextStop? = synchronized(stopLock) {
        logRouteFigures("swap", route)
        if (route === planRoute) nextStop(route, stops, stopMarks, passedStops, seedNav(route, tripSeconds), placeUnmarked = planRoute !== marksHeldOn) else null
    }

    /** Counts and seconds only, for a test on a phone: the figures the bar shows come from these.
     *  Every route the drive adopts is logged, at the start and at each swap. */
    private fun logRouteFigures(reason: String, route: Route) = runCatching {
        android.util.Log.i(
            "VelaDirections",
            "route $reason: ${route.source.name}, trip ${route.durationSeconds.toInt()}s typical, " +
                "${route.durationInTrafficSeconds?.toInt()?.let { "${it}s" } ?: "no"} live, " +
                "${route.maneuvers.size} steps summing ${route.maneuvers.sumOf { it.durationSeconds }.toInt()}s" +
                (if (RouteRejoin.joined(route)) ", ${route.made}" else "") +
                (if (route.legTimes.size >= 2) ", legs " + route.legTimes.joinToString(" ") { "${it.typicalSeconds.toInt()}/${it.trafficSeconds?.toInt() ?: "-"}s ${it.distanceMeters.toInt()}m" } else ""),
        )
    }

    /** Per-stop arrival cue: as along-route progress passes each waypoint's mark, announce it once, in
     *  order ("You've reached <stop>"). A stop with no mark (not locatable on the route) is passed
     *  silently once a later stop is ([NavEngine.stopsPassed]); it used to count as passed at once,
     *  which dropped every stop on the first fix after a stops edit. [route] must be the route
     *  [traveledM] was measured on: if a reroute swapped the plan mid-fix, the identity check drops
     *  the stale frame instead of comparing old progress to new marks (which would fire every cue at once). */
    private fun announceStopsPassed(route: Route, traveledM: Double, loc: LatLng) {
        val toSpeak = mutableListOf<String>()
        var passedNow = 0
        var stopCount = 0
        synchronized(stopLock) {
            if (route !== planRoute) return
            val byMarks = NavEngine.stopsPassed(stopMarks, stops.size, passedStops, traveledM, STOP_ARRIVE_TOL_M)
            // A stop whose pin is too far from any road to get a mark (the middle of a mall or a
            // park) is reached by coming near the pin. With no later mark to pass it by, it used
            // to stay ahead for good: every reroute went back to it and no re-check was accepted.
            // Not while the marks are held for a list whose route has not landed, and not for a
            // stop that had a mark on a route of this drive: its pin is on a road, and its mark is
            // null only because a reroute could not fit the stops, so the car passing near it on
            // the way somewhere else had it reached and dropped from the plan.
            stops.forEachIndexed { i, st -> if (stopMarks.getOrNull(i) != null) markedPins += st.location }
            var passed = byMarks
            if (planRoute !== marksHeldOn) {
                while (passed < stops.size && (passed until stops.size).all { stopMarks.getOrNull(it) == null } &&
                    stops[passed].location !in markedPins &&
                    loc.distanceTo(stops[passed].location) <= STOP_NEAR_PIN_M
                ) passed++
            }
            for (i in passedStops until passed) {
                if ((stopMarks.getOrNull(i) != null || i >= byMarks) && !stops[i].silent) toSpeak += stops[i].label
            }
            // Counts only, for a test on a phone: no name, no place.
            if (passed != passedStops) runCatching { android.util.Log.i("VelaDirections", "stops: $passed of ${stops.size} passed") }
            passedStops = passed
            passedNow = passed
            stopCount = stops.size
        }
        toSpeak.forEach { label -> voice.speak(app.vela.core.i18n.NavStringsRegistry.current().reachedStop(label)) }
        // The count, never the stop's name: a note goes into the trip file and out with a share.
        if (toSpeak.isNotEmpty()) note("reached a stop: $passedNow of $stopCount passed")
        // Seen and felt as well as heard (issue #955): a card and a buzz, also with the voice muted.
        // Not while a replay runs through fixes to reach a moment ([silent]).
        if (toSpeak.isNotEmpty() && !silent) {
            haptics.stopReached(mode)
            toSpeak.forEach { label -> onStopReached?.invoke(label) }
        }
    }

    /** Every nav decision the session makes, for the diag ring AND the trip file (`K` lines,
     *  2026-09-13): rechecks offered and rejected, reroute attempts, swaps. The trip used to hold
     *  only the spoken lines and the route blocks, so a bad decision was invisible until the
     *  maneuver lines were read by hand. Never pass a coordinate through here. */
    var onNote: ((String) -> Unit)? = null

    /** The saved route this drive is on, by name, while it is still on it. Set after [start]. */
    @Volatile var plannedWayName: String? = null
    /** The drive left its saved route and is now routed plainly ([plannedWayName] as it was). */
    var onLeftPlannedWay: ((String) -> Unit)? = null
    /** Google's route replaced a stand-in ([RouteHeal.standIn]); the app says so on screen. */
    var onStandInReplaced: (() -> Unit)? = null
    /** A stop on the drive was just reached, with its label (may be blank): once per stop, as the
     *  voice says "You've reached <stop>", and never for a silent via or the destination. Called on
     *  the location thread. The label is a place name: never log it or write it to the trip. */
    var onStopReached: ((String) -> Unit)? = null
    private fun note(msg: String) { diag.record("nav", msg); onNote?.invoke(msg) }

    /**
     * Hold the drive, or let it go again.
     *
     * Pausing keeps the plan and freezes the figures. Resuming does the one thing a driver
     * actually wants after a stop: if we have wandered off the route (a fuel station across the
     * junction, a car park round the back), reroute once from where we are; if we are still on
     * it, just carry on, and say the current instruction so the drive picks back up out loud.
     */
    fun setPaused(on: Boolean) {
        val s = _state.value
        if (!s.navigating || s.paused == on) return
        backOnRouteHits = 0
        autoResumeArmed = false
        if (on) {
            // Nothing in flight may change the route under a paused drive: a reroute asked just
            // before the tap landed a route planned from where the car was, which the car was then
            // "back on" at once, and the drive resumed itself and spoke.
            if (rerouteJob?.isActive == true || lateJob?.isActive == true || recheckJob?.isActive == true) note("pause: dropped the route work in flight")
            // A start still planning again from away from the route ([quietStart]) holds every
            // line until its replan lands; that replan is dropped here, so the hold goes with it,
            // or the drive stayed silent after the resume. A poor start's hold goes too (PoorStart).
            quietStart = false
            quietFromDrive = false
            poorStart = false
            rerouteJob?.cancel()
            lateJob?.cancel()
            recheckJob?.cancel()
        }
        _state.update { it.copy(paused = on) }
        note(if (on) "paused" else "resumed")
        if (on) return
        val route = s.route ?: return
        val loc = lastLoc ?: return
        val off = perpendicularToRouteM(route, loc) > NavEngine.offRouteCorridor(mode, null)
        if (off) {
            note("resumed off the route -> rerouting")
            reroute(loc, lastBearing)
        } else {
            resumeHere(route, loc, lastTrustedSpeedMps)
        }
    }

    /** A drive resuming with the car at [loc]: progress moves there first, then the step ahead is
     *  said. Progress was held where the drive paused, so the line after the hold named the turn it
     *  was paused before, and a turn the car had just made got its near line once progress caught up. */
    private fun resumeHere(route: Route, loc: LatLng, speedMps: Double?) {
        val path = route.polyline
        if (path.size >= 2) {
            val along = NavEngine.projectNearAnchor(path, RouteProjection.cumulative(path), loc, _state.value.nav.traveledM).first
            _state.update { if (it.route !== route) it else it.copy(nav = NavEngine.resumedAt(route, it.nav, along, speedMps)) }
        }
        voice.speak(resumeLine(), interrupt = false)
    }

    /**
     * Rolling away from the stop resumes by itself, because forgetting to un-pause is the obvious
     * way this feature bites: driving on with a frozen banner is worse than never having paused.
     * It takes [AUTO_RESUME_HITS] consecutive fixes that are moving, inside the route corridor and
     * going the route's way (within [AUTO_RESUME_DEG]), so creeping across a forecourt that happens
     * to touch the route, or driving across it, does not count.
     */
    private fun maybeAutoResume(loc: LatLng, route: Route, speedMps: Double?, accuracyM: Double?, bearingDeg: Double?) {
        val movingFloor = when (mode) {
            TravelMode.WALK -> 0.6
            TravelMode.BICYCLE -> 1.0
            else -> 2.0
        }
        val moving = (speedMps ?: 0.0) >= movingFloor
        val onRoute = perpendicularToRouteM(route, loc) <= NavEngine.offRouteCorridor(mode, accuracyM)
        // The stop itself arms it: standing still, or leaving the route. Until one of those
        // happens, a pause holds no matter how long you keep driving down the same road.
        if (!moving || !onRoute) autoResumeArmed = true
        if (!autoResumeArmed) return
        val alongIt = onRoute && bearingDeg != null && routeWayAt(route, loc)?.let { way ->
            kotlin.math.abs(RouteCorners.signedDelta(way, bearingDeg)) <= AUTO_RESUME_DEG
        } == true
        backOnRouteHits = if (moving && alongIt) backOnRouteHits + 1 else 0
        if (backOnRouteHits >= AUTO_RESUME_HITS) {
            backOnRouteHits = 0
            note("auto-resumed: moving and back on the route")
            _state.update { it.copy(paused = false) }
            resumeHere(route, loc, speedMps)
        }
    }

    /** What a resumed drive says: the step ahead with its distance, in its spoken wording (street
     *  names per the spoken-names switch). Said bare, "Make a U-turn" sounded due now when it was
     *  half a mile off. Inside [RESUME_BARE_M] it is said bare, as a turn-now line is. */
    private fun resumeLine(): String {
        val st = _state.value
        val route = st.route ?: return st.maneuverText
        // Past a quiet step (a rename the voice never says), the step after it that speaks.
        val k = NavEngine.resumeStep(route, st.nav.stepIndex, st.nav.aheadStep)
        val m = route.maneuvers.getOrNull(k) ?: return st.maneuverText
        val nav = app.vela.core.i18n.NavStringsRegistry.current()
        // The arrival ahead is said as the approach to it is: its text is the line on arriving
        // ("Vous êtes arrivé à destination"), which with a distance said it had happened.
        val line = if (m.type == ManeuverType.ARRIVE) nav.destinationWillBe(when (m.side) { "left" -> true; "right" -> false; else -> null })
            else m.spokenInstruction()
        val d = st.nav.distanceToNextManeuver + if (k != st.nav.stepIndex) NavEngine.gapAlong(route, st.nav.stepIndex, k) else 0.0
        return if (d > RESUME_BARE_M) nav.inThen(nav.spokenDistance(d, lastImperial), line) else line
    }

    /** The route's direction where [loc] projects onto it (near the current progress), degrees. */
    private fun routeWayAt(route: Route, loc: LatLng): Double? {
        val path = route.polyline
        if (path.size < 2) return null
        val cum = RouteProjection.cumulative(path)
        val along = NavEngine.projectNearAnchor(path, cum, loc, _state.value.nav.traveledM).first
        val a = RouteProjection.pointAt(path, cum, along)
        val b = RouteProjection.pointAt(path, cum, (along + 15.0).coerceAtMost(cum.last()))
        if (a.distanceTo(b) < 1.0) return null
        return RouteCorners.bearing(a, b)
    }

    /** How far [loc] sits off the route line, in meters, measured the way the engine measures it
     *  (the anchor is our current progress, so an out-and-back route does not match the wrong leg). */
    private fun perpendicularToRouteM(route: Route, loc: LatLng): Double {
        val path = route.polyline
        if (path.size < 2) return Double.MAX_VALUE
        val cum = RouteProjection.cumulative(path)
        return NavEngine.projectNearAnchor(path, cum, loc, _state.value.nav.traveledM).second
    }

    /** Who answered a faster-route offer, for the trip file's note ([offerAnswer]). */
    enum class FasterBy(val said: String) {
        TAP("a tap on the phone"),
        COUNTDOWN("the countdown"),
        CAR("a tap on the car screen"),
        EXPIRED("no answer before it expired"),
    }

    /** The trip file's account of the offer up when it is answered: who answered and when it was
     *  made, the saving, where the car is along the route it is on (meters and step; the fix at
     *  the note's time gives the place), how far ahead its turn off this road was, and both
     *  routes' distance and time left. The taken route's own block (`RD` reason "faster") follows. */
    private fun offerAnswer(by: FasterBy): String {
        val s = _state.value
        val agoS = if (fasterOfferedAtMs > 0L) (SystemClock.elapsedRealtime() - fasterOfferedAtMs) / 1000 else -1L
        val at = s.nav.traveledM
        val turnOff = if (fasterPartAtM.isFinite()) "${(fasterPartAtM - at).toInt()} m ahead" else "unknown"
        val f = s.fasterRoute
        val fasterLeft = f?.let { "${it.distanceMeters.toInt()} m / ${(it.durationInTrafficSeconds ?: it.durationSeconds).toInt()} s (${it.maneuvers.size} steps)" } ?: "none"
        return "by ${by.said}, saves ${s.fasterSavingSeconds.toInt()} s, offered ${agoS} s ago, at ${at.toInt()} m along the route " +
            "(step ${s.nav.stepIndex}), its turn off this road $turnOff; this route ${s.remainingDistance.toInt()} m / " +
            "${s.remainingDuration.toInt()} s left, faster $fasterLeft"
    }

    fun acceptFasterRoute(by: FasterBy = FasterBy.TAP) {
        val faster = _state.value.fasterRoute ?: return
        // Taken (a tap, or the countdown with "take faster routes" on) after the car passed the
        // road it turns onto: the car is off it at once, and "Rerouting" follows the line that
        // announced it.
        if (turnOffCheckOn() && fasterPartAtM.isFinite() && _state.value.nav.traveledM >= fasterPartAtM) {
            withdrawFasterRoute("the car passed its turn off this road; asked ${offerAnswer(by)}")
            return
        }
        val answer = offerAnswer(by)
        lastSwapReason = "faster"
        val first = faster.maneuvers.firstOrNull()?.instruction.orEmpty()
        // Spoken half of the same split as the opener: the card keeps the road name, the voice
        // drops it when the user asked for that (issue #596).
        val firstSpoken = faster.maneuvers.firstOrNull()?.spokenInstruction().orEmpty()
        // The faster candidate was routed through the remaining stops (maybeRecheck rejects candidates
        // that don't cover them) → adopt them + recompute marks, atomically with the plan-route swap.
        val cued = cuedStop(_state.value.nav)
        val (nextStops, nextMarks) = synchronized(stopLock) {
            val remainingStops = stops.drop(passedStops)
            stops = remainingStops
            stopMarks = NavEngine.stopMarks(faster, remainingStops.map { it.location })
            passedStops = 0
            planRoute = faster
            stops to stopMarks
        }
        keepDriveEnd(faster)
        lastRecheckMs = SystemClock.elapsedRealtime()
        etaScale = 1.0 // the accepted route carries fresh traffic
        _state.update {
            val nav = swapState(it.route, it.nav, faster, NavState(
                distanceToNextManeuver = faster.maneuvers.firstOrNull()?.distanceMeters ?: 0.0,
                remainingDistance = faster.distanceMeters,
                remainingDuration = faster.durationInTrafficSeconds ?: faster.durationSeconds,
            ), cued, nextStops, nextMarks)
            it.copy(
                route = faster,
                nav = nav,
                maneuverText = faster.maneuvers.getOrNull(nav.stepIndex)?.instruction ?: first,
                remainingDistance = faster.distanceMeters,
                remainingDuration = faster.durationInTrafficSeconds ?: faster.durationSeconds,
                fasterRoute = null,
                nextStop = seededNextStop(faster, faster.durationInTrafficSeconds ?: faster.durationSeconds),
                fasterSavingSeconds = 0.0,
                alternates = altRules?.let { rules -> LiveAlternates.afterSwap(it.alternates, it.route, faster, LiveAlternates.etaS(faster) - it.remainingDuration, rules) }.orEmpty(),
            )
        }
        altLine = faster.polyline
        voice.speak(fasterRouteLine(faster, firstSpoken), interrupt = true)
        note("accepted faster route $answer")
    }


    // --- the other ways to go -----------------------------------------------

    private val altRules get() = if (app.vela.core.data.TrackRide.isTrack(_state.value.route)) null else LiveAlternates.Rules.of(mode)

    /** The line [State.alternates] were measured against. Another one under the car means they are
     *  measured again, or gone. */
    @Volatile private var altLine: List<LatLng>? = null

    /** Each alternate's split from [altLine], worked out once per pair of lines. */
    private val altForks = java.util.IdentityHashMap<List<LatLng>, Pair<List<LatLng>, LiveAlternates.Fork?>>()

    /** The step the last re-check was made on ([altTurnDue]); -1 before the first. */
    @Volatile private var altStep = -1

    /** [routes] as other ways beside [driven], which has [drivenS] seconds left. */
    private fun othersOf(routes: List<Route>, driven: Route, drivenS: Double, apart: Route?, stops: List<NavStop>, dest: LatLng): List<LiveAlternates.Other> {
        if (app.vela.core.data.TrackRide.isTrack(driven)) return emptyList()
        val rules = LiveAlternates.Rules.of(mode) ?: return emptyList()
        return LiveAlternates.pick(routes.map { LiveAlternates.Other(it, LiveAlternates.etaS(it) - drivenS) }, driven, apart, stops.map { it.location }, dest, rules)
    }

    /** A re-check's [replies] from the car: those that start where it is and do not turn it round
     *  are the other ways now, against the [drivenS] seconds left on [driven]. A time without
     *  traffic is not told against one with it. One offered as a faster route ([apart]) has its own
     *  card. */
    private fun refreshAlternates(replies: List<Route>, driven: Route, drivenS: Double, apart: Route?, car: LatLng, stops: List<NavStop>, dest: LatLng) {
        val rules = altRules ?: return
        val heading = lastBearing ?: movingCourse
        val fromHere = replies.filter { r ->
            startsAtCar(r.polyline, car) && (r.hasLiveTraffic || !driven.hasLiveTraffic) && (heading == null || mode == TravelMode.WALK ||
                !app.vela.core.data.RouteGeometry.startsAgainst(r.polyline, heading) && !app.vela.core.data.RouteGeometry.startsBehind(r.polyline, heading))
        }
        val fresh = othersOf(fromHere, driven, drivenS, apart, stops, dest)
        _state.update { s ->
            if (!s.navigating || s.route?.polyline !== driven.polyline) s
            else s.copy(alternates = LiveAlternates.merge(fresh, s.alternates, driven, apart, stops.map { it.location }, dest, rules))
        }
        altLine = driven.polyline
    }

    /** Per fix while there are any: one whose split is behind the car goes. On a new line they are
     *  measured against it, and a reroute or an edit of the stops clears them, since they belong to
     *  a place the car has left. */
    private fun pruneAlternates(loc: LatLng) {
        val s = _state.value
        if (s.alternates.isEmpty() || !s.navigating) return
        val rules = altRules
        val driven = s.route
        val dest = destination
        val kept = if (rules == null || driven == null || dest == null || s.arrived) emptyList()
        else if (driven.polyline !== altLine) {
            altLine = driven.polyline
            if (lastSwapReason == "heal" || lastSwapReason == "stand-in") {
                LiveAlternates.pick(s.alternates, driven, null, synchronized(stopLock) { stops.drop(passedStops) }.map { it.location }, dest, rules)
            } else emptyList()
        } else s.alternates.filter { a -> LiveAlternates.stillAhead(a.route.polyline, forkFrom(driven.polyline, a.route.polyline), loc, s.nav.traveledM, rules) }
        if (kept.size == s.alternates.size) return
        _state.update { if (it.alternates === s.alternates) it.copy(alternates = kept) else it }
        note("other routes: ${kept.size} of ${s.alternates.size} still ahead")
    }

    private fun forkFrom(driven: List<LatLng>, alt: List<LatLng>): LiveAlternates.Fork? = synchronized(altForks) {
        altForks[alt]?.takeIf { it.first === driven }?.let { return it.second }
        if (altForks.size > 8) altForks.clear()
        LiveAlternates.forkOf(driven, alt).also { altForks[alt] = driven to it }
    }

    /** Take the other way at [index] of [State.alternates]. One of Google's is named first, as one
     *  picked before the drive is; the route left stays on the map. */
    fun acceptAlternate(index: Int) {
        val other = _state.value.alternates.getOrNull(index) ?: return
        val dest = destination ?: return
        val real = other.route
        recheckJob?.cancel() // one in flight must not offer over the driver's own choice
        lastRecheckMs = SystemClock.elapsedRealtime()
        val gen = sessionGen
        val ahead = synchronized(stopLock) { stops.drop(passedStops) }
        scope.launch {
            val taken = driveable(listOf(real), real.polyline.first(), dest) ?: run { note("other route: could not be named, not taken"); return@launch }
            val rules = altRules ?: return@launch
            // Ended, started again, off the map or its stops changed while it was being named.
            if (gen != sessionGen || _state.value.alternates.none { it.route === real } || synchronized(stopLock) { stops.drop(passedStops) } != ahead) return@launch
            val was = _state.value
            lastSwapReason = "faster"
            // Its own time counts from where it was asked for: the time left on it is the driven
            // route's and the difference.
            // It may start well behind the car: the drive goes on from where the car is on it.
            val at = lastLoc?.let { car -> RouteProjection.alongMeters(taken.polyline, RouteProjection.cumulative(taken.polyline), car, SAME_COURSE_M) }
            val others = LiveAlternates.afterSwap(was.alternates, was.route, taken, other.moreS, rules)
            altLine = taken.polyline
            // The route, the car's place on it and the others change as one: in three steps the route
            // just taken was for a moment still on the map as another way to go.
            adoptRecheck(taken, (was.remainingDuration + other.moreS).coerceAtLeast(60.0), ahead) { s ->
                val nav = if (at == null) s.nav else NavEngine.resumedAt(taken, s.nav, at, lastTrustedSpeedMps)
                s.copy(nav = nav, maneuverText = taken.maneuvers.getOrNull(nav.stepIndex)?.instruction ?: s.maneuverText, alternates = others)
            }
            voice.reroutingChime()
            voice.speak(resumeLine(), interrupt = true)
            note("took another route from the map (${taken.maneuvers.size} steps), ${_state.value.alternates.size} left on it")
        }
    }

    /** A turn was just passed: the next fork's other way matters now, so a re-check comes early, not
     *  sooner than [ALT_TURN_GAP_MS] after the last. */
    private fun altTurnDue(step: Int, now: Long): Boolean =
        altRules != null && RecheckDials.altTurnRecheck() && altStep in 0 until step && now - lastRecheckMs >= ALT_TURN_GAP_MS

    /** When the faster-route offer now up was made (elapsedRealtime), for its expiry
     *  ([fasterOfferExpired]). */
    @Volatile private var fasterOfferedAtMs = 0L

    /** Meters along the route being driven where the offer up leaves it ([partsAtM]); NaN when
     *  unknown. */
    @Volatile private var fasterPartAtM = Double.NaN

    /** The offer up goes without counting as a dismissal: the car is at or past the road it
     *  turns onto, so it can no longer be taken. */
    private fun withdrawFasterRoute(why: String) {
        _state.update { it.copy(fasterRoute = null, fasterSavingSeconds = 0.0) }
        fasterPartAtM = Double.NaN
        note("faster route offer withdrawn: $why")
    }

    /** True when the offer up was made longer ago than the dial `fasterOfferTtlS` (0: never). The
     *  phone's card counts it down and takes or drops it, but no card counts with the screen off
     *  or on the car screen, and an offer left up stopped every re-check for the rest of the drive
     *  and was taken stale when the screen came back. */
    internal fun fasterOfferExpired(now: Long): Boolean {
        if (_state.value.fasterRoute == null) return false
        val ttl = fasterOfferTtlMs()
        return ttl > 0 && now - fasterOfferedAtMs > ttl
    }

    fun dismissFasterRoute(by: FasterBy = FasterBy.TAP) {
        // Remember what was dismissed so the next recheck doesn't re-offer (and re-speak) the
        // same candidate two minutes later — it must beat this saving by a real margin first.
        val answer = if (_state.value.fasterRoute != null) offerAnswer(by) else "by ${by.said}, no offer up"
        _state.value.fasterRoute?.let {
            dismissedFasterKey = routeKey(it)
            dismissedFasterSaving = _state.value.fasterSavingSeconds
        }
        _state.update { it.copy(fasterRoute = null, fasterSavingSeconds = 0.0) }
        note("dismissed faster route $answer")
    }

    // --- live re-check ------------------------------------------------------

    /**
     * The phone has a working connection again (a validated default network). A drive whose route
     * is degraded, most often one planned on the phone's own router because the network dropped at
     * the start (leaving home Wi-Fi), asks again on the next fix instead of waiting out the fast-heal
     * interval: a real drive's Google route came 22 s in, a second after the network was back. At
     * most once per [NETWORK_BACK_MIN_GAP_MS], since a car between Wi-Fi and cellular flaps.
     */
    fun onNetworkBack(staleTraffic: Boolean = false) {
        val route = _state.value.route ?: return
        if (!_state.value.navigating || (!RouteHeal.degraded(route, mode) && !staleTraffic)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNetworkBackMs < NETWORK_BACK_MIN_GAP_MS) return
        lastNetworkBackMs = now
        lastRecheckMs = 0L
        note("network back on a degraded route: re-check on the next fix")
    }
    private var lastNetworkBackMs = 0L
    /** Set by the app after a while with no connection during a drive: the arrival time keeps its
     *  figure but shows white, as with no live traffic. Cleared when the connection is back, with
     *  [onNetworkBack] asked to re-check at once. */
    @Volatile var trafficStale = false
    /** Set by the app: no usable connection ([MapUiState.offline] in the app). */
    @Volatile var offline = false
    /** A reroute failed while [offline]: the banner shows where the route is ([BackToRoute])
     *  instead of "Rerouting..." until the car is back on it, a route lands or the signal is back. */
    @Volatile private var noSignalReroute = false
    private var backCum: Pair<List<LatLng>, DoubleArray>? = null
    @Volatile private var standInRetryAtMs = 0L
    /** How many times the stand-in [standInTurnWaitsFor] waited for Google's route to stop turning
     *  the car round ([STAND_IN_TURN_WAITS] at most). */
    private var standInTurnWaits = 0
    private var standInTurnWaitsFor: Route? = null
    /** A re-check whose route parted from the line inside the swap horizon ([keptForPart]) asks
     *  again once the car is [partRetryAtM] along [partRetryOn], whatever the cadence. */
    @Volatile private var partRetryOn: Route? = null
    @Volatile private var partRetryAtM = 0.0
    /** How many times a re-check on [partWaitsFor] asked again past a parting ([PART_WAITS] at most). */
    private var partWaits = 0
    private var partWaitsFor: Route? = null

    /** Keeps [current] when [candidate], a re-check's route from [car], leaves its line inside the
     *  swap horizon ([RouteHeal.partsNear]), and asks again once the car is [PART_PAST_M] past
     *  where the two part, at most [PART_WAITS] times per route. True when it kept it. */
    private fun keptForPart(current: Route, candidate: Route, car: LatLng): Boolean {
        val nav = _state.value.nav
        val parts = RouteHeal.partsNear(current, nav, candidate, car, lastTrustedSpeedMps) ?: return false
        if (current !== partWaitsFor) { partWaitsFor = current; partWaits = 0 }
        val again = partWaits < PART_WAITS
        if (again) {
            partWaits++
            partRetryAtM = nav.traveledM + parts + PART_PAST_M
            partRetryOn = current
        }
        note("recheck: kept current route, the candidate parts from it ${parts.toInt()} m ahead" + if (again) ", asking again past it" else "")
        return true
    }

    /** The stop whose approach line [nav] has said ([NavState.stopCuedAtM]), if it is still ahead. */
    private fun cuedStop(nav: NavState): NavStop? {
        if (nav.stopCuedAtM < 0.0) return null
        synchronized(stopLock) {
            val j = stopMarks.indexOfFirst { it != null && kotlin.math.abs(it - nav.stopCuedAtM) < 0.5 }
            return if (j < passedStops) null else stops.getOrNull(j)
        }
    }

    /** The state [next] starts on when it replaces [old], the route being driven, from [fresh]:
     *  past the steps the car has passed, with what was said for the turn ahead carried over when
     *  [next] makes that same turn ([NavEngine.carrySaid]), and with the approach line of [cued],
     *  the next stop, kept as said ([nextStops] and [nextMarks]: the stops on [next]). */
    private fun swapState(old: Route?, oldNav: NavState, next: Route, fresh: NavState, cued: NavStop?, nextStops: List<NavStop>, nextMarks: List<Double?>): NavState {
        val car = lastTrustedFix ?: lastLoc
        val carried = if (old == null || car == null) fresh else NavEngine.carrySaid(old, oldNav, next, car, fresh)
        val mark = cued?.let { c -> nextStops.indexOfFirst { it === c }.takeIf { it >= 0 }?.let { nextMarks.getOrNull(it) } }
        val stopped = if (mark != null) carried.copy(stopCuedAtM = mark) else carried
        // A drive still on its way to its route ([StartJoin]) is, on the new route too.
        return if (!oldNav.joinPending) stopped else stopped.copy(
            joinPending = true, joinFixes = oldNav.joinFixes, joinOffM = oldNav.joinOffM, joinStartM = oldNav.joinStartM,
            joinJudged = oldNav.joinJudged, joinOnStreet = oldNav.joinOnStreet, joinWrong = oldNav.joinWrong,
        )
    }

    /** Keeps [fresh]'s live and typical times, a route from the car on [current]'s line, as the
     *  figures for the trip ahead on that line ([TripTraffic.Ahead]). */
    private fun aheadFrom(current: Route, fresh: Route) {
        val ratio = fresh.trafficRatio ?: return
        val delay = fresh.trafficDelaySeconds ?: return
        val ahead = TripTraffic.Ahead(ratio, delay, SystemClock.elapsedRealtime(), current.polyline)
        _state.update { if (it.route?.polyline === current.polyline) it.copy(tripAhead = ahead) else it }
    }

    /** Drive [candidate] from here, a re-check's route on a line the car is on. What [also] changes is
     *  published with it, so nobody sees the new route with the old one's numbers. */
    private fun adoptRecheck(candidate: Route, candidateEta: Double, remainingStops: List<NavStop>, also: (State) -> State = { it }) {
        val cued = cuedStop(_state.value.nav)
        val marks = NavEngine.stopMarks(candidate, remainingStops.map { it.location })
        synchronized(stopLock) {
            stops = remainingStops
            stopMarks = marks
            passedStops = 0
            planRoute = candidate
        }
        keepDriveEnd(candidate)
        // A re-check's route does not start the reroute cooldown: it lands only on a line the car
        // is on, so a deviation right after it is real. It held a needed reroute back 8 s on a
        // real drive.
        etaScale = 1.0
        _state.update {
            val nav = swapState(it.route, it.nav, candidate, NavState(
                distanceToNextManeuver = candidate.maneuvers.firstOrNull()?.distanceMeters ?: 0.0,
                remainingDistance = candidate.distanceMeters,
                remainingDuration = candidateEta,
            ), cued, remainingStops, marks)
            it.copy(
                route = candidate,
                nav = nav,
                maneuverText = candidate.maneuvers.getOrNull(nav.stepIndex)?.instruction.orEmpty(),
                remainingDistance = candidate.distanceMeters,
                remainingDuration = candidateEta,
                fasterRoute = null,
                nextStop = seededNextStop(candidate, candidateEta),
            ).let(also)
        }
    }

    /** A drive that has not reached its route yet ([NavState.joinPending]) and has left where it
     *  started, by another aisle or another exit than the route's: a re-check's route begins where
     *  the car is, so it takes the route's place when it comes back to the same roads
     *  ([StartJoin.LOT_JOIN_M]). The card named the way out the car had not taken until the grace
     *  ran out. Dial `startRecheck`, a switch, on by default. */
    private fun lotRoute(current: Route, candidate: Route, car: LatLng): Boolean {
        if (mode != TravelMode.DRIVE || !_state.value.nav.joinPending || !StartJoin.recheckRoute()) return false
        val from = startedAt ?: return false
        return from.distanceTo(car) >= StartJoin.LOT_MOVED_M && perpendicularToRouteM(current, car) > StartJoin.joinM() &&
            !RouteHeal.loses(current, candidate) &&
            app.vela.core.data.RouteGeometry.sameRoad(current.polyline, candidate.polyline, skipM = StartJoin.LOT_JOIN_M)
    }

    /** The track ride's status line (TrackGuide), before this fix's own prompts. */
    private fun sayTrack(say: TrackGuide.Say, startLine: String?) {
        val words = app.vela.core.i18n.NavStringsRegistry.current()
        note("track ride: $say")
        when (say) {
            TrackGuide.Say.STARTED_HERE -> voice.speakOpener(startLine ?: words.trackStarted())
            TrackGuide.Say.GO_TO_START -> voice.speak(words.toTrackStart())
            TrackGuide.Say.STARTED -> voice.speak(startLine ?: words.trackStarted(), interrupt = true)
            TrackGuide.Say.LEFT -> voice.speak(words.trackLeft())
            TrackGuide.Say.FOLLOWING -> voice.speak(words.trackFollowing())
        }
    }

    /** Feeds the crawl watch with this fix's progress along [route] and says whether the car
     *  is crawling over the last [CRAWL_WINDOW_MS] (`crawling`). A new line starts it over.
     *  Sets [slowNow], the same judgment with shown traffic counted too. */
    private fun crawlNow(now: Long, traveledM: Double, route: Route): Boolean {
        if (route.polyline !== crawlLine) {
            crawlLine = route.polyline
            crawlSamples.clear()
        }
        crawlSamples.addLast(now to traveledM)
        // Keep one sample at least a window old; drop the ones before it.
        while (crawlSamples.size > 2 && now - crawlSamples[1].first >= CRAWL_WINDOW_MS) crawlSamples.removeFirst()
        val (t0, m0) = crawlSamples.first()
        val age = now - t0
        // Too short, or a gap in the fixes (a tunnel) stretched it: no judgment.
        slowNow = age in CRAWL_WINDOW_MS..CRAWL_WINDOW_MS * 3 / 2 && crawling(route, m0, traveledM, age / 1000.0, whereShown = true)
        return slowNow && crawling(route, m0, traveledM, age / 1000.0)
    }

    private fun maybeRecheck(loc: LatLng, nav: NavState) {
        if (replayMode) return // hermetic replays never fetch live traffic/routes
        if (app.vela.core.data.TrackRide.isTrack(_state.value.route)) return // a track ride never looks for another route
        if (!liveRechecks) return // privacy opt-out: no periodic current-position requests
        val now = SystemClock.elapsedRealtime()
        // An offer nobody answered goes, as a dismissal, so re-checks go on (fasterOfferExpired).
        if (fasterOfferExpired(now)) dismissFasterRoute(FasterBy.EXPIRED)
        // An offer whose turn off this road is upon the car goes: taken now, it would put the car
        // off its route at once.
        if (_state.value.fasterRoute != null && turnOffCheckOn() && fasterPartAtM.isFinite() &&
            turnOffTooClose(fasterPartAtM, nav.traveledM, lastTrustedSpeedMps, turnOffDropS(), FASTER_DROP_MIN_M)
        ) withdrawFasterRoute("the car is at its turn off this road")
        // A DEGRADED adopted route (abbreviated steps from the Google fallback, or no live
        // traffic) already has a silent heal below - but on the ~2 min cadence the driver sat
        // with a nameless banner disagreeing with the blue line for minutes after a reroute
        // (issue #237). While degraded, recheck on a short interval so the heal lands within
        // seconds of the open router recovering; bounded to a few tries per route (then back to
        // the normal cadence) so a genuinely offline/trafficless drive doesn't poll forever.
        val currentRoute = _state.value.route
        if (currentRoute !== degradedRouteRef) {
            degradedRouteRef = currentRoute
            degradedFastRechecks = 0
        }
        // A car on a route that is not Google's line (a reroute that had to take the open
        // router's) is back on Google's line within seconds of a re-check that brings it forward,
        // so the fast cadence asks for it, and asks down to [OFF_LINE_MIN_RECHECK_M] (dial) from
        // the end: the open router's way into the destination is where it goes wrong.
        val offLine = currentRoute != null && mode == TravelMode.DRIVE && RouteHeal.offGoogleLine(currentRoute)
        val degraded = currentRoute != null && (RouteHeal.degraded(currentRoute, mode) || offLine)
        val fastHeal = degraded && degradedFastRechecks < RecheckDials.degradedTries()
        // A car crawling where the route expected it to move is in traffic the route does not
        // show yet: it asks again sooner, a few times per crawl, until the jam shows or the car
        // moves on (`crawling`).
        val crawl = currentRoute != null && mode == TravelMode.DRIVE && crawlNow(now, nav.traveledM, currentRoute)
        if (crawl) crawlSeenMs = now else if (now - crawlSeenMs >= RecheckDials.crawlResetMs()) crawlFastRechecks = 0
        val crawlTries = RecheckDials.crawlTries()
        val fastCrawl = crawl && crawlFastRechecks < crawlTries
        // Spread by +/-25%, redrawn after every recheck: an exact 120 s beat is a rhythm every
        // install shares (see Jitter).
        val interval = ((when { fastHeal -> RecheckDials.degradedRecheckMs(); fastCrawl -> RecheckDials.crawlRecheckMs(); altRules != null && !app.vela.core.data.LowDataMode.enabled -> RecheckDials.altRecheckMs(); else -> RecheckDials.recheckMs() }) * recheckSpread).toLong()
        // A stand-in that waited for a turn to pass asks again soon, whatever the cadence, and so
        // does a re-check whose route parted from the line just ahead, once the car is past it.
        val partDue = partRetryOn.let { it != null && it === currentRoute } && nav.traveledM >= partRetryAtM
        val retryDue = standInRetryAtMs in 1..now || partDue
        if (!retryDue && now - lastRecheckMs < interval && !altTurnDue(nav.stepIndex, now)) return
        // A short walk asks for its other ways alone, never for a faster route.
        val altsOnly = mode == TravelMode.WALK && altRules != null && nav.remainingDistance < MIN_RECHECK_DISTANCE_M
        if (nav.offRoute || nav.remainingDistance < (if (altsOnly) ALT_WALK_MIN_M else if (offLine && fastHeal) RecheckDials.offLineMinRecheckM() else MIN_RECHECK_DISTANCE_M)) return
        if (recheckJob?.isActive == true) return
        // An offer is already on screen — don't fetch/re-speak over it every interval.
        if (_state.value.fasterRoute != null) return
        val dest = destination ?: return
        lastRecheckMs = now
        altStep = nav.stepIndex
        standInRetryAtMs = 0L
        partRetryOn = null
        recheckSpread = app.vela.core.util.Jitter.factor()
        if (fastHeal && !retryDue) degradedFastRechecks++
        else if (fastCrawl && !retryDue) {
            crawlFastRechecks++
            note("recheck: crawling where the route expected to move, asking early (${crawlFastRechecks} of $crawlTries)")
        }
        // Named remainingStops (not `remaining`) — the launch body below declares `remaining` for the
        // remaining DURATION, which would shadow this and hand a future edit seconds instead of stops.
        val remainingStops = synchronized(stopLock) { stops.drop(passedStops) }
        val gen = sessionGen
        recheckJob = scope.launch {
            val googleSaid = ArrayList<Route>()
            val replies = runCatching { dataSource.directions(loc, dest, mode, remainingStops.map { it.location }, googleSaid = googleSaid, avoidTolls = RoutingPrefs.avoidTollsNow, avoidHighways = RoutingPrefs.avoidHighwaysNow, avoidFerries = RoutingPrefs.avoidFerriesNow) }.getOrNull()
                .orEmpty()
            // Google can offer another of a large place's entrances on the way; a re-check is for the
            // one this drive ends at, or for any while the drive runs on another router's route.
            val anyEnd = app.vela.core.data.DestinationPlaces.driveEnd(dest) == null
            fun fits(r: Route) = if (anyEnd) r.reachesPlace(dest) else r.reaches(dest)
            val here = replies.filter(::fits)
            val candidate = here.takeIf { it.isNotEmpty() }?.let { driveable(it, loc, dest) }?.takeIf(::fits)
                ?: run {
                    val off = replies.mapNotNull { it.polyline.lastOrNull()?.distanceTo(dest) }.minOrNull()
                    note("recheck: no usable candidate" + if (here.isEmpty() && off != null) ", ${replies.size} route(s) end ${off.toInt()} m or more from the destination" else "")
                    return@launch
                }
            if (gen != sessionGen) return@launch // session ended/restarted while fetching
            // The waypointed directions call falls back to a DIRECT origin→dest route when the via
            // routing fails — that route passes reaches(dest) but skips the stops, and it reads minutes
            // "faster" precisely because it drops the detours. Never OFFER a route that doesn't cover
            // every remaining stop (an offer is optional; guiding past a stop is not).
            if (remainingStops.isNotEmpty() &&
                NavEngine.stopMarks(candidate, remainingStops.map { it.location }).any { it == null }
            ) return@launch
            val candidateEta = candidate.durationInTrafficSeconds ?: candidate.durationSeconds
            val remaining = _state.value.remainingDuration
            // A TRAFFICLESS candidate (Google fetch failed -> free-flow ETA) must never drive the
            // ETA calibration or a faster-route offer: free-flow is systematically optimiztic, so
            // against a traffic-aware baseline it always "wins" - the real-drive 2026-07-15 report
            // (white suspiciously-fast ETA after accepting, syncing back to reality a recheck
            // later) was exactly this. Trafficless can still silently heal abbreviated steps
            // below (same course, so its GEOMETRY is fine even when its ETA is not comparable).
            val trafficAware = candidate.hasLiveTraffic
            // Even with NO course change the traffic ahead keeps evolving, and this candidate IS
            // a fresh traffic-aware ETA from the live position. When it follows the route we're
            // already driving (every sampled point within SAME_COURSE_M of the current line -
            // tighter than the 700 m jam-detour test, which can't tell a parallel alternate from
            // "same road"), recalibrate the published ETA to it instead of throwing it away: the
            // engine's remaining time otherwise rides the traffic ratio captured at the LAST
            // route fetch for the entire drive (user 2026-07-14). The multiplicative form makes
            // the new scale independent of the old one (remaining already carries etaScale), and
            // the offer logic below then compares candidates against a LIVE baseline too.
            val current = _state.value.route ?: return@launch
            // The car has to be on what came back: a recheck fetched while the puck was carried
            // down a line the car had left landed a route 185 m behind it (a real drive downtown,
            // where poor fixes left the drive on dead reckoning).
            val car = lastTrustedFix?.takeIf { SystemClock.elapsedRealtime() - lastTrustedFixMs <= TRUSTED_FIX_MAX_AGE_MS }
            if (car == null || !startsAtCar(candidate.polyline, car)) {
                note("recheck: dropped, the car is not on the candidate")
                return@launch
            }
            val sameCourse = candidateEta > 0.0 &&
                !app.vela.core.data.RouteGeometry.divergent(current, candidate, SAME_COURSE_M)
            // Google's own route on the very road being driven, from the same reply, however alike
            // the candidate is: a faster route that shares most of the road put it out of [replies],
            // and the candidate was then measured against a time minutes old.
            val sameReply = fasterSameReplyOn()
            val driven = if (sameReply && trafficAware) drivenRoad(googleSaid + replies.filter { it.source == app.vela.core.model.RouteSource.GOOGLE_PROVISIONAL }, current, _state.value.nav.traveledM, car, dest) else null
            val drivenEta = driven?.durationInTrafficSeconds?.takeIf { it > 0.0 }
            // Before the time left is recalibrated: what the two routes take where they differ.
            val byStretch = if (!sameReply || drivenEta != null) null else
                apart(current, candidate, _state.value.nav.traveledM).seconds * etaScale - apart(candidate, current, 0.0).seconds
            if (sameCourse && remaining > 120.0 && trafficAware) {
                etaScale = (etaScale * (drivenEta ?: candidateEta) / remaining).coerceIn(0.5, 2.5)
            }
            // A route from the car on the line being driven: its live and typical times are the
            // trip's ahead, and they color the time left while fresh (TripTraffic).
            if (sameCourse && trafficAware) aheadFrom(current, driven ?: candidate)
            // A candidate that goes another way most often goes round a jam on the road being
            // driven. Google's own alternate in the same reply that keeps to this road carries
            // this road's time and traffic now, jam included: the arrival time follows it, and a
            // faster route is measured against it, both times from one answer. Without it the
            // arrival time stayed at the last same-course re-check and the stale, shorter time
            // could hide a faster way round the jam.
            val courseAlt = if (!sameCourse && trafficAware) driven ?: onCourseAlternate(replies, current, car, dest) else null
            val courseEta = courseAlt?.let { it.durationInTrafficSeconds ?: it.durationSeconds }?.takeIf { it > 0.0 }
            if (courseEta != null && remaining > 120.0) {
                etaScale = (etaScale * courseEta / remaining).coerceIn(0.5, 2.5)
            }
            if (courseAlt != null && courseEta != null) aheadFrom(current, courseAlt)
            val baseline = drivenEta ?: courseEta ?: remaining
            val apartSaving = byStretch.takeIf { courseEta == null }
            val drivenS = if (sameCourse && trafficAware) drivenEta ?: candidateEta else baseline
            refreshAlternates(replies, current, drivenS, null, car, remainingStops, dest)
            if (altsOnly) return@launch
            // ABBREVIATED-STEPS SELF-HEAL: an OSRM blip mid-drive makes a reroute fall back to
            // Google's abbreviated steps (complete polyline, a fraction of the turns - the banner
            // and voice disagree with the blue line, user real-drive report 2026-07-14), and an
            // adopted one used to stay degraded for the REST of the drive because this recheck
            // only cared about faster routes. When the open router has recovered, the same-course
            // candidate carries the full step list - adopt it silently: same path, fresh traffic,
            // real turns. Tagged at the source (Route.abbreviatedSteps), so a healthy route can
            // never be churned by this. Same self-heal for a TRAFFICLESS current route (white ETA,
            // real-drive 2026-07-15): once a same-course candidate carries live traffic again,
            // adopt it so the ETA turns traffic-colored and honest instead of staying white for
            // the rest of the drive. Either upgrade qualifies; neither quality may downgrade.
            // The same for STREET NAMES: a route whose stretches were named from their bends
            // alone (the naming services missed the deadline, most often on a reroute's short
            // one) kept its bare "Turn left" for the rest of the drive, through every re-check
            // that came back named. Any of the three qualifies; none may be taken away.
            // Google's line may replace a route that is not, but never by turning the car round:
            // a re-check asks without a heading, and right after the reroute that set Google's
            // routes aside the car is still going the other way.
            // Sets off against the car or behind it where it is: never offered, and a stand-in
            // waits for it to be asked again past the corner.
            val turnsRoundHere = mode == TravelMode.DRIVE && (lastBearing ?: movingCourse)?.let { h ->
                app.vela.core.data.RouteGeometry.startsAgainst(candidate.polyline, h) ||
                    app.vela.core.data.RouteGeometry.startsBehind(candidate.polyline, h)
            } == true
            val lineOk = mode == TravelMode.DRIVE && RouteHeal.offGoogleLine(current) && run {
                val h = lastBearing ?: movingCourse ?: return@run false
                val firstLegM = candidate.legs.firstOrNull()?.distanceMeters ?: Double.MAX_VALUE
                !app.vela.core.data.RouteGeometry.startsAgainst(candidate.polyline, h) &&
                    !app.vela.core.data.RouteGeometry.startsBehind(candidate.polyline, h) &&
                    !app.vela.core.data.RouteGeometry.goesBack(candidate.polyline, trackTo(car, h)) &&
                    !app.vela.core.data.RouteGeometry.doublesBack(candidate.polyline, firstLegM) &&
                    !app.vela.core.data.RouteGeometry.loopsBack(candidate, firstLegM)
            }
            if (sameCourse && candidate.drivable && !turnsRoundHere && lotRoute(current, candidate, car)) {
                lastSwapReason = "heal"
                adoptRecheck(candidate, candidateEta, remainingStops)
                note("start: the car has not reached the route, took the re-check's from where it is (${current.maneuvers.size} -> ${candidate.maneuvers.size} steps)")
                return@launch
            }
            val gains = if (sameCourse && candidate.drivable && !turnsRoundHere) RouteHeal.gains(current, candidate, lineOk) else null
            if (gains != null) {
                // Better names or lanes are no reason to change roads: the course test samples too
                // few points to see another way into the destination. Google's own route on these
                // roads, from the same reply, is named and brings them instead.
                val healed = if (RouteHeal.keepsRoads(gains, current, candidate)) candidate else {
                    val same = replies.firstOrNull { it !== candidate && RouteHeal.onSameRoads(current, it, car, dest) }
                    val named = same?.let { driveable(listOf(it), loc, dest) }
                        ?.takeIf { it.reaches(dest) && RouteHeal.gains(current, it, lineOk) != null && RouteHeal.keepsRoads(gains, current, it) }
                    if (gen != sessionGen || _state.value.route?.polyline !== current.polyline) return@launch
                    if (named == null) note("recheck: the route with better $gains goes another way, not taken for that")
                    named
                }
                if (healed != null) {
                    if (keptForPart(current, healed, car)) return@launch
                    lastSwapReason = "heal"
                    adoptRecheck(healed, healed.durationInTrafficSeconds ?: healed.durationSeconds, remainingStops)
                    note(
                        "recheck upgraded route for $gains (steps ${current.maneuvers.size} -> ${healed.maneuvers.size}, " +
                            "named turns ${current.namedTurns} of ${current.turns} -> ${healed.namedTurns} of ${healed.turns}, " +
                            "traffic ${current.hasLiveTraffic} -> ${healed.hasLiveTraffic})" +
                            if (healed !== candidate) ", Google's route on the same roads" else "",
                    )
                    return@launch
                }
            }
            // A STAND-IN gives way to Google's route on other roads too (RouteHeal.standIn), at once,
            // with the faster-route chime and a line on screen so the change is not a surprise.
            if (current !== standInTurnWaitsFor) { standInTurnWaitsFor = current; standInTurnWaits = 0 }
            // Asked a few times past the corner; a Google route that still turns the car round
            // means it would, and the stand-in goes back to the plain cadence.
            val waitTurn = turnsRoundHere && standInTurnWaits < STAND_IN_TURN_WAITS
            when (RouteHeal.standIn(current, candidate, lineOk, turnOutOfReach(firstTurnAheadM(candidate, car), lastTrustedSpeedMps), waitTurn)) {
                RouteHeal.StandIn.SWITCH -> {
                    if (keptForPart(current, candidate, car)) return@launch
                    lastSwapReason = "stand-in"
                    adoptRecheck(candidate, candidateEta, remainingStops)
                    note("recheck: Google's route replaced the stand-in (${current.maneuvers.size} -> ${candidate.maneuvers.size} steps)")
                    voice.fasterRouteChime()
                    onStandInReplaced?.invoke()
                    return@launch
                }
                RouteHeal.StandIn.WAIT -> {
                    if (waitTurn) standInTurnWaits++
                    standInRetryAtMs = SystemClock.elapsedRealtime() + if (waitTurn) STAND_IN_TURN_RETRY_MS else STAND_IN_RETRY_MS
                    note(
                        if (waitTurn) "recheck: Google's route is back, it turns the car round from here, asking again past it"
                        else "recheck: Google's route is back, its first turn is out of reach, asking again past it",
                    )
                    return@launch
                }
                RouteHeal.StandIn.NO -> Unit
            }
            // The traffic on the road being driven (issue #973): the congestion spans live on the
            // route and colored the line, the car's line, the notification and the road-ahead
            // bar with the traffic of the last fetch for the whole drive, so a jam that formed
            // after it never showed. A same-course candidate with live traffic carries the
            // jams of now: they are carried onto the current line ahead of the car.
            // A candidate that goes another way gives its traffic to the stretch the two share,
            // up to where it turns off, unless Google's alternate on this road gave all of it.
            // Near the car the hold keeps a stretch from flickering out between answers
            // (TrafficHold), longer while the car itself crawls.
            if (trafficAware) {
                val traveled = _state.value.nav.traveledM
                val read = driven ?: if (sameCourse || courseAlt == null) candidate else courseAlt
                val until = if (sameCourse || courseAlt != null) Double.POSITIVE_INFINITY else partsAtM(current, candidate, traveled)
                val slow = slowNow
                val live = until?.let {
                    liveSpans(current, read, traveled, it, trafficHold, RecheckDials.trafficHoldM(), if (slow) traveled + TrafficHold.CRAWL_M else traveled)
                }
                val from = when { sameCourse -> "the re-check"; courseAlt != null -> "Google's alternate on this road"; else -> "the shared stretch" }
                val near = if (live == null || live.held + live.eased == 0) "" else
                    ", near the car ${live.held} held unreported and ${live.eased} eased a level" + if (slow) " (the car crawling)" else ""
                val next = live?.spans?.let { current.copy(trafficSpans = it) }
                if (next != null) {
                    if (swapSameLine(current, next)) {
                        note("recheck: traffic ahead updated from $from, ${next.stretchesAhead(traveled)} congestion stretches " +
                            "(was ${current.stretchesAhead(traveled)})$near")
                    }
                } else if (near.isNotEmpty()) {
                    note("recheck: traffic ahead kept from $from, ${current.stretchesAhead(traveled)} congestion stretches$near")
                }
            }
            // With no time for this road in the reply, no more than the two routes differ by where
            // they are apart: on the road they share, a lower time is only fresher traffic.
            val saving = (baseline - candidateEta).let { if (apartSaving != null) minOf(it, apartSaving) else it }
            val against = when {
                drivenEta != null -> "Google's ${drivenEta.toInt()} s for this road in the same reply"
                courseEta != null -> "Google's ${courseEta.toInt()} s for near this road in the same reply"
                apartSaving != null -> "the stretches they do not share (${(baseline - candidateEta).toInt()} s on the whole trip)"
                else -> "the time left"
            }
            // The same roads are not a faster route: a lower time for them is fresher traffic, and
            // the arrival time above has already taken it. Offered, it was the road being driven.
            if (sameCourse && app.vela.core.data.RouteGeometry.sameRoad(current.polyline, candidate.polyline)) {
                note("recheck: kept current route (same road, candidate saves ${saving.toInt()} s, traffic=$trafficAware)")
                return@launch
            }
            // A route that turns the car round where it is is not a faster route: accepted, the
            // car is off it at once and a reroute follows.
            if (turnsRoundHere) {
                note("recheck: kept current route (the candidate turns the car round here, saves ${saving.toInt()} s)")
                return@launch
            }
            // A candidate similar to one the user DISMISSED is only re-offered when it beats the
            // dismissed saving by a real margin — not re-spoken verbatim every 2 minutes.
            if (routeKey(candidate) == dismissedFasterKey && saving < dismissedFasterSaving + 60.0) return@launch
            // Offer it only if it saves real time AND isn't implausibly short — a candidate claiming to cut
            // the same trip to a fraction of the time left is a bad route, not a real faster path. And only
            // when its ETA is traffic-aware and its steps are real (never trade a healthy route for an
            // abbreviated one on the strength of an incomparable ETA).
            val plausible = candidateEta >= baseline * MIN_PLAUSIBLE_ETA_FRACTION && enoughSaved(saving, baseline)
            if (trafficAware && candidate.hasRealSteps && saving > FASTER_THRESHOLD_S && plausible) {
                // Under the least saving picked in Settings, and smaller offers not wanted (#1029).
                if (!app.vela.core.data.RoutingPrefs.offersFaster(saving)) {
                    note("recheck: kept current route (candidate saves ${saving.toInt()} s, under the " +
                        "${app.vela.core.data.RoutingPrefs.fasterMinMinutes} min minimum)")
                    return@launch
                }
                // Where it leaves this road, against where the car is now (the answer took a
                // moment): too close, the car passes it before the driver can take it, and the
                // route it offers is gone by the time it is accepted.
                val partAt = partsAtM(current, candidate, 0.0)
                val nowAt = _state.value.nav.traveledM
                if (turnOffCheckOn() && turnOffTooClose(partAt, nowAt, lastTrustedSpeedMps, turnOffLeadS(), turnOffMinM())) {
                    note("recheck: kept current route (its turn off this road is ${partAt?.let { (it - nowAt).toInt() } ?: 0} m ahead, " +
                        "too close to take; saves ${saving.toInt()} s)")
                    return@launch
                }
                note("recheck: offering faster route, saves ${saving.toInt()} s (${candidate.maneuvers.size} steps), at ${nowAt.toInt()} m " +
                    "along the route (step ${_state.value.nav.stepIndex}), its turn off this road ${partAt?.let { "${(it - nowAt).toInt()} m ahead" } ?: "unknown"}; " +
                    "this route ${_state.value.remainingDistance.toInt()} m / ${_state.value.remainingDuration.toInt()} s left, " +
                    "faster ${candidate.distanceMeters.toInt()} m / ${(candidate.durationInTrafficSeconds ?: candidate.durationSeconds).toInt()} s; measured against $against")
                fasterPartAtM = partAt ?: Double.NaN
                fasterOfferedAtMs = SystemClock.elapsedRealtime()
                refreshAlternates(replies, current, drivenS, candidate, car, remainingStops, dest)
                _state.update { it.copy(fasterRoute = candidate, fasterSavingSeconds = saving) }
                voice.fasterRouteChime()
                kotlinx.coroutines.delay(FASTER_CHIME_LEAD_MS) // let the chime finish before the voice
                voice.speak(
                    app.vela.core.i18n.NavStringsRegistry.current()
                        .fasterRouteAvailable(savedMinutes(saving)),
                )
            } else {
                note(
                    "recheck: kept current route (candidate saves ${saving.toInt()} s, traffic=$trafficAware, " +
                        "abbreviated=${candidate.abbreviatedSteps}, plausible=$plausible, sameCourse=$sameCourse, " +
                        "named ${candidate.namedTurns} of ${candidate.turns} turns against ${current.namedTurns} of ${current.turns}), measured against $against",
                )
            }
        }
    }

    /** Identity for "the same candidate route" across rechecks (dismissal memory). Keyed on the
     *  route's TAIL geometry — every recheck fetches from the CURRENT position, so total length /
     *  point count shrink as you drive and would never match; the destination-approach geometry
     *  survives forward progress. */
    private fun routeKey(r: Route): Long {
        var h = 1125899906842597L
        r.polyline.takeLast(20).forEach { p ->
            h = 31 * h + (p.lat * 1e5).toLong()
            h = 31 * h + (p.lng * 1e5).toLong()
        }
        return h
    }

    /** Adopt a route swap RECORDED in a trip being replayed (silent, no fetch) — the replay
     *  equivalent of the reroute/faster-route adoption that happened during the real drive. */
    fun replaySetRoute(r: Route, chime: Boolean = true, startReplan: Boolean = false) {
        if (r.polyline.size < 2) return
        synchronized(stopLock) { stops = emptyList(); stopMarks = emptyList(); passedStops = 0; planRoute = r }
        etaScale = 1.0
        // The reroute earcon plays at recorded swap points too (user 2026-07-16: "didn't hear
        // the rerouting sound in the replay") - replay is the nav test bench, and the chime is
        // the audible marker the route changed here. Trips record WHY each swap happened now
        // (the RD line's reason field), so the caller passes chime=false for swaps that were
        // quiet live (faster/heal/stop-added); reason-less old recordings chime for every swap.
        if (chime) voice.reroutingChime()
        note("replay: route swap (${r.maneuvers.size} steps)")
        _state.update {
            it.copy(
                route = r,
                nav = NavState(
                    distanceToNextManeuver = r.maneuvers.firstOrNull()?.distanceMeters ?: 0.0,
                    remainingDistance = r.distanceMeters,
                    remainingDuration = r.durationInTrafficSeconds ?: r.durationSeconds,
                    // A start's replan: the car may still be in the lot it started in (StartJoin).
                    joinPending = startReplan && mode == TravelMode.DRIVE,
                ),
                maneuverText = r.maneuvers.firstOrNull()?.instruction.orEmpty(),
                remainingDistance = r.distanceMeters,
                remainingDuration = r.durationInTrafficSeconds ?: r.durationSeconds,
                fasterRoute = null,
                nextStop = seededNextStop(r, r.durationInTrafficSeconds ?: r.durationSeconds),
            )
        }
    }

    /** The speed the engine's heading term needs in this mode: [NavEngine.HEADING_MIN_MPS] driving,
     *  the moving floor walking or cycling. */
    /** The approach bands, the "then" distance and no early "then" of a GPX ride
     *  ([NavEngine.TRACK_FAR_MIN_M], [NavEngine.TRACK_CHAIN_M]): a track ride, and a walk
     *  (switch `walkShortBands`). A car's 400 m far floor and its due-at-once "then" made a walker
     *  hear a turn four minutes off as the "then" of the one in hand. */
    private fun shortBands(route: Route?): Boolean =
        app.vela.core.data.TrackRide.isTrack(route) || (mode == TravelMode.WALK && WalkDials.shortBands())

    /** Who a note says is moving: the trip notes are read for walks and rides too. */
    private fun traveler(): String = when (mode) {
        TravelMode.WALK -> "the walker"
        TravelMode.BICYCLE -> "the rider"
        else -> "the car"
    }

    private fun headingMinMps(): Double = when (mode) {
        TravelMode.WALK -> 0.6
        TravelMode.BICYCLE -> 1.0
        else -> NavEngine.HEADING_MIN_MPS
    }

    /** [bearingDeg] when the fix can tell the way the car points, else null: a reroute pins its
     *  departure to it. From a crawl or a poor fix the GPS course is noise, and a reroute that took
     *  it as the way the car pointed began with a turn to the wrong side, from a standstill at a
     *  light. Kept as [lastBearing] for a reroute on resume. */
    private fun departCourse(bearingDeg: Double?, speedMps: Double?, accuracyM: Double?): Double? =
        bearingDeg.takeIf {
            (accuracyM == null || accuracyM <= NavEngine.HEADING_MAX_ACC_M) && (speedMps ?: 99.0) >= headingMinMps()
        }

    /** The course the car last showed while moving, for a reroute from a stop: only while it
     *  is within [HELD_COURSE_MAX_M] of where it showed it, and while its track since has not
     *  turned off it ([app.vela.core.data.RouteGeometry.courseStillHeld]): a car that crawled
     *  round a corner or turned in the road no longer points that way. */
    private fun heldCourse(loc: LatLng): Double? {
        val at = movingCourseAt ?: return null
        val course = movingCourse ?: return null
        if (at.distanceTo(loc) > HELD_COURSE_MAX_M) return null
        val since = synchronized(trackLock) {
            ArrayList<LatLng>(track.size + 1).also { out ->
                out.addAll(track)
                if (out.isEmpty() || out.last().distanceTo(loc) >= 1.0) out.add(loc)
            }
        }
        if (!app.vela.core.data.RouteGeometry.courseStillHeld(course, at, since)) {
            note("reroute: at a stop, the car turned since its last course, not keeping it")
            return null
        }
        return course
    }

    /** The car's track ending at [to] (or where the last trusted fix was), from where it last
     *  turned round given its course [headingDeg] ([app.vela.core.data.RouteGeometry.sinceTurnRound]). */
    private fun trackTo(to: LatLng?, headingDeg: Double?): List<LatLng> {
        val out = synchronized(trackLock) {
            val out = ArrayList<LatLng>(track.size + 1)
            out.addAll(track)
            if (to != null && (out.isEmpty() || out.last().distanceTo(to) >= 1.0)) out.add(to)
            out
        }
        return app.vela.core.data.RouteGeometry.sinceTurnRound(out, headingDeg)
    }

    /**
     * How long after an adopted reroute the next may start. The full [REROUTE_COOLDOWN_MS] keeps
     * a fix biased off the road from rerouting every few seconds; but a route the car never
     * joined (it went another way at once, under [JOINED_M] along it) was wrong, and the driver
     * sat [REROUTE_COOLDOWN_MS] with it. Once per wrong turn: a quick one is followed by a full
     * wait, so a biased fix still settles.
     */
    private fun rerouteCooldownMs(): Long {
        val s = _state.value
        val unjoined = lastSwapReason == "reroute" && !lastAdoptQuick && s.nav.traveledM < JOINED_M
        return if (unjoined) REROUTE_COOLDOWN_UNJOINED_MS else REROUTE_COOLDOWN_MS
    }

    private fun reroute(loc: LatLng, headingDeg: Double? = null, quiet: Boolean = false) {
        // A GPX track ride follows the track: off it, no fetch, no chime, no voice. Guidance resumes
        // where the rider reaches the line (the engine re-acquires progress ahead). The off-route
        // event is ignored for a track before it gets here; this covers resume and skipped stops.
        if (app.vela.core.data.TrackRide.isTrack(_state.value.route)) {
            note("track ride: off the track, not rerouting")
            return
        }
        if (replayMode) {
            note("replay: live reroute suppressed (recorded swaps play back instead)")
            return
        }
        val dest = destination ?: return
        val now = SystemClock.elapsedRealtime()
        // Single-flight + cooldown: one fetch at a time, and no re-adoption storm while GPS is
        // biased toward a parallel road (the new route lands, the biased fixes are >45 m from IT
        // too, 4 s later another "Rerouting…" — forever). The engine keeps emitting RerouteNeeded
        // while deviated (the latch clears on failure below), so a skipped request here is simply
        // retried by the next qualifying fix after the cooldown.
        val cooldownMs = rerouteCooldownMs()
        val gate = rerouteGate(rerouteJob?.isActive == true, rerouteStartedMs, lastRerouteAdoptMs, now, rerouteDeadlineMs, cooldownMs)
        // A skipped request must leave a way back in (issue #258, several reroutes close together):
        // RerouteNeeded fires on the RISING EDGE of the off-route latch, so a request dropped by the
        // cooldown - a route adopted seconds ago that the driver is already off, often because it
        // was computed from where the car was when the fetch started - left the latch set and
        // nothing ever asked again until the driver happened back onto the line. Clear it on the
        // location thread like a failure does, so a few more deviated fixes ask again and the
        // first one past the cooldown starts. An in-flight job needs no help: it adopts (fresh
        // state), fails (clears the latch itself) or is abandoned past its deadline.
        if (rerouteSkipRetries(gate)) pendingLatchClear.set(true)
        when (gate) {
            RerouteGate.SKIP_IN_FLIGHT, RerouteGate.SKIP_COOLDOWN -> return
            RerouteGate.ABANDON_STUCK_AND_START -> {
                note("previous reroute wedged past its deadline - abandoning it and retrying")
                rerouteJob?.cancel()
                // The quiet replan it was ends with it; a quiet one now starts its own below.
                if (!quiet) { quietStart = false; quietFromDrive = false }
            }
            RerouteGate.START -> Unit
        }
        lateJob?.cancel() // this reroute asks from where the car is now
        if (quiet && !quietStart) {
            quietStart = true
            quietFromDrive = true
            note("start: the car has not been on the route, planning again from here quietly")
        }
        // Announce sparsely: the first attempt of a burst speaks, silent retries don't re-announce.
        if (!quietStart && now - lastRerouteSpokeMs > REROUTE_SPEAK_MIN_MS) {
            lastRerouteSpokeMs = now
            // Google's earcon first (a soft two-note chime), then the spoken word - the chime
            // registers even when a prompt is mid-sentence or the ear expects music (user 2026-07-16).
            voice.reroutingChime()
            voice.speak(app.vela.core.i18n.NavStringsRegistry.current().rerouting(), interrupt = true)
            // A buzz too (its own pattern, see Haptics.reroute) — the voice is useless muted or on
            // a windy ride, and the banner's "rerouting…" needs eyes on the screen.
            haptics.reroute(mode)
        }
        // Reroute THROUGH the stops you haven't reached yet — not straight to the final destination
        // (that used to silently drop your remaining stops on any off-route wobble).
        // The SILENT ones go: they are the points a saved route or a camera detour was built
        // through, and a driver who has left that way is taken on from here, not back to it
        // (user 2026-10-07). Going back meant a U-turn to the middle of the stretch just left.
        val planStops = synchronized(stopLock) { stops.drop(passedStops) }
        val remainingStops = planStops.filter { !it.silent }
        val leftPlannedWay = planStops.size != remainingStops.size
        val gen = sessionGen
        // A car stopped at a light points the way it was going: the reroute keeps that course
        // (2026-11-11, a recorded wrong turn: from a stop, unpinned, both routers sent the car
        // back the way it came, and it pulled away the other way).
        val course = headingDeg ?: heldCourse(loc)?.also { note("reroute: at a stop, keeping the course ${it.toInt()}") }
        val quick = cooldownMs < REROUTE_COOLDOWN_MS && now - lastRerouteAdoptMs < REROUTE_COOLDOWN_MS
        if (quick) note("reroute: ${traveler()} never joined the last route, not waiting out the cooldown")
        // The route we were following when we went off-route. If the driver returns to THIS line while
        // we're fetching (see the back-on-course check below), we abandon the reroute rather than swap.
        val fromRoute = _state.value.route
        rerouteStartedMs = now
        val attempt = rerouteAttempt(rerouteFailStreak)
        rerouteDeadlineMs = attempt.timeoutMs
        if (!attempt.urgent) {
            note("reroute escalating to the full ladder after $rerouteFailStreak failed attempts")
        }
        // A slow car whose open-router route runs back onto the route it left soon is bridged back
        // onto it, with no Google request (RouteBridge, dial off by default). Not for a skipped
        // stop: that reroute exists to leave the old route's stop behind.
        val bridgeTry = attempt.urgent && mode == TravelMode.DRIVE && fromRoute != null && RouteBridge.on() &&
            synchronized(stopLock) { skipHoldRoute == null || skipHoldRoute !== fromRoute }
        rerouteJob = scope.launch {
            // A reroute that doesn't actually reach the destination is a bad result — keep guiding on the
            // current route rather than swapping to a truncated/wrong one. (Guard unchanged: the route still
            // ends at the same final dest even with waypoints in between.)
            // HARD DEADLINE on the fetch (2026-07-21, real-drive hang): a slow fetch could hold
            // this job for a minute or more — and the single-flight guard
            // above drops every new RerouteNeeded while it runs, which read as "the second reroute
            // hung" (the driver had to kill nav). A reroute computed from a position that old is
            // stale anyway; past the deadline, fail into the same retry-while-deviated path below
            // so the next qualifying fix fires a FRESH request from where the car actually is.
            // urgent = single-shot fetches, no divergence snap (issues #185/#236): the full
            // planning ladder regularly outlived this deadline on a weak link, so the timeout
            // canceled work that was about to succeed and the driver sat unrerouted through
            // repeated attempts. A lean route lands in seconds; the recheck loop restores
            // traffic/steps quality afterwards.
            // The fetch runs as an UNSTRUCTURED async so the deadline can actually ABANDON it
            // (issue #258). withTimeoutOrNull only interrupts at suspension points: a structured
            // child that blocks in non-cancellable work - a socket read that never returns, or the
            // offline engine's native compute - keeps this coroutine alive long past the deadline,
            // and `rerouteJob?.isActive` above then rejects EVERY later reroute for the rest of the
            // drive. That is the "Re-routing" spinner that never exits and only a restart clears
            // (reported on a real drive; the same trap the avoid path hit, see
            // AVOID_ONDEVICE_TIMEOUT_MS). The orphan finishes into the void and is discarded.
            fun ask(from: LatLng, heading: Double?, budgetMs: Long, verdict: app.vela.core.data.TurnRoundVerdict) =
                askReroute(from, dest, remainingStops, attempt.urgent, heading, budgetMs, verdict) {
                    attempt.timeoutMs - (SystemClock.elapsedRealtime() - now) - REROUTE_NAME_SLACK_MS
                }
            fun trustedNow() = lastTrustedFix?.takeIf { SystemClock.elapsedRealtime() - lastTrustedFixMs <= TRUSTED_FIX_MAX_AGE_MS }
            // The bridge first; refused, the full reroute gets what is left of the deadline, from
            // where the car is now.
            val bridged = if (bridgeTry) bridgeFrom(fromRoute!!, loc, course, planStops, dest, attempt.timeoutMs - REROUTE_FINISH_RESERVE_MS) else null
            if (gen != sessionGen) return@launch
            val spentMs = if (bridgeTry) SystemClock.elapsedRealtime() - now else 0L
            var verdict = app.vela.core.data.TurnRoundVerdict()
            var landed: Route? = null
            var timedOut = false
            if (bridged == null) {
                val fetch = ask(if (spentMs > 0L) trustedNow() ?: loc else loc, course, attempt.budgetMs - spentMs, verdict)
                landed = kotlinx.coroutines.withTimeoutOrNull(attempt.timeoutMs - spentMs) { fetch.await() }
                timedOut = landed == null && !fetch.isCompleted
                if (landed == null) fetch.cancel() // best effort; a wedged blocking read ignores this and is orphaned
            }
            // A ROUTE THAT TURNS A MOVING CAR ROUND WHERE IT IS IS ASKED AGAIN A MOMENT LATER
            // (OsmAnd does the same) when nothing that turns round less was offered: no route went
            // on or round a block, and from a few seconds further on one often does. Not shown or
            // said meanwhile; after [BACK_ASKS] tries the last answer is taken. A route that turns
            // round further on is drivable from here and is taken at once, as is a turn-round when
            // going on was offered and cost too much more ([TurnRoundVerdict.lessCostsMore]).
            var backAsks = 0
            while (mode == TravelMode.DRIVE && backAsks < BACK_ASKS) {
                val got = landed ?: break
                val speed = lastTrustedSpeedMps
                if (speed < BACK_ASK_MIN_MPS) break
                val h = lastBearing ?: course ?: break
                val turnsHere = app.vela.core.data.RouteGeometry.startsAgainst(got.polyline, h) || app.vela.core.data.RouteGeometry.startsBehind(got.polyline, h)
                if (!turnsHere) break
                if (verdict.lessCostsMore) {
                    note("reroute: its route turns the car round, going on costs too much more, taking it")
                    break
                }
                val left = attempt.timeoutMs - (SystemClock.elapsedRealtime() - now) - REROUTE_FINISH_RESERVE_MS - BACK_ASK_WAIT_MS
                if (left < LATE_TURN_MIN_LEFT_MS) break
                backAsks++
                note("reroute: its route turns the car round at ${speed.toInt()} m/s and nothing goes on, asking again in ${BACK_ASK_WAIT_MS / 1000} s")
                kotlinx.coroutines.delay(BACK_ASK_WAIT_MS)
                if (gen != sessionGen) return@launch
                val from = trustedNow() ?: break
                val v = app.vela.core.data.TurnRoundVerdict()
                val again = ask(from, lastBearing ?: course, left, v)
                val next = kotlinx.coroutines.withTimeoutOrNull(left) { again.await() } ?: run { again.cancel(); null }
                if (next == null) break
                landed = next; verdict = v
            }
            // LEFT GOOGLE'S ROUTE WITH NO SIGNAL: a reroute the phone's router answered goes back
            // onto the route the car left instead, a few km on, and keeps the rest of it with its
            // names, lanes and exits (RouteRejoin). Not on a drive with stops left, and not when
            // the way back runs much longer than the plain reroute.
            suspend fun rejoined(full: Route): Route? {
                val driven = fromRoute ?: return null
                if (!full.isOffline || mode != TravelMode.DRIVE || remainingStops.isNotEmpty()) return null
                if (driven.isOffline && !RouteRejoin.joined(driven)) return null
                if (_state.value.route !== driven) return null
                val t = RouteRejoin.target(driven, driven.distanceMeters - _state.value.nav.remainingDistance) ?: return null
                val car = trustedNow() ?: return null
                val left = attempt.timeoutMs - (SystemClock.elapsedRealtime() - now) - REROUTE_FINISH_RESERVE_MS
                if (left < REJOIN_MIN_LEFT_MS) return null
                val heading = lastBearing ?: course
                val back = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                    runCatching {
                        dataSource.directions(
                            car, t.point, mode, emptyList(),
                            avoidTolls = RoutingPrefs.avoidTollsNow,
                            avoidHighways = RoutingPrefs.avoidHighwaysNow,
                            avoidFerries = RoutingPrefs.avoidFerriesNow,
                            urgent = true,
                            departBearingDeg = heading,
                            budgetMs = left,
                            behind = trackTo(car, heading),
                        )
                    }.getOrNull()
                }
                val head = kotlinx.coroutines.withTimeoutOrNull(left) { back.await() }
                    .also { if (it == null) back.cancel() }
                    ?.firstOrNull { it.isOffline && it.drivable }
                val joined = head?.let { RouteRejoin.splice(it, driven, t) }
                val ok = joined != null &&
                    joined.distanceMeters <= full.distanceMeters * RouteRejoin.REJOIN_MAX_LONGER + RouteRejoin.REJOIN_SLACK_M
                note(
                    if (ok) "reroute: back onto the route it left ${(t.alongM - (driven.distanceMeters - _state.value.nav.remainingDistance)).toInt()} m on, " +
                        "${joined!!.distanceMeters.toInt()} m against ${full.distanceMeters.toInt()} m for the plain reroute"
                    else "reroute: kept the plain reroute (${when { head == null -> "no way back"; joined == null -> "the way back comes in on another road"; else -> "the way back is ${joined.distanceMeters.toInt()} m against ${full.distanceMeters.toInt()} m" }})",
                )
                return if (ok) joined else null
            }
            val r = bridged?.route ?: landed?.let { full -> rejoined(full) ?: full }
            val tookMs = SystemClock.elapsedRealtime() - now
            if (gen != sessionGen) return@launch // session ended / restarted while fetching — drop it
            // BACK ON COURSE: while we were fetching (~1-3 s), did the driver return to the ORIGINAL route?
            // A U-turn (or any wobble) fires RerouteNeeded, but by the time the fetch lands the driver has
            // often completed it and rejoined the planned line. Swapping in a fresh route then yanks a driver
            // who already self-corrected onto a different path — so if the route hasn't otherwise changed and
            // we're solidly back on the line, discard this reroute and carry on (Google's "you're back on
            // course"). SUSTAINED, not one fix: offRoute clears on a SINGLE grazing fix within OFF_ROUTE_M,
            // which a spurious graze on a parallel/overlapping leg trips — so gate on onRouteStreak (N
            // consecutive on-corridor+moving fixes), NOT bare !offRoute, or a real missed-turn reroute could
            // be wrongly abandoned. Still off / only grazed → adopt r as before. Self-healing: a re-deviation
            // re-fires RerouteNeeded on the next rising edge (no cooldown charged — we return before adopt).
            // Not for a skipped stop: there the car never left the line, and discarding the
            // answer asked for it again on every fix for the rest of the drive.
            val backNav = _state.value.nav
            val forSkippedStop = synchronized(stopLock) { skipHoldRoute != null && skipHoldRoute === fromRoute }
            if (!forSkippedStop && _state.value.route === fromRoute && !backNav.offRoute && backNav.onRouteStreak >= BACK_ON_COURSE_HITS) {
                note("reroute discarded — driver solidly back on the original route (streak ${backNav.onRouteStreak})")
                openQuietStart(fromRoute, adopted = false, back = true)
                return@launch
            }
            if (_state.value.paused) {
                note("reroute dropped: the drive is paused")
                return@launch
            }
            if (r == null) {
                // FAILED (dead spot / OSRM 5xx / truncated result). The old code returned silently
                // and rerouting was DEAD for the rest of the excursion: RerouteNeeded is
                // edge-triggered on the offRoute latch, which never re-fires while still off the
                // old route. Flag the latch clear for the LOCATION THREAD to consume (writing nav
                // state from here raced the in-flight onLocation frame) — 4 more deviated fixes
                // then request again (~4 s natural backoff, OsmAnd-style retry-while-deviated).
                rerouteFailStreak++
                if (offline) noSignalReroute = true
                val why = if (timedOut) "deadline ${attempt.timeoutMs / 1000} s" else "nothing usable"
                note("reroute FAILED (streak $rerouteFailStreak, $why after $tookMs ms), will retry while off-route")
                pendingLatchClear.set(true)
                openQuietStart(fromRoute, adopted = false)
                return@launch
            }
            // New route starts here → recompute the marks, reset the counter. Unlike the faster-route
            // OFFER we accept a route that couldn't include the stops (being guided beats staying
            // off-route), but we say so and KEEP the stops in the plan — their marks are null on this
            // route, and the next recheck routes through them again once the via routing recovers.
            // A bridge keeps the old route past the join, and with it every stop left, hidden ones
            // included, at the marks it found.
            val keptStops = if (bridged != null) planStops else remainingStops
            val marks = bridged?.marks ?: NavEngine.stopMarks(r, remainingStops.map { it.location })
            synchronized(stopLock) {
                stops = keptStops
                stopMarks = marks
                passedStops = 0
                planRoute = r
            }
            keepDriveEnd(r)
            if (keptStops.isNotEmpty() && marks.any { it == null }) {
                voice.speak(app.vela.core.i18n.NavStringsRegistry.current().stopsNotIncluded())
                note("reroute missing ${marks.count { it == null }}/${keptStops.size} stops")
            }
            if (leftPlannedWay && bridged == null) {
                note("left the planned way: ${planStops.size - remainingStops.size} hidden point(s) dropped")
                // Said once, and only for a saved route: a camera detour has no name to leave.
                plannedWayName?.let { name ->
                    plannedWayName = null
                    voice.speak(app.vela.core.i18n.NavStringsRegistry.current().leftYourRoute())
                    onLeftPlannedWay?.invoke(name)
                }
            }
            note(
                "reroute adopted: ${if (bridged != null) "bridge onto the route it left (${r.source.name.lowercase()})" else r.source.name.lowercase()} in $tookMs ms" +
                    (if (attempt.urgent) "" else " (full ladder)") +
                    (if (r.offline) ", offline" else "") +
                    (if (r.abbreviatedSteps) ", abbreviated steps" else "") +
                    (if (r.hasLiveTraffic) "" else ", no traffic"),
            )
            rerouteFailStreak = 0 // a route landed: back to lean, fast attempts
            noSignalReroute = false
            lastAdoptQuick = quick
            val startReplan = quietStart
            // The drive's own quiet replan, not the one Start asked: the start's grace and its
            // quiet window go on counting from the start, and it is the only one.
            val driveReplan = startReplan && quietFromDrive
            lastSwapReason = if (startReplan) "start-replan" else "reroute"
            // A start's replan: the car may still be off the route it brings, in the lot it left.
            if (startReplan) startNeverOnRoute = mode == TravelMode.DRIVE
            if (startReplan && !driveReplan) fixesSinceStart = 0
            if (driveReplan) quietReplanned = true
            lastRecheckMs = SystemClock.elapsedRealtime()
            lastRerouteAdoptMs = SystemClock.elapsedRealtime()
            // The fresh route carries fresh traffic; a bridge keeps the old route's.
            if (bridged == null) etaScale = 1.0
            // A first turn the car can no longer make (most often a parking lot's aisle a few
            // meters ahead): the route shows at once, as Google's does, with that turn unsaid, and
            // is asked again once the car is past it ([followLate]). Waiting for a better answer
            // first left the car with no route for 12 s in a lot.
            val lateCar = trustedNow()
            val lateSpeed = lastTrustedSpeedMps
            val lateAhead = if (mode == TravelMode.DRIVE && lateCar != null) firstTurnAheadM(r, lateCar) else null
            val late = turnOutOfReach(lateAhead, lateSpeed)
            if (late) note("reroute: its first turn is ${lateAhead!!.toInt()} m ahead at ${lateSpeed.toInt()} m/s, shown unsaid, asking again past it")
            _state.update {
                it.copy(
                    route = r,
                    nav = lateQuiet(NavState(
                        distanceToNextManeuver = r.maneuvers.firstOrNull()?.distanceMeters ?: 0.0,
                        remainingDistance = r.distanceMeters,
                        remainingDuration = r.durationInTrafficSeconds ?: r.durationSeconds,
                        // Google's "Continue for" the distance once the car is rolling along the new
                        // route, when its next step is a way off (NavEngine.startContinueLine).
                        startContinue = !app.vela.core.data.TrackRide.isTrack(r),
                        // A start planned again from where the car is: still on its way to the
                        // route, out of the lot it started in (StartJoin). The drive's own replan
                        // carries the fixes counted since the start: no new grace.
                        joinPending = startReplan && mode == TravelMode.DRIVE,
                        joinFixes = if (driveReplan) fixesSinceStart else 0,
                        joinJudged = driveReplan,
                    ), r, late),
                    maneuverText = r.maneuvers.firstOrNull()?.instruction.orEmpty(),
                    remainingDistance = r.distanceMeters,
                    remainingDuration = r.durationInTrafficSeconds ?: r.durationSeconds,
                    fasterRoute = null,
                    nextStop = seededNextStop(r, r.durationInTrafficSeconds ?: r.durationSeconds),
                )
            }
            openQuietStart(r)
            // Planned from where the car is: a poor start's hold is over (PoorStart).
            poorStart = false
            if (late) followLate(r, lateAhead!!, lateSpeed, gen, dest, keptStops, course)
        }
    }

    /**
     * The bridge ([RouteBridge]) for a reroute from [loc] off [old], [course] its heading: the open
     * router's routes alone toward the next stop or [dest], waited for up to the dial's wait and
     * never past [leftMs], and its best one up to where it runs back onto [old], then [old] from
     * there. Null, with a note saying why, when it does not apply: the full reroute follows.
     */
    private suspend fun bridgeFrom(old: Route, loc: LatLng, course: Double?, planStops: List<NavStop>, dest: LatLng, leftMs: Long): RouteBridge.Plan? {
        fun no(why: String): RouteBridge.Plan? { note("reroute: no bridge ($why), asking for a whole route"); return null }
        val speed = lastTrustedSpeedMps
        val max = RouteBridge.maxSpeedMps()
        if (speed >= max) return no("${String.format(java.util.Locale.US, "%.1f", speed)} m/s, not under ${String.format(java.util.Locale.US, "%.1f", max)}")
        // The open router cannot avoid anything: the full reroute keeps to the avoid.
        if (RoutingPrefs.avoidTollsNow || RoutingPrefs.avoidHighwaysNow || RoutingPrefs.avoidFerriesNow) return no("an avoid is on")
        if (_state.value.route !== old) return no("the route changed")
        val leftAtM = _state.value.nav.traveledM
        val oldMarks = synchronized(stopLock) {
            when {
                planStops.isEmpty() -> emptyList()
                planRoute === old -> stopMarks.drop(passedStops)
                else -> null
            }
        } ?: return no("the stops have no marks on the route it left")
        val wait = minOf(RouteBridge.waitMs(), leftMs).coerceAtLeast(0L)
        val toward = planStops.firstOrNull()?.location ?: dest
        val t0 = SystemClock.elapsedRealtime()
        // Unstructured, so the wait can abandon a blocking read (the reroute's own rule).
        val ask = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
            runCatching { dataSource.openRoutes(loc, toward, mode, course, wait) }.getOrNull().orEmpty()
        }
        val got = kotlinx.coroutines.withTimeoutOrNull(wait) { ask.await() } ?: run { ask.cancel(); emptyList() }
        if (got.isEmpty()) return no("the open router gave nothing in ${SystemClock.elapsedRealtime() - t0} ms")
        // Under the heading term's speed the reroute pins no heading; whether the open route turns
        // the car round is judged against the way its own track runs.
        val behind = trackTo(loc, course)
        val p = RouteBridge.plan(
            old, got.first(), leftAtM, course ?: RouteBridge.trackCourse(behind), behind,
            planStops.map { it.location }, oldMarks, RouteBridge.rejoinM(), RouteBridge.longerPct(), RouteBridge.longerM(),
        )
        if (p.route == null) return no(p.why)
        if (_state.value.route !== old) return no("the route changed")
        if (!p.route.reaches(dest)) return no("the route it left does not reach the destination")
        note(RouteBridge.noteFor(p, leftAtM, speed, old.maneuvers.size))
        return p
    }

    /** One reroute fetch from [from] to [dest] through [stops]: the drivable route that reaches
     *  [dest], or null. Unstructured, so a deadline can abandon a blocking read ([reroute]). */
    private fun askReroute(
        from: LatLng, dest: LatLng, stops: List<NavStop>, urgent: Boolean, heading: Double?, budgetMs: Long,
        verdict: app.vela.core.data.TurnRoundVerdict, rank: ((List<Route>) -> List<Route>)? = null, nameWithinMs: () -> Long,
    ) = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
        runCatching {
            dataSource.directions(
                from, dest, mode, stops.map { it.location },
                avoidTolls = RoutingPrefs.avoidTollsNow,
                avoidHighways = RoutingPrefs.avoidHighwaysNow,
                avoidFerries = RoutingPrefs.avoidFerriesNow,
                urgent = urgent,
                // Pin the departure to where the car is pointing, so the answer is "given
                // that you are going this way, what now" instead of "turn around".
                departBearingDeg = heading,
                // The fetch's own share of the deadline (issue #557): the open router, Google
                // and the downloaded region each get a slice instead of the first eating it all.
                budgetMs = budgetMs,
                behind = trackTo(from, heading),
                turnRound = verdict,
            )
        }
            .getOrNull()?.let { routes ->
                val ordered = rank?.let { runCatching { it(routes) }.getOrNull() } ?: routes
                driveable(ordered, from, dest, nameWithinMs = nameWithinMs().coerceAtLeast(0L), departBearingDeg = heading)
            }?.takeIf { it.reachesPlace(dest) }
    }

    /** Whether [car], going [heading], is on [route] past its step [k], within [TOOK_TURN_M] of
     *  the line and within [TOOK_TURN_DEG] of its direction there. The engine's own step count is
     *  no help: a car that drove straight past the turn is inside the off-route corridor for a few
     *  seconds and the engine has counted the turn passed. */
    private fun tookFirstTurn(route: Route, k: Int, car: LatLng, heading: Double?): Boolean {
        val line = route.polyline
        if (k < 0 || heading == null || line.size < 2) return false
        val cum = RouteProjection.cumulative(line)
        val (along, perp) = NavEngine.projectAlong(line, cum, car, 0.0, cum.last())
        if (perp > TOOK_TURN_M) return false
        var turnAt = 0.0
        for (i in 0 until k) turnAt += route.maneuvers[i].distanceMeters
        if (along < turnAt + TOOK_TURN_PAST_M) return false
        val a = RouteProjection.pointAt(line, cum, along)
        val b = RouteProjection.pointAt(line, cum, (along + 10.0).coerceAtMost(cum.last()))
        return kotlin.math.abs(RouteCorners.signedDelta(RouteCorners.bearing(a, b), heading)) <= TOOK_TURN_DEG
    }

    /** [nav] for [route] with its first turn ([firstTurnIndex]) taken as said when [late]: the
     *  car is on it or past it, and a line for it would come after the turn. */
    private fun lateQuiet(nav: NavState, route: Route, late: Boolean): NavState {
        if (!late) return nav
        val k = firstTurnIndex(route).takeIf { it >= 0 } ?: return nav
        return nav.copy(chainedStep = k, chainedBands = setOf(0, 1, NavEngine.TURN_NOW_SLOT, NavEngine.TURN_NOW_SAID_SLOT))
    }

    /**
     * The route [adopted] by a reroute, whose first turn was [aheadM] ahead at [speedMps], too
     * near to make: once the car is [LATE_TURN_PAST_M] past that turn, asked again from where it
     * is, at most [LATE_TURN_ASKS] times, and the answer swapped in without a word. Stops when the
     * car took the turn after all, when another route took over, or when an answer's first turn
     * is in reach. Its own job, so a reroute the car needs meanwhile is never held up.
     */
    private fun followLate(adopted: Route, aheadM: Double, speedMps: Double, gen: Int, dest: LatLng, stops: List<NavStop>, course: Double?) {
        lateJob?.cancel()
        lateJob = scope.launch {
            var cur = adopted; var ahead = aheadM; var speed = speedMps
            // The route's copy on the same line, with its lights and stop signs or fresher traffic
            // ([swapSameLine]), is still this route: compared by object, the lights landing after
            // the reroute stopped every re-ask.
            fun stillOn() = _state.value.route?.polyline === cur.polyline
            repeat(LATE_TURN_ASKS) {
                kotlinx.coroutines.delay(lateTurnWaitMs(ahead, speed))
                if (gen != sessionGen) return@launch
                if (!stillOn()) { note("reroute: another route took over before asking again past the first turn"); return@launch }
                val k = firstTurnIndex(cur)
                fun tookIt() = lastTrustedFix?.let { tookFirstTurn(cur, k, it, lastBearing) } == true
                if (tookIt()) { note("reroute: the car made the first turn after all, not asking again"); return@launch }
                val from = lastTrustedFix?.takeIf { SystemClock.elapsedRealtime() - lastTrustedFixMs <= TRUSTED_FIX_MAX_AGE_MS }
                    ?: run { note("reroute: no fresh fix to ask again from"); return@launch }
                val heading = lastBearing ?: course
                val attempt = rerouteAttempt(0)
                val started = SystemClock.elapsedRealtime()
                val job = askReroute(from, dest, stops, attempt.urgent, heading, attempt.budgetMs, app.vela.core.data.TurnRoundVerdict()) {
                    attempt.timeoutMs - (SystemClock.elapsedRealtime() - started) - REROUTE_NAME_SLACK_MS
                }
                val got = kotlinx.coroutines.withTimeoutOrNull(attempt.timeoutMs) { job.await() }
                    ?: run { job.cancel(); note("reroute: asked again past the first turn, no answer, keeping the route"); return@launch }
                if (gen != sessionGen || !stillOn() || tookIt() || _state.value.paused) return@launch
                val car = lastTrustedFix ?: return@launch
                val nextAhead = firstTurnAheadM(got, car)
                val stillLate = turnOutOfReach(nextAhead, lastTrustedSpeedMps)
                adoptRecheck(got, got.durationInTrafficSeconds ?: got.durationSeconds, stops)
                if (stillLate) _state.update { it.copy(nav = lateQuiet(it.nav, got, true)) }
                lastSwapReason = "reroute"
                lastRerouteAdoptMs = SystemClock.elapsedRealtime()
                note("reroute: asked again past its first turn, route swapped (${got.source.name.lowercase()}, first turn ${nextAhead?.toInt()} m ahead)")
                if (!stillLate || nextAhead == null) return@launch
                cur = got; ahead = nextAhead; speed = lastTrustedSpeedMps
            }
        }
    }

    /** What the fix at [loc] (of [accuracyM]) says about a route planned from a poor fix
     *  ([PoorStart]), with its meters from [route]'s line: null with no such route, or while a
     *  replan is out (the route that lands ends the hold). */
    private fun poorVerdict(route: Route, loc: LatLng, accuracyM: Double?): Pair<PoorStart.Verdict, Double>? {
        if (!poorStart || quietStart || rerouteJob?.isActive == true) return null
        val off = perpendicularToRouteM(route, loc)
        return PoorStart.judge(off, accuracyM, fixesSinceStart) to off
    }

    /** A poor start's [verdict] on a fix at [loc], [offM] from [route]'s line: on the line, or no
     *  good fix in [PoorStart.waitFixes], the route opens as a start does ([engineSpoke]: this fix
     *  has a line of its own); off it, the drive plans again from [loc] at once, quietly
     *  ([quietStart]), along [course]. */
    private fun poorAct(route: Route, loc: LatLng, verdict: PoorStart.Verdict, offM: Double, course: Double?, engineSpoke: Boolean) {
        val origin = "start: planned from ${PoorStart.originWords(poorOriginM)}"
        val m = kotlin.math.round(offM).toInt()
        val first = !poorNoted
        poorNoted = true
        when (verdict) {
            PoorStart.Verdict.WAIT -> if (first) note("$origin, nothing said until a good fix")
            PoorStart.Verdict.ON_LINE, PoorStart.Verdict.NO_GOOD_FIX -> {
                poorStart = false
                note(
                    if (verdict == PoorStart.Verdict.ON_LINE) "$origin; good fix $m m from the line, guidance on"
                    else "$origin; no good fix in ${PoorStart.waitFixes()} fixes, guidance on",
                )
                openPoorStart(route, engineSpoke)
            }
            PoorStart.Verdict.OFF_LINE -> {
                poorAsks++
                note("$origin; good fix $m m off the line, planning again from here")
                quietStart = true
                quietFromDrive = false
                reroute(loc, course)
                // Nothing went out (a cooldown): the next good fix judges again.
                if (rerouteJob?.isActive != true && quietStart) quietStart = false
            }
        }
    }

    /** The opener of a route planned from a poor fix, or of the route its replan gave ([PoorStart]):
     *  nothing has been said yet, so it opens as [start] does, "Continue on X" when the car is
     *  rolling along it. With no opener the next fix says the first step with its distance, unless
     *  this fix says a line of its own ([engineSpoke]), which is then the drive's first. */
    private fun openPoorStart(route: Route, engineSpoke: Boolean = false) {
        val rolling = rollingOpener(route, lastTrustedFix, lastBearing, lastImperial)
        val opener = if (rolling == null) openerFor(route) else {
            _state.update { s -> if (s.route === route) s.copy(nav = s.nav.copy(startContinue = false)) else s }
            rolling.takeIf { it.isNotEmpty() }
        }
        if (opener != null) voice.speakOpener(opener) else openPending = mode == TravelMode.DRIVE && !engineSpoke
    }

    /** The drive's opener, for a start that was planning again ([quietStart]): said once, for the
     *  route the drive now has. A route planned from a poor fix ([poorStart]) has said nothing: the
     *  route that lands opens as a start does, and so does the old one once the car is [back] on
     *  it or the last of [PoorStart.asks] has failed; an earlier failed ask leaves the hold for the
     *  next good fix. */
    private fun openQuietStart(route: Route?, adopted: Boolean = true, back: Boolean = false) {
        if (!quietStart) return
        quietStart = false
        // A replan the drive asked after its opener was said: the route it had stays, said already.
        val fromDrive = quietFromDrive
        quietFromDrive = false
        if (poorStart) {
            if (!adopted && !back && poorAsks < PoorStart.asks()) return
            poorStart = false
            route?.let { openPoorStart(it) }
            return
        }
        if (fromDrive && !adopted) return
        val r = route ?: return
        if (!fromDrive) { openerFor(r)?.let { voice.speakOpener(it) }; return }
        // The drive's own replan: the car is moving and its opener was said. Rolling along the new
        // route it hears "Continue on X" or nothing, as a rolling start does; otherwise the first
        // step alone, with no "starting navigation" again. Nothing said: the first fix says the
        // step ahead with its distance ([NavEngine.openingStepLine]).
        val rolling = rollingOpener(r, lastTrustedFix, lastBearing, lastImperial)
        val opener = rolling?.takeIf { it.isNotEmpty() } ?: if (rolling != null) null else replanOpener(r)
        if (rolling != null) _state.update { st -> if (st.route === r) st.copy(nav = st.nav.copy(startContinue = false)) else st }
        if (opener != null) voice.speakOpener(opener) else openPending = mode == TravelMode.DRIVE
    }

    /**
     * The route this session may DRIVE out of a directions() reply. The reply is sorted by ETA
     * and one of Google's alternates can lead it, and those are PROVISIONAL: Google's polyline and
     * ETA with Google's abbreviated steps, whose positions are only guessed along the line. Driven
     * as-is, a 17.9 km faster route arrived with a single "Take exit 176" maneuver sitting at the
     * on-ramp the car was on, was announced at 30 feet, and the reroute that followed did the same
     * (real drive 2026-09-13, replayed with `probeTripSegmentRoute`). The picker names a provisional
     * route the moment it is picked; every fetch the session makes for itself has to do the same.
     * Naming that fails comes back tagged abbreviatedSteps, which the recheck heals and the
     * faster-route fence rejects; when the reply also carries a full-stepped open-router route,
     * that one is better guidance than Google's guessed steps, even a little slower.
     */
    /** [driveableRaw], with the arrival's side filled in from the destination pin ([NavEngine.withArrivalSide]). */
    private suspend fun driveable(routes: List<Route>, from: LatLng, dest: LatLng, nameWithinMs: Long? = null, departBearingDeg: Double? = null): Route? =
        driveableRaw(routes, from, dest, nameWithinMs, departBearingDeg)?.let { NavEngine.withArrivalSide(it, destination ?: dest, addressAt) }

    private suspend fun driveableRaw(routes: List<Route>, from: LatLng, dest: LatLng, nameWithinMs: Long? = null, departBearingDeg: Double? = null): Route? {
        val top = routes.firstOrNull() ?: return null
        if (top.drivable) return top
        suspend fun name(): Route? = runCatching {
            dataSource.nameRoute(top, from, dest, mode, RoutingPrefs.avoidTollsNow, RoutingPrefs.avoidHighwaysNow, RoutingPrefs.avoidFerriesNow, departBearingDeg, urgent = nameWithinMs != null)
        }.getOrNull()
        // A reroute names inside what is left of its deadline (issue #557): naming asks the open
        // router and the matcher, the very calls that may be hanging. Past the budget the full-stepped open-router
        // route from the same reply below is used instead. Unstructured for the usual reason: a
        // blocking HTTP read ignores cancellation.
        val named = if (nameWithinMs == null) name() else {
            val d = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async { name() }
            kotlinx.coroutines.withTimeoutOrNull(nameWithinMs) { d.await() } ?: run {
                d.cancel()
                diag.record("nav", "naming a provisional reroute ran past ${nameWithinMs} ms, using the reply's own route")
                null
            }
        }
        diag.record(
            "nav",
            "named a provisional route: ${top.maneuvers.size} -> ${named?.maneuvers?.size} steps, " +
                "abbreviated=${named?.abbreviatedSteps}, provisional=${named?.provisional}",
        )
        if (named != null && named.drivable && named.hasRealSteps) return named
        return routes.firstOrNull { it.drivable && it.hasRealSteps } ?: named?.takeIf { it.drivable }
            ?: routes.firstOrNull { it.drivable }
    }

    /** Does this route actually END near [dest]? A route whose last point is far from the destination is
     *  truncated or wrong; swapping to it mid-nav is the "10 min away / wrong final step" bug. A place
     *  is reached where Google ends its route, which for an airport is far from the pin. */
    private fun Route.reaches(dest: LatLng) = endsAt(polyline.lastOrNull(), dest)

    /** [reaches] for a reroute's answer: Google's own route to a place ends at the place, also at
     *  another of its entrances than the route the car just left. */
    private fun Route.reachesPlace(dest: LatLng) =
        reaches(dest) || endsAsGoogle(this) && app.vela.core.data.DestinationPlaces.reaches(polyline.lastOrNull(), polyline, dest, REACH_TOLERANCE_M)

    /** The route being driven is [r]: where Google's line ends at a place is where the drive ends
     *  ([app.vela.core.data.DestinationPlaces.driveEnd]). Any other router's route changes nothing. */
    private fun keepDriveEnd(r: Route) {
        val dest = destination ?: return
        if (endsAsGoogle(r)) app.vela.core.data.DestinationPlaces.driveEndsAt(dest, r.polyline.lastOrNull())
    }

    // Public for destinationDisplay (callers build the arrive-step lines before start());
    // the tuning constants stay implementation detail by convention.
    companion object {
        /** Whether a route to [dest] ends at [last]: near it, or near where Google's line of the
         *  drive ends at the place ([app.vela.core.data.DestinationPlaces.driveEnd]). */
        internal fun endsAt(last: LatLng?, dest: LatLng): Boolean = last != null &&
            (last.distanceTo(dest) <= REACH_TOLERANCE_M ||
                app.vela.core.data.DestinationPlaces.driveEnd(dest)?.let { last.distanceTo(it) <= REACH_TOLERANCE_M } == true)

        /** Whether [r] runs to the end of Google's line: its own line, or the open router's route
         *  along it ([app.vela.core.data.DestinationPlaces.routeEnd]). */
        internal fun endsAsGoogle(r: Route): Boolean =
            r.source.name.startsWith("GOOGLE_") || r.source == app.vela.core.model.RouteSource.OSRM_VIA_SNAP

        /** The whole minutes a faster route's saving of [seconds] is said as: rounded, as the
         *  phone's card, the car's button and the auto-accept threshold read it, and at least 1. */
        fun savedMinutes(seconds: Double): Int = Math.round(seconds / 60.0).toInt().coerceAtLeast(1)

        /** [cur] with the lights and stop signs of [lit], a marked copy of [base], when [cur] is
         *  [base] or a copy of it with the same line and the same steps (a traffic copy keeps both);
         *  null for any other route. */
        internal fun withLightsOf(cur: Route, base: Route, lit: Route): Route? {
            if (cur === lit || cur.polyline !== base.polyline || cur.legs !== base.legs) return null
            return cur.copy(legs = lit.legs)
        }

        /** Consecutive moving, on-route fixes before a paused drive resumes itself. Three fixes is
         *  a few seconds of actually driving, not a crawl across a forecourt that clips the route. */
        const val AUTO_RESUME_HITS = 3
        /** A paused drive resumes itself only going within this of the route's own way. */
        const val AUTO_RESUME_DEG = 45.0
        const val RECHECK_INTERVAL_MS = 120_000L   // re-check traffic every ~2 min
        const val ALT_RECHECK_INTERVAL_MS = 60_000L // the same while other routes stay on the map (RecheckDials)
        private const val ALT_TURN_GAP_MS = 20_000L // two turns close together ask once
        private const val ALT_WALK_MIN_M = 100.0    // a walk asks for its other ways down to here
        const val DEGRADED_RECHECK_INTERVAL_MS = 20_000L // fast heal cadence while the route is degraded (RecheckDials)
        const val NETWORK_BACK_MIN_GAP_MS = 10_000L // [onNetworkBack] at most this often
        const val BACK_TO_ROUTE_BEHIND_M = 500.0  // the way back may point this far behind where the car left the route
        const val REJOIN_MIN_LEFT_MS = 3_000L     // a reroute asks for the way back only with this much of its deadline left
        const val STAND_IN_RETRY_MS = 15_000L     // a stand-in whose new first turn was out of reach asks again after this
        const val STAND_IN_TURN_RETRY_MS = 6_000L // ...and one whose Google route turned the car round, once past the corner
        const val STAND_IN_TURN_WAITS = 4         // asks per stand-in before a turning-round Google route is taken as meant
        /** A re-check whose route parted from the line inside the swap horizon asks again once the
         *  car is this far past the parting ([keptForPart]): through the junction, on one road. */
        const val PART_PAST_M = 25.0
        /** ...at most this many times per route, then back to the plain cadence. */
        const val PART_WAITS = 4
        const val DEGRADED_FAST_TRIES = 6          // ~2 min of fast heal attempts per degraded route (RecheckDials)
        // A recheck candidate whose sampled points all sit within this of the current route line
        // counts as the SAME course -> its fresh ETA recalibrates the shown arrival time. Tighter
        // than the 700 m divergence default: a parallel arterial can sit inside 700 m of a highway
        // for miles, and calibrating our ETA from a route we are not driving would lie.
        const val SAME_COURSE_M = 250.0
        const val MIN_RECHECK_DISTANCE_M = 1_500.0 // don't bother near the destination
        const val OFF_LINE_MIN_RECHECK_M = 300.0    // ...except to bring back Google's line (RouteHeal.offGoogleLine; RecheckDials)
        /** A recheck starts only from a fix rated this good or better. */
        const val RECHECK_MAX_ACC_M = 30.0
        /** A simulated fix slower than this carries no course, as a stopped live fix does. */
        const val SIM_COURSE_MIN_MPS = 0.5f
        /** What a recheck brings back is taken only when the last trusted fix is this recent... */
        const val TRUSTED_FIX_MAX_AGE_MS = 5_000L
        /** ...and within this of the candidate's line, in its first [CAR_ON_CANDIDATE_ALONG_M]. */
        const val CAR_ON_CANDIDATE_M = 50.0
        const val CAR_ON_CANDIDATE_ALONG_M = 1_000.0

        /** May this fix start a recheck: the phone's own position, good enough ([RECHECK_MAX_ACC_M]),
         *  and not already counted as off the line. */
        fun recheckFrom(trustedFix: Boolean, offRouteHits: Int): Boolean = trustedFix && offRouteHits == 0

        /**
         * True when a car that went from [fromM] to [toM] along [route] in [seconds] is crawling
         * where the route expected it to move: it covered under [fraction] (dial, default
         * [CRAWL_FRACTION]) of what the route's own pace for the step it is on would cover, that
         * pace is [minPaceMps] (dial, default [CRAWL_MIN_PACE_MPS])
         * or more (a town street with lights and stop signs never counts), the route shows no
         * heavy traffic (level 2 or worse) there, and no traffic light, stop sign or step of the
         * route lies from [CRAWL_SIGNAL_BEHIND_M] behind the window's start to
         * [CRAWL_SIGNAL_AHEAD_M] ahead of the car: a queue at a light or a turn is not a jam.
         * With [whereShown] the shown traffic does not count: the car's own evidence of a jam,
         * for [TrafficHold], where the jam may be on the line already.
         */
        fun crawling(
            route: Route, fromM: Double, toM: Double, seconds: Double,
            fraction: Double = RecheckDials.crawlFraction(), minPaceMps: Double = RecheckDials.crawlMinPaceMps(),
            whereShown: Boolean = false,
        ): Boolean {
            val ms = route.maneuvers
            if (ms.size < 2 || seconds <= 0.0) return false
            val at = DoubleArray(ms.size)
            for (i in 1 until ms.size) at[i] = at[i - 1] + ms[i - 1].distanceMeters
            val mid = (fromM + toM) / 2
            val step = (ms.indices.lastOrNull { at[it] <= mid } ?: 0).coerceAtMost(ms.size - 2)
            val m = ms[step]
            if (m.durationSeconds <= 0.0 || m.distanceMeters <= 0.0) return false
            val pace = m.distanceMeters / m.durationSeconds
            if (pace < minPaceMps) return false
            if (toM - fromM >= fraction * pace * seconds) return false
            val lo = fromM - CRAWL_SIGNAL_BEHIND_M
            val hi = toM + CRAWL_SIGNAL_AHEAD_M
            if (!whereShown && route.trafficSpans.any { it.level >= 2 && it.startMeters < hi && it.startMeters + it.lengthMeters > fromM }) return false
            for (k in 1 until ms.size) {
                val mk = ms[k]
                if (at[k] in lo..hi && mk.type != ManeuverType.ARRIVE) return false
                if ((mk.lightsBeforeM + mk.stopsBeforeM).any { at[k] - it in lo..hi }) return false
            }
            return true
        }

        /** The crawl watch (`crawling`). Constants in SPEC 4.6, Rechecks and faster routes. The
         *  interval, tries, reset, fraction and minimum pace are compiled defaults of
         *  [RecheckDials], which calibration can override. */
        const val CRAWL_WINDOW_MS = 60_000L
        const val CRAWL_FRACTION = 0.35
        const val CRAWL_MIN_PACE_MPS = 12.0
        const val CRAWL_SIGNAL_AHEAD_M = 200.0
        const val CRAWL_SIGNAL_BEHIND_M = 30.0
        const val CRAWL_RECHECK_INTERVAL_MS = 45_000L
        const val CRAWL_FAST_TRIES = 4
        const val CRAWL_RESET_MS = 120_000L

        /** What a recheck makes of the route's congestion spans ([liveSpans]): [spans] is the new
         *  list, null when the stretch it read did not change; [held] and [eased] are the counts
         *  of [TrafficHold.Step] for the near window. */
        data class LiveSpans(val spans: List<TrafficSpan>?, val held: Int = 0, val eased: Int = 0)

        /**
         * The congestion spans of [current] with the stretch from [traveledM] to [untilM] taken
         * from [fresh], a route fetched from the car with live traffic, carried onto [current]'s
         * line by where they lie (`RouteGeometry.transferSpans`). The driven part and the part
         * past [untilM] keep their spans. With a [hold], the first [nearM] of the stretch follow
         * its rules ([TrafficHold]; a miss before [slowToM] does not count) and the rest is
         * replaced whole. Pieces of one level that touch are joined, so a stretch cut at the car
         * by an earlier recheck is one stretch again.
         */
        fun liveSpans(
            current: Route, fresh: Route, traveledM: Double, untilM: Double = Double.POSITIVE_INFINITY,
            hold: TrafficHold? = null, nearM: Double = 0.0, slowToM: Double = traveledM,
        ): LiveSpans {
            if (untilM <= traveledM) return LiveSpans(null)
            val read = clip(app.vela.core.data.RouteGeometry.transferSpans(fresh, current), traveledM, untilM)
            val nearTo = minOf(traveledM + nearM, untilM)
            val near = if (hold != null && nearTo > traveledM) {
                hold.step(current.polyline, clip(current.trafficSpans, traveledM, nearTo), clip(read, traveledM, nearTo), traveledM, nearTo, slowToM)
            } else null
            val ahead = joinSpans(if (near == null) read else near.spans + clip(read, nearTo, untilM))
            val oldAhead = joinSpans(clip(current.trafficSpans, traveledM, untilM))
            val same = oldAhead.size == ahead.size && oldAhead.zip(ahead).all { (a, b) ->
                a.level == b.level && kotlin.math.abs(a.startMeters - b.startMeters) < SPAN_SAME_M &&
                    kotlin.math.abs((a.startMeters + a.lengthMeters) - (b.startMeters + b.lengthMeters)) < SPAN_SAME_M
            }
            val held = near?.held ?: 0
            val eased = near?.eased ?: 0
            if (same) return LiveSpans(null, held, eased)
            return LiveSpans(
                joinSpans(clip(current.trafficSpans, Double.NEGATIVE_INFINITY, traveledM) + ahead + clip(current.trafficSpans, untilM, Double.POSITIVE_INFINITY)),
                held, eased,
            )
        }

        /** [spans] in order along the line, with pieces of one level that touch or overlap joined. */
        fun joinSpans(spans: List<TrafficSpan>): List<TrafficSpan> {
            if (spans.size < 2) return spans
            val out = ArrayList<TrafficSpan>(spans.size)
            for (sp in spans.sortedBy { it.startMeters }) {
                val last = out.lastOrNull()
                val lastEnd = last?.let { it.startMeters + it.lengthMeters }
                if (last != null && lastEnd != null && last.level == sp.level && sp.startMeters <= lastEnd + SPAN_TOUCH_M) {
                    out[out.size - 1] = last.copy(lengthMeters = maxOf(lastEnd, sp.startMeters + sp.lengthMeters) - last.startMeters)
                } else out += sp
            }
            return out
        }

        /** [spans] cut to the stretch from [fromM] to [toM]; what falls outside goes. */
        private fun clip(spans: List<TrafficSpan>, fromM: Double, toM: Double): List<TrafficSpan> = spans.mapNotNull { sp ->
            val s = maxOf(sp.startMeters, fromM)
            val e = minOf(sp.startMeters + sp.lengthMeters, toM)
            if (e - s < 1.0) null else if (s == sp.startMeters && e == sp.startMeters + sp.lengthMeters) sp else sp.copy(startMeters = s, lengthMeters = e - s)
        }

        /**
         * Meters along [current] where [fresh], fetched from the car at [traveledM], leaves it:
         * the last point read along [fresh] every [PART_STEP_M] that still lies within
         * [PART_TOL_M] of [current]'s line. Null when it leaves at once.
         */
        fun partsAtM(current: Route, fresh: Route, traveledM: Double): Double? {
            val cur = current.polyline
            val fr = fresh.polyline
            if (cur.size < 2 || fr.size < 2) return null
            val grid = app.vela.core.data.RouteGeometry.SegmentGrid(cur, RouteProjection.cumulative(cur))
            val cumFr = RouteProjection.cumulative(fr)
            var last: Double? = null
            var m = 0.0
            while (m <= cumFr.last()) {
                last = grid.along(RouteProjection.pointAt(fr, cumFr, m), PART_TOL_M) ?: break
                m += PART_STEP_M
            }
            return last?.takeIf { it > traveledM + PART_STEP_M }
        }

        /**
         * Google's own alternate among [replies] that keeps to [current]'s course from [car] to
         * [dest], with live traffic: the road being driven, as Google times it now.
         */
        fun onCourseAlternate(replies: List<Route>, current: Route, car: LatLng, dest: LatLng): Route? = replies.firstOrNull { alt ->
            alt.source == app.vela.core.model.RouteSource.GOOGLE_PROVISIONAL && alt.hasLiveTraffic &&
                alt.polyline.size >= 2 && endsAt(alt.polyline.last(), dest) &&
                startsAtCar(alt.polyline, car) &&
                !app.vela.core.data.RouteGeometry.divergent(current, alt, SAME_COURSE_M)
        }

        /** Google's route among [said] on the very road being driven, from [traveledM] on: with live
         *  traffic, from the car to [dest], neither line leaving the other for more than
         *  [DRIVEN_APART_M]. The fastest of them when Google gave two. */
        fun drivenRoad(said: List<Route>, current: Route, traveledM: Double, car: LatLng, dest: LatLng): Route? = said.filter { r ->
            r.hasLiveTraffic && r.polyline.size >= 2 && endsAt(r.polyline.last(), dest) && startsAtCar(r.polyline, car) &&
                apart(r, current, 0.0).meters <= DRIVEN_APART_M && apart(current, r, traveledM).meters <= DRIVEN_APART_M
        }.minByOrNull { it.durationInTrafficSeconds ?: Double.MAX_VALUE }

        /** How much of a route lies on road another does not run on, and how long it takes there. */
        data class Apart(val meters: Double, val seconds: Double)

        /** [route] past [fromM], read against [other]'s line every [PART_STEP_M]: what lies farther
         *  than [PART_TOL_M] from it. The seconds are the route's own ([NavEngine.secondsBeyond]). */
        fun apart(route: Route, other: Route, fromM: Double): Apart {
            if (route.polyline.size < 2 || other.polyline.size < 2) return Apart(0.0, 0.0)
            val grid = app.vela.core.data.RouteGeometry.SegmentGrid(other.polyline, RouteProjection.cumulative(other.polyline))
            val cum = RouteProjection.cumulative(route.polyline)
            var meters = 0.0
            var seconds = 0.0
            var off = Double.NaN // where the stretch being read began
            var m = fromM.coerceAtLeast(0.0)
            fun close(at: Double) {
                if (off.isNaN()) return
                meters += at - off
                seconds += NavEngine.secondsBeyond(route, off) - NavEngine.secondsBeyond(route, at)
                off = Double.NaN
            }
            while (m < cum.last()) {
                if (grid.along(RouteProjection.pointAt(route.polyline, cum, m), PART_TOL_M) != null) close(m) else if (off.isNaN()) off = m
                m += PART_STEP_M
            }
            close(cum.last())
            return Apart(meters, seconds.coerceAtLeast(0.0))
        }

        /** How finely, and how close, a fresh route is read against the current line for where
         *  it parts from it ([partsAtM]); the same step and tolerance as `transferSpans`. */
        private const val PART_STEP_M = 25.0
        private const val PART_TOL_M = 35.0

        /** Span ends this close (meters) are the same span: a fresh fetch moves them a little. */
        private const val SPAN_SAME_M = 50.0

        /** Pieces of one level this close (meters) end to start are one stretch ([joinSpans]). */
        private const val SPAN_TOUCH_M = 0.5

        /** The steps the car has to be in place for: a turn it slows down for, or a ramp, an exit
         *  or a fork it needs the right lane for. A slight bend needs neither. Without the ramps a
         *  reroute at freeway speed kept an exit two seconds ahead and announced it too late. */
        private val PLACED_STEPS = setOf(
            ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT,
            ManeuverType.UTURN, ManeuverType.ROUNDABOUT,
            ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT, ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT,
            ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT,
        )

        /** Meters along [route] from [car] to its first step of [PLACED_STEPS]: 0 when the car is level
         *  with it or past it, null when the car is not on the line or there is no such step. A step
         *  sits where the engine puts it, at the sum of the step lengths before it. */
        fun firstTurnAheadM(route: Route, car: LatLng): Double? {
            val line = route.polyline
            if (line.size < 2) return null
            val cum = RouteProjection.cumulative(line)
            val (along, perp) = NavEngine.projectAlong(line, cum, car, 0.0, CAR_ON_CANDIDATE_ALONG_M)
            if (perp > CAR_ON_CANDIDATE_M) return null
            var at = 0.0
            route.maneuvers.forEachIndexed { i, m ->
                if (i > 0 && m.type in PLACED_STEPS) return (at - along).coerceAtLeast(0.0)
                at += m.distanceMeters
            }
            return null
        }

        /** The index of [route]'s first step of [PLACED_STEPS] after its departure, -1 for none:
         *  the step [firstTurnAheadM] measures to. */
        fun firstTurnIndex(route: Route): Int {
            val ms = route.maneuvers
            return ms.indices.firstOrNull { it > 0 && ms[it].type in PLACED_STEPS } ?: -1
        }

        /** True when a fresh reroute's first turn is too close for a driving car to make: under
         *  [REACH_S] seconds away at its speed, and never under [REACH_MIN_M]. The first line is
         *  said after "Rerouting", a second or more after the route lands. */
        fun turnOutOfReach(aheadM: Double?, speedMps: Double): Boolean =
            aheadM != null && speedMps >= NavEngine.HEADING_MIN_MPS && aheadM < maxOf(REACH_MIN_M, speedMps * REACH_S)

        /** How long until a car at [speedMps] is [LATE_TURN_PAST_M] past a turn [aheadM] ahead. */
        fun lateTurnWaitMs(aheadM: Double, speedMps: Double): Long =
            ((aheadM + LATE_TURN_PAST_M) / speedMps.coerceAtLeast(NavEngine.HEADING_MIN_MPS) * 1000.0).toLong()
        const val REACH_S = 5.0
        const val REACH_MIN_M = 25.0
        const val LATE_TURN_PAST_M = 10.0
        /** The car took a reroute's first turn when it is this near the line past it... */
        const val TOOK_TURN_M = 15.0
        /** ...at least this far past it... */
        const val TOOK_TURN_PAST_M = 5.0
        /** ...and going this near the line's way. */
        const val TOOK_TURN_DEG = 45.0
        /** At most this many more asks past a reroute's first turn ([followLate]). */
        const val LATE_TURN_ASKS = 2
        /** A turn-round ask again leaves at least this much of the reroute's deadline after its wait. */
        const val LATE_TURN_MIN_LEFT_MS = 1_500L

        /** Whether [car] is on [line] near its start: a route a recheck brings back has to begin
         *  where the car is, not where a dead-reckoned or held position put it. */
        fun startsAtCar(line: List<LatLng>, car: LatLng): Boolean {
            if (line.size < 2) return false
            val cum = RouteProjection.cumulative(line)
            val (_, perp) = NavEngine.projectAlong(line, cum, car, 0.0, CAR_ON_CANDIDATE_ALONG_M)
            return perp <= CAR_ON_CANDIDATE_M
        }
        const val FASTER_THRESHOLD_S = 90.0        // only offer if it saves real time
        /** ...and this share of the time left on the road being driven. */
        const val FASTER_MIN_SHARE = 0.1
        /** ...or this much, when the share is more: a tenth of a long drive is a lot of minutes. */
        const val FASTER_ENOUGH_S = 300.0
        /** Whether [savingS] is enough of the [leftS] left to offer a route for: [FASTER_MIN_SHARE] of
         *  it, or [FASTER_ENOUGH_S] if that is less (dial `fasterEnoughS`: 0 for the share alone). */
        fun enoughSaved(savingS: Double, leftS: Double): Boolean {
            val v = app.vela.core.config.CalibrationStore.latest.tune("fasterEnoughS", FASTER_ENOUGH_S)
            val enough = if (!v.isFinite()) FASTER_ENOUGH_S else if (v <= 0.0) Double.MAX_VALUE else v.coerceIn(FASTER_THRESHOLD_S, 3600.0)
            return savingS >= minOf(leftS * FASTER_MIN_SHARE, enough)
        }
        /** The road being driven and Google's route on it may lie apart this far in all: the way out
         *  of a lot, the last meters to the door. */
        const val DRIVEN_APART_M = 100.0
        /** The dial `fasterSameReply`: a faster route's saving is measured against Google's time for
         *  this road in the same reply, or against the stretches the two routes do not share. 0
         *  measures it against the drive's own time left, as before. */
        fun fasterSameReplyOn(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("fasterSameReply", 1.0) >= 0.5
        /** An offer nobody answered is dropped after this long (dial `fasterOfferTtlS`). The
         *  phone's card counts down 10 s; this is for when no card is counting. */
        const val FASTER_OFFER_TTL_S = 45.0
        /** The dial behind [FASTER_OFFER_TTL_S]: 0 never expires an offer, else 15 to 600 s. */
        /**
         * True when the turn a faster route takes off the road being driven, at [partAtM] meters
         * along it (null: where the car is), is less than [leadS] seconds at [speedMps], and less
         * than [minM], ahead of the car at [traveledM].
         */
        internal fun turnOffTooClose(partAtM: Double?, traveledM: Double, speedMps: Double, leadS: Double, minM: Double): Boolean {
            val at = partAtM ?: return true
            return at - traveledM < maxOf(minM, speedMps.coerceAtLeast(0.0) * leadS)
        }

        /** Dial `fasterTurnOff`: a faster route is offered only with its turn off this road far
         *  enough ahead, and goes when the car reaches it. */
        internal fun turnOffCheckOn(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("fasterTurnOff", 1.0) >= 0.5

        /** Dial `fasterTurnOffLeadS`: the least seconds ahead the turn must be when offered. */
        internal fun turnOffLeadS(): Double =
            app.vela.core.config.CalibrationStore.latest.tune("fasterTurnOffLeadS", FASTER_TURN_OFF_LEAD_S).takeIf { it.isFinite() }?.coerceIn(0.0, 60.0) ?: FASTER_TURN_OFF_LEAD_S

        /** Dial `fasterTurnOffMinM`: the least meters ahead the turn must be when offered. */
        internal fun turnOffMinM(): Double =
            app.vela.core.config.CalibrationStore.latest.tune("fasterTurnOffMinM", FASTER_TURN_OFF_MIN_M).takeIf { it.isFinite() }?.coerceIn(0.0, 2000.0) ?: FASTER_TURN_OFF_MIN_M

        /** Dial `fasterTurnOffDropS`: an offer up goes once its turn is this many seconds ahead. */
        internal fun turnOffDropS(): Double =
            app.vela.core.config.CalibrationStore.latest.tune("fasterTurnOffDropS", FASTER_TURN_OFF_DROP_S).takeIf { it.isFinite() }?.coerceIn(0.0, 30.0) ?: FASTER_TURN_OFF_DROP_S

        const val FASTER_TURN_OFF_LEAD_S = 12.0
        const val FASTER_TURN_OFF_MIN_M = 150.0
        const val FASTER_TURN_OFF_DROP_S = 4.0
        const val FASTER_DROP_MIN_M = 40.0

        internal fun fasterOfferTtlMs(): Long {
            val v = app.vela.core.config.CalibrationStore.latest.tune("fasterOfferTtlS", FASTER_OFFER_TTL_S)
            return if (!v.isFinite() || v <= 0.0) 0L else (v.coerceIn(15.0, 600.0) * 1000).toLong()
        }
        const val FASTER_CHIME_LEAD_MS = 450L       // the faster-route chime, then the spoken offer
        const val REROUTE_COOLDOWN_MS = 10_000L    // min gap between ADOPTED reroutes (no reroute storms)
        /** The gap after a reroute whose route the car never joined ([rerouteCooldownMs]). */
        const val REROUTE_COOLDOWN_UNJOINED_MS = 3_000L
        /** Meters along an adopted route that count as having joined it. */
        const val JOINED_M = 50.0
        /** A route that turns the car round is asked again this often, this long apart, while the
         *  car moves at least [BACK_ASK_MIN_MPS]. */
        const val BACK_ASKS = 2
        const val BACK_ASK_WAIT_MS = 3_000L
        const val BACK_ASK_MIN_MPS = 4.0
        /** A stopped car keeps its moving course for a reroute this far from where it showed it. */
        const val HELD_COURSE_MAX_M = 25.0
        /** The car's track ([track]): how much is kept, and how far apart its points are. */
        const val TRACK_KEEP_M = 300.0
        const val TRACK_STEP_M = 5.0
        // Deadline on one reroute FETCH: generous next to Google's 1-3 s but far under the retry
        // ladders' worst case; past it the position the request was computed from is stale anyway.
        const val REROUTE_FETCH_TIMEOUT_MS = 20_000L
        // Slack past the deadline before a still-running reroute job is declared wedged.
        const val REROUTE_STUCK_GRACE_MS = 5_000L
        // After this many reroute attempts in a row have come back with nothing, stop being lean
        // and use the FULL planning ladder - see [rerouteAttempt].
        const val REROUTE_ESCALATE_AFTER = 2
        // Deadline for an escalated attempt: the ladder makes several tries, so the lean deadline
        // would cut it off mid-way and we would never see the retry pay off.
        const val REROUTE_LADDER_TIMEOUT_MS = 40_000L

        /**
         * May a reroute start right now? Pure so the rule that broke in issue #258 is pinned by a
         * test instead of living inside a coroutine that needs a device to exercise.
         *
         * Single-flight is right, but it must never be PERMANENT: a fetch wedged in
         * non-cancellable I/O outlives its own deadline, and treating that job as "in flight"
         * forever rejected every later reroute for the rest of the drive - the spinner that only
         * a nav restart cleared. Past the deadline plus a grace window the job is declared dead.
         */
        fun rerouteGate(
            jobActive: Boolean,
            jobStartedMs: Long,
            lastAdoptMs: Long,
            now: Long,
            // The deadline THIS attempt is running under - an escalated attempt is allowed longer,
            // and judging it by the lean deadline would declare a healthy fetch wedged and kill it.
            deadlineMs: Long = REROUTE_FETCH_TIMEOUT_MS,
            cooldownMs: Long = REROUTE_COOLDOWN_MS,
        ): RerouteGate = when {
            jobActive && now - jobStartedMs >= deadlineMs + REROUTE_STUCK_GRACE_MS ->
                RerouteGate.ABANDON_STUCK_AND_START
            jobActive -> RerouteGate.SKIP_IN_FLIGHT
            now - lastAdoptMs < cooldownMs -> RerouteGate.SKIP_COOLDOWN
            else -> RerouteGate.START
        }
        /** Does a request the gate turned away need the off-route latch cleared so a later fix can
         *  ask again? Only the cooldown: an in-flight job ends by adopting (fresh state), failing
         *  (clears the latch itself) or being abandoned past its deadline. */
        fun rerouteSkipRetries(gate: RerouteGate): Boolean = gate == RerouteGate.SKIP_COOLDOWN

        // Time an attempt keeps for itself after the directions fetch: naming a provisional top
        // and the bookkeeping. The fetch's budget is the deadline minus this.
        const val REROUTE_FINISH_RESERVE_MS = 4_000L
        // Naming gives up this long before the attempt's deadline, so a slow snap cannot turn a
        // good reply into a timeout.
        const val REROUTE_NAME_SLACK_MS = 500L

        /** How the next reroute attempt should be made, given how many have just failed. [budgetMs]
         *  is what the directions fetch itself may spend (issue #557). */
        data class RerouteAttempt(val urgent: Boolean, val timeoutMs: Long) {
            val budgetMs: Long get() = timeoutMs - REROUTE_FINISH_RESERVE_MS
        }

        /**
         * Reroute attempts start LEAN and ESCALATE (issue #258, second cause).
         *
         * A mid-drive reroute is `urgent`, which means a SINGLE-SHOT fetch with no retry ladder -
         * deliberately, because the full ladder used to outlive the deadline on a weak link and got
         * canceled just as it was about to succeed (issues #185/#236). But a single shot on a
         * genuinely flaky link can fail over and over, and nothing ever escalated: the driver sat
         * on "Re-routing" through attempt after attempt, while ENDING NAV AND STARTING AGAIN worked
         * first time - because a fresh plan is not urgent and gets the 3-try ladder. That is
         * exactly the reported workaround, and it is a different fault from the wedged job the
         * gate above handles.
         *
         * So: the first couple of attempts stay lean and fast, and after that we spend the time and
         * use the full ladder. Fast when the network is merely blipping, thorough when it is bad.
         */
        fun rerouteAttempt(failStreak: Int): RerouteAttempt =
            if (failStreak >= REROUTE_ESCALATE_AFTER) RerouteAttempt(urgent = false, timeoutMs = REROUTE_LADDER_TIMEOUT_MS)
            else RerouteAttempt(urgent = true, timeoutMs = REROUTE_FETCH_TIMEOUT_MS)

        const val REROUTE_SPEAK_MIN_MS = 30_000L   // "Rerouting" spoken at most this often (retries are silent)
        /** A drive starts "rolling" ([rollingOpener]) when the car is this near the route... */
        const val START_ROLLING_M = 40.0
        /** ...and going within this of its way. */
        const val START_ROLLING_DEG = 45.0
        const val START_REPLAN_M = 150.0           // Start this far from the route plans again from the car, quietly
        const val RESUME_BARE_M = 60.0             // a resumed drive says the step ahead without its distance this close
        const val BACK_ON_COURSE_HITS = 2          // consecutive on-corridor fixes before an in-flight reroute
                                                   // is abandoned as "back on course" — >1 so a single grazing
                                                   // fix can't kill a legitimate missed-turn reroute (tune from
                                                   // a real u-turn capture; 2 filters grazes, catches rejoins)
        // A reroute/faster candidate must actually END near the destination — a truncated or wrong route
        // (its last point miles from dest) is the "10 min away, wrong final step" bug; never swap to it.
        const val REACH_TOLERANCE_M = 500.0
        // …and it can't be implausibly short: the same trip can't suddenly take <40% of the time left
        // (that's a bad route, not real traffic). Guards the faster-route offer from a bogus short ETA.
        const val MIN_PLAUSIBLE_ETA_FRACTION = 0.4
        // Fire the per-stop cue when along-route progress gets within this of the stop's mark (as you pass).
        const val STOP_ARRIVE_TOL_M = 25.0
        /** Progress farther than this in ONE fix is a jump, not driving (1 Hz fixes at highway
         *  speed move about 35 m). */
        const val STOP_SKIP_JUMP_M = 250.0
        /** ...and only at a speed no car reaches, so ground covered over a GPS gap is not a jump. */
        const val STOP_SKIP_SPEED_MPS = 70.0
        /** An unmarked stop is reached within this of its pin. */
        const val STOP_NEAR_PIN_M = 250.0
        /** The parking-lot lookup's whole budget: a tile or two from the map's store or its host. */
        const val LOT_LOOKUP_TIMEOUT_MS = 8_000L

        /** The seed state of a drive that has just taken [route]: at its start, [tripSeconds] to go. */
        private fun seedNav(route: Route, tripSeconds: Double) =
            NavState(remainingDistance = route.distanceMeters, remainingDuration = tripSeconds)

        /** The index in the stop list of the stop a drive at [traveledM] is heading for: the first
         *  stop not yet passed ([NavEngine.stopsPassed]) that is not a silent via, or -1 when there
         *  is none or it has no mark on this route (it cannot be measured, so the bar keeps the
         *  whole trip rather than give a later stop's figures under the wrong name). */
        fun nextStopIndex(silent: List<Boolean>, marks: List<Double?>, passed: Int, traveledM: Double): Int {
            var i = NavEngine.stopsPassed(marks, silent.size, passed, traveledM, STOP_ARRIVE_TOL_M)
            while (i < silent.size && silent[i]) i++
            return if (i < silent.size && marks.getOrNull(i) != null) i else -1
        }

        /**
         * The figures to the next stop for a drive at [nav] on [route] (the engine's own state, not
         * yet scaled), or null with no measurable stop ahead. The distance is along the route to the
         * stop's mark. The time is the engine's remaining time less what lies beyond the mark
         * ([NavEngine.secondsBeyond]: pro-rated over the maneuvers' legs exactly as the whole
         * trip's is, so it reaches zero at the mark), times the leg's own scale
         * ([NavEngine.legScale]: a route that carries its legs' own times, as Google's answer to a
         * trip through stops does, starts the countdown at that leg's figure instead of the trip's
         * even share), and it takes the live calibration [etaScale] the whole trip's published time
         * carries. Neither figure can exceed the whole trip's.
         *
         * A stop with no mark is measured to its place from [NavEngine.stopFigureMarks] (the end of
         * its leg, or the nearest point of the line), and the bar moves on past it there. Not when
         * [placeUnmarked] is false: the marks are held for a stops edit whose route has not landed,
         * and [route] is the old one, whose legs end at the old stops.
         */
        fun nextStop(
            route: Route, stops: List<NavStop>, marks: List<Double?>, passed: Int, nav: NavState, etaScale: Double = 1.0,
            placeUnmarked: Boolean = true,
        ): NextStop? {
            val shown = if (placeUnmarked && marks.any { it == null } && NavEngine.stopBarUnmarked())
                NavEngine.stopFigureMarks(route, stops.map { it.location }, marks) else marks
            val i = nextStopIndex(stops.map { it.silent }, shown, passed, nav.traveledM)
            if (i < 0) return null
            val mark = shown[i] ?: return null
            val tripS = nav.remainingDuration * etaScale
            // The stop's leg starts at the stop before it that has a mark (a silent via is one
            // too), or at the route's start.
            val legStart = (0 until i).mapNotNull { shown[it] }.lastOrNull() ?: 0.0
            val toMark = nav.remainingDuration - NavEngine.secondsBeyond(route, mark)
            return NextStop(
                label = stops[i].label,
                distanceM = (mark - nav.traveledM).coerceIn(0.0, nav.remainingDistance.coerceAtLeast(0.0)),
                seconds = (toMark * NavEngine.legScale(route, mark, legStart) * etaScale).coerceIn(0.0, tripS.coerceAtLeast(0.0)),
                atM = mark,
            )
        }

        /** Primary + secondary display lines for a destination, robust to partial data. Offline
         *  routing often has no business name — just "123 Main St" from the offline geocoder, a
         *  bare street from the street-fallback tier, or nothing but the tapped point. Primary =
         *  the name, else the address, else the raw coordinates (something always shows).
         *  Secondary = the address only when it adds something the primary line doesn't already
         *  say (an address search's "name" IS its address — don't print it twice). */
        fun destinationDisplay(name: String?, address: String?, dest: LatLng?): Pair<String, String?> {
            val n = name?.trim().orEmpty()
            val a = address?.trim().orEmpty()
            val primary = n.ifBlank {
                a.ifBlank {
                    dest?.let { String.format(java.util.Locale.US, "%.5f, %.5f", it.lat, it.lng) }.orEmpty()
                }
            }
            val secondary = a.takeIf { it.isNotBlank() && !it.equals(primary, ignoreCase = true) }
            return primary to secondary
        }
    }
}

/**
 * What the voice says on taking [faster]: "Taking the faster route." and its first step
 * ([firstSpoken]), unless that step is the departure. The car is already on the road: a bare
 * departure said "Taking the faster route. Start your route." on a freeway (user drive
 * 2026-12-02), and the line the engine says next for the road ahead waited behind it.
 */
internal fun fasterRouteLine(faster: Route, firstSpoken: String): String {
    val words = app.vela.core.i18n.NavStringsRegistry.current()
    val first = faster.maneuvers.firstOrNull()
    return if (first == null || first.type == ManeuverType.DEPART || firstSpoken.isBlank()) words.fasterRoute("").trim()
    else words.fasterRoute(firstSpoken)
}
