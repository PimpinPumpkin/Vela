package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * The height of a walk or ride along its line, for the chart on the walk and bike panel (the reference
 * draws a small one with the highest and lowest point labeled). Heights come from the keyless open
 * **terrarium** tiles the optional hillshade already uses (AWS Open Data), sampled at one fixed zoom
 * so a route needs only a handful of tiles. This file is the pure part (decode, sampling, tile set,
 * stats); [ElevationLoader] fetches and caches.
 *
 * [meters] is the height at each of [distances] (meters along the route, same length, at least two).
 */
class ElevationProfile(
    val distances: DoubleArray,
    val meters: DoubleArray,
) {
    val minM: Double = meters.min()
    val maxM: Double = meters.max()

    /** Total climb and descent in meters, counting a rise or fall only once it passes [Terrarium.NOISE_M] (tile pixels are ~30 m wide, so a smaller wobble is the data, not a hill). */
    val climbM: Double
    val descentM: Double

    init {
        var up = 0.0
        var down = 0.0
        var anchor = meters[0]
        for (h in meters) {
            val d = h - anchor
            if (d >= Terrarium.NOISE_M) { up += d; anchor = h }
            else if (d <= -Terrarium.NOISE_M) { down -= d; anchor = h }
        }
        climbM = up
        descentM = down
    }
}

object Terrarium {
    /** One zoom for every route: z12 pixels are about 30 m at Davis, finer than the walk line needs. */
    const val ZOOM = 12
    const val TILE_PX = 256
    const val TILE_URL = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png"

    /** Distance between samples and the most samples a route gets. */
    const val SPACING_M = 40.0
    const val MAX_SAMPLES = 200

    /** A rise or fall smaller than this does not count toward climb and descent. */
    const val NOISE_M = 3.0

    data class TileKey(val z: Int, val x: Int, val y: Int) {
        fun url(): String = TILE_URL.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")
    }

    /** Terrarium encoding: (R * 256 + G + B / 256) - 32768 meters. */
    fun decode(r: Int, g: Int, b: Int): Double = (r * 256 + g + b / 256.0) - 32768.0

    /** [p] as a fractional pixel on the whole-world pixel grid at [z] (Web Mercator, 256 px tiles). */
    fun worldPixel(p: LatLng, z: Int = ZOOM): Pair<Double, Double> {
        val n = TILE_PX * (1 shl z).toDouble()
        val lat = Math.toRadians(p.lat.coerceIn(-85.0511, 85.0511))
        val x = (p.lng + 180.0) / 360.0 * n
        val y = (1.0 - ln(tan(lat) + 1.0 / kotlin.math.cos(lat)) / PI) / 2.0 * n
        return x to y
    }

    /** Points every [spacingM] along [line] (stretched so no more than [cap] come out), the ends included, with each one's distance from the start. */
    fun sample(line: List<LatLng>, spacingM: Double = SPACING_M, cap: Int = MAX_SAMPLES): Pair<List<LatLng>, DoubleArray> {
        if (line.size < 2) return line to DoubleArray(line.size)
        val cum = DoubleArray(line.size)
        for (i in 1 until line.size) cum[i] = cum[i - 1] + line[i - 1].distanceTo(line[i])
        val total = cum.last()
        if (total <= 0.0) return line.take(1) to doubleArrayOf(0.0)
        val step = max(spacingM, total / (cap - 1))
        val n = (total / step).toInt() + 1
        val pts = ArrayList<LatLng>(n + 1)
        val ds = ArrayList<Double>(n + 1)
        var seg = 1
        var i = 0
        while (true) {
            // d = i * step, not a running sum, and a sample within a micrometer of the end is the end itself,
            // so rounding never adds a twin of the last point (cap + 1 samples).
            val d = i * step
            if (d >= total - 1e-6) break
            while (seg < line.lastIndex && cum[seg] < d) seg++
            val len = cum[seg] - cum[seg - 1]
            val t = if (len > 0) ((d - cum[seg - 1]) / len).coerceIn(0.0, 1.0) else 0.0
            // The short way round the antimeridian, not through longitude 0.
            var dl = line[seg].lng - line[seg - 1].lng
            if (dl > 180.0) dl -= 360.0 else if (dl < -180.0) dl += 360.0
            var lng = line[seg - 1].lng + dl * t
            if (lng > 180.0) lng -= 360.0 else if (lng < -180.0) lng += 360.0
            pts += LatLng(line[seg - 1].lat + (line[seg].lat - line[seg - 1].lat) * t, lng)
            ds += d
            i++
        }
        pts += line.last()
        ds += total
        return pts to ds.toDoubleArray()
    }

