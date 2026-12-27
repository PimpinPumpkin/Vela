package app.vela.core.search

/**
 * Which part of a suggestion row's title is the part the user already typed. Google draws that part
 * gray and the rest (the completion) in the full text color, so a row reads as "Davis Pub" + "lic
 * Library". Its autocomplete reply carries the same thing as a [from, to] range on the row's primary
 * text; it is worked out here from the typed text instead, because local rows (recents, saved places)
 * carry no ranges and the rule is the same for every row: a prefix when the title starts with what was
 * typed, else each typed word where a word of the title starts with it, in order.
 */
object SuggestHighlight {
    /** True when the typed text is the WHOLE title (a country named "Denmark" typed as "Denmark"): nothing is left to complete. */
    fun coversWhole(typed: String, title: String): Boolean =
        typedRanges(typed, title).let { it.size == 1 && it[0].first == 0 && it[0].last == title.length - 1 }

    /** Half-open character ranges of [title] that are the typed text; empty when nothing matches. */
    fun typedRanges(typed: String, title: String): List<IntRange> {
        val t = typed.trimStart()
        if (t.isBlank() || title.isEmpty()) return emptyList()
        val lowTitle = title.lowercase()
        val lowTyped = t.lowercase()
        // Lowercasing can change the length (a few scripts); then ranges would point at the wrong characters.
        if (lowTitle.length != title.length || lowTyped.length != t.length) return emptyList()
        val whole = lowTyped.trimEnd()
        if (lowTitle.startsWith(whole)) return listOf(0 until whole.length)
        val out = ArrayList<IntRange>()
        var from = 0
        for (word in whole.split(Regex("""\s+""")).filter { it.isNotEmpty() }) {
            var at = -1
            var i = from
            while (i <= lowTitle.length - word.length) {
                val wordStart = i == 0 || !lowTitle[i - 1].isLetterOrDigit()
                if (wordStart && lowTitle.startsWith(word, i)) { at = i; break }
                i++
            }
            if (at < 0) continue
            out.add(at until at + word.length)
            from = at + word.length
        }
        return out
    }
}
