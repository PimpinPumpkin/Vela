package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Distance-unit preference. Backed by Compose state so reads inside composables
 * (via [formatDistance]) recompose when it flips, and persisted so it sticks.
 * Defaults to imperial where roads are signed in miles (`RegionRules.MILES`), metric elsewhere.
 *
 * The default follows the MAP region, not the phone language: a French city reads metric on a
 * US-locale phone. An explicit Settings > Units choice always wins; [applyLocation] only moves the
 * default while no choice is stored. Wired from the live GPS collector (MapViewModel) and the open
 * route's midpoint (GoogleChooser); startup with no fix yet falls back to the system region.
 */
object Units {
    val imperial = mutableStateOf(false)

    /** The phone's region ("US", "GB"), or null when it gives none: the speed sign's look follows
     *  it (`RegionRules.rectangleSpeedSign`). */
    @Volatile var region: String? = null
        private set

    /** Country of the last position the units default was read from (null until a fix); words the fuel chip. */
    val country = mutableStateOf<String?>(null)

    fun init(context: Context) {
        // The DEVICE's locale, not the JVM default: AppLocale.wrap runs before this (in
        // attachBaseContext) and sets the JVM default to the in-app language, which for the
        // plain "English" choice has no country, so a US phone silently flipped to kilometers
        // the moment its owner touched the language picker (seen on the P4a, 2026-09-12).
        val country = android.content.res.Resources.getSystem().configuration.locales.get(0)?.country
            ?: Locale.getDefault().country
        region = country?.takeIf { it.isNotBlank() }
        app.vela.core.nav.RegionRules.phone = region
        val default = isImperialCountry(country)
        val p = prefs(context)
        // Migration: builds before the country rule stored a bare
        // `imperial` value that nothing marks as a choice. A value equal to what the system region
        // would seed is indistinguishable from "never chose" (and a US-locale phone in a French city was
        // pinned to mph by exactly that), so it is dropped; a value that differs from the seed can
        // only have been a deliberate pick and becomes an explicit choice.
        if (p.contains(KEY) && !p.contains(CHOSEN)) {
            if (p.getBoolean(KEY, default) == default) p.edit().remove(KEY).apply()
            else p.edit().putBoolean(CHOSEN, true).apply()
        }
        imperial.value = if (p.getBoolean(CHOSEN, false)) p.getBoolean(KEY, default) else default
    }

    fun set(context: Context, value: Boolean) {
        imperial.value = value
        prefs(context).edit().putBoolean(KEY, value).putBoolean(CHOSEN, true).apply()
    }

    /** True once the user has picked Settings > Units explicitly (the [CHOSEN] marker only [set] writes). */
    fun hasExplicitChoice(context: Context): Boolean = prefs(context).getBoolean(CHOSEN, false)

    fun isImperialCountry(country: String?): Boolean =
        app.vela.core.nav.RegionRules.milesByDefault(country?.trim())

    /** Follow the map region unless the user chose explicitly. Null country = metric. */
    fun applyMapRegion(context: Context, countryCode: String?) {
        if (hasExplicitChoice(context)) return
        val want = isImperialCountry(countryCode)
        if (imperial.value != want) imperial.value = want
    }

    /** Same, from coordinates (the directions board's route midpoint). */
    fun applyLocation(context: Context, lat: Double, lng: Double) {
        val c = countryForLatLng(lat, lng)
        if (country.value != c) country.value = c
        applyMapRegion(context, c)
    }

