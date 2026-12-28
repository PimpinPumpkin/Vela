package app.vela.core.tiles

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.sinh

/** Color of a traffic pixel: [classify] gives 0 (none) to 4 (dark red), the order is also the severity. */
fun interface ColorField {
    /** Class of the traffic raster at world pixel ([x], [y]) of the sampling zoom; 0 where there is none or the tile is missing. */
    fun at(x: Int, y: Int): Int
}

/** One stretch of one color along a road: [lngLat] is `lng0 lat0 lng1 lat1 ...`. */
class TrafficRun(val color: Int, val rank: Int, val lngLat: DoubleArray)

/**
 * Vector traffic from a raster traffic tile: the roads come from the basemap, only the COLOR is read off the raster, sampled
 * along each road at a fixed pixel step and merged into runs. Pure JVM.
 */
object TrafficSampler {
    const val NONE = 0
    const val GREEN = 1
    const val YELLOW = 2
    const val RED = 3
    const val DARK_RED = 4

    /** How far across a road, in meters, the color probe may look for the drawn traffic line ([segments]). */
    const val REACH_M = 28.0

    /** Reference colors (r, g, b) per class 1..4 and the largest accepted distance. */
    class Palette(val rgb: Array<IntArray>, val maxDist: Int)

    /** Google's traffic tiles, measured on the tiles: green 17,225,152, yellow 250,203,67, red 240,78,66. */
    val GOOGLE = Palette(arrayOf(intArrayOf(17, 225, 152), intArrayOf(250, 203, 67), intArrayOf(240, 78, 66), intArrayOf(150, 30, 30)), 110)

    /** Bing's flow tiles, measured on tiles of four US cities; yellow and red are paler or deeper than Google's. */
    val BING = Palette(arrayOf(intArrayOf(0, 200, 104), intArrayOf(250, 230, 100), intArrayOf(230, 10, 30), intArrayOf(140, 0, 20)), 80)

    /** Class 0..4 of one ARGB pixel by nearest reference color; transparent or far from every reference is 0. */
    fun classify(argb: Int, p: Palette = GOOGLE): Int {
        if ((argb ushr 24) < 60) return NONE
        val r = (argb shr 16) and 255; val g = (argb shr 8) and 255; val b = argb and 255
        var best = NONE; var bd = Int.MAX_VALUE
        for (i in p.rgb.indices) {
            val c = p.rgb[i]
            val d = (r - c[0]) * (r - c[0]) + (g - c[1]) * (g - c[1]) + (b - c[2]) * (b - c[2])
            if (d < bd) { bd = d; best = i + 1 }
        }
        return if (bd < p.maxDist * p.maxDist) best else NONE
    }

    /**
     * Severity per sample along one road ([xy] in world pixels), step [step] px apart. Each sample takes the worst class on the
     * line and [offset] px to either side of it (a divided road drawn as one line shows two bands), probed only ACROSS the road so a
     * cross street's color cannot leak in along it. With [nearest] the probe walks outward across the road one pixel at a time to
     * [offset] px and takes the worst class of the first distance that has any color (both sides at that distance): the basemap's
     * centerline lies several pixels off the drawn traffic line (generalized geometry, one line per direction), and a probe fixed
     * at 2 px read "no color" there and landed on a neighbor's pixels at the next sample. A 3-sample median removes single-sample
     * spikes, and the first and last three samples (a junction with a bigger road) copy their neighbor.
     */
    internal fun severities(xy: DoubleArray, field: ColorField, step: Double, offset: Double, out: ArrayList<DoubleArray>, nearest: Boolean = false): IntArray {
        val n = xy.size / 2
        val pts = ArrayList<DoubleArray>() // x, y, nx, ny
        var carry = 0.0
        for (i in 0 until n - 1) {
            val x0 = xy[2 * i]; val y0 = xy[2 * i + 1]; val x1 = xy[2 * i + 2]; val y1 = xy[2 * i + 3]
            val len = hypot(x1 - x0, y1 - y0)
            if (len < 1e-9) continue
            val nx = -(y1 - y0) / len; val ny = (x1 - x0) / len
            var d = carry
            while (d <= len) { pts += doubleArrayOf(x0 + (x1 - x0) * d / len, y0 + (y1 - y0) * d / len, nx, ny); d += step }
            carry = d - len
        }
        if (pts.isEmpty() || (xy.size >= 4 && step - carry > step * 0.4)) {
            val l = n - 1
            pts += doubleArrayOf(xy[2 * l], xy[2 * l + 1], pts.lastOrNull()?.get(2) ?: 0.0, pts.lastOrNull()?.get(3) ?: 1.0)
        }
        val sev = IntArray(pts.size)
        for (i in pts.indices) {
            val p = pts[i]
            var worst = 0
            if (nearest) {
                var d = 0
                while (d <= offset && worst == 0) {
                    worst = maxOf(
                        field.at(Math.round(p[0] + p[2] * d).toInt(), Math.round(p[1] + p[3] * d).toInt()),
                        field.at(Math.round(p[0] - p[2] * d).toInt(), Math.round(p[1] - p[3] * d).toInt()),
                    )
                    d++
                }
            } else for (k in -1..1) {
                val c = field.at(Math.round(p[0] + p[2] * offset * k).toInt(), Math.round(p[1] + p[3] * offset * k).toInt())
                if (c > worst) worst = c
            }
            sev[i] = worst
        }
        val m = sev.size
        if (m >= 3) {
            val med = sev.copyOf()
            for (i in 1 until m - 1) med[i] = median3(sev[i - 1], sev[i], sev[i + 1])
            System.arraycopy(med, 0, sev, 0, m)
        }
        if (m >= 8) { for (i in 0..2) { sev[i] = sev[3]; sev[m - 1 - i] = sev[m - 4] } }
        out.addAll(pts)
        return sev
    }

