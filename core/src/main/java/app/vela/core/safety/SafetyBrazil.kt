package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.util.Locale

/**
 * One municipality of Sao Paulo state: the SSP-SP annual counts (homicides, robberies, vehicle theft plus robbery) for [year],
 * the IBGE Censo 2022 residents, and its IBGE outline ([rings], flat lat/lng pairs, minimal quality).
 */
class SpMuni(
    val code: Int, val sspId: Int, val name: String, val residents: Int,
    val homicides: Int, val robberies: Int, val vehicle: Int, val rings: List<DoubleArray>,
) {
    val south: Double; val west: Double; val north: Double; val east: Double
    val lat: Double get() = (south + north) / 2
    val lng: Double get() = (west + east) / 2

    init {
        var s = 90.0; var w = 180.0; var n = -90.0; var e = -180.0
        for (r in rings) for (i in r.indices step 2) {
            s = minOf(s, r[i]); n = maxOf(n, r[i]); w = minOf(w, r[i + 1]); e = maxOf(e, r[i + 1])
        }
        south = s; west = w; north = n; east = e
    }

    val counts: Map<SafetyCategory, Int>
        get() = mapOf(SafetyCategory.VIOLENCE to homicides, SafetyCategory.ROBBERY to robberies, SafetyCategory.VEHICLE to vehicle)

    fun holds(lat: Double, lng: Double): Boolean =
        lat in south..north && lng in west..east && rings.any { SafetyCities.inRing(it, lat, lng) }
}

/**
 * The bundled snapshot of the SSP-SP municipal annual table (`br_sp_munis.json`, built from the secretariat's own
 * public JSON service, www.ssp.sp.gov.br/v1/OcorrenciasAnuais, plus the IBGE mesh and Censo 2022 residents): the 645
 * municipalities and the state total. The map overview reads it with no request; [SaoPauloSource] asks the service
 * for the live year when a place is opened and falls back to this snapshot.
 */
object SaoPauloData {
    private const val RESOURCE = "/app/vela/core/safety/br_sp_munis.json"

    class Table(val year: Int, val state: SpMuni, val munis: List<SpMuni>)

    val table: Table by lazy {
        val body = try {
            SaoPauloData::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        } catch (e: Exception) { "" }
        parse(body)
    }

