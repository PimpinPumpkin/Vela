package app.vela.core.search

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.data.OfflineRank
import app.vela.core.util.PlaceNames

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

    /** Whether a search shows its first page while the pages after it are fetched. Dial
     *  `earlySearch`, 0 waits for all of them. */
    fun early(c: Calibration = CalibrationStore.latest): Boolean = c.tune("earlySearch", 1.0) >= 0.5

    /**
     * Whether [query] asks for a kind of place by its words alone, before any result is back: a
     * category word ([OfflineRank.isCategoryQuery], "restaurants", "gas station") or words that
     * only describe a business ([QueryNameFilter.isKindOfPlace], "coffee", "thai food", "ice
     * cream"), also before "near|in|around <place>" ("pizza near sacramento"). These are the
     * searches that Settings > Search "Open now on by default" starts with Open now on (#1027).
     * Not a name ("Olive Garden", "cafe de flore"), a town, anything with a digit (an address, a
     * store number, "Pho 99"), nor words that only name an area or a street ("Union Square",
     * "North Beach", "Park Avenue").
     */
    fun isKindQuery(query: String): Boolean {
        val q = query.trim()
        val what = OTHER_PLACE.matchEntire(q)?.groupValues?.get(1)?.trim() ?: q
        if (what.length < 2 || what.any { it.isDigit() }) return false
        val words = PlaceNames.tokens(what)
        if (words.isEmpty() || words.all { it in AREA_WORDS || it.removeSuffix("s") in AREA_WORDS }) return false
        return OfflineRank.isCategoryQuery(what) || QueryNameFilter.isKindOfPlace(what, emptyList())
    }

    /** [query] with Google's "open now" words ([phrase]) after what is wanted, so the place of a
     *  "near" search is still looked up alone: "pizza open now near sacramento". */
    fun withOpenNow(query: String, phrase: String): String {
        val q = query.trim()
        val end = OTHER_PLACE.matchEntire(q)?.groups?.get(1)?.range?.last ?: return "$q $phrase"
        return q.substring(0, end + 1) + " " + phrase + q.substring(end + 1)
    }

    /** Words that describe a business and also name areas and streets ([PlaceNames.GENERIC] holds
     *  them for names like "Bay Area Pizza"). A query made only of these is a place's name. */
    internal val AREA_WORDS = setOf(
        "north", "south", "east", "west", "central", "downtown", "uptown", "midtown", "metro", "city",
        "county", "district", "state", "national", "union", "park", "square", "plaza", "commons",
        "garden", "gardens", "grove", "village", "heights", "hills", "valley", "lake", "river", "bay",
        "harbor", "beach", "coast", "mountain", "creek", "oaks", "pines", "meadow", "meadows", "springs",
        "falls", "point", "landing", "junction", "crossing", "station", "terminal", "street", "avenue",
        "boulevard", "road", "lane", "court", "way", "highway", "parkway", "terrace", "alley", "route",
        "and", "of", "at", "on",
    )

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
