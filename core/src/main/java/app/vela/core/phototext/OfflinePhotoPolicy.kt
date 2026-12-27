package app.vela.core.phototext

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The scripts a photo's text is told apart by. The base reader (PP-OCRv6 small multilingual) writes Japanese, Chinese
 * and Latin; the others come from a language pack's own reader ([OfflineScriptText]).
 */
enum class OfflineScript(val id: String) {
    JAPANESE("japanese"), CHINESE("chinese"), LATIN("latin"), CYRILLIC("cyrillic"), ARABIC("arabic"), DEVANAGARI("devanagari"),
    TAMIL("tamil"), TELUGU("telugu"), THAI("thai"), GREEK("greek"), KOREAN("korean"), OTHER("other"),
}

/** How large a photo is read, which translator pack fits, and how lines become paragraphs. Pure. */
object OfflinePhotoPolicy {
    /** Long side of the image the reader sees. About 4 s on an older phone, and a third more for the larger one. */
    const val LONG_SIDE = 1280
    const val LONG_SIDE_STRONG = 1600
    const val LONG_SIDE_LOW_RAM = 960
    const val THREADS = 6
    const val THREADS_LOW_RAM = 4
    /** Loaded reader sessions and the translator are freed after this long unused. */
    const val IDLE_RELEASE_MS = 60_000L

    /** Reader long side and threads for this phone. */
    fun longSide(lowRam: Boolean, strong: Boolean): Int = when {
        lowRam -> LONG_SIDE_LOW_RAM
        strong -> LONG_SIDE_STRONG
        else -> LONG_SIDE
    }

    fun threads(lowRam: Boolean, cores: Int): Int = min(if (lowRam) THREADS_LOW_RAM else THREADS, max(1, cores))

    /** The script of one string: any kana makes it Japanese, Han without kana Chinese, Latin letters Latin. */
    fun scriptOf(text: String): OfflineScript {
        var han = 0; var latin = 0; var other = 0
        val scripts = HashMap<OfflineScript, Int>()
        for (ch in text) {
            val script = OfflineScriptText.scriptOfLetter(ch)
            if (script != null && ch.isLetter()) { scripts[script] = (scripts[script] ?: 0) + 1; continue }
            when (Character.UnicodeBlock.of(ch)) {
                Character.UnicodeBlock.HIRAGANA, Character.UnicodeBlock.KATAKANA,
                Character.UnicodeBlock.KATAKANA_PHONETIC_EXTENSIONS, Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS ->
                    if (isKana(ch)) return OfflineScript.JAPANESE else if (ch.isLetter()) latin++
                Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS, Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A,
                Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS -> han++
                Character.UnicodeBlock.BASIC_LATIN, Character.UnicodeBlock.LATIN_1_SUPPLEMENT,
                Character.UnicodeBlock.LATIN_EXTENDED_A, Character.UnicodeBlock.LATIN_EXTENDED_B -> if (ch.isLetter()) latin++
                else -> if (ch.isLetter()) other++
            }
        }
        scripts.maxByOrNull { it.value }?.let { if (it.value >= latin && it.value > han) return it.key }
        return when {
            han > 0 -> OfflineScript.CHINESE
            latin > 0 && latin >= other -> OfflineScript.LATIN
            other > 0 -> OfflineScript.OTHER
            else -> OfflineScript.LATIN
        }
    }

    private fun isKana(ch: Char): Boolean = ch in 'ぁ'..'ゟ' || ch in '゠'..'ヿ' ||
        ch in 'ㇰ'..'ㇿ' || ch in 'ｦ'..'ﾝ'

    /**
     * The script of a whole photo. Any kana anywhere makes it Japanese, because a Japanese menu carries many kanji-only
     * lines (緑茶, 米焼酎) that alone read as Chinese; otherwise the script of the most letters wins.
     */
    fun photoScript(lines: List<String>): OfflineScript {
        if (lines.isEmpty()) return OfflineScript.OTHER
        val scripts = lines.map { scriptOf(it) }
        if (OfflineScript.JAPANESE in scripts) return OfflineScript.JAPANESE
        val weight = HashMap<OfflineScript, Int>()
        lines.forEachIndexed { i, t -> weight[scripts[i]] = (weight[scripts[i]] ?: 0) + t.count { it.isLetter() } }
        return weight.filterValues { it > 0 }.maxByOrNull { it.value }?.key ?: OfflineScript.OTHER
    }

