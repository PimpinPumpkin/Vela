package app.vela.ui.map

import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import org.maplibre.android.maps.MapView

/**
 * The map's frame cap while the phone is hot (issue #795): from Android's thermal status `SEVERE`
 * up, a drive draws the map at [HOT_NAV_MAX_FPS] instead of the display's rate, so the phone has
 * room to render the voice and cool. [hot] is set by [watch].
 *
 * MapLibre sleeps out the rest of a capped frame on its render thread after drawing it, and a
 * call that waits on that thread waits with it: a feature query, and the map's surface changing
 * as the app comes back, the screen turns on or the phone turns. So a map nothing of which can be
 * seen ([MapHidden]) is not capped: nothing is written to it, so it draws next to nothing anyway,
 * and at one frame a second those waits held the main thread for up to a second each.
 */
object HeatCap {
    val hot = mutableStateOf(false)

    /** Follows the thermal status for the life of the process: a drive the car starts has no phone screen. */
    fun watch(context: Context) {
        if (Build.VERSION.SDK_INT < 29) return
        runCatching {
            context.getSystemService(PowerManager::class.java).addThermalStatusListener { st ->
                app.vela.diag.TripNote.add("heat: " + listOf("normal", "light", "moderate", "severe", "critical", "emergency", "shutdown").getOrElse(st) { "$st" })
                hot.value = st >= PowerManager.THERMAL_STATUS_SEVERE
            }
        }
    }

    const val HOT_NAV_MAX_FPS = 30
    // MapLibre ignores a cap of 0 or less; this one makes its frame budget well under a nanosecond.
    const val UNCAPPED = Int.MAX_VALUE

    /** The cap for a map that shows a [drive] on a [hot] phone. */
    fun fps(drive: Boolean, hot: Boolean): Int = if (drive && hot) HOT_NAV_MAX_FPS else UNCAPPED

    /** Gives [mapView]'s renderer [fps] unless [applied] (what it has) says it has it already.
     *  False before the renderer exists. */
    fun set(mapView: MapView, applied: IntArray, fps: Int): Boolean {
        if (applied[0] == fps) return true
        if (runCatching { mapView.setMaximumFps(fps) }.isFailure) return false
        applied[0] = fps
        return true
    }

    @Composable
    fun Apply(mapView: MapView, ready: Boolean, drive: Boolean, applied: IntArray) {
        val heat = drive && hot.value
        val want = fps(drive, hot.value)
        LaunchedEffect(want, ready, mapView) {
            // Throws before the renderer exists; the next key change tries again.
            if (ready) set(mapView, applied, want)
        }
        val noted = androidx.compose.runtime.remember(mapView) { booleanArrayOf(false) }
        LaunchedEffect(heat, ready) {
            if (!ready || heat == noted[0]) return@LaunchedEffect
            noted[0] = heat
            app.vela.diag.TripNote.add(if (heat) "map: capped at $HOT_NAV_MAX_FPS fps, phone hot" else "map: frame cap off")
        }
    }
}