    /** The tiles that hold the pixels (and the neighbor each bilinear read needs) under [points]. */
    fun tilesFor(points: List<LatLng>, z: Int = ZOOM): Set<TileKey> {
        val out = LinkedHashSet<TileKey>()
        for (p in points) {
            val (px, py) = worldPixel(p, z)
            // The same pixels heightAt reads: pixel centers sit at +0.5.
            val x0 = floor(px - 0.5).toInt()
            val y0 = floor(py - 0.5).toInt()
            for (dx in 0..1) for (dy in 0..1) {
                out += TileKey(z, wrapX(x0 + dx, z) / TILE_PX, clampY(y0 + dy, z) / TILE_PX)
            }
        }
        return out
    }

    /** A pixel column wrapped around the world (the antimeridian), a pixel row clamped to its edge (the poles). */
    private fun wrapX(x: Int, z: Int): Int = Math.floorMod(x, TILE_PX * (1 shl z))
    private fun clampY(y: Int, z: Int): Int = y.coerceIn(0, TILE_PX * (1 shl z) - 1)

    /** Height at [p] by bilinear blend of the four pixels around it; [pixel] reads a whole-world pixel's height or null when its tile is missing. */
    fun heightAt(p: LatLng, z: Int = ZOOM, pixel: (Int, Int) -> Double?): Double? {
        val (px, py) = worldPixel(p, z)
        // Pixel centers sit at +0.5, so shift before taking the floor.
        val fx = px - 0.5
        val fy = py - 0.5
        val x0 = floor(fx).toInt()
        val y0 = floor(fy).toInt()
        val tx = fx - x0
        val ty = fy - y0
        val xa = wrapX(x0, z)
        val xb = wrapX(x0 + 1, z)
        val ya = clampY(y0, z)
        val yb = clampY(y0 + 1, z)
        val a = pixel(xa, ya) ?: return null
        val b = pixel(xb, ya) ?: return null
        val c = pixel(xa, yb) ?: return null
        val d = pixel(xb, yb) ?: return null
        return (a * (1 - tx) + b * tx) * (1 - ty) + (c * (1 - tx) + d * tx) * ty
    }

    /** The profile of [line], or null when it is shorter than two samples or any needed height is missing. */
    fun profile(line: List<LatLng>, z: Int = ZOOM, pixel: (Int, Int) -> Double?): ElevationProfile? {
        val (pts, ds) = sample(line)
        if (pts.size < 2) return null
        val hs = DoubleArray(pts.size)
        for (i in pts.indices) hs[i] = heightAt(pts[i], z, pixel) ?: return null
        return ElevationProfile(ds, hs)
    }

    /** "1,093 m" or "3,586 ft" (rounded), per the units setting. */
    fun format(meters: Double, imperial: Boolean): String {
        val v = if (imperial) (meters * 3.28084).roundToInt() else meters.roundToInt()
        return String.format(java.util.Locale.US, "%,d %s", v, if (imperial) "ft" else "m")
    }

    /** The reference's summary line "↑02 m ↓87 m" (whole meters, feet when [imperial]); null when both round to zero, so a flat or noise-only route prints nothing. */
    fun climbLine(climbM: Double, descentM: Double, imperial: Boolean): String? {
        fun whole(m: Double) = if (imperial) (m * 3.28084).roundToInt() else m.roundToInt()
        if (whole(climbM) <= 0 && whole(descentM) <= 0) return null
        return "↑${format(climbM, imperial)} ↓${format(descentM, imperial)}"
    }

    /** Same size, same ends to the meter and the same vertices (a hash of all of them): one cache key for one profile. */
    fun routeKey(line: List<LatLng>): String {
        if (line.isEmpty()) return ""
        val a = line.first()
        val b = line.last()
        fun q(v: Double) = (v * 1e5).roundToInt()
        var h = 1L
        for (p in line) h = (h * 31 + q(p.lat)) * 31 + q(p.lng)
        return "${line.size}:${q(a.lat)},${q(a.lng)}:${q(b.lat)},${q(b.lng)}:${h.toString(16)}"
    }
}
