package app.vela.core.safety

/**
 * The name of a data source as the screen shows it: the publisher and a plain dataset name.
 * Raw dataset/layer ids ("crim_gen_reg", "Police_Crime_3Years", "qgea-i56i"), BI/dashboard software notes
 * ("(public Power BI report)"), internal license tags, domains, and boundary/population pipeline suffixes
 * are stripped so attributions read like clean consumer product credits.
 */
object SourceNames {
    private val PLAIN = mapOf("crim_gen_reg" to "regional crime statistics")
    private val PAREN_ID = Regex("""\s*\([^)]*[A-Za-z0-9]_[A-Za-z0-9][^)]*\)""")
    private val SOCRATA_TOKEN = Regex("""(?<![A-Za-z0-9])(?=[A-Za-z0-9]{4}-[A-Za-z0-9]{4}(?![A-Za-z0-9]))(?=[A-Za-z0-9-]*[A-Za-z])(?=[A-Za-z0-9-]*\d)[A-Za-z0-9]{4}-[A-Za-z0-9]{4}(?![A-Za-z0-9])""")
    private val PAREN_SOCRATA = Regex("""\s*\([^)]*(?=[A-Za-z0-9]{4}-[A-Za-z0-9]{4})(?=[A-Za-z0-9-]*[A-Za-z])(?=[A-Za-z0-9-]*\d)[A-Za-z0-9]{4}-[A-Za-z0-9]{4}[^)]*\)""")
    private val PAREN_TECH = Regex(
        """\s*\((?:[^)]*\b)?(?:personal use|internal use|private use|power\s*bi|tableau|arcgis|socrata|cc\s*by|open government licence|licence ouverte|etalab|ucr categories|nibrs|feeds?|layers?|beat only|no coordinates|table\s+\d|outlines|\d{4}\s+population)[^)]*\)""",
        RegexOption.IGNORE_CASE,
    )
    private val PAREN_DOMAIN = Regex("""\s*\([^)]*\.[a-z]{2,4}(?:\.[a-z]{2})?[^)]*\)""", RegexOption.IGNORE_CASE)
    private val PIPELINE_CLAUSE = Regex(
        """;[^;]*\b(?:outlines?|boundaries|population|peer rates|zip code|map atlas|open data)\b[^;]*""",
        RegexOption.IGNORE_CASE,
    )
    private val IMPL_PHRASES = listOf(
        Regex(""",?\s*located by census block group centroid""", RegexOption.IGNORE_CASE),
        Regex(""",?\s*\bCommunity Safety Dashboard\b""", RegexOption.IGNORE_CASE),
        Regex(""",?\s*\bPublic Safety Data Portal\b""", RegexOption.IGNORE_CASE),
        Regex(""",?\s*\bGeoDASH open data\b""", RegexOption.IGNORE_CASE),
        Regex(""",?\s*\bOnline Crime Map\b""", RegexOption.IGNORE_CASE),
        Regex("""\s+public occurrence feed\b""", RegexOption.IGNORE_CASE),
    )
    private val ID_TOKEN = Regex("""\b[A-Za-z0-9]+(?:_[A-Za-z0-9]+)+\b""")

    /** True when [s] still holds a raw id, Socrata dataset code, or internal/BI tool note. */
    fun hasRawId(s: String): Boolean =
        '_' in s ||
            Regex("""\b[A-Z0-9]{9,}\b""").containsMatchIn(s) ||
            SOCRATA_TOKEN.containsMatchIn(s) ||
            PAREN_TECH.containsMatchIn(s)

    fun display(raw: String): String {
        var s = raw.trim()
        for ((id, plain) in PLAIN) s = s.replace(id, plain, ignoreCase = true)
        s = PAREN_TECH.replace(s, "")
        s = PAREN_DOMAIN.replace(s, "")
        s = PAREN_SOCRATA.replace(s, "")
        s = PAREN_ID.replace(s, "")
        s = PIPELINE_CLAUSE.replace(s, "")
        s = SOCRATA_TOKEN.replace(s, "")
        s = ID_TOKEN.replace(s, "")
        for (phrase in IMPL_PHRASES) s = phrase.replace(s, "")
        s = s.replace(Regex("""\s{2,}"""), " ")
            .replace(Regex("""\s+([,;:])"""), "$1")
            .replace(Regex("""([,;:])\s*([,;:])"""), "$1")
            .trim()
            .trimEnd(',', ';', ':', ' ')
        if (s.equals("Police service", ignoreCase = true)) return "Local police service"
        return s
    }
}
