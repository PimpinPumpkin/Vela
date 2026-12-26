package app.vela.ui.map.transit3d

import app.vela.core.model.LatLng

/**
 * A route shape rounded the way a rail line is: a feed's shape often turns at a street corner with
 * one vertex, and rigid cars placed on two points each fold into a V where they straddle it. [smooth]
 * replaces every turn by a circular arc of at most [RADIUS_M] (less where the neighboring segments
 * are short), so the cars of a train follow a curve with a real radius. Pure JVM, unit tested.
 */
internal object Transit3dTrack {
    /** Smallest curve radius of a tram or light rail line; a sharper polyline corner is rounded to this. */
    const val RADIUS_M = 25.0

    /** Turns under this many degrees stay as the feed has them (a dense polyline already is a curve). */
    private const val MIN_TURN_DEG = 1.5

    /** Arc steps are at most this many degrees apart. */
    private const val ARC_STEP_DEG = 6.0

    /** Share of a segment a fillet may take at one end (the neighboring fillet takes the other half). */
    private const val SEG_SHARE = 0.49

    /**
     * The rounded track: [pts] with cumulative meters [cum] and length [total]; [fromD] and [toD] are the
     * matching distance tables (meters along the original track and along the rounded one) for [mapD].
     */
    class Smoothed(
        val pts: List<LatLng>, val cum: DoubleArray, val total: Double,
        val fromD: DoubleArray, val toD: DoubleArray,
    ) {
        /** Meters along the rounded track for [d] meters along the original one (slope 1 past both ends). */
        fun mapD(d: Double): Double {
            val n = fromD.size
            if (n == 0) return d
            if (d <= fromD[0]) return toD[0] + (d - fromD[0])
            if (d >= fromD[n - 1]) return toD[n - 1] + (d - fromD[n - 1])
            var lo = 0; var hi = n - 1
            while (hi - lo > 1) { val mid = (lo + hi) ushr 1; if (fromD[mid] <= d) lo = mid else hi = mid }
            val span = fromD[hi] - fromD[lo]
            return if (span < 1e-9) toD[lo] else toD[lo] + (toD[hi] - toD[lo]) * (d - fromD[lo]) / span
        }
    }

    /** [pts] rounded; [cum] are the cumulative meters of [pts] (index 0 = 0). Null for a track that needs nothing. */
    fun smooth(pts: List<LatLng>, cum: DoubleArray, radiusM: Double = RADIUS_M): Smoothed? {
        val n = pts.size
        if (n < 3 || cum.size != n) return null
        val lat0 = pts[0].lat
        val kx = Transit3dPlace.M_PER_DEG * Math.cos(Math.toRadians(lat0))
        val ky = Transit3dPlace.M_PER_DEG
        val lng0 = pts[0].lng
        val x = DoubleArray(n) { (pts[it].lng - lng0) * kx }
        val y = DoubleArray(n) { (pts[it].lat - lat0) * ky }
        val outX = ArrayList<Double>(n + 16); val outY = ArrayList<Double>(n + 16)
        val from = ArrayList<Double>(); val to = ArrayList<Double>()
        outX.add(x[0]); outY.add(y[0]); from.add(0.0); to.add(0.0)
        var outLen = 0.0
        fun add(px: Double, py: Double) {
            val k = outX.size - 1
            outLen += Math.hypot(px - outX[k], py - outY[k])
            outX.add(px); outY.add(py)
        }
        var changed = false
        var i = 1
        while (i < n - 1) {
            val ax = x[i] - x[i - 1]; val ay = y[i] - y[i - 1]
            val bx = x[i + 1] - x[i]; val by = y[i + 1] - y[i]
            val la = Math.hypot(ax, ay); val lb = Math.hypot(bx, by)
            if (la < 1e-6 || lb < 1e-6) { i++; continue }
            val cross = ax * by - ay * bx
            val dot = ax * bx + ay * by
            val turn = Math.atan2(Math.abs(cross), dot) // 0..pi
            if (Math.toDegrees(turn) < MIN_TURN_DEG || turn > Math.PI - 0.05) { i++; continue }
            val tanH = Math.tan(turn / 2)
            // The tangent length: a full radius, or what the shorter neighbor leaves.
            var t = radiusM * tanH
            val tMax = SEG_SHARE * Math.min(la, lb)
            if (t > tMax) t = tMax
            val r = t / tanH
            val ux = ax / la; val uy = ay / la
            val vx = bx / lb; val vy = by / lb
            val p0x = x[i] - ux * t; val p0y = y[i] - uy * t
            val sign = if (cross > 0) 1.0 else -1.0 // left turn = +1
            // Arc center: r to the inside of the turn from the start of the arc.
            val cx = p0x - uy * r * sign; val cy = p0y + ux * r * sign
            // Fillet start: the original distance cum[i] - t maps to the rounded length so far.
            val sx = p0x; val sy = p0y
            add(sx, sy)
            from.add(cum[i] - t); to.add(outLen)
            val steps = Math.max(1, Math.ceil(Math.toDegrees(turn) / ARC_STEP_DEG).toInt())
            for (k in 1 until steps) {
                val a = turn * k / steps * sign
                val cs = Math.cos(a); val sn = Math.sin(a)
                val rx = sx - cx; val ry = sy - cy
                add(cx + rx * cs - ry * sn, cy + rx * sn + ry * cs)
            }
            add(x[i] + vx * t, y[i] + vy * t)
            from.add(cum[i] + t); to.add(outLen)
            changed = true
            i++
        }
        if (!changed) return null
        add(x[n - 1], y[n - 1])
        from.add(cum[n - 1]); to.add(outLen)
        val m = outX.size
        val outPts = ArrayList<LatLng>(m)
        val outCum = DoubleArray(m)
        for (k in 0 until m) {
            outPts.add(LatLng(lat0 + outY[k] / ky, lng0 + outX[k] / kx))
            if (k > 0) outCum[k] = outCum[k - 1] + Math.hypot(outX[k] - outX[k - 1], outY[k] - outY[k - 1])
        }
        // Distance tables strictly increasing in the original distance (a fillet that starts at the previous one's end is a repeat).
        val f = DoubleArray(from.size) { from[it] }
        val tt = DoubleArray(to.size) { to[it] }
        for (k in 1 until f.size) if (f[k] < f[k - 1]) f[k] = f[k - 1]
        return Smoothed(outPts, outCum, outCum[m - 1], f, tt)
    }
}
