package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Whether a city, a region or a country opens as a page made for it (SPEC 5.13): climate by month, hotels, sights and facts
 * instead of a business page with empty rows. ON by default.
 */
object AreaPages {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    /** [p] typed as the area it names, or null when it is no area or the setting is off. */
    fun areaOf(p: app.vela.core.model.Place): app.vela.core.model.Place? =
        if (!on.value) null else p.takeIf { app.vela.core.area.AreaClassifier.isArea(it) } ?: app.vela.core.area.AreaOpen.typed(p)

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "area_pages"
}
