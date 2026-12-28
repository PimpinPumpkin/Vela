package app.vela.core.roadsurface

/**
 * Grid-based geometry for the road surface: an exact squared Euclidean distance transform (Felzenszwalb and
 * Huttenlocher), a marching-squares contour that returns closed rings, and ring helpers. No Android.
 * Morphology on a distance field (dilate = threshold, erode = distance to the complement) replaces polygon
 * union and offsetting, which would need a clipper.
 */
internal object Edt {
    /** Stands for "no seed in this line"; large but small enough that float sums stay finite. */
    const val INF = 1e10f

    /** [a] holds 0 at seeds and [INF] elsewhere on a [w] x [h] grid; on return it holds the squared distance, in cells, to the nearest seed. */
    fun squared(a: FloatArray, w: Int, h: Int) {
        val n = maxOf(w, h)
        val g = FloatArray(n); val d = FloatArray(n); val v = IntArray(n); val z = FloatArray(n + 1)
        for (x in 0 until w) {
            for (y in 0 until h) g[y] = a[y * w + x]
            line(g, d, v, z, h)
            for (y in 0 until h) a[y * w + x] = d[y]
        }
        for (y in 0 until h) {
            val o = y * w
            for (x in 0 until w) g[x] = a[o + x]
            line(g, d, v, z, w)
            for (x in 0 until w) a[o + x] = d[x]
        }
    }

    private fun line(f: FloatArray, d: FloatArray, v: IntArray, z: FloatArray, n: Int) {
        var k = 0
        v[0] = 0; z[0] = Float.NEGATIVE_INFINITY; z[1] = Float.POSITIVE_INFINITY
        for (q in 1 until n) {
            var s: Float
            while (true) {
                val p = v[k]
                s = ((f[q] + q.toFloat() * q) - (f[p] + p.toFloat() * p)) / (2f * q - 2f * p)
                if (s <= z[k]) k-- else break
            }
            k++
            v[k] = q; z[k] = s; z[k + 1] = Float.POSITIVE_INFINITY
        }
        k = 0
        for (q in 0 until n) {
            while (z[k + 1] < q) k++
            val dq = (q - v[k]).toFloat()
            d[q] = dq * dq + f[v[k]]
        }
    }
}

/** Open-addressing int to int map for the contour's edge chaining. */
internal class IntMap(initial: Int = 1 shl 14) {
    private var keys = IntArray(initial) { -1 }
    private var vals = IntArray(initial)
    private var size = 0

    private fun slot(k: Int, mask: Int): Int { var i = (k * -1640531535) ushr 7 and mask; while (true) { val kk = keys[i]; if (kk == -1 || kk == k) return i; i = (i + 1) and mask } }

    fun put(k: Int, v: Int) {
        if (size * 2 >= keys.size) grow()
        val i = slot(k, keys.size - 1)
        if (keys[i] == -1) { keys[i] = k; size++ }
        vals[i] = v
    }

    /** The value for [k], or -1. */
    fun get(k: Int): Int { val i = slot(k, keys.size - 1); return if (keys[i] == k) vals[i] else -1 }
    fun clear(k: Int) { val i = slot(k, keys.size - 1); if (keys[i] == k) vals[i] = -1 }
    fun forEachKey(f: (Int) -> Unit) { for (kk in keys) if (kk != -1) f(kk) }

    private fun grow() {
        val ok = keys; val ov = vals
        keys = IntArray(ok.size * 2) { -1 }; vals = IntArray(ok.size * 2); size = 0
        for (i in ok.indices) if (ok[i] != -1) put(ok[i], ov[i])
    }
}

/** Marching squares over a [w] x [h] field whose vertices are the cell centers; inside is value > 0. */
internal class Contour(private val v: FloatArray, private val w: Int, private val h: Int) {
    private fun at(i: Int, j: Int): Float = if (i < 0 || j < 0 || i >= w || j >= h) OUTSIDE else v[j * w + i]
    private fun hEdge(i: Int, j: Int) = 2 * ((j + 1) * (w + 2) + (i + 1))
    private fun vEdge(i: Int, j: Int) = hEdge(i, j) + 1

