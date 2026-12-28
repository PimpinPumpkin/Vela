package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.ui.camera.PinnedCameras

/**
 * Whether public traffic cameras are drawn on the map (SPEC 4.9c). Same reactive-holder
 * shape as [BikeShareLayer]. OFF by default: a tap asks a road agency for its picture, so a user opts in.
 */
object TrafficCamerasLayer {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
        PinnedCameras.sync(context) // off stops the pinned cameras' collecting too
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "traffic_cameras_layer_on"
}
