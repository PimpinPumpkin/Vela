package app.vela.ui

import android.content.Context
import app.vela.R
import app.vela.car.CarBridge
import app.vela.core.data.RouteEngine
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.core.nav.AheadAlerts
import app.vela.core.nav.NavSession
import app.vela.core.nav.RouteProjection
import app.vela.core.voice.VoiceGuide
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The speeding, speed camera and plate camera alerts that run from the fixes ([AheadAlerts]), for
 * the whole process: driving mode on the phone, the car screen with no route, and a drive on the
 * car screen with no phone navigation controller alive (issues #727 and #1096). Google Maps on
 * Android Auto warns with the phone locked and the app never opened, so this is not tied to the
 * map's view model: the map's location feed ([onPhoneFix]) and the car screen's own
 * ([onCarFix], `VelaCarSession`) both hand it their fixes, and a fix both hand in runs once.
 *
 * Started on first use: whichever feed comes first [bind]s the shared voice and session. The
 * phone's `NavController` attaches a [PhoneSide] while it lives, which adds the status card (in
 * driving mode) and the recorded trip's notes, and whose presence leaves a drive's alerts to that
 * controller. A drive
 * with no controller is warned about along its route from the car's fixes, the speeding alert
 * and the cameras, with the speed cameras from the baked road features only. The posted limit is
 * the phone badge's for a phone fix; for a car fix it is the car badge's, a downloaded region's
 * routing file, looked up here every [LIMIT_STEP_M].
 *
 * Dials (SPEC 11.5): `carNoRouteAlerts` off stops the car screen's no-route alerts, and
 * `carDriveAlerts` off stops the alerts in a drive with no phone controller.
 */
object DriveAlerts {
    /** What the phone's navigation controller adds while it is alive. */
    interface PhoneSide {
        /** The phone's status card, as a drive's camera alert shows it. */
        fun card(msg: String)
        /** A `K` note in the recorded trip, when one is recording. */
        fun note(line: String)
    }

    private val core = AheadAlerts()

    /** The speeding alert's timing, shared with the drives the phone's controller runs. */
    val speeding get() = core.speeding

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile private var appContext: Context? = null
    @Volatile private var navSession: NavSession? = null
    @Volatile private var voice: VoiceGuide? = null
    @Volatile private var routeEngine: RouteEngine? = null
    private val phones = java.util.concurrent.CopyOnWriteArrayList<PhoneSide>()

    /** The shared session and voice, and the router for the car's limit lookup. Either feed calls
     *  this before its first fix; later calls change nothing but a router not yet known. */
    fun bind(context: Context, navSession: NavSession, voice: VoiceGuide, routeEngine: RouteEngine? = null) {
        appContext = context.applicationContext
        this.navSession = navSession
        this.voice = voice
        if (routeEngine != null) this.routeEngine = routeEngine
    }

    /** The phone's navigation controller is alive ([PhoneSide]); [detachPhone] when it goes. */
    fun attachPhone(side: PhoneSide) { phones += side }

    fun detachPhone(side: PhoneSide) { phones -= side }

    private fun phone(): PhoneSide? = phones.toArray().lastOrNull() as PhoneSide?

    /** A guidance-quality fix from the map's feed: [here] the dot, [tSec] the fix's time on the boot
     *  clock, [speedMps] and [bearingDeg] as the map shows them, [limitKmh] the speed badge's limit. */
    fun onPhoneFix(here: LatLng, tSec: Double, speedMps: Double?, bearingDeg: Double?, limitKmh: Double?) =
        onFix(here, tSec, speedMps, bearingDeg, fromCar = false, phoneLimitKmh = limitKmh)

    /** A fix from the car screen's own feed, as it went to the session. */
    fun onCarFix(here: LatLng, tSec: Double, speedMps: Double?, bearingDeg: Double?) =
        onFix(here, tSec, speedMps, bearingDeg, fromCar = true, phoneLimitKmh = null)

    /** Driving mode's X. The look ahead starts over unless the car screen keeps it running. */
    fun drivingModeLeft() {
        if (CarBridge.live && AppTune.on("carNoRouteAlerts", true)) return
        core.reset()
    }

    private var loggedMode = AheadAlerts.Mode.OFF
    private var cumFor: List<LatLng>? = null
    private var cum = DoubleArray(0)

    private fun onFix(here: LatLng, tSec: Double, speedMps: Double?, bearingDeg: Double?, fromCar: Boolean, phoneLimitKmh: Double?) {
        val ns = navSession?.state?.value ?: return
        val mode = AheadAlerts.mode(
            navigating = ns.navigating,
            phoneController = phones.isNotEmpty(),
            carUp = CarBridge.live,
            drivingMode = DrivingMode.on.value,
            carNoRouteOn = AppTune.on("carNoRouteAlerts", true),
            carDriveOn = AppTune.on("carDriveAlerts", true),
        )
        if (mode != loggedMode) {
            loggedMode = mode
            android.util.Log.i(TAG, "mode ${mode.name.lowercase()}, ${if (fromCar) "car" else "phone"} feed")
        }
        // A paused or arrived drive holds where it is, as a drive's own alerts do.
        if (mode == AheadAlerts.Mode.ROUTED && (ns.paused || ns.arrived)) return
        val wants = AheadAlerts.Wants(
            speeding = SpeedingAlert.on.value,
            speedCameras = SpeedCams.on.value && SpeedCamWarn.on.value,
            plateCameras = FlockNavAlert.any,
        )
        val limit = if (!fromCar) phoneLimitKmh else if (mode != AheadAlerts.Mode.OFF && wants.speeding) carLimit(here) else null
        val route = ns.route?.polyline?.takeIf { mode == AheadAlerts.Mode.ROUTED && it.size >= 2 }?.let { poly ->
            if (poly !== cumFor) { cumFor = poly; cum = RouteProjection.cumulative(poly) }
            AheadAlerts.OnRoute(poly, cum, ns.nav.traveledM)
        }
        if (route == null && cumFor != null) { cumFor = null; cum = DoubleArray(0) }
        val now = android.os.SystemClock.elapsedRealtime()
        val step = core.onFix(AheadAlerts.Fix(here, tSec, speedMps, bearingDeg, limit, now), mode, wants, route)
        step.scan?.let { search(it) }
        deliver(step.alerts)
    }

