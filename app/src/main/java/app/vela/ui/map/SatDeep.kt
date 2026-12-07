package app.vela.ui.map

import app.vela.core.model.LatLng
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/**
 * Satellite imagery past where Esri's own tiles stop (issues #244 and #1018), as
 * [MapUiState.satDeep]: 0 none known, 20 to 22 Esri's deepest native level where it goes past the
 * base's z19, and -17 to -19 Google's imagery past Esri's deepest level (17 to 19).
 *
 * Past its deepest level Esri does not answer 404: it serves a gray "Map data not yet available"
 * tile. Rural imagery often ends at 17 or 18. MapLibre draws a 256 px raster source at level
 * round(zoom + 1), so the base asks for level T+1 from zoom T-0.5, and the cover has to be opaque
 * by then.
 */
internal object SatDeep {
    /** The base imagery source's max zoom (`ensureSatellite`). */
    const val BASE_MAX = 19

    /** Where the cross-fade over Esri's own deeper tiles runs (a different capture program). */
    const val DEEP_FADE_FROM = 18.6f
    const val DEEP_FADE_TO = 19.6f

    /** [MapUiState.satDeep] for Esri's deepest native level [top] at the view. */
    fun of(top: Int): Int = if (top > BASE_MAX) top else -top.coerceIn(17, BASE_MAX)

    /** What the map draws over the base for [satDeep]. With Google off, a Google cover becomes
     *  Esri's own deepest level stretched, or nothing at 19, where the base stretches its own. */
    fun forStyle(satDeep: Int, googleFree: Boolean): Int = when {
        satDeep >= 0 || !googleFree -> satDeep
        -satDeep < BASE_MAX -> -satDeep
        else -> 0
    }

    /** The zoom the cover for [deep] (a [forStyle] value, not 0) starts to show, and the zoom it
     *  is opaque by. Esri's own last level stretched is the base's pixels, so it shows at once. */
    fun fade(deep: Int): Pair<Float, Float> = when {
        deep < 0 && -deep >= BASE_MAX -> DEEP_FADE_FROM to DEEP_FADE_TO
        deep < 0 -> (-deep - 1.4f) to (-deep - 0.5f)
        deep < BASE_MAX -> (deep - 0.6f) to (deep - 0.6f)
        else -> DEEP_FADE_FROM to DEEP_FADE_TO
    }

    /** How far past each side of the view a probe looks, as a share of the view's size: the
     *  answer is reused while the view stays inside that box. */
    const val PROBE_PAD = 0.5

    /** The zoom band a probe answers for: whole zoom levels from 15 to 18. Zooming in past 16, 17
     *  or 18 asks again over the smaller view. */
    fun band(zoom: Double): Int = floor(zoom).toInt().coerceIn(15, 18)

    /** The box a probe of the view [south], [west], [north], [east] answers for, as south, west,
     *  north, east: the view and [PROBE_PAD] of it on each side. */
    fun probeBox(south: Double, west: Double, north: Double, east: Double): DoubleArray {
        val padLat = (north - south) * PROBE_PAD
        val padLng = (east - west) * PROBE_PAD
        return doubleArrayOf(south - padLat, west - padLng, north + padLat, east + padLng)
    }

    /** The points a probe asks about: the center and the four corners of [box]. */
    fun samples(box: DoubleArray): List<LatLng> = listOf(
        LatLng((box[0] + box[2]) / 2, (box[1] + box[3]) / 2),
        LatLng(box[0], box[1]), LatLng(box[2], box[1]), LatLng(box[2], box[3]), LatLng(box[0], box[3]),
    )

    /** Whether a probe over [box] in [band] still answers for the view [south], [west], [north],
     *  [east] at [zoom]: the view is inside the box and the zoom has not passed into a deeper band. */
    fun serves(box: DoubleArray, band: Int, south: Double, west: Double, north: Double, east: Double, zoom: Double): Boolean =
        band(zoom) <= band && south >= box[0] && west >= box[1] && north <= box[2] && east <= box[3]

    /** The tile of Esri's grid (web mercator, x and y) at [level] that holds [lat], [lng]. */
    fun tile(lat: Double, lng: Double, level: Int): Pair<Int, Int> {
        val n = 1 shl level
        val x = ((lng + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
        val latRad = Math.toRadians(lat)
        val y = ((1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n).toInt().coerceIn(0, n - 1)
        return x to y
    }

    /**
     * Esri's deepest level that has imagery at every one of [points], 17 to 22: 19 is asked at
     * every point, then 20, 21 and 22 while every point has the level before. Where a point lacks
     * 19, 18 is asked at those points only, and 17 is taken when one of them lacks 18. A level's
     * tiles are asked together, each tile once. [exists] answers one tile of Esri's availability
     * index and throws when it cannot tell.
     */
    suspend fun shallowest(points: List<LatLng>, exists: suspend (level: Int, x: Int, y: Int) -> Boolean): Int = coroutineScope {
        suspend fun lacking(level: Int, at: List<LatLng>): List<LatLng> {
            val tiles = at.map { tile(it.lat, it.lng, level) }
            val has = tiles.distinct().map { t -> async { t to exists(level, t.first, t.second) } }.awaitAll().toMap()
            return at.filterIndexed { i, _ -> has[tiles[i]] != true }
        }
        val no19 = lacking(19, points)
        if (no19.isEmpty()) {
            var top = 19
            for (level in 20..22) {
                if (lacking(level, points).isNotEmpty()) break
                top = level
            }
            top
        } else if (lacking(18, no19).isEmpty()) 18 else 17
    }
}
