package app.vela.core.tiles

import kotlin.math.hypot
import kotlin.math.roundToLong

/**
 * Joins the road lines of one basemap tile into chains, so a road is smoothed as one stretch and not as the pieces the map data
 * cuts it into (one OSM way per block, about 65 m at the median in a city grid, each one far under the smoothing length). Two lines
 * of the same rank join where their ends meet and the road runs on nearly straight (a turn of at most [MAX_TURN_COS]); at a crossing
 * the straightest pair joins and a cross street stays apart. Pure JVM.
 */
object TrafficChains {
    /** Cosine of the sharpest turn that still counts as the same road (about 35 degrees). */
    const val MAX_TURN_COS = 0.82
    private const val Q = 4096.0

    private class Cand(val c: Double, val a: Int, val b: Int)

    /** An end is `2 * line + (0 for the first point, 1 for the last)`. */
    private fun dir(l: TrafficRoads.Line, end: Int): DoubleArray? {
        val n = l.xy.size / 2
        val ax = if (end == 0) l.xy[0] else l.xy[2 * n - 2]
        val ay = if (end == 0) l.xy[1] else l.xy[2 * n - 1]
        for (k in 1 until n) {
            val i = if (end == 0) k else n - 1 - k
            val dx = l.xy[2 * i] - ax; val dy = l.xy[2 * i + 1] - ay
            val d = hypot(dx, dy)
            if (d > 2.0 / Q) return doubleArrayOf(dx / d, dy / d)
        }
        return null
    }

    fun join(lines: List<TrafficRoads.Line>): List<TrafficRoads.Line> {
        val n = lines.size
        if (n < 2) return lines
        val nodes = HashMap<Long, ArrayList<Int>>()
        for (i in 0 until n) for (e in 0..1) {
            val x = if (e == 0) lines[i].xy[0] else lines[i].xy[lines[i].xy.size - 2]
            val y = if (e == 0) lines[i].xy[1] else lines[i].xy[lines[i].xy.size - 1]
            nodes.getOrPut((x * Q).roundToLong() * 1_000_003L + (y * Q).roundToLong()) { ArrayList(3) } += 2 * i + e
        }
        val partner = IntArray(2 * n) { -1 }
        for (ends in nodes.values) {
            if (ends.size < 2) continue
            val cands = ArrayList<Cand>()
            for (a in 0 until ends.size) for (b in a + 1 until ends.size) {
                val ea = ends[a]; val eb = ends[b]
                if (ea / 2 == eb / 2 || lines[ea / 2].rank != lines[eb / 2].rank) continue
                val da = dir(lines[ea / 2], ea % 2) ?: continue
                val db = dir(lines[eb / 2], eb % 2) ?: continue
                val c = -(da[0] * db[0] + da[1] * db[1])
                if (c >= MAX_TURN_COS) cands += Cand(c, ea, eb)
            }
            cands.sortByDescending { it.c }
            for (c in cands) { if (partner[c.a] >= 0 || partner[c.b] >= 0) continue; partner[c.a] = c.b; partner[c.b] = c.a }
        }
        val seen = BooleanArray(n)
        val out = ArrayList<TrafficRoads.Line>()
        for (i in 0 until n) {
            if (seen[i]) continue
            var cur = i; var end = 0; var guard = 0
            while (partner[2 * cur + end] >= 0 && guard++ < n) { // back to the start of the chain
                val p = partner[2 * cur + end]
                if (p / 2 == i || seen[p / 2]) break
                cur = p / 2; end = 1 - p % 2
            }
            val acc = ArrayList<Double>()
            while (true) {
                seen[cur] = true
                val xy = lines[cur].xy; val m = xy.size / 2
                for (k in (if (acc.isEmpty()) 0 else 1) until m) {
                    val j = if (end == 0) k else m - 1 - k
                    acc += xy[2 * j]; acc += xy[2 * j + 1]
                }
                val p = partner[2 * cur + 1 - end]
                if (p < 0 || seen[p / 2]) break
                cur = p / 2; end = p % 2
            }
            out += TrafficRoads.Line(lines[i].rank, acc.toDoubleArray())
        }
        return out
    }
}
