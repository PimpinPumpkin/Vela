package app.vela.car

import app.vela.core.model.LatLng
import app.vela.core.model.TrafficSpan
import app.vela.core.model.destinationPoint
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
    /** How much the car's arrow is squashed on the screen's vertical at [tiltDeg], so it lies on
     *  the tilted road: the cosine, as the phone's follow overlay squashes it, never under a fifth. */
    fun puckSquash(tiltDeg: Double): Double = kotlin.math.cos(Math.toRadians(tiltDeg)).coerceIn(0.2, 1.0)

    /** The turn to draw the arrow at, degrees clockwise from up, before a squash of [squash] on the
     *  screen's vertical, so that once squashed it points along [turnDeg]. */
    fun turnBeforeSquash(turnDeg: Double, squash: Double): Double {
        val a = Math.toRadians(turnDeg)
        return Math.toDegrees(kotlin.math.atan2(squash * kotlin.math.sin(a), kotlin.math.cos(a)))
    }

    /**
     * The part of a [w] by [h] surface the corner pieces go in (the speed badge and sign, the road
     * pill, the credit), as left, top, right, bottom: the host's [stable] area where it is
     * [visible] now. A host can keep a card column inside its stable area (Gearslip does, so an
     * app sizes its overlays from the whole map), and a piece in the stable area alone sat under
     * its cards. With no usable overlap, the stable area, else the visible area, else the surface.
     * An area is usable when it is more than [MIN_AREA_PX] each way.
     *
     * [buttonsHide]: this host narrows the visible area while its map buttons show
     * ([narrowsForButtons]). The stable area leaves room for them always, so while the visible one
     * reaches past it the buttons are hidden and the pieces may go right up to its right edge.
     */
    fun cornerArea(visible: IntArray?, stable: IntArray?, w: Int, h: Int, buttonsHide: Boolean = false): IntArray {
        fun usable(r: IntArray?) = r != null && r[2] - r[0] > MIN_AREA_PX && r[3] - r[1] > MIN_AREA_PX
        val s = stable?.takeIf { usable(it) }
        val v = visible?.takeIf { r -> r[2] > r[0] && r[3] > r[1] }
        if (s != null && v != null) {
            val both = intArrayOf(maxOf(s[0], v[0]), maxOf(s[1], v[1]), minOf(s[2], v[2]), minOf(s[3], v[3]))
            if (buttonsHide && v[2] > both[2]) both[2] = v[2]
            if (usable(both)) return both
        }
        return s ?: v ?: intArrayOf(0, 0, w, h)
    }

    /** Whether these two areas are a host's with its map buttons showing on the right and left out
     *  of the visible area: both end at the same place, short of the surface's right edge. A host
     *  that lays its buttons over the visible area never has this, and its visible area says
     *  nothing about them. */
    fun narrowsForButtons(visible: IntArray?, stable: IntArray?, w: Int): Boolean =
        visible != null && stable != null && kotlin.math.abs(visible[2] - stable[2]) <= 4 && w - stable[2] > MIN_AREA_PX

    /** The space under the speed badge and sign, at the scale [k], over an area that ends [inset]
     *  px above the surface's bottom. The host's own margin there counts, so the badge stands
     *  level with the host's lowest map button; a card's height does not. */
    fun badgeMargin(inset: Float, k: Float): Float =
        if (inset > 40f * k) 27f * k else maxOf(6f * k, 27f * k - inset)

    /** An area narrower or shorter than this is no place for the corner pieces. */
    const val MIN_AREA_PX = 40

    /**
     * Where a piece [top] to [bottom] tall and [left] to [right] wide goes so it stays clear of the
     * credit's box ([credit], left, top, right, bottom) with [gap] between: where it is when they do
     * not meet, else moved up by as much as it takes. Returns the new bottom.
     */
    fun clearOfCredit(left: Float, top: Float, right: Float, bottom: Float, credit: FloatArray, gap: Float): Float =
        if (right <= credit[0] - gap || left >= credit[2] + gap || bottom <= credit[1] - gap || top >= credit[3] + gap) bottom
        else credit[1] - gap

    /**
     * The arrow's row, in surface pixels, in a heading-up view of the visible area [visTop] to
     * [visBottom]: [CarMapRenderer.PUCK_DOWN] of the way down, raised to leave [room] px under it
     * to [areaBottom], the corner area's bottom, where the road pill goes. It rises no higher than
     * [CarMapRenderer.PUCK_DOWN_MIN] of the way down: on a map too short for that the arrow keeps
     * its row and the pill goes beside it. A [room] of 0 is no pill.
     */
    fun puckRowY(visTop: Double, visBottom: Double, areaBottom: Double, room: Double): Double {
        val h = visBottom - visTop
        val row = visTop + h * CarMapRenderer.PUCK_DOWN
        if (room <= 0.0) return row
        val fit = areaBottom - room
        return when {
            fit >= row -> row
            fit >= visTop + h * CarMapRenderer.PUCK_DOWN_MIN -> fit
            else -> row
        }
    }

    /**
     * The road pill's bottom when it sits under the arrow: [levelBottom], level with the speed
     * badge, when that leaves [gap] under the arrow's square (centered on [arrowY], [arrowHalf]
     * each way), else lower, just clear of it. NaN when a pill [pillH] tall would have to go below
     * [lowBottom] to clear it.
     */
    fun pillUnderBottom(arrowY: Float, arrowHalf: Float, gap: Float, pillH: Float, levelBottom: Float, lowBottom: Float): Float {
        val bottom = maxOf(levelBottom, arrowY + arrowHalf + gap + pillH)
        return if (bottom <= lowBottom) bottom else Float.NaN
    }

    /** The zoom a pinch is held in. */
    const val PINCH_ZOOM_MIN = 2.0
    const val PINCH_ZOOM_MAX = 20.0

    /** Ground meters per surface pixel at [lat] and [zoom] (MapLibre's 512 px tiles). */
    fun metersPerPixel(lat: Double, zoom: Double): Double = 78271.517 * kotlin.math.cos(Math.toRadians(lat)) / 2.0.pow(zoom)

    /**
     * A pinch by [scaleFactor] on the panned map, which is north-up and flat with [center] drawn at
     * ([areaCx], [areaCy]), the middle of the framing area: the new zoom, held in [PINCH_ZOOM_MIN]
     * to [PINCH_ZOOM_MAX], and the center moved so the ground under the fingers ([focusX],
     * [focusY]) stays under them. A host with no focal point (a zoom knob or buttons) reports a
     * negative focus, and the map zooms about its center: shifting toward that focus slid the map
     * half a screen per zoom step.
     */
    fun pinch(center: LatLng, zoom: Double, focusX: Float, focusY: Float, areaCx: Double, areaCy: Double, scaleFactor: Float): Pair<LatLng, Double> {
        val z = (zoom + kotlin.math.ln(scaleFactor.toDouble()) / kotlin.math.ln(2.0)).coerceIn(PINCH_ZOOM_MIN, PINCH_ZOOM_MAX)
        if (focusX < 0f || focusY < 0f) return center to z
        // The focus point's ground offset from the center shrinks by (before - after) meters per pixel.
        val shrink = metersPerPixel(center.lat, zoom) - metersPerPixel(center.lat, z)
        val moved = center.destinationPoint((focusX - areaCx) * shrink, 90.0).destinationPoint((focusY - areaCy) * shrink, 180.0)
        return moved to z
    }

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

    /**
     * The map's frame cap: the car display's rate, at most 60, at least 30. A [tuned] cap above 0
     * (the `carFrameCap` dial) holds it lower, between [FRAME_CAP_MIN] and 60: a host can send the
     * car fewer frames than the display it lends reports (Gearslip over Wi-Fi sends 30 of a
     * display that reports 60), and a map drawn at 55 then reaches the car unevenly.
     */
    fun capFor(displayHz: Float, tuned: Double = 0.0): Int {
        val display = if (displayHz.isNaN() || displayHz <= 0f) 60 else displayHz.toInt().coerceIn(30, 60)
        if (tuned.isNaN() || tuned <= 0.0) return display
        return minOf(display, Math.round(tuned).toInt().coerceIn(FRAME_CAP_MIN, 60))
    }

    /** The least frame cap the dial can set. */
    const val FRAME_CAP_MIN = 15

    /**
     * Where the cut piece starts: [start] while the cut [cutM] is on it with [PIECE_AHEAD_MIN_M]
     * to spare, else [PIECE_BEHIND_M] behind the cut. NaN [start] means no piece yet.
     */
    fun pieceStart(cutM: Double, start: Double, totalM: Double): Double {
        if (!start.isNaN() && cutM >= start && (cutM <= start + PIECE_M - PIECE_AHEAD_MIN_M || start + PIECE_M >= totalM)) return start
        return (cutM - PIECE_BEHIND_M).coerceIn(0.0, totalM.coerceAtLeast(0.0))
    }

    /** Whether the snapshot path strokes the driven part, from the route's start to the cut at
     *  [cutM]: only with the phone's "Road behind you" ([trail], `RouteTrail`) on. Off, the default,
     *  the line ends under the arrow, as on the phone and Google's car map. */
    fun drivenDrawn(trail: Boolean, cutM: Double): Boolean = trail && cutM > 0.0

    /** A color on the cut piece ([pieceSteps]) other than a traffic grade (0 to 3): the driven part
     *  in gray, the driven part left clear, and the paused lavender. */
    const val DRIVEN_GRAY = -1
    const val DRIVEN_CLEAR = -2
    const val PAUSED = -3

    /** One color of the cut piece, from [from] (a share of its length) to the next step. */
    data class PieceStep(val from: Double, val color: Int)

    /**
     * The cut piece's colors as steps along it from 0, for its line gradient. Up to the cut at [f]
     * (a share of the piece) the driven part: [DRIVEN_GRAY] with [trail] on, [DRIVEN_CLEAR] with it
     * off. After it the line ahead in its own colors: [PAUSED] while [paused], else each traffic run's
     * grade from where it starts ([runs], meters along the route, the piece [start] and [len] long).
     * The line ahead past the piece is its own layer from the piece's end, so with the trail off
     * nothing at all is drawn behind the arrow.
     */
    fun pieceSteps(f: Double, trail: Boolean, paused: Boolean, runs: List<Run>, start: Double, len: Double): List<PieceStep> {
        val cut = f.coerceIn(0.0, 1.0)
        val driven = if (trail) DRIVEN_GRAY else DRIVEN_CLEAR
        if (cut >= 1.0 || len <= 0.0) return listOf(PieceStep(0.0, driven))
        val out = ArrayList<PieceStep>()
        if (cut > 0.0) out += PieceStep(0.0, driven)
        fun add(at: Double, color: Int) {
            val last = out.lastOrNull()
            when {
                last != null && last.color == color -> Unit
                last != null && at <= last.from -> out[out.lastIndex] = PieceStep(last.from, color)
                else -> out += PieceStep(at, color)
            }
        }
        if (paused) add(cut, PAUSED)
        else {
            for (run in runs) {
                if ((run.toM - start) / len <= cut) continue
                add(maxOf(cut, (run.fromM - start) / len), run.level)
            }
            if (out.isEmpty() || out.last().color < 0) add(cut, 0)
        }
        return out
    }

    /** The box of [pts]: south, west, north, east. */
    fun box(pts: List<LatLng>): DoubleArray =
        doubleArrayOf(pts.minOf { it.lat }, pts.minOf { it.lng }, pts.maxOf { it.lat }, pts.maxOf { it.lng })

    /** Whether boxes [a] and [b] (south, west, north, east) overlap. */
    fun touches(a: DoubleArray, b: DoubleArray): Boolean = a[2] >= b[0] && a[0] <= b[2] && a[3] >= b[1] && a[1] <= b[3]

    /**
     * Whether a waiting copy cannot be seen to flash, so it shows without waiting for its tiles
     * ([CarPieceSlots.step]): its piece, [pieceM] long, is under [CarPieceSlots.PENDING_MIN_PX] on a
     * map at [mpp] meters a pixel, or the piece's [box] misses the [view]. A view not known counts as
     * seen.
     */
    fun pendingBlind(pieceM: Double, mpp: Double, box: DoubleArray?, view: DoubleArray?): Boolean =
        pieceM / mpp < CarPieceSlots.PENDING_MIN_PX || (box != null && view != null && !touches(box, view))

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

    /** The points of [poly] from [fromM] to [toM] along it, the ends cut inside their segments.
     *  The inner vertices are found by a binary search: the line ahead is sliced once per traffic
     *  run, and a scan from the start for each was quadratic on a long route. */
    fun slice(poly: List<LatLng>, cum: DoubleArray, fromM: Double, toM: Double): List<LatLng> {
        if (poly.size < 2 || toM <= fromM) return emptyList()
        val a = fromM.coerceIn(0.0, cum.last())
        val b = toM.coerceIn(0.0, cum.last())
        if (b <= a) return emptyList()
        val out = ArrayList<LatLng>()
        out += RouteProjection.pointAt(poly, cum, a)
        var i = RouteProjection.segmentEnd(cum, a)
        while (i < poly.size && cum[i] < b) {
            if (cum[i] > a) out += poly[i]
            i++
        }
        out += RouteProjection.pointAt(poly, cum, b)
        return out
    }

    /** Zoom stops for a glyph's icon size: [CarMapRenderer.controlGlyphPx] at the overlay scale
     *  [scale] ([CarScale]), times [tall], over the bitmap's [bitmapPx] height. */
    fun glyphSizeStops(scale: Float, bitmapPx: Int, tall: Float = 1f): List<Pair<Float, Float>> =
        (27..36).map { it / 2.0 }.map { z ->
            z.toFloat() to CarMapRenderer.controlGlyphPx(scale, z) * tall / bitmapPx.coerceAtLeast(1)
        }
}

