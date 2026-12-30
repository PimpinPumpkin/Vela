package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo

/**
 * The speeding, speed camera and plate camera alerts that run from the location fixes rather than
 * from a drive's progress: driving mode on the phone (issue #727), the car screen with no route,
 * and a drive on the car screen with no phone navigation controller to warn about its route
 * (issue #1096). One instance serves the process (`app.vela.ui.DriveAlerts` in `:app`), fed by the
 * phone's feed and the car screen's, so the car gets these alerts with the phone locked and the
 * app never opened.
 *
 * The cameras come from a look ahead: with no route a straight line [AHEAD_M] along the fix's
 * course, on a drive the next [AHEAD_M] of its route. A [Scan] is asked for every [SCAN_MS] or
 * [SCAN_M] driven; the caller searches it off the main thread and hands back (key, meters ahead)
 * pairs ([scanned]). [CameraAlerts.dueKeyed] times each camera with the meters driven since the
 * scan, and the keys already announced outlive the scan, so a camera is announced once however
 * the list is rebuilt. A camera past a bend ahead of a straight line is outside its corridor.
 *
 * A fix whose time is not after the last one taken is dropped: the phone and the car hand in the
 * same fixes, and each is acted on once.
 */
class AheadAlerts {
    /** Which alerts run: none, the no-route look ahead, or the look ahead along a drive's route. */
    enum class Mode { OFF, FREE, ROUTED }

    /** One guidance-quality fix from either feed. [tSec] is the fix's own time on the boot clock,
     *  [speedMps] the speed the feed shows (0 at a standstill), [bearingDeg] a course measured
     *  while moving, [limitKmh] the posted limit at the fix when known. */
    class Fix(
        val at: LatLng,
        val tSec: Double,
        val speedMps: Double?,
        val bearingDeg: Double?,
        val limitKmh: Double?,
        val nowMs: Long,
    )

    /** A drive's line, its cumulative meters ([RouteProjection.cumulative]), and how far along it
     *  the car is ([NavState.traveledM]). */
    class OnRoute(val polyline: List<LatLng>, val cum: DoubleArray, val atM: Double)

    /** The alerts switched on in Settings, with optional fixed lead distances in meters (null uses dynamic speed scaling). */
    data class Wants(
        val speeding: Boolean,
        val speedCameras: Boolean,
        val plateCameras: Boolean,
        val speedCameraLeadM: Double? = null,
        val plateCameraLeadM: Double? = null,
    )

    sealed interface Alert {
        data class Speeding(val speedKmh: Double?, val limitKmh: Double?) : Alert
        data object SpeedCamera : Alert
        /** A group of plate cameras within [GROUP_M] of the first along the line. */
        data class PlateCameras(val count: Int) : Alert
    }

    /** The road ahead to search: the cameras within [corridorM] of [line], each as a key and its
     *  meters along [line]. Hand the result to [scanned], or [scanFailed]. */
    class Scan internal constructor(
        val line: List<LatLng>,
        val corridorM: Double,
        val speedCameras: Boolean,
        val plateCameras: Boolean,
        internal val from: LatLng,
        internal val fromM: Double,
        internal val route: List<LatLng>?,
        internal val gen: Int,
        val aheadM: Double = AHEAD_M,
    )

    class Step(val alerts: List<Alert>, val scan: Scan?)

    /** The speeding alert's timing. A drive run by the phone's navigation controller shares it. */
    val speeding = SpeedingAlerts()

    private var lastMode = Mode.OFF
    private var lastT = Double.NEGATIVE_INFINITY
    private var gen = 0
    private var scanning = false
    private var scanFrom: LatLng? = null
    private var scanFromM = 0.0
    private var scanRoute: List<LatLng>? = null
    private var scanAtMs = 0L
    private var cams: List<Pair<String, Double>> = emptyList()
    private var plates: List<Pair<String, Double>> = emptyList()
    private var plateCount: Map<String, Int> = emptyMap()
    private var announcedCams: Set<String> = emptySet()
    private var announcedPlates: Set<String> = emptySet()

