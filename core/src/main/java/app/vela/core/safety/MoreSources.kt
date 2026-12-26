package app.vela.core.safety

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.LocalDate

/**
 * South Africa, police-precinct level: ISS Africa's CrimeHub map reads a keyless CARTO SQL endpoint; one request finds
 * the SAPS precinct polygon holding the place and returns its annual counts and residents. Annual (April to March, the newest year first), so
 * the unit is the whole precinct and a notice says "in the police precinct of X". A point outside every precinct
 * (Lesotho, the sea) answers no rows: null, never "quiet". Categories: violence = murder + grievous-bodily-harm assault
 * + common assault + sexual offences, robbery = common + aggravated, vehicle = theft of and from motor vehicles; the
 * reference is the same sums over all precincts per 1,000 of their 63.0 M residents, from the same reply.
 * The outlines and residents come from [MAP], joined by the station's name: the 2025/26 table holds other stations' polygons (1,164 of
 * 1,174 are more than 5 km off; the center of Cape Town falls into Vanderkloof), while its counts are right for the station they name.
 */
class SouthAfricaSource(private val fetcher: SafetyFetcher) : SafetySource {
    override val id = "za-saps"
    override val attribution = "South African Police Service via ISS Africa"

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val f = { d: Double -> "%.6f".format(java.util.Locale.ROOT, d) }
        // The year to March 2026 is table stats_202526, published in the autumn: the year before stands in until then.
        for (y in listOf(req.window.end.year - 1, req.window.end.year - 2)) {
            val t = "stats_$y${(y + 1) % 100}"
            val sql = "select n.station,g.pop24,n.m,n.aigb,n.ca,n.tsc,n.cr,n.rac,n.tmv,n.tomv,(select sum(pop24) from $MAP) as np,(select sum(m+aigb+ca+tsc) from $t) as nv," +
                "(select sum(cr+rac) from $t) as nr,(select sum(tmv+tomv) from $t) as nc from $t n join $MAP g on n.station=g.station where " +
                "ST_Intersects(g.the_geom,ST_SetSRID(ST_Point(${f(req.center.lng)},${f(req.center.lat)}),4326)) limit 1"
            val rows = fetcher.get("$ENDPOINT?q=${enc(sql)}")?.let { parseObject(it) }?.get("rows") as? JsonArray ?: continue
            return fromRow(rows.firstOrNull() as? JsonObject ?: return null, "$y/${(y + 1) % 100}")
        }
        return null
    }

    private fun fromRow(row: JsonObject, period: String): AreaData? {
        val residents = row["pop24"].dbl()?.toInt()?.takeIf { it > 0 } ?: return null
        fun sum(vararg k: String): Int? = k.map { row[it].dbl() }.let { v -> if (v.any { it == null }) null else v.sumOf { it!! }.toInt() }
        val counts = HashMap<SafetyCategory, Int>()
        sum("m", "aigb", "ca", "tsc")?.let { counts[SafetyCategory.VIOLENCE] = it }
        sum("cr", "rac")?.let { counts[SafetyCategory.ROBBERY] = it }
        sum("tmv", "tomv")?.let { counts[SafetyCategory.VEHICLE] = it }
        if (counts.isEmpty()) return null
        val all = row["np"].dbl()?.takeIf { it > 0 }
        fun rate(k: String, c: SafetyCategory) = if (all == null) NATIONAL_PER_1000.getValue(c) else row[k].dbl()?.let { it * 1000 / all } ?: NATIONAL_PER_1000.getValue(c)
        val reference = mapOf(SafetyCategory.VIOLENCE to rate("nv", SafetyCategory.VIOLENCE), SafetyCategory.ROBBERY to rate("nr", SafetyCategory.ROBBERY), SafetyCategory.VEHICLE to rate("nc", SafetyCategory.VEHICLE))
        return AreaData(id, row.s("station") ?: return null, AreaUnit.PRECINCT, counts, residents, reference, "the South African national rate", period)
    }

    companion object {
        const val ENDPOINT = "https://map.issafrica.org/user/dev/api/v2/sql"
        const val MAP = "stats_202425"
        /** Of 2024/25, for a reply without its totals. */
        val NATIONAL_PER_1000: Map<SafetyCategory, Double> = mapOf(
            SafetyCategory.VIOLENCE to 7.074, SafetyCategory.ROBBERY to 2.888, SafetyCategory.VEHICLE to 1.758,
        )
    }
}

