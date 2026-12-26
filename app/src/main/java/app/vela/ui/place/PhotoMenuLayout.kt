package app.vela.ui.place

import app.vela.core.phototext.PhotoCents
import app.vela.core.phototext.PhotoMenuText
import app.vela.core.phototext.PhotoText
import app.vela.core.phototext.PhotoTextAlignment
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Width of a text per pixel of type size, in one of the four cuts. */
internal fun interface MenuMeasure { fun width(text: String, bold: Boolean, narrow: Boolean): Float }

internal enum class MenuKind { TEXT, PER, PRICE }

/** One finished piece of the overlay, in photo pixels. [rect] is the block before its [turn] about the pivot; a quarter turn runs along [rect]'s height. */
internal class MenuItem(
    val kind: MenuKind, val rows: List<String>, val sizePx: Float, val bold: Boolean, val narrow: Boolean, val align: Int, val rect: FloatArray, val turn: Float,
    val ink: Int, val ground: Int, val pivotX: Float, val pivotY: Float, val plate: FloatArray?, val painted: List<IntArray>, val original: String, val full: String, val level: Int, val tap: FloatArray,
    /** Its column, its print's height, and which row of its text it is: every row is a piece of its own, in the box of the printed line it replaces. */
    val column: Int = -1, val type: Float = 0f, val row: Int = 0,
) {
    val contrast: Float get() = MenuPixels.contrast(ink, ground)
    val shape: MenuShape get() = if (turn == 90f) MenuShape.of(rect) else MenuShape.of(MenuShape.ink(rect, 0.12f * sizePx), turn, pivotX, pivotY)
}

/** A text's place as it stands on the photo, turned or not: two meet only when the turned boxes do, not when their upright bounds do. */
internal class MenuShape(val bounds: FloatArray, private val corners: FloatArray?) {
    fun meets(o: MenuShape, by: Float): Boolean {
        val a = bounds; val b = o.bounds
        if (a[0] >= b[2] - by || b[0] >= a[2] - by || a[1] >= b[3] - by || b[1] >= a[3] - by) return false
        if (corners == null && o.corners == null) return true
        val p = corners ?: box(a); val q = o.corners ?: box(b)
        // Two boxes are apart when they are along one of their own four directions.
        for (s in listOf(p, q)) for (k in 0..1) {
            var x = s[2 * k + 2] - s[2 * k]; var y = s[2 * k + 3] - s[2 * k + 1]
            val n = kotlin.math.sqrt(x * x + y * y); if (n < 0.01f) continue
            x /= n; y /= n
            var p0 = Float.MAX_VALUE; var p1 = -Float.MAX_VALUE; var q0 = Float.MAX_VALUE; var q1 = -Float.MAX_VALUE
            for (i in 0..3) { val u = p[2 * i] * x + p[2 * i + 1] * y; p0 = min(p0, u); p1 = max(p1, u); val v = q[2 * i] * x + q[2 * i + 1] * y; q0 = min(q0, v); q1 = max(q1, v) }
            if (p1 <= q0 + by || q1 <= p0 + by) return false
        }
        return true
    }

    companion object {
        private fun box(b: FloatArray) = floatArrayOf(b[0], b[1], b[2], b[1], b[2], b[3], b[0], b[3])

        /** [rect] turned by [turn] degrees about ([px], [py]). */
        fun of(rect: FloatArray, turn: Float = 0f, px: Float = 0f, py: Float = 0f): MenuShape {
            if (turn == 0f) return MenuShape(rect, null)
            val a = Math.toRadians(turn.toDouble()); val c = kotlin.math.cos(a).toFloat(); val s = kotlin.math.sin(a).toFloat()
            val q = box(rect)
            for (i in 0..3) { val dx = q[2 * i] - px; val dy = q[2 * i + 1] - py; q[2 * i] = px + dx * c - dy * s; q[2 * i + 1] = py + dx * s + dy * c }
            return MenuShape(floatArrayOf(min(min(q[0], q[2]), min(q[4], q[6])), min(min(q[1], q[3]), min(q[5], q[7])), max(max(q[0], q[2]), max(q[4], q[6])), max(max(q[1], q[3]), max(q[5], q[7]))), q)
        }

        /** A printed text's own place: a reader's box stands a little above and below its letters. */
        fun of(b: MenuBox) = of(ink(floatArrayOf(b.cx - b.w / 2, b.cy - b.h / 2, b.cx + b.w / 2, b.cy + b.h / 2), if (b.h > 1.5f * b.w) 0f else 0.1f * b.h), b.turn, b.cx, b.cy)

        /** Rows without the air above and below their letters. */
        fun ink(r: FloatArray, by: Float) = floatArrayOf(r[0], r[1] + by, r[2], r[3] - by)
    }
}

/** [left] counts the foreign items no text could be drawn for (they stay as photographed). */
internal class MenuPlan(val w: Int, val h: Int, val items: List<MenuItem>, val kept: List<MenuShape>, val left: List<String>)

/**
 * Where every translated text of a photo goes. It takes the place of its own print: the paper is painted over the print, and the English
 * stands in the printed line's box, at its turn and in its color, running on only over plain free ground beside or below it. A column has
 * one size, at most 1 sp apart; the fullest wording that fits at that size is taken. A price is never wiped, moved or written again. What
 * finds no room at [FLOOR_SP] stays as printed.
 */
