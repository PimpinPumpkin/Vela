package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Settings > Privacy > "Driving times from Bing" (pref `bing_driving_times`, on by default).
 * When "Use Vela without Google" is on, a planned drive asks Bing once for live traffic time so
 * the open-router route list still carries traffic-aware times and colors.
 */
object BingDrivingTimes {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "bing_driving_times"
}