    /** Coarse country from coordinates for the units default only (borders are approximate:
     *  every town of 15,000 or more in the US, Canada and Mexico reads its own country, a smaller
     *  one on the border can read as the neighbor; Mexico/Central America read metric). Covers the imperial defaults (US + Alaska/Hawaii,
     *  UK, LR, MM) plus Canada and the Mexico north of 24 degrees; everything else returns null (= metric). */
    fun countryForLatLng(lat: Double, lng: Double): String? {
        if (inGreatBritain(lat, lng)) return "GB"
        if (lat in 18.0..23.0 && lng in -161.0..-154.0) return "US" // Hawaii
        if (lat in 51.0..72.0 && lng in -170.0..-141.0 || inside(lat, lng, ALASKA_PANHANDLE)) return "US" // Alaska (the Yukon starts at -141)
        if (lat in 51.4..55.4 && lng in -10.7..-6.0) return "IE" // east of the GB box, Dublin and west
        if (lat in -44.0..-10.0 && lng in 112.0..154.0) return "AU"
        if (lat in -47.5..-34.0 && lng in 166.0..179.0) return "NZ"
        if (lat in -35.0..-22.0 && lng in 16.0..33.0) return "ZA"
        if (lat in 1.1..1.5 && lng in 103.6..104.1) return "SG"
        // Both read miles, so each has its outline: a box took in half of Thailand and of Ivory Coast.
        if (lat in 4.0..9.0 && lng in -12.0..-7.0) return if (inside(lat, lng, LIBERIA)) "LR" else null
        if (lat in 9.0..29.0 && lng in 92.0..102.0) return if (inside(lat, lng, MYANMAR)) "MM" else null
        if (lat in 50.0..84.0 && lng in -141.0..-52.0) return "CA" // northern Canada
        if (lat in 43.0..61.0 && lng in -66.5..-52.0) return "CA" // Atlantic Canada (mainland US ends at -67)
        if (lat in 24.0..50.0 && lng in -126.0..-66.0) {
            if (lng >= -67.0) return "CA" // Maritimes (Maine sits west of -67)
            if (inside(lat, lng, MEXICO_NORTH)) return "MX"
            if (lat < 27.5 && lng > -79.6) return null // the Bahamas
            // The 49th parallel to Lake of the Woods, then the line through the lakes and down the rivers.
            val canada = if (lng < -95.15) lat >= 49.0 || inside(lat, lng, VANCOUVER_ISLAND) else inside(lat, lng, CANADA_SOUTH)
            return if (canada) "CA" else "US"
        }
        return null
    }

