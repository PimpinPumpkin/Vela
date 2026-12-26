package app.vela.parking

/**
 * Prepares a photo of a parking sign for the reader ([SignReader]), with no Android types so unit
 * tests can pin it. What Tesseract needs on phone photos of real signs: a tight sign zoom box
 * (relative dark-pixel density, so poles and sky do not count), a Hough
 * deskew, fixed working heights, Otsu or contrast-stretch binarization, and
 * both polarities. The caller tries page-segmentation modes per variant and
 * keeps the best by confidence.
 */
object SignPreprocess {
    /** Row-major gray pixels, 0 (black) to 255 (white). */
    class Gray(val w: Int, val h: Int, val px: IntArray) {
        init {
            require(w > 0 && h > 0 && px.size == w * h)
        }

        operator fun get(x: Int, y: Int): Int = px[y * w + x]
    }

    /** Android ARGB ints to luma gray (the usual weights). */
    fun fromArgb(argb: IntArray, w: Int, h: Int): Gray {
        val out = IntArray(w * h)
        for (i in argb.indices) {
            val c = argb[i]
            val r = (c shr 16) and 255
            val g = (c shr 8) and 255
            val b = c and 255
            out[i] = (0.213 * r + 0.715 * g + 0.072 * b + 0.5).toInt().coerceIn(0, 255)
        }
        return Gray(w, h, out)
    }

    /** Gray back to opaque ARGB ints for Bitmap.setPixels. */
    fun toArgb(g: Gray): IntArray {
        val out = IntArray(g.w * g.h)
        for (i in out.indices) {
            val v = g.px[i]
            out[i] = -0x1000000 or (v shl 16) or (v shl 8) or v
        }
        return out
    }

    fun crop(g: Gray, x0: Int, y0: Int, x1: Int, y1: Int): Gray {
        val a = x0.coerceIn(0, g.w - 1)
        val b = y0.coerceIn(0, g.h - 1)
        val c = x1.coerceIn(a + 1, g.w)
        val d = y1.coerceIn(b + 1, g.h)
        val out = IntArray((c - a) * (d - b))
        var k = 0
        for (y in b until d) for (x in a until c) out[k++] = g[x, y]
        return Gray(c - a, d - b, out)
    }

    private fun bilinear(g: Gray, fx: Float, fy: Float): Int {
        val x0 = fx.toInt().coerceIn(0, g.w - 1)
        val y0 = fy.toInt().coerceIn(0, g.h - 1)
        val x1 = (x0 + 1).coerceIn(0, g.w - 1)
        val y1 = (y0 + 1).coerceIn(0, g.h - 1)
        val dx = (fx - x0).coerceIn(0f, 1f)
        val dy = (fy - y0).coerceIn(0f, 1f)
        val top = g[x0, y0] * (1 - dx) + g[x1, y0] * dx
        val bot = g[x0, y1] * (1 - dx) + g[x1, y1] * dx
        return (top * (1 - dy) + bot * dy + 0.5f).toInt().coerceIn(0, 255)
    }

    private fun rescale(g: Gray, w: Int, h: Int): Gray {
        val out = IntArray(w * h)
        var k = 0
        for (y in 0 until h) for (x in 0 until w) {
            out[k++] = bilinear(g, x * (g.w - 1) / (w - 1).coerceAtLeast(1).toFloat(), y * (g.h - 1) / (h - 1).coerceAtLeast(1).toFloat())
        }
        return Gray(w, h, out)
    }

    /** Longest side at most maxDim (no-op when already smaller). */
    fun downsampleMax(g: Gray, maxDim: Int): Gray {
        val m = maxOf(g.w, g.h)
        if (m <= maxDim) return g
        val s = maxDim.toFloat() / m
        return rescale(g, maxOf(1, (g.w * s).toInt()), maxOf(1, (g.h * s).toInt()))
    }

