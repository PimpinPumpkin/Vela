package app.vela.core.safety

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.time.LocalDate

/**
 * One Socrata table of offences with point coordinates. [textFields] are joined and run through [OffenceMapper];
 * [locationField] is the point column `within_circle` reads (null when the table only has text latitude/longitude
 * columns, then a bounding box compared as text is used, exact because the digits before the point have a fixed
 * length within one city and a city's box never straddles the equator or the prime meridian; the scorer applies the exact distance); [lagMonths] is how far behind today the table's newest rows run; [timeField] is a separate "HH:MM:SS" column when the
 * date column has no time of day (otherwise the hour comes from the date's own time); [numericBox] is true when the
 * latitude/longitude columns are Socrata numbers (then the box compares numerically, low <= high, instead of the
 * text comparison text columns need for negative longitudes); [pointCoords] is true when the coordinates live
 * only inside the point column itself (then each row's point object is read, {"latitude","longitude"} or
 * GeoJSON {"coordinates":[lng,lat]}, instead of the [latField]/[lngField] columns).
 */
class SocrataTable(
    val domain: String,
    val id: String,
    val dateField: String,
    val latField: String,
    val lngField: String,
    val locationField: String?,
    val textFields: List<String>,
    val timeField: String? = null,
    val lagMonths: Int = 0,
    val numericBox: Boolean = false,
    val pointCoords: Boolean = false,
    /** The case number of a table with one row per person involved: a case counts once per category (Kansas City: 3,305 robbery rows of 2025 are 1,045 cases, the FBI has 1,036). */
    val caseField: String? = null,
)

/**
 * The ids of a source that opens a new table every January. [known] are the years in the code; a later year of the window is looked up in the portal's own list ([find]) and kept, and while it is
 * not there (Kansas City opened 2026 on January 7) asked for again after a day: until then the known tables answer, and twelve months reach back into them.
 */
class YearTables(private val known: Map<Int, String>, private val clock: () -> Long = System::currentTimeMillis, private val find: suspend (Int) -> String?) {
    private val found = java.util.concurrent.ConcurrentHashMap<Int, String>()
    private val asked = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    suspend fun ids(window: SafetyWindow): List<String> = (window.priorStart.year..window.end.year).mapNotNull { y -> known[y] ?: found[y] ?: look(y) }

    private suspend fun look(y: Int): String? {
        if (y < known.keys.max() || asked[y]?.let { clock() - it in 0 until 24L * 3_600_000 } == true) return null
        asked[y] = clock()
        return find(y)?.also { found[y] = it }
    }
}

/**
 * Socrata open-data portals (NYC, Chicago, San Francisco, Seattle): `within_circle` over the 24 months before the
 * window end, one request per table (the tables of one city, e.g. NYC's historic and year-to-date, are queried
 * one after the other, and all must answer: a city with one table missing would be scored on part of a year). Newest rows
 * first, row cap [LIMIT]; a full page marks the data truncated (counts are then lower bounds and no trend is drawn).
 * No row at all in 24 months is "no data here" (outside the force's area), never a quiet place.
 */