    // Coarse outlines (lng, lat pairs), offshore on the sea side so a coastal town stays inside and
    // the French and Irish coasts across the water stay outside.
    private val GB_MAIN = doubleArrayOf(
        -5.8, 49.9, -3.7, 50.1, -2.4, 50.45, -1.0, 50.6, 0.3, 50.65, 1.0, 50.8, 1.5, 51.1, 1.6, 51.4, 1.95, 51.8, 1.95, 52.5,
        1.85, 53.0, 0.6, 53.1, 0.6, 53.2, 0.3, 53.7, 0.2, 54.15, -0.4, 54.6, -1.0, 54.8, -1.3, 55.1, -1.8, 55.85, -2.4, 56.1,
        -2.4, 56.7, -1.9, 57.2, -1.6, 57.75, -3.0, 57.85, -2.9, 58.75, -5.1, 58.75, -6.4, 58.65, -7.9, 57.8, -7.8, 56.8,
        -6.5, 56.3, -6.5, 55.7, -5.8, 55.2, -4.9, 54.7, -3.8, 54.4, -3.4, 53.6, -4.8, 53.5, -4.9, 52.7, -5.4, 52.0,
        -5.5, 51.6, -4.7, 51.1, -5.4, 50.7, -5.9, 50.2,
    )
    /** Northern Ireland: the OSM admin boundary (relation 156393) with a ~1.7 km margin out to sea, minus the Republic's land (relation 62273),
     *  simplified to 119 points (the land border to ~1.3 km, so towns just across it read IE). */
    private val NORTHERN_IRELAND = doubleArrayOf(
        -6.755, 55.426, -6.578, 55.459, -6.286, 55.431, -6.106, 55.381, -5.871, 55.223,
        -5.733, 55.101, -5.563, 55.035, -5.465, 54.943, -5.425, 54.867, -5.249, 54.724,
        -5.2, 54.614, -5.063, 54.465, -5.125, 54.309, -5.258, 54.163, -5.392, 54.077,
        -5.571, 54.017, -5.642, 53.953, -5.825, 53.855, -5.849, 53.866, -5.826, 53.87,
        -6.113, 54.033, -6.281, 54.111, -6.318, 54.091, -6.366, 54.114, -6.364, 54.073,
        -6.391, 54.059, -6.443, 54.056, -6.478, 54.077, -6.471, 54.066, -6.511, 54.053,
        -6.587, 54.058, -6.624, 54.036, -6.669, 54.073, -6.645, 54.096, -6.661, 54.123,
        -6.63, 54.154, -6.644, 54.18, -6.692, 54.2, -6.741, 54.182, -6.816, 54.223,
        -6.828, 54.261, -6.878, 54.279, -6.851, 54.297, -6.876, 54.346, -6.906, 54.35,
        -6.911, 54.375, -6.982, 54.41, -7.04, 54.418, -7.11, 54.368, -7.104, 54.356,
        -7.189, 54.338, -7.179, 54.31, -7.212, 54.3, -7.142, 54.256, -7.159, 54.244,
        -7.145, 54.225, -7.248, 54.204, -7.233, 54.198, -7.259, 54.192, -7.258, 54.177,
        -7.24, 54.17, -7.279, 54.123, -7.309, 54.132, -7.286, 54.136, -7.301, 54.144,
        -7.284, 54.154, -7.291, 54.172, -7.34, 54.147, -7.305, 54.123, -7.319, 54.113,
        -7.363, 54.132, -7.392, 54.12, -7.373, 54.14, -7.421, 54.137, -7.41, 54.156,
        -7.442, 54.154, -7.479, 54.122, -7.528, 54.136, -7.547, 54.122, -7.677, 54.182,
        -7.685, 54.208, -7.812, 54.201, -7.86, 54.217, -7.862, 54.293, -7.962, 54.312,
        -8.001, 54.358, -8.057, 54.366, -8.178, 54.465, -8.043, 54.488, -8.006, 54.546,
        -7.851, 54.533, -7.793, 54.582, -7.697, 54.61, -7.709, 54.635, -7.742, 54.618,
        -7.814, 54.644, -7.852, 54.631, -7.857, 54.651, -7.904, 54.663, -7.914, 54.675,
        -7.899, 54.691, -7.921, 54.696, -7.837, 54.736, -7.75, 54.704, -7.637, 54.752,
        -7.535, 54.747, -7.549, 54.789, -7.484, 54.824, -7.444, 54.869, -7.447, 54.935,
        -7.392, 54.945, -7.407, 54.983, -7.391, 54.998, -7.406, 55.003, -7.358, 55.045,
        -7.288, 55.048, -6.978, 55.195, -6.822, 55.216, -6.719, 55.28,
    )
    /** Canada south of the 50th parallel and east of Lake of the Woods: the border from there to the
     *  Atlantic, by the middle of the lakes and rivers, closed over the north. */
    private val CANADA_SOUTH = doubleArrayOf(
        -95.15, 49.38, -94.6, 48.72, -93.4, 48.6, -92.4, 48.25, -91.4, 48.07, -90.8, 48.24, -89.6, 48.0, -88.4, 48.3,
        -84.9, 46.9, -84.35, 46.51, -84.1, 46.2, -83.6, 45.8, -82.5, 45.3, -82.415, 43.0, -82.5, 42.6, -83.05, 42.32,
        -83.15, 42.05, -82.7, 41.68, -81.2, 42.2, -79.0, 42.83, -78.91, 42.92, -79.06, 43.09, -79.06, 43.26, -79.2, 43.45, -78.7, 43.63,
        -76.8, 43.63, -76.3, 44.2, -75.68, 44.582, -75.3, 44.84, -74.7, 45.0, -71.5, 45.01, -71.4, 45.25, -70.9, 45.3, -70.3, 45.9,
        -70.0, 46.7, -69.2, 47.45, -68.32, 47.364, -67.93, 47.163, -67.8, 47.07, -67.78, 45.7, -67.45, 45.3, -67.28, 45.19,
        -67.1, 45.08, -67.0, 44.94, -66.9, 44.8, -66.0, 44.8,
        -66.0, 50.0, -95.15, 50.0,
    )
    /** The south end of Vancouver Island and the waters around it, below the 49th parallel (Victoria). */
    private val VANCOUVER_ISLAND = doubleArrayOf(
        -123.32, 49.0, -123.0, 48.83, -123.27, 48.69, -123.1, 48.42, -123.25, 48.28, -123.55, 48.23,
        -124.75, 48.5, -126.0, 48.5, -126.0, 49.0,
    )
    /** Mexico north of 24 degrees: the land border from Tijuana to Matamoros, closed over the sea and the south. */
    private val MEXICO_NORTH = doubleArrayOf(
        -118.5, 32.4, -117.12, 32.53, -114.72, 32.72, -114.81, 32.494, -111.07, 31.33, -108.21, 31.33, -108.21, 31.783, -106.53, 31.784,
        -104.9, 30.6, -104.4, 29.54, -103.1, 28.98, -102.4, 29.77, -101.4, 29.77, -100.93, 29.34, -100.51, 28.7, -100.3, 28.3,
        -99.52, 27.49, -99.1, 26.42, -98.8, 26.36, -98.27, 26.097, -97.8, 26.045, -97.5, 25.89, -97.45, 25.86, -97.14, 25.95,
        -96.8, 25.9, -96.8, 23.9, -118.5, 23.9,
    )
    /** Alaska east of the Yukon: the panhandle between the Pacific and the British Columbia border. */
    private val ALASKA_PANHANDLE = doubleArrayOf(
        -141.0, 60.3, -139.1, 60.1, -137.5, 59.0, -135.2, 59.6, -133.6, 58.5, -132.0, 56.9, -130.1, 56.0, -130.0, 55.7,
        -130.6, 54.6, -133.5, 54.6, -136.5, 56.5, -141.0, 59.0,
    )

