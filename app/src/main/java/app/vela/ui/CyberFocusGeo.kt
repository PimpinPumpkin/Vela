package app.vela.ui

import app.vela.core.model.LatLng
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The pure parts of the Cyber focus style (SPEC 8, Moving vehicles): the lit corridor around the route ahead
 * (a buffer polygon, checked to be simple), the light packets' places and fades, the timing curves
 * of the lock-on, the ring and the scan line, the stop countdown text, the ground grid's step, and
 * the chase camera's smoothing. No Android types, so every number is unit tested on the desk
 * (CyberFocusGeoTest); the drawing (CyberFocusOverlay.kt, CyberFocusLayers.kt) only applies them.
 */
internal object CyberGeo {
    // ---- Corridor (the map stays lit around the route ahead; the rest is dimmed) ----
    const val CORRIDOR_HALF_M = 120.0
    const val CORRIDOR_BACK_M = 80.0       // lit behind the vehicle too, so it never sits at the dark edge
    const val CORRIDOR_AHEAD_M = 6_000.0
    const val CORRIDOR_MAX_SAMPLES = 100
    const val MITER_MAX = 2.0
    /** Sample spacings tried in turn: a tighter bend can fold the buffer over itself, a coarser spacing then cuts it. */
    val CORRIDOR_STEPS_M = doubleArrayOf(100.0, 160.0, 260.0)

    private const val DEG_M = 6_371_000.0 * PI / 180.0

    /** A closed ring of lng/lat pairs ([n] points, the first repeated at the end). */
    class Ring(val xy: DoubleArray, val n: Int)

    /**
     * The buffer of the line between [fromM] and [toM] along it, [halfM] meters each side, as a
     * ring that runs forward down the left side and back up the right (clockwise, so a hole in a
     * GeoJSON polygon). The line is resampled every [stepM] or more (at most
     * [CORRIDOR_MAX_SAMPLES] samples); null when it is shorter than 20 m or the buffer folds over
     * itself at this spacing.
     */
    fun corridorRing(
        pts: List<LatLng>, cum: DoubleArray, total: Double, fromM: Double, toM: Double,
        halfM: Double = CORRIDOR_HALF_M, stepM: Double = CORRIDOR_STEPS_M[0],
    ): Ring? {
        if (pts.size < 2 || total <= 0.0 || cum.size < pts.size) return null
        val a = fromM.coerceIn(0.0, total)
        val b = toM.coerceIn(0.0, total)
        val len = b - a
        if (len < 20.0) return null
        val n = max(2, min(CORRIDOR_MAX_SAMPLES, (len / stepM).toInt() + 1))
        val lat = DoubleArray(n)
        val lng = DoubleArray(n)
        val o = DoubleArray(2)
        for (i in 0 until n) {
            VehicleTrack.pointAtDistanceInto(pts, cum, total, a + len * i / (n - 1), o)
            lat[i] = o[0]; lng[i] = o[1]
        }
        return offsetRing(lat, lng, n, halfM)
    }

    /** The corridor of the route [distM] meters in: the tightest spacing that gives a simple ring, else null (no dim then). */
    fun corridor(pts: List<LatLng>, cum: DoubleArray, total: Double, distM: Double): Ring? {
        val from = max(0.0, distM - CORRIDOR_BACK_M)
        val to = min(total, distM + CORRIDOR_AHEAD_M)
        for (step in CORRIDOR_STEPS_M) corridorRing(pts, cum, total, from, to, CORRIDOR_HALF_M, step)?.let { return it }
        return null
    }

