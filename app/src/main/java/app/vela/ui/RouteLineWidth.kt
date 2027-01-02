package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * How thick the route line is drawn (issue #1125, Settings > Navigation): Thin (0.5×), Normal,
 * Thick or Extra thick. The pick multiplies every zoom stop of the line's width curve, its
 * outline, the alternates and the turn arrows inside it, on the phone and on the car screen, so
 * the line keeps its look and only gets thinner or wider. `VelaMapView` sets the new widths on
 * the loaded style when the pick changes; nothing is keyed on drive progress.
 */
object RouteLineWidth {
    const val THIN = "thin"
    const val NORMAL = "normal"
    const val THICK = "thick"
    const val EXTRA = "extra"
    val CHOICES = listOf(THIN, NORMAL, THICK, EXTRA)

    /** Thin, Thick and Extra thick relative to Normal. At z17.5 the 8.5 m line becomes 4.25 m,
     *  11.5 m and 14.5 m. */
    const val THIN_FACTOR = 0.5
    const val THICK_FACTOR = 1.35
    const val EXTRA_FACTOR = 1.7

    val size = mutableStateOf(NORMAL)

    /** The width multiplier for the pick in hand. Read in composition, it subscribes. */
    fun factor(): Double = factorOf(size.value)

    fun factorOf(id: String): Double = when (id) {
        THIN -> THIN_FACTOR
        THICK -> THICK_FACTOR
        EXTRA -> EXTRA_FACTOR
        else -> 1.0
    }

    fun init(context: Context) {
        size.value = prefs(context).getString(KEY, NORMAL)?.takeIf { it in CHOICES } ?: NORMAL
    }

    fun set(context: Context, value: String) {
        val v = value.takeIf { it in CHOICES } ?: NORMAL
        size.value = v
        prefs(context).edit().putString(KEY, v).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "route_line_width"
}
