package app.vela.core.util

/**
 * A typed street address ("912 Miller Dr") and the test for whether a search result IS that
 * address. The test is on whole words: the house number and the street's first distinguishing word
 * must both be words of the result's name or address. A substring test called a result a match
 * whenever the digits appeared anywhere, and they appear in ZIP codes ("616" in "95616") and in
 * neighbors' numbers ("12" in "1200"), so a list of nearby businesses read as "already has the
 * address" and the geocoder was never asked (issue #638).
 */
object AddressQuery {
    private val LEAD = Regex("""^\s*(\d+[a-zA-Z]?)\s+(.+)$""")
    // Street-first addresses ("Hauptstraße 42", "Straße des 17. Juni 42", "Berliner Str. 15a, Berlin",
    // "W Covell Blvd 12345, Davis"): the number right after the street, before any comma.
    private val TRAIL = Regex("""^\s*([^,]+?\p{L}\.?)\s+(\d{1,5}[a-zA-Z]?)(?:\s*,.*)?$""")
    // Street-first with trailing town and no comma ("Hauptstraße 42 Berlin").
    private val TRAIL_WITH_TOWN = Regex("""^\s*(.+?\p{L}\.?)\s+(\d{1,4}[a-zA-Z]?)\s+([\p{L}\s.-]{2,})$""")
    private val SPLIT = Regex("""[^\p{L}\p{N}]+""")
    private val DIRECTIONS = setOf("n", "s", "e", "w", "ne", "nw", "se", "sw", "north", "south", "east", "west")
    private val TYPES = setOf(
        "st", "street", "ave", "av", "avenue", "rd", "road", "dr", "drive", "ln", "lane", "blvd", "boulevard",
        "ct", "court", "pl", "place", "way", "cir", "circle", "ter", "terrace", "hwy", "highway", "pkwy", "parkway",
        "trl", "trail", "loop", "apt", "unit", "suite", "ste", "str",
    )
    private val HIGHWAY_WORDS = setOf("route", "rte", "interstate", "us", "sr", "cr", "i", "m", "a", "b")
    private val STREET_SUFFIXES = setOf(
        "straße", "strasse", "str", "gasse", "weg", "platz", "allee", "ring", "damm", "ufer",
        "steig", "pfad", "chaussee", "straat", "laan", "plein", "gracht", "gade", "vej",
        "gatan", "vägen", "katu", "tie", "ulica", "utca",
    )
    // Whole words that name a street where the number comes after it ("Calle Mayor 5",
    // "Karl Johans gate 5", "ul. Marszałkowska 10", "Andrássy út 5").
    private val STREET_WORDS = setOf(
        "via", "viale", "piazza", "corso", "calle", "avenida", "paseo", "plaza", "rua", "carrer", "rue",
        "gate", "vei", "veien", "gata", "ul", "ulica", "ulice", "út", "náměstí", "nám", "trida", "třída",
        "caddesi", "cad", "sokak", "sok", "strada", "bulevar", "улица", "ул", "проспект", "пр",
        "οδός", "οδος", "λεωφόρος", "רחוב", "שדרות", "شارع", "خیابان", "کوچه", "بلوار",
    )

    /** Persian, Arabic-Indic and full-width digits as ASCII, and the Arabic comma as a comma, so
     *  "خیابان ولیعصر ۱۲، تهران" reads like "Main St 12, Town". */
    fun normalize(text: String): String {
        if (text.none { it in '\u0660'..'\u0669' || it in '\u06F0'..'\u06F9' || it in '\uFF10'..'\uFF19' || it == '\u060C' }) return text
        return buildString(text.length) {
            for (c in text) append(
                when (c) {
                    in '\u0660'..'\u0669' -> '0' + (c - '\u0660')
                    in '\u06F0'..'\u06F9' -> '0' + (c - '\u06F0')
                    in '\uFF10'..'\uFF19' -> '0' + (c - '\uFF10')
                    '\u060C' -> ','
                    else -> c
                },
            )
        }
    }

    private fun looksLikeStreetPrefix(streetPart: String, words: List<String>): Boolean =
        words.any { w -> w in TYPES || w in STREET_WORDS || STREET_SUFFIXES.any { s -> w == s || (w.length > s.length + 1 && w.endsWith(s)) } } ||
            streetPart.trimEnd().endsWith(".")

    /** Returns `(houseNumber, streetPart)` for either number-first ("912 Miller Dr") or
     *  street-first ("Hauptstraße 42") addresses, or null if [query] is not one. */
    internal fun splitAddress(raw: String): Pair<String, String>? {
        val query = normalize(raw)
        LEAD.find(query)?.let { return it.groupValues[1].lowercase() to it.groupValues[2] }
        TRAIL.find(query)?.let { m ->
            val streetPart = m.groupValues[1].trim()
            val number = m.groupValues[2]
            val words = streetPart.lowercase().split(SPLIT).filter { it.isNotEmpty() }
            if (words.isEmpty()) return null
            if (words.none { it !in DIRECTIONS && it !in TYPES && it !in HIGHWAY_WORDS && it.length >= 2 }) return null
            // A name and a number with no street word is a name, not an address: "Pier 39",
            // "Studio 54, New York", and a town and its postal code ("Wien 1010, Austria").
            if (!looksLikeStreetPrefix(streetPart, words)) return null
            return number.lowercase() to streetPart
        }
        TRAIL_WITH_TOWN.find(query)?.let { m ->
            val streetPart = m.groupValues[1].trim()
            val number = m.groupValues[2]
            val words = streetPart.lowercase().split(SPLIT).filter { it.isNotEmpty() }
            if (words.isEmpty()) return null
            if (words.none { it !in DIRECTIONS && it !in TYPES && it !in HIGHWAY_WORDS && it.length >= 2 }) return null
            if (!looksLikeStreetPrefix(streetPart, words)) return null
            return number.lowercase() to streetPart
        }
        return null
    }

