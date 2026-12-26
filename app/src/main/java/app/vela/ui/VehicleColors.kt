package app.vela.ui

/** The color a vehicle is drawn in: its route's own, else one for its kind. */
internal object VehicleColors {
    internal const val BUS_COLOR = "#1A73E8"
    internal const val UNKNOWN_COLOR = "#5F6368"
    internal const val TEAL_COLOR = "#12B5A5"
    internal const val PURPLE_COLOR = "#7E57C2"
    internal const val FERRY_COLOR = "#0097A7"

    internal val RAIL_MODES = setOf(
        "TRAM", "METRO", "SUBWAY", "RAIL", "REGIONAL_RAIL", "REGIONAL_FAST_RAIL",
        "LONG_DISTANCE", "HIGHSPEED_RAIL", "NIGHT_RAIL", "SUBURBAN", "FUNICULAR",
        "CABLE_CAR", "AERIAL_LIFT", "TRANSIT",
    )
    internal val TEAL_MODES = setOf("TRAM", "METRO", "SUBWAY", "FUNICULAR", "CABLE_CAR", "AERIAL_LIFT")
    internal val PURPLE_MODES = setOf(
        "RAIL", "REGIONAL_RAIL", "REGIONAL_FAST_RAIL", "LONG_DISTANCE",
        "HIGHSPEED_RAIL", "NIGHT_RAIL", "SUBURBAN", "TRANSIT",
    )
    internal val BUS_MODES = setOf("BUS", "COACH", "ODM", "FLEX")

    /** Route color from the wire ("ff0000" or "#ff0000") as "#rrggbb", or null when absent. */
    internal fun normColor(c: String): String? {
        val h = c.trim().removePrefix("#")
        return if (h.length == 6 && h.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) "#${h.lowercase(java.util.Locale.US)}" else null
    }

    /** Fallback dot color per Transitous mode when the route sends none. */
    internal fun modeColor(mode: String): String = when {
        mode in TEAL_MODES -> TEAL_COLOR
        mode in PURPLE_MODES -> PURPLE_COLOR
        mode == "FERRY" -> FERRY_COLOR
        mode in BUS_MODES || mode.isEmpty() -> BUS_COLOR
        else -> UNKNOWN_COLOR
    }

    /** A route_color the map can use: `#rrggbb`, and not so light it vanishes against the white outline (agencies often send FFFFFF for "none"). */
    internal fun routeColor(raw: String): String? {
        val c = normColor(raw) ?: return null
        return if (VehicleShapes.luma(c) > 235.0) null else c
    }

    /** The color a vehicle of GTFS route [type] gets when its route sends none: tram and metro teal, rail purple, ferry, else bus blue. */
    internal fun modeDefaultColor(type: Int): String = when (type) {
        0, 1, 5, 6, 7, 12, 900 -> TEAL_COLOR
        2 -> PURPLE_COLOR
        4 -> FERRY_COLOR
        in 100..199 -> PURPLE_COLOR
        in 400..499 -> TEAL_COLOR
        in 1000..1299 -> FERRY_COLOR
        else -> BUS_COLOR
    }
}
