package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlin.math.pow

/** One neighborhood of a bundled city table: 12-month counts per kind key, residents, land area and outline rings (flat lat, lng pairs). */
class HoodUnit(
    val name: String,
    val residents: Int,
    val areaKm2: Double,
    val counts: Map<String, Int>,
    val rings: List<DoubleArray>,
    /** Jobs located in the unit (US Census LEHD workplace counts), when the table carries them. */
    val jobs: Int? = null,
) {
    /** Residents plus a third of a person per job. */
    val daytime: Double get() = residents + SafetyClassifier.JOBS_WEIGHT * (jobs ?: 0)

    private val box: DoubleArray = run {
        var s = 90.0; var w = 180.0; var n = -90.0; var e = -180.0
        for (r in rings) for (i in r.indices step 2) {
            s = minOf(s, r[i]); n = maxOf(n, r[i]); w = minOf(w, r[i + 1]); e = maxOf(e, r[i + 1])
        }
        doubleArrayOf(s, w, n, e)
    }

    /** Even-odd over every ring, so a hole (a ring inside the outer one) is outside the unit. */
    fun contains(lat: Double, lng: Double): Boolean {
        if (lat < box[0] || lat > box[2] || lng < box[1] || lng > box[3]) return false
        var inside = false
        for (r in rings) if (SafetyCities.inRing(r, lat, lng)) inside = !inside
        return inside
    }
}

/**
 * One city's neighborhood table (`hoods/<id>.json`, built by the generator in the job folder from the city's own open
 * data). [tracked] lists the kind keys the source publishes; a kind it does not publish is absent, never zero.
 */
