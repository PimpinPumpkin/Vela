package app.vela.ui.place

import app.vela.core.phototext.PhotoQuad
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A box in photo pixels: center, size, clockwise turn in degrees. */
internal class MenuBox(val cx: Float, val cy: Float, val w: Float, val h: Float, val turn: Float) {
    /** The upright bounds as l, t, r, b. */
    fun bounds(): FloatArray {
        val r = Math.toRadians(turn.toDouble()); val c = abs(cos(r)).toFloat(); val s = abs(sin(r)).toFloat()
        val ex = (w * c + h * s) / 2f; val ey = (w * s + h * c) / 2f
        return floatArrayOf(cx - ex, cy - ey, cx + ex, cy + ey)
    }

    /** The part of a line's box between [a] and [b] of its length. */
    fun part(a: Float, b: Float): MenuBox {
        val m = ((a + b) / 2f - 0.5f) * w; val r = Math.toRadians(turn.toDouble())
        return MenuBox(cx + m * cos(r).toFloat(), cy + m * sin(r).toFloat(), (b - a) * w, h, turn)
    }

    /** The part of an upright line between [a] and [b] of its height. */
    fun partDown(a: Float, b: Float) = MenuBox(cx, cy + ((a + b) / 2f - 0.5f) * h, w, (b - a) * h, turn)

    companion object {
        /** The box as the reader gives it. */
        fun raw(q: PhotoQuad, w: Int, h: Int) = MenuBox(q.centerX * w, q.centerY * h, q.width * w, q.height * h, if (abs(q.angleDegrees) > 1f) q.angleDegrees else 0f)

        /** A line that reads across the photo though the reader took it for upright writing: a tall box lying on its side. */
        fun lying(q: PhotoQuad, w: Int, h: Int) = q.height * h > 1.5f * q.width * w && q.angleDegrees in -135f..-45f

        fun of(q: PhotoQuad, w: Int, h: Int): MenuBox = raw(q, w, h).let { if (lying(q, w, h)) MenuBox(it.cx, it.cy, it.h, it.w, it.turn + 90f) else it }
    }
}

/**
 * A photo taken at a tilt is laid out leveled: when most of its writing runs at one angle, the pixels and the boxes are turned upright by
 * it, the layout works on straight columns, and the painter turns the result back.
 */
internal class MenuFrame(val w: Int, val h: Int, val tilt: Float) {
    private val c = cos(Math.toRadians(tilt.toDouble())).toFloat()
    private val s = sin(Math.toRadians(tilt.toDouble())).toFloat()
    val frameW: Int = if (tilt == 0f) w else (w * c + h * abs(s)).toInt() + 1
    val frameH: Int = if (tilt == 0f) h else (h * c + w * abs(s)).toInt() + 1

    fun onPhoto(x: Float, y: Float): FloatArray { val dx = x - frameW / 2f; val dy = y - frameH / 2f; return floatArrayOf(w / 2f + dx * c - dy * s, h / 2f + dx * s + dy * c) }

    fun inFrame(x: Float, y: Float): FloatArray { val dx = x - w / 2f; val dy = y - h / 2f; return floatArrayOf(frameW / 2f + dx * c + dy * s, frameH / 2f - dx * s + dy * c) }

    /** The pixels in the frame; 0 where the turned photo leaves a corner empty. */
    fun level(px: IntArray): IntArray {
        if (tilt == 0f) return px
        val out = IntArray(frameW * frameH)
        for (y in 0 until frameH) {
            var fx = w / 2f + (0.5f - frameW / 2f) * c - (y + 0.5f - frameH / 2f) * s
            var fy = h / 2f + (0.5f - frameW / 2f) * s + (y + 0.5f - frameH / 2f) * c
            for (x in 0 until frameW) {
                if (fx >= 0f && fy >= 0f && fx < w && fy < h) out[y * frameW + x] = px[fy.toInt() * w + fx.toInt()]
                fx += c; fy += s
            }
        }
        return out
    }

    fun level(text: app.vela.core.phototext.PhotoText): app.vela.core.phototext.PhotoText = if (tilt == 0f) text else text.copy(
        lines = text.lines.map { l ->
            val q = l.quad; val p = inFrame(q.centerX * w, q.centerY * h)
            l.copy(quad = PhotoQuad(p[0] / frameW, p[1] / frameH, q.width * w / frameW, q.height * h / frameH, q.angleDegrees - tilt))
        },
    )

