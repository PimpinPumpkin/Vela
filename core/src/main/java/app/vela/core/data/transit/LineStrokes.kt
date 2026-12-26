package app.vela.core.data.transit

import app.vela.core.model.LatLng
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

/**
 * The rail lines the map draws, by the rules read off Google's transit layer at Shinjuku, King's Cross and Penn Station at three zooms (SPEC 8, Lines on the map).
 * 1. What: every metro and tram, and a train line whose stops are close together, like a metro's ([URBAN_M]); the other trains stay the basemap's railway.
 * 2. One stroke per color: shapes of one color within [DIST_M], and the two bores between the same two stations, are one. 3. Different colors on one track lie side
 * by side, each at full width ([Transitous.MapLine.slot], a whole step per color), on the geometry of one of them, and a color keeps its side. A list with no
 * metro and no such train (a wide view, the country) keeps its trains, one color per track. The input list is not touched.
 */
object LineStrokes {
    /** Middle track length between a train line's stops up to which it is drawn. Google draws those up to 2.1 km (Yamanote 1.4, Keio 1.5, Elizabeth 1.7) and leaves out those from 2.8 km (Southeastern 2.8, Thameslink 3.7, Saikyo 3.7, every line into Penn 8 and more). */
    const val URBAN_M = 2500.0
    const val DIST_M = 15.0
    /** Over this many points, or this many grid entries (a packed int pair each, 8 bytes), the lines are drawn as given. */
    private const val MAX_VERTS = 400_000
    private const val MAX_ENTRIES = 3_000_000
    private const val COPY_M = 50.0 // a second feed's copy of a line lies up to this far from the first's
    private const val STATION_M = 120.0 // two shapes with both ends this close join the same two stations
    private const val MIN_RUN_M = 40.0
    private const val SHARE_RUN_M = 150.0 // colors running together for less cross, they do not share a track
    private const val LEFT_M = 150.0 // a shorter rest of a covered shape is not drawn; at its end SPUR_M
    private const val SPUR_M = 60.0
    private const val RAMP_M = 48.0 // a color moves to its place beside another one over this length, in four steps
    private const val STEP_M = 4.0

    // What a color on a shape is, in drawing order.
    private const val METRO = 0
    private const val URBAN = 1
    private const val COPY = 2
    private const val LEFT_OUT = 3

    fun forDrawing(all: List<Transitous.MapLine>, metro: Boolean = true, trains: Boolean = true): List<Transitous.MapLine> {
        val on = all.filter { (if (it.kind == Transitous.Kind.METRO) metro else trains) && it.points.size > 1 }
        if (on.isEmpty() || on.sumOf { it.points.size } > MAX_VERTS) return on
        val ky = 111_320.0
        val kx = ky * Math.cos(Math.toRadians(on[0].points[0].lat))
        val paths = on.map { l -> Path(l.points.size).also { p -> for (q in l.points) p.add(q.lng * kx, q.lat * ky); tidy(p) } }
        val items = pick(on, paths)
        val colors = items.map { it.color }.distinct()
        for (q in items) q.c = colors.indexOf(q.color)
        val segs = Segs(COPY_M + 6); val pieces = ArrayList<Piece>()
        var s = Path(0); var sampled = -1
        for ((id, q) in items.withIndex()) {
            if (q.line != sampled) { s = sample(paths[q.line]); sampled = q.line }
            val n = s.n; val cov = IntArray(n)
            for (m in 0 until n) {
                val px = s.x[m]; val py = s.y[m]
                segs.near(px, py) { g ->
                    // A through train on a metro's track is covered too; a copy, and a left-out train where only those exist, by any line.
                    val counts = g.c == q.c || q.cls >= COPY || q.cls == URBAN && g.cls == METRO
                    if (cov[m] == 0 && g.own != id && counts && g.dist(px, py) <= (if (q.cls == COPY) COPY_M else DIST_M)) cov[m] = 1
                }
            }
            runs(n, { cov[it] }) { a, b, v -> if (v == 1 && s.cum[b] - s.cum[a] < MIN_RUN_M) cov.fill(0, a, b + 1) }
            val any = cov.any { it == 1 }
            if (any) runs(n, { cov[it] }) { a, b, v ->
                val most = if (a > 0 && b < n - 1) LEFT_M else SPUR_M
                if (v == 0 && s.cum[b] - s.cum[a] < most) cov.fill(1, a, b + 1)
            }
            runs(n, { cov[it] }) { a, b, v ->
                val from = maxOf(0, a - 1); val to = minOf(n - 1, b + 1)
                if (v == 0 && to > from && !(any && q.cls == COPY && s.cum[to] - s.cum[from] < 200.0)) {
                    val p = slim(s, from, to)
                    pieces += Piece(q.cls, q.c, on[q.line].kind, p)
                    segs.addPath(p, q.c, q.cls, id)
                }
            }
            if (segs.grid.entries > MAX_ENTRIES) return on
        }
        return sideBySide(stitch(pieces)).map { d ->
            Transitous.MapLine(
                List(d.p.n) { LatLng(d.p.y[it] / ky, d.p.x[it] / kx) },
                if (colors[d.c].isEmpty()) emptyList() else listOf(colors[d.c]), d.kind, slot = d.slot,
            )
        }
    }

