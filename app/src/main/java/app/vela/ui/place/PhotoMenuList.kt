package app.vela.ui.place

import app.vela.core.phototext.PhotoMenuText
import app.vela.core.phototext.PhotoText
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** One translated text of the photo as the layout found it, before it was fitted: the whole wording, the printed one, its box, and [lines], its printed lines as they lie. */
internal class PhotoMenuEntry(val text: String, val original: String, val box: FloatArray, val h: Float, val per: Boolean, val upright: Boolean, val unread: Boolean = false, val lines: List<MenuBox> = emptyList())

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

/**
 * The slope of the print around a line. A photo held at an angle slants its rows, more in one place than another, and a short word's box says
 * little about it (the reader often gives it level): the middle slope of the five nearest long lines does.
 */
internal class MenuSlopes(lines: List<MenuBox>) {
    private val long = lines.filter { it.w >= 4f * it.h && abs(it.turn) < 30f }

    private val known = HashMap<MenuBox, Float>() // asked once for every price against every line

    fun at(b: MenuBox): Float = known.getOrPut(b) { long.sortedBy { abs(it.cy - b.cy) + 0.3f * abs(it.cx - b.cx) }.take(5).map { it.turn }.sorted().let { if (it.isEmpty()) b.turn else it[it.size / 2] } }

    /** Where [other]'s middle lies seen from [line]: how far along its writing, and how far off its middle. */
    fun from(line: MenuBox, other: MenuBox): Pair<Float, Float> {
        val r = Math.toRadians(at(line).toDouble()); val c = cos(r).toFloat(); val s = sin(r).toFloat()
        val dx = other.cx - line.cx; val dy = other.cy - line.cy
        return dx * c + dy * s to dy * c - dx * s
    }

    /** Whether [other] is the print of [line]: level with it and over more than half of the shorter one. */
    fun covers(line: MenuBox, other: MenuBox): Boolean {
        val (along, off) = from(line, other)
        return abs(off) < 0.5f * line.h && min(along + other.w / 2f, line.w / 2f) - max(along - other.w / 2f, -line.w / 2f) > 0.5f * min(line.w, other.w)
    }
}

/** The rows of a photo's list view, in the photo's own reading order: its columns, their headings, each dish with its prices. */
internal object PhotoMenuList {
    private class Draft(var text: String, var original: String, val box: FloatArray, val h: Float, val upright: Boolean, val cut: MenuCut? = null, val lines: List<MenuBox> = listOf(level(box))) { val prices = ArrayList<MenuPrice>(); var whole = box }

