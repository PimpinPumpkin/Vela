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
 */
object Units {
    val imperial = mutableStateOf(false)

    /** The phone's region ("US", "GB"), or null when it gives none: the speed sign's look follows
     *  it (`RegionRules.rectangleSpeedSign`). */
    @Volatile var region: String? = null
        private set

    fun init(context: Context) {
        // The DEVICE's locale, not the JVM default: AppLocale.wrap runs before this (in
        // attachBaseContext) and sets the JVM default to the in-app language, which for the
        // plain "English" choice has no country, so a US phone silently flipped to kilometers
        // the moment its owner touched the language picker (seen on the P4a, 2026-09-12).
        val country = android.content.res.Resources.getSystem().configuration.locales.get(0)?.country
            ?: Locale.getDefault().country
        region = country?.takeIf { it.isNotBlank() }
        app.vela.core.nav.RegionRules.phone = region
        val default = app.vela.core.nav.RegionRules.milesByDefault(country)
        imperial.value = prefs(context).getBoolean(KEY, default)
    }

    fun set(context: Context, value: Boolean) {
        imperial.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_units", Context.MODE_PRIVATE)
    private const val KEY = "imperial"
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
 *  following the device's 12/24-hour setting, the way Google shows ETA during navigation. Read in the
 *  destination's zone with Google's suffix ("12:44 AM PST", "GMT+9") when that zone's offset differs
 *  from the phone's ([app.vela.core.util.ArrivalClock]); the phone's clock when no zone is known. */
fun formatArrivalClock(remainingSeconds: Double): String {
    val nowMs = DemoClock.now()?.atZone(java.time.ZoneId.systemDefault())?.toInstant()?.toEpochMilli() ?: System.currentTimeMillis()
    return app.vela.core.util.ArrivalClock.format(
        nowMs + remainingSeconds.toLong() * 1000L,
        app.vela.core.util.ArrivalClock.destination,
        java.time.ZoneId.systemDefault(),
        Clock24.on.value,
        AppLocale.effective(),
        nowMs = nowMs,
        shortName = { id, ms, loc ->
            val dst = runCatching { java.time.ZoneId.of(id).rules.isDaylightSavings(java.time.Instant.ofEpochMilli(ms)) }.getOrDefault(false)
            val type = if (dst) android.icu.text.TimeZoneNames.NameType.SHORT_DAYLIGHT else android.icu.text.TimeZoneNames.NameType.SHORT_STANDARD
            android.icu.text.TimeZoneNames.getInstance(loc).getDisplayName(id, type, ms)
        },
    ).text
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

private val TRANSIT_DISTANCE = Regex("""^\s*(\d[\d.,\u00a0\u202f]*?)\s*(km|m|mi|miles?|ft|feet)\s*$""", RegexOption.IGNORE_CASE)

/** A transit leg's distance as Google worded it ("5.8 km", "450 m", "0.3 mi", "15.0 miles") in the
 *  [Units] setting like every other distance. Text already in the chosen system, or that does not
 *  read as a distance, comes back untouched. */
fun transitDistanceText(text: String): String {
    val m = TRANSIT_DISTANCE.matchEntire(text) ?: return text
    var num = m.groupValues[1].replace("\u00a0", "").replace("\u202f", "")
    num = when {
        "," in num && "." in num -> num.replace(",", "")
        Regex("""\d{1,3}(,\d{3})+""").matches(num) -> num.replace(",", "")
        else -> num.replace(',', '.')
    }
    val v = num.toDoubleOrNull() ?: return text
    val unit = m.groupValues[2].lowercase()
    val isImperial = unit != "km" && unit != "m"
    if (isImperial == Units.imperial.value) return text
    val meters = when (unit) {
        "km" -> v * 1000.0
        "m" -> v
        "mi", "mile", "miles" -> v * 1609.344
        else -> v / 3.28084
    }
    return formatDistance(meters)
}
