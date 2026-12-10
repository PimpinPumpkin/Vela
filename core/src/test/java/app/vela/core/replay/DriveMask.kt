package app.vela.core.replay

import app.vela.core.model.Maneuver

/**
 * Masks the text of a recorded trip for printing (DriveReplayTest). A trip holds the
 * maintainer's own roads, so nothing it prints may name a road, a place, a route number, an exit
 * number or a house number, or carry a coordinate.
 *
 * - A road name the trip's steps carry becomes a tag, R1, R2, in the order the file first names
 *   it, so the same road reads the same in every run and a diff stays small.
 * - A route number becomes its shape: `I 80` reads `{I 2d}`, `US 50 E` reads `{US 2d E}`, and any
 *   other prefix (a state's, Highway, Route) reads `{SR nd}`.
 * - An exit number, and any number of three or more digits, becomes its shape (`{2d}`, `{3d}`,
 *   `{2d.4d}`). A number of one or two digits stays only before a unit (`50 feet`, `2 lanes`).
 * - What is left is kept word by word only when it is a word of the English nav phrases; every
 *   other word becomes W. A compass word stays only after "Head".
 */
class DriveMask private constructor(names: List<String>) {
    private val tags: Map<String, String> = LinkedHashMap<String, String>().apply {
        names.forEach { n -> if (n !in this) put(n, "R${size + 1}") }
    }
    private val namesRx: Regex? = tags.keys.sortedByDescending { it.length }.takeIf { it.isNotEmpty() }
        ?.joinToString("|", "(?<![\\p{L}\\p{N}])(?:", ")(?![\\p{L}\\p{N}])") { Regex.escape(it) }?.let { Regex(it) }

    /** How many roads this trip's tags cover. */
    val roads: Int get() = tags.size

    /** A road name as its tag, a route number as its shape; null for none. */
    fun road(name: String?): String? {
        val n = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        tags[n]?.let { return it }
        return text(n)
    }

    /** A step's route number field as its shape (several are split at `;` and `/`). */
    fun ref(ref: String?): String? {
        val r = ref?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return r.split(';', '/').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("/") { refShape(it) ?: text(it) }
    }

    /** Any text from the trip (a step's words, a spoken line, a note) with everything masked. */
    fun text(s: String): String {
        val out = StringBuilder()
        // Known roads first, then route numbers, then word by word.
        splitBy(s, namesRx) { tags[it] ?: "W" }.forEach { (piece, done) ->
            if (done) out.append(piece) else splitBy(piece, REF_RX) { refShape(it) ?: "W" }.forEach { (p2, d2) ->
                if (d2) out.append(p2) else out.append(words(p2))
            }
        }
        return collapse(out.toString())
    }