    /** A line on a shape: its short name, its "#rrggbb" ("" when the feed has none) and whether it is a metro. */
    private data class Ref(val name: String, val color: String, val metro: Boolean)

    private class Item(val cls: Int, val line: Int, val color: String, val m: Double) { var c = 0 }

    /** One item per shape and color, metros first, longest first. */
    private fun pick(on: List<Transitous.MapLine>, paths: List<Path>): List<Item> {
        val refs = on.map { l ->
            if (l.refs.isNotEmpty()) l.refs.map { Ref(it.name, it.color.orEmpty(), it.metro) }
            else l.colors.ifEmpty { listOf("") }.map { Ref("", it, l.kind == Transitous.Kind.METRO) }
        }
        fun lineOf(r: Ref) = (if (isTrainNumber(r.name)) "" else r.name) + "|" + r.color
        val gaps = HashMap<String, ArrayList<Double>>()
        for ((i, l) in on.withIndex()) for (r in refs[i]) if (!r.metro) gaps.getOrPut(lineOf(r)) { ArrayList() } += l.pieceM
        val urban = gaps.filterValues { v -> v.sort(); v[v.size / 2] <= URBAN_M }.keys
        val named = refs.flatten().filter { it.metro && it.name.isNotEmpty() }.mapTo(HashSet()) { it.color }
        val memo = HashMap<Ref, Int>()
        fun cls(r: Ref): Int = memo.getOrPut(r) {
            when {
                r.metro -> if (r.name.isEmpty() && named.any { sameTint(it, r.color) }) COPY else METRO // another feed's version of a named line
                lineOf(r) !in urban -> LEFT_OUT
                else -> if (isTrainNumber(r.name)) COPY else URBAN
            }
        }
        // A train line with no track of its own here is another line's through service.
        val where = LinkedHashMap<Ref, HashSet<Int>>()
        for (i in on.indices) for (r in refs[i]) if (cls(r) <= URBAN) where.getOrPut(r) { HashSet() } += i
        val guests = where.filter { (r, w) ->
            !r.metro && refs[w.first()].any { h ->
                val t = where[h]
                t != null && h.color != r.color && t.containsAll(w) && (t.size > w.size || h.color + h.name < r.color + r.name)
            }
        }.keys
        val out = ArrayList<Item>()
        for ((i, l) in on.withIndex()) {
            // An express hop on tracks a left-out line uses too, or a very long one, is not the line's own track.
            val express = l.pieceM > 2 * URBAN_M || l.pieceM > URBAN_M && refs[i].any { cls(it) == LEFT_OUT }
            val best = LinkedHashMap<String, Int>()
            for (r in refs[i]) {
                var k = cls(r)
                if (r in guests || express && !r.metro) k = LEFT_OUT
                best[r.color] = minOf(best[r.color] ?: LEFT_OUT, k)
            }
            for ((c, k) in best) out += Item(k, i, c, paths[i].len)
        }
        val kept = out.filter { it.cls != LEFT_OUT }.ifEmpty { out }
        return oneBore(kept.sortedWith(compareBy<Item> { it.cls }.thenByDescending { it.m }.thenBy { it.line }), paths)
    }

