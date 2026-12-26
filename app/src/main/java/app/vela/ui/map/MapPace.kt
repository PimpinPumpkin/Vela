package app.vela.ui.map

import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow

/** How fast the camera goes, so an upload that makes the renderer cut its tiles again waits for a slow moment. Main thread. */
internal class MapPace {
    private var dpPerS = 0.0
    private var zoomPerS = 0.0
    private var measuredAt = 0L
    private var stepAt = 0L
    private var fromLat = 0.0
    private var fromLng = 0.0
    private var fromZoom = 0.0

    /** Every step of the camera. The pace is measured over [PACE_MS]; the first step of a move counts as fast until then. */
    fun stepped(lat: Double, lng: Double, zoom: Double) {
        val now = SystemClock.uptimeMillis()
        val ms = now - measuredAt
        val moving = now - stepAt <= 200L
        stepAt = now
        if (moving) {
            if (ms < PACE_MS) return
            val dpPerDegree = 512.0 * 2.0.pow(zoom) / 360.0
            dpPerS = hypot((lat - fromLat) / cos(Math.toRadians(lat.coerceIn(-85.0, 85.0))), lng - fromLng) * dpPerDegree * 1000 / ms
            zoomPerS = abs(zoom - fromZoom) * 1000 / ms
        } else dpPerS = Double.MAX_VALUE
        measuredAt = now; fromLat = lat; fromLng = lng; fromZoom = zoom
    }

    /** A finger moves the map, or its fling. Set by the camera listeners. */
    var hand = false

    /** No step for 300 ms: no next stroke of a finger is on its way. */
    fun still(): Boolean = SystemClock.uptimeMillis() - stepAt >= 300L

    fun fast() = SystemClock.uptimeMillis() - stepAt < 60L && (dpPerS > SLOW_DP_S || zoomPerS > SLOW_ZOOM_S)

    /** Waits for a slow moment, until [REST_MS] after [since] at the latest. */
    suspend fun rest(since: Long) { while (fast() && SystemClock.uptimeMillis() - since < REST_MS) delay(16) }

    /** Waits until the map is [still], or until [now] says that it cannot wait. */
    suspend fun settle(now: () -> Boolean) { while (!still() && !now()) delay(24) }

    private companion object {
        const val PACE_MS = 40L
        const val REST_MS = 800L
        const val SLOW_DP_S = 120.0
        const val SLOW_ZOOM_S = 0.25
    }
}
