package app.vela.core.safety

import app.vela.core.model.LatLngBounds
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.util.Locale

/** South Australia's bundled suburb table: Census 2021 residents (ABS) and the 2025-26 offence counts of South Australia Police, by ABS suburb (SAL) code. */
object SaSuburbData {
    private const val RESOURCE = "/app/vela/core/safety/au_sa_suburbs.json"

    /** [residents] and the four counts a suburb carries: violence, robbery, vehicle theft, theft from a person. */
    class Row(val residents: Int, val violence: Int, val robbery: Int, val vehicle: Int, val person: Int)

    class Table(val period: String, val state: Row, val suburbs: Map<String, Row>)

    val table: Table by lazy {
        val body = try {
            SaSuburbData::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        } catch (e: Exception) { "" }
        parse(body)
    }

    fun parse(body: String): Table {
        val empty = Table("", Row(0, 0, 0, 0, 0), emptyMap())
        val root = parseObject(body) ?: return empty
        val ref = root["ref"] as? JsonObject ?: return empty
        fun n(o: JsonObject, k: String) = o[k].dbl()?.toInt() ?: 0
        val state = Row(n(ref, "pop"), n(ref, "v"), n(ref, "r"), n(ref, "k"), n(ref, "t"))
        val suburbs = HashMap<String, Row>()
        (root["s"] as? JsonObject)?.forEach { (code, v) ->
            val a = (v as? JsonArray)?.mapNotNull { it.dbl()?.toInt() } ?: return@forEach
            if (a.size == 5 && a[0] > 0) suburbs[code] = Row(a[0], a[1], a[2], a[3], a[4])
        }
        return Table(root.s("period") ?: "", state, suburbs)
    }
}

/**
 * South Australia, suburb level. The place's suburb comes from the Australian Bureau of Statistics' keyless ArcGIS
 * service (`ASGS2021/SAL`, a point query that returns the suburb code and name, no geometry, one request per cell);
 * the figures come from the bundled table built from South Australia Police's suburb file on data.sa.gov.au (a 9 MB
 * daily incident CSV, too large for the transport's body cap, so it is summed per suburb at build time by
 * `tools/crimeworld/build_sa.py`). Violence = assault, homicide and sexual assault; robbery = robbery; vehicle = motor
 * vehicle theft and related offences; person theft = "theft from a person" (the labels are the ones
 * [OffenceMapper] maps the same way, pinned by a test). Residents are Census 2021, the reference is the state rate over
 * the matched suburbs. A suburb with no recorded offence is absent from the file: no data, never "none". A point
 * outside South Australia (the service answers every state) has no data.
 */
class AustraliaSaSource(
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
) : SafetySource {
    override val id = "au-sa-police"
    override val attribution = ATTRIBUTION

    private val cache = HashMap<String, Pair<Long, AreaData?>>()

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val f = { d: Double -> String.format(Locale.ROOT, "%.5f", d) }
        val url = "$ABS?geometry=${f(req.center.lng)},${f(req.center.lat)}&geometryType=esriGeometryPoint&inSR=4326" +
            "&spatialRel=esriSpatialRelIntersects&outFields=sal_code_2021,sal_name_2021,state_code_2021&returnGeometry=false&f=json"
        val attrs = ((fetcher.get(url)?.let { parseObject(it) }?.get("features") as? JsonArray)?.firstOrNull() as? JsonObject)
            ?.get("attributes") as? JsonObject ?: return null
        if (attrs.s("state_code_2021") != "4") return null
        val code = attrs.s("sal_code_2021") ?: return null
        val name = attrs.s("sal_name_2021")?.replace(Regex("""\s*\(SA\)$"""), "") ?: return null
        synchronized(cache) { cache[code] }?.takeIf { clock() - it.first in 0 until CACHE_MS }?.let { return it.second }
        val t = SaSuburbData.table
        val row = t.suburbs[code]
        val data = if (row == null || t.state.residents <= 0) null else {
            val counts = mapOf(
                SafetyCategory.VIOLENCE to row.violence, SafetyCategory.ROBBERY to row.robbery,
                SafetyCategory.VEHICLE to row.vehicle, SafetyCategory.THEFT_PERSON to row.person,
            )
            val ref = mapOf(
                SafetyCategory.VIOLENCE to t.state.violence, SafetyCategory.ROBBERY to t.state.robbery,
                SafetyCategory.VEHICLE to t.state.vehicle, SafetyCategory.THEFT_PERSON to t.state.person,
            ).mapValues { it.value.toDouble() / t.state.residents * 1000.0 }
            AreaData(id, name, AreaUnit.NEIGHBOURHOOD, counts, row.residents, ref, "the South Australian rate", t.period, counts.keys.toSet())
        }
        synchronized(cache) { cache[code] = clock() to data }
        return data
    }

    companion object {
        const val CACHE_MS = 12L * 3_600_000
        const val ABS = "https://geo.abs.gov.au/arcgis/rest/services/ASGS2021/SAL/MapServer/0/query"
        const val ATTRIBUTION = "South Australia Police (data.sa.gov.au, CC BY 4.0); Australian Bureau of Statistics Census 2021 and ASGS suburbs"
        val BOX = LatLngBounds(-38.2, 129.0, -25.9, 141.1)
    }
}
