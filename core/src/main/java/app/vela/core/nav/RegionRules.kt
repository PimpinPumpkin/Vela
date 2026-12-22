package app.vela.core.nav

/**
 * The rules that follow the phone's region (its `Locale` country, read from the system's own
 * locale): the default units and the look of the speed-limit sign. The app knows no country for
 * the road it is on, so the region stands in for where the phone is driven (SPEC 10.2, the speed
 * box).
 */
object RegionRules {
    /** Regions whose roads are signed in miles: "Use miles" is on by default there. */
    val MILES: Set<String> = setOf("US", "GB", "LR", "MM")

    /** Regions whose speed-limit sign is the white rectangle with "SPEED LIMIT" over the number:
     *  the US and its territories. The UK signs miles in a red ring, as the rest of the world
     *  signs kilometers. */
    val SPEED_LIMIT_RECTANGLE: Set<String> = setOf("US", "PR", "GU", "VI", "AS", "MP", "UM")

    /** Regions whose traffic keeps left. */
    val KEEPS_LEFT: Set<String> = setOf(
        "AG", "AI", "AU", "BB", "BD", "BM", "BN", "BS", "BT", "BW", "CC", "CK", "CX", "CY", "DM", "FJ", "FK", "GB", "GD", "GG", "GY", "HK", "ID", "IE",
        "IM", "IN", "JE", "JM", "JP", "KE", "KI", "KN", "KY", "LC", "LK", "LS", "MO", "MS", "MT", "MU", "MV", "MW", "MY", "MZ", "NA", "NF", "NP", "NR",
        "NU", "NZ", "PG", "PK", "PN", "SB", "SC", "SG", "SH", "SR", "SZ", "TC", "TH", "TK", "TL", "TO", "TT", "TV", "TZ", "UG", "VC", "VG", "VI", "WS",
        "ZA", "ZM", "ZW",
    )

    /** Whether traffic keeps left where the phone's region is; a roundabout of the route says it better ([LaneSources.fill]). */
    fun keepsLeft(): Boolean = phone?.uppercase() in KEEPS_LEFT

    fun milesByDefault(region: String?): Boolean = region?.uppercase() in MILES

    /** The phone's region, mirrored from the app's `Units.region` at launch. */
    @Volatile var phone: String? = null

    /**
     * Whether distances and guidance follow the UK: the phone's region is the UK and the switch
     * `ukEnglish` is on. A short distance in miles is in yards (spoken, on the turn card and in
     * the car), the quarter is "a quarter of a mile", and a numbered exit is said as its junction
     * ("At junction 9, take the exit"), as the UK signs them and as Google's UK steps say it
     * (SPEC 4.6, Guidance).
     */
    fun ukEnglish(): Boolean =
        phone?.uppercase() == "GB" && app.vela.core.config.CalibrationStore.latest.tune("ukEnglish", 1.0) >= 0.5

    /**
     * Whether the speed box draws the limit as the American rectangle ([SPEED_LIMIT_RECTANGLE]),
     * else the red ring. With no region, or with the switch `speedSignByRegion` off, the units
     * decide, as they did before: the rectangle with miles.
     */
    fun rectangleSpeedSign(region: String?, imperial: Boolean): Boolean {
        val r = region?.uppercase()?.takeIf { it.length == 2 }
        if (r == null || app.vela.core.config.CalibrationStore.latest.tune("speedSignByRegion", 1.0) < 0.5) return imperial
        return r in SPEED_LIMIT_RECTANGLE
    }
}
