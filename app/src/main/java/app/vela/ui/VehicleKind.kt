package app.vela.ui

/** What kind of vehicle a feed says it is; what it is drawn as and which street or track it keeps to follow from it. */
internal object VehicleKind {
    const val BUS = 0
    const val LRV = 1
    const val METRO = 2
    const val RAIL = 3
    const val TRAM = 4
    const val FERRY = 5
    /** Light rail of four cars instead of three. */
    const val LRV4 = 6

    /** The kind for a GTFS route type, basic (0 to 12) or extended (100 to 1700); [lightRailCars] is how long the agency's light rail trains are. */
    fun kindOfRouteType(type: Int, lightRailCars: Int = 3): Int = when {
        type == 0 || type in 900..999 -> if (lightRailCars >= 4) LRV4 else LRV
        type == 1 || type in 400..499 -> METRO
        type == 2 || type in 100..199 -> RAIL
        type == 4 || type in 1000..1099 || type == 1200 -> FERRY
        type == 5 || type == 6 || type == 7 || type == 12 || type in 1300..1499 -> TRAM
        else -> BUS
    }

    /** The kind for a Transitous (MOTIS) mode name. */
    fun kindOfMode(mode: String): Int = when (mode) {
        "TRAM", "CABLE_CAR", "FUNICULAR", "AERIAL_LIFT", "MONORAIL" -> TRAM
        "SUBWAY", "METRO" -> METRO
        "RAIL", "REGIONAL_RAIL", "REGIONAL_FAST_RAIL", "LONG_DISTANCE", "HIGHSPEED_RAIL", "NIGHT_RAIL", "SUBURBAN" -> RAIL
        "FERRY" -> FERRY
        else -> BUS
    }
}
