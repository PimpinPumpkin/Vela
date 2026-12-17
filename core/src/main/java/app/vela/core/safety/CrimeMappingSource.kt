package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * US police and sheriff agencies that publish through crimemapping.com (the site's own map call, no key, no cookie):
 * `POST /map/MapUpdated` with a web-mercator rectangle, the offence categories and an explicit date range returns the
 * map's pins: each pin is an incident (category id in `l`) or a stack of them (100 + category id, its incident ids in
 * `i`), at most 1,000 incidents per call and at most 180 days back. The pins carry no date or hour, so the answer is
 * the last 5 calendar months as a whole ([MONTHS]); categories: assault 2, homicide 8 and sex crimes 11 = violence,
 * motor vehicle theft 9 and vehicle break-in 14 = vehicle, robbery 10, weapons 15. The feed has no city-wide total,
 * so the baseline is the same feed over the 3 km square around the place's 2 km grid cell (nine rectangles, a
 * rectangle that hits the 1,000 cap is split in four once, any still capped makes the baseline unknown) put through
 * the exposure model: the notice then reads against "the surrounding area". Only agencies that publish there answer
 * (a place no agency covers returns no pins: no data, never quiet).
 */
class CrimeMappingSource(private val fetcher: SafetyFetcher) : SafetySource {
    override val id = "crimemapping"
    override val attribution = "crimemapping.com, police agency data (personal use)"

    private class Pins(val incidents: List<Triple<Double, Double, SafetyCategory>>, val capped: Boolean)

    private fun merc(lat: Double, lng: Double): Pair<Double, Double> =
        lng * 20037508.34 / 180 to ln(tan((90 + lat) * PI / 360)) / (PI / 180) * 20037508.34 / 180

    private fun unmerc(x: Double, y: Double): Pair<Double, Double> =
        atan(exp(y * PI / 20037508.34)) * 360 / PI - 90 to x * 180 / 20037508.34

    internal fun category(id: Int): SafetyCategory? = when (id) {
        2, 8, 11 -> SafetyCategory.VIOLENCE
        9, 14 -> SafetyCategory.VEHICLE
        10 -> SafetyCategory.ROBBERY
        15 -> SafetyCategory.WEAPONS
        else -> null
    }

    internal fun body(south: Double, west: Double, north: Double, east: Double, from: LocalDate, to: LocalDate): String {
        val (x0, y0) = merc(south, west)
        val (x1, y1) = merc(north, east)
        fun f(d: Double) = "%.2f".format(java.util.Locale.ROOT, d)
        val ring = "{\"rings\":[[" + listOf(x0 to y0, x0 to y1, x1 to y1, x1 to y0, x0 to y0).joinToString(",") { (x, y) -> "[${f(x)},${f(y)}]" } +
            "]],\"spatialReference\":{\"wkid\":102100}}"
        val fmt = DateTimeFormatter.BASIC_ISO_DATE
        val filter = buildJsonObject {
            putJsonArray("SelectedCategories") { for (c in CATEGORY_IDS) add(kotlinx.serialization.json.JsonPrimitive(c.toString())) }
            putJsonObject("SpatialFilter") { put("FilterType", 2); put("Filter", ring) }
            putJsonObject("TemporalFilter") { put("FilterType", "Explicit"); put("ExplicitStartDate", from.format(fmt)); put("ExplicitEndDate", to.format(fmt)) }
            putJsonArray("AgencyFilter") {}
        }.toString()
        return "filterdata=${enc(filter)}&shareMapID=&shareMapExtent=&alertID=&spatfilter=${enc(ring)}"
    }

    private suspend fun pins(south: Double, west: Double, north: Double, east: Double, from: LocalDate, to: LocalDate): Pins? {
        val reply = fetcher.get(URL, mapOf("Content-Type" to "application/x-www-form-urlencoded", "X-Requested-With" to "XMLHttpRequest", "Referer" to "https://www.crimemapping.com/map"), body(south, west, north, east, from, to)) ?: return null
        val result = parseObject(reply)?.get("result") as? JsonObject ?: return null
        val rs = result["rs"] as? JsonArray ?: return null
        val out = ArrayList<Triple<Double, Double, SafetyCategory>>()
        for (e in rs) {
            val o = e as? JsonObject ?: continue
            val l = o["l"].dbl()?.toInt() ?: continue
            val cat = category(if (l >= 100) l - 100 else l) ?: continue
            val (lat, lng) = unmerc(o["x"].dbl() ?: continue, o["y"].dbl() ?: continue)
            repeat((o["i"] as? JsonArray)?.size?.coerceAtLeast(1) ?: 1) { out += Triple(lat, lng, cat) }
        }
        return Pins(out, (result["nr"].dbl() ?: 0.0) >= CAP)
    }

