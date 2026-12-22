package app.vela.ui.place

import app.vela.core.phototext.PhotoQuad
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Timing and geometry constants for the photo translate sweep. Draw phase only; no recomposition per frame. */
internal object PhotoTranslateAnim {
    const val SWEEP_MS = 450 // first diagonal sweep, top-left to bottom-right
    const val REPEAT_MS = 2400 // slow repeat while the request is in flight
    const val REVEAL_MS = 900 // second sweep that cross-fades each line in
    const val LINE_FADE_MS = 120 // per-line cross-fade inside the reveal sweep
    const val OFF_FADE_MS = 150 // turning the toggle off
    const val REDUCED_FADE_MS = 150 // whole effect when the system removes animations
    const val BAND_WIDTH = 0.12f // share of the photo diagonal (pinned by PhotoTranslateMathTest)
    const val BAND_ALPHA = 0.18f // pinned by PhotoTranslateMathTest; the drawn band uses the VISIBLE_* values below
    const val VISIBLE_WIDTH = 0.20f // drawn band width, share of the photo diagonal
    const val VISIBLE_CORE_ALPHA = 0.34f // white core; the dark halo under it keeps the band visible on bright photos
    const val BAND_SHADE_ALPHA = 0.26f // dark halo that darkens bright areas
    const val EDGE_ALPHA = 0.85f // thin bright leading edge
    const val REPEAT_ALPHA = 0.08f
}

/** Position of a point on the top-left to bottom-right sweep axis, 0 at the start corner, 1 at the end. */
internal fun sweepProjection(centerX: Float, centerY: Float): Float =
    ((centerX + centerY) / 2f).coerceIn(0f, 1f)

/**
 * Alpha of one line during the reveal sweep. [sweepProgress] runs 0..1 over REVEAL_MS; each line
 * starts fading when the sweep reaches its projection and takes LINE_FADE_MS to finish.
 */
internal fun lineRevealAlpha(projection: Float, sweepProgress: Float): Float {
    val span = (PhotoTranslateAnim.REVEAL_MS - PhotoTranslateAnim.LINE_FADE_MS).coerceAtLeast(1).toFloat()
    val start = projection * span / PhotoTranslateAnim.REVEAL_MS
    val fade = PhotoTranslateAnim.LINE_FADE_MS.toFloat() / PhotoTranslateAnim.REVEAL_MS
    return ((sweepProgress - start) / fade).coerceIn(0f, 1f)
}

/** The font size that fits measured text inside a quad: fill the height, never overflow the width. */
internal fun fittedFontPx(widthAtRef: Float, heightAtRef: Float, refPx: Float, maxWidth: Float, maxHeight: Float): Float {
    if (widthAtRef <= 0f || heightAtRef <= 0f || refPx <= 0f) return refPx
    val byHeight = maxHeight / heightAtRef
    val byWidth = maxWidth / widthAtRef
    return refPx * minOf(byHeight, byWidth)
}

/** Last resort when even the smallest readable size overflows: trim with an ellipsis until it fits. */
internal fun ellipsizeToFit(text: String, maxWidth: Float, measure: (String) -> Float): String {
    if (measure(text) <= maxWidth) return text
    var end = text.length
    while (end > 0) {
        val candidate = text.substring(0, end).trimEnd() + "…"
        if (measure(candidate) <= maxWidth) return candidate
        end--
    }
    return "…"
}

// --- Standard font tiers ---
internal const val TIER_HEIGHT_TOLERANCE = 0.15f
internal const val TIER_MAX_TIERS = 4
internal const val TIER_ELLIPSIZE_FLOOR = 0.60f

/** One line's sizing inputs: box height, height-only size, width-fitted size, block/column key. */
internal data class TierLineInput(val heightPx: Float, val nominalPx: Float, val fittedPx: Float, val blockKey: Int)

/** Column key for overlay grouping: same alignment band and same horizontal third share a column. */
internal fun columnBlockKey(centerX: Float, alignmentOrdinal: Int): Int =
    alignmentOrdinal * 10 + (centerX * 3f).toInt().coerceIn(0, 2)

/** Tier size for one group: smallest fitted size, floored at 60% of the smallest nominal size. */
internal fun tierSizeForGroup(members: List<TierLineInput>): Float {
    if (members.isEmpty()) return 0f
    val nominal = members.minOf { it.nominalPx }
    val fitted = members.minOf { it.fittedPx }
    val floor = nominal * TIER_ELLIPSIZE_FLOOR
    return maxOf(fitted, floor)
}

/** True when a line still overflows at the tier size and must ellipsize instead of shrinking the tier. */
internal fun needsEllipsizeAtTier(fittedPx: Float, tierPx: Float): Boolean = fittedPx < tierPx - 0.5f

/**
 * Assigns one font size per line. Lines in the same block whose heights are within 15% share the
 * smallest fitted size; taller lines form their own tiers; tiers are merged nearest-first to at most 4.
 */
