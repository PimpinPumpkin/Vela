package app.vela.car

import app.vela.core.data.TrafficControl
import app.vela.core.model.LatLng
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * What the phone-side nav controller knows and the car screens should show, without the car
 * reaching into the view model: spoken alerts as one-line toasts, and the corridor furniture
 * (lights, stop signs, speed cameras) the nav map already draws. A drive started from the car
 * with the phone UI closed has no controller and gets none of this, which is the same as before.
 */
object CarBridge {
    /** A car session is up ([VelaCarSession]): the phone's screen stays as the user left it. */
    @Volatile var live = false

    /** One-line messages for a [androidx.car.app.CarToast]: the camera, speeding and closing-soon
     *  alerts, which were spoken only (a muted car heard nothing). */
    val toasts = MutableSharedFlow<String>(extraBufferCapacity = 8)
    fun toast(message: String) { toasts.tryEmit(message) }

    /** Lights and stop signs along the driven route. */
    val controls = MutableStateFlow<List<TrafficControl>>(emptyList())
    /** Fixed speed cameras along the driven route. */
    val speedCameras = MutableStateFlow<List<LatLng>>(emptyList())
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

    fun clear() { controls.value = emptyList(); speedCameras.value = emptyList(); upcomingSpeedLimit.value = null }
}