    fun rows(text: PhotoText, entries: List<PhotoMenuEntry>, w: Int, h: Int, piece: (FloatArray) -> MenuCut? = { null }): List<MenuRow> {
        val rows = entries.filter { !it.per }.mapTo(ArrayList()) { Draft(it.text, it.original, it.box, it.h, it.upright, if (it.unread) piece(it.box) else null, it.lines.ifEmpty { listOf(level(it.box)) }) }
        val printed = ArrayList<Printed>(); val dots = ArrayList<MenuBox>(); val pairs = ArrayList<Pair<FloatArray, String>>()
        val reads = text.lines.map { MenuBox.of(it.quad, w, h) to it.original }
        val slopes = MenuSlopes(reads.map { it.first })
        val cents = PhotoMenuText.writesCents(text.lines.map { it.original })
        text.lines.forEachIndexed { i, line ->
            val box = MenuBox.of(line.quad, w, h); val b = box.bounds(); val o = line.original
            val found = PhotoMenuText.prices(o, cents)
            if (found.isEmpty() && o.isNotBlank() && o.all { it in ".\u2026\u00B7_- " }) dots += box
            // A unit no region holds (its line has no translation of its own) is read from the print.
            for (p in found) {
                val (from, to) = app.vela.core.phototext.PhotoCents.span(line, p.first, p.last + 1)
                val spot = box.part(from, to); val at = spot.bounds()
                val per = entries.firstOrNull { e -> e.per && abs(mid(e.box) - mid(at)) < 0.6f * e.h && e.box[0] > at[0] && e.box[0] - at[2] < e.h && (e.lines.isEmpty() || e.lines.any { slopes.covers(box, it) }) }?.let { " " + PhotoMenuText.perWords(it.text, it.original) }.orEmpty()
                val figure = o.substring(p.first, p.last + 1)
                val cut = if (line.unsure) piece(floatArrayOf(at[0] - 0.9f * box.h, at[1] - 0.1f * box.h, at[2] + (if (per.isEmpty()) 0.6f else 0.12f) * box.h, at[3] + 0.1f * box.h)) // wide enough for a figure the reader left out
                     else null
                printed += Printed(spot, if (line.unsure) MenuPrice(per.trim(), cut) else MenuPrice(figure + per), box.takeIf { PhotoMenuText.letters(o.substring(0, p.first)) > 1 })
            }
            // Text that stayed as printed: English, names, and lines no translation came for. A foreign line beside its own English only lends its letters.
            val rest = PhotoMenuText.tidy(found.asReversed().fold(o) { s, p -> s.removeRange(p.first, p.last + 1) })
            // By a text's own printed lines: the upright bounds of a tilted line reach over the line below it.
            if (PhotoMenuText.letters(rest) < 2 || entries.any { e -> if (e.lines.isEmpty()) inside(b, e.box) else e.lines.any { slopes.covers(it, box) } }) return@forEachIndexed
            if (line.paragraph < 0 && line.translated.isBlank() && rest.any { it.isLetter() && it.code >= 0x370 } && text.targetLanguage.startsWith("en")) pairs += b to rest
            else {
                // A price the reader ran into the front of the next column's name is no part of that name's line.
                val lead = found.lastOrNull { PhotoMenuText.letters(o.substring(0, it.first)) < 2 }
                val name = if (lead == null) box else box.part(app.vela.core.phototext.PhotoCents.span(line, lead.first, lead.last + 1).second, 1f)
                rows += Draft(rest, "", b, if (b[3] - b[1] > 1.5f * (b[2] - b[0])) b[2] - b[0] else b[3] - b[1], false, lines = listOf(name))
            }
        }
        for ((b, foreign) in pairs) rows.filter { it.original.isEmpty() && abs(mid(it.box) - mid(b)) < 2.2f * max(it.h, b[3] - b[1]) && it.h < 1.8f * (b[3] - b[1]) && b[3] - b[1] < 1.8f * it.h && over(it.box, b) }.minByOrNull { abs(mid(it.box) - mid(b)) }?.original = foreign
        if (rows.isEmpty()) return emptyList()
        pair(rows, printed, dots, reads, slopes)
        val letters = text.lines.sumOf { l -> l.original.count { it.isLetter() } }
        val leftward = text.lines.sumOf { l -> l.original.count { it.code in 0x590..0x8FF } } * 2 > letters
        val upright = rows.count { it.upright } * 10 > rows.size * 6
        // Upright writing reads its columns from the right, Arabic its lines: the same order rule on a turned or mirrored page.
        val page = rows.map { r -> val b = r.whole; if (upright) floatArrayOf(b[1], w - b[2], b[3], w - b[0]) else if (leftward) floatArrayOf(w - b[2], b[1], w - b[0], b[3]) else b }
        val order = settle(order(rows.indices.toList(), page, rows.map { it.h }.sorted()[rows.size / 2]), rows, page)
        val body = rows.map { it.h }.sorted()[rows.size / 2]
        val priced = rows.count { it.prices.isNotEmpty() } * 2 > rows.size
        return order.mapIndexed { k, i ->
            val r = rows[i]
            val leads = priced && r.text.split(' ').size <= 4 && r.h >= 0.95f * body && order.getOrNull(k + 1)?.let { rows[it].prices.isNotEmpty() } == true
            MenuRow(r.text, if (r.original.equals(r.text, ignoreCase = true)) "" else r.original, r.prices, r.prices.isEmpty() && r.text.isNotEmpty() && (r.h >= 1.25f * body && r.text.length < 60 || leads), r.whole, r.cut)
        }
    }

