package app.vela.core.nav

import app.vela.core.gtiles.GTile
import app.vela.core.gtiles.GTileDecoder
import app.vela.core.gtiles.GTileKey
import app.vela.core.model.LatLng
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.tan

/**
 * What Google's own street picture shows just before one turn: its tiles of zoom [ZOOM] carry the street surface, the bike, parking and buffer
 * strips on it, and a painted arrow in every lane that only turns left or only turns right (never one for straight on or a shared lane). At
 * F St onto E 8th St in Davis, where OpenStreetMap has no lane tag, that is a left arrow and room for one more lane.
 * Meters around the turn: x to the curb side, y ahead.
 */
class LanePaint private constructor(
    private val road: List<List<DoubleArray>>, private val strips: List<List<DoubleArray>>, arrows: List<DoubleArray>, private val mirrored: Boolean,
) {
    private class Arrow(val x: Double, val y: Double, val kind: String)
    private val arrows = arrows.mapNotNull(::arrow)

    /**
     * The lanes from the middle of the road to the curb: "left" or "right" where an arrow is painted, null where none is. Null when there is no arrow,
     * or when nothing says how many lanes there are. [curb]: the side of the curb. [tagged]: OpenStreetMap's count, which wins when it is
     * larger: a bus lane interrupts the surface.
     */
    fun lanes(curb: String, oneway: Boolean, tagged: Int?): List<String?>? {
        val near = arrows.filter { it.y in -BACK_M..-4.0 && abs(it.x) <= 12.0 }.sortedByDescending { it.y }
        val row = ArrayList<Arrow>()
        for (a in near) if (near[0].y - a.y <= 14.0 && row.all { abs(it.x - a.x) > 2.0 }) row += a
        if (row.isEmpty()) return null
        row.sortBy { it.x }
        val out = ArrayList<String?>()
        if (oneway) repeat(room(row.first(), -1)) { out.add(null) }
        row.forEachIndexed { i, a ->
            if (i > 0) repeat(((a.x - row[i - 1].x) / LANE_M + 0.5).toInt() - 1) { out.add(null) }
            out.add(a.kind)
        }
        if (row.last().kind != curb) repeat(room(row.last(), 1)) { out.add(null) }
        val middle = out.indexOfLast { it != null && it != curb } // the turn lanes away from the curb lie along the middle
        if (middle < 0 && !oneway && tagged == null) return null
        while (tagged != null && out.size < tagged) out.add(middle + 1, null)
        return out.takeIf { it.size in 2..8 }
    }

    /** How many more lanes lie beside the arrow's own on the curb side ([way] 1) or toward the middle (-1): the narrower of two cuts 4 m apart. */
    private fun room(a: Arrow, way: Int): Int {
        fun free(y: Double): Double {
            var m = 0.0
            while (m < 20.0 && drivable(a.x + way * (m + STEP_M), y)) m += STEP_M
            return m
        }
        return ((minOf(free(a.y), free(a.y - 4.0)) - LANE_M / 2) / LANE_M + 0.45).toInt().coerceAtLeast(0)
    }

    private fun drivable(x: Double, y: Double) = road.any { holds(it, x, y) } && strips.none { holds(it, x, y) }

    private fun holds(rings: List<DoubleArray>, x: Double, y: Double): Boolean {
        var c = false
        for (r in rings) {
            var j = r.size - 2
            for (i in r.indices step 2) {
                if ((r[i + 1] > y) != (r[j + 1] > y) && x < (r[j] - r[i]) * (y - r[i + 1]) / (r[j + 1] - r[i + 1]) + r[i]) c = !c
                j = i
            }
        }
        return c
    }

    /** The arrow of a painted outline, null when it points another way than the driver's or is no hook: its corner is where the two longest edges meet, the head the end with more points about it. */
    private fun arrow(r: DoubleArray): Arrow? {
        val n = r.size / 2
        if (n !in 7..12) return null
        fun d(a: Int, b: Int) = hypot(r[2 * a] - r[2 * b], r[2 * a + 1] - r[2 * b + 1])
        val c = (0 until n).maxByOrNull { val p = d((it + n - 1) % n, it); val q = d(it, (it + 1) % n); 10 * minOf(p, q) + p + q } ?: return null
        val a = (c + n - 1) % n; val b = (c + 1) % n
        if (minOf(d(a, c), d(b, c)) < 0.6) return null
        fun about(e: Int) = (0 until n).count { it != e && d(it, e) < 0.62 * d(e, c) }
        val na = about(a); val nb = about(b)
        if (na == nb) return null
        val tail = if (na < nb) a else b; val head = a + b - tail
        val sx = r[2 * c] - r[2 * tail]; val sy = r[2 * c + 1] - r[2 * tail + 1]
        val hx = r[2 * head] - r[2 * c]; val hy = r[2 * head + 1] - r[2 * c + 1]
        if (sy < 0.866 * hypot(sx, sy) || abs(sx * hx + sy * hy) > 0.6 * hypot(sx, sy) * hypot(hx, hy)) return null
        val xs = (0 until n).map { r[2 * it] }; val ys = (0 until n).map { r[2 * it + 1] }
        // x runs to the curb: with the curb on the left the picture is a mirror image.
        return Arrow((xs.min() + xs.max()) / 2, (ys.min() + ys.max()) / 2, if ((hx > 0) != mirrored) "right" else "left")
    }

    companion object {
        const val ZOOM = 17
        private const val BACK_M = 40.0
        private const val STEP_M = 0.3
        private const val LANE_M = 3.1 // at 30 street ends of Davis and San Francisco 20 to 23 counts agree with OpenStreetMap's, from 3.0 to 3.4 m alike
        // Google's type numbers in the family of the street (3508), read off its tiles.
        private const val SURFACE = 3547
        private const val ARROW = 3620
        private val STRIP = intArrayOf(3628, 3593, 3594, 3643) // bike, parking, buffers
        private val BUS = intArrayOf(3637, 3638, 3640) // of the strips, the ones that are lanes

        private fun worldX(lng: Double) = (lng + 180) / 360 * (1 shl ZOOM)
        private fun worldY(lat: Double): Double { val r = Math.toRadians(lat); return (1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * (1 shl ZOOM) }
        private fun meters(lat: Double) = 40_075_016.7 * cos(Math.toRadians(lat)) / (1 shl ZOOM)

        /** The tiles the last [BACK_M] before a turn at [at] lie on, driving [heading] degrees. */
        fun tiles(at: LatLng, heading: Double): List<GTileKey> {
            val u = meters(at.lat); val h = Math.toRadians(heading)
            val x = worldX(at.lng); val y = worldY(at.lat)
            val bx = x - sin(h) * BACK_M / u; val by = y + cos(h) * BACK_M / u; val g = 12.0 / u
            fun f(v: Double) = floor(v).toInt()
            return (f(minOf(y, by) - g)..f(maxOf(y, by) + g)).flatMap { ty -> (f(minOf(x, bx) - g)..f(maxOf(x, bx) + g)).map { GTileKey(ZOOM, it, ty) } }
        }

        /** The picture before the turn at [at], driving [heading] degrees, the curb on the left where [keepsLeft]; null while one of its [tiles] is missing. */
        fun of(at: LatLng, heading: Double, keepsLeft: Boolean, tile: (GTileKey) -> ByteArray?): LanePaint? {
            val got = tiles(at, heading).map { GTileDecoder.decode(tile(it) ?: return null) ?: return null }
            val u = meters(at.lat); val h = Math.toRadians(heading)
            val s = sin(h); val c = cos(h); val side = if (keepsLeft) -1.0 else 1.0
            val x0 = worldX(at.lng); val y0 = worldY(at.lat)
            fun local(t: GTile, r: IntArray): DoubleArray {
                val out = DoubleArray(r.size)
                for (i in r.indices step 2) {
                    val e = (t.x + r[i].toDouble() / t.extent - x0) * u; val n = (y0 - t.y - r[i + 1].toDouble() / t.extent) * u
                    out[i] = side * (e * c - n * s); out[i + 1] = e * s + n * c
                }
                return out
            }
            fun near(p: List<DoubleArray>) = p[0].let { r ->
                (r.indices step 2).minOf { r[it] } < 35 && (r.indices step 2).maxOf { r[it] } > -35 && (1 until r.size step 2).minOf { r[it] } < 0 && (1 until r.size step 2).maxOf { r[it] } > -BACK_M - 10
            }
            val road = ArrayList<List<DoubleArray>>(); val strips = ArrayList<List<DoubleArray>>(); val arrows = ArrayList<DoubleArray>()
            for (t in got) for (a in t.areas) {
                val into = when {
                    SURFACE in a.type -> road
                    ARROW in a.type -> { for (p in a.polygons) for (r in p) arrows.add(local(t, r)); continue }
                    STRIP.any { it in a.type } && BUS.none { it in a.type } -> strips
                    else -> continue
                }
                for (p in a.polygons) p.map { local(t, it) }.takeIf(::near)?.let { into.add(it) }
            }
            return LanePaint(road, strips, arrows, keepsLeft)
        }
    }
}
