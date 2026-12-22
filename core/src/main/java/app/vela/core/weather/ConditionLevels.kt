package app.vela.core.weather

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo

/**
 * Level tables for the beach conditions row: UV, water temperature and wind each
 * map a reading to a [Level] (a word plus a [Tone] the UI tints the row's icon
 * with). Pure, so :core tests pin every boundary. The tone is never the only
 * signal: the word goes into the accessibility text.
 */
object ConditionLevels {

    /** Status color families; the app maps each to its dark-theme and light-theme color (StatusColors). */
    enum class Tone { TEAL, GREEN, AMBER, ORANGE, RED }

    /** [word] is the bare band name (spoken, and UV's printed word); [label] is the small line under the value. */
    class Level(val word: String, val tone: Tone, val label: String = word)

    /** International UV index bands, on the whole index the row prints: 0-2, 3-5, 6-7, 8-10, 11+. */
    fun uv(uv: Double): Level = when (Math.round(uv).toInt()) {
        in Int.MIN_VALUE..2 -> Level("Low", Tone.GREEN)
        in 3..5 -> Level("Moderate", Tone.AMBER)
        in 6..7 -> Level("High", Tone.ORANGE)
        in 8..10 -> Level("Very high", Tone.RED)
        else -> Level("Extreme", Tone.RED)
    }

    /** Water temperature in Celsius, on the whole degree the row prints: under 14, 14-19, 20-24, 25-28, 29+. */
    fun water(waterC: Double): Level = when (Math.round(waterC).toInt()) {
        in Int.MIN_VALUE..13 -> Level("cold", Tone.TEAL, "Cold water")
        in 14..19 -> Level("cool", Tone.TEAL, "Cool water")
        in 20..24 -> Level("mild", Tone.GREEN, "Mild water")
        in 25..28 -> Level("warm", Tone.AMBER, "Warm water")
        else -> Level("very warm", Tone.ORANGE, "Very warm water")
    }

    /** Wind in km/h (Beaufort based), on the whole speed the row prints: under 12, 12-28, 29-49, 50+. */
    fun wind(kmh: Double): Level = when (Math.round(kmh).toInt()) {
        in Int.MIN_VALUE..11 -> Level("light", Tone.GREEN, "Light breeze")
        in 12..28 -> Level("moderate", Tone.AMBER, "Moderate breeze")
        in 29..49 -> Level("strong", Tone.ORANGE, "Strong wind")
        else -> Level("gale", Tone.RED, "Gale")
    }
}

/**
 * Wording of the beach conditions row that has to agree between the collapsed
 * row and the expanded lines: temperature with its unit letter, today's range,
 * the offshore distance. [useF] is the phone's own unit for temperatures (its region); [imperial] is the app's distance unit setting.
 */
object SeaRowText {
    /** Whole degrees in the reader's unit. */
    fun degrees(tempC: Double, useF: Boolean): Int = (if (useF) tempC * 9 / 5 + 32 else tempC).let { kotlin.math.round(it).toInt() }

    /** "27°C" or "81°F". */
    fun temp(tempC: Double, useF: Boolean): String =
        "${degrees(tempC, useF)}°${if (useF) "F" else "C"}"

    /** Today's range as (low, high): high is null when both print the same, so the line reads "Today 27°C". */
    fun todayRange(loC: Double, hiC: Double, useF: Boolean): Pair<String, String?> {
        val lo = temp(loC, useF)
        val hi = temp(hiC, useF)
        return lo to hi.takeIf { it != lo }
    }

    /** Where the sea cell sits relative to the place: "11 km" or "7 mi", or null under 2 km ("near shore"). */
    fun offshore(placeLat: Double, placeLng: Double, cellLat: Double, cellLng: Double, imperial: Boolean): String? {
        val km = LatLng(placeLat, placeLng).distanceTo(LatLng(cellLat, cellLng)) / 1000.0
        if (km < 2.0) return null
        return if (imperial) "${Math.round(km * 0.621371).coerceAtLeast(1)} mi" else "${Math.round(km)} km"
    }

    /** Full compass name for the spoken wind direction. */
    fun compassWord(deg: Double): String =
        arrayOf("north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest")[(((deg % 360 + 360) % 360 + 22.5) / 45).toInt() % 8]
}