    /** A feed that names each run by its train number ("9486711", the Japanese "...go"): a line's copy, never a line. */
    private fun isTrainNumber(s: String) = s.length >= 4 && s.all { it in '0'..'9' } || s.endsWith('\u53F7')

    /** Two feeds' versions of one line color. */
    private fun sameTint(a: String, b: String): Boolean {
        if (a == b) return true
        if (a.length != 7 || b.length != 7) return false
        var d = 0
        for (i in 1..5 step 2) { val e = a.substring(i, i + 2).toInt(16) - b.substring(i, i + 2).toInt(16); d += e * e }
        return d <= 2500
    }

    /** One bore per color between the same two stations: the one that runs east (north when level), so bores do not change over at a station. */
    private fun oneBore(items: List<Item>, paths: List<Path>): List<Item> {
        val out = ArrayList<Item>(); val have = HashMap<String, ArrayList<Int>>()
        for (q in items) {
            val p = paths[q.line]
            if (q.cls <= URBAN && q.m > 4 * STATION_M) {
                val own = have.getOrPut(q.color) { ArrayList() }
                val hit = own.firstOrNull { o ->
                    val h = paths[out[o].line]
                    fun close(i: Int, j: Int) = hypot(p.x[i] - h.x[j], p.y[i] - h.y[j]) <= STATION_M
                    val a = p.n - 1; val b = h.n - 1
                    q.m in 0.8 * h.len..1.25 * h.len && (close(0, 0) && close(a, b) || close(0, b) && close(a, 0))
                }
                if (hit != null) {
                    if (east(p) && !east(paths[out[hit].line])) out[hit] = q
                    continue
                }
                own += out.size
            }
            out += q
        }
        return out
    }

    // The fixed heading that sides and bores are told by; its turning point is off the usual street grids.
    private fun east(p: Path) = (p.x[p.n - 1] - p.x[0]) * 0.94 + (p.y[p.n - 1] - p.y[0]) * 0.34 > 0

    private class Piece(val cls: Int, val c: Int, val kind: Transitous.Kind, val p: Path, val slot: Double = 0.0)

    /** Joins the pieces of a color at their ends (a stop, or across a station), so a color beside another keeps its side past a station. */
    private fun stitch(pieces: List<Piece>): List<Piece> {
        // End 2i is piece i's first point, 2i + 1 its last; its heading points out of the piece.
        val hx = DoubleArray(pieces.size * 2); val hy = DoubleArray(pieces.size * 2)
        fun at(e: Int) = if (e and 1 == 0) 0 else pieces[e / 2].p.n - 1
        fun cell(v: Double) = floor(v / STATION_M).toLong()
        val byCell = HashMap<Long, ArrayList<Int>>()
        for (e in hx.indices) {
            val p = pieces[e / 2].p; val i = at(e); val d = if (e and 1 == 0) 1 else -1
            var j = i + d
            while (j + d in 0 until p.n && hypot(p.x[j] - p.x[i], p.y[j] - p.y[i]) < 10) j += d
            val l = hypot(p.x[i] - p.x[j], p.y[i] - p.y[j]).takeIf { it > 0 } ?: 1.0
            hx[e] = (p.x[i] - p.x[j]) / l; hy[e] = (p.y[i] - p.y[j]) / l
            byCell.getOrPut(cell(p.x[i]) * 4_000_037L + cell(p.y[i])) { ArrayList() } += e
        }
        val joints = ArrayList<Triple<Double, Int, Int>>()
        for (e in hx.indices) {
            val a = pieces[e / 2]; val x = a.p.x[at(e)]; val y = a.p.y[at(e)]
            for (u in -1L..1L) for (v in -1L..1L) for (f in byCell[(cell(x) + u) * 4_000_037L + cell(y) + v].orEmpty()) {
                val b = pieces[f / 2]
                if (f <= e || f / 2 == e / 2 || a.c != b.c || a.kind != b.kind) continue
                val r = hypot(b.p.x[at(f)] - x, b.p.y[at(f)] - y); val t = hx[e] * hx[f] + hy[e] * hy[f]
                if (r <= 20 && t < -0.5) joints += Triple(t + r / 20, e, f) else if (r <= STATION_M && t < -0.3) joints += Triple(1 + r, e, f)
            }
        }
        val mate = IntArray(hx.size) { -1 }
        for ((_, a, b) in joints.sortedBy { it.first }) if (mate[a] < 0 && mate[b] < 0) { mate[a] = b; mate[b] = a }
        val seen = BooleanArray(pieces.size); val out = ArrayList<Piece>()
        for (i in pieces.indices) {
            if (seen[i]) continue
            var e = 2 * i; var guard = 0
            while (mate[e] >= 0 && guard++ < pieces.size) { e = mate[e] xor 1; if (e == 2 * i) break }
            val p = Path(64); var cls = pieces[i].cls
            while (e >= 0 && !seen[e / 2]) {
                seen[e / 2] = true
                val q = pieces[e / 2]; cls = minOf(cls, q.cls)
                for (k in 0 until q.p.n) { val m = if (e and 1 == 0) k else q.p.n - 1 - k; p.add(q.p.x[m], q.p.y[m]) }
                e = mate[e xor 1]
            }
            straighten(p)
            if (p.n > 1) out += Piece(cls, pieces[i].c, pieces[i].kind, p)
        }
        return out
    }