    /** A printed price where it stands; [own] is the reader's line it shares with words before it. */
    private class Printed(val at: MenuBox, val price: MenuPrice, val own: MenuBox?)

    /** A price seen from one printed line of a row: [off] under (or over) that line's middle, [gap] from the line's end to the price. */
    private class Seen(val name: Int, val off: Float, val gap: Float, val width: Float, val h: Float)

    /**
     * Gives each price to its name. A price in the same printed line as words is theirs; a column of prices is paired with the column of
     * names beside it ([PhotoMenuColumns]); a price by itself goes to the text level with it, or to the one name it stands under. A price
     * no name can claim for sure stands in a row of its own.
     */
    private fun pair(rows: MutableList<Draft>, printed: List<Printed>, dots: List<MenuBox>, reads: List<Pair<MenuBox, String>>, slopes: MenuSlopes) {
        val names = rows.flatMapIndexed { i, r ->
            if (r.upright) emptyList() else r.lines.map { n ->
                val read = reads.firstOrNull { slopes.covers(it.first, n) }
                MenuName(i, n, read?.first ?: n, read?.second?.trimEnd()?.let { it.endsWith(':') || it.endsWith('\uFF1A') } == true)
            }
        }
        /** The lines level with price [p], on its left ([left]) or right; another text standing between hides the one behind it. */
        fun seen(p: MenuBox, left: Boolean): List<Seen> {
            val all = names.mapIndexedNotNull { k, m ->
                val n = m.box
                val (along, off) = slopes.from(n, p)
                val tall = min(n.h, p.h)
                if (abs(off) > 0.6f * tall || (if (left) along <= 0f else along >= 0f)) null else Seen(k, off, abs(along) - (n.w + p.w) / 2f, n.w, tall)
            }
            return all.filter { s -> all.none { o -> names[o.name].row != names[s.name].row && o.gap + o.width <= s.gap + 0.5f * o.h } }
        }
        // A price belongs to the name on its left, unless this photo writes its prices first.
        val first = printed.count { val l = seen(it.at, true).minOfOrNull { s -> s.gap }; val r = seen(it.at, false).minOfOrNull { s -> s.gap }; r != null && (l == null || r < l) } * 10 > printed.size * 6
        val owner = IntArray(printed.size) { -1 } // the line of [names] each price belongs to
        for ((i, p) in printed.withIndex()) if (p.own != null && !first) {
            owner[i] = names.indices.filter { val (along, off) = slopes.from(names[it].box, p.at); along > 0f && abs(off) < 0.6f * p.at.h && slopes.covers(p.own, names[it].box) }
                .minByOrNull { slopes.from(names[it].box, p.at).first } ?: -1
        }
        fun turned(b: MenuBox) = if (first) MenuBox(-b.cx, b.cy, b.w, b.h, -b.turn) else b
        val loose = printed.indices.filter { owner[it] < 0 }
        val taken = owner.toHashSet()
        val columns = PhotoMenuColumns.match(
            names.mapIndexed { k, n -> MenuName(n.row, turned(n.box), turned(n.print), n.head || k in taken) },
            loose.map { turned(printed[it].at) }, dots.map(::turned), if (first) MenuSlopes(reads.map { turned(it.first) }) else slopes,
        )
        loose.forEachIndexed { k, i -> owner[i] = columns[k] }
        // A price in no column, or under its name: level with a text, or alone under one name.
        val bounds = printed.map { it.at.bounds() }
        val single = PhotoMenuColumns.columns(loose.map { turned(printed[it].at) }).filter { it.size == 1 }.map { loose[it[0]] }
        val alone = loose.filterIndexed { k, i -> columns[k] == PhotoMenuColumns.UNDER || (columns[k] < 0 && i in single) }
        for (i in loose) if (owner[i] < 0) owner[i] = -1
        val given = owner.filter { it >= 0 }.mapTo(HashSet()) { names[it].row }
        for ((i, s) in alone.flatMap { i -> seen(printed[i].at, !first).map { i to it } }.sortedBy { abs(it.second.off) / it.second.h }) {
            if (owner[i] >= 0 || names[s.name].head) continue
            // A second price on a line only as a column beside the first.
            val there = printed.indices.filter { owner[it] == s.name }
            if (there.isEmpty() || there.any { abs(printed[it].at.cx - printed[i].at.cx) - (printed[it].at.w + printed[i].at.w) / 2f in 0f..6f * s.h }) { owner[i] = s.name; given += names[s.name].row }
        }
        val above = arrayOfNulls<Int>(printed.size)
        for (i in alone) {
            if (owner[i] >= 0) continue
            val p = bounds[i]
            val up = rows.indices.filter { k -> val r = rows[k]; k !in given && r.box[3] <= p[1] + 0.5f * r.h && p[1] - r.box[3] < 4 * r.h && over(r.box, p) }.maxByOrNull { rows[it].box[3] }
                ?: continue
            // With a second line of text right over that one it is not clear whose price this is: a producer under a wine's name.
            val r = rows[up]
            if (rows.indices.none { k -> k != up && over(rows[k].box, r.box) && rows[k].box[1] < r.box[1] && r.box[1] - rows[k].box[3] < 0.8f * r.h }) { above[i] = up; given += up }
        }
        for (i in printed.indices.sortedWith(compareBy({ owner[it].let { k -> if (k < 0) 0f else names[k].box.cy } }, { printed[it].at.cx }))) {
            val k = if (owner[i] >= 0) names[owner[i]].row else above[i]
            if (k != null) { rows[k].prices += printed[i].price; rows[k].whole = join(rows[k].whole, bounds[i]) }
        }
        for (i in printed.indices) if (owner[i] < 0 && above[i] == null) rows += Draft("", "", bounds[i], printed[i].at.h, false).also { it.prices += printed[i].price }
    }

