package app.vela.car

import android.content.Context
import android.util.Log
import androidx.car.app.HostException
import androidx.car.app.Screen
import androidx.car.app.model.CarColor
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.vela.ui.nav.NavBannerGreen
import app.vela.ui.nav.NavBannerTeal
import kotlinx.coroutines.launch

internal object CarTurnColors {
    val on = mutableStateOf(false)
    private const val KEY = "car_phone_turn_colors"

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        // Notify the car's snapshot observer even when no phone composition is running.
        Snapshot.withMutableSnapshot { on.value = value }
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)

    fun applyTo(builder: NavigationTemplate.Builder, info: NavigationTemplate.NavigationInfo, hostNight: () -> Boolean) {
        if (on.value && info is RoutingInfo && !info.isLoading) {
            builder.setBackgroundColor(if (carMapNight(hostNight)) Phone.night else Phone.day)
        }
    }

    /** Redraw a parked drive without waiting for a fix. A covered screen catches up on resume. */
    fun observe(screen: Screen) {
        fun settings() = on.value to if (on.value) carMapNightOverride() else null
        var previous = settings()
        screen.lifecycleScope.launch {
            screen.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                snapshotFlow { settings() }.collect { current ->
                    if (current == previous) return@collect
                    previous = current
                    try {
                        screen.invalidate()
                    } catch (e: HostException) {
                        Log.i("VelaCar", "car host call failed: ${e.message}")
                    }
                }
            }
        }
    }

    private object Phone {
        // The measured host applies about 80% of each sRGB channel, as for TURN_CARD.
        // Both requests also have at least 4.5:1 contrast with white when drawn undimmed.
        private fun request(fill: Color): CarColor {
            fun lift(channel: Float) = (channel / 0.8f).coerceAtMost(1f)
            val rgb = fill.copy(red = lift(fill.red), green = lift(fill.green), blue = lift(fill.blue)).toArgb()
            // Some hosts use the light slot even in night mode.
            return CarColor.createCustom(rgb, rgb)
        }

        val day = request(NavBannerGreen)
        val night = request(NavBannerTeal)
    }
}
