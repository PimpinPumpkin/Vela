package app.vela.ui.map

import app.vela.core.data.LowDataMode
import app.vela.core.gtiles.GCrossings
import app.vela.core.gtiles.GTileKey
import app.vela.core.model.LatLng
import kotlin.math.cos

/**
 * Which part of the street paint a drive has: one square of the road at a time, its middle [LEAD_M] ahead of the car. The first is made while
 * the route is still being looked at, so Start finds it ready, and each next one while the road ahead is still in the last. The streets come
 * from the squares kept on the phone ([StreetPaintFeed]).
 */
internal object DrivePaint {
    /** Half a square's side, degrees of latitude: 1.1 km. */
    private const val HALF_DEG = 0.010
    /** The square's middle lies this far ahead of the car. */
    const val LEAD_M = 600.0
    /** The road up to here must be in the square, as far as the drive's tilted view reaches. */
    const val NEED_M = 700.0
    private const val EDGE_DEG = 0.001

    /** The south, west, north, east of the square around [center]: as wide as it is high in meters at every latitude. */
    fun boxAround(center: LatLng): DoubleArray {
        val w = HALF_DEG / cos(Math.toRadians(center.lat)).coerceAtLeast(0.2)
        return doubleArrayOf(center.lat - HALF_DEG, center.lng - w, center.lat + HALF_DEG, center.lng + w)
    }

    /** True while [box] holds the car and, a little in from its edge, the road [ahead]. */
    fun holds(box: DoubleArray?, car: LatLng, ahead: LatLng): Boolean {
        if (box == null) return false
        fun inside(p: LatLng, m: Double) = p.lat in (box[0] + m)..(box[2] - m) && p.lng in (box[1] + m)..(box[3] - m)
        return inside(car, 0.0) && inside(ahead, EDGE_DEG)
    }

    /** How far past [LEAD_M] the next squares are asked for early, and how far one request then reaches: 4 requests for a 10 km drive. */
    private const val SOON_M = 800.0
    private const val REACH_M = 4000.0
    /** The boxes on the way there lie this close, so a diagonal road leaves no corner for a request of its own. */
    private const val STEP_M = 200.0

    /** The box after this one on the road, and the ones after it ([at]: the road's point so many meters ahead); none under Low data. */
    fun ahead(at: (Double) -> LatLng): Pair<List<DoubleArray>, List<DoubleArray>> {
        if (LowDataMode.enabled) return emptyList<DoubleArray>() to emptyList()
        val later = generateSequence(SOON_M + STEP_M) { it + STEP_M }.takeWhile { it <= REACH_M }.map { boxAround(at(LEAD_M + it)) }.toList()
        return listOf(boxAround(at(LEAD_M + SOON_M))) to later
    }

    /** Google's street tiles under the next [ROAD_M] of the road ([at]) and [BESIDE_M] beside it, the nearest first: they hold the crosswalks
     *  OpenStreetMap does not map. */
    fun streetTiles(at: (Double) -> LatLng): List<GTileKey> = generateSequence(0.0) { it + ROAD_STEP_M }.takeWhile { it <= ROAD_M }.flatMap { m ->
        val p = at(m)
        val up = BESIDE_M / 111_320.0; val side = up / cos(Math.toRadians(p.lat)).coerceAtLeast(0.1)
        val b = GoogleAreasPlan.Box(GoogleAreasPlan.worldX(p.lng - side), GoogleAreasPlan.worldY(p.lat + up), GoogleAreasPlan.worldX(p.lng + side), GoogleAreasPlan.worldY(p.lat - up))
        GoogleAreasPlan.cover(b, GCrossings.TILES).asSequence()
    }.distinct().take(ROAD_TILES).toList()
    private const val ROAD_M = 3000.0
    private const val ROAD_STEP_M = 60.0
    private const val BESIDE_M = 20.0
    private const val ROAD_TILES = 40

    /** Has the paint of [box] made while the route is looked at; the drive finds it as its feed's last one. Ends when it is whole, or after a minute. */
    suspend fun warm(feed: StreetPaintFeed, box: DoubleArray) {
        kotlinx.coroutines.withTimeoutOrNull(60_000L) {
            while (true) {
                val n = feed.arrivals
                val s = feed.step(box)
                if (s != null && s.box === box && s.missing == 0) break
                feed.await(n, 2_000L)
            }
        }
    }
}
