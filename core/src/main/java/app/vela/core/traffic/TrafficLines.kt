package app.vela.core.traffic

import app.vela.core.util.MvtLines
import app.vela.core.util.MvtWriter
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cosh
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Match the bands in [TrafficPicture] to the map's road geometry and cut where colors change.
 *  This lets the map scale line widths continuously across zoom levels. */
object TrafficLines {
    const val LAYER = "traffic"
    const val LEVEL = "level"
    /** 0 motorway to 5 street. */
    const val RANK = "rank"
    /** The side of the road's line the traffic runs on: 1 right, -1 left, 0 on the line. */
    const val SIDE = "side"
    /** 1 for a carriageway of its own, 0 for one direction of a two-way road. */
    const val ONE_WAY = "one"

    /** 0 for a road the level above has traffic on too; else the road is new with this tile's zoom, 1
     *  on an even zoom and 2 on an odd one. The map brings the new ones in gently ([isNew]). */
    const val NEW = "new"

    private val RANKS = mapOf("motorway" to 0, "trunk" to 1, "primary" to 2, "secondary" to 3, "tertiary" to 4, "minor" to 5)
    /** The lowest tile zoom each rank is in. The map draws each in from nothing at that zoom. */
    val FROM = intArrayOf(5, 5, 8, 10, 12, 14)

    private const val STEP = 4f
    /** Bands wider than this are motorways', which nothing below a trunk road or a ramp takes. */
    private const val WIDE = 13
    /** A longer run across the road is a band crossing it. */
    private const val CROSSING = 27
    private const val GAP = 9
    /** Bands run together where big roads meet, too wide to tell apart. There a big road takes the
     *  color under its line, over at most this many points. */
    private const val MERGED = 60
    private const val SHORT = 4
    /** Points a line goes on for past the tile's edge, and looks back for its color inside it. */
    private const val SPILL = 6
    private const val SPILL_IN = 4
    /** Ramps come in with this zoom's tiles: below it they lie under their roads' bands. */
    const val RAMPS_FROM = 13
    /** Reject a ramp if too little of it has a band of its own. */
    private const val RAMP_SHARE = 0.5f

    class Road(val rank: Int, val ramp: Boolean, val oneWay: Boolean, val x: FloatArray, val y: FloatArray)
    class Piece(val level: Int, val rank: Int, val side: Int, val oneWay: Boolean, val x: FloatArray, val y: FloatArray)

    /** Roads of [z]/[x]/[y] in picture pixels, from the map tile at [roadZ] that contains it. */
    fun roads(raw: ByteArray, z: Int, x: Int, y: Int, roadZ: Int, size: Int): List<Road> = roads(ways(raw), z, x, y, roadZ, size)

    /** The roads of a map tile that can have traffic, as the tile has them. Worth keeping: up to four
     *  traffic tiles are cut from one map tile. */
    fun ways(raw: ByteArray): List<MvtLines.Raw> = MvtLines.decodeRaw(raw, "transportation") { it["class"] in RANKS }

    fun roads(ways: List<MvtLines.Raw>, z: Int, x: Int, y: Int, roadZ: Int, size: Int): List<Road> {
        val up = z - roadZ
        val scale = 1 shl up
        val ox = x and (scale - 1)
        val oy = y and (scale - 1)
        val pad = size / 32f
        val out = ArrayList<Road>()
        for (l in ways) {
            val rank = RANKS[l.props["class"]] ?: continue
            val ramp = l.props["ramp"] == "1"
            if (z < FROM[rank] || (ramp && z < RAMPS_FROM)) continue
            val dir = l.props["oneway"]?.toIntOrNull() ?: 0
            val n = l.xy.size / 2
            val px = FloatArray(n); val py = FloatArray(n)
            for (i in 0 until n) {
                val j = if (dir < 0) n - 1 - i else i
                px[i] = (l.xy[2 * j].toFloat() / l.extent * scale - ox) * size
                py[i] = (l.xy[2 * j + 1].toFloat() / l.extent * scale - oy) * size
            }
            fun overlaps(v: FloatArray, i: Int) = maxOf(v[i], v[i - 1]) >= -pad && minOf(v[i], v[i - 1]) <= size + pad
            if ((1 until n).any { overlaps(px, it) && overlaps(py, it) }) out += Road(rank, ramp, dir != 0, px, py)
        }
        return join(out)
    }

