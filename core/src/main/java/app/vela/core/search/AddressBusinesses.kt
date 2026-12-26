package app.vela.core.search

import app.vela.core.config.CalibrationStore
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.model.fullAddress
import app.vela.core.model.hasHouseNumber
import app.vela.core.util.AddressQuery

/**
 * The businesses that stand at a house address, for the address's own card under Google's heading
 * "At this place" (SPEC 3.2). Neither source costs a request: the rows of the search the card was
 * opened from ([inResults]), and the list Google sends with the address in the reply of the card's
 * details request ([fromReply], read by `SearchParser.atThisPlace`). Dial `addressBusinesses`
 * (1) turns both off.
 */
object AddressBusinesses {
    /** A row with no house number of its own counts within this of the address's point. */
    const val NEAR_M = 60.0

    /** A row that carries the address counts within this of its point: a big lot's pin sits far
     *  from the address, and the same address in another town does not count. */
    const val SAME_ADDRESS_M = 300.0

    /** Rows on the card at most. */
    const val MAX = 6

    fun on(): Boolean = CalibrationStore.latest.tune("addressBusinesses", 1.0) >= 0.5

    /** A business or a landmark: a category other than "Postal code", a rating or a review count. */
    fun isBusiness(p: Place): Boolean =
        (!p.category.isNullOrBlank() && !p.category.equals("Postal code", ignoreCase = true)) || p.rating != null || p.reviewCount != null

    /** [p] is the address's own row. */
    private fun isSelf(address: Place, p: Place): Boolean =
        p.id == address.id || (address.featureId != null && p.featureId == address.featureId)

    /** The house number and street of [address]: its name when that is one ("1451 W Covell Blvd"
     *  from the autocomplete, whose address is only the town), else its address. Null for
     *  anything that is not a house address (a town, a postal code, a business). */
    fun streetLine(address: Place): String? {
        if (isBusiness(address)) return null
        return address.name.takeIf { AddressQuery.parse(it) != null }
            ?: address.address?.substringBefore(',')?.takeIf { AddressQuery.parse(it) != null }
    }

    /**
     * The rows of [rows] that stand at [address]: businesses that carry its house number and
     * street within [SAME_ADDRESS_M], or that have no house number of their own and stand within
     * [NEAR_M]. A business with another house number is never one, however close: the shop
     * across the street is not at this address. Never the address's own row. Null when [address]
     * is not a house address.
     */
    fun inResults(address: Place, rows: List<Place>): List<Place>? {
        val line = streetLine(address) ?: return null
        return rows.filter { r ->
            if (isSelf(address, r) || !isBusiness(r)) return@filter false
            val d = r.location.distanceTo(address.location)
            if (hasHouseNumber(r.address)) d <= SAME_ADDRESS_M && AddressQuery.matches(line, r.name, r.address)
            else d <= NEAR_M
        }.take(MAX)
    }

    /**
     * Google's list ([listed]) from a reply whose address node is [node], when that node is the
     * place the details were asked for: the same feature id ([featureId]), or within [NEAR_M] of
     * [at]. The node is a house address with no business data of its own. Each business takes
     * the node's whole address (`Place.fullAddress`) when it has none; never the address itself.
     * Empty otherwise.
     */
    fun fromReply(featureId: String?, at: LatLng?, node: Place?, listed: List<Place>): List<Place> {
        if (node == null || isBusiness(node) || listed.isEmpty()) return emptyList()
        val same = (featureId != null && node.featureId == featureId) || (at != null && node.location.distanceTo(at) <= NEAR_M)
        if (!same) return emptyList()
        val full = node.fullAddress() ?: node.name
        return listed.filter { p -> isBusiness(p) && !isSelf(node, p) && (featureId == null || p.featureId != featureId) }
            .map { p -> if (p.address.isNullOrBlank()) p.copy(address = full) else p }
            .take(MAX)
    }

    /** [listed] (Google's list) first, then the rows of [shown] that are not in it, at most [MAX].
     *  Two rows are one business with the same feature id, or the same name within 50 m. */
    fun merge(listed: List<Place>, shown: List<Place>): List<Place> {
        fun same(a: Place, b: Place) = (a.featureId != null && a.featureId == b.featureId) ||
            (a.name.equals(b.name, ignoreCase = true) && a.location.distanceTo(b.location) < 50.0)
        val out = listed.toMutableList()
        for (p in shown) if (out.none { same(it, p) }) out += p
        return out.take(MAX)
    }
}
