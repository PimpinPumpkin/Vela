package app.vela.car.screen

import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.Distance
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.Trip
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.vela.car.CarEtas
import app.vela.car.CarRoadName
import app.vela.car.ManeuverMapper
import app.vela.core.model.Route
import app.vela.core.nav.NavSession
import app.vela.service.NavigationService
import app.vela.ui.Units
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The active-guidance car screen: renders [NavSession] state into a [NavigationTemplate]
 *  (route map surface + next-maneuver card + destination ETA). Voice already speaks from NavSession.
 *  The action strip is icon-only: the voice button, which steps on, alerts only and off (its slot
 *  goes to a titled "Faster -N min" offer when one is pending), and a red end button that stops
 *  the session. */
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
    private data class TripKey(
        val step: Int, val distance: Distance, val road: String?, val imperial: Boolean,
        val end: CarEtas.Key, val stop: CarEtas.Key?,
    )
    private var lastTripKey: TripKey? = null
    private var lastTripRoute: Route? = null
    private val tripRequests = Channel<Unit>(Channel.CONFLATED)
    private var callbackSet = false

    init {
        lifecycle.addObserver(this)
        // The cluster is independent of template requests. Keep the last change during the host's
        // quiet second, even when the screen is covered and no further fix follows.
        lifecycleScope.launch {
            for (request in tripRequests) {
                if (sendChangedTrip()) delay(TRIP_MIN_GAP_MS)
            }
        }
        // Re-render on each nav-state change (state emits ~1 Hz during guidance); pop when the trip
        // ends. Voice already announces the arrival, so returning to the landing screen is enough.
        lifecycleScope.launch {
            deps.navSession.state.combine(deps.navSession.trafficStale) { s, _ -> s }.collect { s ->
                if (left) return@collect
                // The host can be gone a moment before this screen is (a car disconnecting). Its
                // calls then throw, and a throw here ended the app on the phone.
                try {
                    if (s.arrived || !s.navigating) {
                        left = true
                        endNavDeclaration()
                        screenManager.pop()
                    } else {
                        declareNavStartedIfNeeded()
                        tripRequests.trySend(Unit)
                        invalidate()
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
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(renderer)
        renderer.start()
        // Declare navigation to the host now (nav is active by the time this screen shows) so the
        // first template already carries a rendered turn card, not just the ETA.
        declareNavStartedIfNeeded()
        tripRequests.trySend(Unit)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        // Balance the navigationStarted() declaration if the screen tears down without a terminal
        // state pass (e.g. the whole car session ends) — leaving it "started" would wedge the host's
        // nav state for the next session. onDestroy (not onStop) so a transient cover during nav
        // doesn't prematurely retract the turn card.
        endNavDeclaration()
        tripRequests.close()
    }

    override fun onGetTemplate(): Template {
        val s = deps.navSession.state.value
        val imperial = Units.imperial.value
        val next = s.route?.maneuvers?.getOrNull(s.nav.stepIndex)
        val then = s.route?.maneuvers?.getOrNull(s.nav.stepIndex + 1) // "then …" junction preview

        val info: androidx.car.app.navigation.model.NavigationTemplate.NavigationInfo =
            if (s.paused) androidx.car.app.navigation.model.MessageInfo.Builder(carContext.getString(app.vela.R.string.car_paused)).build()
            else ManeuverMapper.routingInfo(next, then, s.nav.distanceToNextManeuver, imperial)
        val estimates = CarEtas(s, deps.navSession.trafficStale.value, imperial, System.currentTimeMillis())

        val strip = ActionStrip.Builder()
        // A faster-route offer (when present) comes first as a tappable "Faster −N min", beside the
        // voice button, not in its place: while an offer stood, the car had no way to mute (#927).
        val faster = s.fasterRoute
        if (faster != null && s.fasterSavingSeconds >= 60) {
            val mins = (s.fasterSavingSeconds / 60).roundToInt().coerceAtLeast(1)
            strip.addAction(
                Action.Builder()
                    .setTitle(carContext.getString(app.vela.R.string.car_faster_route, mins))
                    .setOnClickListener { deps.navSession.acceptFasterRoute(); invalidate() }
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
            .setDestinationTravelEstimate(estimates.shown)
            .setActionStrip(strip.build())
            .setMapActionStrip(mapStrip)
            .build()
    }

    private fun sendChangedTrip(): Boolean {
        val s = deps.navSession.state.value
        if (left || !navDeclared || !s.navigating || s.arrived) return false
        val route = s.route ?: return false
        val next = route.maneuvers.getOrNull(s.nav.stepIndex) ?: return false
        val imperial = Units.imperial.value
        val now = System.currentTimeMillis()
        val estimates = CarEtas(s, deps.navSession.trafficStale.value, imperial, now)
        val meters = s.nav.distanceToNextManeuver
        val road = CarRoadName.of(s)
        val key = TripKey(s.nav.stepIndex, ManeuverMapper.carDistance(meters, imperial), road, imperial,
            estimates.end.key, estimates.stop?.key)
        if (route === lastTripRoute && key == lastTripKey) return false
        val seconds = if (s.remainingDistance > 0.0) s.remainingDuration * (meters / s.remainingDistance) else 0.0
        val trip = Trip.Builder()
            .addStep(ManeuverMapper.carStep(next, lanes = meters <= app.vela.ui.nav.LANE_SHOW_M),
                ManeuverMapper.stepEstimate(meters, seconds, now, imperial))
            .apply { road?.let { setCurrentRoad(it) } }
            .also { estimates.addTo(it, carContext) }
            .build()
        try {
            navManager.updateTrip(trip)
            lastTripRoute = route
            lastTripKey = key
        } catch (e: androidx.car.app.HostException) {
            android.util.Log.i("VelaCar", "car host rejected the trip update")
        } catch (e: IllegalStateException) {
            android.util.Log.i("VelaCar", "car navigation ended before the trip update")
        } catch (e: IllegalArgumentException) {
            android.util.Log.w("VelaCar", "car trip could not be serialized")
        }
        return true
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