    /**
     * One fix: the alerts due now, and the scan to run when one is due. A change of [mode] starts
     * over (the scan, the announced cameras and the speeding timing). [route] is read in
     * [Mode.ROUTED] only.
     */
    @Synchronized
    fun onFix(fix: Fix, mode: Mode, wants: Wants, route: OnRoute? = null): Step {
        if (mode != lastMode) {
            reset()
            lastMode = mode
        }
        if (mode == Mode.OFF) return NOTHING
        // A fix no newer than the last is a repeat from the other feed. One more than a minute
        // older is another clock (a fix timed by the wall clock, then one by the boot clock): it
        // starts the timeline over instead of every later fix being dropped as old.
        if (fix.tSec <= lastT && lastT - fix.tSec < CLOCK_JUMP_S) return NOTHING
        lastT = fix.tSec
        val alerts = ArrayList<Alert>(1)
        if (wants.speeding) {
            val kmh = fix.speedMps?.let { it * 3.6 }
            if (speeding.update(kmh, fix.limitKmh, fix.nowMs)) alerts += Alert.Speeding(kmh, fix.limitKmh)
        }
        if (!wants.speedCameras && !wants.plateCameras) return Step(alerts, null)
        val onRoute = route?.takeIf { mode == Mode.ROUTED && it.polyline.size >= 2 && it.cum.size == it.polyline.size }
        if (mode == Mode.ROUTED && onRoute == null) return Step(alerts, null)
        val speed = fix.speedMps ?: 0.0
        val bearing = fix.bearingDeg
        if ((onRoute == null && bearing == null) || speed < CameraAlerts.MOVING_FLOOR_MPS) return Step(alerts, null)
        // A scan along another route (a reroute) says nothing about this one.
        if (onRoute != null && scanFrom != null && scanRoute !== onRoute.polyline) clearScan()
        val from = scanFrom
        val driven = when {
            from == null -> 0.0
            onRoute != null -> onRoute.atM - scanFromM
            else -> from.distanceTo(fix.at)
        }
        var scan: Scan? = null
        if (!scanning && (from == null || fix.nowMs - scanAtMs >= SCAN_MS || driven >= SCAN_M)) {
            scanning = true
            val customMax = maxOf(
                if (wants.speedCameras) wants.speedCameraLeadM ?: 0.0 else 0.0,
                if (wants.plateCameras) wants.plateCameraLeadM ?: 0.0 else 0.0,
            )
            // Keep scan reach past the custom lead + rescan/corridor margin so cameras project onto
            // the line before entering the trigger window instead of clamping at the ray tip.
            val aheadM = if (customMax > 0.0) maxOf(AHEAD_M, customMax + SCAN_M + CORRIDOR_M) else AHEAD_M
            scan = if (onRoute != null) {
                Scan(routeAhead(onRoute.polyline, onRoute.cum, onRoute.atM, aheadM), ROUTE_CORRIDOR_M, wants.speedCameras, wants.plateCameras, fix.at, onRoute.atM, onRoute.polyline, gen, aheadM)
            } else {
                Scan(listOf(fix.at, aheadOf(fix.at, bearing!!, aheadM)), CORRIDOR_M, wants.speedCameras, wants.plateCameras, fix.at, 0.0, null, gen, aheadM)
            }
        }
        if (from == null) return Step(alerts, scan)
        if (wants.speedCameras) CameraAlerts.dueKeyed(cams, driven, speed, announcedCams, wants.speedCameraLeadM)?.let { key ->
            announcedCams = announcedCams + key
            alerts += Alert.SpeedCamera
        }
        if (wants.plateCameras) CameraAlerts.dueKeyed(plates, driven, speed, announcedPlates, wants.plateCameraLeadM)?.let { key ->
            announcedPlates = announcedPlates + key
            alerts += Alert.PlateCameras(plateCount[key] ?: 1)
        }
        return Step(alerts, scan)
    }

