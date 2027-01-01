package app.vela.car.screen

import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.vela.car.CarMapRenderer
import app.vela.car.ManeuverMapper
import app.vela.service.NavigationService
import kotlinx.coroutines.launch
import app.vela.car.appString

/** The active-guidance car screen: renders [NavSession] state into a [NavigationTemplate]
 *  (route map surface + next-maneuver card + destination ETA). Voice already speaks from NavSession.
 *  The action strip is icon-only: the voice button, which steps on, alerts only and off (its slot
 *  goes to a titled "Faster -N min" offer when one is pending), and a red end button that stops
 *  the session.
 *
 *  When the drive arrives, at the moment the phone's arrival card shows (the session's arrival,
 *  SPEC 4.6), the screen stays as the arrival card: "You've arrived" with the destination's name
 *  and address in the card's place, a Save parking button that saves the car's position as the
 *  phone's arrival card does, and Done, which ends the arrival on the phone too. Done on the phone
 *  ends it here. */
class ActiveNavCarScreen(carContext: CarContext, private val deps: CarDeps) :
    Screen(carContext), DefaultLifecycleObserver {

    // Leave the nav screen at most once — on arrival OR when nav stops (from here or elsewhere).
    private var left = false

    private val navManager by lazy { carContext.getCarService(NavigationManager::class.java) }
    // The host only renders the RoutingInfo turn card once the app DECLARES it is navigating via
    // NavigationManager.navigationStarted() (the DestinationTravelEstimate shows without it — which
    // is why the ETA appeared but the next-turn banner never did). navigationStarted/Ended must be
    // balanced (a second navigationStarted() before navigationEnded() throws), so gate on this flag.
    private var navDeclared = false
    private var lastTripKey = ""
    private var lastTripMs = 0L
    private var callbackSet = false
    // The last width rule the turn card took, logged when it changes, and the per-step latch.
    private var lastNarrow: Boolean? = null
    private val narrowLatch = ManeuverMapper.NarrowLatch()
    // The drive arrived: the arrival card, until Done here or on the phone, or a new drive.
    private var arrival: Arrival? = null

    /** What the arrival card shows: the destination, and whether Save parking was tapped. */
    private class Arrival(val name: String, val address: String) {
        var parked = false
    }

    init {
        lifecycle.addObserver(this)
        // Re-render on each nav-state change (state emits ~1 Hz during guidance). An arrival turns
        // the screen into the arrival card; the end of the drive or of the arrival pops it.
        lifecycleScope.launch {
            deps.navSession.state.collect { s ->
                // The host can be gone a moment before this screen is (a car disconnecting). Its
                // calls then throw, and a throw here ended the app on the phone.
                try {
                    when {
                        left -> Unit
                        s.arrived -> if (arrival == null) {
                            arrival = Arrival(s.destinationLabel, s.destinationAddress)
                            endNavDeclaration()
                            // The map follows the car as on the landing, with the limit sign.
                            deps.mapRenderer(carContext).setDriveScreen(true)
                            android.util.Log.i("VelaCar", "arrived: the arrival card")
                            invalidate()
                        }
                        !s.navigating -> {
                            left = true
                            endNavDeclaration()
                            screenManager.pop()
                        }
                        else -> {
                            // A new drive while the arrival card was up: back to guidance.
                            if (arrival != null) {
                                arrival = null
                                deps.mapRenderer(carContext).setDriveScreen(false)
                            }
                            declareNavStartedIfNeeded()
                            invalidate()
                        }
                    }
                } catch (e: androidx.car.app.HostException) {
                    android.util.Log.i("VelaCar", "car host call failed: ${e.message}")
                }
            }
        }
    }

    /** Set the required callback (once) and declare navigation started so the host renders the turn
     *  card. The callback MUST be set before navigationStarted(); the host calls onStopNavigation()
     *  when it (not the user's End button) wants nav to stop. */
    private fun declareNavStartedIfNeeded() {
        if (!callbackSet) {
            runCatching {
                navManager.setNavigationManagerCallback(object : NavigationManagerCallback {
                    override fun onStopNavigation() {
                        // The host also calls this when the car disconnects, after the session and
                        // this screen are gone, and that ended the drive on the phone too: a loose
                        // cable or a wireless dropout stopped guidance. Only a stop while the car is
                        // connected (another navigation app starting) ends it.
                        if (!app.vela.car.CarBridge.live || lifecycle.currentState == androidx.lifecycle.Lifecycle.State.DESTROYED) {
                            android.util.Log.i("VelaCar", "car left during a drive; the drive goes on")
                            return
                        }
                        stopNav()
                    }
                    override fun onAutoDriveEnabled() {}
                })
            }.onSuccess { callbackSet = true }
        }
        if (callbackSet && !navDeclared && deps.navSession.state.value.navigating) {
            runCatching { navManager.navigationStarted() }.onSuccess { navDeclared = true }
        }
    }

    private fun endNavDeclaration() {
        if (navDeclared) {
            runCatching { navManager.navigationEnded() }
            navDeclared = false
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        // Claim the surface with the SHARED renderer + nav mode (route + puck, follow). Never clear it
        // on stop and never stop the collector here — the shared renderer lives for the session (a stop
        // here would race the next screen's start); VelaCarSession stops it on destroy.
        val renderer = deps.mapRenderer(carContext)
        renderer.follow() // nav mode: draws from NavSession.navigating
        if (arrival != null) renderer.setDriveScreen(true)
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(renderer)
        renderer.start()
        // Declare navigation to the host now (nav is active by the time this screen shows) so the
        // first template already carries a rendered turn card, not just the ETA.
        declareNavStartedIfNeeded()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        // Balance the navigationStarted() declaration if the screen tears down without a terminal
        // state pass (e.g. the whole car session ends) — leaving it "started" would wedge the host's
        // nav state for the next session. onDestroy (not onStop) so a transient cover during nav
        // doesn't prematurely retract the turn card.
        endNavDeclaration()
    }

    override fun onGetTemplate(): Template {
        arrival?.let { return arrivalTemplate(it) }
        val s = deps.navSession.state.value
        val imperial = app.vela.ui.Units.imperial.value
        val mans = s.route?.maneuvers
        // Off the route (rerouting, or no signal to reroute with) the card says so, as the phone's
        // does, and the missed turn shows nowhere: not on the card, nor in the cluster's trip.
        // Away from a GPX track the card is the way to it at the distance to it (shownStep).
        // The card leads with what the phone's does (CardSteps.lead), the stop included: while the
        // next step waits for the stop before it, the card is the stop, named as on the bar.
        val lead = app.vela.core.nav.CardSteps.lead(s.nav, s.nextStop?.label)
        val off = app.vela.core.nav.CardSteps.offLine(s.nav)
        val toTrack = lead is app.vela.core.nav.CardSteps.Lead.ToTrack
        val stopCard = lead is app.vela.core.nav.CardSteps.Lead.Stop
        val shown = ManeuverMapper.shownStep(lead, s.nav.stepIndex, mans, s.maneuverText)
        // A street in a script the app's language cannot read shows its Latin name, as on the
        // phone's card (DriveNames): on the card, the "then" step, the pill and the cluster. The
        // stop's name is a place name and shows as it is, as on the phone's card.
        val latin = app.vela.ui.nav.DriveNames.dict(deps.voiceGuide.roadNameLatin, s.route)
        val next = shown?.first?.let { if (stopCard) it else app.vela.ui.nav.DriveNames.step(it, latin) }
        val toNextM = shown?.second ?: s.nav.distanceToNextManeuver
        // The "then …" junction preview: the step after, past a roundabout's own exit step; behind
        // a stop, the step that waits for it.
        val thenAt = ManeuverMapper.thenStep(lead, s.nav.stepIndex, mans)
        val then = thenAt?.first?.let { app.vela.ui.nav.DriveNames.step(it, latin) }
        val thenGap = thenAt?.second ?: 0.0

        // The road you are on, for the cluster (Trip.currentRoad); the car map draws it as a pill.
        val currentRoad = app.vela.car.CarRoadName.of(s) { app.vela.ui.nav.DriveNames.text(it, latin) }
        // Shorter texts for each step's cue (car API 2), and on a narrow map the card leads with the
        // place: in split screen the host cuts the cue rather than pick a shorter one (issue #1090).
        val variants = carContext.carAppApiLevel >= 2
        val mapDp = deps.mapRenderer(carContext).visibleWidthDp()
        // Lanes and the "then" step from the phone's speed-scaled distance (about 1 km at highway
        // speed), so the two cards in one car change together.
        val laneShow = app.vela.core.nav.TurnCard.laneShowM(deps.mapRenderer(carContext).shownSpeedMps())
        // Keyed by identity: a route's equals would compare every point once a second. The stop's
        // card is made anew each time, so it is keyed by the step that waits for it.
        val cardKey: Any = if (stopCard) "stop ${s.nav.stepIndex}" else System.identityHashCode(shown?.first)
        val narrow = narrowLatch.of(System.identityHashCode(s.route) to cardKey, ManeuverMapper.narrowCue(mapDp))
        if (narrow != lastNarrow) {
            lastNarrow = narrow
            android.util.Log.i("VelaCar", "turn card for a $mapDp dp map leads with ${if (narrow) "the place" else "the sentence"}")
        }
        val info: androidx.car.app.navigation.model.NavigationTemplate.NavigationInfo =
            if (s.paused) androidx.car.app.navigation.model.MessageInfo.Builder(carContext.appString(app.vela.R.string.car_paused)).build()
            else if (off != null) offLineInfo(off, s.nav.backToRoute)
            else ManeuverMapper.routingInfo(next, then, toNextM, imperial, variants, narrow, thenGap, laneShow)
        val activeCard = !s.paused && off == null && next != null
        deps.mapRenderer(carContext).setTurnCardExtras(
            lanes = activeCard && toNextM <= laneShow && app.vela.ui.CarLanes.on.value && next.lanes.isNotEmpty(),
            then = activeCard && then != null && ManeuverMapper.thenShown(thenGap, toNextM, laneShow),
        )
        // What the car's card shows, for the recorded drive (TripLog `C`), when it changes.
        if (next != null && !toTrack) app.vela.diag.CardLog.car(s.route, s.nav.stepIndex, next, then, toNextM, narrow, app.vela.ui.CarLanes.on.value, s.paused, thenGap, laneShow)
        // The grade of the trip ahead, as the phone's bar takes it (TripTraffic).
        val tripGrade = s.tripTraffic(android.os.SystemClock.elapsedRealtime(), deps.navSession.trafficStale).grade
        val estimate = ManeuverMapper.destinationEstimate(
            s.remainingDistance, s.remainingDuration, System.currentTimeMillis(), imperial,
            traffic = tripGrade,
        )
        // With a stop ahead the estimate on screen is the stop's, as on the phone's bar, named
        // where the host can show a line with it (car API 5).
        val toStop = s.nextStop
        val stopName = toStop?.label?.ifBlank { carContext.appString(app.vela.R.string.nav_bar_your_stop) }
        val stopEstimate = toStop?.let { ManeuverMapper.destinationEstimate(it.distanceM, it.seconds, System.currentTimeMillis(), imperial) }
        val shownEstimate = toStop?.let {
            ManeuverMapper.destinationEstimate(
                it.distanceM, it.seconds, System.currentTimeMillis(), imperial,
                tripText = if (carContext.carAppApiLevel >= 5) carContext.appString(app.vela.R.string.nav_bar_to_stop, stopName) else null,
                traffic = tripGrade,
            )
        } ?: estimate

        // Feed the host's navigation DATA channel (a Trip), separate from the template's RoutingInfo.
        // Gearhead logged "No corresponding nav client source / Unable to send navigation status"
        // without it — on this Honda the turn card appears gated on the Trip data, not just the
        // template. Best-effort; guarded so a build/host hiccup can't blank the template.
        // Sent when what it shows has changed, and at most about once a second: the host drops
        // faster updates ("Rate limiting turn event message"), and the template is rebuilt on
        // every navigation state, which can be several times a second.
        val shownStep = ManeuverMapper.carDistance(toNextM, imperial)
        val tripKey = "$off|$toTrack|$stopCard|${s.nav.stepIndex}|${shownStep.displayDistance}|${shownStep.displayUnit}|" +
            "${(s.remainingDuration / 60).toInt()}|${(s.remainingDistance / 100).toInt()}|" +
            "${toStop?.let { (it.seconds / 60).toInt() }}|${toStop?.let { (it.distanceM / 100).toInt() }}|${toStop?.label}|$currentRoad"
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (navDeclared && (next != null || off != null) && tripKey != lastTripKey && nowMs - lastTripMs >= TRIP_MIN_GAP_MS) {
            lastTripKey = tripKey
            lastTripMs = nowMs
            runCatching {
                val secsToStep = if (s.remainingDistance > 0.0)
                    s.remainingDuration * (toNextM / s.remainingDistance) else 0.0
                val trip = androidx.car.app.navigation.model.Trip.Builder()
                    .apply {
                        // Off the route the trip is loading: a loading trip carries no step.
                        if (next == null) setLoading(true)
                        else addStep(
                            ManeuverMapper.carStep(next, lanes = toNextM <= laneShow, variants = variants),
                            ManeuverMapper.stepEstimate(toNextM, secsToStep, System.currentTimeMillis(), imperial),
                        )
                    }
                    .apply { currentRoad?.let { setCurrentRoad(it) } }
                    // Destinations go in order of arrival: the next stop, then the trip's end.
                    .apply {
                        if (stopEstimate != null && stopName != null) addDestination(
                            androidx.car.app.navigation.model.Destination.Builder().setName(stopName).build(),
                            stopEstimate,
                        )
                    }
                    .addDestination(
                        androidx.car.app.navigation.model.Destination.Builder()
                            .setName(s.destinationLabel.ifBlank { "Destination" })
                            .build(),
                        estimate,
                    )
                    .build()
                navManager.updateTrip(trip)
            }
        }

        val strip = ActionStrip.Builder()
        // A faster-route offer (when present) comes first as a tappable "Faster −N min", beside the
        // voice button, not in its place: while an offer stood, the car had no way to mute (#927).
        val faster = s.fasterRoute
        if (faster != null && s.fasterSavingSeconds >= 60) {
            val mins = app.vela.core.nav.NavSession.savedMinutes(s.fasterSavingSeconds)
            strip.addAction(
                Action.Builder()
                    .setTitle(carContext.appString(app.vela.R.string.car_faster_route, mins))
                    .setOnClickListener { deps.navSession.acceptFasterRoute(app.vela.core.nav.NavSession.FasterBy.CAR); invalidate() }
                    .build(),
            )
        }
        // ICONS, NOT TITLES (a real head unit, 2026-09-22): a titled action is drawn as a text
        // pill ("Mute", "Pause", "End" across the top of the map); every template nav app and
        // Google's own car UI use round icon buttons, and the icon says what the text said.
        // The glyph is the mode, and a tap steps On, Alerts only, Off as the phone's does (#842).
        val voice = deps.voiceGuide
        val glyph = when {
            !voice.muted -> app.vela.R.drawable.ic_car_unmute
            voice.alertsOnly -> app.vela.R.drawable.ic_car_alerts
            else -> app.vela.R.drawable.ic_car_mute
        }
        strip.addAction(
            carAction(glyph) { app.vela.car.CarVoice.step(carContext, voice); invalidate() },
        )
        // Two buttons up here (user 2026-10-15, after a side-by-side with Google's car screen):
        // mute and end. Pause and the search along the route stay on the phone, where a drive is
        // paused and stops are added; four round buttons over the map read as clutter on a car.
        // A plain button, not the strip's primary action: in the compact layout the host sets the
        // primary action beside its trip card, which has its own X that ends the drive (#1190).
        strip.addAction(carAction(app.vela.R.drawable.ic_car_close) { stopNav() })

        // Map controls: recenter (re-follow the puck) and the overview. The zoom buttons came
        // with the phone-parity work (#749) and went with the clutter cut above; a pinch zooms
        // on units that take one, and the drive's zoom follows speed anyway.
        val mapStrip = ActionStrip.Builder()
            .addAction(carAction(app.vela.R.drawable.ic_car_recenter) { deps.mapRenderer(carContext).follow() })
            // Overview: the whole remaining route framed, tap again (or recenter) to follow again.
            .addAction(carAction(app.vela.R.drawable.ic_car_overview) { deps.mapRenderer(carContext).toggleOverview() })
            .build()

        return NavigationTemplate.Builder()
            .setNavigationInfo(info)
            .setBackgroundColor(ManeuverMapper.TURN_CARD)
            .setDestinationTravelEstimate(shownEstimate)
            .setActionStrip(strip.build())
            .setMapActionStrip(mapStrip)
            .build()
    }

    /**
     * The arrival card: the phone card's "You've arrived" with the destination's name and its
     * address when that adds anything, the flag the turn card showed for the arrival, Save
     * parking (only after a drive, with the phone's parking button on, as the phone offers it)
     * and Done. The host draws a titled action as a text pill; Done is the primary one. The map's
     * strip is the landing's: recenter and zoom.
     */
    private fun arrivalTemplate(a: Arrival): Template {
        val lines = arrivalLines(a.name, a.address)
        val info = androidx.car.app.navigation.model.MessageInfo.Builder(carContext.appString(app.vela.R.string.nav_arrived))
            .apply { if (lines.isNotEmpty()) setText(lines.joinToString("\n")) }
            .apply { ManeuverMapper.arrivalIcon()?.let { setImage(it) } }
            .build()
        val strip = ActionStrip.Builder()
        if (app.vela.ui.ParkingButton.on.value && deps.navSession.travelMode == app.vela.core.model.TravelMode.DRIVE) {
            strip.addAction(
                Action.Builder()
                    .setTitle(carContext.appString(if (a.parked) app.vela.R.string.car_parking_saved else app.vela.R.string.car_save_parking))
                    .setOnClickListener { saveParking(a) }
                    .build(),
            )
        }
        strip.addAction(
            Action.Builder()
                .setTitle(carContext.appString(app.vela.R.string.nav_done))
                .setFlags(Action.FLAG_PRIMARY)
                .setOnClickListener { finishArrival() }
                .build(),
        )
        val renderer = deps.mapRenderer(carContext)
        val mapStrip = ActionStrip.Builder()
            .addAction(carAction(app.vela.R.drawable.ic_car_recenter) { renderer.follow() })
            .addAction(carAction(app.vela.R.drawable.ic_car_zoom_in) { renderer.zoomBy(1.0) })
            .addAction(carAction(app.vela.R.drawable.ic_car_zoom_out) { renderer.zoomBy(-1.0) })
            .build()
        return NavigationTemplate.Builder()
            .setNavigationInfo(info)
            .setBackgroundColor(ManeuverMapper.TURN_CARD)
            .setActionStrip(strip.build())
            .setMapActionStrip(mapStrip)
            .build()
    }

    /** Save parking: the car's own position as the parking spot, the phone's arrival card's save
     *  ([app.vela.car.CarParking]). Once saved, the button says so and does nothing more. */
    private fun saveParking(a: Arrival) {
        if (a.parked) return
        val at = deps.mapRenderer(carContext).lastFix() ?: deps.locationProvider.startFix()?.at
        if (at == null) {
            runCatching { androidx.car.app.CarToast.makeText(carContext, carContext.appString(app.vela.R.string.map_parking_no_fix), androidx.car.app.CarToast.LENGTH_SHORT).show() }
            return
        }
        app.vela.car.CarParking.save(carContext.applicationContext, at)
        a.parked = true
        runCatching { androidx.car.app.CarToast.makeText(carContext, carContext.appString(app.vela.R.string.map_parking_saved), androidx.car.app.CarToast.LENGTH_SHORT).show() }
        invalidate()
    }

    /** Done: the arrival ends, here and on the phone, as the phone card's Done ends it. The
     *  session's state then pops this screen. */
    private fun finishArrival() {
        deps.navSession.stop()
        runCatching { NavigationService.stop(carContext.applicationContext) }
    }

    /** The card off the route: the phone card's "Rerouting" or "No signal", the latter with where
     *  the route is. */
    private fun offLineInfo(off: app.vela.core.nav.CardSteps.OffLine, back: app.vela.core.nav.BackToRoute?): androidx.car.app.navigation.model.MessageInfo {
        val title = carContext.appString(
            if (off == app.vela.core.nav.CardSteps.OffLine.NO_SIGNAL) app.vela.R.string.nav_no_signal else app.vela.R.string.nav_rerouting,
        ).replaceFirstChar { it.titlecase(java.util.Locale.getDefault()) }
        return androidx.car.app.navigation.model.MessageInfo.Builder(title)
            .apply { back?.let { setText(carContext.appString(app.vela.ui.nav.backToRouteRes(it.side), app.vela.ui.formatDistance(it.meters))) } }
            .build()
    }

    private fun carIcon(iconRes: Int): androidx.car.app.model.CarIcon =
        androidx.car.app.model.CarIcon.Builder(
            androidx.core.graphics.drawable.IconCompat.createWithResource(carContext, iconRes),
        ).build()

    private fun carAction(iconRes: Int, onClick: () -> Unit): Action =
        Action.Builder().setIcon(carIcon(iconRes)).setOnClickListener(onClick).build()

    private fun stopNav() {
        // Only stop — the state collector observes navigating=false and pops once (no double-pop).
        deps.navSession.stop()
        runCatching { NavigationService.stop(carContext.applicationContext) }
    }

    internal companion object {
        /** The least time between two trip updates. Android Auto drops them faster than this. */
        const val TRIP_MIN_GAP_MS = 1_000L

        /** The arrival card's lines under "You've arrived": the destination's name, and its address
         *  when that is not the name again, as the phone's arrival card shows them. */
        fun arrivalLines(name: String, address: String): List<String> = listOfNotNull(
            name.takeIf { it.isNotBlank() },
            address.takeIf { it.isNotBlank() && !it.equals(name, ignoreCase = true) },
        )
    }
}