    /** Liberia and Myanmar: the land border of Natural Earth's 1:50m outline (public domain), simplified
     *  to about 5 km, closed over the sea. */
    private val LIBERIA = doubleArrayOf(
        -11.51, 6.91, -11.27, 7.23, -10.65, 7.76, -10.57, 8.07, -10.36, 8.19, -10.28, 8.49, -10.1, 8.51, -10.06, 8.43,
        -9.78, 8.54, -9.74, 8.45, -9.68, 8.48, -9.52, 8.35, -9.37, 7.7, -9.46, 7.42, -9.26, 7.38, -9.12, 7.22,
        -8.89, 7.26, -8.71, 7.66, -8.58, 7.68, -8.44, 7.52, -8.3, 7.07, -8.33, 6.8, -8.6, 6.51, -8.29, 6.32,
        -7.98, 6.29, -7.73, 5.92, -7.45, 5.84, -7.43, 5.32, -7.57, 5.08, -7.59, 4.82, -7.54, 4.35, -7.6, 4.1,
        -9.2, 4.7, -11.0, 6.1, -11.7, 6.8,
    )
    private val MYANMAR = doubleArrayOf(
        92.32, 20.79, 92.18, 21.29, 92.33, 21.44, 92.57, 21.26, 92.63, 21.31, 92.57, 21.98, 92.69, 22.13, 92.96, 22.0,
        93.04, 22.18, 93.15, 22.23, 93.08, 22.72, 93.16, 23.03, 93.35, 23.08, 93.39, 23.34, 93.41, 23.68, 93.31, 24.02,
        93.36, 24.07, 93.49, 23.97, 93.68, 24.01, 94.13, 23.88, 94.71, 25.05, 94.55, 25.22, 94.58, 25.32, 94.95, 25.7,
        95.13, 26.04, 95.05, 26.35, 95.13, 26.6, 96.19, 27.26, 96.73, 27.33, 96.95, 27.13, 97.1, 27.12, 96.88, 27.59,
        97.34, 27.94, 97.32, 28.22, 97.54, 28.51, 97.89, 28.36, 98.1, 28.14, 98.3, 27.55, 98.45, 27.66, 98.65, 27.57,
        98.74, 26.7, 98.69, 26.19, 98.56, 26.07, 98.66, 25.86, 98.47, 25.79, 98.33, 25.59, 98.14, 25.57, 98.01, 25.29,
        97.82, 25.25, 97.71, 25.03, 97.74, 24.87, 97.58, 24.77, 97.53, 24.49, 97.71, 24.23, 97.56, 23.91, 98.21, 24.11,
        98.84, 24.12, 98.68, 23.84, 98.83, 23.62, 98.86, 23.19, 99.42, 23.07, 99.51, 22.96, 99.39, 22.83, 99.19, 22.13,
        99.92, 22.03, 99.94, 21.76, 100.21, 21.46, 100.6, 21.47, 101.08, 21.76, 101.15, 21.58, 100.7, 21.25, 100.52, 20.92,
        100.62, 20.86, 100.25, 20.73, 100.12, 20.32, 99.89, 20.42, 99.72, 20.33, 99.46, 20.36, 99.49, 20.15, 99.34, 20.08,
        99.07, 20.1, 98.92, 19.77, 98.37, 19.69, 98.02, 19.75, 97.82, 19.46, 97.8, 19.13, 97.71, 19.0, 97.75, 18.59,
        97.37, 18.52, 97.45, 18.36, 97.63, 18.29, 97.71, 17.8, 98.44, 16.98, 98.66, 16.33, 98.84, 16.42, 98.89, 16.35,
        98.82, 16.18, 98.59, 16.05, 98.56, 15.37, 98.19, 15.2, 98.2, 14.98, 98.57, 14.36, 98.93, 14.05, 99.14, 13.72,
        99.18, 13.23, 99.12, 13.03, 99.22, 12.74, 99.41, 12.55, 99.61, 11.78, 99.19, 11.11, 98.76, 10.66, 98.7, 10.19,
        98.56, 10.03, 98.58, 9.9, 98.4, 9.6, 97.4, 9.8, 97.2, 14.0, 97.0, 15.7, 95.4, 15.4, 93.9, 15.7,
        94.0, 17.5, 93.2, 18.6, 92.1, 20.5,
    )