internal class PhotoMenuLayout(private val pix: MenuPixels, private val sp: Float, private val measure: MenuMeasure) {
    /** One wording with its words measured in the four cuts. */
    private inner class Words(val level: Int, text: String) {
        val words = text.split(' ').filter { it.isNotEmpty() }
        private val widths = arrayOfNulls<FloatArray>(4)
        fun widths(bold: Boolean, narrow: Boolean): FloatArray {
            val k = (if (bold) 1 else 0) + (if (narrow) 2 else 0)
            return widths[k] ?: FloatArray(words.size) { measure.width(words[it], bold, narrow) }.also { widths[k] = it }
        }
    }

    private class Fit(val words: List<String>, val level: Int, val ends: IntArray, val widths: FloatArray, val split: Int) {
        fun rows(): List<String> { var from = 0; return ends.map { e -> words.subList(from, e).joinToString(" ").also { from = e } } }
    }

    /** A stretch of a printed line, 0..1 along it. */
    private class Strip(val line: Int, val from: Float, val to: Float, /** Where the dots after it end, which a longer text may cover. */ val dots: Float = to)

    private class Seg(val line: Int, val from: Int, val to: Int, val price: Boolean, val unit: Boolean = false)

    private val LEADERS = "\u2026.\u00B7\u30FB\uFF65\u22EF_-\u2014\u2013"

    /** A translated text and the printed lines it replaces: it is set in their [boxes] and on the plain free ground beside and below them. */
    private inner class Region(var boxes: List<MenuBox>, val strips: List<Strip>, val text: String, val original: String, val upright: Boolean, val align: Int, val per: Boolean) {
        val h: Float = boxes.map { if (upright) it.w else it.h }.sorted()[boxes.size / 2]
        val box: FloatArray = boxes.map { it.bounds() }.let { b -> floatArrayOf(b.minOf { it[0] }, b.minOf { it[1] }, b.maxOf { it[2] }, b.maxOf { it[3] }) }
        val cuts: List<Words> = (if (per) PhotoMenuText.perWordings(text, original) else PhotoMenuText.wordings(text)).map { Words(it.level, it.text) }
        /** The space from one of its printed lines to the next: tight lines leave less height than their boxes say. */
        val pitch: Float = (1 until boxes.size).mapNotNull { k ->
            if (upright) abs(boxes[k].cx - boxes[k - 1].cx).takeIf { it > 0.4f * h }
            else { val a = along(boxes[k], boxes[k - 1].turn); val b = along(boxes[k - 1], boxes[k - 1].turn); (a[1] + a[3] - b[1] - b[3]).let { abs(it) / 2f }.takeIf { it > 0.4f * h } }
        }.minOrNull() ?: Float.MAX_VALUE
        /** The type height it is sized by: its own, or its column's when the box only came out a little taller or lower. */
        var type = h
        /** The smallest type it may take: 8 sp, or the print's own height where that is smaller. What needs less stays as printed until the photo is pinched in, and is in the list. */
        val least: Float get() = if (per) 0.42f * h else min(FLOOR_SP * sp, min(type, pitch) / TALL)
        /** The size its column is set in, and which column that is. */
        var col = 0f; var column = -1
        var size = 0f
        var bold = false
        var narrow = false
        var fit: Fit? = null
        /** Scraps of print inside this text's own place that were read apart from it: wiped with it. */
        val scraps = ArrayList<MenuBox>()
        val middle: Float get() = (box[1] + box[3]) / 2f
        val look: MenuPixels.Look by lazy { pix.look(boxes, h) }
        /** Its lines with the free ground each may run on over, then free lines under the last one. */
        var room: List<MenuBox> = boxes
        fun wide(i: Int) = if (upright) room[i].h else room[i].w
    }

    private val space = Array(4) { measure.width("n n", it and 1 == 1, it and 2 == 2) - measure.width("nn", it and 1 == 1, it and 2 == 2) }

    /** Lays the words out over the first [lines] of its lines, each split into [split] rows; null when they do not all go in. */
    private fun wrap(w: Words, r: Region, size: Float, lines: Int, split: Int, bold: Boolean, narrow: Boolean): Fit? {
        if (w.words.isEmpty()) return null
        val each = w.widths(bold, narrow); val gap = space[(if (bold) 1 else 0) + (if (narrow) 2 else 0)]
        val most = lines * split
        val ends = IntArray(most); val wide = FloatArray(most); var n = 0; var cur = 0f; var i = 0
        while (i < each.size) {
            val lim = r.wide(n / split) * SLACK / size
            val next = if (cur == 0f) each[i] else cur + gap + each[i]
            if (next <= lim) { cur = next; i++; continue }
            // A word too long for this line goes to the next one, which may be longer.
            ends[n] = i; wide[n] = cur * size; n++
            if (n == most) return null
            cur = 0f
        }
        ends[n] = each.size; wide[n] = cur * size; n++
        return Fit(w.words, w.level, ends.copyOf(n), wide.copyOf(n), split)
    }

    /** A way to set a name: the wordings allowed, on the printed rows or on [more] of them (inside tall boxes, or on free ground below), and what that costs its column. */
    private class Way(val levels: IntRange, val more: Boolean, val cost: Float)

    private fun fit(r: Region, size: Float, bold: Boolean, narrow: Boolean, way: Way): Fit? {
        val high = min(max(r.h, 0.9f * r.type), r.pitch); val own = r.boxes.size; val whole = size * TALL <= high * 1.01f
        for (c in r.cuts) if (c.level in way.levels) {
            if (!way.more) { if (whole) wrap(c, r, size, own, 1, bold, narrow)?.let { return it }; continue }
            if (r.upright) return null
            if (whole) for (n in own + 1..r.room.size) wrap(c, r, size, n, 1, bold, narrow)?.let { return it }
            for (split in 2..(1.06f * high / (LINE * size)).toInt()) wrap(c, r, size, own, split, bold, narrow)?.let { return it }
        }
        return null
    }