    /** The two offset sides of the sampled line (mitered, miter length at most [MITER_MAX] times [halfM]) as one ring, or null when it is not simple. */
    fun offsetRing(lat: DoubleArray, lng: DoubleArray, n: Int, halfM: Double): Ring? {
        if (n < 2) return null
        val lat0 = lat[0]
        val lng0 = lng[0]
        val kx = cos(Math.toRadians(lat0)) * DEG_M
        val x = DoubleArray(n) { (lng[it] - lng0) * kx }
        val y = DoubleArray(n) { (lat[it] - lat0) * DEG_M }
        val ux = DoubleArray(n - 1)
        val uy = DoubleArray(n - 1)
        var px = 0.0
        var py = 1.0
        for (i in 0 until n - 1) {
            val dx = x[i + 1] - x[i]
            val dy = y[i + 1] - y[i]
            val l = hypot(dx, dy)
            if (l > 1e-6) { px = dx / l; py = dy / l }
            ux[i] = px; uy[i] = py
        }
        val m = 2 * n + 1
        val rx = DoubleArray(m)
        val ry = DoubleArray(m)
        for (i in 0 until n) {
            val sa = if (i == 0) 0 else i - 1
            val sb = if (i == n - 1) n - 2 else i
            var tx = ux[sa] + ux[sb]
            var ty = uy[sa] + uy[sb]
            val tl = hypot(tx, ty)
            val nx: Double
            val ny: Double
            var s = 1.0
            if (tl < 1e-6) { nx = -uy[sb]; ny = ux[sb] } else {
                tx /= tl; ty /= tl
                nx = -ty; ny = tx
                val c = nx * -uy[sb] + ny * ux[sb] // cosine of half the turn
                s = 1.0 / max(c, 1.0 / MITER_MAX)
            }
            val ox = nx * halfM * s
            val oy = ny * halfM * s
            rx[i] = x[i] + ox; ry[i] = y[i] + oy
            rx[m - 2 - i] = x[i] - ox; ry[m - 2 - i] = y[i] - oy
        }
        rx[m - 1] = rx[0]; ry[m - 1] = ry[0]
        if (!isSimple(rx, ry, m)) return null
        val out = DoubleArray(2 * m)
        for (i in 0 until m) {
            out[2 * i] = lng0 + rx[i] / kx
            out[2 * i + 1] = lat0 + ry[i] / DEG_M
        }
        return Ring(out, m)
    }

    /** True when no two edges of the closed polyline of [m] points cross each other (adjacent edges may share an end). */
    fun isSimple(x: DoubleArray, y: DoubleArray, m: Int): Boolean {
        val edges = m - 1
        for (i in 0 until edges) {
            for (j in i + 2 until edges) {
                if (i == 0 && j == edges - 1) continue // the first and last edge meet at the closing point
                if (cross(x[i], y[i], x[i + 1], y[i + 1], x[j], y[j], x[j + 1], y[j + 1])) return false
            }
        }
        return true
    }

    private fun orient(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double): Double =
        (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)

    /** Proper crossing of segment a-b with c-d (touching at an end does not count). */
    private fun cross(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double, dx: Double, dy: Double): Boolean {
        val o1 = orient(ax, ay, bx, by, cx, cy)
        val o2 = orient(ax, ay, bx, by, dx, dy)
        val o3 = orient(cx, cy, dx, dy, ax, ay)
        val o4 = orient(cx, cy, dx, dy, bx, by)
        return ((o1 > 0 && o2 < 0) || (o1 < 0 && o2 > 0)) && ((o3 > 0 && o4 < 0) || (o3 < 0 && o4 > 0))
    }

    const val DIM_EMPTY = VehicleJson.EMPTY

    /** The dim layer's GeoJSON: the whole world with the [ring] cut out; empty (no dim) when there is no ring. */
    fun dimJson(sb: StringBuilder, ring: Ring?): String {
        if (ring == null) return DIM_EMPTY
        sb.setLength(0)
        sb.append("{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[")
        sb.append("[[-180,-85],[180,-85],[180,85],[-180,85],[-180,-85]],[")
        for (i in 0 until ring.n) {
            if (i > 0) sb.append(',')
            sb.append('[')
            VehicleJson.appendCoord(sb, ring.xy[2 * i])
            sb.append(',')
            VehicleJson.appendCoord(sb, ring.xy[2 * i + 1])
            sb.append(']')
        }
        sb.append("]]}}]}")
        return sb.toString()
    }

    // ---- Ghost route behind: fades with distance behind the vehicle ----
    /** Bands behind the vehicle (meters back from it) and the opacity of each; beyond the last band the last opacity holds. */
    val GHOST_BANDS_M = doubleArrayOf(250.0, 700.0)
    val GHOST_FADE = floatArrayOf(0.55f, 0.32f, 0.14f)

    /** Desaturates `#rrggbb` toward its own gray, keeping [keep] (0..1) of the color; the input is returned when unreadable. */
    fun desaturate(color: String, keep: Double): String {
        val rgb = VehicleShapes.parse(color) ?: return color
        val r = rgb shr 16 and 255
        val g = rgb shr 8 and 255
        val b = rgb and 255
        val gray = 0.2126 * r + 0.7152 * g + 0.0722 * b
        fun mix(c: Int) = (gray + (c - gray) * keep).toInt().coerceIn(0, 255)
        return String.format(java.util.Locale.US, "#%02x%02x%02x", mix(r), mix(g), mix(b))
    }

