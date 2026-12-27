package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.model.bearingTo
import app.vela.core.model.distanceTo

/**
 * Policy for the large Street View still shown on address, dropped pin, and transit stop sheets
 * when the place has no gallery photos of its own.
 */
internal object StopStill {
    // Whole words, both kinds: a trail is no rail, a business center no bus, and a gas or police station no stop.
    private val PLACE_WORDS = Regex("""\b(station|stop|terminal|platform|hub)\b""")
    private val RIDE_WORDS = Regex("""\b(transit|transport|transportation|bus|subway|metro|tram|rail|railway|train|ferry)\b""")
    private val BARE_WORDS = setOf("station", "stop", "platform")

    private val AREA_WORDS = setOf(
        "city", "town", "village", "municipality", "county", "province", "state",
        "region", "country", "continent", "neighborhood", "neighbourhood", "suburb",
        "locality", "district", "territory", "island", "ocean", "sea", "political",
        "administrative area", "postal code",
    )

    /** True when [category] describes a transit stop, station, or terminal. */
    fun isTransitCategory(category: String?): Boolean {
        val c = category?.lowercase()?.trim() ?: return false
        return c in BARE_WORDS || (PLACE_WORDS.containsMatchIn(c) && RIDE_WORDS.containsMatchIn(c))
    }

    /** True when [category] names a geographic region where a single street still does not belong. */
    fun isAreaCategory(category: String?): Boolean {
        val c = category?.lowercase()?.trim() ?: return false
        return c in AREA_WORDS
    }

    /**
     * An address, dropped pin, or transit stop without photos gets the large Street View still;
     * never during navigation, never for a saved parking spot, and never for a geographic area.
     */
    fun wanted(category: String?, hasPhotos: Boolean, id: String, navigating: Boolean): Boolean =
        !navigating && !hasPhotos && !id.startsWith("parking:") && !isAreaCategory(category) &&
            (category.isNullOrBlank() || id.startsWith("pin:") || isTransitCategory(category))

    /**
     * Compass heading the still should look toward: the search thumbnail's yaw when its pano id
     * matched, else facing from the panorama toward [target] when more than 3 m apart, else the
     * panorama's own capture heading.
     */
    fun facingDeg(
        panoAt: LatLng,
        panoHeadingDeg: Double,
        target: LatLng,
        hintPanoId: String?,
        resolvedPanoId: String,
        hintYawDeg: Double?,
    ): Double {
        if (hintPanoId != null && hintPanoId == resolvedPanoId && hintYawDeg != null) return hintYawDeg
        return if (panoAt.distanceTo(target) > 3.0) panoAt.bearingTo(target) else panoHeadingDeg
    }
}
