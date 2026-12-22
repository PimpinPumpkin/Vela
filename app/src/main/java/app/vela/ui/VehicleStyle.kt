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
