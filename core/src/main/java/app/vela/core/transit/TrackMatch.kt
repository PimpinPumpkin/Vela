package app.vela.core.transit

import app.vela.core.model.LatLng
import java.util.PriorityQueue

/**
 * Puts a coarse schedule polyline back on the mapped track (pure JVM, tested by TrackMatchTest). A Transitous leg of a train or tram is often
 * only its stop points with straight chords between them (35 of 47 rail legs in one Shinjuku reply had a vertex every 80 m or more, 36 a turn
 * of 60 degrees or more), so the vehicle cuts corners and leaves the rails. Each long chord is replaced by the shortest way along the mapped
 * lines between its ends when that way exists and is not much longer than the chord; any chord that has none stays a chord.
 *
 * A chord end is projected onto the nearest line SEGMENT (not its nearest vertex: the tiles keep a vertex every 50 to 200 m on a straight
 * track, so a stop 20 m from the track but 60 m from a vertex had no way). The graph is built once per [Matcher] and reused for every leg.
 */
object TrackMatch {
    private const val M_PER_DEG = 111_320.0
    /** A chord shorter than this is already as good as the map. */
    const val MIN_CHORD_M = 40.0
    /** A chord end farther than this from a mapped segment has no track under it. */
    const val SNAP_M = 40.0
    /** The way along the track may be this much longer than the chord, plus [SLACK_M]. */
    const val LONGER = 1.5
    const val SLACK_M = 80.0
    private const val CELL_M = 50.0
    /** Candidate tracks per chord end (see [Graph.project]). */
    private const val CANDIDATES = 6

    /** [match] statistics slots: chords longer than [MIN_CHORD_M], chord ends with no segment within [SNAP_M], chords with no acceptable way, chords replaced. */
    const val ST_CHORDS = 0
    const val ST_NOSNAP = 1
    const val ST_NOWAY = 2
    const val ST_MATCHED = 3

    private class Graph(lines: List<List<LatLng>>, val lat0: Double) {
        val kx = M_PER_DEG * Math.cos(Math.toRadians(lat0))
        val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
        val adj = ArrayList<ArrayList<IntArray>>() // per node: (neighbor, length in cm)
        val ids = HashMap<Long, Int>()
        val pts = ArrayList<LatLng>()
        val segA = ArrayList<Int>(); val segB = ArrayList<Int>()
        val grid = HashMap<Long, ArrayList<Int>>()
        fun node(p: LatLng): Int {
            val x = p.lng * kx; val y = p.lat * M_PER_DEG
            val key = Math.round(x).shl(32) xor (Math.round(y) and 0xffffffffL) // 1 m cells join the ends of lines cut at a tile border
            return ids.getOrPut(key) { xs += x; ys += y; adj.add(ArrayList<IntArray>()); pts += p; xs.size - 1 }
        }
        private fun cell(cx: Long, cy: Long) = cx.shl(32) xor (cy and 0xffffffffL)
        init {
            for (l in lines) for (i in 1 until l.size) {
                val a = node(l[i - 1]); val b = node(l[i])
                if (a == b) continue
                val d = (Math.hypot(xs[a] - xs[b], ys[a] - ys[b]) * 100).toInt()
                adj[a].add(intArrayOf(b, d)); adj[b].add(intArrayOf(a, d))
                val si = segA.size; segA += a; segB += b
                val c0x = Math.floor(Math.min(xs[a], xs[b]) / CELL_M).toLong(); val c1x = Math.floor(Math.max(xs[a], xs[b]) / CELL_M).toLong()
                val c0y = Math.floor(Math.min(ys[a], ys[b]) / CELL_M).toLong(); val c1y = Math.floor(Math.max(ys[a], ys[b]) / CELL_M).toLong()
                if ((c1x - c0x + 1) * (c1y - c0y + 1) > 400) continue // a line this long is not a local track
                for (cx in c0x..c1x) for (cy in c0y..c1y) grid.getOrPut(cell(cx, cy)) { ArrayList() } += si
            }
        }
        /** Where a point lies on its nearest segment: the segment, the share along it, the point and the distance. */
        class Proj(val seg: Int, val t: Double, val pt: LatLng, val distM: Double)
        /**
         * The segments within [SNAP_M] of [p], nearest first, at most one per line direction pair and [CANDIDATES] in all: a stop beside a
         * four-track corridor lies 5 to 10 m from each of them, and the nearest is not always the one the leg runs on.
         */
        fun project(p: LatLng, snapM: Double = SNAP_M): List<Proj> {
            val x = p.lng * kx; val y = p.lat * M_PER_DEG
            val cx = Math.floor(x / CELL_M).toLong(); val cy = Math.floor(y / CELL_M).toLong()
            val found = ArrayList<Proj>()
            val seen = HashSet<Int>()
            for (dx in -1L..1L) for (dy in -1L..1L) {
                val l = grid[cell(cx + dx, cy + dy)] ?: continue
                for (si in l) {
                    if (!seen.add(si)) continue
                    val a = segA[si]; val b = segB[si]
                    val bx = xs[b] - xs[a]; val by = ys[b] - ys[a]
                    val len2 = bx * bx + by * by
                    val t = if (len2 > 0.0) (((x - xs[a]) * bx + (y - ys[a]) * by) / len2).coerceIn(0.0, 1.0) else 0.0
                    val d = Math.hypot(x - (xs[a] + bx * t), y - (ys[a] + by * t))
                    if (d <= snapM) found += Proj(si, t, LatLng(pts[a].lat + (pts[b].lat - pts[a].lat) * t, pts[a].lng + (pts[b].lng - pts[a].lng) * t), d)
                }
            }
            found.sortBy { it.distM }
            return if (found.size > CANDIDATES) ArrayList(found.subList(0, CANDIDATES)) else found
        }
        private fun along(p: Proj, node: Int): Int {
            val a = segA[p.seg]; val b = segB[p.seg]
            val len = Math.hypot(xs[a] - xs[b], ys[a] - ys[b]) * 100
            return (len * (if (node == a) p.t else 1.0 - p.t)).toInt()
        }
        /** The way [nodes] between the chosen start [s] and end [t]. */
        class Way(val s: Proj, val t: Proj, val nodes: List<Int>)

