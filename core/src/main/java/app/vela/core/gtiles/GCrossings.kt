package app.vela.core.gtiles

import app.vela.core.model.LatLng
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sinh

/**
 * The crosswalks of Google's street tiles, from zoom [TILES] in: every painted bar is a small shape of its own (type [BAR], about 4 m by 1 m;
 * North America, Europe and Japan have them, Macao, Cairo and Bangkok had none). Where OpenStreetMap maps no crossing the street
 * paint takes the place from here and draws its own bars there (`PaintedRoads.build`, `walks`).
 */
object GCrossings {
    const val TILES = 17
    private const val BAR = 3579
    /** A shorter bar is one cut off at a street corner; its direction says nothing. */
    private const val MIN_BAR_M = 2.0
    private const val MIN_BARS = 3
    /** Neighbors in one crossing: this far apart across the bars and along them (a crossing on a slant), and as good as parallel. */
    private const val STEP_M = 2.3
    private const val SHIFT_M = 1.3
    private const val PARALLEL = 0.94
    /** Half a step: the end bar's middle is that far from the crossing's end. */
    private const val END_M = 0.7
    /** An end this close to a tile that is not there may be cut off. */
    private const val EDGE_M = 1.5

    /** The bars of one tile: middle x, y in the world (0..1, y down) and the direction of the bar x, y, four numbers each. Null when the tile cannot be read. */
    fun bars(payload: ByteArray): DoubleArray? {
        val t = GTileDecoder.decode(payload, only = BAR) ?: return null
        val n = (1L shl t.z).toDouble() * t.extent
        val m = EQUATOR_M * cos(Math.toRadians(lat((t.y + 0.5) / (1L shl t.z)))) / n
        val out = ArrayList<Double>()
        for (a in t.areas) for (p in a.polygons) {
            val r = p[0]; val k = r.size / 2
            var ux = 0.0; var uy = 0.0; var long = 0.0
            for (i in 0 until k) {
                val j = (i + 1) % k
                val dx = (r[2 * j] - r[2 * i]).toDouble(); val dy = (r[2 * j + 1] - r[2 * i + 1]).toDouble()
                val l = hypot(dx, dy)
                if (l > long) { long = l; ux = dx / l; uy = dy / l }
            }
            if (long * m < MIN_BAR_M) continue
            // The middle of the strip the bar fills, along and across it: a cut corner does not move it.
            val s = (0 until k).map { r[2 * it] * ux + r[2 * it + 1] * uy }; val c = (0 until k).map { r[2 * it + 1] * ux - r[2 * it] * uy }
            val sm = (s.min() + s.max()) / 2; val cm = (c.min() + c.max()) / 2
            out += (t.x.toDouble() * t.extent + sm * ux - cm * uy) / n; out += (t.y.toDouble() * t.extent + sm * uy + cm * ux) / n
            out += ux; out += uy
        }
        return out.toDoubleArray()
    }

    /** The crossings of [tiles] (a tile and its [bars]), each as a straight walk from end to end; one that a missing tile may cut off is left out. */
    fun walks(tiles: Map<GTileKey, DoubleArray>): List<List<LatLng>> = tiles.entries.groupBy { it.key.z }.flatMap { (z, of) -> walks(z, of.associate { it.key to it.value }) }

    private fun walks(z: Int, tiles: Map<GTileKey, DoubleArray>): List<List<LatLng>> {
        val b = tiles.values.flatMap { it.asList() }.toDoubleArray()
        val n = b.size / 4
        if (n < MIN_BARS) return emptyList()
        // Meters from the first bar.
        val x0 = b[0]; val y0 = b[1]
        val m = EQUATOR_M * cos(Math.toRadians(lat(y0)))
        val x = DoubleArray(n) { (b[4 * it] - x0) * m }; val y = DoubleArray(n) { (b[4 * it + 1] - y0) * m }
        val group = IntArray(n) { it }
        fun root(i: Int): Int { var r = i; while (group[r] != r) { group[r] = group[group[r]]; r = group[r] }; return r }
        fun cell(i: Int, dx: Int, dy: Int) = (Math.floor(x[i] / CELL_M).toLong() + dx) * 1_000_003L + Math.floor(y[i] / CELL_M).toLong() + dy
        val cells = HashMap<Long, MutableList<Int>>()
        for (i in 0 until n) {
            for (dx in -1..1) for (dy in -1..1) for (j in cells[cell(i, dx, dy)].orEmpty()) {
                val ux = b[4 * i + 2]; val uy = b[4 * i + 3]
                if (abs(ux * b[4 * j + 2] + uy * b[4 * j + 3]) < PARALLEL) continue
                val ex = x[j] - x[i]; val ey = y[j] - y[i]
                if (abs(ey * ux - ex * uy) < STEP_M && abs(ex * ux + ey * uy) < SHIFT_M) group[root(i)] = root(j)
            }
            cells.getOrPut(cell(i, 0, 0)) { ArrayList(4) } += i
        }
        val out = ArrayList<List<LatLng>>()
        for (g in (0 until n).groupBy(::root).values) {
            if (g.size < MIN_BARS) continue
            // The two bars farthest apart give the direction, the middle of all of them the place.
            val far = g.maxByOrNull { hypot(x[it] - x[g[0]], y[it] - y[g[0]]) }!!
            val end = g.maxByOrNull { hypot(x[it] - x[far], y[it] - y[far]) }!!
            val len = hypot(x[end] - x[far], y[end] - y[far])
            if (len < STEP_M) continue // the same few bars from two tiles
            val ux = (x[end] - x[far]) / len; val uy = (y[end] - y[far]) / len
            val cx = g.sumOf { x[it] } / g.size; val cy = g.sumOf { y[it] } / g.size
            val along = g.map { (x[it] - cx) * ux + (y[it] - cy) * uy }
            fun wx(t: Double) = x0 + (cx + ux * t) / m
            fun wy(t: Double) = y0 + (cy + uy * t) / m
            val from = along.min() - END_M; val to = along.max() + END_M
            fun held(t: Double) = GTileKey(z, Math.floor(wx(t) * (1 shl z)).toInt(), Math.floor(wy(t) * (1 shl z)).toInt()) in tiles
            if (!held(from - EDGE_M) || !held(to + EDGE_M)) continue
            out += listOf(from, to).map { LatLng(lat(wy(it)), wx(it) * 360 - 180) }
        }
        return out
    }

    private const val EQUATOR_M = 40_075_016.7
    private const val CELL_M = 2.7 // no two neighbors are farther apart than this
    private fun lat(y: Double) = Math.toDegrees(atan(sinh(PI * (1 - 2 * y))))
}