/**
 * The live map's two copies of the moving line, each a cut piece and the line ahead after it
 * (SPEC 10.6). A paint change lands on the next frame and a source's new geometry a frame or more
 * later, so a piece moved in place drew its new gradient over its old geometry, and the road
 * behind the arrow showed in the line's colors. A move goes into the hidden copy, tagged with a new
 * generation and drawn at [PENDING_OPACITY] (at 0 MapLibre never tiles its source), and [step]
 * shows it once its tiles hold that generation, the other copy going in the same frame and its
 * sources emptied, so nothing old is left to show.
 */
internal class CarPieceSlots {
    /** What a copy holds: its piece's range in meters along [route], the generation of its upload,
     *  and the gradient texel last painted on it. */
    class Copy {
        var start = Double.NaN
        var end = Double.NaN
        var gen = -1
        var route: Any? = null
        var texel = Int.MIN_VALUE

        val filled: Boolean get() = !start.isNaN()

        internal fun clear() {
            start = Double.NaN; end = Double.NaN; gen = -1; route = null; texel = Int.MIN_VALUE
        }
    }

    val copies = arrayOf(Copy(), Copy())

    /** The copy on screen, or -1 before the first move. */
    var shown = -1
        private set

    /** The copy waiting for its tiles, or -1. */
    var pending = -1
        private set

