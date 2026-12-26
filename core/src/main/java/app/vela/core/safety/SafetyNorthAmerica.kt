package app.vela.core.safety

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * United States and Canada point sources that need no new generic machinery: one config row each for
 * the [SocrataSource] / [ArcGisSource] portals, none of which asks for a key. New classes live here only where the portal needs it:
 * [BostonSource] (CKAN datastore SQL with a numeric CAST box) and [MultiArcGisSource] (cities split over
 * two yearly ArcGIS layers: Washington DC), and [FbiSource] (FBI Crime Data
 * Explorer agency yearly counts for US metros without a city point feed, scored as an area against the US national rate).
 *
 * Privacy-hidden types are never counted: Sacramento hides domestic-violence assault locations and
 * Raleigh hides sex-offence and child-abuse locations, so those rows are excluded server-side (see the
 * extraWhere clauses) from both the local query and the city totals; Columbus rows that are not
 * placed at all (IsMapped = 'No') are excluded the same way. Boston rows without coordinates (~10%
 * across types, not type-targeted) are skipped in the load and left out of the totals too.
 * Every other source below returns a location for every mapped row it publishes (checked in a
 * 1,500-row window sample per source).
 */
private const val NA_VR = "VIOLENCE,ROBBERY,VEHICLE"
private val TRACKED_VRV = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE)

/** One Socrata table per US city point feed. */
internal object NorthAmericaTables {
    fun lapd() = SocrataTable(
        "data.lacity.org", "k7nn-b2ep", "date_occ", "hndrdth_lat", "hndrdth_lon", null,
        listOf("nibr_code", "nibr_description"), null, 0, numericBox = true,
    )

    // Dallas and Kansas City have no latitude and longitude columns: asking for them is an error, so the point column is asked for in their place (found by the live check of 2026-12-25).
    fun dallas() = SocrataTable(
        "www.dallasopendata.com", "qv6i-rri7", "date1", "geocoded_column", "geocoded_column", "geocoded_column",
        listOf("offincident", "signal", "nibrs_crime"), "time1", pointCoords = true,
    )

    /** One table a year ("KCPD Crime Data <year>"): [kcmoYears] finds the next ones in the portal's catalog. */
    fun kcmo(id: String = "f7wj-ckmw") = SocrataTable(
        "data.kcmo.org", id, "from_date", "location", "location", "location",
        listOf("offense", "description"), "from_time", pointCoords = true, caseField = "report",
    )
    fun kcmoYears(fetcher: SafetyFetcher, known: Map<Int, String> = mapOf(2025 to "dmnp-9ajg", 2026 to "f7wj-ckmw")) = YearTables(known) { y ->
        val list = fetcher.get("https://data.kcmo.org/api/catalog/v1?domains=data.kcmo.org&search_context=data.kcmo.org&only=dataset&limit=5&q=${enc("KCPD Crime Data $y")}")?.let { parseObject(it) }
        (list?.get("results") as? JsonArray)?.mapNotNull { (it as? JsonObject)?.get("resource") as? JsonObject }?.firstOrNull { it.s("name")?.trim() == "KCPD Crime Data $y" }?.s("id")
    }

    fun cincinnati() = SocrataTable(
        "data.cincinnati-oh.gov", "t9kw-3jfx", "eventdate", "lat_x", "lon_x", null,
        listOf("starscategory", "starscategorytype"), null, 0, numericBox = true,
    )

    fun batonRouge() = SocrataTable(
        "data.brla.gov", "pbin-pcm7", "charge_date", "latitude", "longitude", "geolocation",
        listOf("offense_description", "statute_description"),
    )
}

/** One ArcGIS layer per US/Canadian city point feed. */
internal object NorthAmericaLayers {
    fun ottawa() = ArcGisLayer(
        "https://services7.arcgis.com/2vhcNzw0NfUwAD3d/arcgis/rest/services/CrimeMap_YTD/FeatureServer/8",
        "Occurred_Date", listOf("Offence_Summary", "Offence_Category"), "Occurred_Hour",
        tracked = TRACKED_VRV, hhmmHour = true,
    )

