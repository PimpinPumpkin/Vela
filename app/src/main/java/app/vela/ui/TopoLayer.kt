package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * The Topographic map type: OpenTopoMap's hiking map (contour lines, hill shading, trails, huts), worldwide and keyless, in
 * place of the basemap. Off by default, and one choice with [SatelliteLayer] and the looks. Tiles go through the map engine's
 * normal client and cache, with no prefetching: it is a service run by volunteers.
 */
object TopoLayer {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    /** Satellite wins when both are set, which only a crash between the two writes can do. */
    fun shown(satellite: Boolean = SatelliteLayer.on.value): Boolean = on.value && !satellite

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "topo_on"
}