        /**
         * Shortest way from any of the start candidates to any of the end candidates (each costs twice its distance from the chord end on top,
         * so the nearer track wins a tie), or null when none costs less than [maxCm] along the track.
         */
        fun path(ss: List<Proj>, ts: List<Proj>, maxCm: Int): Way? {
            var bestTotal = Int.MAX_VALUE; var bestEnd = -1; var bestS = -1; var bestT = -1; var bestDirect = false
            for ((i, s) in ss.withIndex()) for ((j, t) in ts.withIndex()) if (s.seg == t.seg) {
                val a = segA[s.seg]; val b = segB[s.seg]
                val len = Math.hypot(xs[a] - xs[b], ys[a] - ys[b]) * 100
                val c = (Math.abs(s.t - t.t) * len).toInt()
                val tot = c + ((s.distM + t.distM) * 200).toInt()
                if (c <= maxCm && tot < bestTotal) { bestTotal = tot; bestS = i; bestT = j; bestDirect = true }
            }
            val n = xs.size
            val dist = IntArray(n) { Int.MAX_VALUE }; val prev = IntArray(n) { -1 }; val src = IntArray(n) { -1 }
            val q = PriorityQueue<IntArray>(compareBy { it[1] })
            for ((i, s) in ss.withIndex()) for (nd in intArrayOf(segA[s.seg], segB[s.seg])) {
                val c = along(s, nd) + (s.distM * 200).toInt()
                if (c < dist[nd]) { dist[nd] = c; src[nd] = i; q.add(intArrayOf(nd, c)) }
            }
            var viaGraph = false
            while (q.isNotEmpty()) {
                val (u, du) = q.poll()
                if (du > dist[u]) continue
                if (du > maxCm + 20_000 || du >= bestTotal) break
                for ((j, t) in ts.withIndex()) {
                    val tc = if (u == segA[t.seg]) along(t, u) else if (u == segB[t.seg]) along(t, u) else -1
                    if (tc >= 0 && du + tc + (t.distM * 200).toInt() < bestTotal) { bestTotal = du + tc + (t.distM * 200).toInt(); bestEnd = u; bestS = src[u]; bestT = j; viaGraph = true; bestDirect = false }
                }
                for (e in adj[u]) { val nd = du + e[1]; if (nd < dist[e[0]]) { dist[e[0]] = nd; prev[e[0]] = u; src[e[0]] = src[u]; q.add(intArrayOf(e[0], nd)) } }
            }
            if (bestS < 0) return null
            if (bestDirect && !viaGraph) return Way(ss[bestS], ts[bestT], emptyList())
            if (bestEnd < 0) return null
            // The way along the track alone (from the start's projection to the end's), without the lateral penalties, must respect the limit.
            if (bestTotal - ((ss[bestS].distM + ts[bestT].distM) * 200).toInt() > maxCm) return null
            val out = ArrayList<Int>(); var c = bestEnd
            while (c != -1) { out += c; c = prev[c] }
            out.reverse()
            return Way(ss[bestS], ts[bestT], out)
        }
    }