    /** [scan]'s cameras, each (key, meters along its line), ascending. Plate cameras within
     *  [GROUP_M] of a group's first are one announcement, keyed by the first. */
    @Synchronized
    fun scanned(scan: Scan, speedCameras: List<Pair<String, Double>>, plateCameras: List<Pair<String, Double>>, nowMs: Long) {
        if (scan.gen != gen) return
        scanning = false
        val groups = ArrayList<Pair<String, Double>>()
        val counts = HashMap<String, Int>()
        for ((k, m) in plateCameras) {
            val last = groups.lastOrNull()
            if (last != null && m - last.second <= GROUP_M) counts[last.first] = (counts[last.first] ?: 1) + 1
            else { groups.add(k to m); counts[k] = 1 }
        }
        cams = speedCameras
        plates = groups
        plateCount = counts
        scanFrom = scan.from
        scanFromM = scan.fromM
        scanRoute = scan.route
        scanAtMs = nowMs
    }

    /** [scan] could not be searched: the next fix may ask again. */
    @Synchronized
    fun scanFailed(scan: Scan) {
        if (scan.gen == gen) scanning = false
    }

    /** Forget the scan, the announced cameras and the speeding timing (the mode changed, or
     *  driving mode was left). A scan still out is dropped when it lands. */
    @Synchronized
    fun reset() {
        speeding.reset()
        gen++
        scanning = false
        clearScan()
        announcedCams = emptySet()
        announcedPlates = emptySet()
    }

    private fun clearScan() {
        scanFrom = null
        scanFromM = 0.0
        scanRoute = null
        scanAtMs = 0L
        cams = emptyList()
        plates = emptyList()
        plateCount = emptyMap()
    }

    companion object {
        /** How far the look ahead reaches. */
        const val AHEAD_M = 1200.0
        /** A fix this much older than the last one is on another clock, not a late repeat. */
        const val CLOCK_JUMP_S = 60.0
        /** The look ahead's corridor with no route. */
        const val CORRIDOR_M = 60.0
        /** Along a route: the route's own plate camera test ([CameraFacing], 45 m). */
        const val ROUTE_CORRIDOR_M = 45.0
        /** A new scan this often, or after [SCAN_M] driven. */
        const val SCAN_MS = 4000L
        const val SCAN_M = 150.0
        /** Plate cameras this close along the line are one announcement, as on a route. */
        const val GROUP_M = 40.0

        private val NOTHING = Step(emptyList(), null)

        /**
         * Which alerts a fix runs. A drive run by the phone's navigation controller is the
         * controller's to warn about. A drive with none, on the car screen, runs the look ahead
         * along its route when [carDriveOn]. With no route: driving mode on the phone, or the car
         * screen up with [carNoRouteOn].
         */
        fun mode(
            navigating: Boolean,
            phoneController: Boolean,
            carUp: Boolean,
            drivingMode: Boolean,
            carNoRouteOn: Boolean,
            carDriveOn: Boolean,
        ): Mode = when {
            navigating -> if (!phoneController && carUp && carDriveOn) Mode.ROUTED else Mode.OFF
            drivingMode || (carUp && carNoRouteOn) -> Mode.FREE
            else -> Mode.OFF
        }

        /** The point [meters] along [bearingDeg] from [from], flat-earth, good to a few meters at this range. */
        fun aheadOf(from: LatLng, bearingDeg: Double, meters: Double): LatLng {
            val b = Math.toRadians(bearingDeg)
            val dLat = meters * Math.cos(b) / 111_320.0
            val dLng = meters * Math.sin(b) / (111_320.0 * Math.cos(Math.toRadians(from.lat)))
            return LatLng(from.lat + dLat, from.lng + dLng)
        }

        /** The stretch of [poly] from [fromM] to [fromM] + [lengthM] (clamped to its ends), with the
         *  route's own vertices in between. */
        fun routeAhead(poly: List<LatLng>, cum: DoubleArray, fromM: Double, lengthM: Double): List<LatLng> {
            if (poly.size < 2) return poly
            val total = cum.last()
            val a = fromM.coerceIn(0.0, total)
            val b = (fromM + lengthM).coerceIn(a, total)
            val out = ArrayList<LatLng>()
            out += RouteProjection.pointAt(poly, cum, a)
            for (i in poly.indices) if (cum[i] > a && cum[i] < b) out += poly[i]
            out += RouteProjection.pointAt(poly, cum, b)
            return out
        }
    }
}