    /** Joins roads of one kind that meet end to end with no third one there. Shorter ones read badly:
     *  a stretch hidden under a bridge, or one block long, needs its neighbors. */
    internal fun join(roads: List<Road>): List<Road> {
        fun Road.end(last: Boolean): Long {
            val i = if (last) x.lastIndex else 0
            return ((x[i] * 4).roundToInt().toLong() shl 32) or ((y[i] * 4).roundToInt().toLong() and 0xffffffffL)
        }
        val ends = HashMap<Long, ArrayList<Int>>()
        roads.forEachIndexed { i, r ->
            ends.getOrPut(r.end(false)) { ArrayList(2) } += i
            ends.getOrPut(r.end(true)) { ArrayList(2) } += i
        }
        val used = BooleanArray(roads.size)
        // The only continuation at this end, reversing a two-way road when necessary.
        fun next(i: Int, end: Long, ahead: Boolean): Pair<Int, Boolean>? {
            val there = ends[end] ?: return null
            if (there.size != 2) return null
            val j = if (there[0] == i) there[1] else there[0]
            val a = roads[i]; val b = roads[j]
            if (j == i || used[j] || a.rank != b.rank || a.ramp != b.ramp || a.oneWay != b.oneWay) return null
            val turned = (b.end(false) == end) != ahead
            return if (turned && b.oneWay) null else j to turned
        }
        val out = ArrayList<Road>()
        val parts = ArrayDeque<Pair<Int, Boolean>>()
        for (i in roads.indices) {
            if (used[i]) continue
            used[i] = true
            parts.clear()
            val seed = i to false
            parts += seed
            fun extend(ahead: Boolean) {
                var at = seed
                while (true) {
                    val end = roads[at.first].end(ahead != at.second)
                    at = next(at.first, end, ahead) ?: break
                    used[at.first] = true
                    if (ahead) parts.addLast(at) else parts.addFirst(at)
                }
            }
            extend(true)
            extend(false)
            if (parts.size == 1) { out += roads[i]; continue }
            val n = 1 + parts.sumOf { roads[it.first].x.lastIndex }
            val px = FloatArray(n); val py = FloatArray(n)
            var k = 0
            parts.forEachIndexed { p, (j, flip) ->
                val r = roads[j]
                for (q in r.x.indices) {
                    if (p > 0 && q == 0) continue
                    val s = if (flip) r.x.size - 1 - q else q
                    px[k] = r.x[s]; py[k] = r.y[s]; k++
                }
            }
            out += Road(roads[i].rank, roads[i].ramp, roads[i].oneWay, px, py)
        }
        return out
    }

    /** In doubles, as exact as `hypot` for these and many times as fast. */
    private fun long(dx: Float, dy: Float): Float = sqrt(dx.toDouble() * dx + dy.toDouble() * dy).toFloat()

    /** The nearest whole number, halves up, for [v] over -1024. */
    private fun near(v: Float): Int = (v.toDouble() + 1024.5).toInt() - 1024