    private fun dist(a: LatLng, b: LatLng): Double {
        val kx = M_PER_DEG * Math.cos(Math.toRadians((a.lat + b.lat) / 2))
        return Math.hypot((a.lng - b.lng) * kx, (a.lat - b.lat) * M_PER_DEG)
    }

    /** A chord's way: where it starts on the track, the track vertices between, where it ends. */
    class Way(val start: LatLng, val inner: List<LatLng>, val end: LatLng)

    /**
     * One graph over [lines], reused for many legs. A chord with no way along these lines is tried on [fallback] (the drawn route lines, which hold
     * one center line per route and direction pair, where the basemap holds a physical track each: the basemap first keeps opposite directions apart).
     */
    class Matcher(lines: List<List<LatLng>>, lat0: Double, private val fallback: Matcher? = null, private val minChordM: Double = MIN_CHORD_M, private val snapM: Double = SNAP_M) {
        private val g = Graph(lines, lat0)
        private val empty get() = g.segA.isEmpty()

        private fun wayOf(a: LatLng, b: LatLng, d: Double, st: IntArray?): Way? {
            if (!empty) {
                val s = g.project(a, snapM); val t = g.project(b, snapM)
                if (s.isNotEmpty() && t.isNotEmpty()) {
                    val w = g.path(s, t, ((d * LONGER + SLACK_M) * 100).toInt())
                    if (w != null) return Way(w.s.pt, w.nodes.map { g.pts[it] }, w.t.pt)
                    if (fallback == null) st?.let { it[ST_NOWAY]++ }
                } else if (fallback == null) st?.let { it[ST_NOSNAP]++ }
            }
            return fallback?.wayOf(a, b, d, st) ?: run { if (empty) st?.let { it[ST_NOSNAP]++ }; null }
        }

        /** [chord] with each long segment replaced by its way along the lines; the same list when nothing matched. [stats] counts see [ST_CHORDS]. */
        fun match(chord: List<LatLng>, stats: IntArray? = null): List<LatLng> {
            val n = chord.size
            if (n < 2 || (empty && fallback == null)) return chord
            var coarse = false
            for (i in 1 until n) if (dist(chord[i - 1], chord[i]) > minChordM) { coarse = true; break }
            if (!coarse) return chord
            val ways = arrayOfNulls<Way>(n) // ways[i]: the way for the chord that ends at vertex i
            var changed = false
            for (i in 1 until n) {
                val d = dist(chord[i - 1], chord[i])
                if (d <= minChordM) continue
                stats?.let { it[ST_CHORDS]++ }
                val w = wayOf(chord[i - 1], chord[i], d, stats) ?: continue
                ways[i] = w; changed = true
                stats?.let { it[ST_MATCHED]++ }
            }
            if (!changed) return chord
            val out = ArrayList<LatLng>(n + 8)
            fun put(p: LatLng) { if (out.isEmpty() || dist(out[out.size - 1], p) > 0.5) out += p }
            for (i in 0 until n) {
                // The vertex is drawn on the track too where a chord ends or starts at it (the stop a vehicle waits at is on the line).
                val into = ways[i]; val from = if (i + 1 < n) ways[i + 1] else null
                if (into != null) { for (q in into.inner) put(q); put(into.end) }
                if (from != null) put(from.start)
                if (into == null && from == null) put(chord[i])
            }
            return out
        }
    }

    /** [chord] with each long segment replaced by its way along [lines]; the same list when nothing matched. */
    fun match(chord: List<LatLng>, lines: List<List<LatLng>>, stats: IntArray? = null): List<LatLng> {
        if (chord.size < 2 || lines.isEmpty()) return chord
        var coarse = false
        for (i in 1 until chord.size) if (dist(chord[i - 1], chord[i]) > MIN_CHORD_M) { coarse = true; break }
        if (!coarse) return chord
        return Matcher(lines, chord[chord.size / 2].lat).match(chord, stats)
    }
}
