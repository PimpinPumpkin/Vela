package app.vela.core.search

import app.vela.core.data.OfflineRank

/**
 * Was a search for a NAME ("Safeway", "Panera") or for a KIND of place ("food", "pharmacy")?
 * The map keeps a close view on one hit for a name and on three for a kind (issue #647).
 *
 * A name is a query that is not a known category word and that most of the results are called:
 * a search for a chain comes back as a list of that chain, a search for a kind as a list of
 * differently named places.
 */
object SearchKind {
    private const val NAMED_SHARE = 0.6

    /** A chain's list: [CHAIN_MIN] or more results carry the same name. */
    fun isChain(resultNames: List<String>): Boolean =
        resultNames.groupingBy { app.vela.core.util.PlaceNames.normalized(it) }.eachCount().values.maxOrNull()?.let { it >= CHAIN_MIN } == true

    /**
     * Whether a search keeps Google's order: a name ("cafe de flore", "olive garden sacramento"),
     * not a kind of place ("pizza", "nearest gas station") and not a chain's list ("starbucks"),
     * which are shown nearest first. Google's site keeps its own order for a name.
     */
    fun keepsGoogleOrder(query: String, firstPage: List<app.vela.core.model.Place>): Boolean =
        !OfflineRank.isCategoryQuery(query.trim()) && !QueryNameFilter.isKindOfPlace(query, firstPage) && !isChain(firstPage.map { it.name })

    private const val CHAIN_MIN = 3

    /**
     * "pizza near sacramento", "coffee in davis", "tacos around 95616": what is wanted and the place
     * named, or null. English words only. The caller still has to find that the place is a town or
     * an address, since a name can hold the same words ("Jack in the Box").
     */
    fun otherPlace(query: String): Pair<String, String>? {
        val m = OTHER_PLACE.matchEntire(query.trim()) ?: return null
        val what = m.groupValues[1].trim()
        val place = m.groupValues[2].trim()
        if (what.length < 2 || place.length < 2 || place.lowercase() in HERE) return null
        return what to place
    }

    private val OTHER_PLACE = Regex("""(.+?)\s+(?:near|in|around)\s+(.+)""", RegexOption.IGNORE_CASE)
    private val HERE = setOf("me", "here", "my location", "you", "the area", "my area")

    fun isName(query: String, resultNames: List<String>): Boolean {
        val q = query.trim().lowercase()
        if (q.length < 2 || resultNames.isEmpty()) return false
        if (OfflineRank.isCategoryQuery(q)) return false
        val words = q.split(Regex("\\s+")).filter { it.length >= 2 }
        if (words.isEmpty()) return false
        val named = resultNames.count { n -> val l = n.lowercase(); words.all { l.contains(it) } }
        return named >= resultNames.size * NAMED_SHARE
    }
}