    /** Points [STEP] apart along a road, with the direction there. */
    private class Walk(r: Road) {
        val at: FloatArray // distance of each vertex
        val n: Int
        val x: FloatArray; val y: FloatArray; val dx: FloatArray; val dy: FloatArray
        val step: Float
        init {
            at = FloatArray(r.x.size)
            for (i in 1 until at.size) at[i] = at[i - 1] + long(r.x[i] - r.x[i - 1], r.y[i] - r.y[i - 1])
            val len = at.last()
            n = maxOf(2, (len / STEP).roundToInt() + 1)
            step = len / (n - 1)
            x = FloatArray(n); y = FloatArray(n); dx = FloatArray(n); dy = FloatArray(n)
            var s = 1
            for (i in 0 until n) {
                val d = i * step
                while (s < at.size - 1 && at[s] < d) s++
                val seg = (at[s] - at[s - 1]).coerceAtLeast(1e-3f)
                val f = ((d - at[s - 1]) / seg).coerceIn(0f, 1f)
                x[i] = r.x[s - 1] + (r.x[s] - r.x[s - 1]) * f
                y[i] = r.y[s - 1] + (r.y[s] - r.y[s - 1]) * f
                dx[i] = (r.x[s] - r.x[s - 1]) / seg; dy[i] = (r.y[s] - r.y[s - 1]) / seg
            }
        }
    }

    /** Bands at sample k occupy first[k] until first[k+1]. A positive offset is right of the road. */
    private class Bands(points: Int) {
        val first = IntArray(points + 1)
        /** The point lies outside the picture. */
        val out = BooleanArray(points)
        var mid = FloatArray(1024); var wide = BooleanArray(1024); var level = ByteArray(1024)
        var n = 0
        private var points = 0

        fun outside() { out[points] = true; next() }
        fun next() { first[++points] = n }

        /** Nearest band of a width this road can carry, or -1. */
        fun closest(k: Int, wideRoad: Boolean, shift: Float = 0f): Int {
            var best = -1
            for (j in first[k] until first[k + 1]) {
                if (!wideRoad && wide[j]) continue
                if (best < 0 || abs(mid[j] - shift) < abs(mid[best] - shift)) best = j
            }
            return best
        }

        /** Looks across the road at a point of it, [reach] to each side. */
        fun look(p: TrafficPicture, x: Float, y: Float, dx: Float, dy: Float, reach: Int) {
            if (n + MAX > mid.size) { mid = mid.copyOf(n * 2); wide = wide.copyOf(n * 2); level = level.copyOf(n * 2) }
            val most = n + MAX
            // Sample beyond the reach to measure the full width of a band at the limit.
            val far = reach + 8
            val w = p.width
            val code = p.code
            val x0 = near(x + dy * far); val y0 = near(y - dx * far); val x1 = near(x - dy * far); val y1 = near(y + dx * far)
            val inside = minOf(x0, x1) > 0 && maxOf(x0, x1) < w - 1 && minOf(y0, y1) > 0 && maxOf(y0, y1) < w - 1
            var start = 0; var now = 0
            for (d in -far..far + 1) {
                val c = when {
                    d > far -> 0
                    inside -> code[near(y + dx * d) * w + near(x - dy * d)].toInt()
                    else -> p.at(near(x - dy * d), near(y + dx * d))
                }
                val core = if (c in 1..4) c else 0
                if (core == now) continue
                if (now != 0 && d - start <= CROSSING && n < most) {
                    mid[n] = (start + d - 1) / 2f; wide[n] = d - start > WIDE; level[n] = now.toByte(); n++
                }
                now = core; start = d
            }
        }
        companion object { const val MAX = 6 }
    }

    /** Where a tile's row is, meters a pixel. */
    private fun metersPerPixel(z: Int, y: Int, size: Int): Float {
        val my = PI * (1 - 2 * (y + 0.5) / (1 shl z))
        return (40_075_017.0 / cosh(my) / (1 shl z) / size).toFloat()
    }

