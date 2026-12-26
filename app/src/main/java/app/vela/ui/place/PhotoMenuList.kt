package app.vela.ui.place

import app.vela.core.phototext.PhotoMenuText
import app.vela.core.phototext.PhotoText
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One translated text of the photo as the layout found it, before it was fitted: the whole wording, the printed one, its box. */
internal class PhotoMenuEntry(val text: String, val original: String, val box: FloatArray, val h: Float, val per: Boolean, val upright: Boolean, val unread: Boolean = false)

/** One printed price. */
internal class MenuPrice(
    val printed: String,
    /** The price as the photo shows it, when the reading is not sure of it: the list then shows this in the place of figures. */
    val cut: MenuCut? = null,
)

/** A piece of the photo. */
internal class MenuCut(val w: Int, val h: Int, val px: IntArray)

/** One row of the list view; [cut]: the words as they stand on the photo, when they could not be read; [box] is its place on the photo in photo pixels. */
internal class MenuRow(val text: String, val original: String, val prices: List<MenuPrice>, val heading: Boolean, val box: FloatArray, val cut: MenuCut? = null)

/** The rows of a photo's list view, in the photo's own reading order: its columns, their headings, each dish with its prices. */
internal object PhotoMenuList {
    private class Draft(var text: String, var original: String, val box: FloatArray, val h: Float, val upright: Boolean, val cut: MenuCut? = null) { val prices = ArrayList<MenuPrice>(); var whole = box }

    fun rows(text: PhotoText, entries: List<PhotoMenuEntry>, w: Int, h: Int, piece: (FloatArray) -> MenuCut? = { null }): List<MenuRow> {
        val rows = entries.filter { !it.per }.mapTo(ArrayList()) { Draft(it.text, it.original, it.box, it.h, it.upright, if (it.unread) piece(it.box) else null) }
        val printed = ArrayList<Pair<FloatArray, MenuPrice>>(); val pairs = ArrayList<Pair<FloatArray, String>>()
        text.lines.forEachIndexed { i, line ->
            val box = MenuBox.of(line.quad, w, h); val b = box.bounds(); val o = line.original
            val found = PhotoMenuText.prices(o)
            // A unit no region holds (its line has no translation of its own) is read from the print.
            for (p in found) {
                val (from, to) = app.vela.core.phototext.PhotoCents.span(line, p.first, p.last + 1)
                val at = box.part(from, to).bounds()
                val per = entries.firstOrNull { it.per && abs(mid(it.box) - mid(at)) < 0.6f * it.h && it.box[0] > at[0] && it.box[0] - at[2] < it.h }?.let { " " + PhotoMenuText.perWords(it.text, it.original) }.orEmpty()
                val figure = o.substring(p.first, p.last + 1)
                val cut = if (line.unsure) piece(floatArrayOf(at[0] - 0.9f * box.h, at[1] - 0.1f * box.h, at[2] + (if (per.isEmpty()) 0.6f else 0.12f) * box.h, at[3] + 0.1f * box.h)) // wide enough for a figure the reader left out
                     else null
                printed += at to if (line.unsure) MenuPrice(per.trim(), cut) else MenuPrice(figure + per)
            }
            // Text that stayed as printed: English, names, and lines no translation came for. A foreign line beside its own English only lends its letters.
            val rest = PhotoMenuText.tidy(found.asReversed().fold(o) { s, p -> s.removeRange(p.first, p.last + 1) })
            if (PhotoMenuText.letters(rest) < 2 || entries.any { inside(b, it.box) }) return@forEachIndexed
            if (line.paragraph < 0 && line.translated.isBlank() && rest.any { it.isLetter() && it.code >= 0x370 } && text.targetLanguage.startsWith("en")) pairs += b to rest
            else rows += Draft(rest, "", b, if (b[3] - b[1] > 1.5f * (b[2] - b[0])) b[2] - b[0] else b[3] - b[1], false)
        }
        for ((b, foreign) in pairs) rows.filter { it.original.isEmpty() && abs(mid(it.box) - mid(b)) < 2.2f * max(it.h, b[3] - b[1]) && it.h < 1.8f * (b[3] - b[1]) && b[3] - b[1] < 1.8f * it.h && over(it.box, b) }.minByOrNull { abs(mid(it.box) - mid(b)) }?.original = foreign
        if (rows.isEmpty()) return emptyList()
        // A price belongs to the name on its left, unless this photo writes its prices first.
        fun beside(p: FloatArray, left: Boolean) = rows.filter { r ->
            mid(p) > r.box[1] - 0.25f * r.h && mid(p) < r.box[3] + 0.25f * r.h && (if (left) p[0] - r.box[2] else r.box[0] - p[2]) > -0.5f * r.h
        }.minByOrNull { r -> if (left) p[0] - r.box[2] else r.box[0] - p[2] }
        val first = printed.count { (p, _) -> val l = beside(p, true); val r = beside(p, false); r != null && (l == null || r.box[0] - p[2] < p[0] - l.box[2]) } * 10 > printed.size * 6
        for ((p, price) in printed) {
            val r = beside(p, !first) ?: rows.filter { it.box[3] <= p[1] + 0.5f * it.h && p[1] - it.box[3] < 4 * it.h && over(it.box, p) }.maxByOrNull { it.box[3] } ?: beside(p, first)
            if (r != null) { r.prices += price; r.whole = join(r.whole, p) } else rows += Draft("", "", p, p[3] - p[1], false).also { it.prices += price }
        }
        val letters = text.lines.sumOf { l -> l.original.count { it.isLetter() } }
        val leftward = text.lines.sumOf { l -> l.original.count { it.code in 0x590..0x8FF } } * 2 > letters
        val upright = rows.count { it.upright } * 10 > rows.size * 6
        // Upright writing reads its columns from the right, Arabic its lines: the same order rule on a turned or mirrored page.
        val page = rows.map { r -> val b = r.whole; if (upright) floatArrayOf(b[1], w - b[2], b[3], w - b[0]) else if (leftward) floatArrayOf(w - b[2], b[1], w - b[0], b[3]) else b }
        val order = order(rows.indices.toList(), page, rows.map { it.h }.sorted()[rows.size / 2])
        val body = rows.map { it.h }.sorted()[rows.size / 2]
        val priced = rows.count { it.prices.isNotEmpty() } * 2 > rows.size
        return order.mapIndexed { k, i ->
            val r = rows[i]
            val leads = priced && r.text.split(' ').size <= 4 && r.h >= 0.95f * body && order.getOrNull(k + 1)?.let { rows[it].prices.isNotEmpty() } == true
            MenuRow(r.text, if (r.original.equals(r.text, ignoreCase = true)) "" else r.original, r.prices, r.prices.isEmpty() && r.text.isNotEmpty() && (r.h >= 1.25f * body && r.text.length < 60 || leads), r.whole, r.cut)
        }
    }