internal fun tierFontSizes(inputs: List<TierLineInput>): List<Float> {
    if (inputs.isEmpty()) return emptyList()
    // Cluster within each block by height (sorted, new tier when >15% above the tier's smallest height).
    val tiers = ArrayList<MutableList<Int>>()
    val byBlock = inputs.indices.groupBy { inputs[it].blockKey }
    for ((_, idxs) in byBlock) {
        val sorted = idxs.sortedBy { inputs[it].heightPx }
        var cur = ArrayList<Int>()
        var base = 0f
        for (i in sorted) {
            val h = inputs[i].heightPx
            if (cur.isEmpty() || h > base * (1f + TIER_HEIGHT_TOLERANCE)) {
                if (cur.isNotEmpty()) tiers += cur
                cur = arrayListOf(i); base = h
            } else cur += i
        }
        if (cur.isNotEmpty()) tiers += cur
    }
    // Cap at 4 tiers: merge the pair with the closest average heights until the cap is met.
    while (tiers.size > TIER_MAX_TIERS) {
        var bestA = -1; var bestB = -1; var bestRatio = Float.MAX_VALUE
        for (a in tiers.indices) for (b in a + 1 until tiers.size) {
            val ha = tiers[a].map { inputs[it].heightPx }.average().toFloat()
            val hb = tiers[b].map { inputs[it].heightPx }.average().toFloat()
            val ratio = if (minOf(ha, hb) > 0f) maxOf(ha, hb) / minOf(ha, hb) else Float.MAX_VALUE
            if (ratio < bestRatio) { bestRatio = ratio; bestA = a; bestB = b }
        }
        if (bestA < 0) break
        tiers[bestA].addAll(tiers[bestB]); tiers.removeAt(bestB)
    }
    val out = FloatArray(inputs.size)
    for (tier in tiers) {
        val size = tierSizeForGroup(tier.map { inputs[it] })
        for (i in tier) out[i] = size
    }
    return out.toList()
}

// --- Local background sampling ---
internal const val PATCH_FEATHER_FRACTION = 0.20f
internal const val PATCH_PAD_FRACTION = 0.08f
internal const val GRADIENT_MIN_CHANNEL_DIFF = 24

/** Per-channel median of ARGB ints; alpha forced opaque. Empty input returns null. */
internal fun medianArgb(colors: List<Int>): Int? {
    if (colors.isEmpty()) return null
    fun med(shift: Int): Int {
        val v = colors.map { (it shr shift) and 0xFF }.sorted()
        return v[v.size / 2]
    }
    return (0xFF shl 24) or (med(16) shl 16) or (med(8) shl 8) or med(0)
}

internal fun ringColors(
    pixels: IntArray, imgW: Int, imgH: Int,
    left: Int, top: Int, right: Int, bottom: Int, ringPx: Int, leftHalf: Boolean?,
): List<Int> {
    if (imgW <= 0 || imgH <= 0 || pixels.size < imgW * imgH) return emptyList()
    val oL = (left - ringPx).coerceAtLeast(0); val oT = (top - ringPx).coerceAtLeast(0)
    val oR = (right + ringPx).coerceAtMost(imgW - 1); val oB = (bottom + ringPx).coerceAtMost(imgH - 1)
    val midX = (left + right) / 2
    val out = ArrayList<Int>()
    var y = oT
    while (y <= oB) {
        var x = oL
        while (x <= oR) {
            val inside = x in left..right && y in top..bottom
            val halfOk = leftHalf == null || (if (leftHalf) x < midX else x >= midX)
            if (!inside && halfOk) out += pixels[y * imgW + x]
            x++
        }
        y++
    }
    // Cap work on large rings: keep an even stride once past ~4000 samples.
    if (out.size <= 4000) return out
    val step = out.size / 4000 + 1
    return out.filterIndexed { i, _ -> i % step == 0 }
}

/** Median color of the thin ring just outside a line box, as ARGB Long; null when no ring pixels exist. */
internal fun sampledBackgroundArgb(
    pixels: IntArray, imgW: Int, imgH: Int, left: Int, top: Int, right: Int, bottom: Int, ringPx: Int,
): Long? = medianArgb(ringColors(pixels, imgW, imgH, left, top, right, bottom, ringPx, null))?.toLong()?.and(0xFFFFFFFFL)

/** Left/right ring medians for a two-stop gradient on gradient or glare backgrounds. */
internal fun sampledGradientEndsArgb(
    pixels: IntArray, imgW: Int, imgH: Int, left: Int, top: Int, right: Int, bottom: Int, ringPx: Int,
): Pair<Long, Long>? {
    val l = medianArgb(ringColors(pixels, imgW, imgH, left, top, right, bottom, ringPx, true)) ?: return null
    val r = medianArgb(ringColors(pixels, imgW, imgH, left, top, right, bottom, ringPx, false)) ?: return null
    return (l.toLong() and 0xFFFFFFFFL) to (r.toLong() and 0xFFFFFFFFL)
}

/** True when the two sampled ends differ enough that a solid patch would show as a label. */
internal fun gradientDiffers(leftArgb: Long, rightArgb: Long): Boolean {
    for (shift in listOf(16, 8, 0)) {
        val d = kotlin.math.abs(((leftArgb shr shift) and 0xFF) - ((rightArgb shr shift) and 0xFF)).toInt()
        if (d > GRADIENT_MIN_CHANNEL_DIFF) return true
    }
    return false
}

/** Soft alpha falloff across the feather band: 1 at the patch edge, 0 at the feather's outer edge. */
internal fun featherAlpha(distancePx: Float, featherPx: Float, baseAlpha: Float): Float {
    if (featherPx <= 0f) return baseAlpha
    val t = (distancePx / featherPx).coerceIn(0f, 1f)
    val smooth = 1f - t * t * (3f - 2f * t)
    return baseAlpha * smooth
}

internal fun argbLuminance(argb: Long): Float {
    val r = ((argb shr 16) and 0xFF).toFloat() / 255f
    val g = ((argb shr 8) and 0xFF).toFloat() / 255f
    val b = (argb and 0xFF).toFloat() / 255f
    return 0.299f * r + 0.587f * g + 0.114f * b
}

internal fun contrastRatio(a: Long, b: Long): Float {
    val la = argbLuminance(a); val lb = argbLuminance(b)
    val hi = maxOf(la, lb); val lo = minOf(la, lb)
    return (hi + 0.05f) / (lo + 0.05f)
}

/** Original ink when it contrasts with the background, else black or white, whichever contrasts more. */
internal fun inkForBackground(backgroundArgb: Long, inkArgb: Long): Long {
    if (contrastRatio(backgroundArgb, inkArgb) >= 3f) return inkArgb
    val black = 0xFF000000L; val white = 0xFFFFFFFFL
    return if (contrastRatio(backgroundArgb, black) >= contrastRatio(backgroundArgb, white)) black else white
}