    fun parse(body: String): Table {
        val empty = Table(0, SpMuni(0, 0, "", 0, 0, 0, 0, emptyList()), emptyList())
        val root = try { SAFETY_JSON.parseToJsonElement(body) as? JsonObject } catch (e: Exception) { null } ?: return empty
        fun muni(o: JsonObject) = SpMuni(
            o["c"].dbl()?.toInt() ?: 0, o["s"].dbl()?.toInt() ?: 0, o.s("n") ?: "", o["p"].dbl()?.toInt() ?: 0,
            o["h"].dbl()?.toInt() ?: 0, o["r"].dbl()?.toInt() ?: 0, o["v"].dbl()?.toInt() ?: 0,
            ((o["g"] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull { ring ->
                (ring as? JsonArray)?.mapNotNull { it.dbl() }?.takeIf { it.size >= 6 && it.size % 2 == 0 }?.toDoubleArray()
            },
        )
        val state = (root["state"] as? JsonObject)?.let { muni(it) } ?: return empty
        val list = ((root["m"] as? JsonArray) ?: return empty).mapNotNull { (it as? JsonObject)?.let(::muni) }.filter { it.rings.isNotEmpty() }.sortedByDescending { it.residents }
        return Table(root["year"].dbl()?.toInt() ?: 0, state, list)
    }

    /** The municipality whose outline holds the point; null outside the state (a neighbor state inside the box is no data). */
    fun muniAt(lat: Double, lng: Double): SpMuni? = table.munis.firstOrNull { it.holds(lat, lng) }

    /** The state's own rates per 100,000, the peer every municipality is read against ("the Sao Paulo state rate"). */
    fun peer(): CityPeer {
        val s = table.state
        val rates = s.counts.mapValues { SafetyCities.ratePer100k(it.value, s.residents.toLong()) }
        return CityPeer("BR", "the state of Sao Paulo", rates)
    }

    /** A municipality as the classifier's city row, so it reads on the common scale like every bundled city. */
    fun row(m: SpMuni): WorldCity = WorldCity(
        m.name, "BR", m.lat, m.lng, 5.0, table.year,
        m.counts.mapValues { SafetyCities.ratePer100k(it.value, m.residents.toLong()) }, m.counts, m.residents.toLong(),
        sourceName = SaoPauloSource.ATTRIBUTION, sourceUrl = SaoPauloSource.PAGE, homicides = m.homicides,
    )
}

/**
 * Sao Paulo state, municipality level: the Secretaria da Seguranca Publica's public annual service (no key). One small
 * JSON per municipality (`OcorrenciasAnuais/recuperaDadosMunicipio`) and one for the state (`RecuperaDadosArea`), each a
 * few KB, newest year first. Homicides are violence, "roubo" is robbery and "frv" (vehicle theft and robbery) is vehicle
 * crime; the secretariat's general theft count is not person theft, so that category is not tracked. The municipality
 * comes from the IBGE outlines, residents are Censo 2022, the reference is the state's own rate per 1,000 residents.
 * Offline or when the service fails, the bundled snapshot of the same table answers.
 */
class SaoPauloSource(
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
) : SafetySource {
    override val id = "br-ssp"
    override val attribution = ATTRIBUTION

    /** One answer per municipality for [CACHE_MS]: a map view samples many cells of one municipality and each would otherwise ask the service again. */
    private val cache = HashMap<Int, Pair<Long, AreaData>>()

    private class Year(val year: Int, val h: Int, val r: Int, val v: Int)

    private fun newest(body: String?): Year? {
        val rows = (body?.let { try { SAFETY_JSON.parseToJsonElement(it) as? JsonObject } catch (e: Exception) { null } }?.get("data") as? JsonArray) ?: return null
        return rows.mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val y = o["ano"].dbl()?.toInt() ?: return@mapNotNull null
            Year(y, o["homicidio"].dbl()?.toInt() ?: 0, o["roubo"].dbl()?.toInt() ?: 0, o["frv"].dbl()?.toInt() ?: 0)
        }.maxByOrNull { it.year }?.takeIf { it.h + it.r + it.v > 0 }
    }

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val m = SaoPauloData.muniAt(req.center.lat, req.center.lng) ?: return null
        synchronized(cache) { cache[m.sspId] }?.takeIf { clock() - it.first in 0 until CACHE_MS }?.let { return it.second }
        val snap = SaoPauloData.table
        val live = newest(fetcher.get("$API/OcorrenciasAnuais/recuperaDadosMunicipio?idMunicipio=${m.sspId}"))
        // Same year for the place and the reference: the state figure is read only when the place's own reply came.
        val st = if (live != null) newest(fetcher.get("$API/OcorrenciasAnuais/RecuperaDadosArea"))?.takeIf { it.year == live.year } else null
        val year = if (live != null && st != null) live.year else snap.year
        val place = if (live != null && st != null) mapOf(SafetyCategory.VIOLENCE to live.h, SafetyCategory.ROBBERY to live.r, SafetyCategory.VEHICLE to live.v) else m.counts
        val state = if (live != null && st != null) mapOf(SafetyCategory.VIOLENCE to st.h, SafetyCategory.ROBBERY to st.r, SafetyCategory.VEHICLE to st.v) else snap.state.counts
        if (place.values.sum() == 0 || snap.state.residents <= 0 || m.residents <= 0) return null
        val ref = state.mapValues { it.value.toDouble() / snap.state.residents * 1000.0 }
        val data = AreaData(
            id, m.name, AreaUnit.MUNICIPALITY, place, m.residents, ref, "the Sao Paulo state rate",
            String.format(Locale.US, "%d", year), place.keys.toSet(),
        )
        synchronized(cache) { cache[m.sspId] = clock() to data }
        return data
    }

    companion object {
        const val CACHE_MS = 6L * 3_600_000
        const val API = "https://www.ssp.sp.gov.br/v1"
        const val PAGE = "https://www.ssp.sp.gov.br/estatistica/dados-mensais"
        const val ATTRIBUTION = "Sao Paulo State Public Security Department"
        val BOX = app.vela.core.model.LatLngBounds(-25.32, -53.12, -19.77, -44.15)
        fun covers(p: LatLng) = p.lat in BOX.south..BOX.north && p.lng in BOX.west..BOX.east
    }
}
