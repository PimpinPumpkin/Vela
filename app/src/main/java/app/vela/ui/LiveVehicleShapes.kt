package app.vela.ui

import app.vela.core.model.LatLng

/**
 * The geometry of live vehicles drawn at real scale (pure JVM, unit tested): what a bus or a train
 * is made of, which zoom draws which form, and the footprint polygons of a vehicle laid along its
 * route shape so a train bends through a curve instead of staying a straight box.
 *
 * Zoom bands (map zoom): below [SPRITE_MIN_ZOOM] a dot, up to [SHAPE_MIN_ZOOM] a flat top-down
 * sprite rotated to the heading, from there a footprint polygon (at most [MAX_SHAPES], nearest the
 * map center first; the rest stay sprites).
 */
internal object VehicleShapes {
    const val SPRITE_MIN_ZOOM = 12.5
    const val SHAPE_MIN_ZOOM = 15.5
    const val MAX_SHAPES = 60
    const val TILT_ON_DEG = 20.0
    const val TILT_OFF_DEG = 12.0
    const val VIEW_MARGIN = 0.10
    /** A footprint is at least this long on screen below street zoom, so a bus never shrinks to a speck. */
    const val MIN_LEN_PX = 20.0
    const val MAX_LEGIBILITY = 4.0
    const val BUS_H_M = 3.2
    const val TRAIN_H_M = 4.0
    const val ROOF_CAP_M = 0.3
    const val ARTICULATED_LEN_M = 18.0

    enum class Kind { BUS, TRAM, TRAIN }

    /** [cars] bodies of [carLenM] by [widthM], [gapM] apart, [heightM] tall when extruded. */
    data class Dims(val cars: Int, val carLenM: Double, val widthM: Double, val gapM: Double, val heightM: Double) {
        val totalM get() = cars * carLenM + (cars - 1) * gapM
    }

    private val BUS_DIMS = Dims(1, 12.0, 2.6, 0.0, BUS_H_M)
    private val TRAM_DIMS = Dims(1, 30.0, 2.65, 0.0, TRAIN_H_M)
    private val TRAIN_DIMS = Dims(3, 25.0, 2.9, 0.6, TRAIN_H_M)

    /** The shared (never mutated) dimensions of a kind: a frame must not allocate one per vehicle. */
    fun dimsFor(kind: Kind, articulated: Boolean = false): Dims = when (kind) {
        Kind.BUS -> if (articulated) Dims(1, ARTICULATED_LEN_M, 2.6, 0.0, BUS_H_M) else BUS_DIMS
        Kind.TRAM -> TRAM_DIMS
        Kind.TRAIN -> TRAIN_DIMS
    }

    /** Transitous mode names carry TRAM; every other rail mode is a train; the rest are buses. */
    fun kindOf(rail: Boolean, mode: String?): Kind = when {
        mode == "TRAM" -> Kind.TRAM
        rail -> Kind.TRAIN
        else -> Kind.BUS
    }

    /** 0 = dot, 1 = flat sprite, 2 = footprint. The dot style is always 0. */
    fun repFor(zoom: Double, vehicleStyle: Boolean): Int = when {
        !vehicleStyle || zoom < SPRITE_MIN_ZOOM -> 0
        zoom < SHAPE_MIN_ZOOM -> 1
        else -> 2
    }

    /** The 3D gate with hysteresis: on at 20 degrees of tilt, off under 12. */
    fun tiltGate(wasOn: Boolean, tiltDeg: Double): Boolean = if (wasOn) tiltDeg >= TILT_OFF_DEG else tiltDeg >= TILT_ON_DEG

    /** Meters per screen pixel (512 px tiles) at [zoom] and [latDeg]. */
    fun metersPerPixel(zoom: Double, latDeg: Double): Double =
        78271.517 * Math.cos(Math.toRadians(latDeg)) / Math.pow(2.0, zoom)

    /** Factor (1 to [MAX_LEGIBILITY]) that stretches a footprint so its total length shows at least [MIN_LEN_PX]. */
    fun legibilityScale(totalM: Double, mpp: Double): Double {
        if (totalM <= 0.0 || mpp <= 0.0) return 1.0
        return (MIN_LEN_PX * mpp / totalM).coerceIn(1.0, MAX_LEGIBILITY)
    }

    /** Marks the [cap] entries of [d2] (squared distance to the center) that are nearest; [forced] is always marked. */
    fun nearest(d2: DoubleArray, count: Int, cap: Int, forced: Int = -1): BooleanArray {
        val out = BooleanArray(count)
        if (count <= cap) { java.util.Arrays.fill(out, true); return out }
        val order = (0 until count).sortedBy { d2[it] }
        for (i in 0 until cap) out[order[i]] = true
        if (forced in 0 until count && !out[forced]) {
            out[forced] = true
            // Keep the cap exact: the farthest marked one gives its place up.
            val drop = order.take(cap).lastOrNull { it != forced }
            if (drop != null) out[drop] = false
        }
        return out
    }

