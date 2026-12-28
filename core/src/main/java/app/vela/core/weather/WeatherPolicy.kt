package app.vela.core.weather

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo

/** The rules of the weather on the map (SPEC 4.9c), with no Android in them. `MapWeather` asks and `WeatherChip` draws. */
object WeatherPolicy {
    /** The weather of one area is asked for again after this long. */
    const val TTL_MS = 20 * 60 * 1000L

    /** And at once when the map is this far from where it was asked for: another town has other weather. */
    const val MOVE_M = 8_000.0

    private const val BACKOFF_BASE_MS = 30_000L
    private const val BACKOFF_MAX_MS = 10 * 60 * 1000L

    /** Open-Meteo's own pick, asked when a regional model has no data at the spot. */
    const val FALLBACK_MODEL = "best_match"

    /** While a new area's weather cannot be had, the last one's stays only within [MOVE_M] of it. */
    fun chipStale(distanceM: Double): Boolean = distanceM >= MOVE_M

    /** The forecast model asked at a place, the one whose current temperature came closest there. The regions are boxes, Canada its border. */
    fun modelForLocation(lat: Double, lng: Double): String = when {
        isCanada(lat, lng) -> "cma_grapes_global"
        lat in 24.0..72.0 && lng in -180.0..-66.0 -> "ncep_nbm_conus"
        lat in 35.0..72.0 && lng in -25.0..45.0 -> "metno_seamless"
        lat in -11.0..55.0 && lng in 60.0..150.0 -> "gfs_seamless"
        lat in -50.0..-10.0 && lng in 110.0..180.0 -> "gem_seamless"
        else -> FALLBACK_MODEL
    }

    /** In Canada, by a border drawn to about 10 km that keeps to the middle of the rivers, so Detroit and Windsor are told apart. */
    fun isCanada(lat: Double, lng: Double): Boolean {
        var hit = false
        val n = RING.size / 2
        var j = n - 1
        for (i in 0 until n) {
            val yi = RING[2 * i]; val xi = RING[2 * i + 1]
            val yj = RING[2 * j]; val xj = RING[2 * j + 1]
            if ((yi > lat) != (yj > lat)) {
                val x = (xj - xi) * (lat - yi) / (yj - yi) + xi
                if (lng < x) hit = !hit
            }
            j = i
        }
        return hit
    }

    /** The border as lat,lng pairs, west to east along the south, then back around the north. */
    private val RING = doubleArrayOf(
        48.28, -124.70, 48.28, -123.25, 48.70, -122.95, // Juan de Fuca, Haro Strait
        49.00, -123.00, 49.00, -95.15, 49.35, -95.15, // 49th parallel, NW Angle jog
        48.75, -94.60, 48.55, -94.30, 48.50, -92.50, // Lake of the Woods, Rainy Lake
        48.00, -89.55, 47.80, -88.00, 47.30, -86.50, // Pigeon River, L. Superior
        46.80, -85.50, 46.50, -84.60, 46.00, -84.00, // E. Superior, Sault Ste Marie
        45.00, -83.20, 43.60, -82.80, 43.00, -82.42, // L. Huron, Port Huron
        42.90, -82.50, 42.55, -82.80, 42.45, -82.95, // St. Clair, upper Detroit R.
        42.323, -83.041, 42.10, -83.20, 42.10, -82.50, // downtown mid-river, L. Erie W
        42.25, -81.50, 42.50, -80.50, 42.70, -79.50, // L. Erie centerline
        42.895, -78.905, 43.10, -79.05, 43.30, -79.08, // Niagara mid-river, L. Ontario
        43.60, -78.00, 43.90, -77.00, 44.10, -76.30, // L. Ontario, Kingston
        44.50, -75.70, 45.00, -74.70, 45.00, -71.50, // St. Lawrence, 45N
        46.40, -70.20, 47.46, -69.00, 47.07, -67.79, // highlands, Maine NW
        46.00, -67.50, 45.20, -67.10, 44.85, -66.95, // Maine-NB border, Atlantic
        43.60, -66.00, 43.40, -63.50, 44.20, -59.50, // around Nova Scotia
        45.80, -59.00, 46.20, -55.50, 47.40, -52.30, // Cabot Strait, E. of Avalon
        49.50, -52.80, 51.90, -55.20, 52.80, -56.50, // north of Newfoundland
        55.00, -60.00, 58.00, -63.00, 60.00, -65.00, // Labrador, Hudson Strait
        62.00, -72.00, 63.00, -80.00, 65.00, -85.00, // Arctic (coarse, no test city)
        68.00, -95.00, 69.00, -110.00, 69.50, -125.00, // Arctic coast
        69.00, -141.00, 60.00, -141.00, 58.50, -133.00, // Yukon-Alaska line, panhandle E
        56.00, -131.00, 54.50, -130.50, 52.80, -134.00, // panhandle E, W of Haida Gwaii
        50.50, -129.50, 49.50, -128.00, // outer BC coast back to the strait
    )

