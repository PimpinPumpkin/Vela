package app.vela.core.phototext

/**
 * The scripts the base reader cannot write. Each has a reader of its own (PP-OCRv5, one small recognition model) that a
 * language pack of that script carries; this is what picks it for a photo and repairs what it reads. Pure.
 */
object OfflineScriptText {
    /** How many lines of a photo each installed script reader tries. */
    const val SAMPLE_LINES = 8

    /** A base reader's line this sure, with three letters or more, counts as words it could read. */
    private const val SURE = 0.8f

    /** A script reader qualifies for a photo when its confident lines in its own script add up to this many letters. */
    private const val MIN_OWN_LETTERS = 4f

    /** The script of a letter or vowel sign when it is one the base reader has no reader for, else null. */
    fun scriptOfLetter(ch: Char): OfflineScript? = if (ch.code < 0x370) null else when (Character.UnicodeScript.of(ch.code)) {
        Character.UnicodeScript.CYRILLIC -> OfflineScript.CYRILLIC
        Character.UnicodeScript.ARABIC -> OfflineScript.ARABIC
        Character.UnicodeScript.DEVANAGARI -> OfflineScript.DEVANAGARI
        Character.UnicodeScript.TAMIL -> OfflineScript.TAMIL
        Character.UnicodeScript.TELUGU -> OfflineScript.TELUGU
        Character.UnicodeScript.THAI -> OfflineScript.THAI
        Character.UnicodeScript.GREEK -> OfflineScript.GREEK
        Character.UnicodeScript.HANGUL -> OfflineScript.KOREAN
        else -> null
    }

    /** Greek and Cyrillic letters printed like a Latin one: a Latin word in capitals can come back spelled in them. */
    private const val TWINS = "\u0391\u0392\u0395\u0396\u0397\u0399\u039A\u039C\u039D\u039F\u03A1\u03A4\u03A5\u03A7\u03BF\u03BD" +
        "\u0410\u0412\u0415\u041A\u041C\u041D\u041E\u0420\u0421\u0422\u0423\u0425\u0406\u0408\u0405\u0430\u0435\u043E\u0440\u0441\u0443\u0445\u0456\u0458\u0455"

    /** True when [text] holds a letter of [script] that no Latin letter looks like. */
    private fun unmistakable(text: String, script: OfflineScript): Boolean =
        text.any { it.isLetter() && scriptOfLetter(it) == script && it !in TWINS }

    private fun words(text: String, confidence: Float): Boolean = confidence >= SURE && text.count { it.isLetter() } >= 3

    private fun own(text: String, script: OfflineScript): Int = text.count { it.isLetter() && scriptOfLetter(it) == script }

    /**
     * Which lines the script readers try, from the base reader's read of each box and the boxes' widths: those it made
     * no words of come first, then the widest. On a sign in two languages that is the print it could not read.
     */
    fun sample(base: List<Pair<String, Float>>, widths: List<Float>): List<Int> =
        base.indices.sortedWith(compareBy<Int> { if (words(base[it].first, base[it].second)) 1 else 0 }.thenByDescending { widths[it] })
            .take(SAMPLE_LINES)

    /**
     * Which script reader suits the photo, from what each made of the same sample (text to confidence, box by box). A
     * line counts for a reader when it is sure of it, four letters in five are of its script and one of them looks like
     * no Latin letter. Shown another script's print a reader can still spell words of it, so among the readers with
     * enough such letters one of a script the place's country writes ([local]) comes first, then the one surer of the
     * boxes either of two wrote in its own script. Null = none, and the base reader's lines stand.
     */
    fun pickReader(samples: Map<OfflineScript, List<Pair<String, Float>>>, local: Set<OfflineScript> = emptySet()): OfflineScript? {
        val able = samples.keys.filter { countedLetters(it, samples.getValue(it)) >= MIN_OWN_LETTERS }
        return able.filter { it in local }.ifEmpty { able }
            .reduceOrNull { a, b -> if (margin(a, samples.getValue(a), b, samples.getValue(b)) >= 0) a else b }
    }

    private fun countedLetters(script: OfflineScript, reads: List<Pair<String, Float>>): Double = reads.sumOf { (text, confidence) ->
        val mine = own(text, script)
        val counts = mine >= 3 && confidence >= SURE && mine >= 0.8f * text.count { it.isLetter() } && unmistakable(text, script)
        if (counts) (mine * confidence).toDouble() else 0.0
    }

