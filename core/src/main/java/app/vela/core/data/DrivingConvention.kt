package app.vela.core.data

import app.vela.core.safety.SafetyCountryOutlines

/**
 * Which side of the road traffic keeps, for any position on Earth. The country comes from the world land outlines
 * ([SafetyCountryOutlines.isoAt], Natural Earth admin 0, public domain, with the hand rectangles of the islands); the side from the
 * left-hand set below, everything else is right-hand. A way's own OpenStreetMap `driving_side` tag wins over the country
 * ([isLeft]).
 */
object DrivingConvention {
    /** Code the paint receives for a position in no outline (open sea): measured rules apply, right-hand, white center line. */
    const val UNKNOWN = "XX"

    /** ISO 3166 alpha-2 of every country and territory that drives on the left. */
    val LEFT: Set<String> = setOf(
        "AG", "AI", "AU", "BB", "BD", "BM", "BN", "BS", "BT", "BW", "CC", "CK", "CX", "CY", "DM", "FJ", "FK", "GB", "GD", "GG", "GY",
        "HK", "ID", "IE", "IM", "IN", "JE", "JM", "JP", "KE", "KI", "KN", "KY", "LC", "LK", "LS", "MO", "MS", "MT", "MU", "MV", "MW",
        "MY", "MZ", "NA", "NF", "NP", "NR", "NU", "NZ", "PG", "PK", "PN", "SB", "SC", "SG", "SH", "SR", "SZ", "TC", "TH", "TK", "TL",
        "TO", "TT", "TV", "TZ", "UG", "VC", "VG", "VI", "WS", "ZA", "ZM", "ZW",
    )

    /** The country code at a position, [UNKNOWN] where no outline holds it. Parses the outlines on the first call, so call it off the main thread. */
    fun countryAt(lat: Double, lng: Double): String = SafetyCountryOutlines.isoAt(lat, lng) ?: UNKNOWN

    /** True when traffic keeps left: the way's `driving_side` tag if it says "left" or "right", else the country (null or unknown is right). */
    fun isLeft(country: String?, tags: Map<String, String> = emptyMap()): Boolean =
        when (tags["driving_side"]?.trim()?.lowercase()) {
            "left" -> true
            "right" -> false
            else -> country != null && country.uppercase() in LEFT
        }

    /** The driving side at a position, from the outlines alone. */
    fun isLeftAt(lat: Double, lng: Double): Boolean = isLeft(countryAt(lat, lng))
}