    companion object {
        fun of(text: app.vela.core.phototext.PhotoText, w: Int, h: Int): MenuFrame {
            val lines = text.lines.filter { abs(it.quad.angleDegrees) < 32f && it.original.length >= 3 }.sortedBy { it.quad.angleDegrees }
            fun weight(l: app.vela.core.phototext.PhotoLine) = max(l.quad.width * w, l.quad.height * h)
            val total = lines.sumOf { weight(it).toDouble() }
            var run = 0.0
            val mid = lines.firstOrNull { run += weight(it); run >= total / 2 }?.quad?.angleDegrees ?: 0f
            val same = lines.filter { abs(it.quad.angleDegrees - mid) < 3f }.sumOf { weight(it).toDouble() }
            return MenuFrame(w, h, if (abs(mid) >= 1.2f && same >= 0.6 * total) mid else 0f)
        }
    }
}

/** What a photo's own pixels say to the menu layout: a line's paper and ink, how far plain ground goes on beside it, and what is painted over a line. */
internal class MenuPixels(val px: IntArray, val w: Int, val h: Int) {
    /** The painted-over places, transparent everywhere else; [ground] reads through it. */
    val patch = IntArray(w * h)

    /**
     * How far a line of [box]'s height may run on from its end ([side] 1 right, -1 left, along the box's own turn) over the same plain ground:
     * no print of [others] within [air], no picture, no rule, [edge] to the photo's own edge. The ground may shade, as paper does; it may not jump.
     */
    fun open(box: MenuBox, side: Int, limit: Float, paper: Int, others: List<MenuBox>, air: Float, edge: Float): Float {
        val rad = Math.toRadians(box.turn.toDouble()); val c = cos(rad).toFloat(); val s = sin(rad).toFloat()
        val near = others.filter { abs(it.cx - box.cx) + abs(it.cy - box.cy) < box.w / 2 + limit + it.w + it.h }.filter { o -> val dx = o.cx - box.cx; val dy = o.cy - box.cy; val reach = (o.w + o.h) / 2 + air; abs(-dx * s + dy * c) < box.h / 2 + reach && side * (dx * c + dy * s) > box.w / 2 - reach }.map { o -> val t = Math.toRadians(o.turn.toDouble()); floatArrayOf(o.cx, o.cy, o.w / 2 + air, o.h / 2 + air * 0.5f, cos(t).toFloat(), sin(t).toFloat()) }
        val n = (box.h / 2f).toInt().coerceIn(7, 24); val row = IntArray(n); var ref = paper; var d = 1f; var free = 0f
        while (d < limit) {
            val u = side * (box.w / 2f + d)
            for (k in 0 until n) {
                val v = ((k + 0.5f) / n - 0.5f) * box.h; val x = box.cx + u * c - v * s; val y = box.cy + u * s + v * c
                if (x < edge || y < 3 || x >= w - edge || y >= h - 3) return max(0f, free)
                if (k % 4 == 0 || k == n - 1) for (o in near) { val dx = x - o[0]; val dy = y - o[1]; if (abs(dx * o[4] + dy * o[5]) < o[2] && abs(-dx * o[5] + dy * o[4]) < o[3]) return free }
                row[k] = px[y.toInt() * w + x.toInt()]
            }
            val m = medianRgb(row.copyOf(), n)
            // The print's own last strokes may stand out of its box a little.
            if (gap(m, ref) > 30 || row.count { gap(it, m) > 30 } * 12 > n) { if (d < 0.12f * box.h) { d += 1f; continue }; return max(0f, free - air / 2) }
            ref = mix(ref, m, 0.15f); free = d
            d += 1f
        }
        return limit
    }

    /** Paper, ink and whether the ground is too busy to repaint, of text in [boxes]. */
    class Look(val paper: Int, val ink: Int, val busy: Boolean)