    /** The house number and the street of a query that ends in a number but names no kind of street
     *  ("Кнеза Милоша 12", "Kneza Miloša 12"), or null. It may as well be a name ("Pier 39"), so it
     *  is no address by [parse]: only a house that is really there settles it
     *  (`OfflineAddressStore.lookup`). */
    fun numberLast(query: String): Pair<String, String>? {
        if (splitAddress(query) != null) return null
        val m = TRAIL.find(normalize(query)) ?: return null
        val street = m.groupValues[1].trim()
        if (street.lowercase().split(SPLIT).none { it.length >= 3 && it !in HIGHWAY_WORDS }) return null
        return m.groupValues[2].lowercase() to street
    }

    /** The words of a typed address's street name, without its type, direction, number or town
     *  ("Legislative" from "Legislative Ave 411, Dover" and from "411 Legislative Ave, Dover");
     *  null when [query] is not an address. */
    fun streetNameWords(query: String): List<String>? {
        val (_, streetPart) = splitAddress(query) ?: return null
        return streetPart.substringBefore(',').split(SPLIT)
            .filter { w -> w.isNotEmpty() && w.lowercase().let { it !in DIRECTIONS && it !in TYPES && it !in STREET_WORDS } && w.none(Char::isDigit) }
    }

    /** The house number and the street's first distinguishing word, lowercase; null when [query]
     *  does not look like a house number with a street. A street made only of a direction and a
     *  type ("12 North St") keeps its first word. */
    fun parse(query: String): Pair<String, String>? {
        val (number, streetPart) = splitAddress(query) ?: return null
        val words = streetPart.lowercase().split(SPLIT).filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        val street = words.firstOrNull { it !in DIRECTIONS && it !in TYPES } ?: words.first()
        return number to street
    }

    private val CANON = mapOf(
        "n" to "north", "s" to "south", "e" to "east", "w" to "west",
        "ne" to "northeast", "nw" to "northwest", "se" to "southeast", "sw" to "southwest",
        "st" to "street", "ave" to "avenue", "av" to "avenue", "rd" to "road", "dr" to "drive", "ln" to "lane",
        "blvd" to "boulevard", "ct" to "court", "pl" to "place", "cir" to "circle", "ter" to "terrace",
        "hwy" to "highway", "pkwy" to "parkway", "trl" to "trail",
    )
    private val CANON_DIRS = setOf("north", "south", "east", "west", "northeast", "northwest", "southeast", "southwest")
    private val CANON_TYPES = TYPES.map { CANON[it] ?: it }.toSet() - setOf("apt", "unit", "suite", "ste")

    /** [word], lowercase, names a kind of street or a compass direction. */
    internal fun isStreetWord(word: String): Boolean = word in TYPES || word in STREET_WORDS || word in STREET_SUFFIXES || word in DIRECTIONS

    private fun canon(text: String): List<String> =
        normalize(text).lowercase().split(SPLIT).filter { it.isNotEmpty() }.map { CANON[it] ?: it }

    /**
     * How well a matching result agrees with the whole typed street, direction and type included:
     * +1 per typed street word it carries, -1 for a different direction or a different street type.
     * "1451 W Covell Blvd" scores 3 for "1451 W Covell Blvd", 1 for "1451 East Covell Boulevard",
     * 0 for "1451 Covell Place"; [matches] alone found all three equal and the nearest led.
     */
    fun score(query: String, name: String?, address: String?): Int {
        val (_, streetPart) = splitAddress(query) ?: return 0
        val typed = canon(streetPart.substringBefore(','))
        val got = canon("${name.orEmpty()} ${address.orEmpty()}").toSet()
        var score = typed.count { it in got }
        val typedDirs = typed.filter { it in CANON_DIRS }.toSet()
        val typedTypes = typed.filter { it in CANON_TYPES }.toSet()
        if (typedDirs.isNotEmpty() && got.any { it in CANON_DIRS && it !in typedDirs }) score--
        if (typedTypes.isNotEmpty() && got.any { it in CANON_TYPES && it !in typedTypes }) score--
        return score
    }

    /** True when a result named [name] at [address] is the address typed in [query]. False when
     *  the query is not an address. */
    fun matches(query: String, name: String?, address: String?): Boolean {
        val (number, street) = parse(query) ?: return false
        val words = normalize("${name.orEmpty()} ${address.orEmpty()}").lowercase().split(SPLIT)
        return number in words && street in words
    }
}
