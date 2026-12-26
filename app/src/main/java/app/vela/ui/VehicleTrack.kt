package app.vela.ui

import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LatLng
import app.vela.ui.LiveVehicles.ShapeProjection

/** The arithmetic of a vehicle on its line: meters along a shape, the place at a distance, the speed between two fixes. Pure, unit tested. */
internal object VehicleTrack {
    internal const val SHAPE_SNAP_M = 60.0     // a fix this far off its shape cannot predict, it glides
    internal const val SHAPE_SIMPLIFY_M = 8.0  // shape points closer than this to the kept point are dropped
    internal const val MAX_SPEED_MPS = 30.0    // shape speed clamps here
    internal const val PREDICT_CAP_S = 90.0    // now - t1 caps here when drawing ahead
    internal const val CORRECTION_DECAY_S = 2.0 // new-fix jump melts away over this long

    /** Decodes the wire polyline (precision 5) into track points. */
    internal fun decodeTrack(polyline: String): List<LatLng> {
        if (polyline.isBlank()) return emptyList()
        return runCatching { PolylineCodec.decode(polyline, 5) }.getOrDefault(emptyList())
    }

    /** Cumulative track meters at each point, plus the total. */
    internal fun trackLengths(pts: List<LatLng>): Pair<List<Double>, Double> {
        val cum = ArrayList<Double>(pts.size)
        var total = 0.0
        cum += 0.0
        for (i in 1 until pts.size) {
            total += haversine(pts[i - 1].lat, pts[i - 1].lng, pts[i].lat, pts[i].lng)
            cum += total
        }
        return cum to total
    }

    /** Ease in and out of stops: smoothstep pulls away, cruises, then slows into the next stop. */
    internal fun smoothstep(f: Double): Double = f * f * (3.0 - 2.0 * f)

    /** Drops shape points closer than 8 m to the previous kept point; keeps first and last. */
    internal fun simplifyShape(pts: List<LatLng>): List<LatLng> {
        if (pts.size <= 2) return pts
        val out = ArrayList<LatLng>(pts.size)
        out += pts.first()
        for (i in 1 until pts.size - 1) {
            val kept = out.last()
            if (haversine(kept.lat, kept.lng, pts[i].lat, pts[i].lng) >= SHAPE_SIMPLIFY_M) out += pts[i]
        }
        out += pts.last()
        return out
    }

    /** Nearest point on the shape: meters along it, and meters off it. With [expectedM] (where the
     *  vehicle is predicted to be along the line) segments rank by off-line meters plus 5% of their
     *  distance from it, so a loop or out-and-back route picks the pass the vehicle is on. */
    internal fun projectOntoShape(
        lat: Double, lng: Double,
        pts: List<LatLng>, cumM: DoubleArray,
        expectedM: Double? = null,
    ): ShapeProjection {
        if (pts.isEmpty() || cumM.isEmpty()) return ShapeProjection(0.0, Double.MAX_VALUE)
        if (pts.size == 1) return ShapeProjection(0.0, haversine(lat, lng, pts[0].lat, pts[0].lng))
        val cosLat = Math.cos(Math.toRadians(lat))
        val degM = 6_371_000.0 * Math.PI / 180.0
        var bestDist = 0.0
        var bestOff = Double.MAX_VALUE
        var bestRank = Double.MAX_VALUE
        for (i in 1 until pts.size) {
            val a = pts[i - 1]
            val b = pts[i]
            val bx = (b.lng - a.lng) * cosLat * degM
            val by = (b.lat - a.lat) * degM
            val px = (lng - a.lng) * cosLat * degM
            val py = (lat - a.lat) * degM
            val len2 = bx * bx + by * by
            val t = if (len2 > 0) ((px * bx + py * by) / len2).coerceIn(0.0, 1.0) else 0.0
            val qx = bx * t
            val qy = by * t
            val dx = px - qx
            val dy = py - qy
            val off = Math.sqrt(dx * dx + dy * dy)
            val c0 = cumM.getOrNull(i - 1) ?: 0.0
            val c1 = cumM.getOrNull(i) ?: c0
            val along = c0 + (c1 - c0) * t
            val rank = if (expectedM != null) off + Math.abs(along - expectedM) * 0.05 else off
            if (rank < bestRank) {
                bestRank = rank
                bestOff = off
                bestDist = along
            }
        }
        return ShapeProjection(bestDist, bestOff)
    }