class HoodCity(
    val id: String,
    val name: String,
    val iso2: String,
    val unitWord: String,
    val attribution: String,
    val sourceUrl: String,
    val excluded: String,
    val fromMonth: String,
    val toMonth: String,
    val tracked: Set<String>,
    val units: List<HoodUnit>,
    /** The city-wide 12-month homicide count when the source publishes homicides without a location (so no unit holds them). */
    val cityHomicides: Int? = null,
) {
    val residentsKnown: Boolean = units.sumOf { it.residents.toLong() } > 0

    /** True when the table carries a homicide count, per unit or city-wide. */
    val hasHomicide: Boolean get() = cityHomicides != null || "homicide" in tracked
    private val resUnits = units.filter { residentsKnown && it.residents >= SafetyClassifier.MIN_RESIDENTS }
    private val resPop = resUnits.sumOf { it.residents.toLong() }.toDouble()
    private val totalArea = units.sumOf { it.areaKm2 }
    private val dayUnits = units.filter { residentsKnown && it.jobs != null && it.daytime >= SafetyClassifier.MIN_RESIDENTS }
    private val dayPop = dayUnits.sumOf { it.daytime }

    /** How [u] is measured: per daytime person where jobs dwarf residents, per resident, else per km2. */
    fun denominatorOf(u: HoodUnit): Denominator = when {
        residentsKnown && u.jobs != null && u.jobs >= SafetyClassifier.JOBS_RATIO * u.residents && u.daytime >= SafetyClassifier.MIN_RESIDENTS && dayPop > 0 -> Denominator.DAYTIME
        residentsKnown && u.residents >= SafetyClassifier.MIN_RESIDENTS -> Denominator.RESIDENTS
        else -> Denominator.AREA
    }

    /** The count [u] would have at its own city's rate, on its own denominator. */
    fun expected(u: HoodUnit, key: String): Double = when (denominatorOf(u)) {
        Denominator.DAYTIME -> dayUnits.sumOf { it.counts[key] ?: 0 } / dayPop * u.daytime
        Denominator.RESIDENTS -> perResident(key) * u.residents
        Denominator.AREA -> perKm2(key) * u.areaKm2
    }
    val totals: Map<String, Int> = tracked.associateWith { k -> units.sumOf { it.counts[k] ?: 0 } }
    private val resTotals: Map<String, Int> = tracked.associateWith { k -> resUnits.sumOf { it.counts[k] ?: 0 } }

    /** The city's own count per resident (residential units only), the expectation a unit is compared with. */
    fun perResident(key: String): Double = if (resPop > 0) (resTotals[key] ?: 0) / resPop else 0.0

    /** The city's own count per km2 over all units, for units measured by area. */
    fun perKm2(key: String): Double = if (totalArea > 0) (totals[key] ?: 0) / totalArea else 0.0

    /** "Nov 2025 to Oct 2026". */
    val monthsLabel: String get() = "${monthText(fromMonth)} to ${monthText(toMonth)}"

    /**
     * B, the city factor, from the city's 12-month homicide count against the national rate [nationalPer100k]:
     * ((n + K) / (E + K))^0.5. 1.0 when the source publishes no homicide count or no residents.
     */
    fun cityFactor(nationalPer100k: Double?): Double {
        if (nationalPer100k == null || !hasHomicide || !residentsKnown) return 1.0
        val pop = units.sumOf { it.residents.toLong() }.toDouble()
        val e = nationalPer100k * pop / 100_000.0
        val n = cityHomicides ?: totals["homicide"] ?: 0
        return ((n + SafetyClassifier.K) / (e + SafetyClassifier.K)).pow(SafetyClassifier.DAMP)
    }

    fun unitAt(lat: Double, lng: Double): HoodUnit? = units.firstOrNull { it.contains(lat, lng) }

    companion object {
        private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

        /** "2025-11" -> "Nov 2025"; anything else is returned as given. */
        fun monthText(ym: String): String {
            val p = ym.split("-")
            val m = p.getOrNull(1)?.toIntOrNull() ?: return ym
            return if (m in 1..12) "${MONTHS[m - 1]} ${p[0]}" else ym
        }

        fun parse(id: String, body: String): HoodCity? {
            val o = try { SAFETY_JSON.parseToJsonElement(body) as? JsonObject } catch (e: Exception) { null } ?: return null
            val tracked = (o["tr"] as? JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }?.toSet() ?: return null
            val units = ArrayList<HoodUnit>()
            for (e in (o["units"] as? JsonArray) ?: return null) {
                val u = e as? JsonObject ?: continue
                val name = u.s("n") ?: continue
                val ct = u["ct"] as? JsonObject ?: continue
                val counts = tracked.mapNotNull { k -> ct[k].dbl()?.toInt()?.let { k to it } }.toMap()
                val rings = (u["g"] as? JsonArray)?.mapNotNull { r ->
                    (r as? JsonArray)?.mapNotNull { it.dbl() }?.takeIf { it.size >= 6 && it.size % 2 == 0 }?.toDoubleArray()
                } ?: continue
                if (rings.isEmpty()) continue
                units += HoodUnit(name, u["p"].dbl()?.toInt() ?: 0, u["a"].dbl() ?: 0.0, counts, rings, u["j"].dbl()?.toInt())
            }
            if (units.isEmpty()) return null
            return HoodCity(
                id, o.s("n") ?: return null, (o.s("c") ?: return null).uppercase(), o.s("unit") ?: "neighborhood",
                o.s("src") ?: "", o.s("su") ?: "", o.s("ex") ?: "", o.s("from") ?: "", o.s("to") ?: "", tracked, units,
                o["ch"].dbl()?.toInt(),
            )
        }
    }
}

/**
 * The bundled neighborhood tables. Only the small index (city, country, bounding box) is read up front; a city's units
 * are parsed the first time a point falls in its box and kept for the process. Outlines are never handed to the map.
 */
object SafetyHoods {
    private const val DIR = "/app/vela/core/safety/hoods/"

    class Entry(val id: String, val name: String, val iso2: String, val box: DoubleArray)

    /** Reads a bundled file; replaced in tests. */
    internal var reader: (String) -> String? = { path ->
        try { SafetyHoods::class.java.getResourceAsStream(path)?.use { it.readBytes().toString(Charsets.UTF_8) } } catch (e: Exception) { null }
    }

