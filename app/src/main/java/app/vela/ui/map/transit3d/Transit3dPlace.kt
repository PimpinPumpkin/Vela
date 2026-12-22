package app.vela.ui.map.transit3d

import app.vela.core.model.LatLng
import app.vela.ui.VehicleKind

/**
 * What a live vehicle is made of and how each of its cars sits on the track (pure JVM, unit
 * tested). A consist is a list of cars front to back; each car rides the route polyline on two
 * points (its axles or bogie centers), so a train bends car by car through a curve and a bus
 * pivots on its axles, the way the real ones do.
 */
internal object Transit3dPlace {
    // The models, in the renderer's order; their files are the names in [NAMES].
    const val M_BUS = 0
    const val M_LRV = 1
    const val M_METRO = 2
    const val M_COACH = 3
    const val M_LOCO = 4
    const val M_TRAM_CAB = 5
    const val M_TRAM_MID = 6
    const val M_FERRY = 7
    /** Models with a texture (a city bus, a whole regional train and a metro car), drawn where the GPU's driver takes them ([Transit3dGpu]). */
    const val M_X_BUS = 8
    const val M_X_RAIL = 9
    const val M_X_METRO = 10
    val NAMES = arrayOf("bus", "lrv", "metro", "coach", "loco", "tram_cab", "tram_mid", "ferry", "x_bus", "x_rail", "x_metro")
    const val MESHES = 11

    /** One car of a vehicle: its model, and whether it runs backwards (the rear cab of a tram). */
    class Car(val mesh: Int, val reversed: Boolean = false)

    private val BUS = arrayOf(Car(M_BUS))
    private val LRV = Array(3) { Car(M_LRV) }
    private val LRV4 = Array(4) { Car(M_LRV) }
    private val METRO = Array(6) { Car(M_METRO) }
    private val RAIL = arrayOf(Car(M_LOCO)) + Array(5) { Car(M_COACH) }
    private val TRAM = arrayOf(Car(M_TRAM_CAB), Car(M_TRAM_MID), Car(M_TRAM_CAB, reversed = true))
    private val FERRY = arrayOf(Car(M_FERRY))
    private val X_BUS = arrayOf(Car(M_X_BUS))
    private val X_RAIL = arrayOf(Car(M_X_RAIL))
    /** Four cars, a cab at each end. */
    private val X_METRO = Array(4) { Car(M_X_METRO, reversed = it == 3) }

    /** The cars of a vehicle of [kind] ([app.vela.ui.VehicleKind]), front to back; [textured] picks the models with a texture where there is one. */
    fun consist(kind: Int, textured: Boolean = false): Array<Car> = when (kind) {
        VehicleKind.LRV -> LRV
        VehicleKind.LRV4 -> LRV4
        VehicleKind.METRO -> if (textured) X_METRO else METRO
        VehicleKind.RAIL -> if (textured) X_RAIL else RAIL
        VehicleKind.TRAM -> TRAM
        VehicleKind.FERRY -> FERRY
        else -> if (textured) X_BUS else BUS
    }

    /** Segments shorter than this do not set a direction (snapped duplicate points). */
    private const val MIN_SEG_M = 0.3

    /** Meters per degree of latitude (MapLibre's sphere). */
    const val M_PER_DEG = Math.PI * 6378137.0 / 180.0

    /**
     * A point [s] meters along [pts] (with cumulative meters [cum] and length [total]) into
     * [out] as lat, lng. Past either end the line goes on straight along its end segment, so the
     * cars of a train that has just left its first stop still have somewhere to be.
     */
    fun sampleInto(pts: List<LatLng>, cum: DoubleArray, total: Double, s: Double, out: DoubleArray) {
        val n = pts.size
        if (n == 0) { out[0] = Double.NaN; out[1] = Double.NaN; return }
        if (n == 1) { out[0] = pts[0].lat; out[1] = pts[0].lng; return }
        var i: Int
        if (s <= 0.0) i = 0
        else if (s >= total) i = n - 2
        else {
            // Binary search the segment holding s.
            var lo = 0; var hi = n - 1
            while (hi - lo > 1) { val mid = (lo + hi) ushr 1; if (cum[mid] <= s) lo = mid else hi = mid }
            i = lo
        }
        // Skip near-zero segments (snapped duplicate points) for the direction.
        var j = i
        while (j < n - 2 && cum[j + 1] - cum[j] < MIN_SEG_M) j++
        while (j > 0 && cum[j + 1] - cum[j] < MIN_SEG_M) j--
        val segLen = cum[j + 1] - cum[j]
        val a = pts[j]; val b = pts[j + 1]
        if (segLen < 1e-6) { out[0] = a.lat; out[1] = a.lng; return }
        val f = (s - cum[j]) / segLen
        out[0] = a.lat + (b.lat - a.lat) * f
        out[1] = a.lng + (b.lng - a.lng) * f
    }