    // ---- Light packets (small bright dots flowing along the route ahead toward the next stop) ----
    const val PACKETS = 4
    const val PACKET_PERIOD_MS = 2_800L
    const val PACKET_SPAN_MIN_M = 120.0
    const val PACKET_SPAN_MAX_M = 700.0
    const val PACKET_SPAN_NO_STOP_M = 500.0

    /** Where along its run packet [i] of [n] is at clock [tMs]: 0 at the vehicle, 1 at the end of the span. Evenly spaced, wrapping. */
    fun packetPhase(tMs: Long, i: Int, n: Int = PACKETS, periodMs: Long = PACKET_PERIOD_MS): Double {
        val base = (((tMs % periodMs) + periodMs) % periodMs).toDouble() / periodMs
        return (base + i.toDouble() / n) % 1.0
    }

    /** Fade at the ends of the run: in over the first 10%, out over the last 25%. */
    fun packetAlpha(phase: Double): Double = min(1.0, min(phase / 0.10, (1.0 - phase) / 0.25)).coerceIn(0.0, 1.0)

    /** The length of the run: to the next stop (kept between [PACKET_SPAN_MIN_M] and [PACKET_SPAN_MAX_M]) or a fixed one without stops, never past the end of the line; 0 when under 25 m is left. */
    fun packetSpanM(aheadM: Double, nextStopM: Double?): Double {
        if (aheadM < 25.0) return 0.0
        val want = if (nextStopM != null && nextStopM > 30.0) nextStopM.coerceIn(PACKET_SPAN_MIN_M, PACKET_SPAN_MAX_M) else PACKET_SPAN_NO_STOP_M
        return min(want, aheadM)
    }

    // ---- Overlay timing (all in ms since the lock-on) ----
    const val LOCK_MS = 600f
    const val LOCK_FROM = 1.6f
    const val RING_MS = 1_100f
    const val RING_LATE_MS = 140f
    const val SWEEP_MS = 2_000f

    fun easeOutCubic(t: Float): Float { val u = 1f - t.coerceIn(0f, 1f); return 1f - u * u * u }

    /** The brackets' scale: [LOCK_FROM] at the tap, 1 (fitted to the vehicle) after [LOCK_MS]. */
    fun lockScale(ms: Float): Float = 1f + (LOCK_FROM - 1f) * (1f - easeOutCubic(ms / LOCK_MS))

    /** The brackets' opacity: in over the first 150 ms. */
    fun lockAlpha(ms: Float): Float = (ms / 150f).coerceIn(0f, 1f)

    /** How many characters of a [len] long lock label show: typed out between 250 and 650 ms. */
    fun labelChars(ms: Float, len: Int): Int = (((ms - 250f) / 400f).coerceIn(0f, 1f) * len + 0.001f).toInt().coerceIn(0, len)

    /** The scan ring's radius as a share of its full size, [delayMs] after the lock-on; 0 before it starts. */
    fun ringFrac(ms: Float, delayMs: Float = 0f): Float = easeOutCubic((ms - delayMs) / RING_MS)

    /** The ring's opacity: bright as it leaves, gone at the end. 0 before the start and after it. */
    fun ringAlpha(ms: Float, delayMs: Float = 0f): Float {
        val t = (ms - delayMs) / RING_MS
        if (t <= 0f || t >= 1f) return 0f
        val u = 1f - t
        return u * u
    }

    /** Where the scan line stands along the vehicle: -0.5 (rear) to +0.5 (front), once every [SWEEP_MS]. */
    fun sweepPos(ms: Float): Float = ((ms % SWEEP_MS) / SWEEP_MS) - 0.5f

    // ---- Stops ----
    /** `mm:ss`, or `h:mm:ss` from an hour on; 00:00 once it is due. */
    fun countdown(sec: Long): String {
        val s = max(0L, sec)
        val h = s / 3600
        val m = (s / 60) % 60
        val ss = s % 60
        val mm = if (m < 10) "0$m" else "$m"
        val sx = if (ss < 10) "0$ss" else "$ss"
        return if (h > 0) "$h:$mm:$sx" else "$mm:$sx"
    }

    /** The chip text: the stop name in capitals, cut to [maxName] characters, two spaces, the countdown. */
    fun chipText(name: String, sec: Long, maxName: Int = 14): String {
        val n = name.trim().uppercase()
        val cut = if (n.length > maxName) n.substring(0, maxName - 1) + "…" else n
        return cut + "  " + countdown(sec)
    }

