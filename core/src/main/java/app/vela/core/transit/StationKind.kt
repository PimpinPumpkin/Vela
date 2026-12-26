package app.vela.core.transit

/**
 * Whether Google types a listing as a transit station, decided by its own type token
 * (`SearchResult.TYPE_*`, the reply's `[1][88][1]`) and not by words in a category label.
 * The token is the same in every language; a category such as "Transportation service" or
 * "Railroad company" carries station-like words and is not a station.
 */
object StationKind {
    /** The tokens Google's replies carry for a place with departures (read off saved replies, 2026-11-30). */
    private val STATION_TYPES = setOf(
        "SearchResult.TYPE_TRANSIT_STATION",
        "SearchResult.TYPE_TRAIN_STATION",
        "SearchResult.TYPE_SUBWAY_STATION",
        "SearchResult.TYPE_TRAMWAY_STATION",
        "SearchResult.TYPE_BUS_STATION",
    )

    fun isStationType(googleType: String?): Boolean = googleType != null && googleType in STATION_TYPES

    /** A station when Google's type says so, else when the category label does ([byCategory], the localized word gate). */
    fun isStation(googleType: String?, category: String?, byCategory: (String) -> Boolean): Boolean =
        isStationType(googleType) || (!category.isNullOrBlank() && byCategory(category))
}