    fun match(roads: List<Road>, p: TrafficPicture, z: Int, y: Int, mask: TrafficMask = p.mask()): List<Piece> {
        val size = p.width
        // Google's roads and OpenStreetMap's lie up to about 5 m apart.
        val apart = (5f / metersPerPixel(z, y, size)).coerceIn(1.5f, 9f)
        val walks = roads.map { Walk(it) }
        // Most points have no traffic in sight, and one look at the mask tells which.
        fun reach(big: Boolean) = (if (big) 14 else 10) + apart.roundToInt()
        fun sight(big: Boolean) = mask.grown((reach(big) + 8 + TrafficMask.CELL - 1) / TrafficMask.CELL)
        val far = sight(true); val narrow = sight(false)
        val from = IntArray(roads.size + 1) // each road's first point
        for (i in roads.indices) from[i + 1] = from[i] + walks[i].n
        val seen = Bands(from[roads.size])
        val any = BooleanArray(roads.size)
        roads.forEachIndexed { i, r ->
            val reach = reach(r.rank <= 1)
            val w = walks[i]
            val busy = if (r.rank <= 1) far else narrow
            val before = seen.n
            for (k in 0 until w.n) {
                if (w.x[k] < -STEP || w.y[k] < -STEP || w.x[k] > size + STEP || w.y[k] > size + STEP) { seen.outside(); continue }
                if (busy.at(w.x[k], w.y[k])) seen.look(p, w.x[k], w.y[k], w.dx[k], w.dy[k], reach)
                seen.next()
            }
            any[i] = seen.n > before
        }
        val near = Near(roads, size)
        val mids = seen.mid; val wides = seen.wide; val levels = seen.level; val first = seen.first
        // A band this wide belongs to a big road.
        fun all(r: Road) = r.rank <= 1 || r.ramp
        // How far to the side the picture draws a carriageway of its own: the usual distance in this
        // tile, for the big roads and for the rest. Its sign is the side the country drives on.
        val shift = FloatArray(2)
        for (g in 0..1) {
            var sides = FloatArray(256); var count = 0
            roads.forEachIndexed { i, r ->
                if (!any[i] || !r.oneWay || (r.rank <= 1) != (g == 0)) return@forEachIndexed
                val wide = all(r)
                for (k in from[i] until from[i + 1]) {
                    val best = seen.closest(k, wide)
                    if (best < 0 || abs(mids[best]) > 12f) continue
                    if (count == sides.size) sides = sides.copyOf(count * 2)
                    sides[count++] = mids[best]
                }
            }
            if (count >= 12) { sides.sort(0, count); shift[g] = sides[count / 2] }
        }
        val out = ArrayList<Piece>()
        roads.forEachIndexed { i, r ->
            // No band, and no big road's color under the line either.
            if (!any[i] && (r.rank > 1 || r.ramp)) return@forEachIndexed
            val w = walks[i]
            val at = from[i]
            val wide = all(r)
            if (r.oneWay) {
                val s = shift[if (r.rank <= 1) 0 else 1]
                val tol = apart + 4f
                val mid = FloatArray(w.n) { Float.NaN }
                val lvl = IntArray(w.n)
                for (k in 0 until w.n) {
                    val best = seen.closest(at + k, wide, s)
                    if (best < 0) continue
                    val m = mids[best]
                    if (abs(m - s) > tol) continue
                    if (near.closer(w.x[k] - w.dy[k] * m, w.y[k] + w.dx[k] * m, w.dx[k], w.dy[k], i, abs(m - s), shift)) continue
                    mid[k] = m; lvl[k] = levels[best].toInt()
                }
                val side = if (s > 1.2f) 1 else if (s < -1.2f) -1 else 0
                emit(r, w, spill(settle(mid, lvl, w.step, under(p, r, w, s)), seen.out, at), side, out)
            } else {
                val left = FloatArray(w.n) { Float.NaN }; val right = FloatArray(w.n) { Float.NaN }
                val ll = IntArray(w.n); val rl = IntArray(w.n)
                for (k in 0 until w.n) {
                    val lo = first[at + k]; val hi = first[at + k + 1]
                    if (lo == hi) continue
                    // The two directions are a pair with the road between them.
                    var a = -1; var c = -1; var off = Float.MAX_VALUE
                    for (m in lo until hi) for (q in m + 1 until hi) {
                        val gap = mids[q] - mids[m]
                        val o = abs(mids[q] + mids[m]) / 2
                        if (gap in 3f..24f && (wide || !wides[m] && !wides[q]) && o < off) { off = o; a = m; c = q }
                    }
                    fun taken(j: Int) = near.closer(w.x[k] - w.dy[k] * mids[j], w.y[k] + w.dx[k] * mids[j], w.dx[k], w.dy[k], i, abs(abs(mids[j]) - 4f), shift)
                    if (a >= 0 && off <= apart + 1.5f) {
                        if (!taken(a)) { left[k] = mids[a]; ll[k] = levels[a].toInt() }
                        if (!taken(c)) { right[k] = mids[c]; rl[k] = levels[c].toInt() }
                        continue
                    }
                    val one = seen.closest(at + k, wide)
                    if (one < 0 || abs(mids[one]) > apart + 6f || taken(one)) continue
                    val m = mids[one]
                    if (m <= 1.5f) { left[k] = m; ll[k] = levels[one].toInt() }
                    if (m >= -1.5f) { right[k] = m; rl[k] = levels[one].toInt() }
                }
                emit(r, w, spill(settle(right, rl, w.step, under(p, r, w, 4f)), seen.out, at), 1, out)
                emit(r, w, spill(settle(left, ll, w.step, under(p, r, w, -4f)), seen.out, at), -1, out)
            }
        }
        return out
    }

