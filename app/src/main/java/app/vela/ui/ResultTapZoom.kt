package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Settings > Search > "Zoom in on a tapped result" (issue #1003). On, the default, a result pin
 * tapped on the map opens its place the way any place opens: the map flies to it at the browse
 * zoom, or closer if it is already closer. Off, the map keeps its zoom and moves only as far as
 * the pin needs to show above the sheet (`ResultCamera`). A row tapped in the list flies either way.
 */
object ResultTapZoom {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "result_tap_zoom"
}
