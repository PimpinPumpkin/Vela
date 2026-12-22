package app.vela.core.area

import app.vela.core.weather.Sky
import app.vela.core.weather.SkyPolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.math.roundToInt

object ClimateIcons {
    fun fromRainAndTemp(highC: Double, lowC: Double, rainMm: Double?, rainyDays: Int?): WeatherIconKind {
        if (rainyDays != null) {
            return when {
                highC <= 1.0 && rainyDays >= 2 -> WeatherIconKind.SNOW
                highC <= 3.0 && lowC <= -2.0 && rainyDays >= 3 -> WeatherIconKind.SNOW
                // Google's own table (Abbotsford: 10+ rainy days shows rain, a warm month
                // with up to 9 shows sun, whatever the millimeters).
                rainyDays >= RAIN_DAYS -> WeatherIconKind.RAIN
                highC >= WARM_C && rainyDays <= RAIN_DAYS - 1 -> WeatherIconKind.SUNNY
                rainyDays <= 3 && highC >= 18.0 -> WeatherIconKind.SUNNY
                rainyDays <= 5 -> WeatherIconKind.PARTLY_CLOUDY
                else -> WeatherIconKind.CLOUDY
            }
        }
        if (rainMm != null) {
            return when {
                highC <= 1.0 && rainMm > 0.0 -> WeatherIconKind.SNOW
                rainMm >= 80.0 -> WeatherIconKind.RAIN
                rainMm >= 30.0 -> WeatherIconKind.CLOUDY
                highC >= 18.0 -> WeatherIconKind.SUNNY
                else -> WeatherIconKind.PARTLY_CLOUDY
            }
        }
        return when {
            highC <= 1.0 -> WeatherIconKind.SNOW
            highC >= 22.0 -> WeatherIconKind.SUNNY
            highC >= 16.0 -> WeatherIconKind.PARTLY_CLOUDY
            else -> WeatherIconKind.CLOUDY
        }
    }

    /** Rainy days at or above this show rain; a month at or above [WARM_C] with fewer shows sun. */
    const val RAIN_DAYS = 10
    const val WARM_C = 20.0

    /** [fromRainAndTemp] plus the snowy days Google's Snowfall table carries: a month with at
     *  least 4 snowy days and no more rainy than snowy days shows snow. */
    fun fromClimate(highC: Double, lowC: Double, rainMm: Double?, rainyDays: Int?, snowyDays: Int?): WeatherIconKind {
        if (snowyDays != null && snowyDays >= 4 && snowyDays >= (rainyDays ?: 0)) return WeatherIconKind.SNOW
        return fromRainAndTemp(highC, lowC, rainMm, rainyDays)
    }

    fun fromWeatherCode(code: Int, highC: Double, lowC: Double, rainMm: Double?, rainyDays: Int?): WeatherIconKind {
        if (rainyDays != null) return fromRainAndTemp(highC, lowC, rainMm, rainyDays)
        return when (SkyPolicy.skyFor(code, null)) {
            Sky.CLEAR -> WeatherIconKind.SUNNY
            Sky.PARTLY -> WeatherIconKind.PARTLY_CLOUDY
            Sky.SNOW -> WeatherIconKind.SNOW
            Sky.RAIN, Sky.DRIZZLE, Sky.THUNDER -> WeatherIconKind.RAIN
            else -> WeatherIconKind.CLOUDY
        }
    }
}

object ClimateOrder {
    val monthLabels = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    val monthFull = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )

    fun labelFor(month: Int): String = monthLabels.getOrNull(month - 1) ?: month.toString()
    fun monthNumber(label: String?): Int? {
        val t = label?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val shortIdx = monthLabels.indexOfFirst { it.equals(t, ignoreCase = true) }
        if (shortIdx >= 0) return shortIdx + 1
        val fullIdx = monthFull.indexOfFirst { it.equals(t, ignoreCase = true) }
        if (fullIdx >= 0) return fullIdx + 1
        // Prefix match for "Sept" etc.
        val pref = monthFull.indexOfFirst { it.startsWith(t, ignoreCase = true) && t.length >= 3 }
        return if (pref >= 0) pref + 1 else null
    }

    fun startingAt(rows: List<MonthlyClimate>, currentMonth: Int): List<MonthlyClimate> {
        if (rows.isEmpty()) return rows
        val start = currentMonth.coerceIn(1, 12)
        val byMonth = rows.associateBy { it.month }
        if (byMonth.size != rows.size) return rows.sortedBy { it.month }
        return (0 until 12).mapNotNull { offset -> byMonth[((start - 1 + offset) % 12) + 1] }
            .ifEmpty { rows.sortedBy { it.month } }
    }
}

