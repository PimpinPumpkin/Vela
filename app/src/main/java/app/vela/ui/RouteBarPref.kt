package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Whether the road-ahead bar shows while navigating, on the phone and on the car screen: one
 * switch for both, [on] (pref `route_bar`, off by default). [hideEmpty] hides it on both while
 * nothing is ahead (pref `route_bar_hide_empty`, off by default, issue #1058).
 */
object RouteBarPref {
    val on = mutableStateOf(false)
    val hideEmpty = mutableStateOf(false)

    fun init(context: Context) {
        val p = prefs(context)
        on.value = p.getBoolean(KEY, false)
        hideEmpty.value = p.getBoolean(KEY_HIDE_EMPTY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    fun setHideEmpty(context: Context, value: Boolean) {
        hideEmpty.value = value
        prefs(context).edit().putBoolean(KEY_HIDE_EMPTY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "route_bar"
    private const val KEY_HIDE_EMPTY = "route_bar_hide_empty"
}
