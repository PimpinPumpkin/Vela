package app.vela.core.phototext

/**
 * Small raised cents ("$26" with a little "00" beside its top) come back from every reader as plain digits: "$2600". The photo itself
 * tells them apart: the figure's last part ends well above the line the other digits stand on. Such a figure gets its point back, in
 * the printed line and in its translation; when most of a menu's prices are written that way, all of them are.
 */
object PhotoCents {
    private val WHOLE = Regex("(?<![0-9.,])([0-9]{1,3}) ?([0-9]{2})(?![0-9]|[.,][0-9])")

    private val NO_CENTS = Regex("^[^\\p{L}]*(?:\u5186|\uC6D0|\u20AB|\u0111|\u5143)|^[\u00A5\uFFE5\u20A9\u20AB]")

    private class Hit(val line: Int, val from: Int, val to: Int, val digits: String, val pointed: String, val raised: Boolean?, val unsure: Boolean = false)

    /** "3\u20AC60", the mark in the place of the point, read as "3.60\u20AC". */
    private val MARK_AS_POINT = Regex("(?<![0-9.,])([0-9]{1,3}) ?([\u20AC\u00A3]) ?([0-9]{2})(?![0-9.,])")

    private fun pointed(line: PhotoLine): PhotoLine {
        val m = MARK_AS_POINT.find(line.original) ?: return line
        val told = m.groupValues.let { it[1] + "." + it[3] + it[2] }
        return line.copy(original = line.original.replaceRange(m.range, told))
    }

    fun fix(given: PhotoText, pixels: IntArray?, w: Int, h: Int): PhotoText {
        // Right-to-left print writes no raised cents, and [span] counts its letters from the other end.
        if (given.lines.any { OfflineScriptText.rightToLeft(it.original) }) return given
        val text = given.copy(lines = given.lines.map { pointed(it) })
        if (pixels == null || pixels.size < w * h) return text
        val hits = ArrayList<Hit>()
        val centless = text.sourceLanguage.take(2).lowercase() in setOf("ja", "ko", "vi", "th", "id")
        text.lines.forEachIndexed { i, line ->
            if (line.original.none { it.isDigit() } || kotlin.math.abs(line.quad.angleDegrees) > 8f) return@forEachIndexed
            val plain = PhotoMenuText.plainDigits(line.original)
            for (r in PhotoMenuText.prices(line.original)) {
                val end = if (Regex("^ [0-9]{2}(?![0-9])").containsMatchIn(plain.substring(r.last + 1))) r.last + 4 else r.last + 1
                val m = WHOLE.find(plain.substring(r.first, end)) ?: continue
                val digits = m.value.filter { it.isDigit() }
                // Money without cents, and scripts whose zero is a small dot, have no raised cents.
                if (digits.length < 3 || line.original.substring(r.first, end).any { it.isDigit() && it !in '0'..'9' } || NO_CENTS.containsMatchIn(line.original.substring(r.first)) || centless) continue
                val from = r.first + m.range.first; val to = r.first + m.range.last + 1
                val (a, b) = span(line, from, to)
                val shape = raised(pixels, w, h, line.quad, a, b)
                // "$35" with a small "00" sometimes comes back as "$350": as many full-size digits as there are count, the zero lost is put back.
                val lost = shape != null && shape > 0 && shape == digits.length - 1 && digits.endsWith("0")
                val head = if (lost) shape!! else digits.length - 2
                hits += Hit(i, from, to, digits, digits.take(head) + "." + digits.drop(head).padEnd(2, '0'), shape?.let { it > 0 }, shape != null && shape > digits.length - 2 && !lost)
            }
        }
        val yes = hits.count { it.raised == true }
        if (yes == 0) return counted(text, pixels, w, h)
        // A figure too coarse to judge follows the menu's habit; one that is clearly flat ("$138") never does.
        val habit = yes >= 3 && yes * 10 >= hits.size * 6
        val lines = text.lines.toMutableList()
        val usual = hits.filter { it.raised == true }.mapNotNull { it.pointed.toDoubleOrNull() }.sorted().let { it[it.size / 2] }
        for (hit in hits.asReversed()) {
            // A coarse one, a flat one far beyond the menu's prices, and one with a digit too many or too few are not told as figures.
            // A flat figure of four beside raised cents ("3500" beside "39" and a small "95") may have lost its small zeros to the photo.
            val doubtful = hit.unsure || (hit.raised != true && hit.digits.length >= 4) || (hit.raised == true && !habit) || (hit.raised == null && habit) || (hit.raised == false && habit && (hit.digits.toDoubleOrNull() ?: 0.0) > 20 * usual)
            if (doubtful) lines[hit.line] = lines[hit.line].copy(unsure = true)
            if (hit.raised == false || !habit) continue
            val l = lines[hit.line]
            lines[hit.line] = l.copy(original = l.original.substring(0, hit.from) + hit.pointed + l.original.substring(hit.to))
            val told = Regex("(?<![0-9])" + hit.digits.toCharArray().joinToString("[ ,]?") + "(?![0-9])")
            val at = lines.indices.firstOrNull { (it == hit.line || (l.paragraph >= 0 && lines[it].paragraph == l.paragraph)) && told.containsMatchIn(lines[it].translated) } ?: continue
            lines[at] = lines[at].let { it.copy(translated = told.replaceFirst(it.translated, hit.pointed)) }
        }
        return counted(text.copy(lines = lines), pixels, w, h)
    }

