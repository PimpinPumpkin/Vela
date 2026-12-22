package app.vela.ui.place

import kotlin.math.abs

/** One horizontal line as the block layout sees it (pixels of the shown photo, axis-aligned). */
internal class BlockLine(
    val index: Int, val paragraph: Int, val cx: Float, val cy: Float, val w: Float, val h: Float,
    val align: Int, val original: String, val translated: String, val inkRunPx: Float, val letterGap: Float = 0f,
)

/** How one line is drawn: its text (possibly empty, the fill still hides the original), shared block size and style. */
internal class LaidLine(
    val index: Int, val text: String, val sizePx: Float, val bold: Boolean, val trackingEm: Float,
    val cx: Float, val cy: Float, val w: Float, val textCy: Float, val fillH: Float, val block: Int,
    val growW: Float = 0f, val fullText: String? = null, // text may run [growW] past the box; [fullText] is set when [text] is an ellipsis
)

/** Width of [text] at a size, weight and letter spacing (em). */
internal typealias StyledMeasure = (text: String, sizePx: Float, bold: Boolean, trackingEm: Float) -> Float

/** Line break inside one wrapped translation (a LaidLine text with more than one line). */
internal const val NL = "\n"
internal const val NOMINAL_FRACTION = 0.88f // text size as a share of the original line box height
internal const val SIZE_CLASS_GAP = 1.40f // block heights further apart than this are different type sizes
internal const val BLOCK_MIN_FRACTION = 0.70f // a block never shrinks below this share of its original size
internal const val BLOCK_MIN_PX = 11f
internal const val BLOCK_SHRINK_STEP = 0.96f
internal const val BOLD_RUN_RATIO = 1.04f // stroke wider than the photo's median by this much reads as bold
internal const val BOLD_RUN_RATIO_CJK = 1.15f
internal const val TRACKING_RATIO = 1.30f // letter gaps this much wider than the photo's median read as letter spacing
internal const val TRACKING_MAX_EM = 0.25f
private const val DECORATION_CHARS = "*•★☆●○■□▪◆◇✓✔➤►▶"
private val PRICE_TOKEN = Regex("""^[\p{Sc}A-Z]{0,3}\s*\d[\d.,/\s-]*\d?\s*[\p{Sc}A-Z]{0,3}$""")

/** True when the OCR line starts with a bullet or star glyph (an icon, not text). */
internal fun startsWithDecoration(s: String): Boolean = s.trimStart().firstOrNull()?.let { it in DECORATION_CHARS } == true

/** The translation without a leading bullet or star: those are icons in the photo and stay as the photo drew them. */
internal fun stripLeadingDecoration(s: String): String = s.trimStart { it in DECORATION_CHARS || it.isWhitespace() }

/** Per block, the size class height: block heights are grouped where no jump exceeds [SIZE_CLASS_GAP]; a class uses its median. */
internal fun sizeClassHeights(blockHeights: List<Float>): List<Float> {
    if (blockHeights.isEmpty()) return emptyList()
    val order = blockHeights.indices.sortedBy { blockHeights[it] }
    val out = FloatArray(blockHeights.size)
    var group = ArrayList<Int>()
    fun flush() {
        if (group.isEmpty()) return
        val hs = group.map { blockHeights[it] }.sorted()
        val med = hs[hs.size / 2]
        for (i in group) out[i] = med
        group = ArrayList()
    }
    for (i in order) {
        if (group.isNotEmpty() && blockHeights[i] > blockHeights[group.last()] * SIZE_CLASS_GAP) flush()
        group.add(i)
    }
    flush()
    return out.toList()
}

private fun isCjk(s: String): Boolean = s.firstOrNull { it.isLetter() }?.let { it.code >= 0x2E00 } == true

private fun median(v: List<Float>): Float = if (v.isEmpty()) 0f else v.sorted()[v.size / 2]

/**
 * Breaks [text] over lines of the given [widths]. The cut after each line sits at the word boundary nearest to the
 * line's share of the original characters ([weights]), so the English wraps where the original wrapped; with [greedy]
 * each line takes as many words as fit. Null when the text does not fit.
 */
