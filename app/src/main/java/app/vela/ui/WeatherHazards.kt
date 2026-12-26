package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Whether severe weather and disaster alerts are drawn on the map. Same
 * reactive-holder shape as [SpeedCams]; Off by default, so nothing is sent to any alert
 * service until the user turns the layer on.
 */
object WeatherHazards {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "weather_hazards_on"
}
