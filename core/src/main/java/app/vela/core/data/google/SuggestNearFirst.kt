package app.vela.core.data.google

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.search.SearchKind
import app.vela.core.search.TrailingTown
import app.vela.core.util.AddressQuery
import app.vela.core.util.PlaceNames

/**
 * A chain's branches in the autocomplete's place rows, nearest first and the far ones last (SPEC
 * 5.6, Suggestions and addresses). Google lists a chain's four rows in no order of distance:
 * "starbucks" from midtown Sacramento answered branches at 22, 19, 1.5 and 0.8 km. When the window
 * holds fewer branches than the rows, Google fills the rest from around the requesting address,
 * ahead of the nearest branch, and that address can be a VPN's or a carrier gateway's.
 *
 * Every place row carries its location. A chain is a name two or more rows carry. Its rows
 * (that name, or the name with only describing words added: "Starbucks" and "Starbucks Coffee
 * Company", the typed name itself: "Bank of America" and "Bank of America Financial Center", or
 * a branch named for its town: "McDonalds South Davis")
 * trade places within the slots they hold: the near ones by distance, then the far ones in
 * Google's order, since two far towns of one name are ranked by which is meant ("paris"). Rows on
 * one site ([SITE_M]) keep Google's order, so a store stays ahead of its own pharmacy. Rows of
 * other names, and the query rows, never move, so a far city typed by name ("san francisco" from
 * Davis) stays ahead of a nearer business that shares its words.
 *
 * One kind of other name does move: a far place named for the chain being typed. "bank of america"
 * from midtown Sacramento led with Bank of America Stadium, across the country, and "chase" from
 * Davis with Chase Center, 103 km off, over the bank 0.1 km away. Google marks a chain's own row,
 * so a landmark with no chain ("golden gate") is left alone ([namesakesLast]).
 */
object SuggestNearFirst {
    const val NEAR_KM = 80.0
    const val NEAR_SPANS = 1.0

    /** Rows this close together are one site: a store and the pharmacy in it, a station's entrances. */
    const val SITE_M = 300.0

    /** The rule. Dial `suggestNearFirst`, 0 turns it off. */
    fun on(c: Calibration = CalibrationStore.latest): Boolean = c.tune("suggestNearFirst", 1.0) >= 0.5

    /** The near rows go by distance. Dial `suggestNearest`, 0 keeps Google's order among them. */
    fun nearest(c: Calibration = CalibrationStore.latest): Boolean = c.tune("suggestNearest", 1.0) >= 0.5

    /** A far place named for the typed chain goes below its near branches. Dial `suggestNamesake`, 0 turns it off. */
    fun namesake(c: Calibration = CalibrationStore.latest): Boolean = c.tune("suggestNamesake", 1.0) >= 0.5

    /** A row this close to the view's center is near. Dial `suggestNearKm`, 10 to 1000. */
    fun nearKm(c: Calibration = CalibrationStore.latest): Double = c.tune("suggestNearKm", NEAR_KM).coerceIn(10.0, 1000.0)

    /** ...or within this many window heights, when that is more. Dial `suggestNearSpans`, 0 to 5. */
    fun nearSpans(c: Calibration = CalibrationStore.latest): Double = c.tune("suggestNearSpans", NEAR_SPANS).coerceIn(0.0, 5.0)

    /** How far from the view's center a row is near, for a window [spanM] tall. */
    fun radiusM(spanM: Double, c: Calibration = CalibrationStore.latest): Double = maxOf(nearKm(c) * 1000.0, spanM * nearSpans(c))

    /**
     * [rows] in the order the suggestions show them. Unchanged when the query names its place
     * ("<what> near <town>", an address, or a trailing town that is the town of a row's address:
     * [TrailingTown]), since its far rows are then the ones asked for. [marked] are the names the
     * reply marks as a chain's ([SuggestParser.Result.chains]).
     */
    fun order(
        query: String,
        rows: List<Place>,
        at: LatLng,
        radiusM: Double,
        c: Calibration = CalibrationStore.latest,
        marked: List<String> = emptyList(),
    ): List<Place> {
        if (rows.size < 2) return rows
        val near = rows.map { it.location.distanceTo(at) <= radiusM }
        val byDistance = nearest(c)
        if (near.none { it } || (near.all { it } && !byDistance)) return rows
        if (SearchKind.otherPlace(query) != null || AddressQuery.parse(query) != null) return rows
        if (TrailingTown.split(query, rows, c) != null) return rows
        val typed = PlaceNames.normalized(query)
        val sorted = branchesFirst(typed, rows, near, byDistance, at)
        return if (namesake(c)) namesakesLast(typed, sorted, marked) { it.location.distanceTo(at) <= radiusM } else sorted
    }