// --- Large-line fitting (banner text must never become dots or a mismatched patch) ---
/** Two-line fallback size as a share of the one-line height size; two lines then fit the quad height. */
internal const val TWO_LINE_SIZE_FRACTION = 0.48f
internal const val PATCH_RING_MAX_PX = 8

/** Width of the sampled background ring: a share of the line height, capped so a big banner line samples its own banner. */
internal fun patchRingPx(lineHeightPx: Float): Int = (lineHeightPx * 0.15f).toInt().coerceIn(2, PATCH_RING_MAX_PX)

/** How one line is drawn: its text parts (one or two lines) at one size. */
internal data class LineFit(val parts: List<String>, val sizePx: Float)

/**
 * Chooses how to draw [text] in a quad [maxWidth] wide whose one-line size is [nominalPx] (height only).
 * One line at [tierPx] when it fits; else two lines at [TWO_LINE_SIZE_FRACTION] of the nominal size when both
 * halves fit the width; else null: the caller leaves the photo's own text untouched (no patch, never dots).
 * [measure] gives the width of a string at a size.
 */
internal fun fitLineText(text: String, tierPx: Float, nominalPx: Float, maxWidth: Float, measure: (String, Float) -> Float): LineFit? {
    val t = text.trim()
    if (t.isEmpty() || maxWidth <= 0f || tierPx <= 0f) return null
    if (measure(t, tierPx) <= maxWidth) return LineFit(listOf(t), tierPx)
    val two = minOf(tierPx, nominalPx * TWO_LINE_SIZE_FRACTION)
    if (two <= 0f) return null
    val words = t.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.size < 2) return null
    var best: List<String>? = null
    var bestWidth = Float.MAX_VALUE
    for (cut in 1 until words.size) {
        val a = words.subList(0, cut).joinToString(" ")
        val b = words.subList(cut, words.size).joinToString(" ")
        val worst = maxOf(measure(a, two), measure(b, two))
        if (worst <= maxWidth && worst < bestWidth) { best = listOf(a, b); bestWidth = worst }
    }
    return best?.let { LineFit(it, two) }
}

// --- Backdrop choice, clamping, cleaning, vertical blocks ---
/** What sits behind a translated line: the sign's own color, or nothing (outlined text) on a busy region. */
internal sealed interface Backdrop {
    data class Fill(val argb: Long) : Backdrop
    object Outline : Backdrop
}

/** A ring pixel counts as "off" when any channel differs from the ring median by more than this. */
internal const val BACKDROP_CHANNEL_TOLERANCE = 40
/** More than this share of off pixels means a busy region: no fill, outlined text. */
internal const val BACKDROP_MAX_OFF_SHARE = 0.20f

/** Uniform ring: fill with its median color. Mixed or empty ring: outline mode. Pure. */
internal fun chooseBackdrop(ring: List<Int>): Backdrop {
    val median = medianArgb(ring) ?: return Backdrop.Outline
    var off = 0
    for (c in ring) {
        for (shift in intArrayOf(16, 8, 0)) {
            if (abs(((c shr shift) and 0xFF) - ((median shr shift) and 0xFF)) > BACKDROP_CHANNEL_TOLERANCE) { off++; break }
        }
    }
    return if (off.toFloat() / ring.size <= BACKDROP_MAX_OFF_SHARE) Backdrop.Fill(median.toLong() and 0xFFFFFFFFL) else Backdrop.Outline
}

/** Backdrop from the pixels just outside a box (the ring), per line. */
internal fun sampledBackdrop(
    pixels: IntArray, imgW: Int, imgH: Int, left: Int, top: Int, right: Int, bottom: Int, ringPx: Int,
): Backdrop = chooseBackdrop(ringColors(pixels, imgW, imgH, left, top, right, bottom, ringPx, null))

/** Pixel bounds (left, top, right, bottom) of the rotated quad's axis-aligned box, clamped to the image. */
internal fun rotatedBoundsPx(q: PhotoQuad, imgW: Int, imgH: Int): IntArray {
    val rad = Math.toRadians(q.angleDegrees.toDouble())
    val c = abs(cos(rad)).toFloat(); val s = abs(sin(rad)).toFloat()
    val ex = (q.width * c + q.height * s) / 2f
    val ey = (q.width * s + q.height * c) / 2f
    val left = ((q.centerX - ex) * imgW).toInt().coerceIn(0, imgW - 1)
    val top = ((q.centerY - ey) * imgH).toInt().coerceIn(0, imgH - 1)
    val right = ((q.centerX + ex) * imgW).toInt().coerceIn(left, imgW - 1)
    val bottom = ((q.centerY + ey) * imgH).toInt().coerceIn(top, imgH - 1)
    return intArrayOf(left, top, right, bottom)
}

/** Outline color for text with the given ink: black around light ink, white around dark ink. */
internal fun outlineColorFor(inkArgb: Long): Long = if (argbLuminance(inkArgb) > 0.5f) 0xFF000000L else 0xFFFFFFFFL

/** Soft edge of a fill patch: 1 to 2 pixels, never a blob. */
internal fun softEdgePx(lineHeightPx: Float): Float = (lineHeightPx * 0.04f).coerceIn(1f, 2f)

/**
 * Clips a quad (0..1 coordinates) to the photo: the part of its rotated bounding box that lies outside is cut
 * off and the box shrinks to what remains, so text fitted to it can never sit across the photo edge.
 * Returns null when nothing visible remains. A box already inside comes back unchanged.
 */
