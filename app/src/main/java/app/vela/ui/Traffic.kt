package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Whether the live-traffic overlay is drawn on the map. A process-wide
 * reactive holder (like [Units] / [app.vela.ui.theme.AppTheme]) so a toggle
 * anywhere flips it everywhere; persisted across launches. Off by default
 * (it's a network overlay).
 */
object Traffic {
    /** Whose traffic colors the overlay shows. */
    enum class Source { GOOGLE, BING }

    val on = mutableStateOf(false)

    /** While [GoogleFree] is on: may the overlay ask Bing instead (Settings > Privacy, pref
     *  `traffic_bing`, on by default)? Off, there is no overlay without Google. */
    val bing = mutableStateOf(true)

    /** Whom the overlay asks now, or null for nobody. */
    val source: Source? get() = sourceFor(GoogleFree.on.value, bing.value)

    internal fun sourceFor(googleFree: Boolean, bingAllowed: Boolean): Source? = when {
        !googleFree -> Source.GOOGLE
        bingAllowed -> Source.BING
        else -> null
    }

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
        bing.value = prefs(context).getBoolean(KEY_BING, true)
    }

    fun setBing(context: Context, value: Boolean) {
        bing.value = value
        prefs(context).edit().putBoolean(KEY_BING, value).apply()
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "traffic_on"
    private const val KEY_BING = "traffic_bing"
}