class SocrataSource(
    override val id: String,
    override val attribution: String,
    private val fetcher: SafetyFetcher,
    private val tables: List<SocrataTable>,
    private val tracked: Set<SafetyCategory> = ALL_CATEGORIES,
    /** The tables of a window, for a portal with one table a year ([YearTables]); null = [tables] whatever the date. */
    private val yearly: (suspend (SafetyWindow) -> List<SocrataTable>)? = null,
) : SafetySource {
    fun url(t: SocrataTable, req: SafetyRequest): String {
        val sel = (listOf(t.dateField, t.latField, t.lngField) + t.textFields + listOfNotNull(t.timeField, t.caseField)).distinct().joinToString(",")
        val end = req.window.end.minusMonths(t.lagMonths.toLong())
        val where = spatial(t, req) +
            " AND ${t.dateField} >= '${req.window.priorStart.minusMonths(t.lagMonths.toLong())}T00:00:00' AND ${t.dateField} <= '${end}T23:59:59'"
        return "https://${t.domain}/resource/${t.id}.json?\$select=${enc(sel)}&\$where=${enc(where)}&\$order=${enc(t.dateField + " DESC")}&\$limit=$LIMIT"
    }

    private fun spatial(t: SocrataTable, req: SafetyRequest): String {
        val lat = req.center.lat
        val lng = req.center.lng
        fun f(d: Double) = "%.6f".format(java.util.Locale.ROOT, d)
        if (t.locationField != null) return "within_circle(${t.locationField},${f(lat)},${f(lng)},${req.radiusM})"
        val dLat = req.radiusM / 110_574.0
        val dLng = req.radiusM / (111_320.0 * kotlin.math.cos(Math.toRadians(lat.coerceIn(-85.0, 85.0))))
        if (t.numericBox) return numericRange(t.latField, lat - dLat, lat + dLat) + " AND " + numericRange(t.lngField, lng - dLng, lng + dLng)
        return textRange(t.latField, lat - dLat, lat + dLat) + " AND " + textRange(t.lngField, lng - dLng, lng + dLng)
    }

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val records = ArrayList<CrimeRecord>()
        val cases = HashSet<Pair<String, SafetyCategory>>()
        var truncated = false
        var lag = 0
        for (t in yearly?.invoke(req.window) ?: tables) {
            lag = maxOf(lag, t.lagMonths)
            val rows = fetcher.get(url(t, req))?.let { parseArray(it) } ?: return null
            if (rows.size >= LIMIT) truncated = true
            for (e in rows) {
                val o = e as? JsonObject ?: continue
                val day = isoDay(o.s(t.dateField)) ?: continue
                val (lat, lng) = pointOf(o, t) ?: continue
                val text = t.textFields.mapNotNull { o.s(it) }.joinToString(" ")
                val m = OffenceMapper.map(text) ?: continue
                if (t.caseField?.let { o.s(it) }?.let { cases.add(it to m.category) } == false) continue
                val hour = t.timeField?.let { clockHour(o.s(it)) } ?: isoHour(o.s(t.dateField))
                records += CrimeRecord(lat, lng, m.category, day, hour, m.weapon)
            }
        }
        if (records.isEmpty()) return null
        return PointData(
            id, records, req.window.periodLabel(lag.toLong()),
            monthsCovered = 12, priorYearCovered = !truncated, truncated = truncated,
            currentFromDay = req.window.currentStart.minusMonths(lag.toLong()).toEpochDay(), tracked = tracked,
        )
    }

    override suspend fun cityTotals(window: SafetyWindow): Map<SafetyCategory, Int>? {
        val totals = HashMap<SafetyCategory, Int>()
        for (t in yearly?.invoke(window) ?: tables) {
            val grp = t.textFields.joinToString(",")
            val lag = t.lagMonths.toLong()
            val where = "${t.dateField} >= '${window.currentStart.minusMonths(lag)}T00:00:00' AND ${t.dateField} <= '${window.end.minusMonths(lag)}T23:59:59'"
            val url = "https://${t.domain}/resource/${t.id}.json?\$select=${enc("$grp,count(${t.caseField?.let { "distinct $it" } ?: "*"}) as n")}&\$where=${enc(where)}&\$group=${enc(grp)}&\$limit=$LIMIT"
            val rows = fetcher.get(url)?.let { parseArray(it) } ?: return null
            for (e in rows) {
                val o = e as? JsonObject ?: continue
                val n = o["n"].dbl()?.toInt() ?: continue
                val m = OffenceMapper.map(t.textFields.mapNotNull { o.s(it) }.joinToString(" ")) ?: continue
                totals.merge(m.category, n, Int::plus)
            }
        }
        return totals.ifEmpty { null }
    }

    companion object {
        const val LIMIT = 50_000
    }
}

/** One ArcGIS feature layer: the date is epoch milliseconds, [hourField] a string/number hour column when the layer has one, [extraWhere] a server-side filter that drops offence kinds no category uses (keeps the paged download small). [hhmmHour] is true when a numeric hour column is HHMM (Ottawa Occurred_Hour, Minneapolis reportedTime: 15 means 00:15, 0 is a placeholder); [priorYearSupported] is false when the layer never holds the prior year (Tampa's rolling-365-day layer). */
class ArcGisLayer(
    val url: String,
    val dateField: String,
    val textFields: List<String>,
    val hourField: String? = null,
    val extraWhere: String? = null,
    val tracked: Set<SafetyCategory> = ALL_CATEGORIES,
    val hhmmHour: Boolean = false,
    val priorYearSupported: Boolean = true,
    /** For a layer that codes its offences (Kazakhstan's article numbers): code to the words [OffenceMapper] reads; a code not listed maps to nothing. */
    val words: Map<String, String>? = null,
) {
    /** The offence text of one row, from [textFields]. */
    internal fun offence(a: JsonObject): String = textFields.mapNotNull { f -> a.s(f)?.let { if (words == null) it else words[it.trim()] } }.joinToString(" ")
}

