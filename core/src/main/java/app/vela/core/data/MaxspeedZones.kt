package app.vela.core.data

/**
 * The speed a country's own code stands for in an OSM `maxspeed` tag: "FR:urban" is 50 km/h. Mappers write the code where no number
 * is posted because the law sets the limit: at a town's sign, or outside one.
 *
 * Only codes with one number for every road and every hour of the car's class. Left out, so the sign stays blank: a derestricted
 * German motorway, countries where the number differs by region (Belgium outside towns), by hour (the Dutch motorway) or by season,
 * and any code not listed.
 */
object MaxspeedZones {
    private const val MPH = 1.609344

    /** Town, outside, motorway, in km/h; 0 = not one number. */
    private val TABLE: Map<String, IntArray> = mapOf(
        "AT" to intArrayOf(50, 100, 130), "BE" to intArrayOf(50, 0, 120), "BG" to intArrayOf(50, 90, 0),
        "CH" to intArrayOf(50, 80, 120), "CZ" to intArrayOf(50, 90, 0), "DE" to intArrayOf(50, 100, 0),
        "DK" to intArrayOf(50, 80, 130), "EE" to intArrayOf(50, 90, 0), "ES" to intArrayOf(0, 90, 120),
        "FI" to intArrayOf(50, 80, 0), "FR" to intArrayOf(50, 80, 130), "GR" to intArrayOf(50, 90, 0),
        "HR" to intArrayOf(50, 90, 130), "HU" to intArrayOf(50, 90, 130), "IT" to intArrayOf(50, 90, 130),
        "LT" to intArrayOf(50, 90, 0), "LU" to intArrayOf(50, 90, 130), "LV" to intArrayOf(50, 90, 0),
        "NL" to intArrayOf(50, 80, 0), "NO" to intArrayOf(50, 80, 0), "PL" to intArrayOf(50, 90, 140),
        "PT" to intArrayOf(50, 90, 120), "RO" to intArrayOf(50, 0, 130), "RS" to intArrayOf(50, 80, 130),
        "RU" to intArrayOf(60, 90, 110), "SI" to intArrayOf(50, 90, 130), "SK" to intArrayOf(50, 90, 130),
        "UA" to intArrayOf(50, 90, 130),
    )

    /** Great Britain's codes, in miles an hour. "UK:" is written as well. */
    private val BRITISH = mapOf("nsl_restricted" to 30, "nsl_single" to 60, "nsl_dual" to 70, "motorway" to 70)

    /** The columns of [TABLE]. */
    private val PLACES = mapOf("urban" to 0, "rural" to 1, "motorway" to 2)

    /** [raw], an OSM `maxspeed` value, in km/h when it is a country's code with one number behind it. */
    fun kmh(raw: String?): Double? {
        val (country, place) = raw?.trim()?.split(':')?.takeIf { it.size == 2 } ?: return null
        val code = country.uppercase()
        val at = place.trim().lowercase()
        if (code == "GB" || code == "UK") return BRITISH[at]?.let { it * MPH }
        val column = PLACES[at] ?: return null
        return TABLE[code]?.get(column)?.takeIf { it > 0 }?.toDouble()
    }
}
