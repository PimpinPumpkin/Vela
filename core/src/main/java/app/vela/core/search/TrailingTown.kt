package app.vela.core.search

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.data.OfflineRank
import app.vela.core.model.Place
import app.vela.core.util.AddressQuery

/**
 * A town named at the end of a search with no "near", "in" or "around" ("starbucks san francisco",
 * "pizza sacramento"): SPEC 5.6. The words alone cannot tell a town from the end of a business's
 * name ("burger king", "taco bell", "uc davis"), so the evidence is Google's first page for the
 * whole query: the trailing words are a town when they are the town of a result's address
 * ("499 Bay St, San Francisco, CA 94133") and few of the results carry them in their names. A
 * business named after a town carries it in its name on nearly every result.
 */
object TrailingTown {
    /** What is wanted ("starbucks"), the town as typed ("san francisco"), the results there, and
     *  the town as most of their addresses write it, region added ("San Francisco, CA"), which is
     *  what is looked up. */
    data class Split(val what: String, val town: String, val hits: List<Place>, val lookup: String)

    const val MAX_WORDS = 3
    const val NAME_SHARE = 0.25
    const val MIN_HITS = 1
    const val HERE_KM = 5.0
    const val TOWN_KM = 50.0

    /** The rule. Dial `trailingTown`, 0 turns it off. */
    fun on(c: Calibration = CalibrationStore.latest): Boolean = c.tune("trailingTown", 1.0) >= 0.5

    /** When page one has no result in a town, the autocomplete is asked for a chain's name with words
     *  after it. Dial `trailingTownSuggest`, 0 turns it off. */
    fun suggest(c: Calibration = CalibrationStore.latest): Boolean = c.tune("trailingTownSuggest", 1.0) >= 0.5

    /**
     * Whether [query] is a chain's name and up to [maxWords] more words, with no result of [page] to
     * say what they are: Google can answer "starbucks san francisco" over a Davis window with the
     * Davis branches and no other. Its autocomplete then holds a branch at an address there, which
     * [split] reads as it reads page one.
     */
    fun mayFollowChain(query: String, page: List<Place>, c: Calibration = CalibrationStore.latest): Boolean {
        if (SearchKind.otherPlace(query) != null || AddressQuery.parse(query) != null) return false
        val chain = ChainName.typed(query, page)?.takeIf { it.goesOn } ?: return false
        val added = app.vela.core.util.PlaceNames.tokens(query).drop(chain.name.size)
        return added.size <= maxWords(c) && added.none { it in ASKED } && added.any { it !in app.vela.core.util.PlaceNames.GENERIC }
    }

    /** The most words a town may have. Dial `trailingTownWords`, 1 to 4. */
    fun maxWords(c: Calibration = CalibrationStore.latest): Int = c.tune("trailingTownWords", MAX_WORDS.toDouble()).toInt().coerceIn(1, 4)

    /** At this share of page one's names carrying the words, they are part of a name. Dial
     *  `trailingTownNameShare`, 0 to 1 (0 reads every trailing word as part of a name). */
    fun nameShare(c: Calibration = CalibrationStore.latest): Double = c.tune("trailingTownNameShare", NAME_SHARE).coerceIn(0.0, 1.0)

    /** Results whose address is in the town needed. Dial `trailingTownHits`, 1 to 20. */
    fun minHits(c: Calibration = CalibrationStore.latest): Int = c.tune("trailingTownHits", MIN_HITS.toDouble()).toInt().coerceIn(1, 20)

    /** A result in the town this close to the user (or the view) means the user is in it, and the
     *  search stays around them. Dial `trailingTownHereKm`, 0 to 50 (0: never). */
    fun hereKm(c: Calibration = CalibrationStore.latest): Double = c.tune("trailingTownHereKm", HERE_KM).coerceIn(0.0, 50.0)

    /** The town Google answers the lookup with must be this close to a result in it. Dial
     *  `trailingTownKm`, 5 to 300. */
    fun townKm(c: Calibration = CalibrationStore.latest): Double = c.tune("trailingTownKm", TOWN_KM).coerceIn(5.0, 300.0)

    fun split(query: String, page: List<Place>, c: Calibration = CalibrationStore.latest): Split? =
        split(query, page, maxWords(c), nameShare(c), minHits(c))

    /**
     * The longest run of up to [maxWords] trailing words of [query] that is the town of at least
     * [minHits] results of [page] (Google's first page for the whole query), with a word or more
     * before it. Null when fewer than [nameShare] of the page's names leave those words out (they
     * are part of a name), when the query already names its place with "near", "in" or "around",
     * or when it is a house address.
     */
    fun split(query: String, page: List<Place>, maxWords: Int, nameShare: Double, minHits: Int): Split? {
        val q = query.trim()
        if (page.isEmpty() || SearchKind.otherPlace(q) != null || AddressQuery.parse(q) != null) return null
        val words = q.split(SPACE).filter { it.isNotEmpty() }
        val towns = page.map { townOf(it.address) }
        val names = page.map { fold(it.name) }
        for (k in minOf(maxWords, words.size - 1) downTo 1) {
            val tail = words.takeLast(k)
            val key = fold(tail.joinToString(" "))
            if (key.joinToString("").length < MIN_TOWN_CHARS) continue
            val hits = page.indices.filter { towns[it] == key }
            if (hits.size < minHits) continue
            val carried = names.count { it.containsAll(key) }
            if (carried >= nameShare * page.size) return null
            val what = words.dropLast(k).joinToString(" ")
            if (what.length < 2) return null
            val lookup = hits.mapNotNull { townLine(page[it].address) }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
                ?: tail.joinToString(" ")
            return Split(what, tail.joinToString(" "), hits.map { page[it] }, lookup)
        }
        return null
    }

    /** The town of a street address, folded to its words: the part after the street, less any word
     *  with a digit (a postal code). "499 Bay St, San Francisco, CA 94133" is san francisco, "Great
     *  Russell St, London WC1B 3DG, United Kingdom" london. Null for an address of one part. */
    internal fun townOf(address: String?): List<String>? {
        val parts = address?.split(',', '\u060C')?.map { it.trim() } ?: return null
        if (parts.size < 2) return null
        return fold(parts[1]).filter { w -> w.none(Char::isDigit) }.takeIf { it.isNotEmpty() }
    }

    /** The town and the part after it, postal codes dropped, as the address writes them: "Davis, CA"
     *  of "1649 Research Blvd, Davis, CA 95618", "London, United Kingdom" of "Great Russell St,
     *  London WC1B 3DG, United Kingdom". */
    internal fun townLine(address: String?): String? {
        val parts = address?.split(',', '\u060C')?.map { it.trim() } ?: return null
        if (parts.size < 2) return null
        fun plain(part: String) = part.split(SPACE).filter { w -> w.isNotEmpty() && w.none(Char::isDigit) }.joinToString(" ")
        return listOfNotNull(plain(parts[1]), parts.getOrNull(2)?.let(::plain)).filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { null }
    }

    private fun fold(s: String): List<String> = OfflineRank.fold(s).split(NOT_WORD).filter { it.isNotEmpty() }

    /** A tail shorter than this ("ca", "ny") is a region's code more often than a town. */
    private const val MIN_TOWN_CHARS = 3
    /** English words after a name that ask about it, no town: the Open now chip's among them. */
    private val ASKED = setOf("open", "now", "hours", "menu", "me", "nearest", "closest", "nearby")
    private val SPACE = Regex("\\s+")
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
}
