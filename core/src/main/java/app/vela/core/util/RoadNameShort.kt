package app.vela.core.util

/**
 * A road name shortened the way a street sign does it: "Rhode Island Avenue Northeast" would not fit
 * the small label beside the speed readout, "Rhode Island Ave NE" does. English street words only.
 *
 * Only the street word that closes the name is shortened: the last word, the word before a
 * closing direction ("Rhode Island Ave NE") or the word before a route number ("County Rd 98"). A
 * street word inside the name is part of it ("Supreme Court Drive" is "Supreme Court Dr"), and the
 * first word is never shortened ("North Avenue" stays "North Ave", "Court Street" stays "Court
 * St"). A direction is shortened only as the first or last word of a name of three words or more
 * ("East 8th Street" is "E 8th St"). A name with a lowercase word that is not English ("Rue de la
 * Place", "Calle de la Luna") is another language's and comes back unchanged.
 *
 * On screen every road name goes through it: the pill under the arrow, the turn card and its
 * "then" line ([inText]), the car's step (issue #837). The voice keeps the full words.
 */
object RoadNameShort {
    private val TYPES = mapOf(
        "street" to "St", "avenue" to "Ave", "boulevard" to "Blvd", "road" to "Rd", "drive" to "Dr",
        "lane" to "Ln", "court" to "Ct", "place" to "Pl", "highway" to "Hwy", "parkway" to "Pkwy",
        "terrace" to "Ter", "circle" to "Cir", "trail" to "Trl", "expressway" to "Expy", "freeway" to "Fwy",
        "square" to "Sq", "turnpike" to "Tpke", "junction" to "Jct",
    )
    private val DIRECTIONS = mapOf(
        "north" to "N", "south" to "S", "east" to "E", "west" to "W",
        "northeast" to "NE", "northwest" to "NW", "southeast" to "SE", "southwest" to "SW",
    )

    fun shorten(name: String): String = shortened(name, shown = true)

    /** [name] with every street word after the first shortened, in any case or language: a key
     *  that two spellings of one street share ("Covell Boulevard", "Covell Blvd",
     *  `RouteGeometry.streetCore`). Never shown. */
    fun compareForm(name: String): String = shortened(name, shown = false)

    private fun shortened(name: String, shown: Boolean): String {
        val words = name.trim().split(' ').filter { it.isNotEmpty() }
        if (words.size < 2 || (shown && otherLanguage(words))) return name
        return words.mapIndexed { i, w ->
            val key = w.lowercase()
            val edge = i == 0 || i == words.lastIndex
            when {
                words.size >= 3 && edge && key in DIRECTIONS -> DIRECTIONS.getValue(key)
                i > 0 && key in TYPES && (!shown || closesName(words, i)) -> TYPES.getValue(key)
                else -> w
            }
        }.joinToString(" ")
    }

    /** True when the street word at [i] closes the name: nothing after it but one direction or one
     *  route number ("Rhode Island Avenue Northeast", "County Road 98", "County Road E8"). */
    private fun closesName(words: List<String>, i: Int): Boolean {
        val rest = words.size - 1 - i
        if (rest == 0) return true
        if (rest > 1) return false
        val after = words[i + 1]
        return after.lowercase() in DIRECTIONS || after.any { it.isDigit() }
    }

    /** A lowercase word after the first that English does not write lowercase in a street name
     *  ("de", "la", "del", "von"): the name is another language's, whose street words are not these. */
    private fun otherLanguage(words: List<String>): Boolean =
        words.drop(1).any { w -> w.all { it.isLowerCase() } && w !in ENGLISH_LOWER }

    /** A sign destination, which may be a town: shortened only when it is a street ([isStreet]:
     *  "J Street" is "J St"), so "South Lake Tahoe" and "North Highlands" stay. */
    fun destination(name: String): String = if (isStreet(name)) shorten(name) else name

    /** True when a word after the first is a street word, long or short ("J Street", "J St"). */
    fun isStreet(name: String): Boolean =
        name.trim().split(' ').filter { it.isNotEmpty() }.drop(1).any { it.lowercase() in STREET_WORDS }

    /** The short street word that ends [name] ("St" in "Russell St"), or null. The turn card draws it
     *  smaller, as Google's card does. A one-word name has none. */
    fun trailingType(name: String): String? {
        val words = name.trim().split(' ').filter { it.isNotEmpty() }
        val last = words.lastOrNull() ?: return null
        return last.takeIf { words.size >= 2 && it in SHORT_TYPES }
    }

    /** [text] with its one [road] name shortened in place: "Turn right onto Court Street" with the
     *  road "Court Street" is "Turn right onto Court St". The name is shortened on its own, so its
     *  first word is kept; the text is unchanged when the road is not in it (a romanized name, a
     *  number used instead). A compass word after a route number is cut to its letter wherever it
     *  stands, a sign's destination included ("toward US 169 North" is "toward US 169 N", as the
     *  sign reads; issue #837). A direction in a town's name ("toward North Highlands") stays. */
    fun inText(text: String, road: String?): String {
        val t = routeCardinals(text)
        if (road.isNullOrBlank()) return t
        val short = shorten(road)
        if (short == road) return t
        val at = t.indexOf(road)
        return if (at < 0) t else t.substring(0, at) + short + t.substring(at + road.length)
    }

    /** "US 169 North" to "US 169 N", "I-44 Westbound" to "I-44 W": a compass word straight after a
     *  route number (letters, then digits), English only. */
    fun routeCardinals(text: String): String = ROUTE_CARDINAL.replace(text) { m ->
        m.groupValues[1] + " " + CARDINAL_LETTER.getValue(m.groupValues[2].lowercase().removeSuffix("bound"))
    }

    private val ENGLISH_LOWER = setOf("of", "the", "and", "at", "on", "in", "by", "to", "for", "a", "an")
    private val SHORT_TYPES = TYPES.values.toSet()
    private val STREET_WORDS = TYPES.keys + TYPES.values.map { it.lowercase() }

    private val CARDINAL_LETTER = mapOf("north" to "N", "south" to "S", "east" to "E", "west" to "W")
    private val ROUTE_CARDINAL = Regex("""\b((?:[A-Z]{1,4}[ -]?)\d{1,4}[A-Z]?)\s+(North|South|East|West|Northbound|Southbound|Eastbound|Westbound)\b""")
}