    /** The span the data covers ("Jun 2026 to Nov 2026"): a month that has only just begun (the first week) is not named as the end of the window. */
    internal fun periodLabel(from: LocalDate, to: LocalDate): String {
        val end = if (to.dayOfMonth <= 7) to.minusMonths(1) else to
        return "${SafetyScorer.monthLabel(from)} to ${SafetyScorer.monthLabel(end)}"
    }

    private fun span(end: LocalDate): Pair<LocalDate, LocalDate> = end.minusMonths(MONTHS.toLong()) to end

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val (from, to) = span(req.window.end)
        val dLat = req.radiusM / 110_574.0
        val dLng = req.radiusM / (111_320.0 * cos(Math.toRadians(req.center.lat)))
        val p = pins(req.center.lat - dLat, req.center.lng - dLng, req.center.lat + dLat, req.center.lng + dLng, from, to) ?: return null
        if (p.incidents.isEmpty()) return null
        val day = to.toEpochDay()
        return PointData(
            id, p.incidents.map { (la, lo, c) -> CrimeRecord(la, lo, c, day, null, c == SafetyCategory.WEAPONS) },
            periodLabel(from, to), monthsCovered = MONTHS, priorYearCovered = false, truncated = p.capped,
            currentFromDay = from.toEpochDay(), tracked = TRACKED,
        )
    }

    private fun cellOf(center: LatLng): Pair<Double, Double> =
        (Math.floor(center.lat / CELL) + 0.5) * CELL to (Math.floor(center.lng / CELL) + 0.5) * CELL

    override fun baselineKey(center: LatLng): String? =
        cellOf(center).let { "%.3f:%.3f".format(java.util.Locale.ROOT, it.first, it.second) }

    override suspend fun localBaseline(center: LatLng, window: SafetyWindow, exposure: ExposureSource?): CityBaseline? {
        val (cLat, cLng) = cellOf(center)
        val (from, to) = span(window.end)
        val step = WIDE_HALF * 2 / 3
        val lngStep = step / cos(Math.toRadians(cLat))
        val gate = Semaphore(3)
        val counts = HashMap<SafetyCategory, Int>()
        // Seen by nine concurrent tiles: a plain var would race, so failures use an AtomicBoolean
        // that is set on both failure exits and read before every request.
        val failed = AtomicBoolean(false)
        suspend fun add(s: Double, w: Double, n: Double, e: Double, depth: Int): Boolean {
            if (failed.get()) return false
            val p = gate.withPermit { if (failed.get()) null else pins(s, w, n, e, from, to) }
            if (p == null) { failed.set(true); return false }
            if (p.capped) {
                if (depth >= 1) { failed.set(true); return false }
                val mLat = (s + n) / 2
                val mLng = (w + e) / 2
                return listOf(s to w, s to mLng, mLat to w, mLat to mLng).all { (a, b) -> add(a, b, a + (n - s) / 2, b + (e - w) / 2, depth + 1) }
            }
            synchronized(counts) { for ((_, _, c) in p.incidents) counts.merge(c, 1, Int::plus) }
            return true
        }
        val ok = coroutineScope {
            (0 until 9).map { i ->
                val s = cLat - WIDE_HALF + (i / 3) * step
                val w = cLng - WIDE_HALF / cos(Math.toRadians(cLat)) + (i % 3) * lngStep
                async { add(s, w, s + step, w + lngStep, 0) }
            }.awaitAll()
        }
        if (ok.any { !it }) return null
        // No incident at all in the 3 km square: no agency publishes here, which is no data, not a quiet baseline.
        if (counts.isEmpty()) return null
        // The 3 km square holds about as much as a circle of this radius: the exposure model's expected count is taken for that circle.
        val wideRadius = (WIDE_HALF * 2 * 110_574.0 / sqrt(PI)).toInt()
        val units = exposure?.at(cLat, cLng, wideRadius)?.units
        val scale = HashMap<SafetyCategory, Double>()
        for (c in TRACKED) {
            val expected = SafetyModel.expected(c, 1.0, units, MONTHS, wideRadius)
            scale[c] = ((counts[c] ?: 0) / expected).coerceIn(0.05, 20.0)
        }
        return CityBaseline("the surrounding area", scale)
    }

    companion object {
        const val URL = "https://www.crimemapping.com/map/MapUpdated"
        const val MONTHS = 5
        const val CAP = 1000
        const val CELL = 0.02
        const val WIDE_HALF = 0.0135
        val CATEGORY_IDS = listOf(2, 8, 9, 10, 11, 14, 15)
        val TRACKED = setOf(SafetyCategory.VIOLENCE, SafetyCategory.VEHICLE, SafetyCategory.ROBBERY, SafetyCategory.WEAPONS)
    }
}