    /**
     * The translator pack for [script] into [target] among [packs] (the installed ones, or the whole catalog to find which pack to
     * offer); null = none for this language. Inside the script the LANGUAGE is chosen in this order: (a) the user's explicit choice
     * in [hint]; (b) a clear letter and word score over the photo's text ([OfflineLanguageScore.clearWinner]); (c) the first of the
     * place's country languages that has a pack; (d) the first pack. Without a hint that is the first pack for the script. A
     * script has one language only when its single pack is all there is (Japanese, Chinese).
     */
    fun packFor(script: OfflineScript, target: String, packs: List<OfflineAddonPack>, hint: LanguageHint = LanguageHint.NONE): OfflineAddonPack? {
        val t = target.trim().lowercase().substringBefore('-').substringBefore('_')
        val cands = packs.filter { it.isTranslator && it.to == t && script.id in it.scripts }
        if (cands.size <= 1) return cands.firstOrNull()
        hint.explicit?.let { e -> cands.firstOrNull { it.from == e }?.let { return it } }
        OfflineLanguageScore.clearWinner(hint.lines, cands.map { it.from })?.let { w -> return cands.first { it.from == w } }
        for (l in hint.countryLangs) cands.firstOrNull { it.from == l }?.let { return it }
        return cands.first()
    }

    /** The target for the app's language [tag]: its primary code, and "zh_hant" where Chinese is written in traditional characters. */
    fun targetOf(tag: String): String {
        val rest = tag.split('-', '_').drop(1)
        val traditional = PhotoLanguages.of(tag) == "zh" && rest.any { it.equals("hant", ignoreCase = true) || it.uppercase() in TRADITIONAL }
        return if (traditional) "zh_hant" else PhotoLanguages.of(tag)
    }

    private val TRADITIONAL = setOf("TW", "HK", "MO")

    /**
     * The packs a photo in [script] goes through to reach [target] among [packs], in the order they run: one into
     * English, and for a reader of another language one from English. English print takes only the second. Empty when
     * the print is already in [target]; null when [packs] lack one. [known] is every pack there is: it names the
     * languages the print is told between.
     */
    fun route(
        script: OfflineScript, target: String, packs: List<OfflineAddonPack>, hint: LanguageHint = LanguageHint.NONE, known: List<OfflineAddonPack> = packs,
    ): List<OfflineAddonPack>? {
        val t = targetOf(target)
        if (t == "en") return packFor(script, t, packs, hint)?.let { listOf(it) }
        val source = sourceOf(script, t, hint, known)
        if (source == t.substringBefore('_')) return emptyList()
        val out = packs.firstOrNull { it.isTranslator && it.from == "en" && it.to == t } ?: return null
        if (source == "en") return listOf(out)
        val into = packFor(script, "en", packs, hint.copy(explicit = hint.explicit ?: source)) ?: return null
        return listOf(into, out)
    }

    /** The language the print is taken to be in, for a reader of [target]: chosen as [packFor] chooses, English included. */
    private fun sourceOf(script: OfflineScript, target: String, hint: LanguageHint, known: List<OfflineAddonPack>): String {
        hint.explicit?.let { return it }
        val own = known.filter { it.isTranslator && it.to == "en" && script.id in it.scripts }.map { it.from }
        val candidates = if (script == OfflineScript.LATIN) own + "en" else own
        OfflineLanguageScore.clearWinner(hint.lines, candidates)?.let { return it }
        return hint.countryLangs.firstOrNull { it in candidates } ?: candidates.firstOrNull { it == "en" } ?: candidates.firstOrNull().orEmpty()
    }
}

/** One recognized line in photo pixels, the reader's output before translation. */
data class OfflineLine(
    val text: String,
    /** Corners in image pixels: top-left, top-right, bottom-right, bottom-left (x, y pairs). */
    val corners: FloatArray,
    val confidence: Float,
) {
    val cx: Float get() = (corners[0] + corners[2] + corners[4] + corners[6]) / 4f
    val cy: Float get() = (corners[1] + corners[3] + corners[5] + corners[7]) / 4f
    val width: Float get() = hyp(corners[2] - corners[0], corners[3] - corners[1])
    val height: Float get() = hyp(corners[6] - corners[0], corners[7] - corners[1])
    val left: Float get() = min(corners[0], corners[6])
    val right: Float get() = max(corners[2], corners[4])
    val top: Float get() = min(corners[1], corners[3])
    val bottom: Float get() = max(corners[5], corners[7])
    /** A tall narrow box: vertical Japanese text, read top to bottom. */
    val vertical: Boolean get() = height >= 1.5f * width

    override fun equals(other: Any?): Boolean =
        other is OfflineLine && text == other.text && corners.contentEquals(other.corners) && confidence == other.confidence
    override fun hashCode(): Int = text.hashCode() * 31 + corners.contentHashCode()

    private fun hyp(x: Float, y: Float) = kotlin.math.sqrt(x * x + y * y)
}

