package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap

/** One unit of a [FineTable]: official name, residents (0 = not published), counts by the table's own key, and its outline (flat lat, lng pairs). */
class FineUnit(val key: String, val name: String, val residents: Int, val counts: Map<String, Int>, val rings: List<DoubleArray>) {
    val south: Double; val west: Double; val north: Double; val east: Double

    init {
        var s = 90.0; var w = 180.0; var n = -90.0; var e = -180.0
        for (r in rings) for (i in r.indices step 2) {
            s = minOf(s, r[i]); n = maxOf(n, r[i]); w = minOf(w, r[i + 1]); e = maxOf(e, r[i + 1])
        }
        south = s; west = w; north = n; east = e
    }

    fun holds(lat: Double, lng: Double): Boolean =
        lat in south..north && lng in west..east && rings.any { SafetyCities.inRing(it, lat, lng) }
}

/**
 * A bundled table finer than a city, built by `tools/crimeworld/build_jp_chome.py` or `build_br_cisp.py` (layout there):
 * `{"period":"...","ref_res":N,"ref":{key:n},"u":{CODE:[name,residents,{key:n},official-name]},"geo":{CODE:[[lat,lng,...],...]}}`
 * (the name is Latin letters, the optional fourth field is the source's own name, kept for checking and never shown).
 * [ref] is the wider region's counts over [refResidents] (the reference rate); the Rio file names it `state` and has no `ref_res`.
 */
class FineTable(val period: String, val refResidents: Long, val ref: Map<String, Int>, val units: List<FineUnit>) {
    fun unitAt(lat: Double, lng: Double): FineUnit? = units.firstOrNull { it.holds(lat, lng) }

    /**
     * The unit holding the point, else (the edge rule of [SafetyHoods.nearbyUnit]) the nearest unit within [SafetyHoods.EDGE_M] when the point is open on
     * some side, so a point just outside a simplified outline reads its neighbor; a hole every direction of which meets a unit stays no answer.
     */
    fun unitNear(lat: Double, lng: Double): FineUnit? {
        unitAt(lat, lng)?.let { return it }
        val mLat = 1.0 / 111_320.0
        val mLng = 1.0 / (111_320.0 * kotlin.math.cos(Math.toRadians(lat)))
        val step = 100.0
        val closed = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1).all { (dy, dx) ->
            generateSequence(step) { it + step }.takeWhile { it <= SafetyHoods.SURROUND_M }.any { d -> unitAt(lat + dy * d * mLat, lng + dx * d * mLng) != null }
        }
        if (closed) return null
        var best: FineUnit? = null
        var bestD = Double.MAX_VALUE
        for ((dy, dx) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1, 1 to 1, 1 to -1, -1 to 1, -1 to -1)) {
            val k = if (dy != 0 && dx != 0) 0.7071 else 1.0
            var d = step
            while (d <= SafetyHoods.EDGE_M && d < bestD) {
                val hit = unitAt(lat + dy * k * d * mLat, lng + dx * k * d * mLng)
                if (hit != null) { best = hit; bestD = d; break }
                d += step
            }
        }
        return best
    }
}

object FineTables {
    private val cache = ConcurrentHashMap<String, FineTable>()
    private val EMPTY = FineTable("", 0L, emptyMap(), emptyList())

    fun load(resource: String, defaultRefResidents: Long = 0L): FineTable = cache.getOrPut(resource) {
        val body = try {
            FineTables::class.java.getResourceAsStream("/app/vela/core/safety/$resource")?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        } catch (e: Exception) { "" }
        parse(body, defaultRefResidents)
    }

    fun parse(body: String, defaultRefResidents: Long = 0L): FineTable {
        val root = parseObject(body) ?: return EMPTY
        fun counts(e: kotlinx.serialization.json.JsonElement?): Map<String, Int> =
            (e as? JsonObject)?.mapNotNull { (k, v) -> v.dbl()?.toInt()?.let { k to it } }?.toMap().orEmpty()
        val geo = root["geo"] as? JsonObject ?: return EMPTY
        val units = ArrayList<FineUnit>()
        (root["u"] as? JsonObject)?.forEach { (k, v) ->
            val a = v as? JsonArray ?: return@forEach
            if (a.size < 3) return@forEach
            val rings = ((geo[k] as? JsonArray) ?: return@forEach).mapNotNull { r ->
                (r as? JsonArray)?.mapNotNull { it.dbl() }?.takeIf { it.size >= 6 && it.size % 2 == 0 }?.toDoubleArray()
            }
            if (rings.isEmpty()) return@forEach
            units += FineUnit(k, a[0].str() ?: return@forEach, a[1].dbl()?.toInt() ?: 0, counts(a[2]), rings)
        }
        val refCounts = counts(root["ref"] ?: root["state"])
        return FineTable(root.s("period") ?: "", root["ref_res"].dbl()?.toLong() ?: defaultRefResidents, refCounts, units)
    }
}

