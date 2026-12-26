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
 * A chain's branches near the view ahead of its far ones in the autocomplete's place rows (SPEC
 * 5.6, Suggestions and addresses). When the window holds fewer branches than Google's place rows,
 * Google fills the rest from around the requesting address, ahead of the nearest branch, and that
 * address can be a VPN's or a carrier gateway's, far from the phone.
 *
 * Every place row carries its location. A chain is a name two or more rows carry. Its rows
 * (that name, or the name with only describing words added: "Starbucks" and "Starbucks Coffee
 * Company") are put near first within the slots they hold, in Google's order within the near and
 * the far ones. Rows of other names, and the query rows, never move, so a far city typed by name
 * ("san francisco" from Davis) stays ahead of a nearer business that shares its words.
 */
object SuggestNearFirst {
    const val NEAR_KM = 80.0
    const val NEAR_SPANS = 1.0

    /** The rule. Dial `suggestNearFirst`, 0 turns it off. */
    fun on(c: Calibration = CalibrationStore.latest): Boolean = c.tune("suggestNearFirst", 1.0) >= 0.5

    /** A row this close to the view's center is near. Dial `suggestNearKm`, 10 to 1000. */
    fun nearKm(c: Calibration = CalibrationStore.latest): Double = c.tune("suggestNearKm", NEAR_KM).coerceIn(10.0, 1000.0)

    /** ...or within this many window heights, when that is more. Dial `suggestNearSpans`, 0 to 5. */
    fun nearSpans(c: Calibration = CalibrationStore.latest): Double = c.tune("suggestNearSpans", NEAR_SPANS).coerceIn(0.0, 5.0)

    /** How far from the view's center a row is near, for a window [spanM] tall. */
    fun radiusM(spanM: Double, c: Calibration = CalibrationStore.latest): Double = maxOf(nearKm(c) * 1000.0, spanM * nearSpans(c))

    /**
     * [rows] in the order the suggestions show them. Unchanged when the query names its place
     * ("<what> near <town>", an address, or a trailing town that is the town of a row's address:
     * [TrailingTown]), since its far rows are then the ones asked for.
     */
    fun order(query: String, rows: List<Place>, at: LatLng, radiusM: Double, c: Calibration = CalibrationStore.latest): List<Place> {
        if (rows.size < 2) return rows
        val near = rows.map { it.location.distanceTo(at) <= radiusM }
        if (near.all { it } || near.none { it }) return rows
        if (SearchKind.otherPlace(query) != null || AddressQuery.parse(query) != null) return rows
        if (TrailingTown.split(query, rows, c) != null) return rows
        val keys = rows.map { PlaceNames.normalized(it.name) }
        val chains = keys.filter { it.isNotEmpty() }.groupingBy { it }.eachCount().filterValues { it >= 2 }.keys
        if (chains.isEmpty()) return rows
        val chainOf = rows.indices.map { i -> chains.firstOrNull { ch -> keys[i] == ch || sameChain(keys[i], ch) } }
        val out = rows.toMutableList()
        for (ch in chains) {
            val slots = rows.indices.filter { chainOf[it] == ch }
            val moved = slots.filter { near[it] } + slots.filterNot { near[it] }
            slots.forEachIndexed { i, s -> out[s] = rows[moved[i]] }
        }
        return out
    }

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
