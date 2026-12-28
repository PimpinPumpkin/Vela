package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Whether stops, lines, trips and the transit map show the agencies' service alerts (SPEC 8, Service alerts). Same
 * reactive-holder shape as [BikeShareLayer]. ON by default.
 */
object StopAlertsPref {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "stop_service_alerts_on"
}
