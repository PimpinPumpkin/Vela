package app.vela.core.indoor

import app.vela.core.model.LatLng
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sqrt

/** Small-area planar geometry for venue-sized polygons (a local equirectangular projection; exact enough at building scale). */
internal object IndoorGeo {
    private const val M_PER_DEG = 111_320.0

    private fun mPerLng(lat: Double) = M_PER_DEG * cos(Math.toRadians(lat))

    /** Ray-casting point-in-polygon on the raw degrees (no projection needed for a containment test). */
    fun contains(ring: List<LatLng>, p: LatLng): Boolean {
        var inside = false
        var j = ring.size - 1
        for (i in ring.indices) {
            val a = ring[i]; val b = ring[j]
            if ((a.lat > p.lat) != (b.lat > p.lat) &&
                p.lng < (b.lng - a.lng) * (p.lat - a.lat) / (b.lat - a.lat) + a.lng
            ) inside = !inside
            j = i
        }
        return inside
    }

    /** Shoelace area in square meters. */
    fun areaM2(ring: List<LatLng>): Double {
        if (ring.size < 3) return 0.0
        val o = ring[0]; val k = mPerLng(o.lat)
        var s = 0.0
        for (i in ring.indices) {
            val a = ring[i]; val b = ring[(i + 1) % ring.size]
            s += ((a.lng - o.lng) * k) * ((b.lat - o.lat) * M_PER_DEG) -
                ((b.lng - o.lng) * k) * ((a.lat - o.lat) * M_PER_DEG)
        }
        return abs(s) / 2.0
    }

    /** Area-weighted centroid; the vertex mean when the ring is degenerate. */
    fun centroid(ring: List<LatLng>): LatLng {
        if (ring.isEmpty()) return LatLng(0.0, 0.0)
        val o = ring[0]; val k = mPerLng(o.lat)
        var a2 = 0.0; var cx = 0.0; var cy = 0.0
        for (i in ring.indices) {
            val p = ring[i]; val q = ring[(i + 1) % ring.size]
            val px = (p.lng - o.lng) * k; val py = (p.lat - o.lat) * M_PER_DEG
            val qx = (q.lng - o.lng) * k; val qy = (q.lat - o.lat) * M_PER_DEG
            val cr = px * qy - qx * py
            a2 += cr; cx += (px + qx) * cr; cy += (py + qy) * cr
        }
        if (abs(a2) < 1e-6) return LatLng(ring.map { it.lat }.average(), ring.map { it.lng }.average())
        return LatLng(o.lat + cy / (3 * a2) / M_PER_DEG, o.lng + cx / (3 * a2) / k)
    }

    /** The vertex nearest the middle of a polyline's length (an icon anchor for a line). */
    fun midpoint(path: List<LatLng>): LatLng {
        if (path.isEmpty()) return LatLng(0.0, 0.0)
        if (path.size == 2) return LatLng((path[0].lat + path[1].lat) / 2, (path[0].lng + path[1].lng) / 2)
        val k = mPerLng(path[0].lat)
        val cum = DoubleArray(path.size)
        for (i in 1 until path.size) {
            val dx = (path[i].lng - path[i - 1].lng) * k; val dy = (path[i].lat - path[i - 1].lat) * M_PER_DEG
            cum[i] = cum[i - 1] + sqrt(dx * dx + dy * dy)
        }
        val half = cum.last() / 2
        return path[cum.indices.minByOrNull { abs(cum[it] - half) } ?: 0]
    }

    /** Distance (m) from [p] to the nearest edge of [ring], and that edge's index (edge i runs ring[i] -> ring[i+1]). */
    fun nearestEdge(ring: List<LatLng>, p: LatLng): Pair<Double, Int> {
        val k = mPerLng(p.lat)
        var best = Double.MAX_VALUE; var bi = 0
        for (i in ring.indices) {
            val a = ring[i]; val b = ring[(i + 1) % ring.size]
            val ax = (a.lng - p.lng) * k; val ay = (a.lat - p.lat) * M_PER_DEG
            val bx = (b.lng - p.lng) * k; val by = (b.lat - p.lat) * M_PER_DEG
            val ex = bx - ax; val ey = by - ay
            val len2 = ex * ex + ey * ey
            val t = if (len2 <= 0.0) 0.0 else ((-ax * ex - ay * ey) / len2).coerceIn(0.0, 1.0)
            val dx = ax + t * ex; val dy = ay + t * ey
            val d = sqrt(dx * dx + dy * dy)
            if (d < best) { best = d; bi = i }
        }
        return best to bi
    }

    /** Compass bearing (0 = north, clockwise) of the outward normal of [ring] at the edge nearest [p]. */
    fun outwardBearing(ring: List<LatLng>, p: LatLng): Double {
        val (_, i) = nearestEdge(ring, p)
        val a = ring[i]; val b = ring[(i + 1) % ring.size]
        val k = mPerLng(p.lat)
        val ex = (b.lng - a.lng) * k; val ey = (b.lat - a.lat) * M_PER_DEG
        val len = sqrt(ex * ex + ey * ey)
        if (len <= 0.0) return 0.0
        var nx = ey / len; var ny = -ex / len // right-hand normal of the edge
        val probe = LatLng(p.lat + ny * 2.0 / M_PER_DEG, p.lng + nx * 2.0 / k)
        if (contains(ring, probe)) { nx = -nx; ny = -ny }
        return (Math.toDegrees(atan2(nx, ny)) + 360.0) % 360.0
    }

    fun distanceM(a: LatLng, b: LatLng): Double {
        val dx = (b.lng - a.lng) * mPerLng((a.lat + b.lat) / 2); val dy = (b.lat - a.lat) * M_PER_DEG
        return sqrt(dx * dx + dy * dy)
    }
}
