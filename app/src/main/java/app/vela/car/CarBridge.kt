package app.vela.car

import app.vela.core.data.TrafficControl
import app.vela.core.model.LatLng
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What the phone-side nav controller knows and the car screens should show, without the car
 * reaching into the view model: spoken alerts as one-line toasts, and the corridor furniture
 * (lights, stop signs, speed cameras) the nav map already draws. A drive started from the car
 * with the phone UI closed has no controller and gets no furniture; its camera and speeding
 * alerts come from [app.vela.ui.DriveAlerts], which toasts here too.
 */
object CarBridge {
    private val liveFlow = MutableStateFlow(false)

    /** A car session is up ([VelaCarSession]): the phone's screen stays as the user left it. */
    var live: Boolean
        get() = liveFlow.value
        set(v) {
            if (v && !liveFlow.value) session++
            liveFlow.value = v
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

    /** Lights and stop signs along the driven route. */
    val controls = MutableStateFlow<List<TrafficControl>>(emptyList())
    /** Fixed speed cameras along the driven route. */
    val speedCameras = MutableStateFlow<List<LatLng>>(emptyList())

    fun clear() { controls.value = emptyList(); speedCameras.value = emptyList() }
}