    /** The cameras along [scan]'s line, off the main thread: speed cameras from the baked road
     *  features (no corridor fetch per scan), plate cameras from the bundled set. */
    private fun search(scan: AheadAlerts.Scan) {
        val ctx = appContext ?: return core.scanFailed(scan)
        scope.launch {
            runCatching {
                val line = scan.line
                val lineCum = RouteProjection.cumulative(line)
                fun key(p: LatLng) = String.format(java.util.Locale.US, "%.5f,%.5f", p.lat, p.lng)
                fun along(p: LatLng) = RouteProjection.alongMeters(line, lineCum, p, scan.corridorM)
                val cams = if (scan.speedCameras && app.vela.data.RoadFeatures.ensureAlong(ctx, app.vela.core.config.VelaLinks.roadFeaturesManifest(), line)) {
                    app.vela.data.RoadFeatures.camerasAlong(line, scan.corridorM).mapNotNull { c -> along(c.loc)?.let { key(c.loc) to it } }.sortedBy { it.second }
                } else emptyList()
                val plates = if (scan.plateCameras && app.vela.data.FlockCameras.isLoaded) {
                    app.vela.data.FlockCameras.along(line, scan.corridorM).mapNotNull { c -> along(c.loc)?.let { key(c.loc) to it } }.sortedBy { it.second }
                } else emptyList()
                cams to plates
            }.onSuccess { (cams, plates) ->
                core.scanned(scan, cams, plates, android.os.SystemClock.elapsedRealtime())
                if (cams.isNotEmpty() || plates.isNotEmpty()) {
                    android.util.Log.i(TAG, "${cams.size} speed camera(s), ${plates.size} plate camera(s) within ${AheadAlerts.AHEAD_M.toInt()} m ahead")
                }
            }.onFailure { core.scanFailed(scan) }
        }
    }

    private fun deliver(alerts: List<AheadAlerts.Alert>) {
        if (alerts.isEmpty()) return
        val ctx = appContext ?: return
        val side = phone()
        // The phone's card is driving mode's: with only the car screen in use the phone shows nothing new.
        val card = side?.takeIf { DrivingMode.on.value }
        for (a in alerts) when (a) {
            is AheadAlerts.Alert.Speeding -> {
                val msg = ctx.getString(R.string.nav_speeding_alert)
                android.util.Log.i(TAG, "alert: speeding")
                say(msg)
                CarBridge.toast(msg)
                side?.note("speeding alert: ${a.speedKmh?.toInt()} km/h, limit ${a.limitKmh?.toInt()}")
            }
            AheadAlerts.Alert.SpeedCamera -> {
                val msg = ctx.getString(R.string.nav_speed_camera_ahead)
                android.util.Log.i(TAG, "alert: speed camera")
                card?.card(msg)
                say(msg)
                CarBridge.toast(msg)
            }
            is AheadAlerts.Alert.PlateCameras -> {
                val msg = ctx.getString(if (a.count > 1) R.string.nav_flock_cameras_ahead else R.string.nav_flock_camera_ahead)
                android.util.Log.i(TAG, "alert: plate camera, ${a.count} in the group")
                if (FlockNavAlert.card.value) card?.card(msg)
                if (FlockNavAlert.voice.value) say(msg)
                CarBridge.toast(msg)
            }
        }
    }

    /** Spoken, or a chime in "Alerts only", or nothing with the voice off (issue 735). */
    private fun say(msg: String) {
        val v = voice ?: return
        if (v.muted) v.alertChime() else v.speak(msg)
    }

    // The car's posted limit: looked up off the main thread once the car has moved LIMIT_STEP_M,
    // one lookup at a time, and kept across an untagged stretch until LIMIT_FORGET_M past the
    // last road that had one, as the phone's badge does.
    @Volatile private var carLimitKmh: Double? = null
    @Volatile private var carLimitHit: LatLng? = null
    private var carLimitAsked: LatLng? = null
    private var carLimitJob: Job? = null

    private fun carLimit(here: LatLng): Double? {
        val engine = routeEngine ?: return null
        val asked = carLimitAsked
        if ((asked == null || asked.distanceTo(here) >= LIMIT_STEP_M) && carLimitJob?.isActive != true) {
            carLimitAsked = here
            carLimitJob = scope.launch {
                val kmh = runCatching { engine.currentRoadLimit(here.lat, here.lng) }.getOrNull()
                if (kmh != null) {
                    carLimitKmh = kmh
                    carLimitHit = here
                } else if (carLimitHit.let { it == null || it.distanceTo(here) > LIMIT_FORGET_M }) {
                    carLimitKmh = null
                }
            }
        }
        return carLimitKmh
    }

    private const val TAG = "VelaAhead"
    private const val LIMIT_STEP_M = 18.0
    private const val LIMIT_FORGET_M = 300.0
}