    fun look(boxes: List<MenuBox>, lineH: Float): Look {
        val g = max(2, (0.12f * lineH).toInt())
        val ring = Samples(); val inside = Samples()
        for (box in boxes) {
            val b = box.bounds()
            val l = b[0].toInt().coerceIn(0, w - 1); val t = b[1].toInt().coerceIn(0, h - 1); val r = b[2].toInt().coerceIn(l, w - 1); val m = b[3].toInt().coerceIn(t, h - 1)
            val step = max(1, kotlin.math.sqrt((r - l + 1) * (m - t + 1) / 5000f).toInt())
            var y = t; while (y <= m) { var x = l; while (x <= r) { inside.add(px[y * w + x]); x += step }; y += step }
            for (k in 1..2) {
                val yt = t - g - k; val yb = m + g + k; val xl = l - g - k; val xr = r + g + k
                for (x in max(0, xl)..min(w - 1, xr)) { if (yt >= 0) ring.add(px[yt * w + x]); if (yb < h) ring.add(px[yb * w + x]) }
                for (q in max(0, yt)..min(h - 1, yb)) { if (xl >= 0) ring.add(px[q * w + xl]); if (xr < w) ring.add(px[q * w + xr]) }
            }
        }
        if (inside.n < 8) return Look(-1, 0xFF000000.toInt(), true)
        // The paper is the box's own commonest tone; the ring beside it may already be the next board or the frame.
        val around = if (ring.n > 0) ring.median() else inside.median()
        // Heavy letters cover more of a tight box than its paper does: an even ring then says what the paper is.
        val even = ring.n > 0 && ring.share { gap(it, around) < 40 } >= 0.6f
        val seen = inside.share { gap(it, around) < 40 }
        val p = if (seen >= 0.45f || (even && seen >= 0.12f)) around else inside.commonest()
        val busy = !(even && p == around) && inside.share { gap(it, p) < 40 } < 0.38f
        val ink = inside.farthest(p) ?: if (luminance(p) > 0.18f) 0xFF000000.toInt() else -1
        return Look(p, ink, busy)
    }

    /** Paints the paper over one box: every point between the box's two long edges takes the colors those edges have beside it. */
    fun erase(box: MenuBox, paper: Int): IntArray? {
        val g = max(2f, 0.09f * min(box.w, box.h))
        val bw = box.w + 2 * g; val bh = box.h + 2 * g
        val upright = bh > bw
        val long = if (upright) bh else bw; val short = if (upright) bw else bh
        val n = max(2, long.toInt() + 1)
        val rad = Math.toRadians(box.turn.toDouble()); val c = cos(rad).toFloat(); val s = sin(rad).toFloat()
        fun edge(side: Int): IntArray? {
            val out = IntArray(n); var good = 0; val ok = BooleanArray(n); val v3 = IntArray(3)
            for (i in 0 until n) {
                val u = (i / (n - 1f) - 0.5f) * long
                for (k in 0..2) {
                    val v = side * (short / 2f + 1.5f + 1.5f * k)
                    val x = if (upright) v else u; val y = if (upright) u else v
                    v3[k] = px[Math.round(box.cy + x * s + y * c).coerceIn(0, h - 1) * w + Math.round(box.cx + x * c - y * s).coerceIn(0, w - 1)]
                }
                val m = medianRgb(v3, 3)
                if (gap(m, paper) <= 40) { out[i] = m; ok[i] = true; good++ }
            }
            if (good == 0) return null
            // Where another text or a rule touches the edge, the nearest clean colors on both sides stand in.
            var last = -1
            for (i in 0 until n) if (ok[i]) {
                if (last < 0) {
                    for (k in 0 until i) out[k] = out[i]
                } else {
                    for (k in last + 1 until i) out[k] = mix(out[last], out[i], (k - last).toFloat() / (i - last))
                }
                last = i
            }
            for (k in last + 1 until n) out[k] = out[last]
            return smooth(out, max(5, (min(box.w, box.h) * 0.8f).toInt()))
        }
        val a0 = edge(-1); val b0 = edge(1)
        val flat = IntArray(n) { paper }
        val a = a0 ?: b0 ?: flat; val b = b0 ?: a0 ?: flat
        val r = MenuBox(box.cx, box.cy, bw, bh, box.turn).bounds()
        val l = r[0].toInt().coerceIn(0, w - 1); val t = r[1].toInt().coerceIn(0, h - 1); val rr = (r[2] + 1f).toInt().coerceIn(l, w); val bb = (r[3] + 1f).toInt().coerceIn(t, h)
        if (rr <= l || bb <= t) return null
        for (y in t until bb) for (x in l until rr) {
            val dx = x - box.cx; val dy = y - box.cy
            val along = dx * c + dy * s; val across = -dx * s + dy * c
            val u = if (upright) across else along; val v = if (upright) along else across
            if (abs(u) > long / 2f || abs(v) > short / 2f) continue
            val i = Math.round((u / long + 0.5f) * (n - 1)).coerceIn(0, n - 1)
            patch[y * w + x] = mix(a[i], b[i], v / short + 0.5f) or (0xFF shl 24)
        }
        return intArrayOf(l, t, rr, bb)
    }