    /** Each chain's rows, a name two or more [rows] carry, near ones first in the slots they hold. */
    private fun branchesFirst(typed: String, rows: List<Place>, near: List<Boolean>, byDistance: Boolean, at: LatLng): List<Place> {
        val keys = rows.map { PlaceNames.normalized(it.name) }
        val chains = keys.filter { it.isNotEmpty() }.groupingBy { it }.eachCount().filterValues { it >= 2 }.keys
        if (chains.isEmpty()) return rows
        val chainOf = rows.indices.map { i ->
            chains.firstOrNull { ch ->
                keys[i] == ch || sameChain(keys[i], ch) ||
                    (byDistance && (keys[i] == typed && ch.startsWith("$typed ") || namedForTown(keys[i], ch, rows[i].address)))
            }
        }
        val out = rows.toMutableList()
        for (ch in chains) {
            val slots = rows.indices.filter { chainOf[it] == ch }
            val close = slots.filter { near[it] }
            val moved = (if (byDistance) nearestFirst(close, rows, at) else close) + slots.filterNot { near[it] }
            slots.forEachIndexed { i, s -> out[s] = rows[moved[i]] }
        }
        return out
    }

    /**
     * The rows that carry a [marked] chain's name, near ones first in the slots they hold: a State
     * Farm agent down the street, then State Farm Stadium. Only while the typed text is the start of that name, so "bank of america st" is back to the stadium. The
     * typed text is the name too when the chain's adds only describing words ("chase" and "Chase
     * Bank"). A town keeps its slot.
     */
    private fun namesakesLast(typed: String, rows: List<Place>, marked: List<String>, near: (Place) -> Boolean): List<Place> {
        if (typed.length < NAMESAKE_MIN) return rows
        val named = marked.map { PlaceNames.normalized(it) }.filter { it.startsWith(typed) }
        val names = named + listOfNotNull(typed.takeIf { t -> named.any { it.startsWith("$t ") && sameChain(it, t) } })
        val slots = rows.indices.filter { i ->
            val key = " ${PlaceNames.normalized(rows[i].name)} "
            !isArea(rows[i].address) && names.any { " $it " in key }
        }
        val (close, far) = slots.partition { near(rows[it]) }
        if (close.isEmpty() || far.isEmpty()) return rows
        val out = rows.toMutableList()
        (close + far).forEachIndexed { i, from -> out[slots[i]] = rows[from] }
        return out
    }

    /** Fewer typed letters than this start too many names to say which chain is meant. */
    private const val NAMESAKE_MIN = 3

    /** The rows [of] by the distance of the site each is on, Google's order kept within a site. A
     *  town or an area (its line under the name is only a state or a country) keeps its place. */
    private fun nearestFirst(of: List<Int>, rows: List<Place>, at: LatLng): List<Int> {
        val movable = of.filterNot { isArea(rows[it].address) }
        val sites = ArrayList<MutableList<Int>>()
        for (i in movable) {
            val site = sites.firstOrNull { rows[it.first()].location.distanceTo(rows[i].location) <= SITE_M }
            if (site != null) site.add(i) else sites.add(mutableListOf(i))
        }
        val sorted = sites.sortedBy { s -> s.minOf { rows[it].location.distanceTo(at) } }.flatten().iterator()
        return of.map { if (it in movable) sorted.next() else it }
    }

    /** "CA", "CA, USA", "UK": no street and no town. A row with no line at all may be a business. */
    private fun isArea(address: String?): Boolean {
        val parts = address?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: return false
        return parts.size == 1 || (parts.size == 2 && parts[0].length <= 3 && parts[0].all { it.isUpperCase() })
    }

    /** [name] is the chain's name with the town of its own address added ("McDonalds South Davis",
     *  on Chiles Road, Davis), and besides it only a direction. */
    private fun namedForTown(name: String, chain: String, address: String?): Boolean {
        if (!name.startsWith("$chain ")) return false
        val parts = address?.split(',')?.map { PlaceNames.normalized(it) }?.filter { it.isNotEmpty() } ?: return false
        val added = name.removePrefix("$chain ")
        // After the street: the street's own name is no town.
        return parts.drop(1).any { town ->
            " $added ".contains(" $town ") &&
                " $added ".replace(" $town ", " ").split(' ').all { it.isEmpty() || it in DIRECTIONS }
        }
    }

    private val DIRECTIONS = setOf("north", "south", "east", "west", "central", "downtown", "midtown", "uptown")

    /** [name] is the chain's name with only describing words added, none of which names an area or
     *  a street ("Starbucks Plaza" is not a branch of "Starbucks"). Both are normalized. */
    private fun sameChain(name: String, chain: String): Boolean {
        val m = PlaceNames.match(name, chain)
        if (name.isEmpty() || (m != PlaceNames.Match.EXACT && m != PlaceNames.Match.VARIANT)) return false
        val a = name.split(' ').toSet()
        val b = chain.split(' ').toSet()
        return ((a - b) + (b - a)).none { it in SearchKind.AREA_WORDS || it.removeSuffix("s") in SearchKind.AREA_WORDS }
    }
}
