package app.vela.core.safety

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * L-EST97 (EPSG:3301, GRS80 Lambert conformal conic, parallels 58 and 59 20', origin 57 31' 3.19415" N and 24 E, false
 * easting 500,000 and false northing 6,375,000) to WGS84 degrees, Snyder's inverse. [northing] is the Estonian "X",
 * [easting] the "Y". Returns lat, lng.
 */
internal fun lestToLatLng(northing: Double, easting: Double): Pair<Double, Double> {
    val a = 6378137.0
    val f = 1 / 298.257222101
    val e = sqrt(2 * f - f * f)
    fun m(p: Double) = cos(p) / sqrt(1 - e * e * sin(p).pow(2))
    fun t(p: Double) = tan(PI / 4 - p / 2) / ((1 - e * sin(p)) / (1 + e * sin(p))).pow(e / 2)
    val p1 = Math.toRadians(58.0)
    val p2 = Math.toRadians(59.0 + 20.0 / 60)
    val p0 = Math.toRadians(57.0 + 31.0 / 60 + 3.19415 / 3600)
    val n = (ln(m(p1)) - ln(m(p2))) / (ln(t(p1)) - ln(t(p2)))
    val bigF = m(p1) / (n * t(p1).pow(n))
    val rho0 = a * bigF * t(p0).pow(n)
    val x = easting - 500_000.0
    val y = northing - 6_375_000.0
    val rho = sign(n) * hypot(x, rho0 - y)
    val tp = (rho / (a * bigF)).pow(1 / n)
    val lam = atan2(x, rho0 - y) / n + Math.toRadians(24.0)
    var phi = PI / 2 - 2 * atan(tp)
    repeat(8) { phi = PI / 2 - 2 * atan(tp * ((1 - e * sin(phi)) / (1 + e * sin(phi))).pow(e / 2)) }
    return Math.toDegrees(phi) to Math.toDegrees(lam)
}

/**
 * Estonia, point level: the Police and Border Guard Board's open-data file of offences reported to it
 * (`opendata.smit.ee/ppa/csv/avalik_1.csv`, keyless, tab-separated, about 3.4 MB, refreshed daily, January 2025 on). Each
 * row is an offence type with a date, a clock time and a 500 m cell in L-EST97 (the cell center is used), so a place
 * answers by offences near it like any point feed. Tracked: pickpocketing ("pisivargus", phone and bag theft),
 * bicycle and moped theft, motor-vehicle theft and robbery ("roovimine"); the file's assault rows are a handful per year
 * (the police publish property offences), so violence is not a tracked category here. The whole file is read once per
 * [CACHE_MS] and shared by the point lookup and the national totals the baseline comes from.
 */
class EstoniaPoliceSource(
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
) : SafetySource {
    override val id = "ee-ppa"
    override val attribution = "Estonian Police and Border Guard Board"

    private class Loaded(val atMs: Long, val records: List<CrimeRecord>)

    @Volatile private var loaded: Loaded? = null
    private val lock = Mutex()

    /** The records of a file body: only the tracked categories that carry a readable cell. */
    internal fun parse(body: String): List<CrimeRecord> {
        val out = ArrayList<CrimeRecord>()
        var first = true
        for (line in body.lineSequence()) {
            if (first) { first = false; continue }
            if (line.isEmpty()) continue
            val p = line.split('\t').map { it.removeSurrounding("\"") }
            if (p.size < 17) continue
            val text = if (p[5].isEmpty()) p[4] else p[4] + " " + p[5]
            val m = OffenceMapper.map(text) ?: continue
            if (m.category !in TRACKED) continue
            val day = isoDay(p[1]) ?: continue
            val north = cellCentre(p[15]) ?: continue
            val east = cellCentre(p[16]) ?: continue
            val (lat, lng) = lestToLatLng(north, east)
            if (lat !in 57.4..60.0 || lng !in 21.3..28.6) continue
            out += CrimeRecord(lat, lng, m.category, day, clockHour(p[2]), m.weapon)
        }
        return out
    }

    /** "6587000-6587499" is the cell from 6,587,000 to 6,587,499: its center, or a bare number as it stands. */
    private fun cellCentre(text: String): Double? {
        val parts = text.split('-')
        val lo = parts[0].trim().toDoubleOrNull() ?: return null
        val hi = parts.getOrNull(1)?.trim()?.toDoubleOrNull() ?: return lo
        return (lo + hi) / 2
    }

    private suspend fun all(): List<CrimeRecord>? {
        fun fresh() = loaded?.takeIf { clock() - it.atMs in 0 until CACHE_MS }?.records
        fresh()?.let { return it }
        return lock.withLock {
            fresh() ?: run {
                val body = fetcher.get(URL) ?: return@run null
                val records = parse(body)
                if (records.isEmpty()) null else { loaded = Loaded(clock(), records); records }
            }
        }
    }

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val rows = all() ?: return null
        // An empty circle is returned as empty data (the repository reads it as "no local data"), not as a failed source.
        val near = rows.filter { abs(it.lat - req.center.lat) < 0.01 && SafetyScorer.distanceM(req.center.lat, req.center.lng, it.lat, it.lng) <= req.radiusM }
        return PointData(
            id, near, req.window.periodLabel(),
            monthsCovered = 12, priorYearCovered = rows.minOf { it.epochDay } <= req.window.priorStart.toEpochDay() + 31, tracked = TRACKED,
        )
    }

    override suspend fun cityTotals(window: SafetyWindow): Map<SafetyCategory, Int>? {
        val rows = all() ?: return null
        val from = window.currentStart.toEpochDay()
        val to = window.end.toEpochDay()
        val totals = HashMap<SafetyCategory, Int>()
        for (r in rows) if (r.epochDay in from..to) totals.merge(r.category, 1, Int::plus)
        return totals.ifEmpty { null }
    }

    companion object {
        const val URL = "https://opendata.smit.ee/ppa/csv/avalik_1.csv"
        const val CACHE_MS = 6L * 3_600_000
        val TRACKED = setOf(SafetyCategory.THEFT_PERSON, SafetyCategory.VEHICLE, SafetyCategory.BIKE_THEFT, SafetyCategory.ROBBERY)
    }
}
