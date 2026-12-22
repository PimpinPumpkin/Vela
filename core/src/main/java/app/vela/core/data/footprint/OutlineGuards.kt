package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import kotlin.math.PI
import kotlin.math.abs

/**
 * Plausibility checks for a city outline before it is drawn or accepted over another source (checked over 843 cities and regions
 * of the world). Pure functions over [RemoteArea] parts; the pick order that uses them lives in
 * [PlaceFootprint.tryAdminSource].
 */
internal object OutlineGuards {
    /** 4 pi area / perimeter^2 of the largest part: 1 for a circle, 0.78 for a square, 0.17 for a 1:16 strip. The thinnest real city
     *  outline of the 672 found in the world check scores 0.045 (George Town); 0.02 is a 1:80 strip. */
    const val MIN_COMPACTNESS = 0.02

    /** A city outline under 0.05 km2 (a 220 m square) is a point mapped as a polygon (Apia, 0.0 km2). */
    const val MIN_CITY_M2 = 5.0e4

    /** People per km2 the area bounds assume, and the floor of the expected area. */
    const val PEOPLE_PER_KM2 = 2500.0
    const val MIN_EXPECTED_KM2 = 10.0

    /** A region-level boundary more than this many times the area the place's population needs is a region, not the city: no outline. */
    const val POPULATION_OVER_FACTOR = 50.0

    /** From this many times the expected area a region-level pick is doubtful: the other sources are asked before it is kept. */
    const val POPULATION_DOUBT_FACTOR = 30.0

    /** A region-level boundary over this is never taken for a city while another source is still to be asked (km2). */
    const val REGION_COMFORT_M2 = 1.0e9

    /** Compactness of the largest outer ring of [parts] (holes ignored); 1.0 when there is no ring to measure. */
    fun compactness(parts: List<RemoteArea>): Double {
        val ring = parts.filter { it.outer.size >= 3 }.maxByOrNull { area(it.outer) }?.outer ?: return 1.0
        val w = ring.map { PlaceFootprint.toWorld(it) }
        val a = abs(PlaceFootprint.signedArea(w))
        var per = 0.0
        for (i in w.indices) {
            val p = w[i]; val q = w[(i + 1) % w.size]
            per += kotlin.math.hypot(p.x - q.x, p.y - q.y)
        }
        return if (per <= 0.0) 0.0 else 4 * PI * a / (per * per)
    }

    private fun area(r: List<LatLng>): Double = abs(PlaceFootprint.signedArea(r.map { PlaceFootprint.toWorld(it) }))

    /** A sliver or a degenerate polygon: drawn as a city outline it would be wrong, so there is no outline. [m2] is the parts' area. */
    fun isDegenerate(parts: List<RemoteArea>, m2: Double): Boolean = m2 < MIN_CITY_M2 || compactness(parts) < MIN_COMPACTNESS

    /** The area (m2) a place of [population] people is expected to cover: 2,500 people per km2, at least 10 km2. */
    fun expectedM2(population: Long): Double = maxOf(MIN_EXPECTED_KM2, population / PEOPLE_PER_KM2) * 1e6

    fun tooBigForPopulation(m2: Double, population: Long?, factor: Double = POPULATION_OVER_FACTOR): Boolean =
        population != null && population > 0 && m2 > factor * expectedM2(population)

    /** A boundary under a thirtieth of the area the population needs is a core district, not the city (Lima's 22 km2 center, 10 million people). */
    fun tooSmallForPopulation(m2: Double, population: Long?): Boolean =
        population != null && population > 0 && m2 < expectedM2(population) / POPULATION_DOUBT_FACTOR

    private val REGIONISH = setOf("state", "province", "region", "county", "state_district", "district", "prefecture", "governorate", "department")

    /** Whether [parts] is a region-level feature: an OSM admin level of 3 to 6, or (with no level) a region word in its type text. */
    fun regionLevel(parts: List<RemoteArea>): Boolean = parts.any { p ->
        val l = p.adminLevel
        if (l != null) l in 3..6
        else p.typeText?.lowercase()?.split(Regex("\\s+"))?.any { it in REGIONISH } == true
    }
}