    fun york() = ArcGisLayer(
        "https://services8.arcgis.com/lYI034SQcOoxRCR7/arcgis/rest/services/Occurrence/FeatureServer/0",
        "rep_date", listOf("case_type_pubtrans", "occ_type"), "time_est",
        tracked = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.WEAPONS),
    )

    fun windsor() = ArcGisLayer(
        "https://services5.arcgis.com/QFS1kYToUwENLBg0/arcgis/rest/services/Incident_Reporting/FeatureServer/0",
        "incident_date", listOf("category"),
        tracked = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.WEAPONS),
    )

    fun minneapolis() = ArcGisLayer(
        "https://services.arcgis.com/afSMGVsC7QlRK1kZ/arcgis/rest/services/Police_Incidents_Last_2Years/FeatureServer/0",
        "reportedDateTime", listOf("offense", "description"), "reportedTime",
        tracked = setOf(
            SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE,
            SafetyCategory.BIKE_THEFT, SafetyCategory.THEFT_PERSON,
        ), hhmmHour = true,
    )

    fun detroit() = ArcGisLayer(
        "https://services2.arcgis.com/qvkbeam7Wirps6zC/arcgis/rest/services/RMS_Crime_Incidents/FeatureServer/0",
        "incident_occurred_at", listOf("offense_category", "offense_description"), "incident_hour_of_day",
        tracked = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.WEAPONS),
    )

    fun charlotte() = ArcGisLayer(
        "https://gis.charlottenc.gov/arcgis/rest/services/CMPD/CMPDIncidents/MapServer/0",
        "DATE_INCIDENT_BEGAN", listOf("HIGHEST_NIBRS_CODE", "HIGHEST_NIBRS_DESCRIPTION"),
        tracked = setOf(
            SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE,
            SafetyCategory.WEAPONS, SafetyCategory.THEFT_PERSON,
        ),
    )

    fun lasVegas() = ArcGisLayer(
        "https://services.arcgis.com/jjSk6t82vIntwDbs/arcgis/rest/services/Weekly_Public_Crimes/FeatureServer/0",
        "ReportedOn", listOf("Offense", "OffenseCategory"),
        tracked = setOf(
            SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE,
            SafetyCategory.WEAPONS, SafetyCategory.THEFT_PERSON,
        ),
    )

    fun halton() = ArcGisLayer(
        "https://services2.arcgis.com/o1LYr96CpFkfsDJS/arcgis/rest/services/Crime_Map/FeatureServer/0",
        "DATE", listOf("DESCRIPTION"),
        tracked = setOf(SafetyCategory.VEHICLE, SafetyCategory.BIKE_THEFT, SafetyCategory.ROBBERY, SafetyCategory.WEAPONS),
    )

    fun philadelphia() = ArcGisLayer(
        "https://services.arcgis.com/fLeGjb7u4uXqeF9q/arcgis/rest/services/INCIDENTS_PART1_PART2/FeatureServer/0",
        "dispatch_date_time", listOf("text_general_code", "ucr_general"), "hour",
        tracked = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.WEAPONS),
    )

    fun sacramento() = ArcGisLayer(
        "https://services5.arcgis.com/54falWtcpty3V47Z/arcgis/rest/services/Police_Crime_3Years/FeatureServer/0",
        "Occurrence_Date_UTC", listOf("Offense_Code", "Offense_Ext", "Offense_Category", "Description"), null,
        // The service hides locations for domestic-violence assaults (and publishes no location for
        // information reports): those rows are dropped here and in the city totals alike.
        "NOT (Description LIKE '%SPOUSE%' OR Description LIKE '%COHAB%' OR Description LIKE '%DOMESTIC VIOLENCE%' OR Description LIKE '%243(E)(1)%')",
        tracked = setOf(
            SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE,
            SafetyCategory.WEAPONS, SafetyCategory.THEFT_PERSON,
        ),
    )

    fun columbus() = ArcGisLayer(
        "https://services1.arcgis.com/9yy6msODkIBzkUXU/arcgis/rest/services/Police_Incident_Reports/FeatureServer/0",
        "OccurredOn", listOf("GeneralSubject", "ColumbusSubject"), null,
        "IsMapped = 'Yes'",
        tracked = TRACKED_VRV,
    )

    fun omaha() = ArcGisLayer(
        "https://services1.arcgis.com/tIBLyYZX96jUntYm/arcgis/rest/services/Omaha_Police_Incident_Data_(View)/FeatureServer/0",
        "dteMidpoint", listOf("NIBRSCategory"),
        tracked = TRACKED_VRV,
    )

    fun nashville() = ArcGisLayer(
        "https://services2.arcgis.com/HdTo6HJqh92wn4D8/arcgis/rest/services/Metro_Nashville_Police_Department_Incidents_view/FeatureServer/0",
        "Incident_Occurred", listOf("Offense_NIBRS", "Offense_Description", "Weapon_Description"),
        tracked = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.WEAPONS),
    )

    fun tampa() = ArcGisLayer(
        "https://services1.arcgis.com/IbNXlmt2RVVRCZ6M/arcgis/rest/services/crimes_public_365days/FeatureServer/0",
        "occurfrdate", listOf("nibrscode", "nibrsdesc"), "reporthour",
        tracked = setOf(
            SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.THEFT_PERSON,
        ), priorYearSupported = false,
    )

    fun raleigh() = ArcGisLayer(
        "https://services.arcgis.com/v400IkDOw1ad7Yad/arcgis/rest/services/Police_Incidents/FeatureServer/0",
        "reported_date", listOf("crime_category", "crime_description"), "reported_hour",
        // The service hides locations for sex offences and child abuse: those rows are dropped here
        // and in the city totals alike (miscellaneous non-offences are unmapped anyway).
        "crime_category <> 'SEX OFFENSES' AND crime_description NOT LIKE '%Child Abuse%'",
        tracked = setOf(
            SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE,
            SafetyCategory.WEAPONS, SafetyCategory.THEFT_PERSON,
        ),
    )

    fun cleveland() = ArcGisLayer(
        "https://services3.arcgis.com/dty2kHktVXHrqO8i/arcgis/rest/services/Crime_Incidents_P1RMS/FeatureServer/0",
        "OffenseDate", listOf("StatDesc", "IncidentDesc"), "HourofDay",
        tracked = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.WEAPONS),
    )

    fun memphis() = ArcGisLayer(
        "https://services2.arcgis.com/saWmpKJIUAjyyNVc/arcgis/rest/services/MPD_Public_Safety_Incidents/FeatureServer/0",
        "Offense_Datetime", listOf("UCR_Category", "UCR_Description"),
        tracked = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.WEAPONS),
    )

    fun baltimore() = ArcGisLayer(
        "https://services1.arcgis.com/UWYHeuuJISiGmgXx/arcgis/rest/services/NIBRS_GroupA_Crime_Data/FeatureServer/0",
        "CrimeDateTime", listOf("CrimeCode", "Description"),
        tracked = setOf(
            SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE,
            SafetyCategory.WEAPONS, SafetyCategory.THEFT_PERSON,
        ),
    )

    private const val DC = "https://maps2.dcgis.dc.gov/dcgis/rest/services/FEEDS/MPD/FeatureServer"

    /** One layer a year ("Crime Incidents - <year>"): [dcYears] finds the next ones in the service's own list. */
    fun dc(id: String) = ArcGisLayer("$DC/$id", "REPORT_DAT", listOf("OFFENSE"), tracked = TRACKED_VRV)
    fun dc2025() = dc("7")
    fun dc2026() = dc("41")
    fun dcYears(fetcher: SafetyFetcher) = YearTables(mapOf(2025 to "7", 2026 to "41")) { y ->
        (fetcher.get("$DC?f=json")?.let { parseObject(it) }?.get("layers") as? JsonArray)?.mapNotNull { it as? JsonObject }
            ?.firstOrNull { it.s("name")?.trim() == "Crime Incidents - $y" }?.get("id").dbl()?.toInt()?.toString()
    }
}