    /** Takes the paint back off [r]: what is printed there stays in sight. */
    fun uncover(box: MenuBox) {
        val r = box.bounds(); val rad = Math.toRadians(box.turn.toDouble()); val c = cos(rad).toFloat(); val s = sin(rad).toFloat()
        for (y in max(0, r[1].toInt())..min(h - 1, r[3].toInt())) for (x in max(0, r[0].toInt())..min(w - 1, r[2].toInt())) {
            val dx = x - box.cx; val dy = y - box.cy
            if (abs(dx * c + dy * s) <= box.w / 2 + 1f && abs(-dx * s + dy * c) <= box.h / 2 + 1f) patch[y * w + x] = 0
        }
    }

    /** What lies under a drawn text once the originals are painted over: its middle color, and the share of points far from it. */
    fun ground(r: FloatArray): Pair<Int, Float>? {
        val l = r[0].toInt().coerceIn(0, w - 1); val t = r[1].toInt().coerceIn(0, h - 1); val rr = r[2].toInt().coerceIn(l, w - 1); val b = r[3].toInt().coerceIn(t, h - 1)
        val step = max(1, kotlin.math.sqrt((rr - l + 1) * (b - t + 1) / 3000f).toInt())
        val s = Samples()
        var y = t; while (y <= b) { var x = l; while (x <= rr) { val i = y * w + x; s.add(if (patch[i] != 0) patch[i] else px[i]); x += step }; y += step }
        if (s.n == 0) return null
        val m = s.median()
        return m to s.share { gap(it, m) > 44 }
    }

    /** Fills [box] with [paper]: for print over a picture, where the paper cannot be carried across. Never larger than the print. */
    fun fill(box: MenuBox, paper: Int): IntArray? {
        val r = box.bounds(); val rad = Math.toRadians(box.turn.toDouble()); val c = cos(rad).toFloat(); val s = sin(rad).toFloat()
        val l = r[0].toInt().coerceIn(0, w - 1); val t = r[1].toInt().coerceIn(0, h - 1); val rr = (r[2] + 1f).toInt().coerceIn(l, w); val bb = (r[3] + 1f).toInt().coerceIn(t, h)
        if (rr <= l || bb <= t) return null
        for (y in t until bb) for (x in l until rr) {
            val dx = x - box.cx; val dy = y - box.cy
            if (abs(dx * c + dy * s) <= box.w / 2 && abs(-dx * s + dy * c) <= box.h / 2) patch[y * w + x] = paper or (0xFF shl 24)
        }
        return intArrayOf(l, t, rr, bb)
    }

    /** The photo itself inside [r]. */
    fun cut(r: FloatArray): MenuCut? {
        val l = r[0].toInt().coerceIn(0, w - 1); val t = r[1].toInt().coerceIn(0, h - 1); val cw = r[2].toInt().coerceIn(l + 1, w) - l; val ch = r[3].toInt().coerceIn(t + 1, h) - t
        return if (cw < 4 || ch < 4) null else MenuCut(cw, ch, IntArray(cw * ch) { px[(t + it / cw) * w + l + it % cw] or (0xFF shl 24) })
    }

    /** A growing list of colors with the few statistics the layout asks for. */
    private class Samples {
        private var v = IntArray(1024)
        var n = 0
        fun add(c: Int) { if (n == v.size) v = v.copyOf(n * 2); v[n++] = c }
        fun median(): Int = medianRgb(v, n)
        inline fun share(test: (Int) -> Boolean): Float { var k = 0; for (i in 0 until n) if (test(v[i])) k++; return k.toFloat() / n }