    /** The color under a big road's own line, [off] to its side; null for the rest. */
    private fun under(p: TrafficPicture, r: Road, w: Walk, off: Float): IntArray? {
        if (r.rank > 1 || r.ramp) return null
        return IntArray(w.n) { k ->
            val c = p.at((w.x[k] - w.dy[k] * off).roundToInt(), (w.y[k] + w.dx[k] * off).roundToInt())
            if (c > 0) c and 7 else 0
        }
    }

    /** Keeps the points where the band runs along the road, bridges short stretches where another
     *  road's band or a sign covers it, and drops scraps. */
    internal fun settle(mid: FloatArray, level: IntArray, step: Float, under: IntArray? = null): IntArray {
        val n = mid.size
        val out = IntArray(n)
        val most = 0.4f * step.coerceAtLeast(1f) + 0.6f
        // One close pair validates both endpoints. A missing band has a NaN midpoint.
        for (i in 1 until n) if (abs(mid[i] - mid[i - 1]) <= most) {
            out[i - 1] = level[i - 1]
            out[i] = level[i]
        }
        // Scraps first, or two of them would be bridged into a line.
        var i = 0
        while (i < n) {
            if (out[i] == 0) { i++; continue }
            var j = i
            while (j < n && out[j] != 0) j++
            if (j - i < minOf(SHORT, (n + 1) / 2)) out.fill(0, i, j)
            i = j
        }
        i = 0
        while (i < n) {
            if (out[i] != 0) { i++; continue }
            var j = i
            while (j < n && out[j] == 0) j++
            val open = i == 0 || j == n
            if (under != null && j - i in 2..MERGED && (i until j).count { under[it] != 0 } * 10 >= (j - i) * 9) {
                for (k in i until j) out[k] = if (under[k] != 0) under[k] else if (k > 0) out[k - 1] else 0
            } else if ((i > 0 || j < n) && j - i <= (if (open) GAP / 2 else GAP)) {
                val before = if (i > 0) out[i - 1] else out[j]
                val after = if (j < n) out[j] else before
                for (k in i until j) out[k] = if (k - i < (j - i + 1) / 2) before else after
            }
            i = j
        }
        return out
    }

    /** Runs a line on past the tile's edge, where there is no picture ([out], from [at] on), with the
     *  color it leaves the tile with. The map cuts it off there; a line that ends at the edge ends
     *  square to itself and leaves a notch. */
    private fun spill(level: IntArray, out: BooleanArray, at: Int): IntArray {
        val n = level.size
        fun from(edge: Int, step: Int) {
            // The last points inside look across the edge too and may have found nothing.
            var last = edge
            while (last in 0 until n && !out[at + last] && level[last] == 0 && abs(last - edge) < SPILL_IN) last -= step
            if (last !in 0 until n || out[at + last] || level[last] == 0) return
            var k = last + step
            while (k in 0 until n && abs(k - edge) <= SPILL && (out[at + k] || level[k] == 0)) { level[k] = level[last]; k += step }
        }
        for (k in 1 until n) {
            if (out[at + k] && !out[at + k - 1]) from(k - 1, 1)
            if (!out[at + k] && out[at + k - 1]) from(k, -1)
        }
        return level
    }