/**
 * Boston, point level: the police department's "Crime Incident Reports - 2023 to Present" CKAN
 * datastore (keyless `datastore_search_sql` POST, like Montreal's). Rows carry an occurrence
 * timestamp, a text hour, text coordinates and a SHOOTING flag ("1" marks the record weapon-involved).
 * About one row in ten has no coordinates (evenly across offence types); those rows
 * cannot be placed and are left out of the city totals as well. Categories: assaults and sex
 * offences = violence, robbery, auto and larceny-from-vehicle theft = vehicle, bike theft.
 */
class BostonSource(
    private val fetcher: SafetyFetcher,
    private val resourceId: String = RESOURCE,
) : SafetySource {
    override val id = "boston"
    override val attribution = "City of Boston open data, Boston Police crime incident reports"

    private fun box(req: SafetyRequest): String {
        val dLat = req.radiusM / 110_574.0
        val dLng = req.radiusM / (111_320.0 * kotlin.math.cos(Math.toRadians(req.center.lat.coerceIn(-85.0, 85.0))))
        // The coordinates are text and the portal allows no NULLIF any more (403, "Not authorized to call function"): compared as text, exact because every one has two digits before the point.
        return textRange("\"Lat\"", req.center.lat - dLat, req.center.lat + dLat) + " AND " + textRange("\"Long\"", req.center.lng - dLng, req.center.lng + dLng)
    }

    private fun dates(from: LocalDate, to: LocalDate) = "\"OCCURRED_ON_DATE\" >= '$from' AND \"OCCURRED_ON_DATE\" < '${to.plusDays(1)}'"

    private suspend fun query(sql: String): JsonArray? {
        val body = buildJsonObject { put("sql", sql) }.toString()
        val root = fetcher.get(ENDPOINT, mapOf("Content-Type" to "application/json"), body = body)?.let { parseObject(it) } ?: return null
        if ((root["success"] as? kotlinx.serialization.json.JsonPrimitive)?.content != "true") return null
        return (root["result"] as? JsonObject)?.get("records") as? JsonArray
    }

    /**
     * The last day whose reports carry a position: the portal stopped placing them on 2026-10-28 while the reports went on (Oct 27: 224 of 253, Oct 28: 2 of 248, then none). The twelve months
     * then end on that day, for the place and for the city alike. [end] when the positions run to within two weeks of the newest report, or when the count does not answer.
     */
    private suspend fun placedTo(end: LocalDate): LocalDate {
        val days = query(
            "SELECT left(\"OCCURRED_ON_DATE\",10) AS d,count(\"Lat\") AS p,count(*) AS n FROM \"$resourceId\" WHERE \"OCCURRED_ON_DATE\" >= '${end.minusDays(120)}' GROUP BY 1 ORDER BY 1",
        )?.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            Triple(isoDay(o.s("d")) ?: return@mapNotNull null, o["p"].dbl() ?: return@mapNotNull null, o["n"].dbl() ?: return@mapNotNull null)
        }.orEmpty()
        if (days.isEmpty()) return end
        val last = days.lastOrNull { (_, placed, all) -> placed * 2 >= all }?.first ?: return end.minusDays(120)
        return if (days.last().first - last > 14) LocalDate.ofEpochDay(last) else end
    }

    fun sql(req: SafetyRequest): String =
        "SELECT \"OFFENSE_DESCRIPTION\",\"OCCURRED_ON_DATE\",\"Lat\",\"Long\",\"HOUR\",\"SHOOTING\" FROM \"$resourceId\" " +
            "WHERE ${dates(req.window.priorStart, req.window.end)} AND ${box(req)} " +
            "ORDER BY \"OCCURRED_ON_DATE\" DESC LIMIT $LIMIT"

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val to = placedTo(req.window.end)
        val rows = query(sql(SafetyRequest(req.center, SafetyWindow(to), req.radiusM))) ?: return null
        val records = ArrayList<CrimeRecord>()
        for (e in rows) {
            val o = e as? JsonObject ?: continue
            val m = OffenceMapper.map(o.s("OFFENSE_DESCRIPTION") ?: continue) ?: continue
            val lat = o.s("Lat")?.trim()?.toDoubleOrNull()?.takeIf { it != 0.0 } ?: continue
            val lng = o.s("Long")?.trim()?.toDoubleOrNull()?.takeIf { it != 0.0 } ?: continue
            val day = isoDay(o.s("OCCURRED_ON_DATE")) ?: continue
            val hour = o.s("HOUR")?.trim()?.toIntOrNull()?.takeIf { it in 1..23 }
            val weapon = o.s("SHOOTING")?.trim() == "1" || m.weapon
            records += CrimeRecord(lat, lng, m.category, day, hour, weapon)
        }
        if (records.isEmpty()) return null
        val truncated = rows.size >= LIMIT
        if (to == req.window.end) return PointData(id, records, req.window.periodLabel(), monthsCovered = 12, priorYearCovered = !truncated, truncated = truncated, tracked = TRACKED)
        val from = to.minusMonths(12).plusDays(1)
        val day = SafetyScorer.monthLabel(to).substringBefore(' ') + " " + to.dayOfMonth
        return PointData(
            id, records, "${SafetyScorer.monthLabel(from.plusDays(14))} to $day, ${to.year}",
            monthsCovered = 12, priorYearCovered = !truncated, truncated = truncated, currentFromDay = from.toEpochDay(), tracked = TRACKED, span = "in the 12 months to $day",
        )
    }

    override suspend fun cityTotals(window: SafetyWindow): Map<SafetyCategory, Int>? {
        val placed = SafetyWindow(placedTo(window.end))
        val sql = "SELECT \"OFFENSE_DESCRIPTION\", count(*) AS n FROM \"$resourceId\" " +
            "WHERE ${dates(placed.currentStart, placed.end)} AND \"Lat\" IS NOT NULL AND \"Lat\" <> '' AND \"Lat\" <> '0' " +
            "GROUP BY \"OFFENSE_DESCRIPTION\" ORDER BY n DESC LIMIT $LIMIT"
        val totals = HashMap<SafetyCategory, Int>()
        for (e in query(sql) ?: return null) {
            val o = e as? JsonObject ?: continue
            val m = OffenceMapper.map(o.s("OFFENSE_DESCRIPTION") ?: continue) ?: continue
            totals.merge(m.category, o["n"].dbl()?.toInt() ?: continue, Int::plus)
        }
        return totals.ifEmpty { null }
    }

    companion object {
        const val ENDPOINT = "https://data.boston.gov/api/3/action/datastore_search_sql"
        const val RESOURCE = "b973d8cb-eeb2-4e7e-99da-c92938efc9c0"
        const val LIMIT = 50_000
        val TRACKED = setOf(
            SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.BIKE_THEFT,
            SafetyCategory.WEAPONS, SafetyCategory.THEFT_PERSON,
        )
    }
}

