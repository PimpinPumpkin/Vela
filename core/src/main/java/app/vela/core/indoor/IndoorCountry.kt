package app.vela.core.indoor

/**
 * The country of a venue, only as far as the floor labels need it ([IndoorLevelNames]): "US" and "CA" count the
 * ground floor as 1, so an OSM `level=0` is labeled "1". Everything else answers null, which keeps the OSM numbers.
 *
 * Coarse on purpose: boxes plus the 49th parallel / Great Lakes border and the
 * Mexican border as a polyline; a venue within a few km of a border can read as the neighbor.
 */
object IndoorCountry {
    /** The Mexican border west to east as (lng, lat); south of it is Mexico, not the US. */
    private val MEXICO_BORDER = listOf(
        -117.12 to 32.53, -114.72 to 32.72, -111.07 to 31.33, -108.21 to 31.33, -106.53 to 31.78,
        -104.50 to 29.60, -103.10 to 29.00, -101.40 to 29.77, -100.30 to 28.30, -99.50 to 27.50, -97.15 to 25.95,
    )

    private fun mexicoBorderLat(lng: Double): Double? {
        if (lng < MEXICO_BORDER.first().first || lng > MEXICO_BORDER.last().first) return null
        for (i in 1 until MEXICO_BORDER.size) {
            val (x1, y1) = MEXICO_BORDER[i - 1]
            val (x2, y2) = MEXICO_BORDER[i]
            if (lng in x1..x2) return y1 + (y2 - y1) * (lng - x1) / (x2 - x1)
        }
        return null
    }

    /** "US", "CA", or null when the point is elsewhere (or too close to call). */
    fun of(lat: Double, lng: Double): String? {
        if (lat in 18.0..23.0 && lng in -161.0..-154.0) return "US" // Hawaii
        if (lat in 51.0..72.0 && lng in -170.0..-130.0) return "US" // Alaska
        if (lat in 50.0..84.0 && lng in -141.0..-52.0) return "CA" // northern Canada
        if (lat in 43.0..61.0 && lng in -66.5..-52.0) return "CA" // Atlantic Canada (mainland US ends near -67)
        if (lat in 24.0..50.0 && lng in -126.0..-66.0) {
            if (lng >= -67.0) return "CA" // the Maritimes (Maine sits west of -67)
            val mex = mexicoBorderLat(lng)
            if (mex != null && lat < mex) return null // Mexico
            if (lng < -97.2 && lat < 31.0 && mex == null) return null // west of the polyline's ends: Baja and the Gulf coast
            val border = if (lng < -95.0) 49.0 else 43.0 // 49th parallel in the west, the Great Lakes in the east
            return if (lat >= border) "CA" else "US"
        }
        return null
    }
}
