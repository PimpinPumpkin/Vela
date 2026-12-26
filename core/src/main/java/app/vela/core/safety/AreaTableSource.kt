package app.vela.core.safety

import app.vela.core.model.LatLngBounds
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * One area of a bundled table: residents and the offence counts of one year (null = the source does not publish that kind,
 * which is "not recorded here", never zero). [person] is theft from the person (snatch, pickpocketing), [theft] is general
 * theft (all kinds of larceny), [vehicle] is theft of or from a vehicle.
 */
class AreaRow(
    val name: String, val residents: Int, val violence: Int?, val robbery: Int?, val vehicle: Int?, val person: Int?, val theft: Int?,
    /** Every offense the police record, as one total: the only figure of a table that publishes no kinds ([SafetyCategory.ALL_OFFENSES]). */
    val all: Int? = null,
)

/**
 * A bundled table of official counts by area, built from a keyless public table
 * (the file layout is described there). [rows] are keyed by the area's own code; [rings] holds outlines (flat lat, lng
 * pairs) only for the tables whose areas are found by point-in-polygon instead of by a lookup service; [ref] is the
 * reference region the rows are read against (the state or country over the same areas).
 */
class AreaTable(
    val period: String, val referenceName: String, val ref: AreaRow?, val rows: Map<String, AreaRow>,
    val rings: Map<String, List<DoubleArray>>,
    /** See [AreaData.only] and [AreaData.dated]; the table file's top-level "only" and "dated". */
    val only: String? = null, val dated: Boolean = false,
) {
    private class Box(val key: String, val south: Double, val west: Double, val north: Double, val east: Double, val rings: List<DoubleArray>)

    private val boxes: List<Box> by lazy {
        rings.map { (key, rs) ->
            var s = 90.0; var w = 180.0; var n = -90.0; var e = -180.0
            for (r in rs) for (i in r.indices step 2) {
                s = minOf(s, r[i]); n = maxOf(n, r[i]); w = minOf(w, r[i + 1]); e = maxOf(e, r[i + 1])
            }
            Box(key, s, w, n, e, rs)
        }
    }

    /** One box per bundled outline (with [margin] degrees around it): the profile gate of a table whose areas are scattered. */
    fun outlineBoxes(margin: Double = 0.02): List<LatLngBounds> =
        boxes.map { LatLngBounds(it.south - margin, it.west - margin, it.north + margin, it.east + margin) }

    /** One row as the scorer reads it, against [ref]. [serviceName] stands in for a row without a name of its own. */
    internal fun dataOf(row: AreaRow, id: String, serviceName: String?, unit: AreaUnit, levelLabel: String?): AreaData? {
        val mine = LinkedHashMap<SafetyCategory, Int>()
        val ref = this.ref
        val refRates = HashMap<SafetyCategory, Double>()
        fun put(c: SafetyCategory?, n: Int?, r: Int?) {
            if (c == null || n == null) return
            mine[c] = n
            if (r != null && ref != null && ref.residents > 0) refRates[c] = r.toDouble() / ref.residents * 1000.0
        }
        put(SafetyCategory.VIOLENCE, row.violence, ref?.violence)
        put(SafetyCategory.ROBBERY, row.robbery, ref?.robbery)
        put(SafetyCategory.VEHICLE, row.vehicle, ref?.vehicle)
        // A table with person theft feeds the Pickpocketing row; one with only general theft feeds the same slot flagged as "Theft".
        val general = row.person == null && row.theft != null
        if (general) put(SafetyCategory.THEFT_PERSON, row.theft, ref?.theft) else put(SafetyCategory.THEFT_PERSON, row.person, ref?.person)
        put(SafetyCategory.ALL_OFFENSES, row.all, ref?.all)
        if (mine.isEmpty()) return null
        return AreaData(
            id, row.name.ifBlank { serviceName ?: return null }, unit, mine, row.residents, refRates, referenceName, period,
            mine.keys.toSet(), generalTheft = general && SafetyCategory.THEFT_PERSON in mine, compare = true, levelLabel = levelLabel,
            only = only, dated = dated,
        )
    }

    /** The key of the area whose bundled outline holds the point; null outside every outline. */
    fun keyAt(lat: Double, lng: Double): String? =
        boxes.firstOrNull { b -> lat in b.south..b.north && lng in b.west..b.east && b.rings.any { SafetyCities.inRing(it, lat, lng) } }?.key
}

/** Loads and parses the bundled tables once per resource. */
object AreaTables {
    private val cache = ConcurrentHashMap<String, AreaTable>()
    private val EMPTY = AreaTable("", "", null, emptyMap(), emptyMap())

    fun load(resource: String): AreaTable = cache.getOrPut(resource) {
        val body = try {
            AreaTables::class.java.getResourceAsStream("/app/vela/core/safety/$resource")?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        } catch (e: Exception) { "" }
        parse(body)
    }

