package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Whether a stop page asks the stop's transit agencies for their service alerts (SPEC 8, Service alerts). Same
 * reactive-holder shape as [BikeShareLayer]. OFF by default: the agencies are other servers, so a rider opts in.
 */
object StopAlertsPref {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "stop_service_alerts_on"
}