    private fun emit(r: Road, w: Walk, level: IntArray, side: Int, out: MutableList<Piece>) {
        if (r.ramp && level.count { it != 0 } < w.n * RAMP_SHARE) return
        var i = 0
        while (i < w.n) {
            val l = level[i]
            var j = i
            while (j + 1 < w.n && level[j + 1] == l) j++
            if (l != 0) {
                val from = if (i == 0) 0f else (i - 0.5f) * w.step
                val to = if (j == w.n - 1) w.at.last() else (j + 0.5f) * w.step
                cut(r, w.at, from, to)?.let { (x, y) -> out += Piece(l, r.rank + if (r.ramp) 1 else 0, side, r.oneWay, x, y) }
            }
            i = j + 1
        }
    }

    private fun cut(r: Road, at: FloatArray, from: Float, to: Float): Pair<FloatArray, FloatArray>? {
        if (to - from < 0.5f) return null
        var first = 1
        while (first < at.lastIndex && at[first] <= from) first++
        var last = first
        while (last < at.lastIndex && at[last] < to) last++
        fun fraction(d: Float, i: Int) = ((d - at[i - 1]) / (at[i] - at[i - 1]).coerceAtLeast(1e-3f)).coerceIn(0f, 1f)
        val a = fraction(from, first); val b = fraction(to, last)
        fun slice(v: FloatArray) = FloatArray(last - first + 2).also {
            it[0] = v[first - 1] + (v[first] - v[first - 1]) * a
            v.copyInto(it, 1, first, last)
            it[it.lastIndex] = v[last - 1] + (v[last] - v[last - 1]) * b
        }
        return slice(r.x) to slice(r.y)
    }

    /** Which road a band belongs to where several run side by side. The roads' segments, listed by the
     *  square of the tile they run through; those past the tile's edge are out of every band's reach. */
    private class Near(roads: List<Road>, size: Int) {
        private val side = (size / CELL).toInt() + 5
        private val head = IntArray(side * side) { -1 }
        private var next = IntArray(4096); private var seg = IntArray(4096); private var n = 0

        private val rank: IntArray; private val oneWay: BooleanArray; private val road: IntArray
        private val x0: FloatArray; private val y0: FloatArray; private val sx: FloatArray; private val sy: FloatArray; private val len: FloatArray

        /** A square's row or column; the edge's neighbors on both sides are 0 and up. */
        private fun cell(v: Float) = (v / CELL).toInt() + 2

        init {
            val total = roads.sumOf { it.x.size - 1 }
            rank = IntArray(roads.size) { roads[it].rank }; oneWay = BooleanArray(roads.size) { roads[it].oneWay }
            road = IntArray(total); x0 = FloatArray(total); y0 = FloatArray(total); sx = FloatArray(total); sy = FloatArray(total); len = FloatArray(total)
            var g = 0
            val low = -2 * CELL; val high = size + 2 * CELL
            roads.forEachIndexed { i, r ->
                for (s in 1 until r.x.size) {
                    val ax = r.x[s - 1]; val ay = r.y[s - 1]
                    val dx = r.x[s] - ax; val dy = r.y[s] - ay
                    road[g] = i; x0[g] = ax; y0[g] = ay; sx[g] = dx; sy[g] = dy
                    val l = long(dx, dy); len[g] = l
                    // A segment this short is nobody's neighbor (see closer).
                    if (l >= 0.5f && maxOf(ax, r.x[s]) >= low && minOf(ax, r.x[s]) <= high && maxOf(ay, r.y[s]) >= low && minOf(ay, r.y[s]) <= high) {
                        val steps = (l / (CELL / 2)).toInt() + 1
                        var last = -1
                        for (k in 0..steps) {
                            val cx = cell(ax + dx * k / steps); val cy = cell(ay + dy * k / steps)
                            if (cx !in 0 until side || cy !in 0 until side) continue
                            val c = cx * side + cy
                            if (c == last) continue
                            last = c
                            if (n == next.size) { next = next.copyOf(n * 2); seg = seg.copyOf(n * 2) }
                            seg[n] = g; next[n] = head[c]; head[c] = n++
                        }
                    }
                    g++
                }
            }
        }

