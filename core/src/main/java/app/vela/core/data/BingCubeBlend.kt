package app.vela.core.data

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Evens out a Streetside cube before it is turned flat (SPEC 10.7). The six faces are separate
 * exposures, so neighbors differ by a few percent in brightness and tint, which shows as lines in the
 * sky. After the hole is faded, [BingCameraJoins] evens out the joins between the car's cameras,
 * inside the faces. Three steps of its own, on the faces themselves:
 *
 *  1. the black hole under the car on the down face is faded to the color around it;
 *  2. one gain per face and channel is solved so the average color along every shared edge agrees
 *     (least squares over the 12 cube edges);
 *  3. a feather: along each edge both faces are nudged toward the geometric mean of the two edge
 *     strips, the nudge fading out over [bandFor] pixels into the face.
 *
 * Faces are in [BingStreetside.faces]' order: 0..3 the sides, 4 up, 5 down.
 */
object BingCubeBlend {
    enum class Edge { L, R, T, B }

    /** Edge [ea] of face [fa] touches edge [eb] of face [fb]; position t on A is s-1-t on B when [flip]. */
    data class Border(val fa: Int, val ea: Edge, val fb: Int, val eb: Edge, val flip: Boolean)

    val BORDERS: List<Border> = listOf(
        Border(0, Edge.R, 1, Edge.L, false), Border(1, Edge.R, 2, Edge.L, false),
        Border(2, Edge.R, 3, Edge.L, false), Border(3, Edge.R, 0, Edge.L, false),
        Border(4, Edge.B, 0, Edge.T, false), Border(4, Edge.R, 1, Edge.T, true),
        Border(4, Edge.T, 2, Edge.T, true), Border(4, Edge.L, 3, Edge.T, false),
        Border(5, Edge.T, 0, Edge.B, false), Border(5, Edge.R, 1, Edge.B, false),
        Border(5, Edge.B, 2, Edge.B, true), Border(5, Edge.L, 3, Edge.B, true),
    )

    private const val STRIP = 3
    private const val MAX_LOG_GAIN = 0.3
    private const val MAX_LOCAL = 1.25
    private const val BLACK = 12

    fun bandFor(size: Int): Int = max(4, size / 16)

    fun equalize(faces: List<IntArray>) {
        val size = kotlin.math.sqrt(faces[0].size.toDouble()).toInt()
        fadeHole(faces[5], size)
        BingCameraJoins.even(faces) // the larger steps lie inside the faces
        applyGains(faces, solveGains(faces, size))
        feather(faces, size)
    }

    /** Index of the pixel at position [t] along [e], [d] pixels in from that edge. */
    fun index(s: Int, e: Edge, t: Int, d: Int): Int = when (e) {
        Edge.L -> t * s + d
        Edge.R -> t * s + (s - 1 - d)
        Edge.T -> d * s + t
        Edge.B -> (s - 1 - d) * s + t
    }

    // ---- 1. hole ----------------------------------------------------------------------------

    private fun isBlack(c: Int) = ((c shr 16) and 255) <= BLACK && ((c shr 8) and 255) <= BLACK && (c and 255) <= BLACK

    fun fadeHole(img: IntArray, s: Int) {
        val mask = FloatArray(s * s) { if (isBlack(img[it])) 1f else 0f }
        if (mask.none { it > 0f }) return
        val r = max(2, s / 40)
        val soft = boxBlur(boxBlur(mask, s, r, horizontal = true), s, r, horizontal = false)
        // The color around the hole (just outside it), so the fade lands on the road, not on gray.
        var n = 0
        val sum = DoubleArray(3)
        for (i in img.indices) if (mask[i] == 0f && soft[i] in 0.02f..0.15f) {
            sum[0] += (img[i] shr 16) and 255; sum[1] += (img[i] shr 8) and 255; sum[2] += img[i] and 255; n++
        }
        if (n < 50) { n = 0; sum.fill(0.0) } // too few ring pixels: average the whole non-hole area instead (not on top of the ring)
        if (n == 0) for (i in img.indices) if (mask[i] == 0f) {
            sum[0] += (img[i] shr 16) and 255; sum[1] += (img[i] shr 8) and 255; sum[2] += img[i] and 255; n++
        }
        if (n == 0) return
        val nr = sum[0] / n; val ng = sum[1] / n; val nb = sum[2] / n
        for (i in img.indices) {
            val w = ((soft[i] - 0.1f) / 0.4f).coerceIn(0f, 1f)
            if (w <= 0f) continue
            val c = img[i]
            val rr = (((c shr 16) and 255) * (1 - w) + nr * w + 0.5).toInt()
            val gg = (((c shr 8) and 255) * (1 - w) + ng * w + 0.5).toInt()
            val bb = ((c and 255) * (1 - w) + nb * w + 0.5).toInt()
            img[i] = (255 shl 24) or (rr shl 16) or (gg shl 8) or bb
        }
    }

    private fun boxBlur(src: FloatArray, s: Int, r: Int, horizontal: Boolean): FloatArray {
        val out = FloatArray(src.size)
        val win = 2 * r + 1
        for (line in 0 until s) {
            fun at(k: Int): Float = if (k < 0 || k >= s) 0f else if (horizontal) src[line * s + k] else src[k * s + line]
            var acc = 0f
            for (k in -r..r) acc += at(k)
            for (k in 0 until s) {
                if (horizontal) out[line * s + k] = acc / win else out[k * s + line] = acc / win
                acc += at(k + r + 1) - at(k - r)
            }
        }
        return out
    }

    // ---- 2. per-face gains -------------------------------------------------------------------

