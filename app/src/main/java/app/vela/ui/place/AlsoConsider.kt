package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo

/**
 * "Also consider" on a drive's sheet (SPEC 4.9b): one other way to go, public transport or a walk,
 * where it makes sense beside the car. Only inside the cities listed here, with both ends in the
 * same one. The limits were fitted to 210 observed car trips in 108 places on 2026-12-22. The city
 * list is what was seen there and says nothing about a city that was not tried; one is one entry to
 * add. Pure.
 */
internal object AlsoConsider {
    enum class Mode { TRANSIT, WALK }
    enum class Badge { FASTER, SHORT_WALK, NO_TRANSFERS }

    /** [transit] false: only a walk is suggested there. */
    data class City(val name: String, val center: LatLng, val radiusKm: Double, val transit: Boolean)

    /** Public transport takes less than this many times the drive. */
    private const val TRANSIT_MAX_RATIO = 1.5

    /** The longest walk suggested, and the longest one called short. */
    private const val WALK_MAX_S = 20 * 60.0
    private const val SHORT_WALK_S = 10 * 60.0

    /** Name, city center, reach in km, "w" for a walk only. */
    private const val CITIES =
            "Amsterdam,52.37,4.89,15;Atlanta,33.76,-84.39,15;Auckland,-36.85,174.76,15;Barcelona,41.39,2.17,15;Berlin,52.52,13.40,28;" +
            "Birmingham,52.48,-1.90,15;Bogota,4.61,-74.08,15;Boston,42.36,-71.06,15;Brisbane,-27.47,153.03,15;Brussels,50.85,4.35,15;" +
            "Budapest,47.50,19.05,15;Buenos Aires,-34.60,-58.38,15;Chicago,41.88,-87.63,21;Copenhagen,55.68,12.57,15;" +
            "Dallas,32.78,-96.80,15;Detroit,42.33,-83.05,15;Dublin,53.35,-6.26,15;Edinburgh,55.95,-3.19,15;Edmonton,53.54,-113.49,15;" +
            "Frankfurt,50.11,8.68,15;Glasgow,55.86,-4.25,15;Hamburg,53.55,9.99,15;Helsinki,60.17,24.94,15;Houston,29.76,-95.37,15;" +
            "Istanbul,41.01,28.98,15,w;Kyoto,35.00,135.77,15,w;Lisbon,38.71,-9.14,15;London,51.51,-0.13,25;Los Angeles,34.05,-118.24,35;" +
            "Lyon,45.76,4.84,15;Madrid,40.42,-3.70,15;Manchester,53.48,-2.25,15;Marseille,43.30,5.37,15;Melbourne,-37.81,144.96,15;" +
            "Mexico City,19.43,-99.13,15;Miami,25.77,-80.19,15;Milan,45.46,9.19,15;Montreal,45.50,-73.57,15;Munich,48.14,11.58,15;" +
            "Naples,40.85,14.27,15;New York,40.76,-73.99,20;Osaka,34.70,135.50,15,w;Oslo,59.91,10.75,15;Ottawa,45.42,-75.70,15;" +
            "Paris,48.86,2.34,20;Perth,-31.95,115.86,15;Philadelphia,39.95,-75.17,15;Phoenix,33.45,-112.07,15;Pittsburgh,40.44,-80.00,15;" +
            "Portland,45.52,-122.68,15;Prague,50.08,14.43,15;Rio de Janeiro,-22.91,-43.18,15;Rome,41.90,12.50,26;Rotterdam,51.92,4.48,15;" +
            "San Francisco,37.77,-122.42,20;Santiago,-33.44,-70.65,15;Sao Paulo,-23.56,-46.66,15;Singapore,1.29,103.85,15,w;" +
            "Stockholm,59.33,18.06,15;Sydney,-33.87,151.21,22;Taipei,25.05,121.52,15,w;The Hague,52.08,4.31,15;Tokyo,35.68,139.77,15,w;" +
            "Toronto,43.65,-79.38,15;Turin,45.07,7.69,15;Vancouver,49.28,-123.12,15;Vienna,48.21,16.37,15;Warsaw,52.23,21.01,15;" +
            "Washington DC,38.90,-77.04,15;Zurich,47.38,8.54,15"

    private val cities: List<City> by lazy {
        CITIES.split(';').map { it.split(',') }.map { f -> City(f[0], LatLng(f[1].toDouble(), f[2].toDouble()), f[3].toDouble(), f.getOrNull(4) != "w") }
    }

    /** The city both ends lie in, or null. */
    fun cityOf(origin: LatLng, dest: LatLng): City? =
        cities.firstOrNull { c -> origin.distanceTo(c.center) <= c.radiusKm * 1000 && dest.distanceTo(c.center) <= c.radiusKm * 1000 }

    /** The one suggestion, or null. Times in seconds; an unknown one is never suggested. */
    fun pick(city: City?, driveS: Double, transitS: Double?, walkS: Double?): Mode? {
        if (city == null || driveS <= 0.0) return null
        val walk = walkS != null && walkS <= WALK_MAX_S
        val transit = city.transit && transitS != null && transitS < driveS * TRANSIT_MAX_RATIO && (walkS == null || transitS < walkS)
        return when {
            // Next to a short walk, transit has to beat the car too.
            transit && (!walk || transitS!! < driveS) -> Mode.TRANSIT
            walk -> Mode.WALK
            else -> null
        }
    }

    fun badge(mode: Mode, driveS: Double, seconds: Double, rides: Int?): Badge? = when {
        seconds <= driveS -> Badge.FASTER
        mode == Mode.WALK && seconds <= SHORT_WALK_S -> Badge.SHORT_WALK
        mode == Mode.TRANSIT && rides == 1 -> Badge.NO_TRANSFERS
        else -> null
    }
}