    /**
     * Places one car: its front end is [frontS] meters along the track, its anchors sit [aF] and
     * [aR] model meters from its center (front first, already in travel direction), times [scale].
     * Writes the car center as lat, lng and its heading (degrees clockwise from north) into [out].
     * [buf] is scratch (4 doubles). Returns false when the track gives no point.
     */
    fun placeOnTrack(
        pts: List<LatLng>, cum: DoubleArray, total: Double,
        frontS: Double, halfLen: Double, aF: Double, aR: Double, scale: Double,
        out: DoubleArray, buf: DoubleArray,
    ): Boolean {
        val sA = frontS - (halfLen - aF) * scale
        val sB = frontS - (halfLen - aR) * scale
        sampleInto(pts, cum, total, sA, buf)
        val latA = buf[0]; val lngA = buf[1]
        sampleInto(pts, cum, total, sB, buf)
        val latB = buf[0]; val lngB = buf[1]
        if (latA.isNaN() || latB.isNaN() || lngA.isNaN() || lngB.isNaN()) return false
        val kx = M_PER_DEG * Math.cos(Math.toRadians((latA + latB) / 2))
        val dx = (lngA - lngB) * kx
        val dy = (latA - latB) * M_PER_DEG
        val len = Math.hypot(dx, dy)
        val ux: Double; val uy: Double
        if (len < 1e-6) {
            // Both anchors on one point (a zero-length track): fall back to the track's own direction.
            sampleInto(pts, cum, total, sA + 1.0, buf)
            val ex = (buf[1] - lngA) * kx; val ey = (buf[0] - latA) * M_PER_DEG
            val el = Math.hypot(ex, ey)
            if (el < 1e-9) { ux = 0.0; uy = 1.0 } else { ux = ex / el; uy = ey / el }
        } else { ux = dx / len; uy = dy / len }
        // Center = midpoint of the anchors, moved back by the anchors' own offset from the center. On a curve the chord
        // between the anchors cuts inside the track; the body sits halfway between that chord and the track, so the
        // anchors and the middle each miss the line by half the sag (a 24 m car on a 60 m curve: 0.3 m, not 0.6 m).
        sampleInto(pts, cum, total, (sA + sB) / 2, buf)
        val midLat = if (buf[0].isNaN()) (latA + latB) / 2 else (buf[0] + (latA + latB) / 2) / 2
        val midLng = if (buf[1].isNaN()) (lngA + lngB) / 2 else (buf[1] + (lngA + lngB) / 2) / 2
        val off = (aF + aR) / 2 * scale
        val cx = midLng * kx - ux * off
        val cy = midLat * M_PER_DEG - uy * off
        out[0] = cy / M_PER_DEG
        out[1] = cx / kx
        var hd = Math.toDegrees(Math.atan2(ux, uy))
        if (hd < 0) hd += 360.0
        out[2] = hd
        return true
    }

    /** Share of the vehicle's length the focus ring spans on each side of its center (a ring 1.2 times the length across). */
    const val HALO_HALF_SHARE = 0.6

    /**
     * The focus ring around a vehicle [lengthM] long and [widthM] wide (meters as drawn): the ring's radius along
     * it into [out][0] and across it into [out][1]. Along is the length plus a fifth, never over 1.3 times the
     * length across; across is the body's half width and a margin, at least [minHalfM] (a ring that still shows
     * at far zoom), and never more than along.
     */
    fun haloRadii(lengthM: Double, widthM: Double, minHalfM: Double, out: DoubleArray) {
        val rx = lengthM * HALO_HALF_SHARE
        out[0] = rx
        out[1] = Math.min(Math.max(widthM / 2 + 0.9, minHalfM), rx)
    }

    /** Total length of a consist, meters at scale 1: every car plus the gaps between them. */
    fun consistLength(cars: Array<Car>, lengths: FloatArray, gaps: FloatArray): Double {
        var t = 0.0
        for (k in cars.indices) {
            t += lengths[cars[k].mesh]
            if (k < cars.size - 1) t += gaps[cars[k].mesh]
        }
        return t
    }

    /**
     * Uniform factor (1..[maxScale]) that keeps a consist at least [minLenPx] long on screen at
     * [metersPerPx]: a bus never shrinks below a readable size when zoomed out.
     */
    fun legibility(totalM: Double, metersPerPx: Double, minLenPx: Double, maxScale: Double): Double {
        if (!(totalM > 0.0) || !(metersPerPx > 0.0) || !(minLenPx > 0.0)) return 1.0
        return (minLenPx * metersPerPx / totalM).coerceIn(1.0, Math.max(1.0, maxScale))
    }

    /** Eases an angle (degrees) toward [target] with time constant [tauMs] over [dtMs]: the short way round. */
    fun easeAngle(cur: Double, target: Double, dtMs: Double, tauMs: Double): Double {
        if (cur.isNaN()) return target
        var d = (target - cur) % 360.0
        if (d > 180.0) d -= 360.0
        if (d < -180.0) d += 360.0
        val k = 1.0 - Math.exp(-Math.max(dtMs, 0.0) / tauMs)
        var r = cur + d * k
        if (r < 0) r += 360.0
        if (r >= 360.0) r -= 360.0
        return r
    }
}