internal fun flowText(
    text: String, widths: List<Float>, weights: List<Int>, greedy: Boolean, fits: (String, Int) -> Boolean,
): List<String>? {
    val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return widths.map { "" }
    val total = words.sumOf { it.length + 1 } - 1
    val wsum = weights.sum().coerceAtLeast(1)
    val out = ArrayList<String>()
    var start = 0
    var cum = 0
    for (li in widths.indices) {
        if (start >= words.size) { out += ""; continue }
        if (li == widths.size - 1) {
            val rest = words.subList(start, words.size).joinToString(" ")
            if (!fits(rest, li)) return null
            out += rest; start = words.size; continue
        }
        cum += weights[li]
        val target = total.toFloat() * cum / wsum
        var best = -1
        var bestDiff = Float.MAX_VALUE
        var consumed = words.subList(0, start).sumOf { it.length + 1 }
        for (end in start + 1..words.size) {
            consumed += words[end - 1].length + 1
            if (!fits(words.subList(start, end).joinToString(" "), li)) break
            val diff = if (greedy) -consumed.toFloat() else abs(consumed - 1 - target)
            if (diff < bestDiff) { bestDiff = diff; best = end }
        }
        if (best < 0) return null
        out += words.subList(start, best).joinToString(" ")
        start = best
    }
    return if (start >= words.size) out else null
}

/**
 * Decides, per OCR block (paragraph), what to draw: one text size for the whole block, taken from the original line
 * height snapped to the photo's size classes and shrunk (the block together, never one line) until the whole
 * translation fits the original lines; one weight and letter spacing per block from the original's stroke and width;
 * the translation flowed over the block's own lines; line pitch and top-left kept. A block whose translation cannot
 * fit at its minimum size is absent from the result: the caller leaves all its lines untouched.
 */
