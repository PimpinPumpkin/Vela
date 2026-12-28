package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.data.LowDataMode

/**
 * Settings > Performance > "Use less data" (pref `use_less_data`, off by default). With it on, Vela
 * is in low data mode on every network. With it off, only a constrained link turns that mode on
 * ([ConstrainedNetwork], issue #235). [on] is the user's switch; everything that saves data reads
 * the `:core` [LowDataMode] flag or the map state's `lowData`, never this holder.
 */
object LowData {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
        // Before the first connectivity callback, so nothing is fetched at launch that the switch leaves out.
        if (on.value) LowDataMode.enabled = true
    }

    /** `MapViewModel` watches [on] and applies the change at once. */
    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    /** Low data mode: the user's switch, or a link that is [constrained]. */
    fun active(constrained: Boolean, chosen: Boolean = on.value): Boolean = chosen || constrained

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "use_less_data"
}
