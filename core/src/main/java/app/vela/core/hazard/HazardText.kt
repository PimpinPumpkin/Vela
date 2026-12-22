package app.vela.core.hazard

/**
 * Structural tidying for weather-service alert text (USER 11-08 "formatting",
 * F9c ruling: the app may arrange an alert's text, never rewrite its WORDS).
 * NWS instruction and product text arrive hard-wrapped at about 68 columns
 * with "..." continuation markers, "*" bullet markers, "* WHAT...text"
 * labeled lines and "&&" section separators. These pure functions keep the
 * issuer's exact characters, case and punctuation and only tidy the
 * whitespace structure: strip a leading "*", strip the "..." pair around a
 * headline paragraph ("...FLOOD WARNING IN EFFECT...") and the "..." after a
 * bare label line (a "..." the issuer wrote anywhere else stays), turn a line
 * that is only "&&" into a paragraph break, keep a "- " list line on its own
 * line, keep a known
 * NWS label line ("WHAT...text") as its own paragraph with the issuer's exact
 * characters (only the bullet marker is removed), and join hard-wrapped lines
 * inside one paragraph into one paragraph (single newline becomes a space,
 * blank line stays a paragraph break). ECCC text (English or French) gets
 * outer trimming plus the same hard-wrap join only: no marker stripping.
 *
 * Which alerts show ([HazardPolicy.isShown]) is untouched: this never rewords.
 */
object HazardText {

    /** Section labels that force a paragraph break. Anything else in ALL CAPS
     *  followed by "..." is body text and is left alone. */
    private val KNOWN_LABELS = setOf(
        "WHAT",
        "WHERE",
        "WHEN",
        "IMPACTS",
        "ADDITIONAL DETAILS",
        "PRECAUTIONARY/PREPAREDNESS ACTIONS",
        "HAZARD",
        "SOURCE",
        "IMPACT",
    )

    private val LEAD_DOTS = Regex("^\\s*(?:[.\u2026]\\s*){2,}")
    // Trailing markers are a contiguous run of dots (never the sentence period: in
    // "SACRAMENTO. ..." only the " ..." after the space is the marker, so the run
    // itself holds no spaces and the period survives).
    private val TRAIL_DOTS = Regex("(?:\\.{2,}|\\u2026+)\\s*$")
    private val LEAD_BULLET = Regex("^\\*+\\s*")
    private val LABEL_SEP = Regex("\\.{2,}|\u2026+")

    /** The "Recommended actions" text: null when there is nothing to show.
     *  [source] selects the ECCC path (outer trim plus hard-wrap join only). */
    fun cleanInstruction(raw: String?, source: HazardSource? = null): String? {
        if (raw.isNullOrBlank()) return null
        if (source == HazardSource.ECCC || source == HazardSource.CAP) return HazardPolicy.reflow(raw).takeIf { it.isNotEmpty() }
        return clean(raw).takeIf { it.isNotEmpty() }
    }

    /** The full product text behind "More details": null when there is nothing to show.
     *  [source] selects the ECCC path (outer trim plus hard-wrap join only). */
    fun cleanProduct(raw: String?, source: HazardSource? = null): String? {
        if (raw.isNullOrBlank()) return null
        if (source == HazardSource.ECCC || source == HazardSource.CAP) return HazardPolicy.reflow(raw).takeIf { it.isNotEmpty() }
        return clean(raw).takeIf { it.isNotEmpty() }
    }