        /** The middle color of the commonest coarse tone. */
        fun commonest(): Int {
            val count = HashMap<Int, Int>()
            for (i in 0 until n) { val k = tone(v[i]); count[k] = (count[k] ?: 0) + 1 }
            val best = count.maxByOrNull { it.value }?.key ?: return median()
            val s = Samples(); for (i in 0 until n) if (tone(v[i]) == best) s.add(v[i])
            return s.median()
        }

        /** The middle color of the samples farthest from [paper]: the cores of the strokes, not their soft edges. */
        fun farthest(paper: Int): Int? {
            val hist = IntArray(766); var far = 0
            for (i in 0 until n) if (gap(v[i], paper) > 70) { hist[apart(v[i], paper)]++; far++ }
            if (far < 8) return null
            var cut = 765; var have = 0
            while (cut > 0 && have < far * 0.3f) have += hist[cut--]
            val s = Samples(); for (i in 0 until n) if (apart(v[i], paper) > cut && gap(v[i], paper) > 70) s.add(v[i])
            return s.median()
        }

        private fun tone(c: Int) = (((c shr 16) and 0xFF) / 24) * 10000 + (((c shr 8) and 0xFF) / 24) * 100 + (c and 0xFF) / 24
        private fun apart(a: Int, b: Int) = abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) + abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) + abs((a and 0xFF) - (b and 0xFF))
    }

    companion object {

        fun rgb(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

        /** The largest difference of any channel. */
        fun gap(a: Int, b: Int): Int = max(
            max(abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)), abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF))), abs((a and 0xFF) - (b and 0xFF)),
        )

        fun mix(a: Int, b: Int, t: Float): Int {
            fun m(s: Int) = (((a shr s) and 0xFF) + (((b shr s) and 0xFF) - ((a shr s) and 0xFF)) * t + 0.5f).toInt().coerceIn(0, 255)
            return rgb(m(16), m(8), m(0))
        }

        fun medianRgb(v: IntArray, n: Int): Int {
            var out = 0
            for (s in intArrayOf(16, 8, 0)) {
                val hist = IntArray(256)
                for (i in 0 until n) hist[(v[i] shr s) and 0xFF]++
                var left = n / 2; var k = 0
                while (left >= hist[k]) left -= hist[k++]
                out = out or (k shl s)
            }
            return out or (0xFF shl 24)
        }

        private fun smooth(v: IntArray, k: Int): IntArray {
            val n = v.size; val half = k / 2; val out = IntArray(n)
            for (s in intArrayOf(16, 8, 0)) {
                val sum = IntArray(n + 1)
                for (i in 0 until n) sum[i + 1] = sum[i] + ((v[i] shr s) and 0xFF)
                for (i in 0 until n) { val a = max(0, i - half); val b = min(n, i + half + 1); out[i] = out[i] or (((sum[b] - sum[a]) / (b - a)) shl s) }
            }
            return out
        }

        private val LINEAR = FloatArray(256) { val v = it / 255f; if (v <= 0.03928f) v / 12.92f else Math.pow(((v + 0.055f) / 1.055f).toDouble(), 2.4).toFloat() }

        /** Relative luminance and contrast as the reading rules define them (WCAG). */
        fun luminance(c: Int): Float = 0.2126f * LINEAR[(c shr 16) and 0xFF] + 0.7152f * LINEAR[(c shr 8) and 0xFF] + 0.0722f * LINEAR[c and 0xFF]

        fun contrast(a: Int, b: Int): Float { val x = luminance(a); val y = luminance(b); return (max(x, y) + 0.05f) / (min(x, y) + 0.05f) }

        /** [ink] in its own hue, moved toward white or black until it stands [need] : 1 against [paper]. */
        fun readable(ink: Int, paper: Int, need: Float = 5f): Int {
            if (contrast(ink, paper) >= need) return ink or (0xFF shl 24)
            val white = -1; val black = 0xFF shl 24
            val cw = contrast(white, paper); val cb = contrast(black, paper)
            val lighter = luminance(ink) > luminance(paper)
            // White on a red board stays white: the print's own side is kept as long as it can be read at all.
            if (lighter && cw < need && cw >= 3.5f) return white
            if (!lighter && cb < need && cb >= 3.5f) return black
            val to = if (lighter && cw >= need) white else if (!lighter && cb >= need) black else if (cw >= cb) white else black
            for (k in 1..20) { val c = mix(ink, to, k / 20f); if (contrast(c, paper) >= need) return c }
            return to
        }
    }
}