    /**
     * The layout: `{"period":"2025","ref_name":"the national rate","ref":ROW,"u":{"CODE":ROW,...},"geo":{"CODE":[[lat,lng,...],...]}}`
     * where ROW is `[name, residents, violence, robbery, vehicle, person, theft]` (an eighth number, when present, is the all-offenses total of a table without kinds) and a null count is not published.
     * A reference row carries the name "" and its residents are the sum over the same areas.
     */
    fun parse(body: String): AreaTable {
        val root = parseObject(body) ?: return EMPTY
        fun row(e: kotlinx.serialization.json.JsonElement?): AreaRow? {
            val a = e as? JsonArray ?: return null
            if (a.size < 7) return null
            val residents = a[1].dbl()?.toInt() ?: return null
            if (residents <= 0) return null
            fun n(i: Int) = a[i].dbl()?.toInt()
            return AreaRow(a[0].str() ?: "", residents, n(2), n(3), n(4), n(5), n(6), if (a.size > 7) n(7) else null)
        }
        val rows = HashMap<String, AreaRow>()
        (root["u"] as? JsonObject)?.forEach { (k, v) -> row(v)?.let { rows[k] = it } }
        val rings = HashMap<String, List<DoubleArray>>()
        (root["geo"] as? JsonObject)?.forEach { (k, v) ->
            val rs = (v as? JsonArray)?.mapNotNull { r ->
                (r as? JsonArray)?.mapNotNull { it.dbl() }?.takeIf { it.size >= 6 && it.size % 2 == 0 }?.toDoubleArray()
            }.orEmpty()
            if (rs.isNotEmpty()) rings[k] = rs
        }
        return AreaTable(root.s("period") ?: "", root.s("ref_name") ?: "the national rate", row(root["ref"]), rows, rings, root.s("only"), root.s("dated") == "true")
    }
}

/** A place's area as a lookup answers it: the table [key] and, when the table has no name for it, the name the service gave. */
class AreaKey(val key: String, val name: String? = null)

/**
 * The finds-the-area step of one [AreaTableSource]: a bundled outline search or one keyless point query. Returns null
 * when the point is in no area of the table (the sea, another country, an area the source does not cover).
 */
fun interface AreaLocator {
    suspend fun locate(fetcher: SafetyFetcher, table: AreaTable, lat: Double, lng: Double): AreaKey?
}

/**
 * Official local figures from a bundled table (see [AreaTable]): one source class for every country that publishes a
 * table by area (prefecture, district, local government area, census metropolitan area ...). The place's area comes from
 * [locator], the counts and residents from the table, and the same area table's reference row gives the rate the area
 * is read against. Nothing is requested for the figures; the locator makes at most one request per cell, cached
 * [CACHE_MS]. A place the locator puts in no area of the table goes to [otherwise] when one is given (the profile's box also holds
 * neighboring countries the table does not cover). A kind the table does not publish is not tracked here (the chip stays off), never shown as zero. A table with only general theft
 * feeds the theft slot flagged [AreaData.generalTheft], which the page words as "Theft".
 */