    /**
     * [nearest] without the garbage: marks into [out] (at least [count] long, reset here) using
     * [scratch] (at least [count] long) for a primitive sort. Same result, ties broken by index.
     */
    fun nearestInto(d2: DoubleArray, count: Int, cap: Int, forced: Int, scratch: DoubleArray, out: BooleanArray) {
        java.util.Arrays.fill(out, 0, count, false)
        if (count <= cap) { java.util.Arrays.fill(out, 0, count, true); return }
        System.arraycopy(d2, 0, scratch, 0, count)
        java.util.Arrays.sort(scratch, 0, count)
        val limit = scratch[cap - 1]
        var marked = 0
        for (i in 0 until count) if (d2[i] < limit) { out[i] = true; marked++ }
        for (i in 0 until count) { if (marked >= cap) break; if (!out[i] && d2[i] == limit) { out[i] = true; marked++ } }
        if (forced in 0 until count && !out[forced]) {
            out[forced] = true
            // Keep the cap exact: the farthest marked one gives its place up.
            var drop = -1
            for (i in 0 until count) if (out[i] && i != forced && (drop < 0 || d2[i] >= d2[drop])) drop = i
            if (drop >= 0) out[drop] = false
        }
    }

    /** Bearing in degrees clockwise from north of an east/north direction. */
    fun bearingDeg(east: Double, north: Double): Double {
        val b = Math.toDegrees(Math.atan2(east, north))
        return if (b < 0) b + 360.0 else b
    }

    /** A growable list of lng/lat pairs, reused between frames. */
    class Buf {
        var a = DoubleArray(96)
        var n = 0
        fun clear() { n = 0 }
        fun add(lng: Double, lat: Double) {
            if (n + 2 > a.size) a = a.copyOf(a.size * 2)
            a[n++] = lng; a[n++] = lat
        }
        val points get() = n / 2
    }

