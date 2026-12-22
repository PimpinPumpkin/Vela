package app.vela.core.currency

import kotlin.math.abs

/** Text width in pixels for [text] at [sizePx]; the app backs it with a Paint, tests with a fixed ratio. */
fun interface PriceTextMeasure {
    fun width(text: String, sizePx: Float): Float
}

/** The original price's box in canvas pixels: center, width and the detected text height. */
data class PriceSlot(val cx: Float, val cy: Float, val width: Float, val height: Float)

/** What to draw for one converted price: one line of [text] at [sizePx], centered on [cy], over the box [left], [right], [top], [bottom]. */
data class PriceFit(val text: String, val sizePx: Float, val cy: Float, val left: Float, val right: Float, val top: Float, val bottom: Float)

/**
 * Fits a converted price ("≈ $12.95") over the original's box. Always ONE line. In order: (1) the full text at the start size when it fits
 * the original box; (2) without the "≈ " (the caption already says Approximate); (3) shrunk down to [FLOOR] of the detected text height;
 * (4) only then the background grows sideways, symmetrically, up to the room the neighbors on the same text line leave (halfway between
 * the boxes); (5) if that room is still too small the text shrinks below the floor to fit it. The box always covers the original box.
 * Prices on one text line (centers within half a text height) share one size, the smallest any of them needed, and one vertical center.
 */
object PriceFitter {
    const val START = 0.85f
    const val FLOOR = 0.70f
    private const val PAD = 0.15f
    private const val ROW_TOLERANCE = 0.5f

    private fun bare(text: String) = text.removePrefix("≈").trimStart()

    /** Clusters noisy OCR slot heights into uniform size classes so prices in a menu column draw at one consistent size. */
    private fun uniformHeights(slots: List<PriceSlot>): FloatArray {
        val out = FloatArray(slots.size) { slots[it].height }
        if (slots.size < 2) return out
        val order = slots.indices.sortedBy { slots[it].height }
        var group = ArrayList<Int>()
        fun flush() {
            if (group.isEmpty()) return
            val hs = group.map { slots[it].height }.sorted()
            val med = hs[hs.size / 2]
            for (i in group) out[i] = med
            group = ArrayList()
        }
        for (i in order) {
            if (group.isNotEmpty() && slots[i].height > slots[group.last()].height * 1.38f) flush()
            group += i
        }
        flush()
        return out
    }

    /** Fits every slot; [minX] and [maxX] are the photo's edges. The result is in the order of [slots]. */
    fun fitAll(
        slots: List<PriceSlot>, texts: List<String>, measure: PriceTextMeasure, minX: Float, maxX: Float,
        minSizePx: Float = 0f,
    ): List<PriceFit> {
        val normSlots = if (minSizePx > 0f && slots.size >= 2) {
            val hs = uniformHeights(slots)
            slots.mapIndexed { i, s -> s.copy(height = hs[i]) }
        } else slots
        val rows = rows(normSlots)
        val out = arrayOfNulls<PriceFit>(slots.size)
        for (row in rows) {
            val sorted = row.sortedBy { normSlots[it].cx }
            val rowCy = row.map { normSlots[it].cy }.average().toFloat()
            fun room(k: Int): Pair<Float, Float> {
                val s = normSlots[sorted[k]]
                val l = if (k == 0) minX else (normSlots[sorted[k - 1]].cx + normSlots[sorted[k - 1]].width / 2f + s.cx - s.width / 2f) / 2f
                val r = if (k == sorted.size - 1) maxX else (s.cx + s.width / 2f + normSlots[sorted[k + 1]].cx - normSlots[sorted[k + 1]].width / 2f) / 2f
                return l to r
            }
            val first = sorted.mapIndexed { k, i -> fitOne(normSlots[i], texts[i], measure, room(k).first, room(k).second, null, minSizePx) }
            val common = first.minOf { it.sizePx }
            for ((k, i) in sorted.withIndex()) {
                // The common size is the smallest any price of the row needed; one that needed less keeps its text form at that size.
                val f = fitOne(normSlots[i], texts[i], measure, room(k).first, room(k).second, common, minSizePx)
                out[i] = f.copy(cy = rowCy, top = minOf(slots[i].cy - slots[i].height / 2f, rowCy - f.sizePx * 0.68f),
                    bottom = maxOf(slots[i].cy + slots[i].height / 2f, rowCy + f.sizePx * 0.68f))
            }
        }
        return out.map { it!! }
    }

    /** Groups slot indexes whose vertical centers lie within half a text height of the row's first member. */
    fun rows(slots: List<PriceSlot>): List<List<Int>> {
        val rows = ArrayList<MutableList<Int>>()
        for (i in slots.indices.sortedBy { slots[it].cy }) {
            val row = rows.lastOrNull()
            if (row != null && abs(slots[row[0]].cy - slots[i].cy) <= ROW_TOLERANCE * maxOf(slots[row[0]].height, slots[i].height)) row += i
            else rows += mutableListOf(i)
        }
        return rows
    }

    /** One price: [leftLimit] and [rightLimit] bound how far the box may grow; [cap] (the row's common size) caps the size when set. */
    fun fitOne(
        slot: PriceSlot, full: String, measure: PriceTextMeasure, leftLimit: Float, rightLimit: Float, cap: Float?,
        minSizePx: Float = 0f,
    ): PriceFit {
        val h = slot.height
        val pad = PAD * h
        val boostedStart = if (minSizePx > 0f) maxOf(START * h, minOf(minSizePx, h * 1.15f)) else START * h
        val start = minOf(boostedStart, cap ?: Float.MAX_VALUE)
        val floor = minOf(maxOf(FLOOR * h, minOf(minSizePx, h * 1.05f)), start)
        val inner = slot.width - 2f * pad
        fun box(text: String, size: Float): PriceFit {
            val w = measure.width(text, size) + 2f * pad
            // Symmetric growth: never past the nearer neighbor, never narrower than the original box.
            val half = maxOf(slot.width / 2f, minOf(slot.cx - leftLimit, rightLimit - slot.cx))
            val bw = w.coerceIn(slot.width, 2f * half)
            return PriceFit(text, size, slot.cy, slot.cx - bw / 2f, slot.cx + bw / 2f, slot.cy - h / 2f, slot.cy + h / 2f)
        }
        val plain = bare(full)
        if (measure.width(full, start) <= inner) return box(full, start)
        if (measure.width(plain, start) <= inner) return box(plain, start)
        val w = measure.width(plain, start)
        val shrunk = if (w > 0f) start * inner / w else start
        if (shrunk >= floor) return box(plain, shrunk)
        // At the floor the box grows; when the neighbors leave less room than that, the text goes below the floor to fit it.
        val half = maxOf(slot.width / 2f, minOf(slot.cx - leftLimit, rightLimit - slot.cx))
        val room = 2f * half - 2f * pad
        val atFloor = measure.width(plain, floor)
        val size = if (atFloor <= room || atFloor <= 0f) floor else maxOf(1f, floor * room / atFloor)
        return box(plain, size)
    }
}
