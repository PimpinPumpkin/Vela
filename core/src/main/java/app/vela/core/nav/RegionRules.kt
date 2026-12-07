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

    fun milesByDefault(region: String?): Boolean = region?.uppercase() in MILES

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
