package app.vela.ui.map

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * The one rule for every camera move the browse map makes by itself. The time grows with the pan and with the zoom, the course is one
 * curve. The rule and its numbers are Google Maps' own, and were checked against screen recordings of it, frame by frame (SPEC 4.7).
 */
internal object CameraMoves {
    const val MIN_MS = 800
    const val MAX_MS = 2000

    /** A move that goes with a list sheet: to the results a search framed, and back to them. */
    const val LIST_MS = 250

    /** A flight never rises above this zoom. */
    private const val MIN_ZOOM = 1.0

    /** How far a flight is after the share [t] of its time: (1 - 0.01^t) / 0.99, half way at 15 %, 90 % at 49 %. */
    fun progress(t: Double): Double = (1.0 - 0.01.pow(t.coerceIn(0.0, 1.0))) / 0.99

    /** Screens (twice the longer side) from [a] to [b] at the lower of the two zooms. */
    fun screens(a: CameraFlight.Pose, b: CameraFlight.Pose, view: CameraFlight.Viewport): Double {
        val x = (CameraFlight.lngNear(b.lng, a.lng) - a.lng) / 360.0
        val y = CameraFlight.mercatorY(b.lat) - CameraFlight.mercatorY(a.lat)
        val side = max(view.widthDp, view.heightDp)
        return if (side <= 0.0) 0.0 else hypot(x, y) * CameraFlight.WORLD_DP * 2.0.pow(min(a.zoom, b.zoom)) / (2.0 * side)
    }

    /** How many levels a flight over [screens] first rises: none up to one, then one per doubling, and never past the world. */
    fun rise(screens: Double, lowZoom: Double): Double =
        if (screens <= 1.0) 0.0 else min(ln(screens) / ln(2.0), max(0.0, lowZoom - MIN_ZOOM))

    /** The time of a move over [screens] that spans [levels] of zoom, its rise included. */
    fun ms(screens: Double, levels: Double): Int = (MIN_MS + (MAX_MS - MIN_MS) * min(1.0, 0.5 * screens + 0.5 * levels / 4.0)).toInt()

    /**
     * The move from [a] to [b]. Tilt and turn run on [progress]. The camera's height is a parabola over it, from one end over the top to
     * the other (a move that does not rise has its top at the higher end), and the pan is slow near the ground and fast at the top.
     * A [listMove] takes [LIST_MS], unless it is so far that the flight rises.
     */
    fun plan(a: CameraFlight.Pose, b: CameraFlight.Pose, view: CameraFlight.Viewport, listMove: Boolean = false): CameraFlight.Plan {
        val low = min(a.zoom, b.zoom)
        val dz = b.zoom - a.zoom
        val wide = screens(a, b, view)
        val up = rise(wide, low)
        val time = if (listMove && up <= 0.0) LIST_MS else ms(wide, abs(dz) + up)
        if (up <= 0.0 && abs(dz) < 0.001) return CameraFlight.Plan(time) { t -> progress(t).let { CameraFlight.Sample(it, it, 0.0) } }
        // Heights as multiples of the start's.
        val end = 2.0.pow(-dz)
        val top = max(1.0, end) * 2.0.pow(up)
        val from = -sqrt(top - 1.0)
        val to = sqrt(top - end)
        val c = 1.1 * max(top - 1.0, top - end)
        fun way(v: Double) = c * (v - from) + (from.pow(3) - v.pow(3)) / 3.0
        return CameraFlight.Plan(time) { t ->
            val e = progress(t)
            val v = from + (to - from) * e
            val zoom = -ln(top - v * v) / ln(2.0) // levels from the start's
            // The share of the zoom, without the rise: where a flight that is aimed again goes on from.
            val w = if (dz > 0.0) e * e else 1.0 - (1.0 - e) * (1.0 - e)
            val share = if (abs(dz) < 0.001) e else -ln(1.0 + (end - 1.0) * w) / ln(2.0) / dz
            CameraFlight.Sample(way(v) / way(to), share, zoom - dz * share, e)
        }
    }

    /**
     * Whether a finger that only lies down stops the flight; one that moves the map stops every flight. The camera then stands. A flight
     * [toDot] goes on, because the follow would take the camera on from the stop, and so does a [drive]'s own.
     */
    fun stopsAtTouch(drive: Boolean, toDot: Boolean): Boolean = !drive && !toDot
}