internal fun clampQuadToPhoto(q: PhotoQuad): PhotoQuad? {
    val rad = Math.toRadians(q.angleDegrees.toDouble())
    val c = abs(cos(rad)).toFloat(); val s = abs(sin(rad)).toFloat()
    val ex = (q.width * c + q.height * s) / 2f
    val ey = (q.width * s + q.height * c) / 2f
    if (ex <= 0f || ey <= 0f) return null
    val l = maxOf(0f, q.centerX - ex); val r = minOf(1f, q.centerX + ex)
    val t = maxOf(0f, q.centerY - ey); val b = minOf(1f, q.centerY + ey)
    if (r - l <= 0.002f || b - t <= 0.002f) return null
    val swap = s > c
    var w = q.width; var h = q.height
    // Shrink the box along the axis that carries each overflowing direction, so its rotated extent fits exactly.
    if (r - l < 2f * ex - 1e-6f) { if (!swap) w = ((r - l) - h * s) / c else h = ((r - l) - w * c) / s }
    if (b - t < 2f * ey - 1e-6f) { if (!swap) h = ((b - t) - w * s) / c else w = ((b - t) - h * c) / s }
    if (w <= 0.002f || h <= 0.002f) return null
    return PhotoQuad((l + r) / 2f, (t + b) / 2f, w, h, q.angleDegrees)
}

private const val OPENERS = "[({<「『【（"
private const val CLOSERS = "])}>」』】）"

/**
 * Strips stray bracket and bar fragments from a translated line: a bracket with no partner in the line, a
 * leading or trailing "|", and one pair wrapping the whole line. A line with no letter or digit becomes "".
 */
internal fun cleanTranslatedLine(raw: String): String {
    var t = raw.trim()
    var changed = true
    while (changed && t.isNotEmpty()) {
        changed = false
        val f = t.first(); val l = t.last()
        val fi = OPENERS.indexOf(f)
        val li = CLOSERS.indexOf(l)
        when {
            f == '|' || f == '｜' || CLOSERS.indexOf(f) >= 0 -> { t = t.substring(1).trim(); changed = true }
            l == '|' || l == '｜' || OPENERS.indexOf(l) >= 0 -> { t = t.substring(0, t.length - 1).trim(); changed = true }
            fi >= 0 && fi == li && t.length > 1 && t.substring(1, t.length - 1).none { it == OPENERS[fi] || it == CLOSERS[fi] } -> { t = t.substring(1, t.length - 1).trim(); changed = true }
            fi >= 0 && t.indexOf(CLOSERS[fi]) < 0 -> { t = t.substring(1).trim(); changed = true }
            li >= 0 && t.indexOf(OPENERS[li]) < 0 -> { t = t.substring(0, t.length - 1).trim(); changed = true }
        }
    }
    return if (t.any { it.isLetterOrDigit() }) t else ""
}

/** A tall narrow block (vertical writing): taller than 1.5 times its width and not rotated far. */
internal const val VERTICAL_ASPECT = 1.5f
internal fun isVerticalBlock(widthPx: Float, heightPx: Float, angleDegrees: Float): Boolean =
    widthPx > 0f && heightPx > widthPx * VERTICAL_ASPECT && abs(angleDegrees) < 45f

internal const val VERTICAL_TEXT_SIZE_FRACTION = 0.8f
internal const val VERTICAL_MIN_TEXT_PX = 9f

/** Fewest letters an ellipsized line may keep; below that the line is skipped and the original stays visible. */
internal const val MIN_VISIBLE_CHARS = 6

/** Greedy word wrap to [maxWidth]; null when one word alone is wider than the width. */
internal fun wrapWords(text: String, sizePx: Float, maxWidth: Float, measure: (String, Float) -> Float): List<String>? {
    val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return null
    val lines = ArrayList<String>()
    var cur = ""
    for (w in words) {
        val next = if (cur.isEmpty()) w else "$cur $w"
        if (measure(next, sizePx) <= maxWidth + 0.01f) cur = next
        else {
            if (cur.isEmpty()) return null
            lines += cur; cur = w
            if (measure(cur, sizePx) > maxWidth + 0.01f) return null
        }
    }
    if (cur.isNotEmpty()) lines += cur
    return lines
}

/**
 * Horizontal text for a vertical block: sized to the block's width, shrunk to [maxSpanPx] (never below
 * [VERTICAL_MIN_TEXT_PX]); when it still overflows it wraps into stacked lines that fit [blockHeightPx]
 * (0 = no wrapping), else it ellipsizes, and only while at least [MIN_VISIBLE_CHARS] letters stay.
 * Null means skip the line and leave the original visible. The caller centers it on the block.
 */
internal fun fitVerticalBlockText(
    text: String, columnWidthPx: Float, maxSpanPx: Float, measure: (String, Float) -> Float,
    blockHeightPx: Float = 0f, lineHeight: (Float) -> Float = { it * 1.2f },
): LineFit? {
    val t = text.trim()
    if (t.isEmpty() || columnWidthPx <= 0f || maxSpanPx <= 0f) return null
    var size = maxOf(columnWidthPx * VERTICAL_TEXT_SIZE_FRACTION, VERTICAL_MIN_TEXT_PX)
    val wide = measure(t, size)
    if (wide <= maxSpanPx) return LineFit(listOf(t), size)
    size = maxOf(size * maxSpanPx / wide, VERTICAL_MIN_TEXT_PX)
    if (measure(t, size) <= maxSpanPx + 0.01f) return LineFit(listOf(t), size)
    if (blockHeightPx > 0f) {
        var s = size
        while (true) {
            val lines = wrapWords(t, s, maxSpanPx, measure)
            if (lines != null && lines.size * lineHeight(s) <= blockHeightPx) return LineFit(lines, s)
            if (s <= VERTICAL_MIN_TEXT_PX + 0.01f) break
            s = maxOf(VERTICAL_MIN_TEXT_PX, s * 0.9f)
        }
    }
    val e = ellipsizeToFit(t, maxSpanPx) { measure(it, size) }
    return if (e.count { it != '…' } >= MIN_VISIBLE_CHARS) LineFit(listOf(e), size) else null
}