    /**
     * Longest color first, metros before trains. A chain that runs beside an earlier one of another color takes that one's geometry there, one or
     * more whole steps to the side: the side it leaves to, else where it lies, else always the same; kept for the pair of colors everywhere.
     */
    private fun sideBySide(chains: List<Piece>): List<Piece> {
        val total = HashMap<Int, Double>()
        for (q in chains) total[q.c] = (total[q.c] ?: 0.0) + q.p.len
        val out = ArrayList<Piece>()
        val lead = ArrayList<Path>(); val leadColor = ArrayList<Int>()
        val segs = Segs(33.0)
        class Used(val s0: Double, val s1: Double, val step: Int, val c: Int)
        val used = HashMap<Int, ArrayList<Used>>() // by lead * 2 + side
        val side = HashMap<Long, Int>() // by the two colors, told from the fixed heading
        val sideAt = HashMap<Long, Int>() // by lead and color, told from the lead's own direction
        for (q in chains.sortedWith(compareBy<Piece> { it.cls }.thenByDescending { total[it.c]!! }.thenBy { it.c }.thenByDescending { it.p.len })) {
            val s = sample(q.p); val n = s.n
            val who = IntArray(n) { -1 }; val arc = DoubleArray(n)
            for (m in 0 until n) {
                val a = maxOf(0, m - 2); val b = minOf(n - 1, m + 2)
                val dx = s.x[b] - s.x[a]; val dy = s.y[b] - s.y[a]; val h = hypot(dx, dy)
                var best = Double.MAX_VALUE; val prev = if (m > 0) who[m - 1] else -1
                segs.near(s.x[m], s.y[m]) { g ->
                    if (g.c != q.c && g.len > 0 && abs(g.dx * dx + g.dy * dy) >= 0.8 * g.len * h) {
                        val d = g.dist(s.x[m], s.y[m]); val e = if (g.own == prev) d - 4 else d
                        if (d <= DIST_M && e < best) { best = e; who[m] = g.own; arc[m] = g.s0 + g.t(s.x[m], s.y[m]) * g.len }
                    }
                }
            }
            runs(n, { who[it] }) { a, b, v ->
                if (v < 0 && b - a < n - 1 && s.cum[b] - s.cum[a] < SPUR_M) {
                    val inner = a > 0 && b < n - 1
                    if (!inner || who[a - 1] == who[b + 1]) for (m in a..b) { // a short gap belongs to the run, a short tail too
                        val j = if (a > 0) a - 1 else b + 1
                        who[m] = who[j]
                        arc[m] = if (inner) arc[a - 1] + (arc[b + 1] - arc[a - 1]) * (m - a + 1) / (b - a + 2) else arc[j]
                    }
                }
            }
            runs(n, { who[it] }) { a, b, v ->
                val m = s.cum[b] - s.cum[a]
                if (v >= 0 && (m < SHARE_RUN_M || abs(arc[b] - arc[a]) !in 0.6 * m..1.6 * m + 10)) who.fill(-1, a, b + 1)
            }
            val alone = ArrayList<Path>()
            runs(n, { who[it] }) { a, b, v ->
                if (v < 0) {
                    // Its own track, joined to the shared one over some 40 m at either end.
                    val p = Path(b - a + 3); val ease = if (b - a >= 30) 10 else 0
                    if (a > 0) lead[who[a - 1]].at(arc[a - 1], p)
                    for (m in (if (a > 0) a + ease else a)..(if (b < n - 1) b - ease else b)) p.add(s.x[m], s.y[m])
                    if (b < n - 1) lead[who[b + 1]].at(arc[b + 1], p)
                    if (p.n > 1) alone += slim(p, 0, p.n - 1)
                    return@runs
                }
                val ld = lead[v]; val s0 = minOf(arc[a], arc[b]); val s1 = maxOf(arc[a], arc[b])
                val fixed = if (east(ld.cut(s0, s1))) 1 else -1
                val sd = sideAt.getOrPut(v * 100_000L + q.c) {
                    fixed * side.getOrPut(leadColor[v] * 100_000L + q.c) {
                        // Where it is 100 m past the shared stretch, against where the lead is.
                        var e = 0.0
                        val ahead = if (arc[a] <= arc[b]) 100.0 else -100.0
                        for ((m, x) in listOf(b + 25 to arc[b] + ahead, a - 25 to arc[a] - ahead)) if (m in 0 until n) {
                            val near = maxOf(10.0, minOf(x, ld.len - 10))
                            val o = ld.cut(near - 10, near + 10)
                            val r = ((o.y[1] - o.y[0]) * (s.x[m] - o.x[0]) - (o.x[1] - o.x[0]) * (s.y[m] - o.y[0])) / o.leg(0, 1)
                            if (abs(r) >= 8 && abs(r) > abs(e)) e = r
                        }
                        if (e == 0.0) e = fixed.toDouble()
                        (if (e > 0) fixed else -fixed).also { side[q.c * 100_000L + leadColor[v]] = -it }
                    }
                }
                val here = used.getOrPut(v * 2 + (if (sd > 0) 1 else 0)) { ArrayList() }
                var step = 1
                while (here.any { it.step == step && it.c != q.c && it.s0 < s1 && s0 < it.s1 }) step++
                here += Used(s0, s1, step, q.c)
                // At an end where it goes on alone it eases into its place.
                val before = a > 0 && who[a - 1] < 0; val after = b < n - 1 && who[b + 1] < 0
                val r = minOf(RAMP_M, (s1 - s0) / 2); val ahead = arc[a] <= arc[b]
                val x0 = if (if (ahead) before else after) s0 + r else s0; val x1 = if (if (ahead) after else before) s1 - r else s1
                fun put(from: Double, to: Double, slot: Double) { out += Piece(q.cls, q.c, q.kind, ld.cut(from, to), slot * sd) }
                for (j in 0 until 4) {
                    if (x0 > s0) put(s0 + r * j / 4, s0 + r * (j + 1) / 4, step * (j + 1) / 5.0)
                    if (x1 < s1) put(s1 - r * (j + 1) / 4, s1 - r * j / 4, step * (j + 1) / 5.0)
                }
                if (x1 - x0 > 1) put(x0, x1, step.toDouble())
            }
            for (p in alone) {
                out += Piece(q.cls, q.c, q.kind, p)
                segs.addPath(p, q.c, q.cls, lead.size); lead += p; leadColor += q.c
            }
        }
        return out
    }