    /** Marks a price whose print shows more full-size digits than the reader gave: one was lost. */
    private fun counted(text: PhotoText, px: IntArray, w: Int, h: Int): PhotoText { val hand = handWritten(text, px, w, h); return text.copy(lines = text.lines.map { l ->
        if (hand && PhotoMenuText.prices(l.original).isNotEmpty()) return@map l.copy(unsure = true)
        if (l.unsure || kotlin.math.abs(l.quad.angleDegrees) > 8f) return@map l
        val plain = PhotoMenuText.plainDigits(l.original)
        if (PhotoMenuText.prices(l.original).any { r ->
                val from = (r.first..r.last).first { plain[it] in '0'..'9' || it == r.last }; val to = (r.first..r.last).last { plain[it] in '0'..'9' || it == r.first } + 1
                val digits = plain.substring(from, to.coerceAtLeast(from + 1)).count { it in '0'..'9' }
                val (a, b) = span(l, from, to.coerceAtLeast(from + 1))
                digits > 0 && (tall(px, w, h, l.quad, a, b) ?: 0) > digits
            }) l.copy(unsure = true) else l
    }) }

    /** How uneven the figures of the prices stand: print sets them all of one height on one line, a hand does not. For the tests. */
    internal fun unevenness(text: PhotoText, px: IntArray, w: Int, h: Int): Float? {
        val all = text.lines.filter { kotlin.math.abs(it.quad.angleDegrees) < 8f }.flatMap { l ->
            val plain = PhotoMenuText.plainDigits(l.original)
            PhotoMenuText.prices(l.original).mapNotNull { r ->
                val first = (r.first..r.last).firstOrNull { plain[it] in '0'..'9' } ?: return@mapNotNull null; val last = (r.first..r.last).last { plain[it] in '0'..'9' }
                if (last - first < 1) return@mapNotNull null
                val (a, b) = span(l, first, last + 1)
                val cols = columns(px, w, h, l.quad, a, b) ?: return@mapNotNull null
                val glyphs = ArrayList<IntArray>(); var from = 0
                for (k in 1..cols.size) if (k == cols.size || cols[k][0] - cols[k - 1][0] > 1) { val g = cols.subList(from, k); from = k; glyphs += intArrayOf(g.minOf { it[1] }, g.maxOf { it[2] }, g.first()[0], g.last()[0]) }
                val high = glyphs.maxOf { it[1] - it[0] }
                val full = glyphs.filter { (it[1] - it[0]) >= 0.55f * high }
                if (high < 9 || full.size < 2) return@mapNotNull null
                // Along a slanted line the feet rise evenly: only what is left beside that slope counts.
                val m = full.size; val mx = full.map { (it[2] + it[3]) / 2.0 }.average(); val my = full.map { it[1].toDouble() }.average()
                val slope = if (m < 3) 0.0 else full.sumOf { ((it[2] + it[3]) / 2.0 - mx) * (it[1] - my) } / full.sumOf { val d = (it[2] + it[3]) / 2.0 - mx; d * d }.coerceAtLeast(1.0)
                val feet = full.map { it[1] - my - slope * ((it[2] + it[3]) / 2.0 - mx) }
                val heights = full.map { (it[1] - it[0]).toDouble() }
                // One pixel either way is the photo, not the hand.
                (((heights.max() - heights.min() - 1).coerceAtLeast(0.0) + (feet.max() - feet.min() - 1).coerceAtLeast(0.0)) / high).toFloat()
            }
        }.sorted()
        return if (all.size < 3) null else all[all.size / 2]
    }

    private fun handWritten(text: PhotoText, px: IntArray, w: Int, h: Int) = (unevenness(text, px, w, h) ?: 0f) > HAND
    // Measured on 55 menus: print 0 to 0.10, chalk and pen 0.11 to 0.42.
    private const val HAND = 0.105f