// --- Per-line look: fill, gradient and ink decided from the pixels ---
/** Luminance gap (0..1) the text and background clusters inside a box need to count as two things. */
internal const val SPLIT_MIN_LUMA_GAP = 0.12f
internal const val SPLIT_SAMPLE_CAP = 6000

/** Result of splitting a box into background and text pixels: cluster medians, and the background's left and right halves. */
internal class BoxSplit(val background: Long, val ink: Long, val bgLeft: Long, val bgRight: Long)

private fun lumaOf(c: Int): Float =
    (0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)) / 255f

/**
 * Two-cluster split (luminance, 2-means) of the pixels inside a box. With a [ring] (the pixels just outside the box)
 * the background is the cluster that dominates the ring, a tie falling to the cluster with the larger area inside the
 * box: the ring wins when the two tests disagree. Without a ring the cluster that owns more of the box's edge pixels
 * is the background. The other cluster is the text. Null when the box has no two clearly different tones.
 */
internal fun splitBoxClusters(
    pixels: IntArray, imgW: Int, imgH: Int, left: Int, top: Int, right: Int, bottom: Int, ring: List<Int>? = null,
): BoxSplit? {
    if (imgW <= 0 || imgH <= 0 || pixels.size < imgW * imgH || right < left || bottom < top) return null
    val l = left.coerceIn(0, imgW - 1); val r = right.coerceIn(l, imgW - 1)
    val t = top.coerceIn(0, imgH - 1); val b = bottom.coerceIn(t, imgH - 1)
    val area = (r - l + 1) * (b - t + 1)
    if (area < 12) return null
    val step = kotlin.math.ceil(kotlin.math.sqrt(area / SPLIT_SAMPLE_CAP.toDouble())).toInt().coerceAtLeast(1)
    val xs = ArrayList<Int>(); val ys = ArrayList<Int>(); val colors = ArrayList<Int>()
    var y = t
    while (y <= b) {
        var x = l
        while (x <= r) { xs += x; ys += y; colors += pixels[y * imgW + x]; x += step }
        y += step
    }
    val lum = FloatArray(colors.size) { lumaOf(colors[it]) }
    var lo = lum.min(); var hi = lum.max()
    if (hi - lo < SPLIT_MIN_LUMA_GAP) return null
    val dark = BooleanArray(lum.size)
    repeat(8) {
        var sl = 0f; var nl = 0; var sh = 0f; var nh = 0
        for (i in lum.indices) {
            dark[i] = abs(lum[i] - lo) <= abs(lum[i] - hi)
            if (dark[i]) { sl += lum[i]; nl++ } else { sh += lum[i]; nh++ }
        }
        if (nl > 0) lo = sl / nl
        if (nh > 0) hi = sh / nh
    }
    if (hi - lo < SPLIT_MIN_LUMA_GAP) return null
    // Edge pixels (one sample step in from the box border) say which cluster is the background.
    var edgeDark = 0; var edgeLight = 0; var nDark = 0
    for (i in lum.indices) {
        if (dark[i]) nDark++
        if (xs[i] - l < step || r - xs[i] < step || ys[i] - t < step || b - ys[i] < step) { if (dark[i]) edgeDark++ else edgeLight++ }
    }
    var ringDark = 0; var ringLight = 0
    if (ring != null) for (c in ring) { val v = lumaOf(c); if (abs(v - lo) <= abs(v - hi)) ringDark++ else ringLight++ }
    val areaDarkIsBg = nDark * 2 >= lum.size
    val darkIsBg = when {
        ring != null && ringDark != ringLight -> ringDark > ringLight
        ring != null -> areaDarkIsBg
        edgeDark != edgeLight -> edgeDark > edgeLight
        else -> areaDarkIsBg
    }
    val bgIdx = lum.indices.filter { dark[it] == darkIsBg }
    val inkIdx = lum.indices.filter { dark[it] != darkIsBg }
    if (bgIdx.isEmpty() || inkIdx.isEmpty()) return null
    val bg = medianArgb(bgIdx.map { colors[it] }) ?: return null
    val ink = medianArgb(inkIdx.map { colors[it] }) ?: return null
    val mid = (l + r) / 2
    val bgL = medianArgb(bgIdx.filter { xs[it] < mid }.map { colors[it] }) ?: bg
    val bgR = medianArgb(bgIdx.filter { xs[it] >= mid }.map { colors[it] }) ?: bg
    fun u(c: Int) = c.toLong() and 0xFFFFFFFFL
    return BoxSplit(u(bg), u(ink), u(bgL), u(bgR))
}

/**
 * The type's own color: the median of the box's pixels farthest from the [background], the cores of the strokes. The
 * cluster median [splitBoxClusters] returns includes the anti-aliased edge pixels, which pulls black type to gray.
 * Null when the box holds fewer than a handful of clearly different pixels.
 */
internal fun solidInkArgb(pixels: IntArray, imgW: Int, imgH: Int, left: Int, top: Int, right: Int, bottom: Int, background: Long): Long? {
    if (imgW <= 0 || imgH <= 0 || pixels.size < imgW * imgH) return null
    val l = left.coerceIn(0, imgW - 1); val r = right.coerceIn(l, imgW - 1)
    val t = top.coerceIn(0, imgH - 1); val b = bottom.coerceIn(t, imgH - 1)
    val bg = background.toInt()
    val far = ArrayList<Pair<Int, Int>>()
    for (y in t..b) for (x in l..r) {
        val c = pixels[y * imgW + x]
        val d = abs(((c shr 16) and 0xFF) - ((bg shr 16) and 0xFF)) + abs(((c shr 8) and 0xFF) - ((bg shr 8) and 0xFF)) + abs((c and 0xFF) - (bg and 0xFF))
        if (d > 90) far += d to c
    }
    if (far.size < 8) return null
    far.sortByDescending { it.first }
    val keep = far.subList(0, maxOf(8, far.size / 4)).map { it.second }
    return medianArgb(keep)?.toLong()?.and(0xFFFFFFFFL)
}