    /** Speed along the shape between two fixes; 0 when unreadable, negative, or too far off line. */
    internal fun predictSpeed(d0: Double, t0: Long, d1: Double, t1: Long, off0: Double, off1: Double): Double {
        if (t0 <= 0L || t1 <= 0L || t1 <= t0) return 0.0
        if (off0 > SHAPE_SNAP_M || off1 > SHAPE_SNAP_M) return 0.0
        if (!d0.isFinite() || !d1.isFinite()) return 0.0
        val raw = (d1 - d0) / (t1 - t0).toDouble()
        if (!raw.isFinite() || raw < 0.0) return 0.0
        return raw.coerceIn(0.0, MAX_SPEED_MPS)
    }

    /** Meters along the shape at wall time now: d1 pushed ahead, capped at 90 s and the shape end. */
    internal fun predictedDistance(d1: Double, speedMps: Double, dtS: Double, totalM: Double): Double {
        val capped = dtS.coerceIn(0.0, PREDICT_CAP_S)
        return (d1 + speedMps * capped).coerceIn(0.0, totalM)
    }

    /** Point on the shape at distance distM along it, clamped to its ends. */
    internal fun pointAtDistance(
        pts: List<LatLng>, cumM: DoubleArray, totalM: Double, distM: Double,
    ): Pair<Double, Double> {
        val o = DoubleArray(2)
        pointAtDistanceInto(pts, cumM, totalM, distM, o)
        return o[0] to o[1]
    }

    /** [pointAtDistance] written to [out] as lat, lng. */
    internal fun pointAtDistanceInto(
        pts: List<LatLng>, cumM: DoubleArray, totalM: Double, distM: Double, out: DoubleArray,
    ) {
        if (pts.isEmpty()) { out[0] = 0.0; out[1] = 0.0; return }
        if (pts.size == 1 || totalM <= 0.0) { out[0] = pts.first().lat; out[1] = pts.first().lng; return }
        val target = distM.coerceIn(0.0, totalM)
        // Binary search for the first segment end at or past the target.
        var lo = 1
        var hi = cumM.size - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (cumM[mid] < target) lo = mid + 1 else hi = mid
        }
        val i = lo
        val c0 = cumM[i - 1]
        val c1 = cumM[i]
        val t = if (c1 > c0) ((target - c0) / (c1 - c0)).coerceIn(0.0, 1.0) else 0.0
        val a = pts[i - 1]
        val b = pts[i]
        out[0] = a.lat + (b.lat - a.lat) * t
        out[1] = a.lng + (b.lng - a.lng) * t
    }

    /**
     * Every pass of the shape within [maxOffM] of the point, as (meters along, meters off) at its nearest point,
     * nearest pass first: segments within reach whose along values lie within 150 m of each other are one pass.
     */
    internal fun shapePasses(
        lat: Double, lng: Double, pts: List<LatLng>, cumM: DoubleArray, maxOffM: Double,
    ): List<ShapeProjection> {
        if (pts.size < 2 || cumM.size < pts.size) return emptyList()
        val cosLat = Math.cos(Math.toRadians(lat))
        val degM = 6_371_000.0 * Math.PI / 180.0
        val hits = ArrayList<ShapeProjection>()
        for (i in 1 until pts.size) {
            val a = pts[i - 1]; val b = pts[i]
            val bx = (b.lng - a.lng) * cosLat * degM; val by = (b.lat - a.lat) * degM
            val px = (lng - a.lng) * cosLat * degM; val py = (lat - a.lat) * degM
            val len2 = bx * bx + by * by
            val t = if (len2 > 0) ((px * bx + py * by) / len2).coerceIn(0.0, 1.0) else 0.0
            val off = Math.hypot(px - bx * t, py - by * t)
            if (off <= maxOffM) hits += ShapeProjection(cumM[i - 1] + (cumM[i] - cumM[i - 1]) * t, off)
        }
        hits.sortBy { it.distM }
        val out = ArrayList<ShapeProjection>()
        var groupLast = Double.NaN
        for (h in hits) {
            if (!groupLast.isNaN() && h.distM - groupLast < 150.0) {
                if (h.offM < out[out.size - 1].offM) out[out.size - 1] = h
            } else out += h
            groupLast = h.distM
        }
        out.sortBy { it.offM }
        return out
    }

    internal fun haversine(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1); val dLng = Math.toRadians(lng2 - lng1)
        val a = Math.sin(dLat / 2).let { it * it } + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLng / 2).let { it * it }
        return 2 * r * Math.asin(Math.sqrt(a))
    }
}
