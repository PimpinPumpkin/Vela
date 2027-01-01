package app.vela.core.weather

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * Wind and UV for the beach row: one Open-Meteo forecast request per place
 * open (the weather chip's request carries neither field, and the marine API
 * has no wind), plus the pure wording: UV band, gust rule, unit conversion,
 * compass letter and which parts drop when the row is too narrow.
 */
object SeaWind {

    data class Now(val windKmh: Double?, val dirDeg: Double?, val gustKmh: Double?, val uv: Double?)

    /** Which optional parts the row still carries; [FIT_ORDER] drops them in turn. */
    data class Variant(val gust: Boolean, val uvBand: Boolean, val windDir: Boolean)

    enum class Kind { WATER, WIND, UV }

    /** [level] tints the icon; [desc] is the spoken text (the level word always in it). */
    class Item(val kind: Kind, val text: String, val level: ConditionLevels.Level? = null, val desc: String? = null)

    /** Gust first, then UV's band word, then wind's direction; the numbers never drop. */
    val FIT_ORDER = listOf(
        Variant(gust = true, uvBand = true, windDir = true),
        Variant(gust = false, uvBand = true, windDir = true),
        Variant(gust = false, uvBand = false, windDir = true),
        Variant(gust = false, uvBand = false, windDir = false),
    )

    fun url(lat: Double, lng: Double): String =
        String.format(java.util.Locale.US, "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f", lat, lng) +
            "&current=wind_speed_10m,wind_direction_10m,wind_gusts_10m,uv_index&timezone=auto"

    /** The reply's `current` block, or null when it has neither wind nor UV. */
    fun parse(replyJson: String): Now? {
        val cur = (runCatching { Json.parseToJsonElement(replyJson) as? JsonObject }.getOrNull()?.get("current")) as? JsonObject
            ?: return null
        fun d(k: String) = (cur[k] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
        val now = Now(d("wind_speed_10m"), d("wind_direction_10m"), d("wind_gusts_10m"), d("uv_index"))
        return now.takeIf { it.windKmh != null || it.uv != null }
    }

    /** UV index band word: 0-2 Low, 3-5 Moderate, 6-7 High, 8-10 Very high, 11+ Extreme. */
    fun uvBand(uv: Double): String = ConditionLevels.uv(uv).word

    /** Gusts are worth a word only at 1.5 times the wind and above 30 km/h. */
    fun gustShown(speedKmh: Double, gustKmh: Double): Boolean = gustKmh > 30.0 && gustKmh >= 1.5 * speedKmh

    /** Whole speed in the reader's unit: "14 km/h" or "9 mph". */
    fun speed(kmh: Double, imperial: Boolean): String =
        if (imperial) "${Math.round(kmh * 0.621371)} mph" else "${Math.round(kmh)} km/h"

    private fun speedNumber(kmh: Double, imperial: Boolean) = if (imperial) Math.round(kmh * 0.621371) else Math.round(kmh)

    /** Eight-point compass letters for the direction the wind blows from. */
    fun compass(deg: Double): String =
        arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[(((deg % 360 + 360) % 360 + 22.5) / 45).toInt() % 8]

    /** "UV 7 · High"; an index that rounds to 0 (night) is just "UV 0". */
    fun uvLabel(uv: Double, withBand: Boolean): String {
        val n = Math.round(uv)
        return if (n <= 0L || !withBand) "UV ${n.coerceAtLeast(0)}" else "UV $n · ${uvBand(uv)}"
    }

    fun windLabel(s: SeaConditions, imperial: Boolean, v: Variant): String? {
        val kmh = s.windKmh ?: return null
        val sb = StringBuilder(speed(kmh, imperial))
        if (v.windDir) s.windDirDeg?.let { sb.append(' ').append(compass(it)) }
        val g = s.gustKmh
        if (v.gust && g != null && gustShown(kmh, g)) sb.append(" gusts ").append(speedNumber(g, imperial))
        return sb.toString()
    }

    /** The row's items for [v]: water, wind, UV; any that is missing is left out. */
    fun items(s: SeaConditions, waterLabel: String?, imperial: Boolean, v: Variant, useF: Boolean = false): List<Item> = listOfNotNull(
        waterLabel?.let { label ->
            val c = s.waterC
            val lv = c?.let { ConditionLevels.water(it) }
            Item(Kind.WATER, label, lv, if (c != null && lv != null) "Water ${SeaRowText.degrees(c, useF)} degrees, ${lv.word}" else null)
        },
        windLabel(s, imperial, v)?.let { label ->
            val kmh = s.windKmh
            val lv = kmh?.let { ConditionLevels.wind(it) }
            val dir = s.windDirDeg?.let { " " + SeaRowText.compassWord(it) } ?: ""
            Item(Kind.WIND, label, lv, if (kmh != null && lv != null) "Wind ${speed(kmh, imperial)}$dir, ${lv.word}" else null)
        },
        s.uv?.let {
            val lv = ConditionLevels.uv(it)
            Item(Kind.UV, uvLabel(it, v.uvBand), lv, "UV index ${Math.round(it).coerceAtLeast(0)}, ${lv.word.lowercase()}")
        },
    )

    /** The fullest variant [fits] accepts; the barest one when none does. */
    fun pickFit(fits: (Variant) -> Boolean): Variant = FIT_ORDER.firstOrNull(fits) ?: FIT_ORDER.last()
}