/** A sampled type color is kept when it reads on its fill at this contrast (a green heading does; the usual 3 would turn it black). */
internal const val KEEP_INK_CONTRAST = 1.8f

/** The sampled ink when it is readable on the fill, else black or white. */
internal fun readableInk(fillArgb: Long, inkArgb: Long): Long =
    if (contrastRatio(fillArgb, inkArgb) >= KEEP_INK_CONTRAST) inkArgb else inkForBackground(fillArgb, inkArgb)

/**
 * The paper color for a line whose fill came from the inside of its box: the ring just outside the box when that ring is
 * uniform and within [REFINE_FILL_TOLERANCE] of the inside estimate. The inside cluster includes the faint halo around the
 * letters, a shade darker than the paper, which shows as a pale rectangle once the line is repainted.
 */
internal fun refinedFill(pixels: IntArray, imgW: Int, imgH: Int, left: Int, top: Int, right: Int, bottom: Int, ringPx: Int, fillArgb: Long): Long {
    val backdrop = sampledBackdrop(pixels, imgW, imgH, left, top, right, bottom, ringPx) as? Backdrop.Fill ?: return fillArgb
    return if (maxChannelDiff(backdrop.argb, fillArgb) <= REFINE_FILL_TOLERANCE) backdrop.argb else fillArgb
}

internal const val REFINE_FILL_TOLERANCE = 14

/** Stroke and spacing proxies of one line's ink: [strokePx] mean stroke width (px), [gapRel] mean letter gap over the box height. */
internal class InkStats(val strokePx: Float, val gapRel: Float)

/**
 * Stroke width and letter spacing of the type in a box, both read from the middle half of the box. Ink is the dark side of
 * the midpoint between the box's darkest and typical pixels. The stroke width is the anti-aliased ink mass over the number
 * of ink runs (sub-pixel, so bold and regular separate at any photo resolution); the gap is the mean empty stretch between
 * letters (stretches over 0.3 box heights are word gaps and do not count), as a share of the box height. A box with no two
 * tones returns zeros.
 */
internal fun inkStats(pixels: IntArray, imgW: Int, imgH: Int, left: Int, top: Int, right: Int, bottom: Int): InkStats {
    val none = InkStats(0f, 0f)
    if (imgW <= 0 || imgH <= 0 || pixels.size < imgW * imgH || right <= left || bottom <= top) return none
    val l = left.coerceIn(0, imgW - 1); val r = right.coerceIn(l, imgW - 1)
    val t = top.coerceIn(0, imgH - 1); val b = bottom.coerceIn(t, imgH - 1)
    val all = ArrayList<Float>((r - l + 1) * (b - t + 1))
    for (y in t..b) for (x in l..r) all += lumaOf(pixels[y * imgW + x])
    all.sort()
    val lo = all[(all.size * 0.03f).toInt()]; val hi = all[(all.size * 0.70f).toInt().coerceAtMost(all.size - 1)]
    if (hi - lo < SPLIT_MIN_LUMA_GAP) return none
    val thr = (lo + hi) / 2f
    val h = b - t + 1
    var runs = 0; var mass = 0f
    val col = BooleanArray(r - l + 1)
    for (y in t + h / 4..t + (3 * h) / 4) {
        var prev = false
        for (x in l..r) {
            val v = lumaOf(pixels[y * imgW + x])
            val ink = v < thr
            if (ink && !prev) runs++
            prev = ink
            mass += ((hi - v) / (hi - lo)).coerceIn(0f, 1f)
            if (ink) col[x - l] = true
        }
    }
    val first = col.indexOfFirst { it }; val last = col.indexOfLast { it }
    var gaps = 0; var gapPx = 0; var run = 0
    if (first >= 0) for (x in first..last) {
        if (!col[x]) run++ else { if (run in 1..(0.3f * h).toInt()) { gaps++; gapPx += run }; run = 0 }
    }
    return InkStats(if (runs == 0) 0f else mass / runs, if (gaps == 0) 0f else gapPx.toFloat() / gaps / h)
}

/** One line's drawn look: the fill (start and optional gradient end; null = no color decided) and the ink. */
internal data class LineLook(val fillArgb: Long?, val fillEndArgb: Long?, val inkArgb: Long)

/**
 * Decides the fill and text color for one line from its pixels. A uniform ring gives its median (a gradient when
 * the left and right ring halves differ clearly); a busy ring falls back to the background cluster inside the box.
 * The ink is the original text cluster's color when it contrasts with the fill, else black or white; [readInk]
 * stands in when the box has no separable text. No decidable background: fill null.
 */
internal fun decideLineLook(
    pixels: IntArray, imgW: Int, imgH: Int, left: Int, top: Int, right: Int, bottom: Int, ringPx: Int, readInk: Long,
): LineLook {
    val ring = ringColors(pixels, imgW, imgH, left, top, right, bottom, ringPx, null)
    val split = splitBoxClusters(pixels, imgW, imgH, left, top, right, bottom, ring)
    var start: Long? = null; var end: Long? = null
    if (split != null) {
        // Two tones: the fill is the background cluster's median (never a mean of mixed pixels).
        start = split.background
        if (gradientDiffers(split.bgLeft, split.bgRight)) { start = split.bgLeft; end = split.bgRight }
    } else {
        val backdrop = chooseBackdrop(ring)
        if (backdrop is Backdrop.Fill) {
            val box = boxMedianArgb(pixels, imgW, imgH, left, top, right, bottom)
            start = if (box != null) nearestRealColor(backdrop.argb, listOf(box)) else backdrop.argb
            if (start == backdrop.argb) sampledGradientEndsArgb(pixels, imgW, imgH, left, top, right, bottom, ringPx)?.let { (a, c) ->
                val real = box == null || (maxChannelDiff(a, box) <= MIXED_COLOR_TOLERANCE && maxChannelDiff(c, box) <= MIXED_COLOR_TOLERANCE)
                if (gradientDiffers(a, c) && real) { start = a; end = c }
            }
        }
    }
    val s = start ?: return LineLook(null, null, readInk)
    return LineLook(s, end, inkForBackground(s, split?.ink ?: readInk))
}

