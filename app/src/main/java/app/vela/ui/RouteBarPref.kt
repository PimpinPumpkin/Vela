package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Whether the road-ahead bar shows while navigating: [on] on the phone (pref `route_bar`, off by
 * default), [carOn] on the car screen (pref `car_route_bar_on`, off by default), each on its own.
 * [hideEmpty] hides it on both while nothing is ahead (pref `route_bar_hide_empty`, off by default,
 * issue #1058).
 */
object RouteBarPref {
    val on = mutableStateOf(false)
    val carOn = mutableStateOf(false)
    val hideEmpty = mutableStateOf(false)

    fun init(context: Context) {
        val p = prefs(context)
        on.value = p.getBoolean(KEY, false)
        carOn.value = p.getBoolean(KEY_CAR, false)
        hideEmpty.value = p.getBoolean(KEY_HIDE_EMPTY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    fun setCar(context: Context, value: Boolean) {
        carOn.value = value
        prefs(context).edit().putBoolean(KEY_CAR, value).apply()
    }

    fun setHideEmpty(context: Context, value: Boolean) {
        hideEmpty.value = value
        prefs(context).edit().putBoolean(KEY_HIDE_EMPTY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "route_bar"
    private const val KEY_CAR = "car_route_bar_on"
    private const val KEY_HIDE_EMPTY = "route_bar_hide_empty"
}