    /** A growable list of distances, reused between frames. */
    class Dists {
        var a = DoubleArray(32)
        var n = 0
        fun clear() { n = 0 }
        fun add(d: Double) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = d }
    }

    private const val DEG_M = 6_371_000.0 * Math.PI / 180.0

    /** First index whose cumulative distance is above [d] (0 when the whole line is, size when none is). */
    internal fun firstAbove(cum: DoubleArray, n: Int, d: Double): Int {
        var lo = 0; var hi = n
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (cum[mid] <= d) lo = mid + 1 else hi = mid }
        return lo
    }

    /**
     * The point [distM] along the line and its unit direction (east, north), written to [out]
     * as lat, lng, east, north. Before the start or past the end the line is continued straight
     * along its first or last segment, so cars behind a head that has not left the first meters
     * stand in line instead of stacking on the start.
     */
    fun sample(pts: List<LatLng>, cum: DoubleArray, total: Double, distM: Double, out: DoubleArray) {
        val n = pts.size
        if (n == 0) { out[0] = 0.0; out[1] = 0.0; out[2] = 0.0; out[3] = 1.0; return }
        if (n == 1 || total <= 0.0) { out[0] = pts[0].lat; out[1] = pts[0].lng; out[2] = 0.0; out[3] = 1.0; return }
        val i = firstAbove(cum, n, distM).coerceIn(1, n - 1)
        val a = pts[i - 1]; val b = pts[i]
        val cosLat = Math.cos(Math.toRadians(a.lat))
        val dx = (b.lng - a.lng) * cosLat * DEG_M
        val dy = (b.lat - a.lat) * DEG_M
        val len = Math.sqrt(dx * dx + dy * dy)
        val tx = if (len > 0.0) dx / len else 0.0
        val ty = if (len > 0.0) dy / len else 1.0
        val c0 = cum[i - 1]; val c1 = cum[i]
        val t = if (c1 > c0) (distM - c0) / (c1 - c0) else 0.0 // not clamped: the ends extend the line
        out[0] = a.lat + (b.lat - a.lat) * t
        out[1] = a.lng + (b.lng - a.lng) * t
        out[2] = tx; out[3] = ty
    }

    /**
     * The closed outline of a body from [rearM] to [frontM] along the line, [halfW] meters each
     * side, written to [out] as lng/lat (the first point repeated at the end). It follows every
     * shape vertex between the ends, so a body on a curve bends with it. [ds] and [scratch] (4
     * slots) are caller-owned and reused.
     */
    fun bodyRing(
        pts: List<LatLng>, cum: DoubleArray, total: Double,
        rearM: Double, frontM: Double, halfW: Double,
        out: Buf, ds: Dists, scratch: DoubleArray,
    ) {
        out.clear()
        if (frontM <= rearM || pts.size < 2) return
        ds.clear()
        ds.add(rearM)
        var i = firstAbove(cum, pts.size, rearM)
        while (i < pts.size && cum[i] < frontM) { ds.add(cum[i]); i++ }
        ds.add(frontM)
        for (k in 0 until ds.n) addSide(pts, cum, total, ds.a[k], halfW, out, scratch)
        for (k in ds.n - 1 downTo 0) addSide(pts, cum, total, ds.a[k], -halfW, out, scratch)
        out.add(out.a[0], out.a[1])
    }

    private fun addSide(pts: List<LatLng>, cum: DoubleArray, total: Double, d: Double, off: Double, out: Buf, s: DoubleArray) {
        sample(pts, cum, total, d, s)
        val nx = -s[3]; val ny = s[2] // left normal
        val cosLat = Math.cos(Math.toRadians(s[0]))
        out.add(s[1] + nx * off / (DEG_M * cosLat), s[0] + ny * off / DEG_M)
    }

    /** The center line of a vehicle with no route shape: [totalM] long, ending [aheadM] in front of (lat, lng), along [headingDeg]. */
    fun straightLine(lat: Double, lng: Double, headingDeg: Double, totalM: Double, aheadM: Double): Triple<List<LatLng>, DoubleArray, Double> {
        val h = Math.toRadians(headingDeg)
        val ex = Math.sin(h); val ey = Math.cos(h)
        val cosLat = Math.cos(Math.toRadians(lat))
        fun at(m: Double) = LatLng(lat + ey * m / DEG_M, lng + ex * m / (DEG_M * cosLat))
        val pts = listOf(at(aheadM - totalM), at(aheadM))
        return Triple(pts, doubleArrayOf(0.0, totalM), totalM)
    }

    /**
     * The outline [bodyRing] gives for a straight center line, with no line built: a rectangle from
     * [rearM] to [frontM] along [headingDeg] measured from (lat, lng), [halfW] each side.
     */
    fun straightRing(lat: Double, lng: Double, headingDeg: Double, rearM: Double, frontM: Double, halfW: Double, out: Buf) {
        out.clear()
        if (frontM <= rearM) return
        val h = Math.toRadians(headingDeg)
        val tx = Math.sin(h); val ty = Math.cos(h)
        val cosLat = Math.cos(Math.toRadians(lat))
        fun add(along: Double, off: Double) {
            // left normal (-ty, tx), the same side bodyRing writes first
            out.add(lng + (tx * along - ty * off) / (DEG_M * cosLat), lat + (ty * along + tx * off) / DEG_M)
        }
        add(rearM, halfW); add(frontM, halfW); add(frontM, -halfW); add(rearM, -halfW)
        out.add(out.a[0], out.a[1])
    }

    /** The body slices of a vehicle centered at [headM] - half its length along the line: (rear, front) of car [k], scaled by [scale]. */
    fun carSpan(d: Dims, scale: Double, centerM: Double, k: Int, out: DoubleArray) {
        val len = d.carLenM * scale
        val gap = d.gapM * scale
        val total = d.cars * len + (d.cars - 1) * gap
        val front0 = centerM + total / 2.0
        val front = front0 - k * (len + gap)
        out[0] = front - len
        out[1] = front
    }

    /** `#rrggbb` mixed toward white by [f] (0 = same, 1 = white); a roof a little lighter than its body. */
    fun lighten(color: String, f: Double): String {
        val rgb = parse(color) ?: return color
        val r = ((rgb shr 16 and 255) + (255 - (rgb shr 16 and 255)) * f).toInt().coerceIn(0, 255)
        val g = ((rgb shr 8 and 255) + (255 - (rgb shr 8 and 255)) * f).toInt().coerceIn(0, 255)
        val b = ((rgb and 255) + (255 - (rgb and 255)) * f).toInt().coerceIn(0, 255)
        return String.format(java.util.Locale.US, "#%02x%02x%02x", r, g, b)
    }

    /** 0xRRGGBB of `#rrggbb`, or null. */
    fun parse(color: String): Int? {
        if (color.length != 7 || color[0] != '#') return null
        return color.substring(1).toIntOrNull(16)
    }

    /** Perceived brightness of `#rrggbb`, 0 to 255 (255 for an unreadable color). */
    fun luma(color: String): Double {
        val rgb = parse(color) ?: return 255.0
        return 0.2126 * (rgb shr 16 and 255) + 0.7152 * (rgb shr 8 and 255) + 0.0722 * (rgb and 255)
    }

    /** The text color on a line badge of [color]: the route's own [declared] one when it reads on it (brightness apart by 90), else black or white. */
    fun textOn(color: String, declared: String?): String {
        if (declared != null && Math.abs(luma(declared) - luma(color)) >= 90.0) return declared
        return onColor(color)
    }

    /** `#000000` or `#ffffff`, whichever reads on [color] (the text on a line badge). */
    fun onColor(color: String): String {
        val rgb = parse(color) ?: return "#ffffff"
        val l = 0.2126 * (rgb shr 16 and 255) + 0.7152 * (rgb shr 8 and 255) + 0.0722 * (rgb and 255)
        return if (l > 150) "#000000" else "#ffffff"
    }
}