        /** Whether another road running the same way fits the band at ([x], [y]) better than road
         *  [own], which it fits to within [cost]. */
        fun closer(x: Float, y: Float, dx: Float, dy: Float, own: Int, cost: Float, shift: FloatArray): Boolean {
            if (cost < 1.5f) return false
            val cx = cell(x); val cy = cell(y)
            val most = rank[own] + 1
            for (a in maxOf(0, cx - 1)..minOf(side - 1, cx + 1)) for (b in maxOf(0, cy - 1)..minOf(side - 1, cy + 1)) {
                var k = head[a * side + b]
                while (k >= 0) {
                    val g = seg[k]
                    k = next[k]
                    val i = road[g]
                    if (i == own || rank[i] > most) continue
                    val l = len[g]; val sx = sx[g]; val sy = sy[g]
                    if (abs(sx * dx + sy * dy) / l < 0.9f) continue
                    val t = ((x - x0[g]) * sx + (y - y0[g]) * sy) / (l * l)
                    if (t < 0f || t > 1f) continue
                    // Right of that road positive, as a band's middle is.
                    val d = ((y - y0[g]) * sx - (x - x0[g]) * sy) / l
                    val fit = if (oneWay[i]) abs(d - shift[if (rank[i] <= 1) 0 else 1]) else abs(abs(d) - 4f)
                    if (fit + 1f < cost) return true
                }
            }
            return false
        }

        companion object { const val CELL = 24f }
    }

    /** Whether the tile above shows no traffic where [q] runs. [above] is that tile's mask, grown a
     *  little for the bands lying beside their road, [right] and [down] the quarter of it this tile fills, 0 or 1, [size] this tile's width in pixels. */
    fun isNew(q: Piece, above: TrafficMask, right: Int, down: Int, size: Int): Boolean {
        var seen = 0; var all = 0
        for (i in 1 until q.x.size) {
            val dx = q.x[i] - q.x[i - 1]; val dy = q.y[i] - q.y[i - 1]
            val n = (long(dx, dy) / 16f).toInt() + 1
            for (k in 0 until n) {
                val f = (k + 0.5f) / n
                val x = q.x[i - 1] + dx * f; val y = q.y[i - 1] + dy * f
                if (x < 0 || y < 0 || x > size || y > size) continue
                all++
                if (above.at((x + right * size) / 2, (y + down * size) / 2)) seen++
            }
        }
        return all > 0 && seen * 2 < all
    }

    /** The pieces as a map tile, [new] the value of [NEW] for each. */
    fun write(pieces: List<Piece>, size: Int, to: MvtWriter = MvtWriter(), new: (Piece) -> Int = { 0 }): MvtWriter {
        val k = MvtWriter.EXTENT.toFloat() / size
        val props = linkedMapOf<String, Int>()
        for (q in pieces) {
            val xy = IntArray(q.x.size * 2)
            for (i in q.x.indices) { xy[2 * i] = (q.x[i] * k).roundToInt(); xy[2 * i + 1] = (q.y[i] * k).roundToInt() }
            props[LEVEL] = q.level
            props[RANK] = q.rank
            props[SIDE] = q.side
            props[ONE_WAY] = if (q.oneWay) 1 else 0
            props[NEW] = new(q)
            to.line(LAYER, xy, props)
        }
        return to
    }
}
