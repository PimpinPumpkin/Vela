package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * How live buses and trains are drawn (Settings > Map, "Vehicle style"): as flat top-down vehicles
 * that become real-size footprints at street zoom (default), or as plain dots. Process-wide reactive holder like [TransitLayer]; the first reader loads the saved
 * choice, so nothing has to call an init at launch.
 */
object VehicleStyle {
    val vehicles = mutableStateOf(true)
    @Volatile private var loaded = false

    fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        vehicles.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        ensureLoaded(context)
        vehicles.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "live_vehicle_style_vehicles"
}

/**
 * How a tapped vehicle is shown (the palette button on its card, and Settings > Map): the usual route, ring and card, or Cyber
 * (CyberFocus*.kt): a dimmed map with a lit corridor, a neon route, brackets, light over the next stops, a black card and a camera that
 * follows from behind. Off by default.
 */
object FocusStylePref {
    val cyber = mutableStateOf(false)

    fun init(context: Context) {
        cyber.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        cyber.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "live_vehicle_focus_cyber"
}
