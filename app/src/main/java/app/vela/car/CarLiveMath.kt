package app.vela.car

import app.vela.core.model.LatLng
import app.vela.core.model.TrafficSpan
import app.vela.core.nav.RouteProjection
import kotlin.math.abs
import kotlin.math.pow

/** A car map camera: where it looks, and the side padding that moves its center of perspective. */
internal data class CarCam(
    val lat: Double,
    val lng: Double,
    val zoom: Double,
    val bearing: Double,
    val tilt: Double,
    val padLeft: Double,
    val padRight: Double,
) {
    /** Close enough to [o] that moving the camera would change no pixel worth a frame. */
    fun near(o: CarCam?): Boolean = o != null &&
        abs(lat - o.lat) < 1e-8 && abs(lng - o.lng) < 1e-8 && abs(zoom - o.zoom) < 1e-4 &&
        abs(CarLiveMath.angleDelta(bearing, o.bearing)) < 0.01 && abs(tilt - o.tilt) < 0.01 &&
        abs(padLeft - o.padLeft) < 0.5 && abs(padRight - o.padRight) < 0.5

    companion object {
        /** [a] moved [t] (0 to 1) of the way to [b], the bearing the short way round. */
        fun blend(a: CarCam, b: CarCam, t: Double): CarCam {
            val k = t.coerceIn(0.0, 1.0)
            fun mix(x: Double, y: Double) = x + (y - x) * k
            return CarCam(
                mix(a.lat, b.lat), mix(a.lng, b.lng), mix(a.zoom, b.zoom),
                CarLiveMath.normalize(a.bearing + CarLiveMath.angleDelta(a.bearing, b.bearing) * k),
                mix(a.tilt, b.tilt), mix(a.padLeft, b.padLeft), mix(a.padRight, b.padRight),
            )
        }
    }
}

/** The live car map's arithmetic, free of Android and MapLibre so it can be tested on the JVM. */
internal object CarLiveMath {
    /** The snapshot loop's tick, which the per-tick ease factors were tuned for. */
    const val TICK_S = CarMapRenderer.TICK_MS / 1000.0

    /** A jump the camera makes (a zoom button, a framing, recenter) glides over this long. */
    const val GLIDE_MS = 350L

    /** The route piece whose paint cuts the line under the arrow ([pieceStart]). */
    const val PIECE_M = 400.0
    /** A new piece starts this far behind the cut. */
    const val PIECE_BEHIND_M = 60.0
    /** The piece moves on once the cut is this close to its end. */
    const val PIECE_AHEAD_MIN_M = 80.0

    /** The share of a gap that a per-tick ease of [perTick] closes in [dtSec]: the snapshot loop's
     *  curve in time, the same at 14 frames a second or 120. */
    fun ease(perTick: Double, dtSec: Double): Double =
        if (dtSec <= 0.0) 0.0 else 1.0 - (1.0 - perTick.coerceIn(0.0, 1.0)).pow(dtSec / TICK_S)

    /** Smoothstep over a glide's share of time done. */
    fun glide(t: Double): Double {
        val x = t.coerceIn(0.0, 1.0)
        return x * x * (3.0 - 2.0 * x)
    }

    /** Signed shortest angular delta a to b in degrees, in (-180, 180]. */
    fun angleDelta(a: Double, b: Double): Double {
        var d = (b - a) % 360.0
        if (d < -180.0) d += 360.0
        if (d > 180.0) d -= 360.0
        return d
    }

    fun normalize(a: Double): Double = ((a % 360.0) + 360.0) % 360.0

    /** Whether a display frame at [frameNs] should step the map, the last stepped at [lastNs], so
     *  the map runs at no more than [capFps] on a faster display. */
    fun frameDue(frameNs: Long, lastNs: Long, capFps: Int): Boolean =
        lastNs == 0L || frameNs - lastNs >= (0.9e9 / capFps.coerceAtLeast(1)).toLong()

    /** The map's frame cap: the car display's rate, at most 60, at least 30. */
    fun capFor(displayHz: Float): Int = if (displayHz.isNaN() || displayHz <= 0f) 60 else displayHz.toInt().coerceIn(30, 60)

