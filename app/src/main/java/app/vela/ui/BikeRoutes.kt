package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/** Whether bike paths are drawn in their own color on the map ("Bicycling" in the layers panel). ON by default. */
object BikeRoutes {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "bike_routes_on"
}