    /** How much surer [a] is than [b] of the boxes that either of them wrote in its own script. */
    private fun margin(a: OfflineScript, first: List<Pair<String, Float>>, b: OfflineScript, second: List<Pair<String, Float>>): Double =
        first.zip(second).filter { (x, y) -> unmistakable(x.first, a) || unmistakable(y.first, b) }
            .sumOf { (x, y) -> (x.second - y.second).toDouble() }

    /**
     * For one box of a photo a script reader took: false to keep the base reader's line, which is the case where it read
     * words and the script reader did not write its own script (the English half of a sign).
     */
    fun usesScriptLine(script: OfflineScript, base: String, baseConfidence: Float, scriptText: String): Boolean {
        val mine = own(scriptText, script)
        val itsOwn = mine > 0 && 2 * mine >= scriptText.count { it.isLetter() } && unmistakable(scriptText, script)
        return itsOwn || !words(base, baseConfidence)
    }

    /** A read has to give this share of its lines that are no bare numbers, or the photo counts as unread. */
    const val MIN_READABLE_SHARE = 0.6f

    /**
     * True when the base reader made words of few of the [boxes] it found, from its lines (text to confidence). A line
     * with two letters or more that it is sure of counts as words: of print in a script it cannot write it makes letters
     * too, without being sure of them. A figure by itself counts neither way.
     */
    fun mostlyUnread(boxes: Int, lines: List<Pair<String, Float>>): Boolean {
        val words = lines.count { (text, confidence) -> confidence >= SURE && text.count { it.isLetter() } >= 2 }
        val figures = lines.count { (text, _) -> text.count { it.isLetter() } < 2 && text.any { it.isDigit() } }
        return boxes - figures > 0 && words < MIN_READABLE_SHARE * (boxes - figures)
    }

    fun rightToLeft(text: String): Boolean = text.any { it.isLetter() && scriptOfLetter(it) == OfflineScript.ARABIC }

    private const val LTR = "A-Za-z0-9\u0660-\u0669\u06F0-\u06F9"
    private val TOKEN = Regex("[$LTR](?:[$LTR :*./%+\\-,\u060C\u066B\u066C]*[$LTR%+])?|[\\s\\S]")
    private const val OPEN_CLOSE = "()[]{}<>\u00AB\u00BB"

    /** An Arabic-script line comes off the reader left to right as it is seen: back into reading order, numbers and Latin words kept whole. */
    fun readingDirection(seen: String): String = if (!rightToLeft(seen)) seen else
        TOKEN.findAll(seen).map { it.value }.toList().asReversed().joinToString("") { token ->
            val i = if (token.length == 1) OPEN_CLOSE.indexOf(token[0]) else -1
            if (i < 0) token else OPEN_CLOSE[i xor 1].toString()
        }

    private val ROUBLE = Regex("(?<=[0-9]) ?[P\u0420](?![\\p{L}0-9])")
    /** A lone "B" or "F" before two figures or more at the end of a line: a dish code ("B2") keeps its letter. */
    private val BAHT = Regex("(?<![\\p{L}\\p{N}])B(?= ?[0-9]{2,}$)")
    private val TAMIL_RUPEE = Regex("(?<![\\p{L}\\p{N}])F(?= ?[0-9]{2,}$)")
    /** The dot of "ر.س" comes off the Arabic-script reader as a zero. */
    private val RIYAL_DOT = Regex("(?<=\u0631)[ .,\u0660\u06F0]*[\u0660\u06F0][ .,\u0660\u06F0]*(?=[\u0633\u0642](?!\\p{L}))")
    private val RUPEE = Regex("(?<![\\p{L}\\p{M}])\u0930(?=[0-9\u0966-\u096F])")

    /** A script reader's line with the price marks it mistakes for letters put back, in reading order. */
    fun mend(script: OfflineScript, text: String): String = when (script) {
        OfflineScript.CYRILLIC -> ROUBLE.replace(text, " \u20BD")
        OfflineScript.THAI -> BAHT.replace(text, "\u0E3F")
        OfflineScript.DEVANAGARI -> RUPEE.replace(text, "\u20B9")
        OfflineScript.TAMIL -> TAMIL_RUPEE.replace(text, "\u20B9")
        OfflineScript.ARABIC -> RIYAL_DOT.replace(readingDirection(text), ".")
        else -> text
    }.replace(Regex(" {2,}"), " ").trim()

    /** The Arabic-script reader writes some Persian letters in their Arabic form; the translator wants the Persian one. */
    fun persian(text: String): String = text.replace('\u064A', '\u06CC').replace('\u0649', '\u06CC').replace('\u0643', '\u06A9')
}
