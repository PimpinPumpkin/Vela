package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Settings > Map > Street paint: whether crosswalks, lane lines, center lines and turn arrows are drawn on the streets, from
 * OpenStreetMap's tags (`PaintedRoads`, `PaintedRoadsLayer`). On by default.
 */
object StreetPaint {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    /**
     * What the browse map draws: 0 nothing, 1 the California bake, 2 the paint made on the phone. The developer dial `paintedRoads`
     * ([tune]) wins over the setting. In a drive it is 0: the drive has a paint of its own under the route line.
     */
    fun source(tune: Int?, settingOn: Boolean, navMode: Boolean): Int = tune ?: if (settingOn && !navMode) 2 else 0

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "street_paint"
}