    private fun median3(a: Int, b: Int, c: Int) = maxOf(minOf(a, b), minOf(maxOf(a, b), c))

    /**
     * Runs of one road: consecutive equal severities merged, "none" runs dropped; a run reaches one sample into the next so stretches join.
     * With [stepM] (meters between samples) and [minRunM] above 0 the samples are first smoothed by [TrafficSmooth.smooth].
     */
    fun runs(
        xy: DoubleArray, field: ColorField, step: Double = 3.0, offset: Double = 2.0, stepM: Double = 0.0, minRunM: Double = 0.0,
        nearest: Boolean = false, fullHold: Boolean = false,
    ): List<Pair<Int, DoubleArray>> {
        val pts = ArrayList<DoubleArray>()
        val sev = TrafficSmooth.smooth(severities(xy, field, step, offset, pts, nearest), stepM, minRunM, fullHold)
        val out = ArrayList<Pair<Int, DoubleArray>>()
        var i = 0
        while (i < sev.size) {
            var j = i
            while (j + 1 < sev.size && sev[j + 1] == sev[i]) j++
            if (sev[i] != NONE) {
                val last = minOf(j + 1, sev.size - 1)
                val a = DoubleArray((last - i + 1) * 2)
                for (k in i..last) { a[2 * (k - i)] = pts[k][0]; a[2 * (k - i) + 1] = pts[k][1] }
                if (a.size >= 4) out += sev[i] to a
            }
            i = j + 1
        }
        return out
    }

    /**
     * Every colored run of the roads in a basemap tile [vector] (z [zg], [tx], [ty]) read against [field], whose pixels are world pixels
     * of tile zoom [zw] (256 px tiles). Roads up to [maxRank]; null when the tile does not parse. [minRunM] above 0 smooths each road
     * ([TrafficSmooth], meters from the tile's latitude); 0 leaves the runs as classified. [chain] joins the tile's ways into roads first
     * ([TrafficChains]), [reachM] above 0 reads the color by the nearest-color probe out to that many meters across the road
     * ([severities]) and holds every run for the full length ([TrafficSmooth.smooth] `fullHold`). With all three off each way is
     * read alone (what `TrafficSamplerTest` compares with).
     */
    fun segments(
        vector: ByteArray, zg: Int, tx: Int, ty: Int, zw: Int, maxRank: Int, field: ColorField, step: Double = 3.0, minRunM: Double = 0.0,
        chain: Boolean = true, reachM: Double = REACH_M,
    ): List<TrafficRun>? {
        val roads = TrafficRoads.lines(vector, zg, tx, ty, maxRank) ?: return null
        val lines = if (chain) TrafficChains.join(roads) else roads
        val scale = (1 shl (zw - zg)).toDouble() * 256.0
        val world = 256.0 * (1L shl zw).toDouble()
        val out = ArrayList<TrafficRun>()
        val lat = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * (ty + 0.5) / (1L shl zg).toDouble()))))
        val mpp = TrafficSmooth.metersPerPixel(zw, lat)
        val stepM = step * mpp
        val reach = if (reachM > 0.0) Math.round(reachM / mpp).toDouble().coerceIn(4.0, 9.0) else 2.0
        for (l in lines) {
            val w = DoubleArray(l.xy.size) { if (it % 2 == 0) (tx + l.xy[it]) * scale else (ty + l.xy[it]) * scale }
            for ((c, a) in runs(w, field, step, reach, stepM, minRunM, reachM > 0.0, reachM > 0.0)) {
                val ll = DoubleArray(a.size)
                for (i in 0 until a.size / 2) {
                    ll[2 * i] = a[2 * i] / world * 360.0 - 180.0
                    ll[2 * i + 1] = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * a[2 * i + 1] / world))))
                }
                out += TrafficRun(c, l.rank, ll)
            }
        }
        return out
    }
}
