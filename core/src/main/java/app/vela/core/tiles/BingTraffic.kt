package app.vela.core.tiles

/**
 * Bing's traffic flow tiles: keyless transparent PNGs, one color per stretch of road, no incident
 * signs. The Traffic layer reads them instead of Google's while "Use Vela without Google" is on.
 * The hosts are compiled in; the path is the calibration's `bingTrafficPath`, so a pushed settings
 * file can follow a changed address but not name another host.
 */
object BingTraffic {
    /** `{quadkey}` is filled by MapLibre in the picture layer and by [url] for the lines. */
    const val DEFAULT_PATH = "/comp/ch/{quadkey}?it=Z,TF&n=z"

    /** Bing serves pictures to this zoom; closer in the last one is enlarged. */
    const val MAX_ZOOM = 19

    /** The same tile on each of the four hosts, for a raster source. */
    fun templates(path: String): List<String> = (0..3).map { "https://t$it-traffic.tiles.virtualearth.net$path" }

    fun url(path: String, z: Int, x: Int, y: Int): String = templates(path)[(x + y) and 3].replace("{quadkey}", quadkey(x, y, z))

    /** Bing's name for tile [x], [y] at zoom [z]: one digit 0 to 3 per zoom level. */
    fun quadkey(x: Int, y: Int, z: Int): String = buildString(z) {
        for (i in z - 1 downTo 0) append('0' + ((x shr i) and 1) + 2 * ((y shr i) and 1))
    }

    /** A pushed path that can stand in for [DEFAULT_PATH]: a path on the host, with its placeholder. */
    fun usablePath(s: String): Boolean = s.startsWith("/") && !s.startsWith("//") && "{quadkey}" in s
}