    /**
     * Closed rings in meters, interleaved x,y, with the inside on the left: outer rings run counter-clockwise (positive
     * area), holes clockwise. The grid's vertex (i, j) sits at (x0 + (i + 0.5) c, y0 + (j + 0.5) c). Anything touching the
     * grid edge is closed along it.
     */
    fun rings(x0: Double, y0: Double, c: Double): List<DoubleArray> {
        val next = IntMap()
        fun seg(a: Int, b: Int) = next.put(a, b)
        for (j in -1 until h) for (i in -1 until w) {
            val a = at(i, j); val b = at(i + 1, j); val cc = at(i + 1, j + 1); val d = at(i, j + 1)
            var m = 0
            if (a > 0f) m = m or 1
            if (b > 0f) m = m or 2
            if (cc > 0f) m = m or 4
            if (d > 0f) m = m or 8
            if (m == 0 || m == 15) continue
            val bo = hEdge(i, j); val to = hEdge(i, j + 1); val le = vEdge(i, j); val ri = vEdge(i + 1, j)
            when (m) {
                1 -> seg(bo, le)
                2 -> seg(ri, bo)
                3 -> seg(ri, le)
                4 -> seg(to, ri)
                5 -> if ((a + b + cc + d) > 0f) { seg(bo, ri); seg(to, le) } else { seg(bo, le); seg(to, ri) }
                6 -> seg(to, bo)
                7 -> seg(to, le)
                8 -> seg(le, to)
                9 -> seg(bo, to)
                10 -> if ((a + b + cc + d) > 0f) { seg(le, bo); seg(ri, to) } else { seg(ri, bo); seg(le, to) }
                11 -> seg(ri, to)
                12 -> seg(le, ri)
                13 -> seg(bo, ri)
                14 -> seg(le, bo)
            }
        }
        val out = ArrayList<DoubleArray>()
        val starts = ArrayList<Int>()
        next.forEachKey { starts.add(it) }
        val buf = DoubleArray(16)
        for (s in starts) {
            if (next.get(s) < 0) continue
            var pts = buf; var n = 0
            var e = s
            while (true) {
                val nx = next.get(e)
                if (nx < 0) break
                next.clear(e)
                if (n + 2 > pts.size) pts = pts.copyOf(pts.size * 2)
                point(e, x0, y0, c, pts, n); n += 2
                e = nx
                if (e == s) break
            }
            if (n >= 6 && e == s) out.add(pts.copyOf(n))
        }
        return out
    }

    private fun point(e: Int, x0: Double, y0: Double, c: Double, out: DoubleArray, o: Int) {
        val vi = e shr 1
        val i = vi % (w + 2) - 1; val j = vi / (w + 2) - 1
        val horizontal = (e and 1) == 0
        val a = at(i, j); val b = if (horizontal) at(i + 1, j) else at(i, j + 1)
        val t = (a / (a - b)).let { if (it.isNaN()) 0.5f else it.coerceIn(0f, 1f) }
        if (horizontal) { out[o] = x0 + (i + 0.5 + t) * c; out[o + 1] = y0 + (j + 0.5) * c }
        else { out[o] = x0 + (i + 0.5) * c; out[o + 1] = y0 + (j + 0.5 + t) * c }
    }

    companion object { const val OUTSIDE = -1e4f }
}

internal object Rings {
    /** Shoelace area of the interleaved ring: positive counter-clockwise. */
    fun area(r: DoubleArray): Double {
        var s = 0.0
        val n = r.size / 2
        for (i in 0 until n) { val j = if (i + 1 == n) 0 else i + 1; s += r[2 * i] * r[2 * j + 1] - r[2 * j] * r[2 * i + 1] }
        return s / 2
    }

    fun contains(r: DoubleArray, x: Double, y: Double): Boolean {
        var inside = false
        val n = r.size / 2
        var j = n - 1
        for (i in 0 until n) {
            val xi = r[2 * i]; val yi = r[2 * i + 1]; val xj = r[2 * j]; val yj = r[2 * j + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** Douglas-Peucker on a closed ring: split at the point farthest from vertex 0, simplify both halves. */
    fun simplify(r: DoubleArray, tol: Double): DoubleArray {
        val n = r.size / 2
        if (n <= 4 || tol <= 0) return r
        var far = 0; var best = -1.0
        for (i in 1 until n) { val d = sq(r[2 * i] - r[0], r[2 * i + 1] - r[1]); if (d > best) { best = d; far = i } }
        val keep = BooleanArray(n)
        keep[0] = true; keep[far] = true
        dp(r, 0, far, tol * tol, keep, n)
        dp(r, far, n, tol * tol, keep, n) // the second half ends back at vertex 0
        var cnt = 0
        for (b in keep) if (b) cnt++
        if (cnt < 3) return r
        val o = DoubleArray(cnt * 2); var k = 0
        for (i in 0 until n) if (keep[i]) { o[k++] = r[2 * i]; o[k++] = r[2 * i + 1] }
        return o
    }

    private fun sq(a: Double, b: Double) = a * a + b * b

    private fun dp(r: DoubleArray, lo: Int, hi: Int, tol2: Double, keep: BooleanArray, n: Int) {
        val stack = ArrayDeque<IntArray>()
        stack.addLast(intArrayOf(lo, hi))
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            if (b - a < 2) continue
            val ax = r[2 * a]; val ay = r[2 * a + 1]
            val bi = if (b == n) 0 else b
            val bx = r[2 * bi]; val by = r[2 * bi + 1]
            val dx = bx - ax; val dy = by - ay
            val l2 = dx * dx + dy * dy
            var worst = -1.0; var wi = -1
            for (i in a + 1 until b) {
                val px = r[2 * i] - ax; val py = r[2 * i + 1] - ay
                val d2 = if (l2 <= 0.0) px * px + py * py else {
                    val t = ((px * dx + py * dy) / l2).coerceIn(0.0, 1.0)
                    sq(px - t * dx, py - t * dy)
                }
                if (d2 > worst) { worst = d2; wi = i }
            }
            if (worst > tol2) { keep[wi] = true; stack.addLast(intArrayOf(a, wi)); stack.addLast(intArrayOf(wi, b)) }
        }
    }
}
