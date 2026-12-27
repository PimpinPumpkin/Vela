package app.vela.core.search

import app.vela.core.data.OfflineAddressStore
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.util.AddressQuery

/**
 * Where the addresses from the phone's own data go in a search that was answered online (SPEC 5.6).
 * They lead for a typed house number. Text with a street word and no house number may be a place's
 * name ("16th St Mission station"), and the store drops words until a street matches, so there they
 * are listed after the answer, and only when the whole text names their street.
 */
object OwnAddresses {
    data class Rows(val lead: List<Place>, val after: List<Place>)

    /** [own] rows for [query] around [near], beside the [answered] ones. A row farther than [maxKm]
     *  stays only when it is an exact house that no answered row is. */
    fun around(query: String, own: List<Place>, answered: List<Place>, near: LatLng?, maxKm: Double = OfflineFar.MAX_KM): Rows {
        fun close(p: Place) = near == null || maxKm <= 0.0 || p.location.distanceTo(near) <= maxKm * 1000.0
        if (AddressQuery.parse(query) != null) {
            val answeredIt = answered.any { AddressQuery.matches(query, it.name, it.address) }
            return Rows(own.filter { close(it) || (!answeredIt && !OfflineAddressStore.isApproximate(it)) }, emptyList())
        }
        if (answered.any { namesStreet(query, it.name) }) return Rows(emptyList(), emptyList())
        return Rows(emptyList(), own.filter { close(it) && namesStreet(query, AddressQuery.splitAddress(it.name)?.second ?: it.name) })
    }

    private fun namesStreet(query: String, street: String): Boolean =
        OfflineAddressStore.isStreet(street, OfflineAddressStore.normalizeStreet(query.substringBefore(',')).split(' ').filter { it.isNotEmpty() })
}
