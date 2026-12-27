package app.vela.core.safety

import java.net.URLEncoder
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.roundToInt

/**
 * Queensland, police division level (330+ divisions), read live from the Queensland Police Service
 * monthly crime statistics API (`stats.mypolice.qld.gov.au`, CC BY 4.0) with no API key. The
 * division containing a place is found by one point query to Queensland's public division boundary
 * service (`QPS_Divisions_RO`).
 *
 * Each query asks for the rolling 16 months ending at [SafetyWindow.end] and sums the newest 12
 * published months, so the period advances automatically every month as QPS publishes new figures.
 * Division residents come from QPS's own `all_offences` count and per-100,000 rate over those same
 * 12 months, and the reference is QPS's statewide per-100,000 rate (divided by 100 for per-1,000),
 * cached in memory for [CACHE_MS]. Any failure returns null cleanly. A point the boundary service puts in no
 * division (at sea, or across the state border inside the profile's boxes) throws [OutsideCoverage].
 */
class QueenslandPoliceSource(
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
) : SafetySource {
    override val id = "au-qld-qps"
    override val attribution = "Queensland Police Service crime statistics (CC BY 4.0); Queensland division boundaries"

    internal class Table(val columns: Map<String, Int>, val rows: Map<LocalDate, DoubleArray>)
    private class Cached<T>(val atMs: Long, val value: T)

    private val stateLock = Mutex()
    private val divLock = Mutex()
    @Volatile private var stateCache: Cached<Table>? = null
    private val divCache = object : LinkedHashMap<String, Cached<Pair<Table, Table>>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached<Pair<Table, Table>>>?): Boolean = size > MAX_DIV_CACHE
    }

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val division = divisionAt(req.center.lat, req.center.lng) ?: return null
        val to = req.window.end.withDayOfMonth(1)
        val from = to.minusMonths(LOOKBACK_MONTHS)
        val (countsTable, rateTable) = divisionTables(division, from, to) ?: return null
        val stateRates = stateRates(from, to) ?: return null

        // Newest 12 months present in division counts, division rates and statewide rates together.
        val dates = countsTable.rows.keys
            .filter { it in rateTable.rows && it in stateRates.rows }
            .sorted()
            .takeLast(12)
        if (dates.size < 12) return null

        fun sumInt(table: Table, vararg cols: String): Int =
            dates.sumOf { d ->
                val row = table.rows.getValue(d)
                cols.sumOf { c -> table.columns[c]?.let { row.getOrNull(it) }?.roundToInt() ?: 0 }
            }

        fun sumRatePer1000(table: Table, vararg cols: String): Double =
            dates.sumOf { d ->
                val row = table.rows.getValue(d)
                cols.sumOf { c -> table.columns[c]?.let { row.getOrNull(it) } ?: 0.0 }
            } / 100.0

        val allCount = sumInt(countsTable, "all_offences")
        val allRatePer100k = dates.sumOf { d ->
            val row = rateTable.rows.getValue(d)
            rateTable.columns["all_offences"]?.let { row.getOrNull(it) } ?: 0.0
        }
        val residents = if (allCount > 0 && allRatePer100k > 0.0) {
            Math.round(allCount * 100_000.0 / allRatePer100k).toInt().takeIf { it > 0 }
        } else {
            null
        } ?: return null

        val counts = mapOf(
            SafetyCategory.VIOLENCE to sumInt(countsTable, "homicide_murder", "homicide_other", "assault", "sexual"),
            SafetyCategory.ROBBERY to sumInt(countsTable, "robbery"),
            SafetyCategory.VEHICLE to sumInt(countsTable, "unlawful_use_of_motor_vehicle"),
            SafetyCategory.THEFT_PERSON to sumInt(countsTable, "other_theft_excl_unlawful_entry"),
            SafetyCategory.WEAPONS to sumInt(countsTable, "weapons_act"),
        )
        val reference = mapOf(
            SafetyCategory.VIOLENCE to sumRatePer1000(stateRates, "homicide_murder", "homicide_other", "assault", "sexual"),
            SafetyCategory.ROBBERY to sumRatePer1000(stateRates, "robbery"),
            SafetyCategory.VEHICLE to sumRatePer1000(stateRates, "unlawful_use_of_motor_vehicle"),
            SafetyCategory.THEFT_PERSON to sumRatePer1000(stateRates, "other_theft_excl_unlawful_entry"),
            SafetyCategory.WEAPONS to sumRatePer1000(stateRates, "weapons_act"),
        )
        val period = "${SafetyScorer.monthLabel(dates.first())} to ${SafetyScorer.monthLabel(dates.last())}"
        val areaName = titleCase(division)
        return AreaData(
            sourceId = id,
            areaName = areaName,
            unit = AreaUnit.PRECINCT,
            counts = counts,
            residents = residents,
            referencePer1000 = reference,
            referenceName = "the Queensland rate",
            period = period,
            generalTheft = true,
            compare = true,
            // The page heads the figures "Police division: Cairns"; without this it calls a division a city.
            levelLabel = "police division level",
        )
    }

    private suspend fun divisionAt(lat: Double, lng: Double): String? {
        val f = { d: Double -> String.format(Locale.ROOT, "%.5f", d) }
        val body = fetcher.get(
            "$BOUNDARIES/query?geometry=${f(lng)},${f(lat)}&geometryType=esriGeometryPoint&inSR=4326" +
                "&spatialRel=esriSpatialRelIntersects&outFields=NAME&returnGeometry=false&f=json",
        ) ?: return null
        val features = parseObject(body)?.get("features") as? JsonArray ?: return null
        val hit = features.ifEmpty { throw OutsideCoverage() }.first() as? JsonObject
        return (hit?.get("attributes") as? JsonObject)?.s("NAME")?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT)
    }

    private suspend fun stateRates(from: LocalDate, to: LocalDate): Table? {
        val fresh = stateCache?.takeIf { isFresh(it.atMs) }?.value
        if (fresh != null) return fresh
        return stateLock.withLock {
            stateCache?.takeIf { isFresh(it.atMs) }?.value ?: run {
                val url = "$API_BASE/qld/All/$from/$to/rates?ids=$IDS"
                fetcher.get(url)?.let(::parseTable)?.also { stateCache = Cached(clock(), it) }
            }
        }
    }

    private suspend fun divisionTables(division: String, from: LocalDate, to: LocalDate): Pair<Table, Table>? {
        val cacheKey = "$division|$from|$to"
        synchronized(divCache) { divCache[cacheKey]?.takeIf { isFresh(it.atMs) }?.value }?.let { return it }
        return divLock.withLock {
            synchronized(divCache) { divCache[cacheKey]?.takeIf { isFresh(it.atMs) }?.value }?.let { return@withLock it }
            val encoded = URLEncoder.encode(division, "UTF-8").replace("+", "%20")
            val numbers = fetcher.get("$API_BASE/division/$encoded/$from/$to/numbers?ids=$IDS")?.let(::parseTable) ?: return@withLock null
            val rates = fetcher.get("$API_BASE/division/$encoded/$from/$to/rates")?.let(::parseTable) ?: return@withLock null
            (numbers to rates).also { synchronized(divCache) { divCache[cacheKey] = Cached(clock(), it) } }
        }
    }

    private fun isFresh(atMs: Long): Boolean = clock() - atMs in 0 until CACHE_MS

    internal fun parseTable(body: String): Table? {
        val obj = parseObject(body) ?: return null
        val schema = (obj["schema"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: return null
        val data = obj["data"] as? JsonArray ?: return null
        if (schema.size < 2 || schema[0] != "offence_date") return null
        val columns = HashMap<String, Int>(schema.size)
        for (i in 1 until schema.size) columns[schema[i]] = i - 1
        val rows = LinkedHashMap<LocalDate, DoubleArray>()
        for (el in data) {
            val arr = el as? JsonArray ?: continue
            if (arr.size < schema.size) continue
            val dateStr = (arr[0] as? JsonPrimitive)?.contentOrNull ?: continue
            val date = runCatching { LocalDate.parse(dateStr) }.getOrNull() ?: continue
            val vals = DoubleArray(schema.size - 1) { i ->
                (arr[i + 1] as? JsonPrimitive)?.doubleOrNull ?: 0.0
            }
            rows[date] = vals
        }
        return if (rows.isEmpty()) null else Table(columns, rows)
    }

    private fun titleCase(upper: String): String =
        upper.lowercase(Locale.ROOT).replace(Regex("(^|[ -])[a-z]")) { it.value.uppercase(Locale.ROOT) }

    companion object {
        const val BOUNDARIES = "https://services1.arcgis.com/vkTwD8kHw2woKBqV/arcgis/rest/services/QPS_Divisions_RO/FeatureServer/0"
        const val API_BASE = "https://stats.mypolice.qld.gov.au/api/v1/offences"
        const val IDS = "homicide_murder,homicide_other,assault,sexual,robbery,unlawful_use_of_motor_vehicle,other_theft_excl_unlawful_entry,weapons_act"
        const val CACHE_MS = 7L * 24 * 3_600_000
        private const val LOOKBACK_MONTHS = 16L
        private const val MAX_DIV_CACHE = 64
    }
}
