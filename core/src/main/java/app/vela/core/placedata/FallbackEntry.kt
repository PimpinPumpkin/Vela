package app.vela.core.placedata

import app.vela.core.model.Place

/**
 * Which place sheets ask the other sources (SPEC 5.9) when the place is not, or not yet, a Google listing, and how the answer is
 * shown. Every way a place page opens reaches the fallback: a search row and a resolved map tap through the details load, and a map
 * tap that stays on Vela's own data (No Google, the tapped-place lookup off, or Google had no match) or a Recents entry the
 * re-search did not find through [subject].
 */
object FallbackEntry {
    /** The kind asked with for a Recents or saved row of Vela's open data, whose stored entry keeps no category. Never shown. */
    const val OPEN_DATA_KIND = "Place"

    /**
     * The place to ask Apple and Bing about, or null when it is not a business: a dropped pin, a transit stop (its board is its
     * page), or a place-name label. A place that already passes [FallbackGate] goes as is; a basemap tap goes with its tile kind
     * ([kindHint]: "shop", "grocery"); an open-data row (id `overture:`, which also carries the AllThePlaces and OSM rows) with
     * [OPEN_DATA_KIND]. The kind only lets the gate pass: the sheet keeps its own category and takes Apple's or Bing's.
     */
    fun subject(place: Place, kindHint: String? = null, transit: Boolean = false): Place? {
        if (transit || place.id.startsWith("pin:") || place.name.isBlank()) return null
        if (FallbackGate.allowed(offline = false, lowData = false, place = place)) return place
        val kind = kindHint?.trim()?.takeIf { it.isNotEmpty() && !FallbackGate.isAreaKind(it) }
            ?: OPEN_DATA_KIND.takeIf { place.id.startsWith("overture:") }
            ?: return null
        return place.copy(category = kind).takeIf { FallbackGate.allowed(offline = false, lowData = false, place = it) }
    }

    /**
     * Whether Apple's and Bing's photos and review snippets stand in for Google's gallery and review feed: Google is off, or the
     * place is not a Google listing (no feature id and no place id, as a Vela-data place Google did not match), so neither will come.
     */
    fun standsIn(googleOff: Boolean, place: Place): Boolean =
        googleOff || (place.featureId.isNullOrBlank() && place.placeId.isNullOrBlank())
}