/** A fill candidate this far (any channel) from every real reference color is a blend that exists nowhere on the sign. */
internal const val MIXED_COLOR_TOLERANCE = 60

private fun maxChannelDiff(a: Long, b: Long): Int =
    maxOf(abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)), abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)), abs((a and 0xFF) - (b and 0xFF))).toInt()

/** The candidate when it sits near one of the real [refs], else the nearest ref: never a blend of two colors. */
internal fun nearestRealColor(candidate: Long, refs: List<Long>): Long {
    val nearest = refs.minByOrNull { maxChannelDiff(candidate, it) } ?: return candidate
    return if (maxChannelDiff(candidate, nearest) <= MIXED_COLOR_TOLERANCE) candidate else nearest
}

/** Per-channel median of the box's own pixels (strided), the box's dominant color. */
private fun boxMedianArgb(pixels: IntArray, imgW: Int, imgH: Int, left: Int, top: Int, right: Int, bottom: Int): Long? {
    if (imgW <= 0 || imgH <= 0 || pixels.size < imgW * imgH) return null
    val l = left.coerceIn(0, imgW - 1); val r = right.coerceIn(l, imgW - 1)
    val t = top.coerceIn(0, imgH - 1); val b = bottom.coerceIn(t, imgH - 1)
    val step = kotlin.math.ceil(kotlin.math.sqrt(((r - l + 1) * (b - t + 1)) / SPLIT_SAMPLE_CAP.toDouble())).toInt().coerceAtLeast(1)
    val out = ArrayList<Int>()
    var y = t
    while (y <= b) { var x = l; while (x <= r) { out += pixels[y * imgW + x]; x += step }; y += step }
    return medianArgb(out)?.toLong()?.and(0xFFFFFFFFL)
}

// --- Fill region: the original line's quad, grown a little, bridged to same-colored neighbors ---
internal const val FILL_GROW_FRACTION = 0.06f
internal const val FILL_BRIDGE_MAX_GAP = 1.5f
internal const val FILL_SAME_COLOR_DIFF = 24

/** How far the fill grows past the original quad on every side: 6 percent of the line's thickness. */
internal fun fillGrowPx(widthPx: Float, heightPx: Float): Float = minOf(widthPx, heightPx) * FILL_GROW_FRACTION

/** One line's fill inputs: quad center and size in pixels, angle, start color (null = no fill) and orientation. */
internal class FillLine(
    val index: Int, val cx: Float, val cy: Float, val w: Float, val h: Float, val angleDegrees: Float,
    val fill: Long?, val vertical: Boolean,
)

/**
 * Extra fill per line toward a same-colored neighbor, as [top, bottom, left, right] in the line's own frame: two
 * stacked lines (or two side-by-side columns) of one color each stretch half the gap between them, so no stripe shows.
 * Only neighbors that overlap along the line and sit within 1.5 line thicknesses are bridged, so a fill never reaches
 * past the union of the lines it joins.
 */
internal fun fillBridges(lines: List<FillLine>): Map<Int, FloatArray> {
    val out = HashMap<Int, FloatArray>()
    for (l in lines) out[l.index] = FloatArray(4)
    for (a in lines.indices) for (b in a + 1 until lines.size) {
        val p = lines[a]; val q = lines[b]
        val pf = p.fill ?: continue; val qf = q.fill ?: continue
        if (p.vertical != q.vertical || maxChannelDiff(pf, qf) > FILL_SAME_COLOR_DIFF) continue
        if (!p.vertical && abs(p.angleDegrees - q.angleDegrees) > 3f) continue
        val rad = Math.toRadians(if (p.vertical) 0.0 else p.angleDegrees.toDouble())
        val ex = q.cx - p.cx; val ey = q.cy - p.cy
        val dx = (ex * cos(rad) + ey * sin(rad)).toFloat(); val dy = (-ex * sin(rad) + ey * cos(rad)).toFloat()
        if (!p.vertical) {
            val overlap = (p.w + q.w) / 2f - abs(dx); val gap = abs(dy) - (p.h + q.h) / 2f
            if (overlap < 0.5f * minOf(p.w, q.w) || gap <= 0f || gap > FILL_BRIDGE_MAX_GAP * minOf(p.h, q.h)) continue
            val ip = if (dy > 0f) 1 else 0
            out.getValue(p.index)[ip] = gap / 2f; out.getValue(q.index)[1 - ip] = gap / 2f
        } else {
            val overlap = (p.h + q.h) / 2f - abs(dy); val gap = abs(dx) - (p.w + q.w) / 2f
            if (overlap < 0.5f * minOf(p.h, q.h) || gap <= 0f || gap > FILL_BRIDGE_MAX_GAP * minOf(p.w, q.w)) continue
            val ip = if (dx > 0f) 3 else 2
            out.getValue(p.index)[ip] = gap / 2f; out.getValue(q.index)[5 - ip] = gap / 2f
        }
    }
    return out
}

// --- Collision resolution between translated boxes ---
internal const val COLLISION_SHRINK = 0.85f
internal const val COLLISION_FLOOR_FRACTION = 0.6f
internal const val COLLISION_FLOOR_PX = 9f

/** One line to place: its fit, quad (pixels), angle, alignment (-1 left, 0 center, 1 right) and priority (bigger wins). */
internal data class PlaceItem(
    val index: Int, val fit: LineFit, val cx: Float, val cy: Float, val w: Float, val h: Float,
    val angleDegrees: Float, val align: Int, val vertical: Boolean, val priority: Float,
)

