package app.vela.core.model

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** What a place's page shows from its record beside [Place]'s own fields. Read by `PlaceRowsParser`, kept in [PlaceRowsStore]. */
data class PlaceRows(
    /** The booking page behind "Find a table". */
    val tableUrl: String? = null,
    /** The address in the place's own script; null when the reply has none. */
    val localAddress: String? = null,
    /** Two-letter country of the place. */
    val country: String? = null,
    val parking: CustomerParking? = null,
    /** A hotel's offered amenities in the reply's order: Google's number for it, and its words. */
    val amenities: List<Pair<Int, String>> = emptyList(),
    /** Google's own words ("LGBTQ+ friendly"). */
    val lgbtqFriendly: String? = null,
    val similarHotels: List<SimilarHotel> = emptyList(),
) {
    /** This reply over an [older] one: a list row carries fewer of them than the focused reply, so nothing known is lost. */
    fun over(older: PlaceRows?): PlaceRows = if (older == null) this else PlaceRows(
        tableUrl ?: older.tableUrl, localAddress ?: older.localAddress, country ?: older.country, parking ?: older.parking,
        amenities.ifEmpty { older.amenities }, lgbtqFriendly ?: older.lgbtqFriendly, similarHotels.ifEmpty { older.similarHotels },
    )
}

/** Parking of the place itself, not the street's: [free] true or false, null when both kinds or neither is named. */
data class CustomerParking(val free: Boolean?)

data class SimilarHotel(
    val featureId: String, val name: String, val location: LatLng, val rating: Double?, val reviewCount: Int?,
    val photoUrl: String?, val line: String?, val price: String?,
)

/** The rows of the places seen in this run, by feature id, and the posting dates of the photos their replies named. Memory only: the next opening asks for the reply again. */
object PlaceRowsStore {
    private const val MAX = 200
    private fun <V> lru(max: Int) = object : LinkedHashMap<String, V>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?) = size > max
    }
    private val rows = lru<PlaceRows>(MAX)
    private val changes = MutableStateFlow(0)

    /** Counts up when something new was learned: a page reads it to look again. */
    val version: StateFlow<Int> = changes

    fun learn(featureId: String, found: PlaceRows) {
        synchronized(rows) {
            val key = featureId.lowercase()
            val old = rows[key]
            val now = found.over(old)
            if (now == old) return
            rows[key] = now
        }
        changes.update { it + 1 }
    }

    fun of(featureId: String?): PlaceRows? = featureId?.let { synchronized(rows) { rows[it.lowercase()] } }
}
