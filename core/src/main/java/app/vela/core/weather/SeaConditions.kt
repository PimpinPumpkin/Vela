package app.vela.core.weather

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * One Open-Meteo Marine reading for a beach: the sea-surface temperature now,
 * today's modeled min/max, the wave + swell split and the sea grid cell the
 * service answered from (its coordinates, a few km offshore of the beach).
 *
 * Every temperature/height is nullable: a lake answers HTTP 200 with every
 * value null, which is "no reading", never 0 ([hasReading] is false then).
 */
data class SeaConditions(
    val waterC: Double?,
    val waterMinC: Double?,
    val waterMaxC: Double?,
    val waveM: Double?,
    val wavePeriodS: Double?,
    val swellM: Double?,
    val swellPeriodS: Double?,
    val cellLat: Double,
    val cellLng: Double,
    /** Lake/fjord readings only: the full source line and when the value was observed. */
    val sourceLine: String? = null,
    val observedAtMs: Long? = null,
    /** Current wind and UV at the place (see [SeaWind]); null = not known. */
    val windKmh: Double? = null,
    val windDirDeg: Double? = null,
    val gustKmh: Double? = null,
    val uv: Double? = null,
) {
    val hasReading: Boolean get() = waterC != null

    /** Something for the row to show: a water reading, wind or UV. */
    val hasAny: Boolean get() = waterC != null || windKmh != null || uv != null
}

/**
 * Pure parser for the Open-Meteo Marine reply
 * (`https://marine-api.open-meteo.com/v1/marine`), shaped like the saved
 * `marine_raw/` replies: top-level `latitude`/`longitude` echo the sea cell,
 * `current` carries the live values, `daily` carries today's
 * `sea_surface_temperature_max/min` (first array element). Nulls stay null;
 * malformed JSON (or a missing cell position) returns null.
 */
object SeaConditionsParser {

    fun parse(replyJson: String): SeaConditions? {
        val root = runCatching { Json.parseToJsonElement(replyJson) as? JsonObject }.getOrNull()
            ?: return null
        val cellLat = root.doubleOrNull("latitude") ?: return null
        val cellLng = root.doubleOrNull("longitude") ?: return null
        val current = root["current"] as? JsonObject
        val daily = root["daily"] as? JsonObject
        return SeaConditions(
            waterC = current.doubleOrNull("sea_surface_temperature"),
            waterMinC = daily.firstDouble("sea_surface_temperature_min"),
            waterMaxC = daily.firstDouble("sea_surface_temperature_max"),
            waveM = current.doubleOrNull("wave_height"),
            wavePeriodS = current.doubleOrNull("wave_period"),
            swellM = current.doubleOrNull("swell_wave_height"),
            swellPeriodS = current.doubleOrNull("swell_wave_period"),
            cellLat = cellLat,
            cellLng = cellLng,
        )
    }

    private fun JsonObject?.doubleOrNull(key: String): Double? {
        val prim = this?.get(key) as? JsonPrimitive ?: return null
        return prim.doubleOrNull?.takeIf { it.isFinite() }
    }

    private fun JsonObject?.firstDouble(key: String): Double? {
        val arr = this?.get(key) as? JsonArray ?: return null
        return (arr.firstOrNull() as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
    }
}
