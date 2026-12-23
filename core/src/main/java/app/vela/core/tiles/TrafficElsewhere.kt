package app.vela.core.tiles

import app.vela.core.source.SourceHealth
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Traffic pictures for a tile the usual source leaves empty: Amap in China, Yandex in Russia and Kazakhstan (it answers "nothing here" in Turkey, the Emirates
 * and the West). Neither lies on the web's grid: China's positions are moved by its own rule, Yandex draws on the ellipsoid. Checked against
 * OpenStreetMap's roads at z14: best fit 2 px (Beijing) and 4 px (Moscow) from the place computed here.
 */
object TrafficElsewhere {
    class Site(val switch: String, val breaker: SourceHealth.Site, private val url: String, val palette: TrafficSampler.Palette, private val boxes: List<DoubleArray>, private val shift: (Double, Double, Double) -> Pair<Double, Double>) {
        fun tile(z: Int, x: Int, y: Int) = url.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")
        fun covers(lat: Double, lng: Double) = boxes.any { (s, w, n, e) -> lat in s..n && lng in w..e }

        /** World pixel of this site's picture that belongs to the top left corner of web tile [x], [y] at [z] (256 px tiles). */
        fun corner(z: Int, x: Int, y: Int): Pair<Int, Int> {
            val (lat, lng) = middle(z, x, y); val (dx, dy) = shift(lat, lng, 256.0 * (1 shl z))
            return Math.round(x * 256 + dx).toInt() to Math.round(y * 256 + dy).toInt()
        }
    }

    private val SITES = listOf(
        // Hong Kong, Macao and Taiwan keep the web's own grid and are left out.
        Site("amap", SourceHealth.Site.AMAPTRAFFIC, "https://tm.amap.com/trafficengine/mapabc/traffictile?v=1.0&t=1&x={x}&y={y}&z={z}",
            TrafficSampler.Palette(arrayOf(intArrayOf(51, 177, 0), intArrayOf(255, 204, 0), intArrayOf(222, 0, 0), intArrayOf(130, 0, 0)), 80),
            listOf(doubleArrayOf(22.6, 98.0, 41.5, 119.5), doubleArrayOf(25.5, 119.5, 41.5, 122.3), doubleArrayOf(18.0, 108.5, 20.2, 111.1), doubleArrayOf(41.5, 111.8, 48.0, 130.0), doubleArrayOf(29.0, 80.0, 45.0, 98.0))) { lat, lng, world ->
            val (a, b) = china(lat, lng)
            (px(b) - px(lng)) * world to (py(a, 0.0) - py(lat, 0.0)) * world
        },
        Site("yandex", SourceHealth.Site.YANDEXTRAFFIC, "https://core-jams-rdr-cache.maps.yandex.net/1.1/tiles?l=trf&lang=en_US&x={x}&y={y}&z={z}&scale=1",
            TrafficSampler.Palette(arrayOf(intArrayOf(94, 205, 76), intArrayOf(255, 187, 51), intArrayOf(230, 90, 70), intArrayOf(140, 30, 30)), 80),
            listOf(doubleArrayOf(50.0, 27.5, 70.0, 180.0), doubleArrayOf(43.0, 36.5, 50.0, 48.0), doubleArrayOf(40.5, 50.0, 50.0, 87.3))) { lat, _, world -> 0.0 to (py(lat, 0.0818191908426) - py(lat, 0.0)) * world },
    )

    fun siteFor(z: Int, x: Int, y: Int): Site? = middle(z, x, y).let { (lat, lng) -> SITES.firstOrNull { it.covers(lat, lng) } }

    private fun middle(z: Int, x: Int, y: Int): Pair<Double, Double> = Math.toDegrees(atan(sinh(PI * (1 - 2 * (y + 0.5) / (1 shl z))))) to (x + 0.5) / (1 shl z) * 360 - 180

    private fun px(lng: Double) = (lng + 180) / 360

    /** Mercator from the top, 0 to 1; [e] = eccentricity, 0 for the web's sphere. */
    private fun py(lat: Double, e: Double): Double {
        val s = sin(Math.toRadians(lat))
        return (1 - ln(tan(PI / 4 + Math.toRadians(lat) / 2) * ((1 - e * s) / (1 + e * s)).pow(e / 2)) / PI) / 2
    }

    /** A position as Chinese maps write it (the published GCJ-02 formula). */
    internal fun china(lat: Double, lng: Double): Pair<Double, Double> {
        val x = lng - 105; val y = lat - 35; val ee = 0.00669342162296594323; val a = 6378245.0
        fun wave(v: Double) = (20 * sin(6 * v * PI) + 20 * sin(2 * v * PI)) * 2 / 3
        val north = -100 + 2 * x + 3 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x)) + wave(x) + (20 * sin(y * PI) + 40 * sin(y / 3 * PI)) * 2 / 3 + (160 * sin(y / 12 * PI) + 320 * sin(y * PI / 30)) * 2 / 3
        val east = 300 + x + 2 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x)) + wave(x) + (20 * sin(x * PI) + 40 * sin(x / 3 * PI)) * 2 / 3 + (150 * sin(x / 12 * PI) + 300 * sin(x / 30 * PI)) * 2 / 3
        val r = Math.toRadians(lat); val m = 1 - ee * sin(r) * sin(r); val q = sqrt(m)
        return lat + north * 180 / (a * (1 - ee) / (m * q) * PI) to lng + east * 180 / (a / q * cos(r) * PI)
    }
}
