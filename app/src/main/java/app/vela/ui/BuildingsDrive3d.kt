package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/** Whether a drive keeps the 3D buildings (Settings > Map, pref `buildings_3d_drive`), off by default
 *  since extrusions cost the most to draw on the drive's tilted camera. Needs [Buildings3d] on too. */
object BuildingsDrive3d {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "buildings_3d_drive"
}
