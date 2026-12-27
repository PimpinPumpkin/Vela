package app.vela.core.phototext

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The arithmetic of the text reader (PaddleOCR's PP-OCR detection and recognition): boxes out of the detection's
 * probability map, text out of the recognition's scores, and a box placed on the photo as a [PhotoLine].
 */
object OfflineOcrMath {
    const val DB_THRESHOLD = 0.3f
    const val DB_BOX_SCORE = 0.5f
    const val DB_UNCLIP = 1.6f
    const val DB_MIN_PIXELS = 16
    /** Recognition strips are this tall; their width keeps the crop's aspect, capped. */
    const val REC_HEIGHT = 48
    const val REC_MAX_WIDTH = 2560
    /** Lines read with less mean confidence than this are dropped as noise. */
    const val MIN_LINE_CONFIDENCE = 0.5f
    /** The upright box wins when its area is at most this times the tightest rotated one. */
    const val UPRIGHT_SLACK = 1.15f

    /**
     * DB post-process: threshold [DB_THRESHOLD] with a 2x2 dilation, 8-connected components of at least
     * [DB_MIN_PIXELS], the minimum-area rotated rectangle of each, mean probability inside >= [DB_BOX_SCORE], unclip by
     * area * [DB_UNCLIP] / perimeter, sides of at least 3 px before and 5 px after. Boxes come back in image pixels
     * (scaled by [sx], [sy]) as tl, tr, br, bl.
     */
    fun dbBoxes(prob: FloatArray, w: Int, h: Int, sx: Float = 1f, sy: Float = 1f): List<FloatArray> {
        require(prob.size >= w * h)
        val m = BooleanArray(w * h)
        val t = DB_THRESHOLD
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (prob[i] > t || (x > 0 && prob[i - 1] > t) || (y > 0 && prob[i - w] > t) || (x > 0 && y > 0 && prob[i - w - 1] > t)) m[i] = true
        }
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        val out = ArrayList<FloatArray>()
        for (st in 0 until w * h) {
            if (!m[st] || seen[st]) continue
            var sp = 0; stack[sp++] = st; seen[st] = true
            val rowMin = HashMap<Int, Int>(); val rowMax = HashMap<Int, Int>(); var cnt = 0
            while (sp > 0) {
                val i = stack[--sp]; val x = i % w; val y = i / w; cnt++
                rowMin[y] = min(rowMin[y] ?: x, x); rowMax[y] = max(rowMax[y] ?: x, x)
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx; val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val j = ny * w + nx
                    if (m[j] && !seen[j]) { seen[j] = true; stack[sp++] = j }
                }
            }
            if (cnt < DB_MIN_PIXELS) continue
            // Each row's two ends (plus half a pixel outward) outline the component; the hull of these is exact.
            val pts = ArrayList<FloatArray>()
            for ((y, x0) in rowMin) {
                val x1 = rowMax[y]!!
                pts.add(floatArrayOf(x0.toFloat(), y.toFloat())); pts.add(floatArrayOf(x1.toFloat(), y.toFloat()))
            }
            var r = minAreaRect(pts) ?: continue
            // A blocky region (a big sign whose letters merged into one blob) has many near-minimal rectangles, and the
            // hull's tightest one can be tilted 10 degrees or more while the sign is level: the overlay then drew a level
            // sign's English askew. Keep the upright box whenever it is nearly as tight; a thin tilted line still tilts.
            val x0 = rowMin.values.min(); val x1 = rowMax.values.max(); val y0 = rowMin.keys.min(); val y1 = rowMin.keys.max()
            val upW = (x1 - x0 + 1).toFloat(); val upH = (y1 - y0 + 1).toFloat()
            if (abs(r[4]) > 0f && upW * upH <= UPRIGHT_SLACK * r[2] * r[3]) {
                r = floatArrayOf((x0 + x1) / 2f, (y0 + y1) / 2f, upW, upH, 0f)
            }
            if (min(r[2], r[3]) < 3f) continue
            val cx = r[0]; val cy = r[1]; val rw = r[2]; val rh = r[3]; val ang = r[4]
            val ca = cos(ang); val sa = sin(ang)
            var sum = 0f; var n = 0
            val rad = (hypot(rw, rh) / 2).toInt() + 1
            for (yy in max(0, cy.toInt() - rad)..min(h - 1, cy.toInt() + rad)) for (xx in max(0, cx.toInt() - rad)..min(w - 1, cx.toInt() + rad)) {
                val u = (xx - cx) * ca + (yy - cy) * sa; val v = -(xx - cx) * sa + (yy - cy) * ca
                if (abs(u) <= rw / 2 && abs(v) <= rh / 2) { sum += prob[yy * w + xx]; n++ }
            }
            if (n == 0 || sum / n < DB_BOX_SCORE) continue
            val d = rw * rh * DB_UNCLIP / (2 * (rw + rh))
            val hw = rw / 2 + d; val hh = rh / 2 + d
            if (min(2 * hw, 2 * hh) < 5f) continue
            fun pt(u: Float, v: Float) = floatArrayOf((cx + u * ca - v * sa) * sx, (cy + u * sa + v * ca) * sy)
            out += orderCorners(listOf(pt(-hw, -hh), pt(hw, -hh), pt(hw, hh), pt(-hw, hh)))
        }
        return out
    }

    /** Four points as tl, tr, br, bl (flattened x, y): the two leftmost are the left side, each side ordered by y. */
    fun orderCorners(c: List<FloatArray>): FloatArray {
        val byX = c.sortedBy { it[0] }
        val left = byX.take(2).sortedBy { it[1] }; val right = byX.drop(2).sortedBy { it[1] }
        return floatArrayOf(left[0][0], left[0][1], right[0][0], right[0][1], right[1][0], right[1][1], left[1][0], left[1][1])
    }

    /** Minimum-area rectangle over the convex hull: (cx, cy, w, h, angle radians), w along the angle. Null under 3 points. */
    fun minAreaRect(p: List<FloatArray>): FloatArray? {
        val s = p.sortedWith(compareBy({ it[0] }, { it[1] }))
        if (s.size < 3) return null
        fun cross(o: FloatArray, a: FloatArray, b: FloatArray) = (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
        val hull = ArrayList<FloatArray>()
        for (q in s) { while (hull.size >= 2 && cross(hull[hull.size - 2], hull.last(), q) <= 0) hull.removeAt(hull.size - 1); hull.add(q) }
        val lo = hull.size + 1
        for (q in s.reversed().drop(1)) { while (hull.size >= lo && cross(hull[hull.size - 2], hull.last(), q) <= 0) hull.removeAt(hull.size - 1); hull.add(q) }
        hull.removeAt(hull.size - 1)
        if (hull.size < 2) return null
        var best: FloatArray? = null; var bestA = Float.MAX_VALUE
        for (i in hull.indices) {
            val a = hull[i]; val b = hull[(i + 1) % hull.size]
            val ang = atan2(b[1] - a[1], b[0] - a[0]); val ca = cos(ang); val sa = sin(ang)
            var u0 = Float.MAX_VALUE; var u1 = -Float.MAX_VALUE; var v0 = Float.MAX_VALUE; var v1 = -Float.MAX_VALUE
            for (q in hull) {
                val u = q[0] * ca + q[1] * sa; val v = -q[0] * sa + q[1] * ca
                u0 = min(u0, u); u1 = max(u1, u); v0 = min(v0, v); v1 = max(v1, v)
            }
            // Pixel centers to pixel edges: a 1-pixel-thick run is 1 px wide, not 0.
            val area = (u1 - u0 + 1) * (v1 - v0 + 1)
            if (area < bestA) {
                bestA = area; val mu = (u0 + u1) / 2; val mv = (v0 + v1) / 2
                best = floatArrayOf(mu * ca - mv * sa, mu * sa + mv * ca, u1 - u0 + 1, v1 - v0 + 1, ang)
            }
        }
        // Prefer the rectangle whose long side is closest to horizontal, so a line's "width" runs along the text.
        val r = best ?: return null
        var ang = r[4]; var rw = r[2]; var rh = r[3]
        while (ang > Math.PI / 2) ang -= Math.PI.toFloat()
        while (ang <= -Math.PI / 2) ang += Math.PI.toFloat()
        if (ang > Math.PI / 4) { ang -= (Math.PI / 2).toFloat(); val t = rw; rw = rh; rh = t }
        else if (ang < -Math.PI / 4) { ang += (Math.PI / 2).toFloat(); val t = rw; rw = rh; rh = t }
        return floatArrayOf(r[0], r[1], rw, rh, ang)
    }

    /**
     * Greedy CTC decode of one strip: argmax per step, blank (index 0) and repeats dropped, class k maps to dict[k - 1]
     * (an index past the dictionary is the space PaddleOCR appends). Confidence is the mean kept probability (the
     * recognizer's softmax output). Returns the text and its confidence.
     */
    fun ctcDecode(logits: FloatArray, offset: Int, steps: Int, classes: Int, dict: List<String>): Pair<String, Float> {
        val sb = StringBuilder(); var prev = 0; var conf = 0f; var kept = 0
        for (t in 0 until steps) {
            val base = offset + t * classes
            var bi = 0; var bv = logits[base]
            for (c in 1 until classes) if (logits[base + c] > bv) { bv = logits[base + c]; bi = c }
            // The PP-OCRv5 readers list their space as an empty last entry.
            if (bi != 0 && bi != prev) { sb.append(dict.getOrNull(bi - 1)?.ifEmpty { " " } ?: " "); conf += bv; kept++ }
            prev = bi
        }
        return sb.toString().trim() to (if (kept > 0) conf / kept else 0f)
    }

    /** The recognition strip size for a box: [REC_HEIGHT] tall, width by aspect; vertical boxes are turned upright. */
    fun stripWidth(boxW: Float, boxH: Float): Int {
        val vertical = boxH >= 1.5f * boxW
        val ow = if (vertical) boxH else boxW; val oh = if (vertical) boxW else boxH
        return min(REC_MAX_WIDTH, max(8, kotlin.math.ceil(REC_HEIGHT * ow / max(oh, 1f)).toInt()))
    }

    /** Detection input size: the image scaled to [longSide] and rounded to multiples of 32 (the DB network's stride). */
    fun detInputSize(w: Int, h: Int, longSide: Int): IntArray {
        val sc = longSide.toFloat() / max(1, max(w, h))
        val iw = max(1, Math.round(w * sc)); val ih = max(1, Math.round(h * sc))
        return intArrayOf(iw, ih, max(32, Math.round(iw / 32f) * 32), max(32, Math.round(ih / 32f) * 32))
    }

    /** Reading order: rows of about one line height, then left to right. */
    fun readingOrder(lines: List<OfflineLine>): List<OfflineLine> {
        if (lines.isEmpty()) return lines
        val hs = lines.map { max(1f, min(it.width, it.height)) }.sorted()
        val row = hs[hs.size / 2]
        return lines.sortedWith(compareBy<OfflineLine>({ (it.cy / row).toInt() }, { it.cx }))
    }

    /**
     * One recognized and translated line as the overlay's [PhotoLine]: center, size and clockwise angle in 0..1 photo
     * coordinates: width over the image width, height over the image height.
     * Vertical boxes keep their upright geometry, so the overlay sees them as vertical blocks.
     */
    fun toPhotoLine(line: OfflineLine, translated: String, imgW: Int, imgH: Int): PhotoLine {
        val c = line.corners
        val vertical = line.vertical
        val angle = if (vertical) 0.0 else Math.toDegrees(atan2((c[3] - c[1]).toDouble(), (c[2] - c[0]).toDouble()))
        val w = if (vertical) line.right - line.left else line.width
        val h = if (vertical) line.bottom - line.top else line.height
        return PhotoLine(
            quad = PhotoQuad(line.cx / imgW, line.cy / imgH, w / imgW, h / imgH, angle.toFloat()),
            original = line.text,
            translated = translated,
            textColorArgb = 0xFF000000L,
            backgroundColorArgb = 0xFFFFFFFFL,
            alignment = if (OfflineScriptText.rightToLeft(line.text)) PhotoTextAlignment.RIGHT else PhotoTextAlignment.LEFT,
        )
    }
}