    @Volatile private var indexCache: List<Entry>? = null
    private val loaded = HashMap<String, HoodCity?>()

    fun index(): List<Entry> {
        indexCache?.let { return it }
        val body = reader(DIR + "index.json") ?: ""
        val root = try { SAFETY_JSON.parseToJsonElement(body) as? JsonObject } catch (e: Exception) { null }
        val out = ArrayList<Entry>()
        for (e in (root?.get("cities") as? JsonArray) ?: JsonArray(emptyList())) {
            val o = e as? JsonObject ?: continue
            val bb = (o["bb"] as? JsonArray)?.mapNotNull { it.dbl() }?.takeIf { it.size == 4 } ?: continue
            out += Entry(o.s("id") ?: continue, o.s("n") ?: continue, o.s("c")?.uppercase() ?: continue, bb.toDoubleArray())
        }
        indexCache = out
        return out
    }

    /** Drops every cached table (tests). */
    internal fun reset() {
        synchronized(loaded) { loaded.clear() }
        indexCache = null
    }

    fun city(id: String): HoodCity? = synchronized(loaded) {
        if (id in loaded) return loaded[id]
        val c = reader("$DIR$id.json")?.let { HoodCity.parse(id, it) }
        loaded[id] = c
        c
    }

    /**
     * The city table and unit holding [p]. A point in a gap the table leaves between its units (a large park such as Central Park or Prospect Park is
     * no unit of its own) reads the surrounding unit nearest to it, when units close in on it from all four directions within [SURROUND_M]; a point
     * outside every city box, or in open water at the edge of a table, is null.
     */
    fun unitAt(p: LatLng): Pair<HoodCity, HoodUnit>? {
        var gapCity: HoodCity? = null
        for (e in index()) {
            val b = e.box
            if (p.lat < b[0] || p.lat > b[2] || p.lng < b[1] || p.lng > b[3]) continue
            val c = city(e.id) ?: continue
            c.unitAt(p.lat, p.lng)?.let { return c to it }
            if (gapCity == null) gapCity = c
        }
        val c = gapCity ?: return null
        (surroundingUnit(c, p) ?: nearbyUnit(c, p))?.let { return c to it }
        return null
    }

    /** A point this close to a unit outside every outline (a city's edge, where simplified outlines stop short and nothing surrounds the point) reads that unit. */
    const val EDGE_M = 600.0