    /** Fixed working height for Tesseract (up or down, bilinear). */
    fun scaleToHeight(g: Gray, th: Int): Gray {
        if (g.h == th) return g
        return rescale(g, maxOf(1, (g.w * th.toFloat() / g.h).toInt()), th)
    }

    /** 1.25x contrast around mid-gray, the old app path. */
    fun stretch(g: Gray): Gray {
        val out = IntArray(g.px.size)
        for (i in out.indices) out[i] = (1.25f * g.px[i] - 32 + 0.5f).toInt().coerceIn(0, 255)
        return Gray(g.w, g.h, out)
    }

    fun otsuLevel(g: Gray): Int {
        val hist = IntArray(256)
        for (v in g.px) hist[v]++
        val n = g.px.size.toDouble()
        var sum = 0.0
        for (t in 0..255) sum += t * hist[t]
        var sumB = 0.0
        var wB = 0.0
        var best = 0.0
        var level = 128
        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0.0) continue
            val wF = n - wB
            if (wF == 0.0) break
            sumB += t * hist[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB * wF * (mB - mF) * (mB - mF)
            if (between > best) {
                best = between
                level = t
            }
        }
        return level
    }

    fun binarize(g: Gray, level: Int): Gray {
        val out = IntArray(g.px.size)
        for (i in out.indices) out[i] = if (g.px[i] > level) 255 else 0
        return Gray(g.w, g.h, out)
    }

    fun invert(g: Gray): Gray {
        val out = IntArray(g.px.size)
        for (i in out.indices) out[i] = 255 - g.px[i]
        return Gray(g.w, g.h, out)
    }

    fun sobelMag(g: Gray): FloatArray {
        val out = FloatArray(g.w * g.h)
        for (y in 1 until g.h - 1) for (x in 1 until g.w - 1) {
            val gx = -g[x - 1, y - 1] - 2 * g[x - 1, y] - g[x - 1, y + 1] +
                g[x + 1, y - 1] + 2 * g[x + 1, y] + g[x + 1, y + 1]
            val gy = -g[x - 1, y - 1] - 2 * g[x, y - 1] - g[x + 1, y - 1] +
                g[x - 1, y + 1] + 2 * g[x, y + 1] + g[x + 1, y + 1]
            out[y * g.w + x] = kotlin.math.sqrt((gx * gx + gy * gy).toFloat())
        }
        return out
    }

    fun percentile(data: FloatArray, p: Double): Float {
        if (data.isEmpty()) return 0f
        val s = data.clone()
        s.sort()
        return s[((s.size - 1) * p).toInt().coerceIn(0, s.size - 1)]
    }

    private fun densityBox(mask: BooleanArray, w: Int, h: Int): IntArray? {
        val row = DoubleArray(h)
        val col = DoubleArray(w)
        for (y in 0 until h) for (x in 0 until w) {
            if (mask[y * w + x]) {
                row[y]++
                col[x]++
            }
        }
        for (y in 0 until h) row[y] /= w
        for (x in 0 until w) col[x] /= h
        // Relative density: a pole dirties every row sparsely, sign rows are dense.
        val rt = 0.25 * (row.maxOrNull() ?: 0.0)
        val ct = 0.25 * (col.maxOrNull() ?: 0.0)
        val rows = (0 until h).filter { row[it] > rt }
        val cols = (0 until w).filter { col[it] > ct }
        if (rows.size < 3 || cols.size < 3) return null
        return intArrayOf(cols.first(), rows.first(), cols.last() + 1, rows.last() + 1)
    }

    /**
     * Sign zoom box [x0, y0, x1, y1] in g coords: the tighter of the dark and
     * light relative-density boxes off the Otsu split, with a 4% margin. Falls
     * back to the full frame when nothing text-sized turns up.
     */
    fun zoomBox(g: Gray): IntArray {
        val level = otsuLevel(g)
        val dark = BooleanArray(g.px.size) { g.px[it] <= level }
        val light = BooleanArray(g.px.size) { !dark[it] }
        val bd = densityBox(dark, g.w, g.h)
        val bl = densityBox(light, g.w, g.h)
        fun area(b: IntArray?) = if (b == null) Int.MAX_VALUE else (b[2] - b[0]) * (b[3] - b[1])
        val b = (if (area(bd) <= area(bl)) bd else bl) ?: return intArrayOf(0, 0, g.w, g.h)
        val mx = (0.04 * g.w).toInt()
        val my = (0.04 * g.h).toInt()
        val x0 = (b[0] - mx).coerceAtLeast(0)
        val y0 = (b[1] - my).coerceAtLeast(0)
        val x1 = (b[2] + mx).coerceAtMost(g.w)
        val y1 = (b[3] + my).coerceAtMost(g.h)
        if (x1 - x0 < 0.20 * g.w || y1 - y0 < 0.20 * g.h) return intArrayOf(0, 0, g.w, g.h)
        return intArrayOf(x0, y0, x1, y1)
    }

    /**
     * Deskew angle in degrees for [rotate]: Hough peak over the normals of
     * near-horizontal line directions (theta 80..100 deg). Returns 0 with no
     * dominant line direction.
     */
    fun skewDegrees(g: Gray): Float {
        val small = if (g.w > 480) downsampleMax(g, 480) else g
        val mag = sobelMag(small)
        val t = percentile(mag, 0.90)
        val edges = ArrayList<Int>(4096)
        for (i in mag.indices) if (mag[i] > t) edges.add(i)
        // A blank image has no edges at all; anything above a handful votes.
        if (edges.size < 60) return 0f
        // 21 theta bins over the normal range of near-horizontal lines.
        val nT = 21
        val t0 = 80
        val diag = kotlin.math.sqrt((small.w * small.w + small.h * small.h).toFloat())
        val rhoStep = 2f
        val nR = (2 * diag / rhoStep).toInt() + 1
        val votes = IntArray(nT * nR)
        val cos = DoubleArray(nT)
        val sin = DoubleArray(nT)
        for (k in 0 until nT) {
            val a = Math.toRadians((t0 + k).toDouble())
            cos[k] = Math.cos(a)
            sin[k] = Math.sin(a)
        }
        for (e in edges) {
            val x = (e % small.w).toDouble()
            val y = (e / small.w).toDouble()
            for (k in 0 until nT) {
                val r = ((x * cos[k] + y * sin[k] + diag) / rhoStep).toInt()
                if (r in 0 until nR) votes[k * nR + r]++
            }
        }
        var bestK = -1
        var bestV = 0
        for (k in 0 until nT) for (r in 0 until nR) {
            if (votes[k * nR + r] > bestV) {
                bestV = votes[k * nR + r]
                bestK = k
            }
        }
        val need = maxOf(60, (0.12 * small.w).toInt())
        if (bestK < 0 || bestV < need) return 0f
        // Line direction is 90 deg off its normal; dst samples src rotated by
        // +a, so +direction flattens the peak direction.
        return (t0 + bestK - 90).toFloat().coerceIn(-10f, 10f)
    }

    /**
     * Rotates by degrees: dst(x, y) samples src at R(+a) times (x, y), so
     * rotate(g, skewDegrees(g)) flattens near-horizontal text lines (pinned
     * by the roundtrip unit test, not by a compass direction).
     */
    fun rotate(g: Gray, degrees: Float): Gray {
        if (degrees == 0f) return g
        val a = Math.toRadians(degrees.toDouble())
        val cos = Math.cos(a)
        val sin = Math.sin(a)
        val cx = (g.w - 1) / 2.0
        val cy = (g.h - 1) / 2.0
        val out = IntArray(g.w * g.h)
        var k = 0
        for (y in 0 until g.h) for (x in 0 until g.w) {
            val dx = x - cx
            val dy = y - cy
            val sx = (cos * dx - sin * dy + cx).toFloat()
            val sy = (sin * dx + cos * dy + cy).toFloat()
            out[k++] = if (sx < 0 || sy < 0 || sx > g.w - 1 || sy > g.h - 1) 255
            else bilinear(g, sx, sy)
        }
        return Gray(g.w, g.h, out)
    }
    /** Local-mean threshold (Sauvola) through integral images: lit unevenly (glare, night flash) a global level fails. */
    fun adaptive(g: Gray, win: Int, k: Float = 0.2f): Gray {
        val w = g.w
        val h = g.h
        val sum = LongArray((w + 1) * (h + 1))
        val sq = LongArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var rs = 0L
            var rq = 0L
            for (x in 0 until w) {
                val v = g.px[y * w + x].toLong()
                rs += v
                rq += v * v
                sum[(y + 1) * (w + 1) + x + 1] = sum[y * (w + 1) + x + 1] + rs
                sq[(y + 1) * (w + 1) + x + 1] = sq[y * (w + 1) + x + 1] + rq
            }
        }
        val r = win / 2
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val y0 = maxOf(0, y - r)
            val y1 = minOf(h, y + r + 1)
            for (x in 0 until w) {
                val x0 = maxOf(0, x - r)
                val x1 = minOf(w, x + r + 1)
                val n = ((x1 - x0) * (y1 - y0)).toDouble()
                val s1 = sum[y1 * (w + 1) + x1] - sum[y0 * (w + 1) + x1] - sum[y1 * (w + 1) + x0] + sum[y0 * (w + 1) + x0]
                val s2 = sq[y1 * (w + 1) + x1] - sq[y0 * (w + 1) + x1] - sq[y1 * (w + 1) + x0] + sq[y0 * (w + 1) + x0]
                val mean = s1 / n
                val sd = kotlin.math.sqrt(maxOf(0.0, s2 / n - mean * mean))
                out[y * w + x] = if (g.px[y * w + x] > mean * (1 + k * (sd / 128.0 - 1))) 255 else 0
            }
        }
        return Gray(w, h, out)
    }

    /**
     * Likely text blocks [x0, y0, x1, y1, darkText(1/0)], best first, for signs too small for [zoomBox]
     * (a pole in a street scene). Character-sized connected components of the locally thresholded image,
     * chained into lines by height and spacing, lines into blocks; both polarities.
     */
    fun textBlocks(g: Gray, maxBlocks: Int = 3): List<IntArray> {
        val s = downsampleMax(g, 1600)
        val f = g.w.toFloat() / s.w
        val bin = adaptive(s, maxOf(15, s.h / 25), 0.3f)
        val found = ArrayList<IntArray>()
        for (dark in booleanArrayOf(true, false)) {
            val on = BooleanArray(s.px.size) { (bin.px[it] == 0) == dark }
            val lab = IntArray(s.px.size)
            val parent = ArrayList<Int>().apply { add(0) }
            fun find(a: Int): Int { var x = a; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
            for (y in 0 until s.h) for (x in 0 until s.w) {
                val i = y * s.w + x
                if (!on[i]) continue
                val l = if (x > 0) lab[i - 1] else 0
                val u = if (y > 0) lab[i - s.w] else 0
                if (l == 0 && u == 0) { parent.add(parent.size); lab[i] = parent.size - 1 }
                else if (l != 0 && u != 0) { lab[i] = l; val a = find(l); val b = find(u); if (a != b) parent[maxOf(a, b)] = minOf(a, b) }
                else lab[i] = if (l != 0) l else u
            }
            val bb = HashMap<Int, IntArray>()
            for (y in 0 until s.h) for (x in 0 until s.w) {
                val l = lab[y * s.w + x]
                if (l == 0) continue
                val b = bb.getOrPut(find(l)) { intArrayOf(x, y, x, y, 0) }
                if (x < b[0]) b[0] = x; if (y < b[1]) b[1] = y; if (x > b[2]) b[2] = x; if (y > b[3]) b[3] = y
                b[4]++
            }
            val ch = bb.values.filter {
                val cw = it[2] - it[0] + 1; val chh = it[3] - it[1] + 1
                chh in 6..(s.h / 4) && cw in 2..(s.h / 4) && chh.toFloat() / cw in 0.5f..8f && it[4] >= 0.2f * cw * chh && it[4] <= 0.95f * cw * chh
            }.sortedBy { it[0] }.take(4000)
            // chain into lines
            val lp = IntArray(ch.size) { it }
            fun lf(a: Int): Int { var x = a; while (lp[x] != x) { lp[x] = lp[lp[x]]; x = lp[x] }; return x }
            for (i in ch.indices) {
                val a = ch[i]; val ha = a[3] - a[1] + 1
                for (j in i + 1 until ch.size) {
                    val b = ch[j]
                    if (b[0] > a[2] + 1.2f * ha) break
                    val hb = b[3] - b[1] + 1
                    if (hb < 0.6f * ha || hb > 1.7f * ha) continue
                    if (kotlin.math.abs((a[1] + a[3]) - (b[1] + b[3])) / 2f > 0.4f * ha) continue
                    lp[lf(j)] = lf(i)
                }
            }
            val lines = HashMap<Int, IntArray>()
            for (i in ch.indices) {
                val c = ch[i]
                val l = lines.getOrPut(lf(i)) { intArrayOf(c[0], c[1], c[2], c[3], 0, 0) }
                l[0] = minOf(l[0], c[0]); l[1] = minOf(l[1], c[1]); l[2] = maxOf(l[2], c[2]); l[3] = maxOf(l[3], c[3]); l[4]++; l[5] += c[3] - c[1] + 1
            }
            val ls = lines.values.filter { it[4] >= 3 }.map { intArrayOf(it[0], it[1], it[2], it[3], it[4], it[5] / it[4]) }.toMutableList()
            // merge lines into blocks (vertical neighbours that overlap horizontally)
            var merged = true
            while (merged && ls.size > 1) {
                merged = false
                loop@ for (i in ls.indices) for (j in i + 1 until ls.size) {
                    val a = ls[i]; val b = ls[j]
                    val gap = maxOf(b[1] - a[3], a[1] - b[3])
                    val ov = minOf(a[2], b[2]) - maxOf(a[0], b[0])
                    if (gap < 1.6f * maxOf(a[5], b[5]) && ov > -1.5f * maxOf(a[5], b[5])) {
                        ls[i] = intArrayOf(minOf(a[0], b[0]), minOf(a[1], b[1]), maxOf(a[2], b[2]), maxOf(a[3], b[3]), a[4] + b[4], maxOf(a[5], b[5]))
                        ls.removeAt(j); merged = true; break@loop
                    }
                }
            }
            for (b in ls) if (b[4] >= 8) {
                val m = (0.6f * b[5]).toInt() + 2
                val x0 = (b[0] - m).coerceAtLeast(0)
                val y0 = (b[1] - m).coerceAtLeast(0)
                val x1 = (b[2] + m).coerceAtMost(s.w)
                val y1 = (b[3] + m).coerceAtMost(s.h)
                // A frame-sized block adds nothing over the full read; low contrast (graffiti, foliage) is not a sign.
                if ((x1 - x0).toLong() * (y1 - y0) > 0.45 * s.w * s.h) continue
                var onSum = 0L; var onN = 0; var offSum = 0L; var offN = 0
                for (y in y0 until y1) for (x in x0 until x1) {
                    if (on[y * s.w + x]) { onSum += s.px[y * s.w + x]; onN++ } else { offSum += s.px[y * s.w + x]; offN++ }
                }
                if (onN == 0 || offN == 0) continue
                val con = kotlin.math.abs(onSum.toFloat() / onN - offSum.toFloat() / offN) / 255f
                found.add(intArrayOf((x0 * f).toInt(), (y0 * f).toInt(), (x1 * f).toInt().coerceAtMost(g.w), (y1 * f).toInt().coerceAtMost(g.h), if (dark) 1 else 0, (1000f * b[4] * con * con).toInt()))
            }
        }
        return found.sortedByDescending { it[5] }.take(maxBlocks).map { it.copyOf(5) }
    }
}
