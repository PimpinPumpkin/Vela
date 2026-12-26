package app.vela.core.tiles

import app.vela.core.data.naming.RoadNameTiles
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.tan

/**
 * The road lines of a basemap vector tile that can carry a traffic color, read with the decoder the
 * street names use ([RoadNameTiles.decodeRoads]), and the zoom rules of the traffic lines. Pure JVM.
 * [Line.xy] holds tile fractions 0..1 (y down), `x0 y0 x1 y1 ...`.
 */
object TrafficRoads {
    const val MOTORWAY = 0
    const val TRUNK = 1
    const val PRIMARY = 2
    const val SECONDARY = 3
    const val TERTIARY = 4

    class Line(val rank: Int, val xy: DoubleArray)

    /** Road rank of an OpenMapTiles `transportation` class, or -1 for a road that never carries a traffic color. */
    fun rank(cls: String?): Int = when (cls) {
        "motorway" -> MOTORWAY
        "trunk" -> TRUNK
        "primary" -> PRIMARY
        "secondary" -> SECONDARY
        "tertiary" -> TERTIARY
        else -> -1
    }

    /** Map zoom from which the secondary, tertiary group (the second pair of line layers) is drawn at all. */
    const val MINOR_GROUP_MIN_ZOOM = 13f

    /** True for the first pair of line layers (motorway, trunk, primary); false for secondary and tertiary. */
    fun isMajor(rank: Int): Boolean = rank in MOTORWAY..PRIMARY

    /**
     * The smallest road drawn at map zoom [zoom] (MapLibre units, 512 px tiles): motorways, trunks and
     * primary roads below zoom 13 (no primary below 8.5), secondary roads from 13, tertiary from 14.5.
     * Residential and smaller roads have no rank ([rank] is -1) and never carry a line.
     */
    fun maxRank(zoom: Double): Int = when {
        zoom < 8.5 -> TRUNK
        zoom < 13.0 -> PRIMARY
        zoom < 14.5 -> SECONDARY
        else -> TERTIARY
    }

    /** Line width in dp: 2.5 at zoom 11, 3.5 at 14, 5 at 17, linear between, flat outside. */
    fun lineWidthDp(zoom: Double): Double = when {
        zoom <= 11.0 -> 2.5
        zoom <= 14.0 -> 2.5 + (zoom - 11.0) / 3.0
        zoom < 17.0 -> 3.5 + 1.5 * (zoom - 14.0) / 3.0
        else -> 5.0
    }

    /** The roads of [tile] (gzip or plain, z/x/y as given) up to [maxRank], ramps left out; null for a
     *  tile that does not parse. */
    fun lines(tile: ByteArray, z: Int, x: Int, y: Int, maxRank: Int = TERTIARY): List<Line>? {
        val roads = runCatching { RoadNameTiles.decodeRoads(tile, z, x, y) }.getOrNull() ?: return null
        val n = (1L shl z).toDouble()
        val out = ArrayList<Line>()
        for (road in roads) {
            val r = rank(road.cls)
            if (r < 0 || r > maxRank || road.ramp || road.points.size < 2) continue
            out += Line(r, DoubleArray(road.points.size * 2) {
                val p = road.points[it / 2]
                if (it % 2 == 0) (p.lng + 180.0) / 360.0 * n - x else mercatorY(p.lat) * n - y
            })
        }
        return out
    }

    private fun mercatorY(lat: Double): Double {
        val r = Math.toRadians(lat)
        return (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0
    }
}
