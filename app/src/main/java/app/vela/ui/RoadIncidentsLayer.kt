package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Whether road closures, crashes and roadworks are drawn on the map (SPEC 4.9a). Same reactive-holder
 * shape as [BikeShareLayer]. OFF by default: the feeds are other servers, so a user opts in.
 */
object RoadIncidentsLayer {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "road_incidents_layer_on"
}
