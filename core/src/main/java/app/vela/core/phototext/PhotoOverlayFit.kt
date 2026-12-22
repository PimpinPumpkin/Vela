package app.vela.core.phototext

import kotlin.math.max
import kotlin.math.min

/**
 * How one translated line is fitted over its source line's box. Pure: widths come from the caller's measure.
 *
 * Readable floor: a translation is never shrunk below 70 percent of its source line's own text size (the size the
 * layout derives from the line height) and never below [MIN_SP] sp, except that it is never shrunk below the source's
 * own size when the source itself is smaller than that. When the text does not fit the source box at the floor, in order:
 * (1) wrap to more lines inside the free space below the line, kept clear of the next box; (2) let the box grow over
 * background (the free paper beside the line, never into another line's box); (3) ellipsize at the floor, the full text
 * stays available (a tap shows it).
 */
object PhotoOverlayFit {
    const val MIN_SP = 12f
    const val MIN_GLYPH_FRACTION = 0.70f
    const val LINE_HEIGHT_EM = 1.2f
    const val SHRINK_STEP = 0.96f
    private const val SLACK_PX = 0.5f

    /** What to draw: [lines] top to bottom, the size, how far the box grew ([growWidthPx] sideways, [extraBelowPx] down). */
    class Fitted(
        val lines: List<String>, val sizePx: Float, val growWidthPx: Float, val extraBelowPx: Float,
        val ellipsized: Boolean, val fullText: String,
    )

    /** The smallest size a translation may take over a source whose own text size is [nominalPx]; [minPx] is 11 sp in pixels. */
    fun floorPx(nominalPx: Float, minPx: Float, absoluteMinPx: Float = 0f): Float =
        max(max(absoluteMinPx, nominalPx * MIN_GLYPH_FRACTION), min(nominalPx, minPx))

    /** Greedy word wrap into at most [maxLines] lines of [widthPx]; null when it does not fit. */
    fun wrap(text: String, sizePx: Float, widthPx: Float, maxLines: Int, measure: (String, Float) -> Float): List<String>? {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return listOf("")
        val out = ArrayList<String>()
        var cur = ""
        for (w in words) {
            val next = if (cur.isEmpty()) w else "$cur $w"
            if (measure(next, sizePx) <= widthPx + SLACK_PX) { cur = next; continue }
            if (cur.isEmpty()) return null // one word alone is wider than the line
            out += cur; cur = w
            if (measure(cur, sizePx) > widthPx + SLACK_PX) return null
        }
        out += cur
        return if (out.size <= maxLines) out else null
    }

    private fun ellipsize(text: String, sizePx: Float, widthPx: Float, measure: (String, Float) -> Float): String {
        if (measure(text, sizePx) <= widthPx + SLACK_PX) return text
        var end = text.length
        while (end > 0) {
            val c = text.substring(0, end).trimEnd() + "…"
            if (measure(c, sizePx) <= widthPx + SLACK_PX) return c
            end--
        }
        return "…"
    }

    /**
     * [nominalPx] the size the source line suggests, [floorPx] the readable floor, [widthPx] the room the line already has,
     * [growWidthPx] extra free paper beside it, [boxHeightPx] the source box height, [freeBelowPx] clear space under the box.
     */
    fun fit(
        text: String, nominalPx: Float, floorPx: Float, widthPx: Float, growWidthPx: Float, boxHeightPx: Float, freeBelowPx: Float,
        measure: (String, Float) -> Float,
    ): Fitted {
        val floor = min(floorPx, nominalPx)
        fun sizes(): Sequence<Float> = generateSequence(nominalPx) { s -> if (s <= floor + 0.01f) null else max(s * SHRINK_STEP, floor) }
        // Shrinking to the floor first.
        for (s in sizes()) if (measure(text, s) <= widthPx + SLACK_PX) return Fitted(listOf(text), s, 0f, 0f, false, text)
        // 1. More lines inside the free space below, largest size first.
        fun wrapped(width: Float, grow: Float): Fitted? {
            for (s in sizes()) {
                val lh = s * LINE_HEIGHT_EM
                val maxLines = ((boxHeightPx + freeBelowPx) / lh).toInt()
                if (maxLines < 2) continue
                val r = wrap(text, s, width, maxLines, measure) ?: continue
                return Fitted(r, s, grow, max(0f, r.size * lh - boxHeightPx), false, text)
            }
            return null
        }
        wrapped(widthPx, 0f)?.let { return it }
        // 2. The box grows over background beside it.
        if (growWidthPx > 0f) {
            for (s in sizes()) if (measure(text, s) <= widthPx + growWidthPx + SLACK_PX) return Fitted(listOf(text), s, max(0f, measure(text, s) - widthPx), 0f, false, text)
            wrapped(widthPx + growWidthPx, growWidthPx)?.let { return it }
        }
        // 3. Ellipsis at the floor, the full text kept for a tap.
        val w = widthPx + max(0f, growWidthPx)
        return Fitted(listOf(ellipsize(text, floor, w, measure)), floor, max(0f, growWidthPx), 0f, true, text)
    }
}