    /**
     * Where the cut piece starts: [start] while the cut [cutM] is on it with [PIECE_AHEAD_MIN_M]
     * to spare, else [PIECE_BEHIND_M] behind the cut. NaN [start] means no piece yet.
     */
    fun pieceStart(cutM: Double, start: Double, totalM: Double): Double {
        if (!start.isNaN() && cutM >= start && (cutM <= start + PIECE_M - PIECE_AHEAD_MIN_M || start + PIECE_M >= totalM)) return start
        return (cutM - PIECE_BEHIND_M).coerceIn(0.0, totalM.coerceAtLeast(0.0))
    }

    /** The traffic grade of each segment of a line with cumulative meters [cum]: the grade at the
     *  segment's midpoint, first span containing it, end exclusive, 1 to 3; 0 is free flow. */
    fun segmentLevels(cum: DoubleArray, spans: List<TrafficSpan>): IntArray =
        IntArray((cum.size - 1).coerceAtLeast(0)) { i ->
            val m = (cum[i] + cum[i + 1]) / 2.0
            spans.firstOrNull { m >= it.startMeters && m < it.startMeters + it.lengthMeters }?.level?.coerceIn(1, 3) ?: 0
        }

    /** A stretch of one traffic grade, in meters along the line. */
    data class Run(val fromM: Double, val toM: Double, val level: Int)

    /** The stretches of one grade between [fromM] and [toM], each segment taking its own grade. */
    fun runs(cum: DoubleArray, levels: IntArray, fromM: Double, toM: Double): List<Run> {
        if (cum.size < 2 || toM <= fromM) return emptyList()
        val out = ArrayList<Run>()
        var i = RouteProjection.segmentEnd(cum, fromM.coerceIn(0.0, cum.last())) - 1
        i = i.coerceIn(0, cum.size - 2)
        var at = fromM
        while (i < cum.size - 1 && at < toM) {
            val end = minOf(cum[i + 1], toM)
            if (end > at) {
                val lvl = levels.getOrElse(i) { 0 }
                val last = out.lastOrNull()
                if (last != null && last.level == lvl && abs(last.toM - at) < 1e-6) out[out.size - 1] = last.copy(toM = end)
                else out += Run(at, end, lvl)
                at = end
            }
            i++
        }
        return out
    }

    /** The points of [poly] from [fromM] to [toM] along it, the ends cut inside their segments. */
    fun slice(poly: List<LatLng>, cum: DoubleArray, fromM: Double, toM: Double): List<LatLng> {
        if (poly.size < 2 || toM <= fromM) return emptyList()
        val a = fromM.coerceIn(0.0, cum.last())
        val b = toM.coerceIn(0.0, cum.last())
        if (b <= a) return emptyList()
        val out = ArrayList<LatLng>()
        out += RouteProjection.pointAt(poly, cum, a)
        for (i in poly.indices) if (cum[i] > a && cum[i] < b) out += poly[i]
        out += RouteProjection.pointAt(poly, cum, b)
        return out
    }

    /** Where the route layers go: under the first label above the last bridge, as the phone seats
     *  its route, so a bridge cannot paint over it; else under the first label; else on top. */
    fun routeAnchor(ids: List<String>, isSymbol: List<Boolean>): String? {
        val lastBridge = ids.indexOfLast { it.startsWith("bridge_") }
        val from = if (lastBridge >= 0) lastBridge + 1 else 0
        for (i in from until ids.size) if (isSymbol.getOrElse(i) { false }) return ids[i]
        return null
    }

    /** Zoom stops for a glyph's icon size: [CarMapRenderer.controlGlyphPx] on a screen whose short
     *  side is [shortSidePx], times [tall], over the bitmap's [bitmapPx] height. */
    fun glyphSizeStops(shortSidePx: Int, bitmapPx: Int, tall: Float = 1f): List<Pair<Float, Float>> =
        (27..36).map { it / 2.0 }.map { z ->
            z.toFloat() to CarMapRenderer.controlGlyphPx(shortSidePx, z) * tall / bitmapPx.coerceAtLeast(1)
        }
}
