package app.vela.core.safety

import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.util.zip.ZipInputStream
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** UTM zone 10 north (EPSG:26910, what the Vancouver Police Department's files use) to WGS84 degrees, Snyder's inverse series. Returns lat, lng. */
internal fun utm10ToLatLng(easting: Double, northing: Double): Pair<Double, Double> {
    val a = 6378137.0
    val e2 = 0.00669437999014
    val k0 = 0.9996
    val ep2 = e2 / (1 - e2)
    val x = easting - 500000.0
    val m = northing / k0
    val mu = m / (a * (1 - e2 / 4 - 3 * e2 * e2 / 64 - 5 * e2.pow(3) / 256))
    val e1 = (1 - sqrt(1 - e2)) / (1 + sqrt(1 - e2))
    val phi1 = mu + (3 * e1 / 2 - 27 * e1.pow(3) / 32) * sin(2 * mu) + (21 * e1 * e1 / 16 - 55 * e1.pow(4) / 32) * sin(4 * mu) +
        (151 * e1.pow(3) / 96) * sin(6 * mu) + (1097 * e1.pow(4) / 512) * sin(8 * mu)
    val s = sin(phi1)
    val c1 = ep2 * cos(phi1).pow(2)
    val t1 = tan(phi1).pow(2)
    val n1 = a / sqrt(1 - e2 * s * s)
    val r1 = a * (1 - e2) / (1 - e2 * s * s).pow(1.5)
    val d = x / (n1 * k0)
    val lat = phi1 - (n1 * tan(phi1) / r1) * (d * d / 2 - (5 + 3 * t1 + 10 * c1 - 4 * c1 * c1 - 9 * ep2) * d.pow(4) / 24 +
        (61 + 90 * t1 + 298 * c1 + 45 * t1 * t1 - 252 * ep2 - 3 * c1 * c1) * d.pow(6) / 720)
    val lon = Math.toRadians(-123.0) + (d - (1 + 2 * t1 + c1) * d.pow(3) / 6 +
        (5 - 2 * c1 + 28 * t1 - 3 * c1 * c1 + 8 * ep2 + 24 * t1 * t1) * d.pow(5) / 120) / cos(phi1)
    return Math.toDegrees(lat) to Math.toDegrees(lon)
}

/**
 * Vancouver, point level: the Vancouver Police Department's GeoDASH open-data page offers one zip of crime incidents
 * per year (`crimedata_download/AllNeighbourhoods_<year>/crimedata_csv_AllNeighbourhoods_<year>.zip`, about 0.5 MB, data
 * to within days of today), each row a type, a date with hour and a hundred-block point in UTM zone 10. The two
 * newest years are fetched once per hour at most and shared by the point lookup and the city totals. The force
 * publishes no location for violent rows: every "Offence Against a Person" and "Homicide" row sits at X = 0, Y = 0
 * ("OFFSET TO PROTECT PRIVACY"), so violence is not a tracked category here (no data, never "none"); the tracked
 * categories are theft of and from vehicles and of bicycles. Other theft, break-ins, mischief and collisions are not
 * traveller categories. Coordinates are hundred-block centers.
 */
class VancouverSource(
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
) : SafetySource {
    override val id = "vancouver"
    override val attribution = "Vancouver Police Department open data"

    private class Loaded(val atMs: Long, val key: Int, val records: List<CrimeRecord>)

    @Volatile private var loaded: Loaded? = null

    private fun url(year: Int) = "https://geodash.vpd.ca/opendata/crimedata_download/AllNeighbourhoods_$year/crimedata_csv_AllNeighbourhoods_$year.zip"

    /** The CSV text of the first .csv entry of a zip, or null. */
    internal fun unzipCsv(bytes: ByteArray): String? = try {
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            var e = z.nextEntry
            while (e != null && !e.name.endsWith(".csv", ignoreCase = true)) e = z.nextEntry
            if (e == null) null else {
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = z.read(buf)
                    if (n < 0) break
                    if (out.size() + n > MAX_CSV_BYTES) return null
                    out.write(buf, 0, n)
                }
                out.toString(Charsets.UTF_8.name())
            }
        }
    } catch (ex: Exception) {
        null
    }

    internal fun parse(csv: String): List<CrimeRecord> {
        val out = ArrayList<CrimeRecord>()
        var first = true
        for (line in csv.lineSequence()) {
            if (first) { first = false; continue }
            val p = line.split(',')
            if (p.size < 10) continue
            // The hundred-block and area-name columns may carry a comma: take the first six and the last two fields.
            val m = OffenceMapper.map(p[0]) ?: continue
            // A category the source does not track is no data, never zero: skip it even with coordinates.
            if (m.category !in TRACKED) continue
            val y = p[1].toIntOrNull() ?: continue
            val mo = p[2].toIntOrNull() ?: continue
            val d = p[3].toIntOrNull() ?: continue
            val east = p[p.size - 2].toDoubleOrNull() ?: continue
            val north = p[p.size - 1].toDoubleOrNull() ?: continue
            if (east <= 0.0 || north <= 0.0) continue
            val day = try { LocalDate.of(y, mo, d).toEpochDay() } catch (ex: Exception) { continue }
            val hour = p[4].toIntOrNull()?.takeIf { it in 0..23 && !(it == 0 && p[5].trim() == "0") }
            val (lat, lng) = utm10ToLatLng(east, north)
            out += CrimeRecord(lat, lng, m.category, day, hour, m.weapon)
        }
        return out
    }

    /** Every traveller-category record of the two newest years, kept an hour; null when a year's file cannot be had. */
    private suspend fun all(window: SafetyWindow): List<CrimeRecord>? {
        val year = window.end.year
        fun fresh() = loaded?.takeIf { it.key == year && clock() - it.atMs in 0 until CACHE_MS }?.records
        fresh()?.let { return it }
        return lock.withLock { fresh() ?: download(window) }
    }

    private suspend fun download(window: SafetyWindow): List<CrimeRecord>? {
        val year = window.end.year
        val records = ArrayList<CrimeRecord>()
        // The earlier year is fetched first and is always needed. The newest year's file may not exist yet in January:
        // only then is it skipped (anywhere else a failed download is no answer, never a year with its recent months missing).
        for (y in listOf(year - 1, year)) {
            val bytes = fetcher.getBytes(url(y))
            if (bytes == null) { if (y == year && window.end.monthValue == 1) continue else return null }
            records += parse(unzipCsv(bytes) ?: return null)
        }
        if (records.isEmpty()) return null
        loaded = Loaded(clock(), year, records)
        return records
    }

    private val lock = kotlinx.coroutines.sync.Mutex()

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val rows = all(req.window) ?: return null
        val near = rows.filter { SafetyScorer.distanceM(req.center.lat, req.center.lng, it.lat, it.lng) <= req.radiusM }
        if (near.isEmpty()) return null
        return PointData(
            id, near, req.window.periodLabel(),
            monthsCovered = 12, priorYearCovered = false, tracked = TRACKED,
        )
    }

    override suspend fun cityTotals(window: SafetyWindow): Map<SafetyCategory, Int>? {
        val rows = all(window) ?: return null
        val from = window.currentStart.toEpochDay()
        val to = window.end.toEpochDay()
        val totals = HashMap<SafetyCategory, Int>()
        for (r in rows) if (r.epochDay in from..to) totals.merge(r.category, 1, Int::plus)
        return totals.ifEmpty { null }
    }

    companion object {
        const val CACHE_MS = 3_600_000L
        const val MAX_CSV_BYTES = 8 * 1024 * 1024
        val TRACKED = setOf(SafetyCategory.VEHICLE, SafetyCategory.BIKE_THEFT)
    }
}
