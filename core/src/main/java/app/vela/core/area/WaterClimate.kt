package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * Monthly average water temperature for an area's "When to visit" table, from the
 * Open-Meteo Marine daily history (keyless; one request per area). The default marine
 * model only holds sea-surface temperature from late 2022, so the request spans the
 * last three full calendar years. An inland area answers HTTP 200 with every value
 * null: no value, no column. A sea cell further than [MAX_CELL_M] from the center
 * is an inland match and is dropped too.
 */
object WaterClimate {
    const val MAX_CELL_M = 20_000.0

    /** Days a month needs before its average counts (three years of a month hold ~90). */
    private const val MIN_DAYS = 20

    fun url(lat: Double, lng: Double, nowYear: Int): String {
        val la = String.format(java.util.Locale.US, "%.2f", lat)
        val lo = String.format(java.util.Locale.US, "%.2f", lng)
        return "https://marine-api.open-meteo.com/v1/marine?latitude=$la&longitude=$lo" +
            "&start_date=${nowYear - 3}-01-01&end_date=${nowYear - 1}-12-31" +
            "&daily=sea_surface_temperature_mean&timezone=UTC"
    }

    /** The averaged span ("2023-2025") the UI puts into the caption string resource. */
    fun years(nowYear: Int): String = "${nowYear - 3}-${nowYear - 1}"

    /** Month (1..12) to average water Celsius, or null unless all twelve months are covered
     *  and the answering cell lies within [MAX_CELL_M] of ([lat], [lng]). */
    fun parse(body: String, lat: Double, lng: Double): Map<Int, Double>? {
        val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
        val cellLat = (root["latitude"] as? JsonPrimitive)?.doubleOrNull ?: return null
        val cellLng = (root["longitude"] as? JsonPrimitive)?.doubleOrNull ?: return null
        if (LatLng(lat, lng).distanceTo(LatLng(cellLat, cellLng)) > MAX_CELL_M) return null
        val daily = root["daily"] as? JsonObject ?: return null
        val times = (daily["time"] as? JsonArray)?.map { (it as? JsonPrimitive)?.content } ?: return null
        val temps = (daily["sea_surface_temperature_mean"] as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull } ?: return null
        val sums = DoubleArray(13)
        val counts = IntArray(13)
        for (i in times.indices) {
            val month = times[i]?.takeIf { it.length >= 7 }?.substring(5, 7)?.toIntOrNull()?.takeIf { it in 1..12 } ?: continue
            val v = temps.getOrNull(i)?.takeIf { it.isFinite() } ?: continue
            sums[month] += v
            counts[month]++
        }
        // A short fixture or reply is allowed: the threshold scales with the days present.
        val need = minOf(MIN_DAYS, times.size / 12 / 2).coerceAtLeast(1)
        if ((1..12).any { counts[it] < need }) return null
        return (1..12).associateWith { sums[it] / counts[it] }
    }

    /** [table] with each row's [MonthlyClimate.waterC] and the averaged span filled in. */
    fun applyTo(table: ClimateTable, water: Map<Int, Double>?, nowYear: Int): ClimateTable {
        if (water == null) return table
        return table.copy(
            rows = table.rows.map { it.copy(waterC = water[it.month]) },
            waterCaption = years(nowYear),
        )
    }
}
