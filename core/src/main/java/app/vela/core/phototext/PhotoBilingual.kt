package app.vela.core.phototext

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Decides which OCR lines of a photo are left alone and which are translated. A line already in the target language is never
 * touched, a foreign line with target-language text directly above, below or beside it (a bilingual menu) is not translated,
 * a result that is only a romanization of the source is dropped, and lines of one paragraph that sit in different columns of
 * a row are separate items. Pure geometry and script rules; the caller supplies the lines in 0..1 image coordinates.
 */
object PhotoBilingual {
    const val NEIGHBOR_GAP_LINES = 1.2f
    const val OVERLAP_MIN = 0.25f
    const val ROW_TOLERANCE = 0.6f

    enum class Script { LATIN, HAN, KANA, HANGUL, CYRILLIC, ARABIC, OTHER, NONE }

    /** The script most of the letters of [s] belong to; kana wins over han when both are present (Japanese). */
    fun scriptOf(s: String): Script {
        val n = IntArray(Script.values().size)
        for (ch in s) {
            if (!ch.isLetter()) continue
            val c = ch.code
            val sc = when {
                c < 0x250 || c in 0x1E00..0x1EFF -> Script.LATIN
                c in 0x3040..0x30FF || c in 0x31F0..0x31FF || c in 0xFF66..0xFF9F -> Script.KANA
                c in 0x3400..0x4DBF || c in 0x4E00..0x9FFF || c in 0xF900..0xFAFF -> Script.HAN
                c in 0xAC00..0xD7AF || c in 0x1100..0x11FF -> Script.HANGUL
                c in 0x400..0x52F -> Script.CYRILLIC
                c in 0x600..0x6FF || c in 0x750..0x77F -> Script.ARABIC
                else -> Script.OTHER
            }
            n[sc.ordinal]++
        }
        if (n[Script.KANA.ordinal] > 0 && n[Script.KANA.ordinal] + n[Script.HAN.ordinal] >= n.sum() / 2f) return Script.KANA
        val best = n.indices.maxByOrNull { n[it] } ?: return Script.NONE
        return if (n[best] == 0) Script.NONE else Script.values()[best]
    }

    private fun langScript(lang: String): Script? = when (lang.trim().lowercase().substringBefore('-').substringBefore('_')) {
        "" -> null
        "zh" -> Script.HAN
        "ja" -> Script.KANA
        "ko" -> Script.HANGUL
        "ru", "uk", "bg", "sr", "mk", "be" -> Script.CYRILLIC
        "ar", "fa", "ur" -> Script.ARABIC
        "th", "hi", "mr", "he", "el", "ka", "hy", "bn", "ta", "te" -> Script.OTHER
        else -> Script.LATIN
    }

    /**
     * True when [text] is written in the target's own script while the page's dominant source language is written in another
     * one (English beside Chinese): such text needs no translation and is never a skipped paragraph. A Latin text on a page whose
     * source language is also Latin (French to English) is not decided here.
     */
    fun isTargetText(text: String, target: String, dominantSource: String): Boolean {
        val t = langScript(target) ?: Script.LATIN
        val d = langScript(dominantSource) ?: return false
        val s = scriptOf(text)
        return t == Script.LATIN && d != Script.LATIN && (s == Script.LATIN || s == Script.NONE)
    }

    private fun latinWord(s: String) = Regex("\\p{IsLatin}{3,}").containsMatchIn(s)

    /** True when the line's own text is in the target language (by its known language, else by script). */
    fun isTargetLine(whole: PhotoLine, target: String): Boolean {
        // A web address in a foreign line has more Latin letters than the line has words: it does not count. A bare address needs no translation.
        val line = if (WEB.containsMatchIn(whole.original)) whole.copy(original = WEB.replace(whole.original, " ")) else whole
        if (line !== whole && line.original.none { it.isLetter() }) return true
        if (romanizedMix(line)) return false
        val t = langScript(target) ?: Script.LATIN
        val own = scriptOf(line.original)
        val l = line.sourceLanguage
        if (l.isNotEmpty() && PhotoLanguages.match(l, target)) return own == Script.LATIN || own == Script.NONE || own == t
        val ls = langScript(l)
        // A line labeled with a language written in another script can still hold Latin words: those are the target text.
        if (ls != null && ls != Script.LATIN && t == Script.LATIN) return own == Script.LATIN && latinWord(line.original)
        if (ls == Script.LATIN && t == Script.LATIN) return false
        return own == t && own != Script.NONE && (t != Script.LATIN || latinWord(line.original))
    }