    private fun level(b: FloatArray) = MenuBox((b[0] + b[2]) / 2f, (b[1] + b[3]) / 2f, b[2] - b[0], b[3] - b[1], 0f)

    private fun mid(b: FloatArray) = (b[1] + b[3]) / 2f
    private fun over(a: FloatArray, b: FloatArray) = min(a[2], b[2]) - max(a[0], b[0]) > 0f
    private fun join(a: FloatArray, b: FloatArray) = floatArrayOf(min(a[0], b[0]), min(a[1], b[1]), max(a[2], b[2]), max(a[3], b[3]))
    private fun inside(line: FloatArray, r: FloatArray): Boolean {
        val x = min(line[2], r[2]) - max(line[0], r[0]); val y = min(line[3], r[3]) - max(line[1], r[1])
        return x > 0f && y > 0.5f * min(line[3] - line[1], r[3] - r[1]) && x > 0.5f * min(line[2] - line[0], r[2] - r[0])
    }

    /**
     * Two fixes to the reading order. Heads that share a printed line ("100cl 50cl") read left to right, as the price columns under them do.
     * A price with no name follows the row it stands under in its own column, so another column's heading does not seem to own it.
     */
    private fun settle(order: List<Int>, rows: List<Draft>, page: List<FloatArray>): List<Int> {
        val out = order.toMutableList()
        fun head(i: Int) = rows[i].prices.isEmpty() && rows[i].text.length in 1..8 && rows[i].text.any { it.isDigit() }
        for (k in 1 until out.size) {
            var j = k
            while (j > 0 && head(out[j]) && head(out[j - 1]) && abs(mid(page[out[j]]) - mid(page[out[j - 1]])) < 0.5f * rows[out[j]].h && page[out[j]][0] < page[out[j - 1]][0]) { out[j] = out[j - 1].also { out[j - 1] = out[j] }; j-- }
        }
        for (i in order) {
            if (rows[i].text.isNotEmpty() || rows[i].original.isNotEmpty() || rows[i].prices.isEmpty()) continue
            val b = page[i]
            val up = out.filter { it != i && over(page[it], b) && page[it][1] < b[1] && page[it][0] < b[0] - 0.5f * rows[i].h }.maxByOrNull { page[it][1] } ?: continue
            out.remove(i); out.add(out.indexOf(up) + 1, i)
        }
        return out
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
