package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Settings > Search > "Zoom in on a tapped result" (issue #1003). Off, the default, as in Google
 * Maps, a result pin tapped on the map keeps the zoom and the map moves only as far as the pin
 * needs to show above the sheet (`ResultCamera`). On, it opens the way any place opens: the map
 * flies to it at the browse zoom, or closer if it is already closer. A row tapped in the list
 * flies either way.
 */
object ResultTapZoom {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "result_tap_zoom"
}
