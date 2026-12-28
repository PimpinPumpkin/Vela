package app.vela.ui.map

import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import app.vela.ui.AppTune
import org.maplibre.android.maps.MapLibreMap
import kotlin.math.floor

/**
 * A pinch going in, or a flight to a far place, passes whole zooms nobody stops at, and at each the engine asked for, read and laid
 * out the tiles of every source anew, to throw them away a moment later. So the tiles go on being chosen by the whole zoom the move
 * began at ([shift], through MapLibre's LOD zoom shift): what is shown is scaled, and it sharpens when the fingers are done. The
 * zoom the map rests at gets its own at once. Going out nothing is held: the finer tiles would be four times as many with each zoom.
 * Not while a drive runs. Dials: `debug.vela.tune.zoomHold` 0 (fingers) and `flightHold` 0 (flights) turn it off.
 */
internal object ZoomHold {
    /** So many whole zooms at most: past that the picture gets too coarse. */
    private const val MOST = 3
    /** Fingers that lie still this long have arrived. */
    private const val STILL_MS = 120L
    /** Where in the held whole zoom the tiles are chosen. */
    private const val AT = 0.9
    /** A flight's tiles of the end are asked for this much before it. */
    private const val EARLY = 0.7

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var base = Double.NaN
    private var held = 0.0
    private var map: java.lang.ref.WeakReference<MapLibreMap>? = null
    private var down = false
    private var goal: Double? = null
    private var flights = 0
    private val end = Runnable { free() }

    /** What to add to the zoom [now] so that tiles are chosen as at the whole zoom of [base]; 0 while the move is still in it. */
    internal fun shift(base: Double, now: Double): Double = (floor(base) + AT - now).coerceAtMost(0.0)

    /**
     * The same for a flight from its lowest point [low] in to [goal]: the tiles of the whole zooms on the way are not asked for,
     * but those of the end already [EARLY] before it. From one city to another every source asked for its tiles at each zoom on
     * the way, and the tiles of the end stood in line behind them.
     */
    internal fun flight(low: Double, now: Double, goal: Double): Double {
        val end = floor(goal + 1e-3)
        val at = floor(now)
        return if (at >= end || at <= floor(low) && goal - now > EARLY) 0.0
        else if (goal - now <= EARLY) end + 0.5 - now
        else floor(low) + AT - now
    }

    /** A new map: listen to its camera. [driving] is true while a drive runs, whose camera holds nothing. */
    fun watch(map: MapLibreMap, driving: () -> Boolean) {
        free()
        down = false
        goal = null
        map.addOnCameraMoveListener { moved(map, driving()) }
    }

    /** Every touch of the map. */
    fun touch(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> down = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                down = false
                free()
            }
        }
    }

    /** A flight to [zoom] is about to start; give the returned number to [landed] when it is over. */
    fun flightTo(zoom: Double): Int {
        goal = zoom
        base = Double.NaN
        return ++flights
    }

    /** Flight [number] landed or was canceled; a later one may be under way by now. */
    fun landed(number: Int) {
        if (number != flights || goal == null) return
        goal = null
        free()
    }

    private fun moved(m: MapLibreMap, driving: Boolean) {
        val z = m.cameraPosition.zoom
        val to = goal
        if (to != null && !down && !driving) {
            if (AppTune.local("flightHold") == 0.0) return
            if (base.isNaN() || z < base) base = z
            hold(m, flight(base, z, to))
            return
        }
        if (!down || driving || AppTune.local("zoomHold") == 0.0) {
            free()
            return
        }
        if (base.isNaN() || z < base) base = z // the lowest point of the move: out and in again begins there
        if (floor(z) - floor(base) > MOST) {
            free()
            base = floor(z) - 1
        }
        hold(m, shift(base, z))
    }

    private fun hold(m: MapLibreMap, s: Double) {
        if (s != held) {
            held = s
            map = java.lang.ref.WeakReference(m)
            runCatching { m.setTileLodZoomShift(own() + s) }
        }
        main.removeCallbacks(end)
        if (s != 0.0) main.postDelayed(end, STILL_MS)
    }

    /** The camera rests, or nearly: the map takes the tiles of its own zoom. */
    private fun free() {
        base = Double.NaN
        if (held == 0.0) return
        main.removeCallbacks(end)
        held = 0.0
        runCatching { map?.get()?.setTileLodZoomShift(own()) }
    }

    /** The shift the map was set up with. */
    private fun own() = AppTune.value("lodShift", 0.0).coerceIn(-1.0, 0.0)
}