    /** The sizes [r] may take: its column's, then up to 1 sp less; a unit goes with its price instead. */
    private fun sizes(r: Region): List<Float> =
        if (r.per) generateSequence(0.84f * r.h) { s -> if (s <= r.least + 0.01f) null else max(s * 0.9f, r.least) }.toList()
        else min(r.col, min(max(r.h, 0.9f * r.type), r.pitch) / TALL).let { s -> listOf(s, s - 0.5f * sp, s - sp) }.map { max(it, r.least) }.filter { it >= r.col - 1.01f * sp || r.pitch < r.h }.distinct()

    /**
     * Sets [r] in its column's size with the fullest wording that goes in, on its own rows or on one more; 1 sp smaller at the most. False
     * when nothing goes in: then the print stays.
     */
    private fun choose(r: Region, bold: Boolean): Boolean {
        r.bold = bold
        for (s in sizes(r)) for (way in WAYS) for (n in if (r.per) booleanArrayOf(true) else booleanArrayOf(false, true)) fit(r, s, bold, n, way)?.let { r.fit = it; r.size = s; r.narrow = n; return true }
        r.fit = null
        return false
    }

    /** What the column pays when [r] is set at [size]. */
    private fun cost(r: Region, size: Float, bold: Boolean): Float {
        r.col = size
        for (s in sizes(r)) for (way in WAYS) if (fit(r, s, bold, true, way) != null) return way.cost + 0.25f * (size - s) / sp
        return 3f
    }

    /** [textOn]: the translation is drawn. [conversions]: per line, each printed price and what it is in the owner's currency. */
    fun plan(text: PhotoText, textOn: Boolean = true, conversions: Map<Int, List<Pair<String, String>>> = emptyMap()): MenuPlan {
        val kept = ArrayList<MenuBox>(); val left = ArrayList<String>()
        val regions = if (textOn) regions(text, kept, left) else ArrayList<Region>()
        // A line is wiped whole or not at all: a word of it the reader left untranslated goes with the rest, inside the text or a sign or two beside it.
        val across = regions.none { it.upright }
        if (textOn) for (scrap in kept.filter { it in loose }) {
            val r = regions.firstOrNull { r ->
                val b = r.box; val row = scrap.cy > b[1] + 0.15f * r.h && scrap.cy < b[3] - 0.15f * r.h
                !r.per && !r.upright && abs(r.boxes[0].turn) < 3f && row && (
                    (scrap.cx > b[0] && scrap.cx < b[2] && scrap.w < 0.6f * (b[2] - b[0])) ||
                        (across && scrap.w < 2.2f * r.h && scrap.h < 1.4f * r.h && max(scrap.cx - scrap.w / 2 - b[2], b[0] - scrap.cx - scrap.w / 2) < 1.5f * r.h && (scrap.cx > b[2] || scrap.cx < b[0])))
            } ?: continue
            kept.remove(scrap); r.scraps += scrap
        }
        if (!textOn) for (l in text.lines) kept += MenuBox.of(l.quad, pix.w, pix.h)
        unreadPrices(text, regions, kept, left)
        val prices = kept.filter { it !in loose }
        trim(regions, prices)
        val prints = regions.flatMap { r -> r.boxes.map { it to r } } + kept.map { it to null }
        for (r in regions) ground(r, prints.filter { it.second !== r }.map { it.first })
        if (regions.isNotEmpty()) layout(regions)
        val shapes = kept.map { MenuShape.of(it) }
        apart(regions, prices.map { MenuShape.of(it) })
        val tags = tags(text, conversions, regions, kept.map { it.bounds() } + regions.flatMap { r -> shapes(r).map { it.bounds } })
        return MenuPlan(pix.w, pix.h, paint(regions, kept, left) + tags.map { it.item() }, shapes, left)
    }

    /** Finds the free ground of [r]: along its lines to the open side of its alignment (both, evenly, about a middle), and up to two free lines below. */
    private fun ground(r: Region, others: List<MenuBox>) {
        r.room = r.boxes
        if (r.upright) return
        val look = r.look; if (look.busy) return
        val air = AIR * sp; val limit = 16 * r.h; val edge = if (r.per) 3f else 0.022f * pix.w
        fun widen(b: MenuBox): MenuBox {
            val right = if (r.align <= 0) pix.open(b, 1, limit, look.paper, others, air, edge) else 0f
            val left = if (r.align >= 0) pix.open(b, -1, limit, look.paper, others, air, edge) else 0f
            val a = if (r.align == 0) min(left, right) else left; val z = if (r.align == 0) a else right
            val rad = Math.toRadians(b.turn.toDouble()); val d = (z - a) / 2
            return MenuBox(b.cx + d * kotlin.math.cos(rad).toFloat(), b.cy + d * kotlin.math.sin(rad).toFloat(), b.w + a + z, b.h, b.turn)
        }
        val room = r.boxes.mapIndexedTo(ArrayList()) { k, b ->
            // The dots to the price are this line's own print: the text may run on over them.
            val s = r.strips.getOrNull(k); val more = if (s != null && r.align < 0 && s.dots > s.to) (s.dots - s.to) / (s.to - s.from) * b.w - air else 0f
            if (more <= 0f) widen(b) else { val rad = Math.toRadians(b.turn.toDouble()); widen(MenuBox(b.cx + more / 2 * kotlin.math.cos(rad).toFloat(), b.cy + more / 2 * kotlin.math.sin(rad).toFloat(), b.w + more, b.h, b.turn)) }
        }
        val last = r.boxes.last(); val rad = Math.toRadians(last.turn.toDouble()); val c = kotlin.math.cos(rad).toFloat(); val s = kotlin.math.sin(rad).toFloat()
        // A free line below starts where the text starts: a point there, run along the ground as far as it goes.
        if (!r.per) for (k in 1..2) {
            val down = k * 1.08f * last.h; val start = r.align * last.w / 2f
            val seed = MenuBox(last.cx + start * c - down * s, last.cy + start * s + down * c, 0f, last.h, last.turn)
            val line = widen(seed)
            if (line.w < 0.6f * last.w || line.w < 3 * last.h) break
            room += line
        }
        r.room = room
    }