    private var seen = 0
    private var passes = 0
    private var frames = 0
    private var gen = 0

    /** How the last waiting copy was shown, for the `VelaCar` log: the frames it waited and why it
     *  stopped (`tiles`, `unseen` or `backstop`). */
    var lastShown = ""
        private set

    /** The copy holding the newest piece: the pending one, else the one on screen. */
    val newest: Int get() = if (pending >= 0) pending else shown

    /**
     * A new piece from [start] to [end] meters along [route]: the copy to upload into, whose
     * [Copy.gen] tags the upload. With no copy on screen it is shown at once, since there is no old
     * geometry for its paint to land on. A move while another waits replaces the waiting one.
     */
    fun move(start: Double, end: Double, route: Any?): Int {
        val s = if (shown < 0) 0 else 1 - shown
        gen++
        copies[s].also { it.clear(); it.start = start; it.end = end; it.gen = gen; it.route = route }
        if (shown < 0) {
            shown = s; pending = -1
        } else {
            pending = s; seen = 0; passes = 0; frames = 0
        }
        return s
    }

    /**
     * One frame with a copy [pending]. [blind] when it cannot be seen to flash: off screen, or too
     * short on screen for the tiler to keep it ([PENDING_MIN_PX]); it shows at once. [holds] asks
     * whether its tiles hold its generation, and is not asked when [blind]. It shows on the
     * [SEEN_FRAMES]th frame they do, which is the frame after the new geometry is in, and after
     * [MAX_PASSES] frames whatever its tiles say. True when it is shown now: the caller shows it,
     * hides the other copy and empties that one's sources in the same frame.
     */
    fun step(blind: Boolean, holds: () -> Boolean): Boolean {
        val p = pending
        if (p < 0) return false
        frames++
        if (!blind && holds()) seen++
        if (blind || seen >= SEEN_FRAMES || ++passes >= MAX_PASSES) {
            lastShown = "$frames frames, " + when {
                blind -> "unseen"
                seen >= SEEN_FRAMES -> "tiles"
                else -> "backstop"
            }
            copies[1 - p].clear()
            shown = p
            pending = -1
            return true
        }
        return false
    }