    /** A line printed in a foreign script whose Latin part only reads that script aloud (hanzi and pinyin on one line). */
    private fun romanizedMix(line: PhotoLine): Boolean {
        val foreignPart = line.original.filter { it.isLetter() && it.code >= 0x250 && it.code !in 0x1E00..0x1EFF }
        if (foreignPart.isEmpty()) return false
        val latin = Regex("\\p{IsLatin}+").findAll(line.original).joinToString(" ") { it.value }
        return latin.isNotEmpty() && looksRomanized(foreignPart, latin)
    }

    /** A line that holds both foreign letters and a target-language word (a heading printed in two languages). */
    private fun selfBilingual(whole: PhotoLine, target: String): Boolean {
        val t = langScript(target) ?: Script.LATIN
        if (t != Script.LATIN) return false
        // A web address or a sign's short Latin word ("BBQ") inside a foreign sentence is no translation of the sentence.
        val line = whole.copy(original = WEB.replace(whole.original, " "))
        val han = line.original.count { it.code >= 0x2E80 && it.isLetter() }
        if (line.original.count { it.isLetter() && it.code < 0x250 } < 1.5f * han) return false
        val foreign = line.original.any { it.isLetter() && it.code >= 0x250 && it.code !in 0x1E00..0x1EFF }
        if (!foreign || !latinWord(line.original)) return false
        // A Latin part that only reads the foreign part aloud (pinyin, romaja) is not the target language: the line still needs its translation.
        val latin = Regex("\\p{IsLatin}+").findAll(line.original).joinToString(" ") { it.value }
        val foreignPart = line.original.filterNot { it.code < 0x250 }
        return !looksRomanized(foreignPart, latin) && !hangulReadAloud(foreignPart, latin)
    }

    private class Box(val l: Float, val t: Float, val r: Float, val b: Float) {
        val h get() = b - t
        val cy get() = (t + b) / 2f
    }

    private fun box(line: PhotoLine) = Box(line.quad.left, line.quad.top, line.quad.right, line.quad.bottom)

    private fun hOverlap(a: Box, b: Box): Float {
        val ov = min(a.r, b.r) - max(a.l, b.l)
        val narrow = min(a.r - a.l, b.r - b.l)
        return if (narrow <= 0f) 0f else ov / narrow
    }

    private fun sameRow(a: Box, b: Box) = abs(a.cy - b.cy) <= ROW_TOLERANCE * max(a.h, b.h)

    /** Stacked in one column: horizontally overlapping and no more than [NEIGHBOR_GAP_LINES] line heights apart. */
    private fun stacked(a: Box, b: Box): Boolean {
        if (hOverlap(a, b) < OVERLAP_MIN) return false
        val gap = max(0f, max(a.t, b.t) - min(a.b, b.b))
        // Measured on the mean height: a smaller English line under a larger name sits a little over 1.2 of its own height away.
        return gap <= NEIGHBOR_GAP_LINES * ((a.h + b.h) / 2f).coerceAtLeast(1e-6f)
    }

    /**
     * Target-language text directly above, below or beside [src]; a same-row neighbor on the LEFT counts at any distance, unless it
     * already has a foreign line of its own stacked with it (another column of a table, not this line's translation).
     * Returns which test fired (a log aid) or null.
     */
    private fun targetNeighborTest(i: Int, lines: List<PhotoLine>, boxes: List<Box>, targets: List<Int>, foreign: List<Int>, aspect: Float, trace: ((String) -> Unit)?): String? {
        val src = boxes[i]
        for (t in targets) {
            val o = boxes[t]
            // A section heading (FOOD, ALCOHOL, SOFT DRINK) above a dish name is not that name's translation: the names under it stay in play.
            if (sectionHeading(lines[t].original) && o.b <= src.cy) { trace?.invoke("  neighbor[$t] '${lines[t].original}' is a section heading above, not a translation"); continue }
            // Text that only reads this line aloud (pinyin under hanzi, romaja, romaji) is not its translation.
            val reads = when {
                looksRomanized(lines[i].original, lines[t].original) -> "pinyin-or-clue"
                romajiOf(lines[i], lines[t]) -> "romaji"
                hangulReadAloud(lines[i].original, lines[t].original) -> "hangul-phonetic"
                else -> null
            }
            if (reads != null) { trace?.invoke("  neighbor[$t] '${lines[t].original}' is a romanization ($reads), not a translation"); continue }
            val test = when {
                stacked(src, o) -> "stacked"
                !sameRow(src, o) -> null
                o.r <= src.l + 1e-4f -> if (foreign.none { f -> f != i && stacked(o, boxes[f]) && !sameRow(src, boxes[f]) }) "left-row" else null
                o.l >= src.r - 1e-4f -> if ((o.l - src.r) / aspect <= NEIGHBOR_GAP_LINES * src.h) "right-row" else null
                else -> "overlap-row"
            }
            if (test != null) return "$test neighbor[$t] '${lines[t].original}'"
        }
        return null
    }