    /** Mean of each channel over the strip along [e], skipping black pixels; null when nothing usable. */
    private fun edgeMean(img: IntArray, s: Int, e: Edge): DoubleArray? {
        val sum = DoubleArray(3)
        var n = 0
        for (t in 0 until s) for (d in 0 until STRIP) {
            val c = img[index(s, e, t, d)]
            if (isBlack(c)) continue
            sum[0] += (c shr 16) and 255; sum[1] += (c shr 8) and 255; sum[2] += c and 255; n++
        }
        return if (n < 8) null else DoubleArray(3) { sum[it] / n }
    }

    private fun logOf(v: Double) = ln(max(v, 1.0))

    /** Log gain per face and channel; Gauss-Seidel on the least-squares edge-agreement system. */
    fun solveGains(px: List<IntArray>, s: Int): Array<DoubleArray> {
        class Eq(val a: Int, val b: Int, val diff: DoubleArray) // wants g[a] - g[b] = diff
        val eqs = BORDERS.mapNotNull { bd ->
            val ma = edgeMean(px[bd.fa], s, bd.ea) ?: return@mapNotNull null
            val mb = edgeMean(px[bd.fb], s, bd.eb) ?: return@mapNotNull null
            Eq(bd.fa, bd.fb, DoubleArray(3) { logOf(mb[it]) - logOf(ma[it]) })
        }
        val g = Array(6) { DoubleArray(3) }
        repeat(200) {
            for (f in 0 until 6) for (c in 0 until 3) {
                var acc = 0.0
                var n = 0
                for (q in eqs) {
                    if (q.a == f) { acc += g[q.b][c] + q.diff[c]; n++ }
                    else if (q.b == f) { acc += g[q.a][c] - q.diff[c]; n++ }
                }
                if (n > 0) g[f][c] = acc / n
            }
        }
        for (c in 0 until 3) {
            val mean = g.sumOf { it[c] } / 6
            for (f in 0 until 6) g[f][c] = (g[f][c] - mean).coerceIn(-MAX_LOG_GAIN, MAX_LOG_GAIN)
        }
        return g
    }

    private fun applyGains(px: List<IntArray>, g: Array<DoubleArray>) {
        for (f in 0 until 6) {
            val k = DoubleArray(3) { exp(g[f][it]) }
            val img = px[f]
            for (i in img.indices) {
                val c = img[i]
                img[i] = (255 shl 24) or
                    (min(255, (((c shr 16) and 255) * k[0] + 0.5).toInt()) shl 16) or
                    (min(255, (((c shr 8) and 255) * k[1] + 0.5).toInt()) shl 8) or
                    min(255, ((c and 255) * k[2] + 0.5).toInt())
            }
        }
    }

    // ---- 3. feather --------------------------------------------------------------------------

    /** Per-position, per-channel mean of the [STRIP] pixels along [e], smoothed with a box of [win] positions. */
    private fun edgeProfile(img: IntArray, s: Int, e: Edge, win: Int): Array<DoubleArray> {
        val raw = Array(s) { t ->
            val sum = DoubleArray(3)
            for (d in 0 until STRIP) {
                val c = img[index(s, e, t, d)]
                sum[0] += (c shr 16) and 255; sum[1] += (c shr 8) and 255; sum[2] += c and 255
            }
            DoubleArray(3) { sum[it] / STRIP }
        }
        val half = win / 2
        return Array(s) { t ->
            val lo = max(0, t - half)
            val hi = min(s - 1, t + half)
            DoubleArray(3) { c ->
                var a = 0.0
                for (k in lo..hi) a += raw[k][c]
                a / (hi - lo + 1)
            }
        }
    }

    private class Nudge(val face: Int, val edge: Edge, val k: Array<DoubleArray>) // factor per position and channel

    private fun feather(px: List<IntArray>, s: Int) {
        val band = bandFor(s)
        val win = max(3, s / 16)
        val nudges = ArrayList<Nudge>()
        for (bd in BORDERS) {
            val pa = edgeProfile(px[bd.fa], s, bd.ea, win)
            val pb = edgeProfile(px[bd.fb], s, bd.eb, win)
            val ka = Array(s) { DoubleArray(3) }
            val kb = Array(s) { DoubleArray(3) }
            for (t in 0 until s) {
                val tb = if (bd.flip) s - 1 - t else t
                for (c in 0 until 3) {
                    val a = max(pa[t][c], 1.0)
                    val b = max(pb[tb][c], 1.0)
                    val target = sqrt(a * b)
                    ka[t][c] = (target / a).coerceIn(1 / MAX_LOCAL, MAX_LOCAL)
                    kb[tb][c] = (target / b).coerceIn(1 / MAX_LOCAL, MAX_LOCAL)
                }
            }
            nudges += Nudge(bd.fa, bd.ea, ka)
            nudges += Nudge(bd.fb, bd.eb, kb)
        }
        for (n in nudges) {
            val img = px[n.face]
            for (t in 0 until s) for (d in 0 until band) {
                val w = 1.0 - d.toDouble() / band
                val i = index(s, n.edge, t, d)
                val c = img[i]
                val r = ((c shr 16) and 255) * (1 + (n.k[t][0] - 1) * w)
                val g = ((c shr 8) and 255) * (1 + (n.k[t][1] - 1) * w)
                val b = (c and 255) * (1 + (n.k[t][2] - 1) * w)
                img[i] = (255 shl 24) or (min(255, (r + 0.5).toInt()) shl 16) or (min(255, (g + 0.5).toInt()) shl 8) or min(255, (b + 0.5).toInt())
            }
        }
    }
}
