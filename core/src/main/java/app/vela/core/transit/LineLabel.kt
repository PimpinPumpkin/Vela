package app.vela.core.transit

/**
 * The text of a vehicle's line chip (pure JVM, tested by LineLabelTest): the route's short name, never an identifier. Some feeds put a
 * trip, block or vehicle number in route_short_name (a Japanese rail feed's "6215791", seen on the Transitous trips reply as
 * `trips[0].routeShortName`); a short name of [ID_DIGITS] or more digits is such a number, because real route numbers stop at five digits.
 * Then the long name, shortened, stands in; with none, the chip has no text.
 */
object LineLabel {
    const val ID_DIGITS = 6

    /**
     * An identifier, not a rider's name for the line: a run of [ID_DIGITS] or more digits anywhere in it ("6215791", and a London feed's
     * "xr2341000": letters in front of a trip number), or one unbroken token of [ID_TOKEN] or more characters that mixes letters with
     * [ID_TOKEN_DIGITS] or more digits (a hash or a compound key). Names with spaces ("Line 12 Express") are never such a token.
     */
    fun isIdLike(s: String): Boolean {
        var run = 0
        var digits = 0
        for (c in s) {
            if (c.isDigit()) { run++; digits++; if (run >= ID_DIGITS) return true } else run = 0
        }
        return s.length >= ID_TOKEN && digits >= ID_TOKEN_DIGITS && s.any { it.isLetter() } && s.none { it.isWhitespace() }
    }

    const val ID_TOKEN = 12
    const val ID_TOKEN_DIGITS = 4

    fun of(shortName: String, longName: String = ""): String {
        val s = shortName.trim()
        if (s.isNotEmpty() && !isIdLike(s)) return s
        withoutIds(s)?.let { return it }
        val l = longName.trim()
        if (l.isEmpty() || isIdLike(l)) return ""
        return shorten(l)
    }

    /** "TER 891004" (a brand plus a train number) -> "TER": the words that are not identifiers, when the name has several words and some are. */
    internal fun withoutIds(s: String): String? {
        val words = s.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size < 2) return null
        val kept = words.filter { !isIdLike(it) }
        return if (kept.isEmpty() || kept.size == words.size) null else kept.joinToString(" ")
    }

    private val DROP = setOf("line", "route", "service", "lines", "railway", "rail")

    /** "Yamanote Line" -> "Yamanote"; a long name of several words -> its initials when the words do not fit in 8 characters; else the first 8. */
    fun shorten(name: String): String {
        val words = name.split(Regex("[\\s/-]+")).filter { it.isNotEmpty() }
        val kept = words.filter { it.lowercase() !in DROP }.ifEmpty { words }
        val joined = kept.joinToString(" ")
        if (joined.length <= 8) return joined
        if (kept.size >= 2) return kept.map { it.first().uppercaseChar() }.joinToString("").take(4)
        if (joined.length <= ONE_WORD) return joined // one word: "Elizabeth", never "Elizabet"
        return joined.take(8)
    }

    const val ONE_WORD = 10
}
