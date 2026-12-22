package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Whether road closures, crashes and roadworks are drawn on the map (SPEC 4.9a). Same reactive-holder
 * shape as [BikeShareLayer]. [on] is the layer of its own, off by default. [auto], on by default, shows them with the
 * traffic layer too and marks those on the route you are about to drive.
 */
object RoadIncidentsLayer {
    val on = mutableStateOf(false)
    val auto = mutableStateOf(true)

    /** Whether the view's signs are wanted now. */
    fun wanted(): Boolean = on.value || (auto.value && Traffic.on.value)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
        auto.value = prefs(context).getBoolean(KEY_AUTO, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    fun setAuto(context: Context, value: Boolean) {
        auto.value = value
        prefs(context).edit().putBoolean(KEY_AUTO, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "road_incidents_layer_on"
    private const val KEY_AUTO = "road_incidents_auto"
}