class AreaTableSource(
    override val id: String,
    attribution: String,
    private val resource: String,
    private val unit: AreaUnit,
    private val locator: AreaLocator,
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
    private val otherwise: SafetySource? = null,
    private val levelLabel: String? = null,
    /** A unit whose level differs from the table's ([levelLabel]): its key to its own tier label (Uganda's "Kampala Metropolitan area"). */
    private val levelByKey: Map<String, String> = emptyMap(),
    /** The same for a level told by the form of the key (Italy's large municipalities among its provinces). */
    private val levelOf: (String) -> String? = { null },
) : SafetySource {
    override val attribution: String = otherwise?.let { "$attribution; ${it.attribution}" } ?: attribution

    private val cache = HashMap<String, Pair<Long, AreaData?>>()

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val table = AreaTables.load(resource)
        if (table.rows.isEmpty()) return null
        val found = locator.locate(fetcher, table, req.center.lat, req.center.lng) ?: return otherwise?.load(req)
        synchronized(cache) { cache[found.key] }?.takeIf { clock() - it.first in 0 until CACHE_MS }?.let { return it.second }
        val row = table.rows[found.key]
        val data = row?.let { table.dataOf(it, id, found.name, unit, levelByKey[found.key] ?: levelOf(found.key) ?: levelLabel) }
        synchronized(cache) { cache[found.key] = clock() to data }
        return data
    }

    companion object {
        const val CACHE_MS = 12L * 3_600_000

        fun fmt(d: Double): String = String.format(Locale.ROOT, "%.5f", d)

        /** The areas of the bundled outlines: no request at all. */
        val POLYGONS = AreaLocator { _, table, lat, lng -> table.keyAt(lat, lng)?.let { AreaKey(it) } }

        /** Japan: the prefecture (first two digits of the municipality code) from the GSI reverse geocoder, one keyless request. */
        val JAPAN_PREFECTURE = AreaLocator { fetcher, _, lat, lng ->
            val code = (fetcher.get("https://mreversegeocoder.gsi.go.jp/reverse-geocoder/LonLatToAddress?lat=${fmt(lat)}&lon=${fmt(lng)}")
                ?.let { parseObject(it) }?.get("results") as? JsonObject)?.s("muniCd")
            code?.takeIf { it.length >= 2 && it.all(Char::isDigit) }?.let { AreaKey(it.substring(0, 2)) }
        }

        /** Australia: the local government area (ABS ASGS 2021, keyless ArcGIS point query), keyed by its five-digit code. */
        fun australiaLga(stateCodes: Set<String>) = AreaLocator { fetcher, _, lat, lng ->
            absArea(fetcher, "LGA", lat, lng)?.takeIf { it.key.take(1) in stateCodes }
        }

        /**
         * The Australian area of [kind] ("LGA" council, "SAL" suburb; 2021) holding the point: the statistics bureau's map server, else the same areas under the bureau's census layers on
         * arcgis.com (the server was closed on 2026-12-25, "precautionary measures"). A code's first digit is its state in both.
         */
        internal suspend fun absArea(fetcher: SafetyFetcher, kind: String, lat: Double, lng: Double): AreaKey? {
            val k = kind.lowercase()
            val twin = if (kind == "LGA") "ABS_2021_Census_G01_LGA" else "ABS_Socio_Economic_Indexes_for_Areas_SEIFA_by_2021_SAL"
            for ((layer, state) in listOf(
                "https://geo.abs.gov.au/arcgis/rest/services/ASGS2021/$kind/MapServer/0" to ",state_code_2021",
                "https://services-ap1.arcgis.com/ypkPEy1AmwPKGNNv/arcgis/rest/services/$twin/FeatureServer/0" to "",
            )) {
                val feats = fetcher.get(
                    "$layer/query?geometry=${fmt(lng)},${fmt(lat)}&geometryType=esriGeometryPoint&inSR=4326&spatialRel=esriSpatialRelIntersects" +
                        "&outFields=${k}_code_2021,${k}_name_2021$state&returnGeometry=false&f=json",
                )?.let { parseObject(it) }?.get("features") as? JsonArray ?: continue
                val a = (feats.firstOrNull() as? JsonObject)?.get("attributes") as? JsonObject ?: return null
                val code = a.s("${k}_code_2021") ?: return null
                if (a.s("state_code_2021")?.let { it != code.take(1) } == true) return null // the reply contradicts itself
                return AreaKey(code, a.s("${k}_name_2021"))
            }
            return null
        }

        /** The UK local authority district (ONS Open Geography, keyless ArcGIS point query), keyed by its code; only codes starting with [codePrefix] answer. */
        fun onsDistrict(codePrefix: String) = AreaLocator { fetcher, _, lat, lng ->
            val url = "https://services1.arcgis.com/ESMARspQHYMw9BZ9/arcgis/rest/services/LAD_MAY_2025_UK_BFC_V2/FeatureServer/0/query?" +
                "geometry=${fmt(lng)},${fmt(lat)}&geometryType=esriGeometryPoint&inSR=4326&spatialRel=esriSpatialRelIntersects" +
                "&outFields=LAD25CD,LAD25NM&returnGeometry=false&f=json"
            val attrs = ((fetcher.get(url)?.let { parseObject(it) }?.get("features") as? JsonArray)?.firstOrNull() as? JsonObject)
                ?.get("attributes") as? JsonObject
            attrs?.s("LAD25CD")?.takeIf { it.startsWith(codePrefix) }?.let { AreaKey(it, attrs.s("LAD25NM")) }
        }

        /** Taiwan: county and township from the Land Surveying and Mapping Center's keyless point query (XML), keyed by the two names run together (as the register spells them, with 臺 for 台). */
        val TAIWAN_TOWNSHIP = AreaLocator { fetcher, _, lat, lng ->
            val xml = fetcher.get("https://api.nlsc.gov.tw/other/TownVillagePointQuery/${fmt(lng)}/${fmt(lat)}/4326")
            // The service answers XML to a bare request but JSON to the app's Accept header (device log 2026-12-04: no-data at Xinyi), so read either shape.
            fun tag(t: String) = xml?.let { (Regex("<$t>([^<]+)</$t>").find(it) ?: Regex("\"$t\"\\s*:\\s*\"([^\"]+)\"").find(it))?.groupValues?.get(1)?.trim() }
            val county = tag("ctyName"); val town = tag("townName")
            if (county == null || town == null) null else AreaKey((county + town).replace("台", "臺"))
        }

        /** Country boxes for profile gates. */
        fun box(s: Double, w: Double, n: Double, e: Double) = LatLngBounds(s, w, n, e)
    }
}