/**
 * ArcGIS FeatureServer layers (Toronto, Denver): `query` with a point + distance filter and a date `where`, paged by
 * `resultOffset` up to [MAX_PAGES] pages of [PAGE] rows, newest first; coordinates come back in WGS84 via `outSR=4326`.
 * A page that fails or answers an error after the first marks the data truncated; no row at all is null.
 */
class ArcGisSource(
    override val id: String,
    override val attribution: String,
    private val fetcher: SafetyFetcher,
    private val layer: ArcGisLayer,
) : SafetySource {
    private fun f(d: Double) = "%.6f".format(java.util.Locale.ROOT, d)

    private fun dateWhere(from: LocalDate, to: LocalDate) = dateWhereIn(layer, from, to)

    fun url(req: SafetyRequest, offset: Int): String =
        urlIn(layer, req, req.window.priorStart, req.window.end, offset)

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val (records, truncated) = pageLayer(layer, req.window.priorStart, req.window.end, req) ?: return null
        if (records.isEmpty()) return null
        return PointData(
            id, records, req.window.periodLabel(),
            monthsCovered = 12, priorYearCovered = !truncated && layer.priorYearSupported, truncated = truncated, tracked = layer.tracked,
        )
    }

    /**
     * One layer over [from]..[to] around the request, newest first, paged up to [MAX_PAGES]. Null when the
     * first page fails; the flag is true when a later page fails or a page says more rows exist (lower bound).
     */
    internal suspend fun pageLayer(
        layer: ArcGisLayer, from: LocalDate, to: LocalDate, req: SafetyRequest,
    ): Pair<List<CrimeRecord>, Boolean>? {
        val records = ArrayList<CrimeRecord>()
        var truncated = false
        var offset = 0
        for (page in 0 until MAX_PAGES) {
            val root = fetcher.get(urlIn(layer, req, from, to, offset))?.let { parseObject(it) }
            val feats = root?.get("features") as? JsonArray
            if (feats == null) {
                if (page == 0) return null
                truncated = true
                break
            }
            for (e in feats) {
                val o = e as? JsonObject ?: continue
                val a = o["attributes"] as? JsonObject ?: continue
                val g = o["geometry"] as? JsonObject ?: continue
                val ms = a[layer.dateField].dbl() ?: continue
                val lng = g["x"].dbl() ?: continue
                val lat = g["y"].dbl() ?: continue
                val m = OffenceMapper.map(layer.offence(a)) ?: continue
                val hour = layer.hourField?.let { parseHour(a[it], layer.hhmmHour) }
                records += CrimeRecord(lat, lng, m.category, (ms / 86_400_000.0).toLong(), hour, m.weapon)
            }
            offset += feats.size // a layer may cap a page below the 2,000 asked for: the next page starts after what came back
            val more = (root["exceededTransferLimit"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true"
            if (!more || feats.isEmpty()) break
            if (page == MAX_PAGES - 1) truncated = true
        }
        return records to truncated
    }

    private fun urlIn(layer: ArcGisLayer, req: SafetyRequest, from: LocalDate, to: LocalDate, offset: Int): String {
        val fields = (listOf(layer.dateField) + layer.textFields + listOfNotNull(layer.hourField)).distinct().joinToString(",")
        return "${layer.url}/query?where=${enc(dateWhereIn(layer, from, to))}&geometry=${f(req.center.lng)},${f(req.center.lat)}" +
            "&geometryType=esriGeometryPoint&inSR=4326&distance=${req.radiusM}&units=esriSRUnit_Meter&spatialRel=esriSpatialRelIntersects" +
            "&outFields=${enc(fields)}&returnGeometry=true&outSR=4326&resultOffset=$offset&resultRecordCount=$PAGE&orderByFields=${enc(layer.dateField + " DESC")}&f=json"
    }

    private fun dateWhereIn(layer: ArcGisLayer, from: LocalDate, to: LocalDate) =
        "${layer.dateField} >= timestamp '$from 00:00:00' AND ${layer.dateField} <= timestamp '$to 23:59:59'" +
            (layer.extraWhere?.let { " AND ($it)" } ?: "")

    override suspend fun cityTotals(window: SafetyWindow): Map<SafetyCategory, Int>? {
        val grp = layer.textFields.joinToString(",")
        val stats = """[{"statisticType":"count","onStatisticField":"${layer.dateField}","outStatisticFieldName":"n"}]"""
        val url = "${layer.url}/query?where=${enc(dateWhere(window.currentStart, window.end))}&outStatistics=${enc(stats)}" +
            "&groupByFieldsForStatistics=${enc(grp)}&returnGeometry=false&f=json"
        val root = fetcher.get(url)?.let { parseObject(it) } ?: return null
        val feats = root["features"] as? JsonArray ?: return null
        val totals = HashMap<SafetyCategory, Int>()
        for (e in feats) {
            val a = (e as? JsonObject)?.get("attributes") as? JsonObject ?: continue
            val n = (a["n"] ?: a["N"]).dbl()?.toInt() ?: continue
            val m = OffenceMapper.map(layer.offence(a)) ?: continue
            totals.merge(m.category, n, Int::plus)
        }
        return totals.ifEmpty { null }
    }

    companion object {
        const val PAGE = 2000
        const val MAX_PAGES = 5
    }
}

/** Coordinates of one Socrata row: the [latField]/[lngField] columns, or the point column's own
 * {"latitude","longitude"} / GeoJSON {"coordinates":[lng,lat]} object when the table keeps them only there. */
internal fun pointOf(o: JsonObject, t: SocrataTable): Pair<Double, Double>? {
    val lat = o[t.latField].dbl()
    val lng = o[t.lngField].dbl()
    if (lat != null && lng != null) return lat to lng
    if (!t.pointCoords) return null
    val p = o[t.locationField] as? JsonObject ?: return null
    (p["latitude"] ?: p["lat"])?.dbl()?.let { la ->
        (p["longitude"] ?: p["lng"] ?: p["lon"])?.dbl()?.let { ln -> return la to ln }
    }
    val c = p["coordinates"] as? JsonArray
    if (c != null && c.size >= 2) {
        val ln = (c[0] as? JsonPrimitive)?.doubleOrNull ?: return null
        val la = (c[1] as? JsonPrimitive)?.doubleOrNull ?: return null
        return la to ln
    }
    return null
}

/** `field` between [lo] and [hi] compared as text: for negative numbers the text order is the reverse of the numeric one. */
internal fun textRange(field: String, lo: Double, hi: Double): String {
    fun f(d: Double) = "%.6f".format(java.util.Locale.ROOT, d)
    return if (hi < 0) "$field >= '${f(hi)}' AND $field <= '${f(lo)}'" else "$field >= '${f(lo)}' AND $field <= '${f(hi)}'"
}

/** `field` between [lo] and [hi] compared numerically (Socrata number columns): always low <= high. */
internal fun numericRange(field: String, lo: Double, hi: Double): String {
    fun f(d: Double) = "%.6f".format(java.util.Locale.ROOT, d)
    return "$field >= ${f(lo)} AND $field <= ${f(hi)}"
}

/**
 * The hour of an ArcGIS hour column: a 0-23 number, an HHMM number when [hhmm] is true
 * (Minneapolis 1105, Ottawa 1400; 15 means 00:15 and 0 is a placeholder), an "HH:MM" string
 * (York "14:00") or an "HHMM" string. Null when absent or a midnight placeholder.
 */
internal fun parseHour(v: kotlinx.serialization.json.JsonElement?, hhmm: Boolean = false): Int? {
    val prim = v as? JsonPrimitive ?: return null
    if (prim.isString) {
        val s = prim.contentOrNull?.trim() ?: return null
        clockHour(s)?.let { return it }
        if (s.length == 4 && s.all { it.isDigit() }) {
            val h = s.substring(0, 2).toInt()
            val m = s.substring(2, 4).toInt()
            if (h in 0..23 && m in 0..59 && !(h == 0 && m == 0)) return h
            return null
        }
        return hourOf(s.toDoubleOrNull() ?: return null, hhmm)
    }
    return hourOf(prim.doubleOrNull ?: return null, hhmm)
}

private fun hourOf(n: Double, hhmm: Boolean): Int? {
    val i = n.toInt()
    if (hhmm) {
        if (i == 0) return null
        val h = i / 100
        val m = i % 100
        if (h in 0..23 && m in 0..59) return h
        return null
    }
    if (i in 0..23) return i
    val h = i / 100
    val m = i % 100
    if (i in 100..2359 && h in 0..23 && m in 0..59 && !(h == 0 && m == 0)) return h
    return null
}

internal fun parseObject(body: String): JsonObject? = try {
    SAFETY_JSON.parseToJsonElement(body) as? JsonObject
} catch (e: Exception) {
    null
}