/**
 * Cities whose ArcGIS feed is split over one layer per year (Washington DC: 2025 = layer 7,
 * 2026 = layer 41): every layer is paged over the same window and the records merged, so a layer
 * that holds no row in the window simply contributes nothing. Truncated when any layer caps;
 * the city totals merge the same grouped query over every layer.
 */
class MultiArcGisSource(
    override val id: String,
    override val attribution: String,
    private val fetcher: SafetyFetcher,
    private val layers: List<ArcGisLayer>,
    private val priorStartMin: LocalDate? = null,
    /** The layers of a window, for a service with one layer a year ([YearTables]); null = [layers] whatever the date. */
    private val yearly: (suspend (SafetyWindow) -> List<ArcGisLayer>)? = null,
) : SafetySource {
    private val one = ArcGisSource(id, attribution, fetcher, layers.first())

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val records = ArrayList<CrimeRecord>()
        var truncated = false
        for (layer in yearly?.invoke(req.window) ?: layers) {
            val (rows, capped) = one.pageLayer(layer, req.window.priorStart, req.window.end, req) ?: return null
            records += rows
            if (capped) truncated = true
        }
        if (records.isEmpty()) return null
        val tracked = layers.flatMap { it.tracked }.toSet()
        return PointData(
            id, records, req.window.periodLabel(),
            monthsCovered = 12, priorYearCovered = !truncated && (priorStartMin == null || !req.window.priorStart.isBefore(priorStartMin)), truncated = truncated, tracked = tracked,
        )
    }

    override suspend fun cityTotals(window: SafetyWindow): Map<SafetyCategory, Int>? {
        val totals = HashMap<SafetyCategory, Int>()
        for (layer in yearly?.invoke(window) ?: layers) {
            val grp = layer.textFields.joinToString(",")
            val stats = """[{"statisticType":"count","onStatisticField":"${layer.dateField}","outStatisticFieldName":"n"}]"""
            val dateWhere = "${layer.dateField} >= timestamp '${window.currentStart} 00:00:00' " +
                "AND ${layer.dateField} <= timestamp '${window.end} 23:59:59'" +
                (layer.extraWhere?.let { " AND ($it)" } ?: "")
            val url = "${layer.url}/query?where=${enc(dateWhere)}&outStatistics=${enc(stats)}" +
                "&groupByFieldsForStatistics=${enc(grp)}&returnGeometry=false&f=json"
            val root = fetcher.get(url)?.let { parseObject(it) } ?: return null
            val feats = root["features"] as? JsonArray ?: return null
            for (e in feats) {
                val a = (e as? JsonObject)?.get("attributes") as? JsonObject ?: continue
                val n = (a["n"] ?: a["N"]).dbl()?.toInt() ?: continue
                val m = OffenceMapper.map(layer.textFields.mapNotNull { a.s(it) }.joinToString(" ")) ?: continue
                totals.merge(m.category, n, Int::plus)
            }
        }
        return totals.ifEmpty { null }
    }
}