    private fun mid(b: FloatArray) = (b[1] + b[3]) / 2f
    private fun over(a: FloatArray, b: FloatArray) = min(a[2], b[2]) - max(a[0], b[0]) > 0f
    private fun join(a: FloatArray, b: FloatArray) = floatArrayOf(min(a[0], b[0]), min(a[1], b[1]), max(a[2], b[2]), max(a[3], b[3]))
    private fun inside(line: FloatArray, r: FloatArray): Boolean {
        val x = min(line[2], r[2]) - max(line[0], r[0]); val y = min(line[3], r[3]) - max(line[1], r[1])
        return x > 0f && y > 0.5f * min(line[3] - line[1], r[3] - r[1]) && x > 0.5f * min(line[2] - line[0], r[2] - r[0])
    }

    /** Reading order: split at a free vertical strip (left column first); a headline across the columns is split off first. */
    internal fun order(ids: List<Int>, page: List<FloatArray>, h: Float): List<Int> {
        fun strip(set: List<Int>): Float? {
            if (set.size < 4) return null
            val s = set.sortedBy { page[it][0] }
            var right = page[s[0]][2]; var best: Float? = null; var wide = 0.6f * h
            for (k in 1 until s.size) {
                val gap = page[s[k]][0] - right
                if (k >= 2 && s.size - k >= 2 && gap > wide) { wide = gap; best = right + gap / 2f }
                right = max(right, page[s[k]][2])
            }
            return best
        }
        strip(ids)?.let { x -> val (a, b) = ids.partition { page[it][0] < x }; return order(a, page, h) + order(b, page, h) }
        // The longest run of rows that does fall into columns; what stands above and below it goes before and after.
        val s = ids.sortedBy { page[it][1] }
        val cuts = arrayListOf(0); var bottom = Float.NEGATIVE_INFINITY
        for (k in 1 until s.size) { bottom = max(bottom, page[s[k - 1]][3]); if (page[s[k]][1] >= bottom - 0.3f * h) cuts += k }
        cuts += s.size
        val pace = 1 + cuts.size / 40 // a page of two hundred rows is tried in coarser steps
        for (len in cuts.size - 2 downTo 1 step pace) for (k in 0 until cuts.size - len step pace) {
            val run = s.subList(cuts[k], cuts[k + len])
            if (strip(run) != null) return order(s.subList(0, cuts[k]), page, h) + order(run, page, h) + order(s.subList(cuts[k + len], s.size), page, h)
        }
        // One column: top to bottom, what shares a line from left to right.
        val out = ArrayList<Int>(); var k = 0
        val rows = ids.sortedBy { mid(page[it]) }
        while (k < rows.size) {
            val from = mid(page[rows[k]]); var e = k
            while (e < rows.size && mid(page[rows[e]]) - from < 0.5f * h) e++
            out += rows.subList(k, e).sortedBy { page[it][0] }
            k = e
        }
        return out
    }
}