    /** [tempC] as a whole degree, in Fahrenheit when [useF]. */
    fun displayTemp(tempC: Double, useF: Boolean): Int = kotlin.math.round(if (useF) tempC * 9 / 5 + 32 else tempC).toInt()

    enum class PrecipKind { RAIN, SNOW, DRY }

    data class PrecipLabel(val kind: PrecipKind, val amountText: String)

    /** The rain or snow line. Snow wins over rain; an amount that would print as zero is dry; null when neither is known. */
    fun precipLabel(precipMm: Double?, snowCm: Double?, imperial: Boolean): PrecipLabel? {
        val p = precipMm?.takeIf { it.isFinite() }
        val s = snowCm?.takeIf { it.isFinite() }
        if (p == null && s == null) return null
        if (s != null && s > 0.05) {
            val txt = if (imperial) {
                String.format(java.util.Locale.US, "%.1f in", s / 2.54)
            } else {
                String.format(java.util.Locale.US, "%.1f cm", s)
            }
            if (shownNonZero(txt)) return PrecipLabel(PrecipKind.SNOW, txt)
        }
        if (p != null && p > 0.05) {
            val txt = if (imperial) {
                String.format(java.util.Locale.US, "%.2f in", p / 25.4)
            } else {
                String.format(java.util.Locale.US, "%.1f mm", p)
            }
            if (shownNonZero(txt)) return PrecipLabel(PrecipKind.RAIN, txt)
        }
        return PrecipLabel(PrecipKind.DRY, "")
    }

    private fun shownNonZero(txt: String): Boolean =
        (txt.substringBefore(' ').toDoubleOrNull() ?: 0.0) > 0.0

    /** The wait after [failures] failed requests in a row: 30 s, doubled each time, at most 10 minutes. */
    fun backoffDelayMs(failures: Int): Long =
        if (failures <= 0) 0L else (BACKOFF_BASE_MS shl (failures - 1).coerceAtMost(5)).coerceAtMost(BACKOFF_MAX_MS)

    /** Whether to ask now: never before [notBeforeMs], else for the first time, after [TTL_MS] or after a move of [MOVE_M]. */
    fun shouldRefresh(nowMs: Long, fetchedAtMs: Long, distanceM: Double, notBeforeMs: Long): Boolean =
        nowMs >= notBeforeMs && (fetchedAtMs <= 0L || nowMs - fetchedAtMs >= TTL_MS || distanceM >= MOVE_M)

    /** [url] on the server the remote settings put in place of its own (`mapWeatherServers`, by host); null when that one is switched off. */
    fun moved(url: String, servers: Map<String, String>): String? {
        val rest = url.substringAfter("://")
        val host = rest.substringBefore('/')
        val to = servers[host] ?: return url
        return if (to.isEmpty()) null else to.trimEnd('/') + rest.removePrefix(host)
    }
}

/**
 * Which place the weather card answers, and what it shows there. Only the newest place asked for counts:
 * an older request still queued, retried or in flight must not change the card (a retry of a place
 * left long ago used to fail and take down the reading just fetched: the card blinked while driving).
 * The last good reading is kept, so it comes back when the map returns to its own area.
 */
class WeatherFollow<T : Any> {
    @Volatile var wanted: LatLng? = null
        private set
    var fetchedFor: LatLng? = null
        private set
    private var good: T? = null

    fun want(center: LatLng) { wanted = center }

    /** A newer place was asked for since [center]: its request decides. */
    fun superseded(center: LatLng): Boolean = wanted != center

    /** A reading fetched for [center] arrived. It goes on the card only while the wanted place is in its area. */
    fun got(center: LatLng, value: T): Boolean {
        fetchedFor = center
        good = value
        return !WeatherPolicy.chipStale(wanted?.distanceTo(center) ?: 0.0)
    }

    /** The card at [center] when nothing new can be had: the last reading in its own area, else nothing. */
    fun shownAt(center: LatLng): T? {
        val last = fetchedFor ?: return null
        return if (WeatherPolicy.chipStale(center.distanceTo(last))) null else good
    }
}