    /**
     * On a menu written in columns every name has a price in it or under it. Where the reader found none, it took the price for signs or saw
     * nothing, and wiping the name could wipe that price: the column keeps its print.
     */
    private fun unreadPrices(text: PhotoText, regions: MutableList<Region>, kept: MutableList<MenuBox>, left: MutableList<String>) {
        val prices = kept.filter { it !in loose }
        if (prices.size < 3) return
        val bare = regions.filter { r -> r.upright && r.strips.none { PhotoMenuText.prices(text.lines[it.line].original).isNotEmpty() } && prices.none { p ->
            val w = r.box[2] - r.box[0]; p.cx > r.box[0] - 0.3f * w && p.cx < r.box[2] + 0.3f * w && p.cy > r.box[1] && p.cy < r.box[3] + 4 * w
        } }
        val under = regions.filter { r -> !r.upright && !r.per && bare.any { o -> val x = (r.box[0] + r.box[2]) / 2f; x > o.box[0] && x < o.box[2] && r.box[1] > o.box[1] && r.box[1] - o.box[3] < r.h } }
        for (r in bare + under) { regions.remove(r); kept += r.boxes; left += r.original }
    }

    /** Where a price of the same row stands in a text's box, the text's box ends before it. */
    private fun trim(regions: List<Region>, prices: List<MenuBox>) {
        for (r in regions) if (!r.upright) r.boxes = r.boxes.map { b ->
            var from = 0f; var to = 1f; val me = along(b, b.turn)
            for (p in prices) {
                val o = along(p, b.turn)
                if (min(me[3], o[3]) - max(me[1], o[1]) < 0.3f * min(b.h, p.h) || o[2] <= me[0] || o[0] >= me[2]) continue
                val a = (o[0] - me[0] - 1f) / b.w; val c = (o[2] - me[0] + 1f) / b.w
                if (1f - a < c) to = min(to, a) else from = max(from, c)
            }
            if (to - from < 0.35f || (from == 0f && to == 1f)) b else b.part(from, to)
        }
    }

    /** The reader's boxes sometimes overlap, and two texts may reach for the same free ground: the later one goes back into its print, or stays as printed. */
    private fun apart(regions: List<Region>, prices: List<MenuShape>) {
        val done = ArrayList<MenuShape>()
        fun meets(mine: List<MenuShape>) = mine.any { m -> prices.any { m.meets(it, 1.5f) } || done.any { m.meets(it, 1.5f) } }
        for (r in regions.sortedBy { if (it.per) 1 else 0 }) {
            var mine = shapes(r)
            if (mine.isNotEmpty() && meets(mine) && r.room !== r.boxes) { r.room = r.boxes; choose(r, r.bold); mine = shapes(r) }
            if (mine.isEmpty()) continue
            if (meets(mine)) r.fit = null else done += mine
        }
    }

    private fun shapes(r: Region): List<MenuShape> = r.fit?.let { f -> f.ends.indices.map { k -> val (at, b) = seat(r, k); if (r.upright) MenuShape.of(at) else MenuShape.of(MenuShape.ink(at, 0.12f * r.size), b.turn, b.cx, b.cy) } }.orEmpty()

    /** The place of row [k] of [r]: before its box's own turn, or its upright bounds when it runs along an upright column. */
    private fun seat(r: Region, k: Int): Pair<FloatArray, MenuBox> {
        val f = r.fit!!; val b = r.room[k / f.split]; val w = f.widths[k]; val high = LINE * r.size
        if (r.upright) { val top = b.cy - b.h / 2; return floatArrayOf(b.cx - high / 2, top, b.cx + high / 2, top + w) to b }
        val x = when (r.align) { -1 -> b.cx - b.w / 2; 1 -> b.cx + b.w / 2 - w; else -> b.cx - w / 2 }
        val here = if (k / f.split == (f.ends.size - 1) / f.split) (f.ends.size - 1) % f.split + 1 else f.split // the last line may hold fewer rows
        val y = b.cy + (k % f.split - here / 2f) * high
        return floatArrayOf(x, y, x + w, y + high) to b
    }

