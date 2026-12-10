package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo

/**
 * Which results the camera frames after a search or when a list opens (SPEC 5.6, issue #1030).
 *
 * A search ([search]) is framed around the area searched. A chain searched from one city lists
 * its branches in other cities too, after the near ones, and a rule centered on the results
 * themselves moved with them once the far branches were half the list.
 *
 * - The anchor is the user's fix when it is inside the view searched, else the view's center.
 * - Every result within the near reach of the anchor is framed: [NEAR_M] or half the view's
 *   height, whichever is more.
 * - With none there (a search answered somewhere else, such as a city named in the query), the
 *   result nearest the anchor is framed.
 * - A result within [LINK_M] of a framed one is framed too, so a city's results are framed whole
 *   and a branch in the next metro or a stray match is not.
 *
 * A list is not searched from anywhere: it is framed by its own middle ([list]).
 */
internal object ResultsFit {
    /** Results this close to the anchor are near, however close in the view is. */
    const val NEAR_M = 40_000.0

    /** A result this close to a framed one is framed too. */
    const val LINK_M = 25_000.0

    /** The results among [pts] that a search's camera frames, for a search made over the view
     *  [south], [west], [north], [east] with the user at [me] (null without a fix). */
    fun search(pts: List<LatLng>, me: LatLng?, south: Double, west: Double, north: Double, east: Double): List<LatLng> {
        if (pts.size <= 1) return pts
        val center = LatLng((south + north) / 2, midLng(west, east))
        val anchor = me?.takeIf { it.lat in south..north && inLng(it.lng, west, east) } ?: center
        val reach = maxOf(NEAR_M, LatLng(south, west).distanceTo(LatLng(north, west)) / 2)
        val dist = pts.map { it.distanceTo(anchor) }
        val framed = BooleanArray(pts.size) { dist[it] <= reach }
        if (framed.none { it }) framed[pts.indices.minBy { dist[it] }] = true
        var grew = true
        while (grew) {
            grew = false
            for (i in pts.indices) {
                if (framed[i]) continue
                if (pts.indices.any { j -> framed[j] && pts[i].distanceTo(pts[j]) <= LINK_M }) {
                    framed[i] = true
                    grew = true
                }
            }
        }
        return pts.filterIndexed { i, _ -> framed[i] }
    }

    /** The places of a list that its camera frames: centered on the median point, leaving out
     *  any farther than 4 times the median distance from it, and never closer than [NEAR_M]. */
    fun list(pts: List<LatLng>): List<LatLng> {
        if (pts.size <= 1) return pts
        val med = LatLng(pts.map { it.lat }.sorted()[pts.size / 2], pts.map { it.lng }.sorted()[pts.size / 2])
        val dists = pts.map { it.distanceTo(med) }.sorted()
        val cutoff = maxOf(dists[dists.size / 2] * 4, NEAR_M)
        return pts.filter { it.distanceTo(med) <= cutoff }
    }

    /** Whether [lng] is inside [west]..[east], which may cross the antimeridian. */
    private fun inLng(lng: Double, west: Double, east: Double): Boolean =
        if (west <= east) lng in west..east else lng >= west || lng <= east

    private fun midLng(west: Double, east: Double): Double {
        if (west <= east) return (west + east) / 2
        val m = (west + east + 360.0) / 2
        return if (m > 180.0) m - 360.0 else m
    }
}