    companion object {
        /** The road names in [steps] (their road field and the names their words carry), in order. */
        fun of(steps: List<Maneuver>): DriveMask = DriveMask(steps.flatMap { m -> namesIn(m) })

        private fun namesIn(m: Maneuver): List<String> = buildList {
            m.road?.trim()?.takeIf { isName(it) }?.let { add(it) }
            for (hit in PHRASE_RX.findAll(m.instruction)) {
                hit.groupValues[1].split('/', ';').map { it.trim().trimEnd('.') }.filter { isName(it) }.forEach { add(it) }
            }
        }

        // A name is text with a word that is not a phrase word, once route numbers are taken out.
        private fun isName(s: String): Boolean {
            if (s.length < 2) return false
            return WORD_RX.findAll(REF_RX.replace(s, " ")).any { it.value.lowercase() !in VOCAB }
        }

        private val WORD_RX = Regex("[\\p{L}][\\p{L}\\p{M}'’]*")

        // The name after "onto", "toward" and the like in a step's words, up to the next clause.
        private val PHRASE_RX = Regex(
            "(?:\\bonto|\\bon|\\btoward|\\btowards|\\bto|\\bfor|\\bat|\\bvia|\\bpast|\\binto|\\bexit [^ ,]+:)\\s+" +
                "(.+?)(?=,|\\s+toward\\s|\\s+towards\\s|\\s+then\\s|\\s+for\\s|\\s+and\\s|\\s+to stay\\s|;|$)",
            RegexOption.IGNORE_CASE,
        )

        // A route number: an interstate, a US route, or another prefix (a state's two letters,
        // Highway, Route, County Road), then up to four digits, a letter and a compass point.
        private val REF_RX = Regex(
            "(?<![\\p{L}\\p{N}])(Interstate|I|US|U\\.S\\.|SR|CR|Hwy|Highway|Route|State Route|State Highway|County Road|County Route|[A-Z]{2})" +
                "[- ]?(\\d{1,4})([A-Z])?(?:\\s+(N|S|E|W|North|South|East|West)\\b)?(?![\\p{L}\\p{N}])",
        )

        private fun refShape(r: String): String? {
            val m = REF_RX.matchEntire(r.trim()) ?: return null
            val kind = when (m.groupValues[1]) {
                "I", "Interstate" -> "I"
                "US", "U.S." -> "US"
                else -> "SR"
            }
            val dir = m.groupValues[4].takeIf { it.isNotEmpty() }?.let { " " + it.first() } ?: ""
            return "{$kind ${m.groupValues[2].length}d${if (m.groupValues[3].isNotEmpty()) "A" else ""}$dir}"
        }

        /** [s] cut where [rx] matches: each match replaced by [mask] and marked done. */
        private fun splitBy(s: String, rx: Regex?, mask: (String) -> String): List<Pair<String, Boolean>> {
            if (rx == null) return listOf(s to false)
            val out = ArrayList<Pair<String, Boolean>>()
            var at = 0
            for (m in rx.findAll(s)) {
                if (m.range.first > at) out += s.substring(at, m.range.first) to false
                out += mask(m.value) to true
                at = m.range.last + 1
            }
            if (at < s.length) out += s.substring(at) to false
            return out
        }

        // Every character falls in one of the three, so nothing is skipped unread.
        private val TOKEN_RX = Regex("\\d+(?:\\.\\d+)?(?:st|nd|rd|th|[A-Z])?|[\\p{L}][\\p{L}\\p{M}'’]*|[^\\p{L}\\d]")

        private fun words(s: String): String {
            val toks = TOKEN_RX.findAll(s).map { it.value }.toList()
            fun nextWord(i: Int): String? = (i + 1 until toks.size).map { toks[it] }.firstOrNull { it.isNotBlank() }?.lowercase()
            fun prevWord(i: Int): String? = (i - 1 downTo 0).map { toks[it] }.firstOrNull { it.isNotBlank() }?.lowercase()
            val sb = StringBuilder()
            toks.forEachIndexed { i, t ->
                when {
                    t[0].isDigit() -> sb.append(number(t, prevWord(i), nextWord(i)))
                    t[0].isLetter() -> {
                        val w = t.lowercase()
                        sb.append(
                            when {
                                w in COMPASS -> if (prevWord(i) in HEAD) t else "W"
                                w in VOCAB -> t
                                else -> "W"
                            },
                        )
                    }
                    // A digit, letter or mark of a script the patterns above miss.
                    t.any { c -> c.isLetterOrDigit() || Character.getType(c).toByte() in MARKS } -> sb.append("W")
                    else -> sb.append(t)
                }
            }
            return sb.toString()
        }

        private fun number(t: String, prev: String?, next: String?): String {
            val ordinal = ORDINAL_RX.matchEntire(t)
            if (ordinal != null) {
                // "the 2nd exit" of a roundabout; any other ordinal is part of a street's name.
                return if (next == "exit" && ordinal.groupValues[1].length == 1) t else "W"
            }
            val core = t.trimEnd { it.isLetter() }
            val parts = core.split('.')
            val digits = parts.sumOf { it.length }
            val shape = "{" + parts.joinToString(".") { "${it.length}d" } + (if (core.length < t.length) "A" else "") + "}"
            if (prev == "exit" || prev == "exits") return shape
            if (digits >= 3 || core.length < t.length) return shape
            return if (next != null && next in UNITS) t else shape
        }

        // W runs (and the spaces, hyphens and dots between them) read as one W.
        private fun collapse(s: String): String = s.replace(COLLAPSE_RX, "W")
        private val COLLAPSE_RX = Regex("\\bW\\b(?:[\\s.'’-]+W\\b)+")
        private val MARKS = setOf(Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK)

        private val ORDINAL_RX = Regex("(\\d+)(st|nd|rd|th)")
        private val HEAD = setOf("head", "heading")

        private val COMPASS = setOf(
            "north", "south", "east", "west", "northeast", "northwest", "southeast", "southwest",
            "n", "s", "e", "w", "ne", "nw", "se", "sw",
        )

        private val UNITS = setOf(
            "feet", "foot", "ft", "mile", "miles", "mi", "meter", "meters", "m", "km",
            "kilometer", "kilometers", "yard", "yards", "yd", "lane", "lanes",
            "minute", "minutes", "min", "mins", "second", "seconds", "sec", "s", "hour", "hours", "h", "hr",
            "mph", "percent", "%", "lights", "exits", "stops", "turns", "steps", "of",
        )

        /** The words of the English nav phrases (EnNavStrings), and only those. No street word
         *  (Street, Road, Avenue), no place word (Airport, Downtown) and no compass word: those
         *  are parts of names. */
        val VOCAB: Set<String> = setOf(
            "a", "about", "after", "again", "ahead", "an", "and", "any", "around", "arrive", "arrived", "arriving",
            "at", "back", "be", "bear", "before", "both", "but", "by", "camera", "cameras", "change", "circle",
            "continue", "continuing", "destination", "end", "enter", "entrance", "exit", "exits", "faster",
            "feet", "ferry", "fifth", "first", "follow", "following", "foot", "for", "fork", "found", "fourth",
            "from", "go", "half", "have", "head", "heading", "here", "in", "into", "is", "it", "it's", "its",
            "keep", "kilometer", "kilometers", "lane", "lanes", "leave", "left", "light", "lights", "limit",
            "lot", "make", "merge", "meter", "meters", "mile", "miles", "minute", "minutes", "navigation",
            "next", "now", "of", "off", "on", "onto", "or", "other", "parking", "pass", "past", "possible",
            "quarter", "quarters", "ramp", "reached", "red", "rerouting", "return", "right", "roundabout",
            "rotary", "route", "same", "saves", "second", "seconds", "sharp", "side", "sign", "signs", "slight",
            "speed", "start", "started", "starting", "stay", "stop", "stops", "straight", "take", "taking",
            "that", "the", "then", "third", "this", "three", "through", "to", "toll", "tolls", "toward",
            "towards", "traffic", "turn", "turns", "u", "until", "use", "way", "where", "will",
            "with", "you", "you'll", "you're", "you've", "your", "muted", "one", "two", "four", "five", "six",
            "seven", "eight", "nine", "ten", "twenty", "forty", "zero", "point", "out", "heads", "fastest",
            "saving", "trying", "available", "couldn't",
        )

        /** A mask that knows no roads: every name becomes W. */
        val NONE = DriveMask(emptyList())
    }
}