/**
 * US metros without a city point feed: the FBI Crime Data Explorer's agency yearly counts, one area
 * query per offence group (violent crime, robbery, motor vehicle theft) over the trailing 12 months,
 * scored as the agency's area against the US national rate from the same replies. The endpoint used
 * is `api.usa.gov` with the [DEMO_KEY] that api.data.gov gives everybody (it answered with a limit of 10
 * requests an hour on 2026-12-25). Past the limit there is no answer and the bundled agency row stands in.
 * An agency with fewer than 9 reporting months, or all-zero counts (a non-reporting agency), is no data, never "quiet".
 */
class FbiSource(
    override val id: String,
    val placeName: String,
    private val ori: String,
    private val fetcher: SafetyFetcher,
    private val key: String = DEMO_KEY,
) : SafetySource {
    override val attribution = "FBI Crime Data Explorer, agency yearly counts"

    private fun month(d: LocalDate) = "%02d-%04d".format(java.util.Locale.ROOT, d.monthValue, d.year)

    private fun url(offense: String, from: LocalDate, to: LocalDate) =
        "https://api.usa.gov/crime/fbi/cde/summarized/agency/$ori/$offense" +
            "?from=${month(from)}&to=${month(to)}&API_KEY=$key"

    private class Group(val total: Int, val months: Int, val usAnnualPer100k: Double, val usMonths: Int, val pop: Int)

    /** The service answers 503 to about half of the questions nobody asked lately (measured 2026-12-22) and 200 a moment later, so a 503 is asked once more. */
    private suspend fun ask(offense: String, from: LocalDate, to: LocalDate): String? {
        repeat(TRIES) { n ->
            val reply = fetcher.getWithStatus(url(offense, from, to), countThrottle = n == TRIES - 1) ?: return null
            when (reply.status) {
                in 200..299 -> return reply.body
                503 -> if (n < TRIES - 1) delay(RETRY_WAIT_MS)
                else -> return null
            }
        }
        return null
    }

    private suspend fun group(offense: String, from: LocalDate, to: LocalDate): Group? {
        val root = ask(offense, from, to)?.let { parseObject(it) } ?: return null
        val data = (root["offenses"] as? JsonObject) ?: return null
        val actuals = (data["actuals"] as? JsonObject) ?: return null
        val agencyKey = actuals.keys.firstOrNull { !it.endsWith("Clearances") } ?: return null
        val months = (actuals[agencyKey] as? JsonObject) ?: return null
        var total = 0
        var n = 0
        for ((_, v) in months) {
            total += v.dbl()?.toInt() ?: continue
            n++
        }
        val rates = (data["rates"] as? JsonObject) ?: return null
        val us = (rates["United States Offenses"] as? JsonObject) ?: return null
        var usAnnual = 0.0
        var usN = 0
        for ((_, v) in us) {
            usAnnual += v.dbl() ?: continue
            usN++
        }
        if (n < MIN_MONTHS || usN < MIN_MONTHS || usAnnual <= 0.0) return null
        val pop = populations(root, agencyKey.removeSuffix(" Offenses")) ?: return null
        return Group(total, n, usAnnual, usN, pop)
    }

    private fun populations(root: JsonObject, agency: String): Int? {
        val pops = ((root["populations"] as? JsonObject)?.get("population") as? JsonObject) ?: return null
        val byMonth = (pops[agency] as? JsonObject) ?: return null
        return byMonth.values.mapNotNull { it.dbl()?.toInt() }.firstOrNull { it > 0 }
    }

    /** The city's answer for one span of months. It is the same for every cell of the city, and three requests are a third of [DEMO_KEY]'s hour, so a second cell never asks again. */
    @Volatile private var kept: Pair<String, SafetyData>? = null
    private val asking = Mutex()

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val span = month(req.window.currentStart) + month(req.window.end)
        fun known() = kept?.takeIf { it.first == span }?.second
        known()?.let { return it }
        asking.lock()
        return try { known() ?: ask(req)?.also { kept = span to it } } finally { asking.unlock() }
    }

    private suspend fun ask(req: SafetyRequest): SafetyData? {
        val from = req.window.currentStart
        val to = req.window.end
        val violent = group("violent-crime", from, to) ?: return null
        val robbery = group("robbery", from, to) ?: return null
        val motor = group("motor-vehicle-theft", from, to) ?: return null
        if (listOf(violent, robbery, motor).any { it.months < MIN_MONTHS }) return null
        // Annualize to 12 months so a 9-month agency is compared like-for-like with the US annual rate.
        fun ann(total: Int, months: Int) = (total * 12.0 / months).roundToInt()
        fun annRate(usAnnual: Double, usMonths: Int) = usAnnual * 12.0 / usMonths
        val violence = ann(violent.total, violent.months) - ann(robbery.total, robbery.months)
        val robTotal = ann(robbery.total, robbery.months)
        val motTotal = ann(motor.total, motor.months)
        if (violence < 0 || (violent.total == 0 && robbery.total == 0 && motor.total == 0)) return null
        val residents = violent.pop.takeIf { it > 0 } ?: return null
        val counts = mapOf(
            SafetyCategory.VIOLENCE to violence,
            SafetyCategory.ROBBERY to robTotal,
            SafetyCategory.VEHICLE to motTotal,
        )
        val reference = mapOf(
            SafetyCategory.VIOLENCE to (annRate(violent.usAnnualPer100k, violent.usMonths) - annRate(robbery.usAnnualPer100k, robbery.usMonths)).coerceAtLeast(0.0) / 100.0,
            SafetyCategory.ROBBERY to annRate(robbery.usAnnualPer100k, robbery.usMonths) / 100.0,
            SafetyCategory.VEHICLE to annRate(motor.usAnnualPer100k, motor.usMonths) / 100.0,
        )
        return AreaData(
            id, placeName, AreaUnit.MUNICIPALITY, counts, residents, reference,
            "the US national rate", "${SafetyScorer.monthLabel(from)} to ${SafetyScorer.monthLabel(to)}",
            TRACKED,
        )
    }

    companion object {
        /** The public trial key of api.data.gov, counted per address (https://api.data.gov/docs/rate-limits/). */
        const val DEMO_KEY = "DEMO_KEY"
        const val MIN_MONTHS = 9
        private const val TRIES = 2
        private const val RETRY_WAIT_MS = 300L
        val TRACKED = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE)
    }
}