internal fun layoutBlocks(
    lines: List<BlockLine>, measure: StyledMeasure, leftBound: Float = 0f, rightBound: Float = 0f, ellipsize: Boolean = false, // the bilingual round: also one weight per size class and a column-bound room
    minTextPx: Float = 0f, // 11 sp in pixels: a translation is never shrunk below it (PhotoOverlayFit); 0 keeps the old floor alone
    obstacles: List<FloatArray> = emptyList(), // boxes (l, t, r, b) of text that stays as photographed: no growth reaches them
): Map<Int, LaidLine> {
    if (lines.isEmpty()) return emptyMap()
    val groups = LinkedHashMap<Int, MutableList<BlockLine>>()
    for (l in lines) groups.getOrPut(if (l.paragraph >= 0) l.paragraph else -1 - l.index) { ArrayList() }.add(l)
    val blocks = groups.values.map { g -> g.sortedBy { it.cy } }
    val classH = sizeClassHeights(blocks.map { b -> median(b.map { it.h }) })
    // Stroke norms per script: a kanji and a Latin letter do not share a stroke width.
    val docRun = mapOf(false to median(lines.filter { !isCjk(it.original) }.map { it.inkRunPx }.filter { it > 0f }),
        true to median(lines.filter { isCjk(it.original) }.map { it.inkRunPx }.filter { it > 0f }))
    // Free paper beside each line (bounds are the photo's left and right edge; equal bounds mean unknown), so English that runs longer than the original (CJK source) continues into it, never into a neighbor.
    val margin = (rightBound - leftBound) * 0.03f
    val room = HashMap<Int, FloatArray>()
    for (l in lines) {
        if (rightBound <= leftBound) { room[l.index] = FloatArray(4); continue } // bounds unknown: no extension
        val maxFreeExt = if (minTextPx > 0f) minOf(maxOf(l.w * 0.35f, l.h * 4.5f), (rightBound - leftBound) * 0.18f) else maxOf(l.w * 1.4f, l.h * 8f)
        var extL = minOf((l.cx - l.w / 2f) - (leftBound + margin), maxFreeExt)
        var extR = minOf((rightBound - margin) - (l.cx + l.w / 2f), maxFreeExt)
        var growL = minOf(margin, maxOf(l.w * 0.5f, l.h * 3f))
        var growR = minOf(margin, maxOf(l.w * 0.5f, l.h * 3f)) // free paper beside the room until a neighbor blocks it
        val others = lines.filter { it !== l }.map { floatArrayOf(it.cx - it.w / 2f, it.cy - it.h / 2f, it.cx + it.w / 2f, it.cy + it.h / 2f) } + obstacles
        val topBand = l.cy - l.h / 2f - 0.30f * l.h
        val botBand = l.cy + l.h / 2f + 0.30f * l.h
        for (o in others) {
            if (o[3] < topBand || o[1] > botBand) continue
            if (o[0] >= l.cx) { extR = minOf(extR, o[0] - 0.5f * l.h - (l.cx + l.w / 2f)); growR = 0f }
            if (o[2] <= l.cx) { extL = minOf(extL, (l.cx - l.w / 2f) - (o[2] + 0.5f * l.h)); growL = 0f }
        }
        // Keep column-aligned menu items inside their column whenever readable-floor or bilingual layout is active.
        if (ellipsize || minTextPx > 0f) {
            val sib = lines.filter { o -> o !== l && abs((o.cx - o.w / 2f) - (l.cx - l.w / 2f)) <= 0.7f * l.h && o.align == l.align }
            if (l.align == -1 && sib.size >= 2) extR = minOf(extR, maxOf(sib.maxOf { it.cx + it.w / 2f } - (l.cx + l.w / 2f), 0f) + l.w * 0.5f)
        }
        room[l.index] = floatArrayOf(maxOf(0f, extL), maxOf(0f, extR), growL, growR)
    }
    val docGap = median(lines.map { it.letterGap }.filter { it > 0f })
    // One weight per size class: stroke measures of single lines jitter, so a class is bold only when most of its blocks read bold, or a block is much heavier.
    fun boldBy(b: List<BlockLine>, mul: Float) = b.count { val c = isCjk(it.original); val norm = docRun.getValue(c); norm > 0f && it.inkRunPx > norm * mul * (if (c) BOLD_RUN_RATIO_CJK else BOLD_RUN_RATIO) } * 2 > b.size
    val classBold = HashMap<Float, Boolean>()
    if (ellipsize) for (h in classH.distinct()) {
        val members = blocks.indices.filter { classH[it] == h }
        classBold[h] = members.count { boldBy(blocks[it], 1f) } * 2 > members.size
    }
    val out = HashMap<Int, LaidLine>()
    for ((bi, b) in blocks.withIndex()) {
        val pieces = ArrayList<String>()
        for (l in b) { val t = l.translated.trim(); if (t.isNotEmpty() && pieces.none { it.contains(t) }) pieces += t }
        val text = cleanTranslatedLine(stripLeadingDecoration(pieces.joinToString(" ")))
        if (text.isEmpty()) continue
        // A leading star or bullet in the original is an icon: the block's first line starts after it.
        val first = b.first()
        val trim = if (startsWithDecoration(first.original)) minOf(first.h * 1.25f, first.w * 0.2f) else 0f
        val widths = b.mapIndexed { i, l ->
            val r = room.getValue(l.index)
            (if (i == 0) l.w - trim else l.w) + when (l.align) { -1 -> r[1]; 1 -> r[0]; else -> 2f * minOf(r[0], r[1]) }
        }
        val weights = b.map { it.w.toInt().coerceAtLeast(1) }
        val diffs = b.zipWithNext { p, q -> q.cy - p.cy }
        val pitch = median(diffs)
        var nominal = if (minTextPx > 0f) maxOf(classH[bi] * NOMINAL_FRACTION, minOf(minTextPx, classH[bi] * 1.05f)) else classH[bi] * NOMINAL_FRACTION
        // Prevent tight multi-line OCR blocks from colliding vertically (e.g. dense Japanese/French menu pairs).
        if (b.size > 1 && pitch > 0f) nominal = minOf(nominal, pitch * 0.84f)
        // Prevent a single isolated line squeezed between rows from inflating larger than its row pitch.
        if (b.size == 1 && minTextPx > 0f) {
            val l0 = b[0]
            val l0L = l0.cx - l0.w / 2f; val l0R = l0.cx + l0.w / 2f
            val nearestVert = lines.filter { o -> o !== l0 && o.cx + o.w / 2f > l0L && o.cx - o.w / 2f < l0R }
                .minOfOrNull { abs(it.cy - l0.cy) }
            if (nearestVert != null && nearestVert > 0f) nominal = minOf(nominal, nearestVert * 0.86f)
        }
        val bold = if (ellipsize) boldBy(b, 1.4f) || classBold.getValue(classH[bi]) else boldBy(b, 1f)
        val tracks = b.map { l ->
            if (docGap <= 0f || l.letterGap <= docGap * TRACKING_RATIO) 0f
            else ((l.letterGap - docGap) / NOMINAL_FRACTION).coerceIn(0f, TRACKING_MAX_EM)
        }
        val tracking = if (tracks.count { it > 0f } * 2 > tracks.size) median(tracks.filter { it > 0f }) else 0f
        val floor = minOf(nominal, maxOf(maxOf(BLOCK_MIN_PX, nominal * BLOCK_MIN_FRACTION), minOf(nominal, minTextPx)))
        var activeText = text
        var laid: List<String>? = null
        var size = nominal
        var usedTrack = tracking
        fun tryFit(candidate: String, minFloor: Float): List<String>? {
            var s = nominal
            while (s >= minFloor - 0.01f) {
                for (track in if (tracking > 0f) listOf(tracking, 0f) else listOf(0f)) for (greedy in listOf(false, true)) {
                    val fits = { str: String, li: Int -> measure(str, s, bold, track) <= widths[li] + 0.5f }
                    val r = flowText(candidate, widths, weights, greedy, fits)
                    if (r != null) { size = s; usedTrack = track; return r }
                }
                s *= BLOCK_SHRINK_STEP
            }
            return null
        }
        laid = tryFit(activeText, floor)
        // When Translate + Currency are both active and "≈ " makes a line overflow, drop "≈ " first (the caption already states Approximate).
        if (laid == null && minTextPx > 0f && "≈ " in activeText) {
            val noApprox = activeText.replace("≈ ", "")
            activeText = noApprox
            laid = tryFit(activeText, floor)
        }
        // Never ellipsize a standalone converted price (e.g. "$5.82", "CA$12.40"): shrink cleanly to fit its column so every digit stays readable.
        if (laid == null && minTextPx > 0f && b.size == 1 && activeText.length <= 16 && PRICE_TOKEN.containsMatchIn(activeText)) {
            laid = tryFit(activeText, minOf(floor, maxOf(6f, floor * 0.45f)))
        }
        var flowedOrNull = laid
        var growW = 0f
        var fullText: String? = null
        if (flowedOrNull == null && minTextPx > 0f && b.size == 1) {
            // Readable floor reached and the text still does not fit its box: wrap below, grow over paper, else ellipsize (PhotoOverlayFit).
            val l = b[0]; val r = room.getValue(l.index)
            val gap = (obstacles + lines.filter { it !== l && it.paragraph != l.paragraph }.map { floatArrayOf(it.cx - it.w / 2f, it.cy - it.h / 2f, it.cx + it.w / 2f, it.cy + it.h / 2f) })
                .filter { o -> o[1] >= l.cy && o[2] > l.cx - l.w / 2f && o[0] < l.cx + l.w / 2f + r[1] + 1f }.minOfOrNull { it[1] - (l.cy + l.h / 2f) } ?: (1.5f * l.h)
            val free = (minOf(gap, 1.5f * l.h) - 0.15f * l.h).coerceAtLeast(0f)
            val grow = when (l.align) { -1 -> r[3]; 1 -> r[2]; else -> 2f * minOf(r[2], r[3]) }
            val f = app.vela.core.phototext.PhotoOverlayFit.fit(activeText, nominal, floor, widths[0], grow, l.h, free) { str, px -> measure(str, px, bold, 0f) }
            size = f.sizePx; usedTrack = 0f; growW = f.growWidthPx
            flowedOrNull = listOf(f.lines.joinToString(NL))
            if (f.ellipsized) fullText = f.fullText
        } else if (flowedOrNull == null && minTextPx > 0f && b.size > 1) {
            // Multi-line block that overflows even at the readable floor: pack words greedily across lines and ellipsize the last line.
            size = floor; usedTrack = 0f
            val words = activeText.split(Regex("\\s+")).filter { it.isNotEmpty() }
            val packed = ArrayList<String>(b.size)
            var idx = 0
            for (li in widths.indices) {
                if (idx >= words.size) { packed += ""; continue }
                if (li == widths.lastIndex) {
                    val rest = words.subList(idx, words.size).joinToString(" ")
                    packed += ellipsizeToFit(rest, widths[li]) { measure(it, floor, bold, 0f) }
                    idx = words.size
                } else {
                    var cur = ""
                    while (idx < words.size) {
                        val cand = if (cur.isEmpty()) words[idx] else "$cur ${words[idx]}"
                        if (measure(cand, floor, bold, 0f) <= widths[li] + 0.5f) { cur = cand; idx++ } else break
                    }
                    if (cur.isEmpty()) { cur = ellipsizeToFit(words[idx], widths[li]) { measure(it, floor, bold, 0f) }; idx++ }
                    packed += cur
                }
            }
            flowedOrNull = packed
            fullText = activeText
        } else if (flowedOrNull == null && ellipsize && b.size == 1) {
            // A single line that does not fit even at the floor size: shrink to the floor, then ellipsize inside its own room.
            size = floor; usedTrack = 0f
            flowedOrNull = listOf(ellipsizeToFit(activeText, widths[0]) { measure(it, floor, bold, 0f) })
        }
        val flowed = flowedOrNull ?: continue
        // Keep the block's line pitch: centers fall on one grid when the original lines are evenly spaced.
        val even = b.size > 1 && pitch > 0f && diffs.all { abs(it - pitch) <= pitch * 0.3f }
        val y0 = if (even) b.indices.map { b[it].cy - it * pitch }.average().toFloat() else 0f
        for ((i, l) in b.withIndex()) {
            val left = if (i == 0) trim else 0f
            out[l.index] = LaidLine(
                l.index, flowed[i], size, bold, usedTrack, l.cx + left / 2f, l.cy, l.w - left,
                if (even) y0 + i * pitch else l.cy, maxOf(l.h, classH[bi]), bi, growW, fullText,
            )
        }
    }
    return out
}