    /** A line in meters, growable, with the length up to each point. */
    private class Path(cap: Int) {
        var x = DoubleArray(maxOf(cap, 2)); var y = DoubleArray(x.size); var cum = DoubleArray(x.size); var n = 0
        val len: Double get() = if (n == 0) 0.0 else cum[n - 1]
        fun add(px: Double, py: Double) {
            if (n > 0 && px == x[n - 1] && py == y[n - 1]) return
            if (n == x.size) { x = x.copyOf(n * 2); y = y.copyOf(n * 2); cum = cum.copyOf(n * 2) }
            x[n] = px; y[n] = py; cum[n] = if (n == 0) 0.0 else cum[n - 1] + hypot(px - x[n - 1], py - y[n - 1]); n++
        }
        fun leg(a: Int, b: Int) = hypot(x[b] - x[a], y[b] - y[a])
        /** Cosine of the turn at [b] on the way from [a] to [c]: 1 straight on, -1 back. */
        fun turn(a: Int, b: Int, c: Int) = ((x[b] - x[a]) * (x[c] - x[b]) + (y[b] - y[a]) * (y[c] - y[b])) / (leg(a, b) * leg(b, c)).coerceAtLeast(1e-9)
        fun set(keep: List<Int>) { val ox = x.copyOf(n); val oy = y.copyOf(n); n = 0; for (k in keep) add(ox[k], oy[k]) }
        private fun seg(s: Double): Int { val i = java.util.Arrays.binarySearch(cum, 0, n, s); return (if (i >= 0) i else -i - 1).coerceIn(1, n - 1) }
        /** Adds the point [s] meters along this line to [to]. */
        fun at(s: Double, to: Path) {
            val i = seg(s); val d = cum[i] - cum[i - 1]; val t = if (d == 0.0) 0.0 else ((s - cum[i - 1]) / d).coerceIn(0.0, 1.0)
            to.add(x[i - 1] + t * (x[i] - x[i - 1]), y[i - 1] + t * (y[i] - y[i - 1]))
        }
        fun cut(s0: Double, s1: Double): Path {
            val p = Path(8); at(s0, p)
            var i = seg(s0); while (i < n && cum[i] < s1 - 0.5) { if (cum[i] > s0 + 0.5) p.add(x[i], y[i]); i++ }
            at(s1, p); return p
        }
    }

