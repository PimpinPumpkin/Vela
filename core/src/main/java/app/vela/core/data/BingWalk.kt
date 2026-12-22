package app.vela.core.data

import app.vela.core.model.StreetViewLink
import app.vela.core.model.bearingTo
import app.vela.core.model.distanceTo
import kotlin.math.abs

/**
 * The arrows of a Bing picture, from every picture listed around it (SPEC 10.7). The list names only
 * some neighbors, so the arrows come from where the pictures stand:
 *
 *  - forward and back: the nearest picture within [CONE_DEG] of the way the car drove, and of the
 *    reverse, from the same drive when there is one, so a street driven twice does not mix years;
 *  - side streets: up to [MAX_SIDE_ARMS] pictures at least [SIDE_MIN_DEG] off the street, within
 *    [SIDE_MAX_M], one on each side first, at least [SIDE_SEPARATION_DEG] apart.
 *
 * A picture closer than [MIN_STEP_M] (the same stop twice) or farther than [MAX_STEP_M] gets none.
 */
object BingWalk {
    const val CONE_DEG = 45.0
    const val SIDE_MIN_DEG = 55.0
    const val SIDE_SEPARATION_DEG = 45.0
    const val MIN_STEP_M = 3.5
    const val MAX_STEP_M = 45.0
    const val SIDE_MAX_M = 25.0
    const val MAX_SIDE_ARMS = 2
    const val SAME_DRIVE_MS = 36L * 3600 * 1000

    private class Row(val to: BingStreetside.Bubble, val dist: Double, val bearing: Double)

    /** The arrows out of [from]: forward, back, then the side ones. [nearby] may hold [from] itself. */
    fun links(from: BingStreetside.Bubble, nearby: List<BingStreetside.Bubble>): List<StreetViewLink> {
        val rows = nearby.filter { it.id != from.id }
            .map { Row(it, from.at.distanceTo(it.at), from.at.bearingTo(it.at)) }
            .filter { it.dist in MIN_STEP_M..MAX_STEP_M }
        val drive = rows.filter { sameDrive(from, it.to) }
        fun along(axis: Double): Row? =
            drive.filter { off(it.bearing, axis) <= CONE_DEG }.minByOrNull { it.dist }
                ?: rows.filter { off(it.bearing, axis) <= CONE_DEG }.minByOrNull { it.dist }
        val heading = from.headingDeg
        val picked = listOfNotNull(along(heading), along((heading + 180.0) % 360.0))
        val side = ArrayList<Row>()
        val across = rows.filter {
            it.dist <= SIDE_MAX_M && minOf(off(it.bearing, heading), off(it.bearing, (heading + 180.0) % 360.0)) >= SIDE_MIN_DEG
        }.sortedBy { it.dist }
        // One each side first, so two pictures on one side cannot hide the street opposite.
        for (left in listOf(true, false)) across.firstOrNull { ((it.bearing - heading).mod(360.0) > 180.0) == left }?.let(side::add)
        for (r in across) {
            if (side.size >= MAX_SIDE_ARMS) break
            if (r !in side && side.none { off(it.bearing, r.bearing) < SIDE_SEPARATION_DEG }) side.add(r)
        }
        return (picked + side).map { StreetViewLink(BingStreetside.id(it.to), it.to.at.lat, it.to.at.lng, it.bearing, it.dist) }
    }

    /** Degrees between two compass directions, 0 to 180. */
    private fun off(a: Double, b: Double): Double = abs((a - b + 540.0).mod(360.0) - 180.0)

    private fun sameDrive(a: BingStreetside.Bubble, b: BingStreetside.Bubble): Boolean {
        val x = a.takenMs ?: return true
        val y = b.takenMs ?: return false
        return abs(x - y) <= SAME_DRIVE_MS
    }
}