/**
 * Lines into paragraphs before translating, since a sentence translates better than its wrapped fragments. RULE: a line
 * joins the line above it only when (1) both are horizontal, (2) their heights are within 1.35x, (3) the gap between them
 * is at most 0.8 of the line height, (4) their left edges are within one line height or they overlap by half the narrower,
 * and (5) the line above looks WRAPPED: at least [MIN_WRAP_CHARS] characters (CJK) or 4 words (Latin), no sentence
 * end (。！？.!?), no trailing price or number, and it reaches at least 80% of the wider line's width. Rule 5 keeps a
 * menu's short stacked items ("生ビール", "コーラ") apart: joined they would translate as one nonsense sentence.
 */
object OfflineParagraphs {
    const val MIN_WRAP_CHARS = 8

    fun group(lines: List<OfflineLine>): List<List<Int>> {
        if (lines.isEmpty()) return emptyList()
        val order = lines.indices.sortedWith(compareBy<Int>({ lines[it].top }, { lines[it].left }))
        val used = BooleanArray(lines.size)
        val out = ArrayList<List<Int>>()
        for (start in order) {
            if (used[start]) continue
            used[start] = true
            val para = arrayListOf(start)
            var cur = start
            while (true) {
                val next = order.firstOrNull { !used[it] && joins(lines[cur], lines[it]) } ?: break
                used[next] = true
                para += next
                cur = next
            }
            out += para
        }
        return out
    }

    fun joins(above: OfflineLine, below: OfflineLine): Boolean {
        if (above.vertical || below.vertical) return false
        val h = max(above.height, below.height)
        if (h <= 0f || max(above.height, below.height) > 1.35f * min(above.height, below.height)) return false
        val gap = below.top - above.bottom
        if (gap < -0.3f * h || gap > 0.8f * h) return false
        val overlap = min(above.right, below.right) - max(above.left, below.left)
        val narrower = min(above.right - above.left, below.right - below.left)
        if (abs(above.left - below.left) > h && overlap < 0.5f * narrower) return false
        return looksWrapped(above.text) && (above.right - above.left) >= 0.8f * max(above.right - above.left, below.right - below.left)
    }

    fun looksWrapped(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        val last = t.last()
        if (last in "。！？.!?" || last.isDigit() || t.endsWith("円") || t.endsWith("¥")) return false
        val cjk = OfflinePhotoPolicy.scriptOf(t).let { it == OfflineScript.JAPANESE || it == OfflineScript.CHINESE }
        return if (cjk) t.count { !it.isWhitespace() } >= MIN_WRAP_CHARS else t.split(Regex("\\s+")).size >= 4
    }

    /** The text a paragraph is translated as: CJK lines join with nothing, Latin lines with a space. */
    fun joinText(texts: List<String>): String {
        if (texts.size <= 1) return texts.firstOrNull()?.trim().orEmpty()
        val cjk = texts.any { OfflinePhotoPolicy.scriptOf(it).let { s -> s == OfflineScript.JAPANESE || s == OfflineScript.CHINESE } }
        return texts.joinToString(if (cjk) "" else " ") { it.trim() }
    }

    /**
     * A paragraph's translation back onto its lines: words are dealt in order, each line taking a share of the words in
     * proportion to its original length, every line at least one word while words remain. A one-line paragraph keeps the
     * whole translation.
     */
    fun splitTranslation(translation: String, originals: List<String>): List<String> {
        if (originals.size <= 1) return listOf(translation.trim())
        val words = translation.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return originals.map { "" }
        val weights = originals.map { max(1, it.count { c -> !c.isWhitespace() }) }
        val total = weights.sum().toFloat()
        val out = ArrayList<String>()
        var taken = 0
        var acc = 0f
        for (i in originals.indices) {
            acc += weights[i] / total
            val left = originals.size - i - 1
            val remaining = words.size - taken
            val end = if (i == originals.lastIndex) words.size else {
                // At least one word here while any remain, and one left for each later line when there are enough.
                val lo = if (remaining > 0) taken + 1 else taken
                val hi = words.size - min(left, (remaining - 1).coerceAtLeast(0))
                Math.round(acc * words.size).coerceIn(lo, max(lo, hi))
            }
            out += words.subList(taken, end).joinToString(" ")
            taken = end
        }
        return out
    }
}