    /** Points every [STEP_M] along [p], its own points included. */
    private fun sample(p: Path): Path {
        val o = Path((p.len / STEP_M).toInt() + p.n + 2)
        for (k in 0 until p.n) {
            if (k > 0) { val m = ((p.cum[k] - p.cum[k - 1]) / STEP_M).toInt(); for (j in 1 until m) o.add(p.x[k - 1] + (p.x[k] - p.x[k - 1]) * j / m, p.y[k - 1] + (p.y[k] - p.y[k - 1]) * j / m) }
            o.add(p.x[k], p.y[k])
        }
        return o
    }

    /** Points [from] to [to] of [s] without the ones on a straight stretch. */
    private fun slim(s: Path, from: Int, to: Int): Path {
        val o = Path(16); o.add(s.x[from], s.y[from])
        for (i in from + 1 until to) {
            val ax = o.x[o.n - 1]; val ay = o.y[o.n - 1]; val cx = s.x[i + 1] - ax; val cy = s.y[i + 1] - ay
            if (abs((s.x[i] - ax) * cy - (s.y[i] - ay) * cx) > 0.02 * maxOf(1.0, hypot(cx, cy))) o.add(s.x[i], s.y[i])
        }
        o.add(s.x[to], s.y[to]); return o
    }

    /** Takes out the points where a line turns back on itself for a few meters. */
    private fun straighten(p: Path) {
        val keep = ArrayList<Int>(p.n)
        for (i in 0 until p.n) {
            while (keep.size >= 2) {
                val b = keep.last()
                if (minOf(p.leg(keep[keep.size - 2], b), p.leg(b, i)) >= SPUR_M || p.turn(keep[keep.size - 2], b, i) >= -0.3) break
                keep.removeAt(keep.size - 1)
            }
            keep += i
        }
        p.set(keep)
    }

