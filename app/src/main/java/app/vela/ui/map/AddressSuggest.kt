package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.util.AddressQuery

/**
 * A typed house address in the autocomplete. Google's keyless autocomplete ranks a street address
 * by its words and hardly by the view: a Davis house typed with its town over Davis listed houses
 * in another state's town of a similar name, and with "CA" added one in Canada, while the search
 * endpoint (what Enter asks) found the house a kilometer away. When none of the autocomplete's
 * rows is the typed address near the view ([missing]), the view model asks the search endpoint
 * once and its rows that are the address near the view ([hits]) lead the list.
 */
internal object AddressSuggest {
    /** True when [term] is a house address and no row of [rows] is it within [nearM] of [near]. */
    fun missing(term: String, near: LatLng?, rows: List<Place>, nearM: Double): Boolean {
        if (near == null || AddressQuery.parse(term) == null) return false
        return rows.none { it.location.distanceTo(near) <= nearM && AddressQuery.matches(term, it.name, it.address) }
    }

    /** The rows of [found] that are the typed address within [nearM] of [near], best match of the
     *  whole street first ([AddressQuery.score]), then nearest; at most [max]. */
    fun hits(term: String, near: LatLng?, found: List<Place>, nearM: Double, max: Int = 3): List<Place> {
        if (near == null) return emptyList()
        return found
            .filter { it.location.distanceTo(near) <= nearM && AddressQuery.matches(term, it.name, it.address) }
            .sortedWith(compareByDescending<Place> { AddressQuery.score(term, it.name, it.address) }.thenBy { it.location.distanceTo(near) })
            .take(max)
    }
}
