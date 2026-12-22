package app.vela.core.nav

import kotlin.math.abs

/** A road with a posted limit near a car: its [kmh], how far its nearest point is, and which way
 *  that piece of it runs (degrees from north, 0 to 180, since a road runs both ways). */
data class LimitedRoad(val kmh: Double, val distM: Double, val alongDeg: Double?)

/**
 * The limit of the road a car is on, out of the roads near it. Distance alone took the cycleway
 * under a bridge, the ramp that splits off or the cross street at a light: 20 on a freeway.
 */
object RoadLimitPick {
    /** A road turned farther than this from the car's course is not the one it drives on. */
    private const val COURSE_TOL_DEG = 35.0

    /** Below this speed a course is noise, and every road near counts. */
    const val COURSE_MIN_MPS = 2.0

    /** A limit this low beside a faster road that runs the same way is a path, a parking aisle or a
     *  living street: the tiles carry the limit and not the class of the road. */
    private const val SLOW_KMH = 20.0

    /** How much farther than the slow one the faster road may be. */
    private const val SLOW_MARGIN_M = 10.0

    /** Null when every road crosses the course: the sign then keeps the limit it has for a while,
     *  which beats a crossing road's. */
    fun pick(roads: List<LimitedRoad>, courseDeg: Double?, speedMps: Double): Double? {
        val course = courseDeg?.takeIf { speedMps >= COURSE_MIN_MPS }
        val same = if (course == null) roads else roads.filter { it.alongDeg == null || angle(it.alongDeg, course) <= COURSE_TOL_DEG }
        val near = same.minByOrNull { it.distM } ?: return null
        if (near.kmh > SLOW_KMH) return near.kmh
        return same.filter { it.kmh > SLOW_KMH && it.distM <= near.distM + SLOW_MARGIN_M }.minByOrNull { it.distM }?.kmh ?: near.kmh
    }

    /** The angle between two roads, 0 to 90: neither has a front. */
    internal fun angle(a: Double, b: Double): Double {
        val d = abs(((a - b) % 180.0 + 180.0) % 180.0)
        return if (d > 90.0) 180.0 - d else d
    }
}