    /** [straighten], and the side step to a platform at either end of a shape goes. */
    private fun tidy(p: Path) {
        straighten(p)
        if (p.n > 2 && p.leg(0, 1) < 30 && p.turn(0, 1, 2) < 0.5) p.set((1 until p.n).toList())
        if (p.n > 2 && p.leg(p.n - 2, p.n - 1) < 30 && p.turn(p.n - 3, p.n - 2, p.n - 1) < 0.5) p.n--
    }

    private inline fun runs(n: Int, v: (Int) -> Int, f: (Int, Int, Int) -> Unit) {
        var a = 0
        while (a < n) { val w = v(a); var b = a; while (b + 1 < n && v(b + 1) == w) b++; f(a, b, w); a = b + 1 }
    }

    private class Seg(val ax: Double, val ay: Double, val dx: Double, val dy: Double, val s0: Double, val c: Int, val cls: Int, val own: Int) {
        val len = hypot(dx, dy)
        fun t(px: Double, py: Double) = if (len == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / (len * len)).coerceIn(0.0, 1.0)
        fun dist(px: Double, py: Double): Double { val t = t(px, py); return hypot(px - ax - t * dx, py - ay - t * dy) }
    }

    /** The drawn segments in a sparse grid ([Grid]): one entry per cell under samples half a cell apart, read as a 3 by 3 block. */
    private class Segs(private val cellM: Double) {
        val grid = Grid()
        val all = ArrayList<Seg>()
        fun cell(x: Double, y: Double, i: Int = 0, j: Int = 0) = (floor(x / cellM).toLong() + i) * 4_000_037L + floor(y / cellM).toLong() + j
        fun addPath(p: Path, color: Int, cls: Int, own: Int) {
            for (i in 1 until p.n) {
                val g = Seg(p.x[i - 1], p.y[i - 1], p.x[i] - p.x[i - 1], p.y[i] - p.y[i - 1], p.cum[i - 1], color, cls, own)
                val steps = maxOf(1, ceil(g.len / (cellM / 2)).toInt())
                for (k in 0..steps) grid.add(cell(g.ax + g.dx * k / steps, g.ay + g.dy * k / steps), all.size)
                all += g
            }
        }
        inline fun near(px: Double, py: Double, f: (Seg) -> Unit) {
            for (i in -1..1) for (j in -1..1) {
                var e = grid.head(cell(px, py, i, j))
                while (e >= 0) { f(all[grid.seg[e]]); e = grid.next[e] }
            }
        }
    }

    /** Open-addressing cell table (key to the head of a linked list of segment ids kept in two int arrays): no boxed keys, no per-cell objects. */
    private class Grid {
        private var keys = LongArray(1 shl 12) { EMPTY }
        private var heads = IntArray(1 shl 12)
        private var used = 0
        var seg = IntArray(1 shl 12); var next = IntArray(1 shl 12); var entries = 0

        private fun slot(k: Long): Int {
            val mask = keys.size - 1
            var h = ((k * -7046029254386353131L) ushr 40).toInt() and mask
            while (keys[h] != EMPTY && keys[h] != k) h = (h + 1) and mask
            return h
        }
        fun head(k: Long): Int { val h = slot(k); return if (keys[h] == EMPTY) -1 else heads[h] }
        fun add(k: Long, s: Int) {
            var h = slot(k)
            if (keys[h] == EMPTY) {
                if ((used + 1) * 2 > keys.size) { grow(); h = slot(k) }
                keys[h] = k; heads[h] = -1; used++
            } else if (seg[heads[h]] == s) return // the same segment's neighboring sample already entered this cell
            if (entries == seg.size) { seg = seg.copyOf(entries * 2); next = next.copyOf(entries * 2) }
            seg[entries] = s; next[entries] = heads[h]; heads[h] = entries++
        }
        private fun grow() {
            val ok = keys; val oh = heads
            keys = LongArray(ok.size * 2) { EMPTY }; heads = IntArray(ok.size * 2)
            for (i in ok.indices) if (ok[i] != EMPTY) { val h = slot(ok[i]); keys[h] = ok[i]; heads[h] = oh[i] }
        }
    }
    private const val EMPTY = Long.MIN_VALUE
}