    /** The kept lines that hold no price. */
    private val loose = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MenuBox, Boolean>())

    // --- What is text, what stays ---

    private fun regions(text: PhotoText, kept: MutableList<MenuBox>, left: MutableList<String>): ArrayList<Region> {
        val out = ArrayList<Region>()
        val lines = text.lines
        val box = lines.map { MenuBox.of(it.quad, pix.w, pix.h) }
        fun upright(i: Int) = box[i].h > 1.5f * box[i].w && abs(box[i].turn) < 45f && lines[i].original.length > 1
        fun piece(i: Int, a: Float, b: Float) = if (upright(i)) box[i].partDown(a, b) else box[i].part(a, b)
        class Draft(var segs: List<Seg>, var text: String)
        val groups = LinkedHashMap<Int, MutableList<Int>>()
        lines.forEachIndexed { i, l -> groups.getOrPut(if (l.paragraph >= 0) l.paragraph else -1 - i) { ArrayList() } += i }
        for (ids in groups.values) {
            val whole = ids.map { lines[it].translated }.filter { it.isNotBlank() }.joinToString(" ")
            if (PhotoMenuText.letters(whole) == 0) {
                for (i in ids) {
                    val o = lines[i].original; val price = if (upright(i)) null else PhotoMenuText.prices(o).lastOrNull()
                    val unit = price?.let { PhotoMenuText.unitHead(o.substring(it.last + 1)) }
                    if (price == null) loose += box[i]
                    if (price == null || unit == null) { kept += box[i]; continue }
                    val cut = PhotoCents.span(lines[i], price.last + 1, o.length).first
                    kept += box[i].part(0f, cut)
                    out += unitRegion(i, lines[i], box[i], price.last + 1, price.last + 1 + unit.second)
                }
                val printed = ids.joinToString(" ") { lines[it].original }
                if (lines[ids[0]].paragraph >= 0 && printed.count { it.isLetter() && it.code >= 0x370 } >= 2) left += printed
                continue
            }
            val segs = ArrayList<Seg>(); val amounts = ArrayList<Double?>()
            for (i in ids) {
                val o = lines[i].original
                var pos = 0
                for (p in PhotoMenuText.prices(o) + listOf(o.length until o.length)) {
                    if (pos < p.first && PhotoMenuText.letters(o.substring(pos, p.first)) > 0) segs += Seg(i, pos, p.first, false)
                    if (p.last >= p.first) { segs += Seg(i, p.first, p.last + 1, true); amounts += PhotoMenuText.amount(o.substring(p.first, p.last + 1)) }
                    pos = p.last + 1
                    // A unit printed after its price ("/\u4EFD") is translated by itself and leaves the paragraph's words.
                    if (p.last >= p.first && !upright(i)) PhotoMenuText.unitHead(o.substring(pos))?.let { (_, end) ->
                        // "/\u7172\uFF08\u56DB\u4F4D\u7528\uFF09": the bracket after a unit goes with it.
                        val all = if (end < o.length - pos && o.length - pos <= 14 && o.substring(pos + end).trimStart().firstOrNull()?.let { it == '(' || it == '\uFF08' } == true) o.length - pos else end
                        segs += Seg(i, pos, pos + all, false, true); pos += all
                    }
                }
            }
            val units = segs.filter { it.unit }
            val bracketed = units.filter { u -> lines[u.line].original.substring(u.from, u.to).any { it == '(' || it == '\uFF08' } }
            for (u in units) if (u !in bracketed) out += unitRegion(u.line, lines[u.line], box[u.line], u.from, u.to)
            val drafts = ArrayList<Draft>()
            val parts = if (amounts.isEmpty()) listOf(whole) else PhotoMenuText.cutAtPrices(whole, amounts)
            if (parts == null) {
                for (u in bracketed) out += unitRegion(u.line, lines[u.line], box[u.line], u.from, u.to)
                // The translation tells the prices in another order: each line keeps its own share of the words.
                for (i in ids) {
                    val mine = segs.filter { it.line == i }
                    val words = if (mine.any { it.price }) PhotoMenuText.withoutPrices(lines[i].translated) else lines[i].translated
                    val own = mine.filter { !it.price && it !in units }
                    if (own.isNotEmpty()) drafts += Draft(own, words) else if (PhotoMenuText.letters(words) > 0) drafts.lastOrNull()?.let { it.text += " $words" }
                }
            } else {
                val chunks = arrayListOf(ArrayList<Seg>())
                for (s in segs) if (s.price) chunks.add(ArrayList()) else chunks.last().add(s)
                var before = ""
                for ((all, given) in chunks.zip(parts)) {
                    val chunk = all.filter { it !in units }
                    var rest = if (chunk.size < all.size) PhotoMenuText.afterUnit(given) else given
                    all.firstOrNull { it in bracketed }?.let { u ->
                        val m = Regex("\\(([^)]*)\\)").find(rest)
                        out += unitRegion(u.line, lines[u.line], box[u.line], u.from, u.to, m?.let { " " + PhotoMenuText.people(it.value) }.orEmpty())
                        if (m != null) rest = rest.removeRange(m.range)
                    }
                    // What is left of a unit's own words is another word for it, not part of a dish.
                    val words = if (chunk.isEmpty() && chunk.size < all.size && rest.trim().count { it == ' ' } < 2) "" else rest
                    if (chunk.isEmpty()) {
                        if (PhotoMenuText.letters(words) > 0) { val d = drafts.lastOrNull(); if (d != null) d.text += " $words" else before += " $words" }
                        continue
                    }
                    // The words of a dish whose price stands between its lines all come before that price: its lines are one item.
                    val told = drafts.lastOrNull()
                    if (PhotoMenuText.letters(words) == 0 && told != null && all === chunks.last()) { told.segs = told.segs + chunk; continue }
                    // Another column of the same paragraph is an item of its own and keeps its own lines' words.
                    val columns = arrayListOf(arrayListOf(chunk[0]))
                    for (s in chunk.drop(1)) {
                        val p = columns.last().last()
                        // Along the lines' own direction: a tilted paragraph is still one paragraph.
                        val a = along(box[p.line], box[p.line].turn); val b = along(box[s.line], box[p.line].turn)
                        val over = min(a[2], b[2]) - max(a[0], b[0]); val gap = max(a[1], b[1]) - min(a[3], b[3])
                        if (p.line == s.line || upright(s.line) || (over >= 0.25f * min(a[2] - a[0], b[2] - b[0]) && gap < 1.3f * min(a[3] - a[1], b[3] - b[1]))) columns.last().add(s)
                        else columns.add(arrayListOf(s))
                    }
                    if (columns.size == 1) drafts += Draft(chunk, "$before $words")
                    else for (c in columns) drafts += Draft(c, c.map { it.line }.distinct().joinToString(" ") { lines[it].translated })
                    before = ""
                }
            }
            for (s in segs) if (s.price) {
                val (a, b) = PhotoCents.span(lines[s.line], s.from, s.to)
                val unit = units.firstOrNull { it.line == s.line && it.from == s.to }
                kept += piece(s.line, a, if (unit != null) PhotoCents.span(lines[s.line], s.to, lines[s.line].original.length).first else b)
            }
            for (d in drafts) {
                // A translator's own remark ("[Unclear text ...]") and a currency by itself are no text of the menu.
                if (Regex("(?i)^\\W*\\[?(?:unclear|illegible|unreadable)").containsMatchIn(d.text) || d.text.isNotBlank() && Regex("^\\W*(?:EGP|SAR|yen|yuan|won|dong|baht|lira|rubles?|euros?|USD)?\\W*$").matches(d.text)) {
                    for (s in d.segs) kept += box[s.line]
                    continue
                }
                val original = d.segs.joinToString(" ") { lines[it.line].original.substring(it.from, it.to).trim() }
                val told = ownScript(PhotoMenuText.printedOnly(d.text, original), text.targetLanguage)
                // "520 yen" over a price written in a way no rule reads says nothing the print does not.
                val words = if (PhotoMenuText.letters(PhotoMenuText.withoutPrices(told).replace("\u3007", "").replace(Regex("(?i)(?<!\\p{L})yen(?!\\p{L})"), "")) < 2) "" else told
                if (PhotoMenuText.letters(words) == 0 || words.trim().equals(original, ignoreCase = true)) {
                    if (PhotoMenuText.letters(words) == 0) left += original
                    // A name the translator gave back as it is ("Coca-Cola") stays; a small word of the sentence ("aux") does not.
                    val small = PhotoMenuText.letters(words) == 0 || (original.length <= 4 && original.all { it.isLowerCase() })
                    for (s in d.segs) { kept += box[s.line]; if (small && PhotoMenuText.prices(lines[s.line].original).isEmpty()) loose += box[s.line] }
                    continue
                }
                val first = d.segs[0]
                if (PhotoMenuText.misread(words)) {
                    left += original
                    for (s in d.segs) kept += box[s.line]
                    continue
                }
                val up = upright(first.line)
                // One sign of a word whose others were read apart ("From", "Exist") says nothing.
                if (original.count { it.isLetter() } == 1 && original.any { it.code >= 0x2E80 } && !PhotoMenuText.names(words.trim()) && PhotoMenuText.prices(lines[first.line].original).isEmpty()) {
                    left += original; for (s in d.segs) kept += box[s.line]
                    continue
                }
                val strips = d.segs.map { s ->
                    val o = lines[s.line].original
                    val from = s.from + o.substring(s.from, s.to).indexOfFirst { it.isLetterOrDigit() || it in "(\uFF08" }.coerceAtLeast(0)
                    // The dots that lead to the price are no part of the name.
                    val end = s.from + o.substring(s.from, s.to).indexOfLast { it.isLetterOrDigit() || it in ")\uFF09%+*\u2605" } + 1
                    val dots = !up && end > from && s.to - end >= 2 && o.substring(end, s.to).count { it in LEADERS } >= 2
                    val (a, b) = PhotoCents.span(lines[s.line], from, if (dots) end else s.to)
                    // A line that is all name is its whole box.
                    Strip(s.line, if (from <= 1) 0f else a, if (!dots && s.to >= o.length) 1f else max(b, a + 0.02f), if (dots) max(PhotoCents.span(lines[s.line], from, s.to).second, b) else 0f)
                }
                val boxes = strips.map { piece(it.line, it.from, it.to) }
                val per = first.from > 0 && d.segs.size == 1 && PhotoMenuText.isPer(lines[first.line].original.substring(first.from, first.to))
                val align = if (per || up) -1 else when (lines[first.line].alignment) { PhotoTextAlignment.RIGHT -> 1; PhotoTextAlignment.CENTER -> 0; else -> -1 }
                out += Region(boxes, strips, words, original, up, align, per)
            }
        }
        return out
    }

    /** [b] as left, top, right, bottom on axes turned by [turn]. */
    private fun along(b: MenuBox, turn: Float): FloatArray {
        val rad = Math.toRadians(turn.toDouble()); val c = kotlin.math.cos(rad).toFloat(); val s = kotlin.math.sin(rad).toFloat()
        val x = b.cx * c + b.cy * s; val y = -b.cx * s + b.cy * c
        return floatArrayOf(x - b.w / 2, y - b.h / 2, x + b.w / 2, y + b.h / 2)
    }

    /** The unit after a price, its slash included; [more] is what stands behind it in brackets. */
    private fun unitRegion(index: Int, line: app.vela.core.phototext.PhotoLine, box: MenuBox, from: Int, to: Int, more: String = ""): Region {
        val printed = line.original.substring(from, to)
        val (a, b) = PhotoCents.span(line, from, to)
        return Region(listOf(box.part(a, max(b, a + 0.02f))), listOf(Strip(index, a, max(b, a + 0.02f))), PhotoMenuText.unitHead(printed)?.first.orEmpty() + more, printed, false, -1, true)
    }

    /** A translation without letters the target does not write in: a word the reader gave back untranslated is dropped, never printed as is. */
    private fun ownScript(t: String, target: String): String {
        if (target.take(2).lowercase() !in LATIN_TARGETS || t.none { it.isLetter() && it.code >= 0x370 }) return t
        val rest = t.map { if (it.isLetter() && it.code >= 0x370 && it.code !in 0x1E00..0x1EFF) ' ' else it }.joinToString("")
        return if (PhotoMenuText.letters(rest) >= 3) rest.replace(Regex("(?:\\s*&\\s*)+"), " & ").trim(' ', '&') else ""
    }

    // --- Room and size ---

    private fun hits(a: FloatArray, b: FloatArray, by: Float = 1f) = a[0] < b[2] - by && b[0] < a[2] - by && a[1] < b[3] - by && b[1] < a[3] - by

    private fun layout(regions: List<Region>) {
        val body = regions.filter { !it.per }.ifEmpty { regions }.map { it.h }.sorted().let { it[it.size / 2] }
        for (r in regions) if (!r.per && !r.upright) {
            val near = regions.filter { it !== r && !it.per && !it.upright && abs(it.middle - r.middle) < 9 * r.h && min(abs(it.box[0] - r.box[0]), abs(it.box[2] - r.box[2])) < 0.9f * r.h }.map { it.h }.sorted()
            val m = if (near.size >= 3) near[near.size / 2] else 0f
            if (m > 0f && r.h > 0.65f * m && r.h < 1.42f * m) r.type = m
        }
        // A paragraph has a size of its own; names are set by columns.
        val (long, names) = regions.filter { !it.per }.partition { it.cuts[0].words.size > 11 && it.boxes.size > 1 }
        for ((k, group) in (sizeGroups(names) + long.map { listOf(it) }).withIndex()) {
            val h = group.map { it.type }.sorted()[group.size / 2]
            val bold = h >= 1.4f * body
            val hi = h / TALL; val lo = min(hi, COLUMN_SP * sp)
            var best = Float.MAX_VALUE; var size = hi; var s = hi
            while (true) {
                var cost = group.size * (0.75f * (1 - s / hi) + if (s < LEAST_SP * sp - 0.01f && hi > LEAST_SP * sp) SMALL_COST else 0f)
                for (r in group) cost += cost(r, s, bold)
                if (cost < best - 1e-5f) { best = cost; size = s }
                if (s <= lo + 0.01f) break
                s = max(lo, s * 0.95f)
            }
            for (r in group) { r.col = size; r.column = k; choose(r, bold) }
        }
        for (r in regions) if (r.per) choose(r, false)
    }

    /** The regions that share one size: type of about one height in a column (a shared edge or middle, rows close together, or neighbors on one row). */
    private fun sizeGroups(regions: List<Region>): List<List<Region>> {
        val classes = ArrayList<MutableList<Region>>()
        for (r in regions.sortedBy { it.type }) if (classes.isNotEmpty() && r.type <= 1.32f * classes.last()[0].type && r.upright == classes.last()[0].upright) classes.last().add(r) else classes.add(arrayListOf(r))
        return classes.flatMap { g ->
            val up = IntArray(g.size) { it }
            fun find(a: Int): Int { var i = a; while (up[i] != i) i = up[i]; return i }
            for (i in g.indices) for (j in i + 1 until g.size) {
                val a = g[i]; val b = g[j]; val h = max(a.h, b.h); val dy = abs(a.middle - b.middle)
                val edge = min(min(abs(a.box[0] - b.box[0]), abs(a.box[2] - b.box[2])), abs(a.box[0] + a.box[2] - b.box[0] - b.box[2]) / 2f) < 1.3f * h
                if ((edge && dy < 3.6f * h) || (dy < 0.5f * h && max(a.box[0], b.box[0]) - min(a.box[2], b.box[2]) < 14 * h)) up[find(j)] = find(i)
            }
            g.indices.groupBy { find(it) }.values.map { ids -> ids.map { g[it] } }
        }
    }

    // --- The converted prices ---

    private inner class Tag(val text: String, val size: Float, val rect: FloatArray, val line: MenuBox, val original: String) {
        fun item(): MenuItem {
            val look = pix.look(listOf(line), line.h)
            val ground = pix.ground(rect)?.first ?: look.paper
            val plate = MenuPixels.mix(ground, MenuPixels.readable(look.ink, ground), 0.16f)
            return MenuItem(MenuKind.PRICE, listOf(text), size, false, false, 0, rect, 0f, MenuPixels.readable(look.ink, plate), plate, 0f, 0f, rect, emptyList(), original, text, 0, rect)
        }
    }

    /** Each converted price in small type under the printed one, where the next row leaves the place; the others stand in the list alone. */
    private fun tags(text: PhotoText, conversions: Map<Int, List<Pair<String, String>>>, regions: List<Region>, kept: List<FloatArray>): List<Tag> {
        class Figure(val at: FloatArray, val label: String, val box: MenuBox, val original: String)
        val figures = ArrayList<Figure>()
        for ((i, swaps) in conversions) {
            val line = text.lines.getOrNull(i)?.takeIf { !it.unsure } ?: continue
            val box = MenuBox.of(line.quad, pix.w, pix.h)
            if (abs(box.turn) > 8f || box.h > 1.5f * box.w) continue
            var from = 0
            val printed = PhotoMenuText.prices(line.original).map { p -> PhotoMenuText.plainDigits(line.original.substring(p.first, p.last + 1)).filter { it in '0'..'9' } }
            for ((orig, rep) in swaps) {
                if (PhotoMenuText.plainDigits(orig).filter { it in '0'..'9' } !in printed) continue // not what this app reads as the price: no figure at all
                val at = line.original.indexOf(orig, from)
                if (at < 0) continue
                from = at + orig.length
                val (a, b) = PhotoCents.span(line, at, from)
                figures += Figure(box.part(a, b).bounds(), rep.removePrefix("\u2248").trim(), box.part(a, b), orig)
            }
        }
        if (figures.isEmpty()) return emptyList()
        val type = figures.map { it.box.h }.sorted()[figures.size / 2]
        val size = (0.62f * type).coerceIn(LEAST_SP * sp, max(LEAST_SP * sp, 11 * sp))
        val others = regions.map { it.box } + kept
        val out = ArrayList<Tag>()
        for (f in figures) {
            val p = f.at; val w = measure.width(f.label, false, false) * size + 0.6f * size
            val r = floatArrayOf(p[2] - w, p[3] + 1, p[2], p[3] + 1 + 1.2f * size)
            if (r[0] < 2) { r[2] += 2 - r[0]; r[0] = 2f }
            val clear = r[2] <= pix.w - 2 && r[3] <= pix.h - 2 && others.none { hits(r, it, 0.5f) } && out.none { hits(r, it.rect, 0f) } && (pix.ground(r)?.second ?: 1f) < 0.12f
            if (clear) out += Tag(f.label, size, r, f.box, f.original)
        }
        return out
    }

    // --- Paper and ink ---

    private fun paint(regions: List<Region>, kept: List<MenuBox>, left: MutableList<String>): List<MenuItem> {
        val drawn = regions.filter { r -> (r.fit != null).also { if (!it) left += r.original } }
        val looks = drawn.map { it.look }
        val painted = drawn.mapIndexed { i, r -> wipe(r, looks[i]) }
        for (k in kept) if (k !in loose) pix.uncover(k) // nothing runs over a printed price beside the name
        val grounds = drawn.mapIndexed { i, r -> pix.ground(r.box)?.first ?: looks[i].paper }
        // The color of the print's own strokes, measured.
        val inks = looks.map { it.ink }
        // A glare or a shadow over one white or black name of a column does not make it gray.
        fun plain(c: Int) = max(max((c shr 16) and 0xFF, (c shr 8) and 0xFF), c and 0xFF) - min(min((c shr 16) and 0xFF, (c shr 8) and 0xFF), c and 0xFF) < 48
        val strongest = drawn.indices.filter { drawn[it].column >= 0 }.groupBy { drawn[it].column }.mapValues { (_, g) -> g.maxByOrNull { MenuPixels.contrast(inks[it], grounds[it]) }!! }
        return drawn.flatMapIndexed { i, r ->
            val f = r.fit!!; val ground = grounds[i]
            val own = strongest[r.column]?.let { inks[it] }?.takeIf { plain(it) && plain(inks[i]) && MenuPixels.contrast(it, ground) > MenuPixels.contrast(inks[i], ground) } ?: inks[i]
            // Large type is read at a lower contrast: a gold heading on red stays gold.
            val ink = MenuPixels.readable(own, ground, if (r.size >= 14 * sp || (r.bold && r.size >= 11 * sp)) 3f else 4.5f)
            f.rows().mapIndexed { k, row ->
                val (at, b) = seat(r, k)
                MenuItem(
                    if (r.per) MenuKind.PER else MenuKind.TEXT, listOf(row), r.size, r.bold, r.narrow, if (r.upright) -1 else r.align, at, if (r.upright) 90f else b.turn, ink, ground,
                    if (r.upright) (at[0] + at[2]) / 2f else b.cx, if (r.upright) (at[1] + at[3]) / 2f else b.cy, null, if (k == 0) painted[i] else emptyList(), r.original, PhotoMenuText.nice(r.text), f.level, r.box, r.column, r.type, k,
                )
            }
        }
    }

    /** Takes the print of [r] off the photo with the paper beside the letters. */
    private fun wipe(r: Region, look: MenuPixels.Look): List<IntArray> {
        fun flat(b: MenuBox) = if (look.busy) pix.fill(b, look.paper) else pix.erase(b, look.paper)
        return r.boxes.mapNotNull { flat(it) } + r.scraps.mapNotNull { flat(it) }
    }

    companion object {
        const val LINE = 1.17f
        /** A printed line's box against the type that fills it: capitals, small letters and what hangs below them. */
        private const val TALL = 1.02f
        /** A hair over the box is still the box. */
        private const val SLACK = 1.02f
        /** The least size of a column, in sp, for print that is larger than that. */
        private const val COLUMN_SP = 6f
        const val LEAST_SP = 8f
        /** What a text on free ground leaves to the next print, in dp (an sp at the usual setting). */
        private const val AIR = 4f
        /** Where a line will not go in at [LEAST_SP], as a telephone line or "Six-headed abalone" under four signs: small print, sharp when pinched in. */
        private const val FLOOR_SP = 6f
        /** What each name of a column pays for type under [LEAST_SP]: a third of the column must have no other way. */
        private const val SMALL_COST = 0.8f
        private val WAYS = listOf(Way(0..1, false, 0f), Way(0..1, true, 0.04f), Way(2..3, false, 0.12f), Way(2..3, true, 0.16f), Way(4..9, false, 0.45f), Way(4..9, true, 0.5f))
        private val LATIN_TARGETS = setOf("en", "fr", "de", "es", "it", "pt", "nl", "pl", "tr", "vi", "sv", "da", "no", "nb", "fi", "cs", "sk", "hu", "ro", "hr", "sl", "lt", "lv", "et", "id", "ms", "ca")
    }
}
