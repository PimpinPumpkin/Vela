package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/** Settings > Map "Indoor plans": the floors of malls, stations and airports, from OpenStreetMap. On by default. */
object IndoorPlans {
    val on = mutableStateOf(true)

    fun init(context: Context) { on.value = prefs(context).getBoolean(KEY, true) }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "indoor_plans"
}
