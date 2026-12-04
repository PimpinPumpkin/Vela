package app.vela.car.screen

import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.ItemList
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.vela.R
import app.vela.car.ManeuverMapper
import app.vela.car.UpcomingTurns
import app.vela.car.rows
import app.vela.car.upcomingTurnsTemplate
import app.vela.core.nav.NavSession
import app.vela.service.NavigationService
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The active-guidance car screen: renders [NavSession] state into a [NavigationTemplate]
 *  (route map surface + next-maneuver card + destination ETA). Voice already speaks from NavSession.
 *  The voice button and End stay available with a faster-route offer and while inspecting turns. */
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
    private val renderer by lazy { deps.mapRenderer(carContext) }
    private var turnList: TurnList? = null
    private val turnLimit by lazy {
        carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_PLACE_LIST)
    }

    init {
        lifecycle.addObserver(this)
        // Re-render on each nav-state change (state emits ~1 Hz during guidance); pop when the trip
        // ends. Voice already announces the arrival, so returning to the landing screen is enough.
        lifecycleScope.launch {
            deps.navSession.state.collect { s ->
                // The host can be gone a moment before this screen is (a car disconnecting). Its
                // calls then throw, and a throw here ended the app on the phone.
                try {
                    val list = turnList
                    if (!left && (s.arrived || !s.navigating)) {
                        left = true
                        endNavDeclaration()
                        finish()
                        list?.finish()
                    } else if (!left) {
                        declareNavStartedIfNeeded()
                        if (list != null && !list.window.isCurrent(s)) list.finish()
                        else (list ?: this@ActiveNavCarScreen).invalidate()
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
        renderer.follow()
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

    override fun onGetTemplate(): Template = driveTemplate(null)

    private fun driveTemplate(list: TurnList?): Template {
        val s = deps.navSession.state.value
        val imperial = app.vela.ui.Units.imperial.value
        val turns = s.route?.maneuvers
        val next = turns?.getOrNull(s.nav.stepIndex)
        val then = turns?.getOrNull(s.nav.stepIndex + 1)

        // The road you are on, for the cluster (Trip.currentRoad); the car map draws it as a pill.
        val currentRoad = app.vela.car.CarRoadName.of(s)
        val estimate = ManeuverMapper.destinationEstimate(
            s.remainingDistance, s.remainingDuration, System.currentTimeMillis(), imperial,
            trafficRatio = s.route?.trafficRatio?.takeUnless { deps.navSession.trafficStale },
        )
        // With a stop ahead the estimate on screen is the stop's, as on the phone's bar, named
        // where the host can show a line with it (car API 5).
        val toStop = s.nextStop
        val stopName = toStop?.label?.ifBlank { carContext.getString(app.vela.R.string.nav_bar_your_stop) }
        val stopEstimate = toStop?.let { ManeuverMapper.destinationEstimate(it.distanceM, it.seconds, System.currentTimeMillis(), imperial) }
        val shownEstimate = toStop?.let {
            ManeuverMapper.destinationEstimate(
                it.distanceM, it.seconds, System.currentTimeMillis(), imperial,
                tripText = if (carContext.carAppApiLevel >= 5) carContext.getString(app.vela.R.string.nav_bar_to_stop, stopName) else null,
                trafficRatio = s.route?.trafficRatio?.takeUnless { deps.navSession.trafficStale },
            )
        } ?: estimate

        // Feed the host's navigation DATA channel (a Trip), separate from the template's RoutingInfo.
        // Gearhead logged "No corresponding nav client source / Unable to send navigation status"
        // without it — on this Honda the turn card appears gated on the Trip data, not just the
        // template. Best-effort; guarded so a build/host hiccup can't blank the template.
        // Sent when what it shows has changed, and at most about once a second: the host drops
        // faster updates ("Rate limiting turn event message"), and the template is rebuilt on
        // every navigation state, which can be several times a second.
        val shownStep = ManeuverMapper.carDistance(s.nav.distanceToNextManeuver, imperial)
        val tripKey = "${s.nav.stepIndex}|${shownStep.displayDistance}|${shownStep.displayUnit}|" +
            "${(s.remainingDuration / 60).toInt()}|${(s.remainingDistance / 100).toInt()}|" +
            "${toStop?.let { (it.seconds / 60).toInt() }}|${toStop?.let { (it.distanceM / 100).toInt() }}|${toStop?.label}|$currentRoad"
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (navDeclared && next != null && tripKey != lastTripKey && nowMs - lastTripMs >= TRIP_MIN_GAP_MS) {
            lastTripKey = tripKey
            lastTripMs = nowMs
            runCatching {
                val secsToStep = if (s.remainingDistance > 0.0)
                    s.remainingDuration * (s.nav.distanceToNextManeuver / s.remainingDistance) else 0.0
                val trip = androidx.car.app.navigation.model.Trip.Builder()
                    .addStep(
                        ManeuverMapper.carStep(next, lanes = s.nav.distanceToNextManeuver <= app.vela.ui.nav.LANE_SHOW_M),
                        ManeuverMapper.stepEstimate(s.nav.distanceToNextManeuver, secsToStep, System.currentTimeMillis(), imperial),
                    )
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
            val mins = (s.fasterSavingSeconds / 60).roundToInt().coerceAtLeast(1)
            strip.addAction(
                Action.Builder()
                    .setTitle(carContext.getString(app.vela.R.string.car_faster_route, mins))
                    .setOnClickListener { deps.navSession.acceptFasterRoute(); (list ?: this).invalidate() }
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
            carAction(glyph) { app.vela.car.CarVoice.step(carContext, voice); (list ?: this).invalidate() },
        )
        // Two buttons up here (user 2026-10-15, after a side-by-side with Google's car screen):
        // mute and end. Pause and the search along the route stay on the phone, where a drive is
        // paused and stops are added; four round buttons over the map read as clutter on a car.
        strip.addAction(
            Action.Builder()
                .setIcon(carIcon(app.vela.R.drawable.ic_car_close))
                // A background color is ONLY allowed on a PRIMARY action — without FLAG_PRIMARY the
                // host throws "Background color can only be set for primary actions" building the strip.
                .setFlags(Action.FLAG_PRIMARY)
                .setBackgroundColor(CarColor.RED)
                .setOnClickListener { stopNav() }
                .build(),
        )

        if (carContext.carAppApiLevel >= 5 && list == null && renderer.overview &&
            UpcomingTurns.available(s) && next != null && turnLimit > 0) {
            strip.addAction(
                Action.Builder().setIcon(carIcon(R.drawable.ic_car_list))
                    .setTitle(carContext.getString(R.string.car_turns))
                    .setOnClickListener { openTurns(s) }.build(),
            )
        }

        // Map controls: recenter (re-follow the puck) and the overview. The zoom buttons came
        // with the phone-parity work (#749) and went with the clutter cut above; a pinch zooms
        // on units that take one, and the drive's zoom follows speed anyway.
        val mapStrip = ActionStrip.Builder()
            .addAction(carAction(app.vela.R.drawable.ic_car_recenter) {
                if (list != null) list.finish() else { renderer.follow(); invalidate() }
            })
            // Overview: the whole remaining route framed, tap again (or recenter) to follow again.
            .addAction(carAction(app.vela.R.drawable.ic_car_overview) {
                if (list != null) list.finish() else { renderer.toggleOverview(); invalidate() }
            })
            .build()

        if (carContext.carAppApiLevel >= 5 && list != null) {
            val rows = if (list.window.isCurrent(s)) list.rows else ItemList.Builder().build()
            return upcomingTurnsTemplate(carContext.getString(R.string.car_upcoming_turns), rows, strip.build(), mapStrip)
        }
        val info = if (s.paused) androidx.car.app.navigation.model.MessageInfo.Builder(carContext.getString(R.string.car_paused)).build()
            else ManeuverMapper.routingInfo(next, then, s.nav.distanceToNextManeuver, imperial)
        return NavigationTemplate.Builder()
            .setNavigationInfo(info)
            .setBackgroundColor(ManeuverMapper.TURN_CARD)
            .setDestinationTravelEstimate(shownEstimate)
            .setActionStrip(strip.build())
            .setMapActionStrip(mapStrip)
            .build()
    }

    private fun openTurns(shown: NavSession.State) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !renderer.overview || turnList != null) return
        val window = UpcomingTurns.open(shown, turnLimit) ?: return
        if (!window.isCurrent(deps.navSession.state.value)) return
        val list = TurnList(window)
        turnList = list
        screenManager.pushForResult(list) { turnList = null }
    }

    /** A native Back pops just the list. The drive retains its navigation declaration and Trip. */
    private inner class TurnList(val window: UpcomingTurns) :
        Screen(this@ActiveNavCarScreen.carContext), DefaultLifecycleObserver {
        private var selected = 0
        val rows = window.rows(carContext, ::show)
        init { lifecycle.addObserver(this) }

        private fun show(index: Int) {
            if (turnList !== this || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
                !window.isCurrent(deps.navSession.state.value)) return
            selected = index
            renderer.showTurn(window, index)
        }

        override fun onStart(owner: LifecycleOwner) {
            carContext.getCarService(AppManager::class.java).setSurfaceCallback(renderer)
            show(selected)
        }

        override fun onGetTemplate(): Template = driveTemplate(this)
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

    private companion object {
        /** The least time between two trip updates. Android Auto drops them faster than this. */
        const val TRIP_MIN_GAP_MS = 1_000L
    }
}
