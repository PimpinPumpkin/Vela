package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Whether the map shows buses, trams, trains and ferries where they are ([LiveVehicles], SPEC 8, Moving vehicles). Same reactive-holder
 * shape as [BikeShareLayer]. OFF by default: it asks the agencies in view, or Transitous, every 15 seconds.
 */
object MovingTransitLayer {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "moving_transit_on"
}