    private fun tall(px: IntArray, w: Int, h: Int, q: PhotoQuad, a: Float, b: Float): Int? {
        val cols = columns(px, w, h, q, a, b) ?: return null
        val height = cols.maxOf { it[2] } - cols.minOf { it[1] }
        var n = 0; var from = 0
        for (k in 1..cols.size) if (k == cols.size || cols[k][0] - cols[k - 1][0] > 1) {
            val g = cols.subList(from, k); from = k
            if ((g.first()[0] == cols.first()[0] && a > 0.001f) || (g.last()[0] == cols.last()[0] && b < 0.999f)) continue // cut by the edge: maybe a neighbor's
            if (g.maxOf { it[2] } - g.minOf { it[1] } >= 0.55f * height && g.size >= 0.08f * height) n++
        }
        return n
    }

    /** Where the letters [from, to) sit along their line, 0..1, by the letters' usual widths. */
    fun span(line: PhotoLine, from: Int, to: Int): Pair<Float, Float> {
        fun width(c: Char) = if (c.code >= 0x1100) 1f else if (c.isWhitespace()) 0.3f else 0.55f
        fun length(s: String) = s.sumOf { width(it).toDouble() }.toFloat()
        val total = length(line.original).coerceAtLeast(0.01f)
        return length(line.original.take(from)) / total to length(line.original.take(to)) / total
    }

    /** How many full-size digits stand before small raised ones in the figure between [a] and [b] of the line; 0 when none is raised, null when the photo is too coarse to say. */
    internal fun raised(px: IntArray, w: Int, h: Int, q: PhotoQuad, a: Float, b: Float): Int? {
        val cols = columns(px, w, h, q, a, b) ?: return null
        if (cols.size < 6) return null
        val top = cols.map { it[1] }.sorted()[cols.size / 10]
        val base = cols.map { it[2] }.sorted()[(cols.size * 0.8f).toInt().coerceAtMost(cols.size - 1)]
        val tall = base - top
        if (tall < 6) return null
        val last = cols.indexOfLast { it[2] >= top + 0.8f * tall }
        val tail = cols.drop(last + 1)
        if (tail.size < 4 || last < 0) return 0
        val share = (tail.last()[0] - cols[last][0]).toFloat() / (cols.last()[0] - cols.first()[0] + 1)
        val foot = tail.maxOf { it[2] }
        if (share !in 0.14f..0.55f || foot > top + 0.8f * tall || foot - tail.minOf { it[1] } < 0.22f * tall) return 0
        // A sliver of the currency mark at the cut edge is no digit.
        var glyphs = if (a > 0.001f) 0 else 1
        for (k in 1..last) if (cols[k][0] - cols[k - 1][0] > 1) glyphs++
        if (glyphs < 1) glyphs = 1
        return glyphs
    }

    /** The ink of a line's stretch, column by column: x, its top, its bottom. Null when the photo is too coarse. */
    internal fun columns(px: IntArray, w: Int, h: Int, q: PhotoQuad, a: Float, b: Float): List<IntArray>? {
        val x0 = ((q.left + q.width * a) * w).toInt().coerceIn(0, w - 1); val x1 = ((q.left + q.width * b) * w).toInt().coerceIn(x0, w - 1)
        val y0 = (q.top * h).toInt().coerceIn(0, h - 1); val y1 = (q.bottom * h).toInt().coerceIn(y0, h - 1)
        val n = x1 - x0 + 1; val rows = y1 - y0 + 1
        if (rows < 8 || n < 12) return null
        fun luma(x: Int, y: Int): Int { val c = px[y * w + x]; return (299 * ((c shr 16) and 0xFF) + 587 * ((c shr 8) and 0xFF) + 114 * (c and 0xFF)) / 1000 }
        val edge = IntArray(2 * n) { if (it < n) luma(x0 + it, y0) else luma(x0 + it - n, y1) }.also { it.sort() }
        val all = IntArray(n * rows) { luma(x0 + it % n, y0 + it / n) }.also { it.sort() }
        val paper = edge[edge.size / 2]
        val high = all[(all.size * 0.97f).toInt()]; val low = all[(all.size * 0.03f).toInt()]
        val ink = if (high - paper > paper - low) high else low
        val step = kotlin.math.abs(ink - paper)
        if (step < 30) return null
        val cols = ArrayList<IntArray>() // x, top, bottom of the ink
        for (x in x0..x1) {
            var top = -1; var bottom = -1; var count = 0
            for (y in y0..y1) if (kotlin.math.abs(luma(x, y) - paper) > step * 0.45f) { if (top < 0) top = y; bottom = y; count++ }
            if (count >= maxOf(1, rows / 14)) cols += intArrayOf(x, top, bottom)
        }
        return cols.ifEmpty { null }
    }
}
