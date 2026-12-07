package app.vela.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import org.maplibre.android.maps.MapView

/**
 * The map's frame cap. While the phone is hot (issue #795): from Android's thermal status
 * `SEVERE` up, a drive draws the map at [HOT_NAV_MAX_FPS] instead of the display's rate, so the
 * phone has room to render the voice and cool. [hot] is set by the thermal listener in
 * `MapViewModel`. While nothing of the map can be seen ([MapHidden]): [HIDDEN_MAX_FPS].
 *
 * MapLibre sleeps out the rest of a capped frame on its render thread after drawing it, and a
 * call that waits on that thread (a feature query) waits with it. So the cap comes off before
 * anything is written to a map shown again ([set], from the tickers), or the first frame of it
 * would hold the next for up to a second.
 */
object HeatCap {
    val hot = mutableStateOf(false)

    const val HOT_NAV_MAX_FPS = 30
    const val HIDDEN_MAX_FPS = 1
    // MapLibre ignores a cap of 0 or less; this one makes its frame budget well under a nanosecond.
    const val UNCAPPED = Int.MAX_VALUE

    /** The cap for a map that is [hidden], or shows a [drive] on a [hot] phone. */
    fun fps(hidden: Boolean, drive: Boolean, hot: Boolean): Int = when {
        hidden -> HIDDEN_MAX_FPS
        drive && hot -> HOT_NAV_MAX_FPS
        else -> UNCAPPED
    }

    /** Gives [mapView]'s renderer [fps] unless [applied] (what it has) says it has it already.
     *  False before the renderer exists. */
    fun set(mapView: MapView, applied: IntArray, fps: Int): Boolean {
        if (applied[0] == fps) return true
        if (runCatching { mapView.setMaximumFps(fps) }.isFailure) return false
        applied[0] = fps
        return true
    }

    @Composable
    fun Apply(mapView: MapView, ready: Boolean, drive: Boolean, hidden: Boolean, applied: IntArray) {
        val heat = drive && hot.value
        val want = fps(hidden, drive, hot.value)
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
