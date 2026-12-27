package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import app.vela.core.model.Place
import app.vela.core.model.distanceTo

/**
 * Where an area sheet looks for its hotels and attractions (finding 2): around
 * the AREA's own center, with a window sized from the area's kind, never around
 * the user or the map position. Results outside the area's own box (grown by
 * [BOX_GROWTH]) are dropped: a 60 km-distant landmark must never lead another
 * city's sheet.
 */
object AreaSearchWindow {
    /** How far past the area's box a result may sit before it is dropped. */
    const val BOX_GROWTH = 1.1

    /** Half-height of the search window and the keep box, meters, by area kind. */
    fun radiusMeters(kind: AreaKind): Double = when (kind) {
        AreaKind.NEIGHBORHOOD -> 5_000.0
        AreaKind.CITY -> 30_000.0
        AreaKind.REGION -> 250_000.0
        AreaKind.COUNTRY -> 700_000.0
        AreaKind.CONTINENT -> 2_500_000.0
        AreaKind.OTHER -> 30_000.0
    }

    /** The request window height for [kind] (the search API takes a span). */
    fun spanMeters(kind: AreaKind): Double = radiusMeters(kind) * 2.0

    /** Query for an area's hotels: a city searches plainly at its center; a
     *  region or country names itself so the ranking stays inside it. */
    fun hotelQuery(place: Place, kind: AreaKind): String =
        if (kind == AreaKind.REGION || kind == AreaKind.COUNTRY || kind == AreaKind.CONTINENT) "hotels in ${place.name}" else "hotels"

    /** Query for an area's attractions, same naming rule as [hotelQuery]. */
    fun attractionQuery(place: Place, kind: AreaKind): String =
        if (kind == AreaKind.REGION || kind == AreaKind.COUNTRY || kind == AreaKind.CONTINENT) "tourist attractions in ${place.name}"
        else "tourist attractions"

    /** Keep box around the area center, grown by [BOX_GROWTH]. */
    fun keepBox(center: LatLng, kind: AreaKind): LatLngBounds =
        LatLngBounds.around(center, radiusMeters(kind) * BOX_GROWTH)

    /** True when [p] sits inside the area's own box (a city result 60 km out is dropped). */
    fun inArea(p: Place, center: LatLng, kind: AreaKind): Boolean {
        val box = keepBox(center, kind)
        if (p.location.lat !in box.south..box.north) return false
        // The box edge runs past ±180 near the dateline (Fiji: east 185.27):
        // normalize both edges first, then compare wrapped.
        return lngInBox(p.location.lng, box.west, box.east)
    }

    internal fun lngInBox(lng: Double, west: Double, east: Double): Boolean {
        val w = wrapLng(west)
        val e = wrapLng(east)
        val v = wrapLng(lng)
        return if (w <= e) v in w..e else v >= w || v <= e
    }

    private fun wrapLng(lng: Double): Double {
        var v = (lng + 180.0) % 360.0
        if (v < 0) v += 360.0
        return v - 180.0
    }

    /** The area's own results only, in ranking order. */
    fun filter(places: List<Place>, center: LatLng, kind: AreaKind): List<Place> =
        places.filter { inArea(it, center, kind) }

    /** How far past its country's edge a city's result may sit (the next town over the border a bridge away). */
    const val BORDER_MARGIN_M = 2_000.0

    /**
     * The results an area sheet lists: [filter]'s own box, then only places in the area's country (a search window around Vaduz
     * reaches Switzerland; around a city on a border it reaches the next country), a city or neighborhood keeping those within
     * [BORDER_MARGIN_M] of its center, and never a parking lot. A point in no country outline (open water) is kept.
     */
    fun confine(places: List<Place>, center: LatLng, kind: AreaKind): List<Place> {
        val boxed = filter(places, center, kind).filterNot { isParking(it) }
        if (kind == AreaKind.CONTINENT || kind == AreaKind.OTHER) return boxed
        val iso = app.vela.core.safety.SafetyCountryOutlines.isoAt(center.lat, center.lng) ?: return boxed
        val margin = kind == AreaKind.CITY || kind == AreaKind.NEIGHBORHOOD
        return boxed.filter { p ->
            val at = app.vela.core.safety.SafetyCountryOutlines.isoAt(p.location.lat, p.location.lng)
            at == null || at == iso || (margin && p.location.distanceTo(center) <= BORDER_MARGIN_M)
        }
    }

    /** A parking lot or garage is a place to leave a car, never a hotel or an attraction. */
    fun isParking(p: Place): Boolean = p.category?.let { PARKING.containsMatchIn(it) } == true

    private val PARKING = Regex("parking|car park|parkplatz|parkhaus", RegexOption.IGNORE_CASE)

    /** A country sheet shows "Fan favorite attractions" only when the reply has real crowd favorites:
     *  Iceland, Japan, Nepal, France and Germany list at least five places with 1,000+ reviews;
     *  South Sudan (top 87 reviews) and Chad (top 442), whose Google sheets show no such block, list none. */
    fun favoritesOnly(places: List<Place>, kind: AreaKind): List<Place> =
        if (kind != AreaKind.COUNTRY || places.count { (it.reviewCount ?: 0) >= FAVORITE_REVIEWS } >= FAVORITE_MIN) places else emptyList()

    private const val FAVORITE_REVIEWS = 1000
    private const val FAVORITE_MIN = 3

    /** Great-circle distance, meters (test seam for the box math). */
    fun distanceMeters(a: LatLng, b: LatLng): Double = a.distanceTo(b)
}
