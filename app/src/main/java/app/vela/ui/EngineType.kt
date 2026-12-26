package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.nav.RouteFuel

/** The car's engine (Settings > Navigation), gas by default. The route chooser's fuel estimate reads
 *  it ([RouteFuel]) and says "energy" for an electric car. Nothing is sent anywhere. */
object EngineType {
    val engine = mutableStateOf(RouteFuel.Engine.GAS)

    fun init(context: Context) {
        engine.value = RouteFuel.Engine.parse(prefs(context).getString(KEY, null))
    }

    fun set(context: Context, value: RouteFuel.Engine) {
        engine.value = value
        prefs(context).edit().putString(KEY, value.name).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "engine_type"
}