/**
 * Montreal (SPVM "actes criminels", the island's police): the City's CKAN datastore, whose SQL endpoint takes a JSON
 * POST only. Rows are block-rounded points with a date and a day/evening/night shift (no hour). Only the "Vol ..."
 * categories are asked for (vehicle theft, theft from vehicles, robbery); coordinates are text columns, so the circle's
 * box is compared as text like the Socrata tables without a point column; rows without coordinates cannot be placed and
 * are left out of the city totals as well, so the baseline and the local count measure the same rows.
 */
class MontrealSource(private val fetcher: SafetyFetcher, private val resourceId: String = RESOURCE) : SafetySource {
    override val id = "montreal"
    override val attribution = "Montreal Police, City of Montreal open data (CC BY 4.0)"

    private fun dates(from: LocalDate, to: LocalDate) = "\"DATE\" >= '$from' AND \"DATE\" <= '$to' AND \"CATEGORIE\" LIKE 'Vol%'"

    private suspend fun query(sql: String): JsonArray? {
        val body = buildJsonObject { put("sql", sql) }.toString()
        val root = fetcher.get(ENDPOINT, body = body)?.let { parseObject(it) } ?: return null
        return (root["result"] as? JsonObject)?.get("records") as? JsonArray
    }

    fun sql(req: SafetyRequest): String {
        val dLat = req.radiusM / 110_574.0
        val dLng = req.radiusM / (111_320.0 * kotlin.math.cos(Math.toRadians(req.center.lat.coerceIn(-85.0, 85.0))))
        return "SELECT \"CATEGORIE\",\"DATE\",\"LATITUDE\",\"LONGITUDE\" FROM \"$resourceId\" WHERE ${dates(req.window.priorStart, req.window.end)} AND " +
            textRange("\"LATITUDE\"", req.center.lat - dLat, req.center.lat + dLat) + " AND " +
            textRange("\"LONGITUDE\"", req.center.lng - dLng, req.center.lng + dLng) + " ORDER BY \"DATE\" DESC LIMIT $LIMIT"
    }

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val rows = query(sql(req)) ?: return null
        val records = ArrayList<CrimeRecord>()
        for (e in rows) {
            val o = e as? JsonObject ?: continue
            val m = OffenceMapper.map(o.s("CATEGORIE") ?: continue) ?: continue
            records += CrimeRecord(o["LATITUDE"].dbl() ?: continue, o["LONGITUDE"].dbl() ?: continue, m.category, isoDay(o.s("DATE")) ?: continue, null, m.weapon)
        }
        if (records.isEmpty()) return null
        val truncated = rows.size >= LIMIT
        return PointData(
            id, records, req.window.periodLabel(),
            monthsCovered = 12, priorYearCovered = !truncated, truncated = truncated, tracked = TRACKED,
        )
    }

    override suspend fun cityTotals(window: SafetyWindow): Map<SafetyCategory, Int>? {
        val sql = "SELECT \"CATEGORIE\", count(*) AS n FROM \"$resourceId\" WHERE ${dates(window.currentStart, window.end)} AND \"LATITUDE\" >= '4' GROUP BY \"CATEGORIE\""
        val totals = HashMap<SafetyCategory, Int>()
        for (e in query(sql) ?: return null) {
            val o = e as? JsonObject ?: continue
            val m = OffenceMapper.map(o.s("CATEGORIE") ?: continue) ?: continue
            totals.merge(m.category, o["n"].dbl()?.toInt() ?: continue, Int::plus)
        }
        return totals.ifEmpty { null }
    }

    companion object {
        const val ENDPOINT = "https://donnees.montreal.ca/api/3/action/datastore_search_sql"
        const val RESOURCE = "c6f482bf-bf0f-4960-8b2f-9982c211addd"
        const val LIMIT = 50_000
        val TRACKED = setOf(SafetyCategory.VEHICLE, SafetyCategory.ROBBERY)
    }
}