    private fun inGreatBritain(lat: Double, lng: Double): Boolean =
        inside(lat, lng, GB_MAIN) || inside(lat, lng, NORTHERN_IRELAND) ||
            (lat in 58.65..59.45 && lng in -3.5..-2.2) || // Orkney
            (lat in 59.8..60.9 && lng in -2.1..-0.7) || // Shetland
            (lat in 54.0..54.45 && lng in -4.85..-4.3) || // Isle of Man (miles and mph)
            (lat in 49.15..49.3 && lng in -2.3..-2.0) || // Jersey
            (lat in 49.4..49.52 && lng in -2.7..-2.5) || // Guernsey
            (lat in 49.85..49.99 && lng in -6.45..-6.25) // Isles of Scilly

    /** Even-odd ray cast over [poly] (lng, lat pairs). */
    private fun inside(lat: Double, lng: Double, poly: DoubleArray): Boolean {
        var odd = false
        var j = poly.size / 2 - 1
        for (i in 0 until poly.size / 2) {
            val xi = poly[2 * i]; val yi = poly[2 * i + 1]; val xj = poly[2 * j]; val yj = poly[2 * j + 1]
            if ((yi > lat) != (yj > lat) && lng < (xj - xi) * (lat - yi) / (yj - yi) + xi) odd = !odd
            j = i
        }
        return odd
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_units", Context.MODE_PRIVATE)
    private const val KEY = "imperial"
    private const val CHOSEN = "imperial_chosen"
}

fun formatDistance(meters: Double): String =
    if (Units.imperial.value) {
        val feet = meters * 3.28084
        val yards = meters * 1.09361
        // Google-style feet: 50 ft steps at/above 100 ft, 10 ft steps below (min 10, never "0 ft").
        // On a UK phone yards, in the same steps (`RegionRules.ukEnglish`).
        if (feet < 1000 && app.vela.core.nav.RegionRules.ukEnglish()) "${if (yards < 100) maxOf(10, (yards / 10).roundToInt() * 10) else (yards / 50).roundToInt() * 50} yd"
        else if (feet < 1000) "${if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50} ft"
        else String.format(Locale.US, "%.1f mi", meters / 1609.344)
    } else {
        if (meters < 1000) "${meters.roundToInt()} m"
        else String.format(Locale.US, "%.1f km", meters / 1000.0)
    }

/** An area in the user's units: sq ft, acres, sq mi, or m², hectares, km². */
fun formatArea(m2: Double): String =
    if (Units.imperial.value) {
        val sqft = m2 * 10.7639
        when {
            sqft < 43_560 / 4 -> String.format(Locale.US, "%,d sq ft", sqft.roundToInt())
            m2 < 2_589_988 -> String.format(Locale.US, "%.1f acres", sqft / 43_560)
            else -> String.format(Locale.US, "%.1f sq mi", m2 / 2_589_988)
        }
    } else when {
        m2 < 10_000 -> String.format(Locale.US, "%,d m\u00B2", m2.roundToInt())
        m2 < 1_000_000 -> String.format(Locale.US, "%.1f ha", m2 / 10_000)
        else -> String.format(Locale.US, "%.1f km\u00B2", m2 / 1_000_000)
    }

fun formatDuration(seconds: Double): String {
    val totalMin = (seconds / 60.0).roundToInt()
    val h = totalMin / 60
    val m = totalMin % 60
    // English keeps its own short form ("6 h 16 min"). Every other language takes the platform's
    // units, so Japanese reads "6 時間 16 分" beside Google's transit times instead of "6 h 16 min"
    // (issue #674). Any failure falls back to the English form.
    val locale = AppLocale.effective()
    if (locale.language != "en") {
        runCatching {
            val f = android.icu.text.MeasureFormat.getInstance(locale, android.icu.text.MeasureFormat.FormatWidth.SHORT)
            val hours = android.icu.util.Measure(h, android.icu.util.MeasureUnit.HOUR)
            val mins = android.icu.util.Measure(maxOf(m, if (totalMin < 1) 1 else 0), android.icu.util.MeasureUnit.MINUTE)
            return when {
                totalMin < 1 -> "<" + f.formatMeasures(mins)
                h == 0 -> f.formatMeasures(mins)
                m == 0 -> f.formatMeasures(hours)
                else -> f.formatMeasures(hours, mins)
            }
        }
    }
    if (totalMin < 1) return "<1 min"
    if (totalMin < 60) return "$totalMin min"
    return if (m == 0) "$h h" else "$h h $m min"
}

/** [formatDuration] for the voice, in words: the voice read "6 h 16 min" letter by letter.
 *  English says "6 hours 16 minutes" ("1 minute" under a minute); other languages take the
 *  platform's full unit names ("6 Stunden, 16 Minuten"), the short form if that fails. */
fun spokenDuration(seconds: Double, locale: Locale = AppLocale.effective()): String {
    val totalMin = (seconds / 60.0).roundToInt().coerceAtLeast(1)
    val h = totalMin / 60
    val m = totalMin % 60
    if (locale.language != "en") {
        runCatching {
            val f = android.icu.text.MeasureFormat.getInstance(locale, android.icu.text.MeasureFormat.FormatWidth.WIDE)
            val hours = android.icu.util.Measure(h, android.icu.util.MeasureUnit.HOUR)
            val mins = android.icu.util.Measure(m, android.icu.util.MeasureUnit.MINUTE)
            return when {
                h == 0 -> f.formatMeasures(mins)
                m == 0 -> f.formatMeasures(hours)
                else -> f.formatMeasures(hours, mins)
            }
        }
        return formatDuration(seconds)
    }
    fun n(v: Int, one: String) = if (v == 1) "1 $one" else "$v ${one}s"
    return when {
        h == 0 -> n(m, "minute")
        m == 0 -> n(h, "hour")
        else -> n(h, "hour") + " " + n(m, "minute")
    }
}

/** [cents] as Canadian dollars in the app language: "$4.40", or "4,40 $" in French. */
fun formatCad(cents: Int): String {
    val locale = if (AppLocale.effective().language == "fr") Locale.CANADA_FRENCH else Locale.CANADA
    return java.text.NumberFormat.getCurrencyInstance(locale).format(cents / 100.0)
}
/** Current speed as a (value, unit) pair for the speedometer, e.g. (65, "mph") —
 *  imperial vs metric follows the [Units] preference. */
fun formatSpeed(metersPerSecond: Float): Pair<Int, String> =
    if (Units.imperial.value) {
        (metersPerSecond * 2.236936).roundToInt() to "mph"
    } else {
        (metersPerSecond * 3.6).roundToInt() to "km/h"
    }

/** Posted speed limit (given in km/h from OSM via the obf engine or the overlay) as a (value, unit) pair in the display
 *  units. An mph-tagged US road round-trips exactly: 35 mph, which OSM stores as km/h, quantizes to
 *  56.0 km/h → ×0.621371 = 34.8 → rounds back to 35 mph (all 25–85 mph US limits round-trip). */
fun formatSpeedLimit(kmh: Double): Pair<Int, String> =
    if (Units.imperial.value) (kmh * 0.621371).roundToInt() to "mph"
    else kmh.roundToInt() to "km/h"

/** The device's 12/24-hour clock SETTING (Settings > System > Date & time), which is separate
 *  from the locale: a US-English phone set to 24-hour shows "19:42" everywhere else and used to
 *  show "7:42 PM" here (issue #357). Read at startup and on every resume; mirrored into :core's
 *  [app.vela.core.data.ClockFormat] for the transit boards. */
object Clock24 {
    val on = mutableStateOf(false)