    /** Capitals only, at most three words: the label of a menu section rather than an English name printed under a foreign one. */
    internal fun sectionHeading(s: String): Boolean {
        val t = s.trim()
        val letters = t.count { it.isLetter() }
        return letters >= 3 && t.none { it.isLowerCase() } && t.split(Regex("\\s+")).size <= 3 && t.all { it.code < 0x250 }
    }

    private val ROMAJI_TOKEN = Regex("^(?:(?:sh|ch|ts|ky|gy|ny|hy|my|ry|by|py|j|[kgsztdnhbpmyrwf])?[aiueo]|n)+$")

    /**
     * Japanese read aloud in Latin letters: open syllables only, and the translation of the line is more than that Latin name
     * (a loanword such as the one for a soybean dish IS the translation, so the Latin line stays an English name).
     */
    private fun romajiOf(foreign: PhotoLine, latin: PhotoLine): Boolean {
        if (scriptOf(foreign.original) != Script.KANA || foreign.translated.isBlank()) return false
        val tokens = latin.original.lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty() || tokens.any { !ROMAJI_TOKEN.matches(it) } || tokens.sumOf { it.length } < 5) return false
        val words = foreign.translated.lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
        // The Latin line is the English name only when the translation is nothing but that name (a loanword: "Edamame" for
        // "Edamame"). A translation that adds words ("Yakitori Moriawase (Assorted", "Assorted yakitori") means the
        // romaji is a reading of the line, not its translation.
        return words.isNotEmpty() && !words.all { it in tokens }
    }

    private val CHO = arrayOf("g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t", "p", "h")
    private val JUNG = arrayOf("a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo", "u", "wo", "we", "wi", "yu", "eu", "ui", "i")
    private val JONG = arrayOf("", "g", "kk", "gs", "n", "nj", "nh", "d", "l", "lg", "lm", "lb", "ls", "lt", "lp", "lh", "m", "b", "bs", "s", "ss", "ng", "j", "ch", "k", "t", "p", "h")

    /** Revised Romanization of the Hangul syllables in [s] (no sound changes between syllables; the fold below absorbs them). */
    internal fun romanizeHangul(s: String): String = buildString {
        for (c in s) {
            val x = c.code - 0xAC00
            if (x !in 0..11171) continue
            append(CHO[x / 588]).append(JUNG[x % 588 / 28]).append(JONG[x % 28])
        }
    }

    /** Letters that menus spell either way (g/k, d/t, b/p, l/r, ch/j, doubled letters) collapse to one sound class. */
    private fun soundKey(s: String): String {
        val t = s.lowercase().filter { it.isLetter() }.replace("ch", "j").replace("sh", "s").replace("ph", "p")
            .map { when (it) { 'g', 'c', 'q' -> 'k'; 'd' -> 't'; 'b', 'v', 'f' -> 'p'; 'l' -> 'r'; 'z' -> 'j'; 'w' -> 'u'; 'y' -> 'i'; else -> it } }
        return buildString { for (ch in t) if (isEmpty() || last() != ch) append(ch) }
    }

    private fun editDistance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1); cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    /**
     * True when [latin] is the Hangul in [foreign] spelled in Latin letters: the romanization computed from the syllables and the
     * Latin text agree in at least 70 percent of their sound-class letters. A real English name shares almost nothing with it.
     */
    internal fun hangulReadAloud(foreign: String, latin: String): Boolean {
        val a = soundKey(romanizeHangul(foreign)); val b = soundKey(latin)
        if (a.length < 3 || b.length < 3) return false
        return 1f - editDistance(a, b).toFloat() / max(a.length, b.length) >= 0.7f
    }

    private val SYLLABLE = "(?:(?:zh|ch|sh|jj|kk|tt|pp|[bpmfdtnlgkhjqxrzcsyw])?(?:[aeiouv]{1,3})(?:ng|n|m|k|l|p|t)?)"
    private val PINYIN_TOKEN = Regex("^$SYLLABLE+$")
    private val ENGLISH_NOUNS = setOf("tea", "wine", "beer", "rice", "soup", "sake", "water", "juice", "milk", "coffee", "cola", "pork", "beef", "chicken", "fish", "noodles", "dumplings", "salad", "cake")
    private val PINYIN_MARK = Regex("[āáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜ]")
    private val PINYIN_ONLY = Regex("zh|ch|sh|^x|^q|[aeiou]ng|iu|ian|uan|iao")
    private val ROMAJA_ONLY = Regex("eo|eu|kk|tt|pp|jj|ui|oe|[aeiou]ng$|tsu|shi|chi|ryo|kyo|ryu")

    /** True when [translated] is the source read aloud in Latin letters (pinyin) rather than a translation. */
    fun looksRomanized(original: String, translated: String): Boolean {
        val sc = scriptOf(original)
        if (sc != Script.HAN && sc != Script.KANA && sc != Script.HANGUL) return false
        // Hangul romanizes deterministically: compare the sounds, not syllable shapes ("kimchi soup" is English, "tteokbokki" is not)
        if (sc == Script.HANGUL) return hangulReadAloud(original, translated)
        if (PINYIN_MARK.containsMatchIn(translated.lowercase())) return true
        val tokens = translated.lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
        // "Shaoxing wine", "Oolong tea": an ordinary English noun beside the name makes it a translation, not a reading.
        if (tokens.size >= 2 && tokens.any { it in ENGLISH_NOUNS }) return false
        if (tokens.isEmpty() || tokens.any { it.length < 2 || !PINYIN_TOKEN.matches(it) }) return false
        val clue = if (sc == Script.HAN) PINYIN_ONLY else ROMAJA_ONLY
        return (tokens.size >= 2 || tokens[0].length >= 5) && tokens.any { clue.containsMatchIn(it) }
    }

    class Outcome(
        val text: PhotoText, val sourceLines: Int, val skippedBilingual: Int, val romanized: Int, val translated: Int,
        /** Source lines that stay in play but came back without a translation. */
        val unread: Int = 0,
        /** Distinct source languages among the lines that stay in play. */
        val languages: Int = 0,
    ) {
    }

    private val WEB = Regex("(?i)\\S*(?:www\\.|https?:|@|\\.(?:com|net|org|ca|jp|kr|cn|tw|hk|fr|de|it|es|info|shop)\\b)\\S*")
    private val PLAIN = setOf("the", "and", "with", "for", "from", "our", "new", "set", "menu", "special", "restaurant")

    /** The share of words two English texts have in common, five letters deep, plain words aside ("Pearl milk tea" and "Bubble Milk Tea": two of three). */
    private fun sharedWords(a: String, b: String): Float {
        fun stems(s: String) = s.lowercase().split(Regex("[^\\p{L}]+")).filter { it.length >= 3 && it !in PLAIN }.map { it.take(5) }.toSet()
        val x = stems(a); val y = stems(b)
        return if (x.isEmpty() || y.isEmpty()) 0f else y.count { it in x }.toFloat() / min(x.size, y.size)
    }

    /**
     * Returns [text] with every line that must stay as photographed cleared (blank translation, paragraph -1) and the paragraphs
     * of the rest split by column. [aspect] is the photo's width over height. English beside a line leaves the line alone when it says
     * the same thing, or when the photo prints most of its lines that way; one English slogan under a headline does not.
     */
    fun apply(text: PhotoText, target: String, aspect: Float = 1f, split: Boolean = true, trace: ((String) -> Unit)? = null): Outcome {
        val lines = text.lines
        val boxes = lines.map { box(it) }
        val isTarget = lines.map { isTargetLine(it, target) }
        val targetIdx = lines.indices.filter { isTarget[it] && latinOrTargetWord(lines[it], target) && !WEB.containsMatchIn(lines[it].original) }
        val foreignIdx = lines.indices.filter { !isTarget[it] && lines[it].original.any { c -> c.isLetter() } }
        var source = 0; var skipped = 0; var roman = 0; var done = 0; var unread = 0
        val langs = HashSet<String>()
        val cleared = BooleanArray(lines.size)
        val named = foreignIdx.filter { lines[it].original.count { c -> c.isLetter() } >= 2 }
        val partner = foreignIdx.associateWith { targetNeighborTest(it, lines, boxes, targetIdx, foreignIdx, aspect, trace) }
        val pairs = named.count { partner[it] != null }
        val throughout = pairs >= 3 && pairs * 2 >= named.size
        fun says(i: Int): Boolean = lines[i].translated.isBlank() || targetIdx.any { t ->
            // One common word is enough between lines of one size; a small slogan under a big headline must say half of it.
            val alike = min(boxes[i].h, boxes[t].h) >= 0.6f * max(boxes[i].h, boxes[t].h)
            val common = if (stacked(boxes[i], boxes[t]) || sameRow(boxes[i], boxes[t])) sharedWords(lines[i].translated, lines[t].original) else 0f
            common >= 0.5f || (alike && common > 0f)
        }
        for (i in lines.indices) {
            val ln = lines[i]
            if (isTarget[i]) continue
            if (ln.original.none { it.isLetter() }) continue
            source++
            val why = if (selfBilingual(ln, target)) "self-bilingual" else partner[i]?.takeIf { throughout || says(i) }
            if (why != null) { trace?.invoke("skip[$i] '${ln.original}' lang=${ln.sourceLanguage} tr='${ln.translated}': $why"); cleared[i] = true; skipped++; continue }
            trace?.invoke("keep[$i] '${ln.original}' lang=${ln.sourceLanguage} tr='${ln.translated}'")
            if (ln.sourceLanguage.isNotEmpty()) langs += ln.sourceLanguage.substringBefore('-').lowercase()
            if (ln.translated.isBlank()) { if (ln.original.count { it.isLetter() } >= 3) unread++; continue }
            // A Hangul name translated as its romanization (tteokbokki, bulgogi) is the English name of the dish: it is drawn.
            if (scriptOf(ln.original) != Script.HANGUL && looksRomanized(ln.original, ln.translated)) { cleared[i] = true; roman++; continue }
            done++
        }
        // A foreign line and the English line under it can be translated as ONE paragraph, which splits the translation across both
        // ("Potato and" / "cauliflower sabzi"): once the foreign line is left as photographed, the English line's share of that
        // translation must not be drawn over the English it already is.
        val skippedParas = lines.indices.filter { cleared[it] && lines[it].paragraph >= 0 && !isTarget[it] }.map { lines[it].paragraph }.toSet()
        for (j in lines.indices) if (isTarget[j] && lines[j].paragraph in skippedParas && lines[j].translated.isNotBlank()) {
            cleared[j] = true; trace?.invoke("clear[$j] '${lines[j].original}': its translation belongs to a skipped paragraph")
        }
        val kept = lines.mapIndexed { i, l -> if (cleared[i]) l.copy(translated = "", paragraph = -1) else l }
        return Outcome(text.copy(lines = if (split) splitParagraphsByColumn(kept) else kept), source, skipped, roman, done, unread, langs.size)
    }

    /** An amount: one number with at most one short unit or currency word before or after it ("8500 won", "50 yen", "USD 12.5"). */
    private val PRICE = Regex("^\\W*(?:\\p{L}{1,4}\\.?\\s*)?\\p{Sc}?\\s*\\d[\\d.,\\s]*\\p{Sc}?\\s*(?:\\p{L}{1,4}\\.?)?\\W*$")

    private fun latinOrTargetWord(l: PhotoLine, target: String): Boolean =
        if ((langScript(target) ?: Script.LATIN) == Script.LATIN) latinWord(l.original) && !PRICE.matches(l.original.trim()) &&
            l.original.count { it.isLetter() } > l.original.count { it.isDigit() } else true // "8500 won" is a price, not a name

    /** Lines of one paragraph that are not connected through stacked neighbors (another column of the row) get their own paragraph id. */
    internal fun splitParagraphsByColumn(lines: List<PhotoLine>): List<PhotoLine> {
        val bx = lines.map { box(it) }
        val out = lines.toMutableList()
        var next = (lines.maxOfOrNull { it.paragraph } ?: -1) + 1
        for (p in lines.map { it.paragraph }.filter { it >= 0 }.distinct()) {
            val members = lines.indices.filter { lines[it].paragraph == p }
            if (members.size < 2) continue
            val root = members.associateWith { it }.toMutableMap()
            fun find(x: Int): Int { var r = x; while (root.getValue(r) != r) r = root.getValue(r); return r }
            for (a in members) for (b in members) if (a < b && stacked(bx[a], bx[b])) root[find(a)] = find(b)
            val groups = members.groupBy { find(it) }.values
            if (groups.size < 2) continue
            val ordered = groups.sortedBy { g -> g.minOf { it } }
            for ((gi, g) in ordered.withIndex()) if (gi > 0) { val id = next++; for (i in g) out[i] = out[i].copy(paragraph = id) }
        }
        return out
    }
}