object ClimatePolicy {
    fun choose(search: ClimateTable?, openMeteo: ClimateTable?): ClimateTable? {
        if (search != null && search.rows.size == 12) return search
        if (openMeteo != null && openMeteo.rows.size == 12) return openMeteo
        return null
    }
}

object SearchClimateParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(hydrated: String, currentMonth: Int): ClimateTable? {
        if (hydrated.isBlank()) return null
        // Try the input as-is first: valid JSON already contains \" inside strings,
        // and blanket-unescaping would break its quotes. Only unescape as a fallback.
        parseUnescaped(hydrated, currentMonth)?.let { return it }
        if (!hydrated.contains("\\\"")) return null
        val unescaped = hydrated.replace("\\\"", "\"").replace("\\\\", "\\")
        return parseUnescaped(unescaped, currentMonth)
    }

    private fun parseUnescaped(hydrated: String, currentMonth: Int): ClimateTable? {
        val tempBlock = extractBlock(hydrated, "\"Temperatures\"") ?: return null
        val tempRoot = runCatching { json.parseToJsonElement(tempBlock) }.getOrNull() ?: return null
        // The block holds the table in the page's own unit and again in Celsius and Fahrenheit (a US
        // session shows Fahrenheit first): take the Celsius set, else convert a Fahrenheit one.
        val (tempRows, fahrenheit) = pickUnitRows(tempRoot, "celsius", "fahrenheit") ?: return null
        val highs = HashMap<Int, Double>()
        val lows = HashMap<Int, Double>()
        fun c(v: Double) = if (fahrenheit) (v - 32.0) * 5.0 / 9.0 else v
        for (row in tempRows) {
            val month = ClimateOrder.monthNumber(row.stringAt(0)) ?: continue
            // Row: [label, [meanText, mean], [lowText, low], [highText, high], text]
            val low = row.numberAt(2, 1) ?: continue
            val high = row.numberAt(3, 1) ?: continue
            lows[month] = c(low)
            highs[month] = c(high)
        }
        if (highs.size != 12 || lows.size != 12) return null
        val rainMm = HashMap<Int, Double>()
        val rainyDays = HashMap<Int, Int>()
        extractBlock(hydrated, "\"Rainfall\"")?.let { block ->
            val root = runCatching { json.parseToJsonElement(block) }.getOrNull()
            val (rows, inches) = root?.let { pickUnitRows(it, "millimeter", "inch") } ?: (emptyList<JsonArray>() to false)
            for (row in rows) {
                val month = ClimateOrder.monthNumber(row.stringAt(0)) ?: continue
                // Rainfall row: [label, [mmText, mm], days, text]
                row.numberAt(1, 1)?.let { rainMm[month] = if (inches) it * 25.4 else it }
                row.intAt(2)?.let { rainyDays[month] = it }
            }
        }
        val snowyDays = HashMap<Int, Int>()
        extractBlock(hydrated, "\"Snowfall\"")?.let { block ->
            val root = runCatching { json.parseToJsonElement(block) }.getOrNull()
            for (row in root?.let { findMonthlyRows(it) }.orEmpty()) {
                val month = ClimateOrder.monthNumber(row.stringAt(0)) ?: continue
                // Snowfall row: [label, [mmText, mm], days, text]
                row.intAt(2)?.let { snowyDays[month] = it }
            }
        }
        val rows = (1..12).map { month ->
            val high = highs.getValue(month)
            val low = lows.getValue(month)
            val rain = rainMm[month]
            val days = rainyDays[month]
            MonthlyClimate(
                month = month,
                monthLabel = ClimateOrder.labelFor(month),
                highC = high,
                lowC = low,
                rainMm = rain,
                rainyDays = days,
                popularity = null,
                icon = ClimateIcons.fromClimate(high, low, rain, days, snowyDays[month]),
            )
        }
        return ClimateTable(ClimateOrder.startingAt(rows, currentMonth), ClimateSource.SEARCH)
    }

    /** Why [parse] found no table, for the log: the first missing piece. */
    fun whyNot(hydrated: String): String {
        if (hydrated.isBlank()) return "empty"
        val plain = hydrated.contains("\"Temperatures\"")
        val escaped = hydrated.contains("\\\"Temperatures\\\"")
        if (!plain && !escaped) return if (hydrated.contains("Temperatures")) "marker-text-only" else "no-marker"
        val text = if (plain) hydrated else hydrated.replace("\\\"", "\"").replace("\\\\", "\\")
        val block = extractBlock(text, "\"Temperatures\"") ?: return "no-month-block"
        val root = runCatching { json.parseToJsonElement(block) }.getOrNull() ?: return "bad-json"
        val rows = findMonthlyRows(root) ?: return "no-12-rows"
        return "rows-incomplete(${rows.size})"
    }

    /** Enclosing array for [marker]: first valid block across all occurrences. */
    internal fun extractBlock(text: String, marker: String): String? {
        var pos = 0
        while (true) {
            val idx = text.indexOf(marker, pos)
            if (idx < 0) return null
            val start = findEnclosing(text, idx)
            if (start != null) {
                extractBalanced(text, start)?.let { block ->
                    val root = runCatching { json.parseToJsonElement(block) }.getOrNull()
                    if (root != null && findMonthlyRows(root) != null) return block
                }
            }
            pos = idx + marker.length
        }
    }

    private fun findEnclosing(text: String, idx: Int): Int? {
        var depth = 0
        for (i in idx - 1 downTo 0) {
            when (text[i]) {
                ']' -> depth++
                '[' -> {
                    if (depth == 0) return i
                    depth--
                }
            }
        }
        return null
    }

    private fun extractBalanced(text: String, start: Int): String? {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
            } else {
                when (c) {
                    '"' -> inString = true
                    '[' -> depth++
                    ']' -> {
                        depth--
                        if (depth == 0) return text.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }

    /** Every 12-month row set under [element], in document order. */
    internal fun allMonthlyRows(element: JsonElement, out: MutableList<List<JsonArray>> = ArrayList()): List<List<JsonArray>> {
        if (element is JsonArray) {
            val isSet = element.size == 12 && element.all { it is JsonArray } &&
                element.mapNotNull { ClimateOrder.monthNumber(it.stringAt(0)) }.size >= 6
            if (isSet) { out += element.filterIsInstance<JsonArray>(); return out }
            for (child in element) allMonthlyRows(child, out)
        } else if (element is JsonObject) {
            for ((_, v) in element) allMonthlyRows(v, out)
        }
        return out
    }

    /** The row set whose sentences name [metric] ("celsius", "millimeter"), with false; else one
     *  naming [imperial] with true (the caller converts); else the first set as metric. */
    internal fun pickUnitRows(root: JsonElement, metric: String, imperial: String): Pair<List<JsonArray>, Boolean>? {
        val sets = allMonthlyRows(root)
        if (sets.isEmpty()) return null
        fun says(set: List<JsonArray>, word: String) = set.any { row ->
            row.lastOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull }?.lowercase()?.contains(word) == true
        }
        sets.firstOrNull { says(it, metric) }?.let { return it to false }
        sets.firstOrNull { says(it, imperial) }?.let { return it to true }
        return sets.first() to false
    }

    internal fun findMonthlyRows(element: JsonElement): List<JsonArray>? {
        if (element is JsonArray) {
            val candidate = element.takeIf { arr ->
                arr.size in 1..20 && arr.all { it is JsonArray } &&
                    arr.mapNotNull { ClimateOrder.monthNumber(it.stringAt(0)) }.size >= 6
            }
            if (candidate != null && candidate.size == 12) return candidate.filterIsInstance<JsonArray>()
            for (child in element) findMonthlyRows(child)?.let { return it }
        } else if (element is JsonObject) {
            for ((_, v) in element) findMonthlyRows(v)?.let { return it }
        }
        return null
    }
}

object OpenMeteoClimateParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(body: String, currentMonth: Int): ClimateTable? {
        if (body.isBlank()) return null
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
        val daily = root["daily"] as? JsonObject ?: return null
        val times = daily.strings("time") ?: return null
        val maxs = daily.numbers("temperature_2m_max") ?: return null
        val mins = daily.numbers("temperature_2m_min") ?: return null
        if (times.isEmpty() || times.size != maxs.size || times.size != mins.size) return null
        val precips = daily.numbersNullable("precipitation_sum")
        val codes = daily.intsNullable("weather_code")
        val highByMonth = HashMap<Int, MutableList<Double>>()
        val lowByMonth = HashMap<Int, MutableList<Double>>()
        // Rainfall: sum per year-month, then average the yearly totals.
        val rainByYearMonth = HashMap<String, Double>()
        val rainyByYearMonth = HashMap<String, Int>()
        val codeByMonth = HashMap<Int, MutableList<Int>>()
        for (i in times.indices) {
            val date = times[i]
            if (date.length < 7) continue
            val month = date.substring(5, 7).toIntOrNull() ?: continue
            val yearMonth = date.substring(0, 7)
            val high = maxs.getOrNull(i) ?: continue
            val low = mins.getOrNull(i) ?: continue
            highByMonth.getOrPut(month) { mutableListOf() }.add(high)
            lowByMonth.getOrPut(month) { mutableListOf() }.add(low)
            if (precips != null) {
                val p = precips.getOrNull(i)
                if (p != null) {
                    rainByYearMonth[yearMonth] = (rainByYearMonth[yearMonth] ?: 0.0) + p
                    // 2 mm, not 1: reanalysis drizzle at 1 mm counted 12 June days in a
                    // place Google's station normals give 8 (Abbotsford, 2021-2025).
                    if (p >= RAINY_DAY_MM) rainyByYearMonth[yearMonth] = (rainyByYearMonth[yearMonth] ?: 0) + 1
                }
            }
            codes?.getOrNull(i)?.let { codeByMonth.getOrPut(month) { mutableListOf() }.add(it) }
        }
        if ((1..12).any { highByMonth[it].isNullOrEmpty() || lowByMonth[it].isNullOrEmpty() }) return null
        fun rainTotal(month: Int): Double? {
            val totals = rainByYearMonth.filterKeys { it.substring(5, 7).toIntOrNull() == month }.values
            return if (totals.isEmpty()) null else totals.average()
        }
        fun rainyAvg(month: Int): Int? {
            // Months seen in the rain map may have zero rainy days in dry years; count all year-month keys for the month.
            val keys = rainByYearMonth.keys.filter { it.substring(5, 7).toIntOrNull() == month }
            if (keys.isEmpty()) return null
            val vals = keys.map { rainyByYearMonth[it] ?: 0 }
            return vals.average().roundToInt()
        }
        val rows = (1..12).map { month ->
            val high = highByMonth.getValue(month).average()
            val low = lowByMonth.getValue(month).average()
            val rain = if (precips == null) null else rainTotal(month)
            val rainy = if (precips == null) null else rainyAvg(month)
            val modeCode = codeByMonth[month]?.groupingBy { it }?.eachCount()?.maxByOrNull { it.value }?.key
            val icon = if (modeCode != null && rainy == null) {
                ClimateIcons.fromWeatherCode(modeCode, high, low, rain, null)
            } else {
                ClimateIcons.fromRainAndTemp(high, low, rain, rainy)
            }
            MonthlyClimate(
                month = month,
                monthLabel = ClimateOrder.labelFor(month),
                highC = round1(high),
                lowC = round1(low),
                rainMm = rain?.let { round1(it) },
                rainyDays = rainy,
                popularity = null,
                icon = icon,
            )
        }
        return ClimateTable(ClimateOrder.startingAt(rows, currentMonth), ClimateSource.OPEN_METEO)
    }

    private fun round1(value: Double): Double = (value * 10).roundToInt() / 10.0

    const val RAINY_DAY_MM = 2.0
}

internal fun JsonElement.stringAt(index: Int): String? =
    (this as? JsonArray)?.getOrNull(index)?.let { (it as? JsonPrimitive)?.contentOrNull }

internal fun JsonArray.numberAt(outer: Int, inner: Int): Double? {
    val arr = getOrNull(outer) as? JsonArray ?: return null
    return (arr.getOrNull(inner) as? JsonPrimitive)?.doubleOrNull
}

internal fun JsonArray.intAt(index: Int): Int? =
    (getOrNull(index) as? JsonPrimitive)?.intOrNull

internal fun JsonObject.strings(key: String): List<String>? =
    (this[key] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull ?: return null }

internal fun JsonObject.numbers(key: String): List<Double?>? =
    (this[key] as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull }

internal fun JsonObject.numbersNullable(key: String): List<Double?>? = numbers(key)

internal fun JsonObject.intsNullable(key: String): List<Int?>? =
    (this[key] as? JsonArray)?.map { (it as? JsonPrimitive)?.intOrNull }