    /** A new style or a new mode: both copies empty, none on screen. */
    fun reset() {
        copies.forEach { it.clear() }
        shown = -1; pending = -1; seen = 0; passes = 0
    }

    companion object {
        /** A waiting copy's opacity: at 0 MapLibre skips the layer and never tiles its source. */
        const val PENDING_OPACITY = 0.004f
        const val SEEN_FRAMES = 2
        const val MAX_PASSES = 40
        /** A waiting piece shorter than this on screen shows at once. MapLibre's tiler drops a line
         *  under 0.375 px of its tile, so the tiles of a piece that short never report. */
        const val PENDING_MIN_PX = 4.0
    }
}

/**
 * Whether the live car map has stopped reaching the car's screen while it should be moving (SPEC
 * 10.6). Its frames wait on the phone's display timing, which slows in always-on display: a Pixel 4a
 * halves the map to 30 frames a second, and a panel that refreshes once a second there leaves the car
 * a still picture under turn cards that go on counting. Fed once a second.
 */
internal class CarStallWatch {
    private var bad = 0

    /**
     * One second of the frame loop. [looped]: it never went idle. [steps] it ran, [moves] of the camera
     * it made and [frames] the map drew. Returns how many stalled seconds in a row this makes: the
     * loop's own callback did not come, or the camera moved and next to nothing was drawn. An arrow
     * moving over a still map draws no map frames and is no stall.
     */
    fun second(looped: Boolean, steps: Int, moves: Int, frames: Int): Int {
        val starved = looped && steps < STALL_FPS
        val undrawn = moves >= STALL_MOVES && frames < STALL_FPS
        bad = if (starved || undrawn) bad + 1 else 0
        return bad
    }

    fun reset() { bad = 0 }

    companion object {
        /** Fewer frames than this in a second is a still picture. A software GL emulator draws 6. */
        const val STALL_FPS = 3
        /** Camera moves in a second that should have drawn. */
        const val STALL_MOVES = 12
        /** Stalled seconds in a row before snapshots take over. Dial `carStallS`, 0 never. */
        const val STALL_S = 4.0

        /** The dial's value as seconds, 2 to 30, or null for never. */
        fun limit(dial: Double): Int? = if (dial <= 0.0) null else dial.coerceIn(2.0, 30.0).toInt()
    }
}