/**
 * The finer rows of three cities, tried before the level the city already answers at (the source returns null for a point outside every
 * outline and the old code runs): Tokyo by cho-chome (MPD counts of 2025 over 2020 census residents), Rio de Janeiro by police precinct
 * (ISP counts of the newest 12 months over the ISP precinct residents). A unit with under [MIN_RESIDENTS] residents (a business block, a
 * park, a port) is a count-only row: its counts show and no rate is claimed, because a rate over a handful of residents says nothing.
 */
object FineLevels {
    const val MIN_RESIDENTS = 200
    const val TOKYO_RESOURCE = "jp_tokyo_chome.json"
    const val RIO_RESOURCE = "br_rio_cisp.json"

    const val TOKYO_ATTRIBUTION = "Tokyo Metropolitan Police Department, crimes by neighborhood"
    const val RIO_ATTRIBUTION = "Rio de Janeiro Public Security Institute"

    private fun residentsOrNull(u: FineUnit): Int? = u.residents.takeIf { it >= MIN_RESIDENTS }

    private val TOKYO_CATEGORIES: Map<String, SafetyCategory> = SafetyCategory.entries.associateBy { it.name }

    fun tokyo(lat: Double, lng: Double): AreaData? {
        val t = FineTables.load(TOKYO_RESOURCE)
        if (t.units.isEmpty() || t.refResidents <= 0) return null
        val u = t.unitNear(lat, lng) ?: return null
        val tracked = t.ref.keys.mapNotNull { TOKYO_CATEGORIES[it] }.toSet()
        if (tracked.isEmpty()) return null
        // A kind counted across Tokyo and absent in this unit is a published zero.
        val counts = tracked.associateWith { c -> u.counts[c.name] ?: 0 }
        val ref = tracked.associateWith { c -> (t.ref[c.name] ?: 0) * 1000.0 / t.refResidents }
        return AreaData(
            "tokyo-mpd", u.name, AreaUnit.NEIGHBOURHOOD, counts, residentsOrNull(u), ref, "the Tokyo rate", t.period, tracked,
            compare = true, levelLabel = "block level",
        )
    }

    /** ISP column to category, the mapping the capital-wide row of [RioSource] reads, so the precinct rows add up to it. */
    private val RIO_COLUMN_CATEGORY: Map<String, SafetyCategory> by lazy {
        RioSource.COLUMNS.mapNotNull { (col, phrase) -> OffenceMapper.map(phrase)?.category?.let { col to it } }.toMap()
    }

    private fun rioCounts(c: Map<String, Int>): Map<SafetyCategory, Int> {
        val out = HashMap<SafetyCategory, Int>()
        for ((col, n) in c) RIO_COLUMN_CATEGORY[col]?.let { out.merge(it, n, Int::plus) }
        return out
    }

    fun rio(lat: Double, lng: Double): AreaData? {
        val t = FineTables.load(RIO_RESOURCE, RioSource.STATE_POP.toLong())
        if (t.units.isEmpty() || t.refResidents <= 0) return null
        val u = t.unitNear(lat, lng) ?: return null
        val state = rioCounts(t.ref).filterValues { it > 0 }
        if (state.isEmpty()) return null
        val mine = rioCounts(u.counts)
        val counts = state.keys.associateWith { mine[it] ?: 0 }
        val ref = state.mapValues { it.value * 1000.0 / t.refResidents }
        return AreaData(
            "br-isp", u.name, AreaUnit.PRECINCT, counts, residentsOrNull(u), ref, "the Rio de Janeiro state rate", t.period, state.keys,
            compare = true, levelLabel = "police precinct level",
        )
    }

    /** The point as a [LatLng] for callers that hold one. */
    fun tokyo(p: LatLng) = tokyo(p.lat, p.lng)
    fun rio(p: LatLng) = rio(p.lat, p.lng)
}

/**
 * A source that answers from a finer bundled table first and falls through to [base] (the level the place answered at before) when the point is in no unit of it.
 * It carries the base's id, so the profile and the stored answers see the same source; the fine row replaces only the figures.
 */
class FineFirstSource(
    private val base: SafetySource,
    private val fineAttribution: String,
    private val fine: (Double, Double) -> AreaData?,
) : SafetySource {
    override val id: String get() = base.id
    // Tokyo's fine level and its ward source name the same police table: say it once.
    override val attribution: String = if (base.attribution.contains(fineAttribution)) base.attribution else "$fineAttribution; ${base.attribution}"

    override suspend fun load(req: SafetyRequest): SafetyData? = fine(req.center.lat, req.center.lng) ?: base.load(req)
    override suspend fun cityTotals(window: SafetyWindow): Map<SafetyCategory, Int>? = base.cityTotals(window)
    override fun baselineKey(center: LatLng): String? = base.baselineKey(center)
    override suspend fun localBaseline(center: LatLng, window: SafetyWindow, exposure: ExposureSource?): CityBaseline? = base.localBaseline(center, window, exposure)
}
