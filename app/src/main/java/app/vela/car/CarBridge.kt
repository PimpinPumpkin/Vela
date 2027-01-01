package app.vela.car

import app.vela.core.data.TrafficControl
import app.vela.core.data.WazePoliceAlert
import app.vela.core.model.LatLng
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What the phone-side nav controller knows and the car screens should show, without the car
 * reaching into the view model: spoken alerts as one-line toasts, and the corridor furniture
 * (lights, stop signs, speed cameras, sharp limit drops) the nav map already draws, each paired
 * with the route line it belongs to. When a drive starts from the car with the phone UI closed,
 * [CarMapRenderer] loads the lights, signs and cameras itself; its camera and speeding alerts come
 * from [app.vela.ui.DriveAlerts], which toasts here too.
 */
object CarBridge {
    private val liveFlow = MutableStateFlow(false)

    /** A car session is up ([VelaCarSession]): the phone's screen stays as the user left it. */
    var live: Boolean
        get() = liveFlow.value
        set(v) {
            if (v && !liveFlow.value) session++
            liveFlow.value = v
            // The car's voice stays the car's: "Play voice over Bluetooth" does not apply.
            app.vela.core.voice.BluetoothVoice.carUp = v
        }

    /** Counts car sessions since the process started, so a choice made for one session (the
     *  phone's "Show map here", [app.vela.ui.CarPhoneMap]) ends with it. */
    @Volatile var session = 0
        private set

    /** [live] as a flow, for the phone side to react when a car session starts or ends. */
    val liveState: StateFlow<Boolean> get() = liveFlow

    /** One-line messages for a [androidx.car.app.CarToast]: the camera, speeding and closing-soon
     *  alerts, from the phone's controller and from [app.vela.ui.DriveAlerts]. */
    val toasts = MutableSharedFlow<String>(extraBufferCapacity = 8)
    fun toast(message: String) { toasts.tryEmit(message) }

    /** Whether the car renderer may run live Overpass corridor lookups when offline road features
     *  do not cover the route (false during recorded-trip replay, true otherwise). */
    @Volatile var liveCorridorAllowed: Boolean = true

    /** Phone navigation controllers alive in this process ([app.vela.ui.map.NavController.bind]).
     *  While one is, it asks Overpass for the route's corridor and the car asks for none of its own. */
    val phoneControllers = java.util.concurrent.atomic.AtomicInteger(0)
    val phoneNav: Boolean get() = phoneControllers.get() > 0

    /** Lights and stop signs along the driven route, paired with the route polyline they belong to. */
    val controls = MutableStateFlow<Pair<List<LatLng>?, List<TrafficControl>>>(null to emptyList())
    /** Fixed speed cameras along the driven route, paired with the route polyline they belong to. */
    val speedCameras = MutableStateFlow<Pair<List<LatLng>?, List<LatLng>>>(null to emptyList())
    /** Sharp speed limit drops along the driven route, paired with the polyline they belong to. */
    val limitDrops = MutableStateFlow<Pair<List<LatLng>?, List<app.vela.core.nav.LimitDrops.Drop>>>(null to emptyList())
    /** Waze alerts along the driven route. */
    val wazePolice = MutableStateFlow<List<WazePoliceAlert>>(emptyList())

    /** Return the bridged items when they belong to [poly], or null when absent or from another route. */
    internal fun <T> matchRouteData(paired: Pair<List<LatLng>?, List<T>>, poly: List<LatLng>): List<T>? {
        val (p, items) = paired
        return if (p != null && (p === poly || p == poly)) items else null
    }

    /** Rebind an existing bridged list to a healed/copied [poly] when the corridor key matched. */
    internal fun <T> rebindRoutePolyline(
        flow: MutableStateFlow<Pair<List<LatLng>?, List<T>>>,
        poly: List<LatLng>,
    ) {
        val (p, items) = flow.value
        if (p != null && p !== poly) flow.value = poly to items
    }

    /** The next posted limit change on the driven route: the route line it was measured on, the new
     *  limit in km/h, and where it starts in meters along that line. */
    data class UpcomingLimit(val poly: List<LatLng>, val kmh: Double, val atM: Double)
    val upcomingSpeedLimit = MutableStateFlow<UpcomingLimit?>(null)

    /** `(kmh, meters ahead)` when [upcomingSpeedLimit] belongs to [poly] and is still ahead of
     *  [traveledM]. A value left behind by a phone screen that has since closed shows on no other
     *  route and drops off once passed. */
    fun upcomingFor(poly: List<LatLng>, traveledM: Double): Pair<Double, Double>? {
        val u = upcomingSpeedLimit.value ?: return null
        if (u.poly !== poly) return null
        val ahead = u.atM - traveledM
        return if (ahead > 0.0) u.kmh to ahead else null
    }

    fun clear() {
        liveCorridorAllowed = true
        controls.value = null to emptyList()
        speedCameras.value = null to emptyList()
        limitDrops.value = null to emptyList()
        upcomingSpeedLimit.value = null
        wazePolice.value = emptyList()
    }
}