    /** The app's own choice (Settings > Appearance > Clock, discussion #637): "system" follows
     *  the device setting, "12" and "24" override it for Vela alone. */
    val mode = mutableStateOf("system")

    fun refresh(context: Context) {
        mode.value = context.getSharedPreferences("vela_settings", Context.MODE_PRIVATE).getString("clock_mode", "system") ?: "system"
        val v = when (mode.value) {
            "24" -> true
            "12" -> false
            else -> android.text.format.DateFormat.is24HourFormat(context)
        }
        on.value = v
        app.vela.core.data.ClockFormat.use24h = v
        // The in-app language once AppLocale.wrap has run; refreshed on every resume.
        app.vela.core.data.ClockFormat.locale = Locale.getDefault()
    }

    fun set(context: Context, value: String) {
        context.getSharedPreferences("vela_settings", Context.MODE_PRIVATE).edit().putString("clock_mode", value).apply()
        refresh(context)
    }
}

/** The 12 or 24 hour clock chosen ([Clock24]) in [locale]'s own pattern
 *  ([app.vela.core.data.ClockFormat.pattern]), so the day period sits where the language puts it:
 *  "7:30 PM", "下午7:30". */
internal fun clockTimeFormatter(
    use24h: Boolean = Clock24.on.value,
    locale: Locale = Locale.getDefault(),
): DateTimeFormatter = app.vela.core.data.ClockFormat.formatter(use24h, locale)

/** Wall-clock arrival time for a trip [remainingSeconds] from now, e.g. "7:42 PM" or "19:42",
 *  following the device's 12/24-hour setting, the way Google shows ETA during navigation. */
fun formatArrivalClock(remainingSeconds: Double): String {
    val arrival = (DemoClock.now()?.toLocalTime() ?: java.time.LocalTime.now()).plusSeconds(remainingSeconds.toLong())
    val fmt = clockTimeFormatter()
    return arrival.format(fmt)
}

/** A wall-clock time [epochMs] in the phone's zone, "9:23 AM" or "09:23" by the 12/24-hour
 *  setting, like [formatArrivalClock]. */
fun formatClock(epochMs: Long): String {
    val t = java.time.Instant.ofEpochMilli(epochMs).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
    val fmt = clockTimeFormatter()
    return t.format(fmt)
}

/** "Sep 7, 2026, 7:42 PM" / "7 Sep 2026, 19:42": a saved trip's or log's timestamp in the
 *  language's own date and time pattern, on the clock chosen ([Clock24]). [withYear] false drops
 *  the year. */
fun formatDateTime(@Suppress("UNUSED_PARAMETER") context: Context, epochMs: Long, withYear: Boolean = true): String =
    java.time.Instant.ofEpochMilli(epochMs).atZone(java.time.ZoneId.systemDefault())
        .format(app.vela.core.data.ClockFormat.formatter(Clock24.on.value, Locale.getDefault(), if (withYear) "yMMMd" else "MMMd"))