    /** An event title ("Flood Warning"): trimmed, de-marked, and all-caps shouting ("STRONG MONSOON SIGNAL") softened to Title Case. */
    fun cleanTitle(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .replace(LEAD_DOTS, "")
            .replace(LEAD_BULLET, "")
            .replace(TRAIL_DOTS, "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .takeIf { it.isNotEmpty() } ?: return null
        val letters = cleaned.count { it.isLetter() }
        if (letters >= 4 && cleaned.none { it.isLowerCase() }) {
            return cleaned.split(' ').joinToString(" ") { w ->
                val up = w.uppercase(java.util.Locale.ROOT)
                if (up in TITLE_ACRONYMS) up
                else w.lowercase(java.util.Locale.ROOT).replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
            }
        }
        return cleaned
    }

    private val CANADA_COLOR = Regex("(?i)red|orange|yellow")

    /** The title every surface shows: [cleanTitle], and for a coloured Canadian warning Google's "Orange warning - winter storm". */
    fun title(h: Hazard): String {
        val t = cleanTitle(h.title) ?: h.title
        val color = h.magnitudeText?.takeIf { CANADA_COLOR.matches(it) } ?: return t
        val event = t.removeSuffix(" Warning").takeIf { it != t } ?: return t
        return color.lowercase(java.util.Locale.ROOT).replaceFirstChar { it.titlecase(java.util.Locale.ROOT) } + " warning - " + event.lowercase(java.util.Locale.ROOT)
    }

    private val TITLE_ACRONYMS = setOf("UV", "NWS", "TS", "US", "UK", "EU")

    private fun clean(raw: String): String {
        // A line that is only "&&" is the NWS section separator: a paragraph break. A bullet
        // or known-label line starts its own section even without a blank line above it,
        // so the label survives the reflow instead of melting into the previous paragraph.
        val sectioned = raw.replace("\r\n", "\n").lines().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed == "&&" -> ""
                trimmed.startsWith("*") || trimmed.startsWith("- ") ||
                    startsWithKnownLabel(trimmed) -> "\n" + line
                else -> line
            }
        }
        return HazardPolicy.reflow(sectioned).split("\n\n")
            .map { it.trim().replace(Regex("[ \\t]{2,}"), " ") }
            .filter { it.isNotEmpty() }
            .map(::cleanParagraph)
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")
    }

    private fun cleanParagraph(line: String): String {
        val t = line.trim()
        // The NWS headline form, dots on BOTH ends: the pair is a marker.
        if (LEAD_DOTS.containsMatchIn(t) && TRAIL_DOTS.containsMatchIn(t)) {
            return stripTrailingDots(stripLeading(t)).trim()
        }
        // Otherwise only the bullet marker goes. A "WHAT...text" line and a sentence the
        // issuer ended with "..." keep their exact characters.
        val body = t.replaceFirst(LEAD_BULLET, "").trim()
        // A bare label line ("PRECAUTIONARY/PREPAREDNESS ACTIONS...") is a heading: its
        // trailing dots are the label separator with nothing after it.
        val bare = body.replace(TRAIL_DOTS, "").trim()
        return if (bare != body && bare.uppercase() in KNOWN_LABELS) bare else body
    }

    private fun stripLeading(s: String): String {
        var t = s.trim()
        while (true) {
            val before = t
            t = t.replaceFirst(LEAD_BULLET, "")
            t = t.replaceFirst(LEAD_DOTS, "")
            t = t.trimStart()
            if (t == before) break
        }
        return t
    }

    private fun stripTrailingDots(s: String): String {
        var t = s.trim()
        while (true) {
            val next = t.replace(TRAIL_DOTS, "").trimEnd()
            if (next == t) return t
            t = next
        }
    }

    private fun startsWithKnownLabel(trimmed: String): Boolean =
        splitLabel(stripLeading(trimmed)) != null

    /** Split "LABEL...rest" into the label and the rest, or null. The label must be
     *  one of [KNOWN_LABELS] (compared uppercased); anything else is body text.
     *  Used only to spot a label line so it starts its own paragraph. */
    private fun splitLabel(t: String): Pair<String, String>? {
        val m = LABEL_SEP.find(t) ?: return null
        val left = t.substring(0, m.range.first).trim()
        if (left.isEmpty()) return null
        if (left.uppercase() !in KNOWN_LABELS) return null
        val rest = t.substring(m.range.last + 1)
        return left to rest
    }
}