    /** The nearest unit within [EDGE_M] of [p] in eight directions, walked in 100 m steps; null when none is that close. */
    internal fun nearbyUnit(c: HoodCity, p: LatLng): HoodUnit? {
        val mLat = 1.0 / 111_320.0
        val mLng = 1.0 / (111_320.0 * kotlin.math.cos(Math.toRadians(p.lat)))
        // A hole inside one unit (units meet it in all four directions) stays a hole: only an edge point, open on some side, reads a neighbor.
        val closed = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1).all { (dy, dx) ->
            generateSequence(SURROUND_STEP_M) { it + SURROUND_STEP_M }.takeWhile { it <= SURROUND_M }.any { d -> c.unitAt(p.lat + dy * d * mLat, p.lng + dx * d * mLng) != null }
        }
        if (closed) return null
        var best: HoodUnit? = null
        var bestD = Double.MAX_VALUE
        for ((dy, dx) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1, 1 to 1, 1 to -1, -1 to 1, -1 to -1)) {
            val k = if (dy != 0 && dx != 0) 0.7071 else 1.0
            var d = SURROUND_STEP_M
            while (d <= EDGE_M && d < bestD) {
                val hit = c.unitAt(p.lat + dy * k * d * mLat, p.lng + dx * k * d * mLng)
                if (hit != null) { best = hit; bestD = d; break }
                d += SURROUND_STEP_M
            }
        }
        return best
    }

    /** A point farther than this from the nearest unit in some direction is not a gap between units but the edge of the table. */
    const val SURROUND_M = 2_500.0
    private const val SURROUND_STEP_M = 100.0

    /** The nearest unit found walking north, south, east and west from [p] in [SURROUND_STEP_M] steps; null unless all four directions meet a unit and at least two different units are met. */
    internal fun surroundingUnit(c: HoodCity, p: LatLng): HoodUnit? {
        val mLat = 1.0 / 111_320.0
        val mLng = 1.0 / (111_320.0 * kotlin.math.cos(Math.toRadians(p.lat)))
        var best: HoodUnit? = null
        var bestD = Double.MAX_VALUE
        val seen = HashSet<HoodUnit>()
        for ((dy, dx) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
            var d = SURROUND_STEP_M
            var hit: HoodUnit? = null
            while (d <= SURROUND_M && hit == null) {
                hit = c.unitAt(p.lat + dy * d * mLat, p.lng + dx * d * mLng)
                if (hit == null) d += SURROUND_STEP_M
            }
            if (hit == null) return null
            seen += hit
            if (d < bestD) { best = hit; bestD = d }
        }
        // A hole inside one unit stays a hole; a gap between at least two units is a park or similar open ground.
        return if (seen.size >= 2) best else null
    }

    /**
     * The NEIGHBORHOOD tier answer for [p]: the unit's 12-month counts, its per-kind ratios to the city's own rate as
     * notices (Higher than usual from 2x, as the other area tiers), and the classification. Null outside every unit.
     */
    fun assess(p: LatLng, nowMs: Long): SafetyAssessment? {
        val (hc, u) = unitAt(p) ?: return null
        val cls = SafetyClassifier.unit(hc, u)
        val counts = LinkedHashMap<SafetyCategory, Int>()
        val rates = LinkedHashMap<SafetyCategory, Double>()
        val notices = ArrayList<SafetyNotice>()
        val unitPhrase = "in the ${hc.unitWord}"
        for (k in SafetyClassifier.KINDS) {
            val cat = k.category ?: continue
            if (k.key !in hc.tracked) continue
            val n = u.counts[k.key] ?: 0
            counts[cat] = n
            if (hc.denominatorOf(u) == Denominator.RESIDENTS) rates[cat] = n * 100_000.0 / u.residents
            if (cls?.categories?.firstOrNull { it.key == k.key }?.included != true) continue
            val within = withinCity(hc, u, k.key)
            val level = SafetyLevel.forRatio(within)
            if (level == SafetyLevel.NONE || n < cat.minCount) continue
            val headline = "${cat.headline} is ${level.adjective} for ${hc.name}"
            val text = "$headline: $n ${cat.counted} in ${u.name}, ${hc.monthsLabel}, ${SafetyScorer.ratioText(within)}x the ${hc.name} rate."
            notices += SafetyNotice(cat, level, n, n / within, within, 0, null, unitPhrase, headline, text)
        }
        notices.sortWith(compareByDescending<SafetyNotice> { it.level }.thenByDescending { it.ratio })
        return SafetyAssessment(
            center = p, sourceId = "hood-${hc.id}", attribution = hc.attribution, periodLabel = hc.monthsLabel, unitPhrase = unitPhrase,
            cityName = hc.name, notices = notices, counts = counts, busiest = null, exposureAdjusted = false, truncated = false,
            computedAtMs = nowMs, tier = SafetyTier.NEIGHBOURHOOD, areaName = "${u.name}, ${hc.name}", dataYear = null,
            ratesPer100k = rates, tierLabel = "neighborhood level, ${hc.monthsLabel}", classification = cls,
        )
    }

    /** The unit's smoothed count ratio to its own city's rate for one kind (1.0 = the city's rate). */
    fun withinCity(hc: HoodCity, u: HoodUnit, key: String): Double {
        val n = u.counts[key] ?: 0
        return (n + SafetyClassifier.K) / (hc.expected(u, key) + SafetyClassifier.K)
    }
}