    /** The pillar's height share by camera tilt: nothing flat on the map (a glowing ring only), full from [full] degrees. */
    fun pillarGrow(tiltDeg: Double, flat: Double = 8.0, full: Double = 22.0): Double {
        val t = ((tiltDeg - flat) / (full - flat)).coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
    }

    // ---- Ground grid ----
    /** The grid's rung spacing (25, 50 or 100 m) so rungs stay at least 14 dp apart; 0 when that is more than 100 m (zoomed out: no grid). */
    fun gridStepM(mppDp: Double): Double {
        for (s in doubleArrayOf(25.0, 50.0, 100.0)) if (s / mppDp >= 14.0) return s
        return 0.0
    }

    /** Lateral rail offsets across the corridor for a rung spacing: multiples of [stepM] inside the half width, plus both edges. */
    fun railOffsets(stepM: Double, halfM: Double = CORRIDOR_HALF_M): DoubleArray {
        val k = (halfM / stepM).toInt()
        val inner = if (k * stepM >= halfM - 1e-6) k - 1 else k
        val out = DoubleArray(2 * inner + 3)
        var j = 0
        out[j++] = -halfM
        for (i in -inner..inner) out[j++] = i * stepM
        out[j++] = halfM
        return out
    }

    // ---- Chase camera (Follow in Cyber) ----
    const val CHASE_TILT_DEG = 55.0
    const val CHASE_AHEAD_DP = 100.0
    const val TAU_TILT_MS = 700.0
    const val TAU_BEARING_MS = 650.0
    const val TAU_CENTER_MS = 350.0

    /** Share of the remaining distance covered in [dtMs] by an exponential approach with time constant [tauMs]. */
    fun approach(dtMs: Double, tauMs: Double): Double = 1.0 - exp(-max(0.0, dtMs) / tauMs)

    /** [cur] moved toward [target] by [approach]. */
    fun smooth(cur: Double, target: Double, dtMs: Double, tauMs: Double): Double = cur + (target - cur) * approach(dtMs, tauMs)

    /** Degrees [cur] moved toward [target] by the shorter way round, result in 0..360. */
    fun smoothAngle(cur: Double, target: Double, dtMs: Double, tauMs: Double): Double {
        var d = (target - cur) % 360.0
        if (d > 180.0) d -= 360.0
        if (d < -180.0) d += 360.0
        val r = (cur + d * approach(dtMs, tauMs)) % 360.0
        return if (r < 0) r + 360.0 else r
    }

    /** The point [aheadM] meters ahead of [lat],[lng] along [headingDeg] (clockwise from north) into [out] as lat, lng: the chase camera looks at it, so the vehicle sits low on the screen. */
    fun chaseCenter(lat: Double, lng: Double, headingDeg: Double, aheadM: Double, out: DoubleArray) {
        val h = Math.toRadians(headingDeg)
        out[0] = lat + cos(h) * aheadM / DEG_M
        out[1] = lng + sin(h) * aheadM / (DEG_M * max(0.01, cos(Math.toRadians(lat))))
    }

    // ---- Speed ----
    /** Speed from two positions [dtMs] apart (equirectangular, fine for meters), smoothed into [prev] when it is not NaN; capped at 90 m/s. */
    fun speedMps(prev: Double, lat0: Double, lng0: Double, lat1: Double, lng1: Double, dtMs: Long): Double {
        if (dtMs <= 0L) return if (prev.isNaN()) 0.0 else prev
        val dy = (lat1 - lat0) * DEG_M
        val dx = (lng1 - lng0) * DEG_M * cos(Math.toRadians((lat0 + lat1) / 2))
        val v = min(90.0, hypot(dx, dy) / (dtMs / 1000.0))
        return if (prev.isNaN()) v else prev + (v - prev) * 0.5
    }

    /** Bearing of the vector (east, north) in degrees clockwise from north; kept here so the overlay and the camera agree. */
    fun bearingOf(east: Double, north: Double): Double {
        val b = Math.toDegrees(atan2(east, north))
        return if (b < 0) b + 360.0 else b
    }

    /** True when the distance between two angles is under [tol] degrees. */
    fun sameAngle(a: Double, b: Double, tol: Double): Boolean {
        var d = abs(a - b) % 360.0
        if (d > 180.0) d = 360.0 - d
        return d < tol
    }
}