/** Axis-aligned bounds (l, t, r, b) of the text as drawn: its widest part by its stacked height, placed by alignment inside the quad. */
internal fun drawnTextBounds(item: PlaceItem, fit: LineFit, measure: (String, Float) -> Float, lineHeight: (Float) -> Float): FloatArray {
    val tw = fit.parts.maxOf { measure(it, fit.sizePx) }
    val th = fit.parts.size * lineHeight(fit.sizePx)
    val rad = if (item.vertical) 0.0 else Math.toRadians(item.angleDegrees.toDouble())
    val c = abs(cos(rad)).toFloat(); val s = abs(sin(rad)).toFloat()
    val dx = if (item.vertical) 0f else when (item.align) { -1 -> -item.w / 2f + tw / 2f; 1 -> item.w / 2f - tw / 2f; else -> 0f }
    val wx = item.cx + dx * cos(rad).toFloat(); val wy = item.cy + dx * sin(rad).toFloat()
    val ex = (tw * c + th * s) / 2f; val ey = (tw * s + th * c) / 2f
    return floatArrayOf(wx - ex, wy - ey, wx + ex, wy + ey)
}

/**
 * Makes sure no translated line draws over another's box. A colliding pair first shrinks the larger font toward
 * the smallest tier (60% of its own size, never under 9 px); when neither can shrink, the lower-priority line is
 * dropped. Returns the final fit per item index; null = dropped (the caller leaves the original visible).
 */
internal fun resolveCollisions(
    items: List<PlaceItem>, measure: (String, Float) -> Float, lineHeight: (Float) -> Float,
): Map<Int, LineFit?> {
    val fits = HashMap<Int, LineFit?>()
    val floors = HashMap<Int, Float>()
    for (item in items) {
        fits[item.index] = item.fit
        floors[item.index] = minOf(item.fit.sizePx, maxOf(COLLISION_FLOOR_PX, item.fit.sizePx * COLLISION_FLOOR_FRACTION))
    }
    var guard = items.size * 60 + 10
    while (guard-- > 0) {
        val live = items.filter { fits[it.index] != null }
        val bounds = live.associate { it.index to drawnTextBounds(it, fits[it.index]!!, measure, lineHeight) }
        var pair: Pair<PlaceItem, PlaceItem>? = null
        search@ for (a in live.indices) for (b in a + 1 until live.size) {
            val p = bounds.getValue(live[a].index); val q = bounds.getValue(live[b].index)
            if (p[0] < q[2] - 0.5f && q[0] < p[2] - 0.5f && p[1] < q[3] - 0.5f && q[1] < p[3] - 0.5f) { pair = live[a] to live[b]; break@search }
        }
        val (a, b) = pair ?: break
        val canShrink = listOf(a, b).filter { fits[it.index]!!.sizePx > floors.getValue(it.index) + 0.01f }
        if (canShrink.isNotEmpty()) {
            val target = canShrink.maxByOrNull { fits[it.index]!!.sizePx }!!
            val f = fits.getValue(target.index)!!
            fits[target.index] = LineFit(f.parts, maxOf(floors.getValue(target.index), f.sizePx * COLLISION_SHRINK))
        } else {
            val loser = if (a.priority < b.priority) a else b
            fits[loser.index] = null
        }
    }
    return fits
}

/** Log tag: one line for each photo that was read. */
internal const val PHOTO_TRANSLATE_TAG = "VelaPhotoTranslate"

/** A page must stay current this long after the swipe ends before the Translate mode reads it. */
internal const val PHOTO_TRANSLATE_SETTLE_MS = 300L

/**
 * Whether the sticky Translate mode reads [page] now. Only the settled current page is read (never a
 * neighbor being pre-composed, never a page flung past, whose [settledPage] is -1 or another page), once:
 * [handled] is true when its result is known, its attempt already failed this session, or it is being read.
 * [blocked] holds everything back; [isPhoto] is false for videos and pages that are no photo.
 */
internal fun photoTranslateShouldSend(
    modeOn: Boolean, page: Int, settledPage: Int, handled: Boolean, blocked: Boolean, isPhoto: Boolean = true,
): Boolean = modeOn && isPhoto && !blocked && page >= 0 && page == settledPage && !handled

// --- Patch fit: a fill never covers another line's text ---

private fun rectArea(a: FloatArray): Float = maxOf(0f, a[2] - a[0]) * maxOf(0f, a[3] - a[1])

/** Overlap area of two [left, top, right, bottom] rects. */
internal fun rectOverlap(a: FloatArray, b: FloatArray): Float =
    rectArea(floatArrayOf(maxOf(a[0], b[0]), maxOf(a[1], b[1]), minOf(a[2], b[2]), minOf(a[3], b[3])))

/**
 * Cuts [rect] back, one side per neighbor, until it no longer covers any of [others] (boxes of lines that stay as photographed),
 * and never into [own] (the line's own box). All rects share one frame, [left, top, right, bottom]. A box that is
 * mostly inside [own] is the same text and is ignored. The side that loses the least area and leaves the least overlap wins.
 */
internal fun trimFillRect(rect: FloatArray, own: FloatArray, others: List<FloatArray>): FloatArray {
    var r = rect.copyOf()
    val keep = own
    for (p in others) {
        if (rectOverlap(r, p) <= 0f || rectOverlap(own, p) > 0.5f * rectArea(p)) continue
        val cands = listOf(
            floatArrayOf(r[0], maxOf(r[1], minOf(p[3], keep[1])), r[2], r[3]),
            floatArrayOf(r[0], r[1], r[2], minOf(r[3], maxOf(p[1], keep[3]))),
            floatArrayOf(maxOf(r[0], minOf(p[2], keep[0])), r[1], r[2], r[3]),
            floatArrayOf(r[0], r[1], minOf(r[2], maxOf(p[0], keep[2])), r[3]),
        )
        r = cands.minWith(compareBy<FloatArray>({ rectOverlap(it, p) }, { -rectArea(it) }))
    }
    return r
}
