package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.data.footprint.Footprint

/**
 * The outline of the open place on the map (SPEC 6.4, The open place): its building, the border of a
 * park, a town, a region or a country, or the line of a street. ON by default.
 */
object PlaceOutline {
    val on = mutableStateOf(true)

    /** What the map draws now, for the place with this id. Written by the view model. */
    class Shown(val id: String, val outline: Footprint)
    val shown = mutableStateOf<Shown?>(null)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "place_outline"
}
