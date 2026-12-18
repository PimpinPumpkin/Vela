package app.vela.core.safety

import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Reads the result rows of a public Power BI report's `querydata` call (the compact "DSR" shape the report's own page
 * draws from): each row lists only the cells that changed since the row before ([R] bit = repeat, [Ø] bit = null), and
 * a text column may hold indexes into the shape's `ValueDicts`. Returns one list per row, null when the reply is not
 * that shape. Values are String or Double.
 */
internal object PowerBiRows {
    private val NUMBER = Regex("-?\\d+(\\.\\d+)?")

    fun decode(body: String): List<List<Any?>>? {
        val root = parseObject(body) ?: return null
        val data = (((root["results"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("result") as? JsonObject)?.get("data") as? JsonObject ?: return null
        val ds = ((data["dsr"] as? JsonObject)?.get("DS") as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        val dicts = ds["ValueDicts"] as? JsonObject
        val dm = (((ds["PH"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("DM0") as? JsonArray) ?: return emptyList()
        var dictOf: List<String?> = emptyList()
        var prev: List<Any?> = emptyList()
        val out = ArrayList<List<Any?>>()
        for (e in dm) {
            val row = e as? JsonObject ?: continue
            (row["S"] as? JsonArray)?.let { s -> dictOf = s.map { (it as? JsonObject)?.s("DN") } }
            val n = dictOf.size
            if (n == 0) return null
            val c = row["C"] as? JsonArray ?: JsonArray(emptyList())
            val repeat = row["R"].dbl()?.toInt() ?: 0
            val nulls = row["Ø"].dbl()?.toInt() ?: 0
            val cells = ArrayList<Any?>(n)
            var k = 0
            for (i in 0 until n) {
                cells += when {
                    (repeat shr i) and 1 == 1 -> prev.getOrNull(i)
                    (nulls shr i) and 1 == 1 -> null
                    else -> {
                        val v = c.getOrNull(k++)
                        val dn = dictOf[i]
                        // A dictionary column holds an index into the shape's dictionary; a cell the shape wrote out in full stays as it is.
                        val cell = if (dn != null && v is kotlinx.serialization.json.JsonPrimitive && !v.isString) (dicts?.get(dn) as? JsonArray)?.getOrNull(v.dbl()?.toInt() ?: -1) else v
                        cell.str()?.let { s -> if (NUMBER.matches(s)) s.toDouble() else s }
                    }
                }
            }
            out += cells
            prev = cells
        }
        return out
    }
}

/**
 * A Canadian city's community level: the city police service's Community Safety Dashboard is a public Power BI report that
 * reads its numbers from keyless `querydata` calls (the key is in the page's own embed address, data.calgarypolice.ca).
 * The place's community comes from the City's boundary table on data.calgary.ca (a point-in-polygon `intersects`
 * query), the 12 latest months of its counts by category and the city's own totals come from the report, and residents
 * from the report's population table. Non-domestic assaults and other violence = violence, street and commercial
 * robbery = robbery, theft of and from vehicles = vehicle (no theft-from-person, bike or weapons category exists).
 * The reference is the city's rate per 1,000 residents over the same months; the scorer then adjusts for activity.
 */
class CpsCommunitySource(
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
) : SafetySource {
    override val id = "cps-communities"
    override val attribution = "Calgary Police Service, Community Safety Dashboard; City of Calgary open data"

    private class CityRef(val year: Int, val atMs: Long, val months: List<Int>, val totals: Map<SafetyCategory, Int>, val residents: Int, val populations: Map<String, Int>)

    @Volatile private var cityRef: CityRef? = null

    private fun category(name: String): SafetyCategory? = when {
        name.startsWith("Assault") || name.startsWith("Violence") -> SafetyCategory.VIOLENCE
        name.endsWith("Robbery") -> SafetyCategory.ROBBERY
        name.startsWith("Theft FROM Vehicle") || name.startsWith("Theft OF Vehicle") -> SafetyCategory.VEHICLE
        else -> null
    }

    private fun query(entity: String, columns: List<String>, measure: String?, where: List<Pair<String, List<String>>>): String {
        val select = buildJsonArray {
            columns.forEach { p -> add(buildJsonObject { putJsonObject("Column") { putJsonObject("Expression") { putJsonObject("SourceRef") { put("Source", "c") } }; put("Property", p) }; put("Name", p) }) }
            if (measure != null) add(buildJsonObject { putJsonObject("Measure") { putJsonObject("Expression") { putJsonObject("SourceRef") { put("Source", "c") } }; put("Property", measure) }; put("Name", measure) })
        }
        val n = columns.size + (if (measure != null) 1 else 0)
        val cmd = buildJsonObject {
            putJsonObject("SemanticQueryDataShapeCommand") {
                putJsonObject("Query") {
                    put("Version", 2)
                    putJsonArray("From") { add(buildJsonObject { put("Name", "c"); put("Entity", entity); put("Type", 0) }) }
                    put("Select", select)
                    if (where.isNotEmpty()) putJsonArray("Where") {
                        where.forEach { (prop, values) ->
                            add(buildJsonObject {
                                putJsonObject("Condition") {
                                    putJsonObject("In") {
                                        putJsonArray("Expressions") { add(buildJsonObject { putJsonObject("Column") { putJsonObject("Expression") { putJsonObject("SourceRef") { put("Source", "c") } }; put("Property", prop) } }) }
                                        putJsonArray("Values") { values.forEach { v -> add(buildJsonArray { add(buildJsonObject { putJsonObject("Literal") { put("Value", v) } }) }) } }
                                    }
                                }
                            })
                        }
                    }
                }
                putJsonObject("Binding") {
                    putJsonObject("Primary") { putJsonArray("Groupings") { add(buildJsonObject { putJsonArray("Projections") { for (i in 0 until n) add(kotlinx.serialization.json.JsonPrimitive(i)) } }) } }
                    putJsonObject("DataReduction") { put("DataVolume", 4); putJsonObject("Primary") { putJsonObject("Window") { put("Count", 30000) } } }
                    put("Version", 1)
                }
            }
        }
        return buildJsonObject {
            put("version", "1.0.0")
            putJsonArray("queries") { add(buildJsonObject { putJsonObject("Query") { putJsonArray("Commands") { add(cmd) } }; put("QueryId", "") }) }
            putJsonArray("cancelQueries") {}
            put("modelId", MODEL_ID)
        }.toString()
    }

    private suspend fun run(body: String): List<List<Any?>>? =
        fetcher.get(QUERY_URL, mapOf("X-PowerBI-ResourceKey" to RESOURCE_KEY, "Origin" to "https://app.powerbi.com", "Referer" to "https://app.powerbi.com/"), body)?.let { PowerBiRows.decode(it) }

    /** (year * 100 + month) to the category counts of one month, from rows of Category, Year, Month, Total Crime. */
    private fun byMonth(rows: List<List<Any?>>): Map<Int, Map<SafetyCategory, Int>> {
        val m = HashMap<Int, HashMap<SafetyCategory, Int>>()
        for (r in rows) {
            val cat = (r.getOrNull(0) as? String)?.let { category(it) } ?: continue
            val y = (r.getOrNull(1) as? Double)?.toInt() ?: continue
            val mo = (r.getOrNull(2) as? Double)?.toInt()?.takeIf { it in 1..12 } ?: continue
            val n = (r.getOrNull(3) as? Double)?.toInt() ?: continue
            m.getOrPut(y * 100 + mo) { HashMap() }.merge(cat, n, Int::plus)
        }
        return m
    }

    private val cityLock = kotlinx.coroutines.sync.Mutex()

    /** Three calendar years so the 12 newest months exist in January and February too, while the report lags a month or two. */
    private fun yearLiterals(year: Int) = listOf("${year - 2}L", "${year - 1}L", "${year}L")

    private suspend fun city(year: Int): CityRef? {
        fun fresh() = cityRef?.takeIf { it.year == year && clock() - it.atMs in 0 until CITY_TTL_MS }
        fresh()?.let { return it }
        return cityLock.withLock { fresh() ?: cityUncached(year) }
    }

    private suspend fun cityUncached(year: Int): CityRef? {
        cityRef?.takeIf { it.year == year && clock() - it.atMs in 0 until CITY_TTL_MS }?.let { return it }
        val years = yearLiterals(year)
        val rows = run(query("Community Crime", listOf("Category", "Year", "Month"), "Total Crime", listOf("Year" to years))) ?: return null
        val pop = run(query("Population_Community", listOf("Community", "Total Population"), null, emptyList())) ?: return null
        val monthly = byMonth(rows)
        val months = monthly.filterValues { it.values.sum() > 0 }.keys.sortedDescending().take(12)
        if (months.size < 12) return null
        val totals = HashMap<SafetyCategory, Int>()
        for (m in months) monthly.getValue(m).forEach { (c, n) -> totals.merge(c, n, Int::plus) }
        val populations = HashMap<String, Int>()
        for (r in pop) {
            val name = r.getOrNull(0) as? String ?: continue
            val n = (r.getOrNull(1) as? Double)?.toInt() ?: continue
            populations[name.uppercase()] = n
        }
        val residents = populations.values.sum()
        if (residents <= 0) return null
        return CityRef(year, clock(), months, totals, residents, populations).also { cityRef = it }
    }

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val f = { d: Double -> "%.6f".format(java.util.Locale.ROOT, d) }
        val where = "intersects(multipolygon,'POINT(${f(req.center.lng)} ${f(req.center.lat)})')"
        val comm = (fetcher.get("$BOUNDARY?\$select=${enc("name,class")}&\$where=${enc(where)}")?.let { parseArray(it) })
            ?.mapNotNull { it as? JsonObject }?.let { l -> l.firstOrNull { it.s("class") == "Residential" } ?: l.firstOrNull() }?.s("name")?.uppercase() ?: return null
        val ref = city(req.window.end.year) ?: return null
        val residents = ref.populations[comm]?.takeIf { it > 0 } ?: return null
        val years = yearLiterals(req.window.end.year)
        val rows = run(query("Community Crime", listOf("Category", "Year", "Month"), "Total Crime", listOf("Community2" to listOf("'${comm.replace("'", "''")}'"), "Year" to years))) ?: return null
        val monthly = byMonth(rows)
        if (ref.months.none { monthly[it]?.isNotEmpty() == true }) return null
        val counts = HashMap<SafetyCategory, Int>()
        for (m in ref.months) monthly[m]?.forEach { (c, n) -> counts.merge(c, n, Int::plus) }
        val first = ref.months.min()
        val last = ref.months.max()
        fun label(ym: Int) = java.time.LocalDate.of(ym / 100, ym % 100, 1).let { SafetyScorer.monthLabel(it) }
        val per1000 = ref.totals.mapValues { (_, n) -> n * 1000.0 / ref.residents }
        val tracked = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE)
        for (c in tracked) counts.putIfAbsent(c, 0)
        return AreaData(id, titleCase(comm), AreaUnit.NEIGHBOURHOOD, counts, residents, per1000, "the city rate", "${label(first)} to ${label(last)}", tracked)
    }

    companion object {
        const val QUERY_URL = "https://wabi-canada-central-api.analysis.windows.net/public/reports/querydata?synchronous=true"
        const val RESOURCE_KEY = "4c340269-c5bf-4aff-8c9e-5ca7b2cbf670"
        const val MODEL_ID = 5197192
        const val BOUNDARY = "https://data.calgary.ca/resource/surr-xmvs.json"
        const val CITY_TTL_MS = 6L * 3_600_000

        /** "DOWNTOWN COMMERCIAL CORE" to "Downtown Commercial Core"; separators ("/", "-") keep the next letter upper case. */
        internal fun titleCase(s: String): String {
            val sb = StringBuilder()
            var up = true
            for (ch in s.lowercase()) {
                sb.append(if (up) ch.uppercaseChar() else ch)
                up = ch == ' ' || ch == '/' || ch == '-' || ch == '(' || ch == '.'
            }
            return sb.toString()
        }
    }
}
