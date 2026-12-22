package app.vela.core.transit

/** The countries that drive on the left, for the side of the street a bus or tram is drawn on. The country comes from the vehicle's own feed. */
object LeftHandTraffic {
    /** ISO 3166 codes. */
    private val LEFT: Set<String> = setOf(
        "AG", "AI", "AU", "BB", "BD", "BM", "BN", "BS", "BT", "BW", "CC", "CK", "CX", "CY", "DM", "FJ", "FK", "GB", "GD", "GG", "GY",
        "HK", "ID", "IE", "IM", "IN", "JE", "JM", "JP", "KE", "KI", "KN", "KY", "LC", "LK", "LS", "MO", "MS", "MT", "MU", "MV", "MW",
        "MY", "MZ", "NA", "NF", "NP", "NR", "NU", "NZ", "PG", "PK", "PN", "SB", "SC", "SG", "SH", "SR", "SZ", "TC", "TH", "TK", "TL",
        "TO", "TT", "TV", "TZ", "UG", "VC", "VG", "VI", "WS", "ZA", "ZM", "ZW",
    )

    fun inCountry(code: String): Boolean = code.trim().uppercase() in LEFT

    /** By the feed inside a Transitous trip id, whose name starts with its country ("20261128_21:41_gb-..._5001"). */
    fun ofTransitousTrip(tripId: String?): Boolean = tripId?.let { TRIP.find(it) }?.let { inCountry(it.groupValues[1]) } ?: false

    private val TRIP = Regex("^\\d{8}_\\d{1,2}:\\d{2}_([a-zA-Z]{2})-")
}
