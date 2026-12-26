package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.time.LocalDate
import java.time.YearMonth
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.cos

/**
 * England, Wales and Northern Ireland: `data.police.uk/api/crimes-street/all-crime`, one request per
 * month (street-snapped, anonymised points, month only, no time of day). Point assessments ask a small
 * `poly` box around the place (the 300 m counted circle plus a 50 percent margin); the map heat layer
 * keeps the wide one-mile request. The newest month comes from `crime-last-updated` (one request per
 * session, cached 6 hours), falling back to the two-month lag. An empty month inside the published range
 * is a true zero for the tracked categories; a year with no offence of any kind is outside the forces
 * this API serves and is no answer, never a quiet place. More than [maxFailedMonths] failed months is no
 * answer too. A 429 or 503 on one month is retried twice for that month without backing off the host;
 * the host backs off only after 3 consecutive failures.
 */
class UkPoliceSource(
    private val fetcher: SafetyFetcher,
    private val lagMonths: Int = 2,
    private val parallel: Int = 3,
    private val maxFailedMonths: Int = 2,
    private val clock: () -> Long = System::currentTimeMillis,
    private val retryFirstMs: Long = 2_000L,
    private val retrySecondMs: Long = 5_000L,
) : SafetySource {
    override val id = "uk-police"
    override val attribution = "UK Police open data (Open Government Licence)"

    @Serializable private class Loc(val latitude: String? = null, val longitude: String? = null)
    @Serializable private class Crime(val category: String = "", val location: Loc? = null, val month: String? = null)

    private val categories = mapOf(
        "theft-from-the-person" to SafetyCategory.THEFT_PERSON,
        "vehicle-crime" to SafetyCategory.VEHICLE,
        "robbery" to SafetyCategory.ROBBERY,
        "violent-crime" to SafetyCategory.VIOLENCE,
        "bicycle-theft" to SafetyCategory.BIKE_THEFT,
        "possession-of-weapons" to SafetyCategory.WEAPONS,
    )

    /** The place's own force: its rates relative to London's from [UkForceRates]; null when the force cannot be named (then no answer, never London's rates). */
    override suspend fun localBaseline(center: LatLng, window: SafetyWindow, exposure: ExposureSource?): CityBaseline? {
        val body = fetcher.get(UkForceRates.locateUrl(center)) ?: return null
        val force = parseObject(body)?.s("force") ?: return null
        return UkForceRates.baseline(force)
    }

    /** Point assessment: a small polygon around the place covering the counted circle plus a 50 percent margin. */
    fun urlFor(lat: Double, lng: Double, month: YearMonth): String {
        val dLat = POINT_HALF_M / 110_574.0
        val dLng = POINT_HALF_M / (111_320.0 * cos(Math.toRadians(lat.coerceIn(-85.0, 85.0))))
        fun f(v: Double): String = "%.5f".format(java.util.Locale.ROOT, v)
        val poly = "${f(lat + dLat)},${f(lng - dLng)}:${f(lat + dLat)},${f(lng + dLng)}:" +
            "${f(lat - dLat)},${f(lng + dLng)}:${f(lat - dLat)},${f(lng - dLng)}"
        return "https://data.police.uk/api/crimes-street/all-crime?poly=$poly&date=$month"
    }

    /** Heat layer: the wide one-mile request it has always used. */
    fun wideUrlFor(lat: Double, lng: Double, month: YearMonth): String =
        "https://data.police.uk/api/crimes-street/all-crime?lat=${"%.5f".format(java.util.Locale.ROOT, lat)}&lng=${"%.5f".format(java.util.Locale.ROOT, lng)}&date=$month"

    override suspend fun load(req: SafetyRequest): SafetyData? {
        // The map heat layer passes its own radius (the view half-diagonal); it keeps the wide request.
        if (req.radiusM != SAFETY_RADIUS_M) return loadWide(req)
        val t0 = System.nanoTime()
        val newest = newestPublished(req.window.end)
        val retries = AtomicInteger(0)
        val results = fetchYear(req.center.lat, req.center.lng, newest, retries, point = true)
        val ok = results.count { it.second != null }
        if (results.size - ok > maxFailedMonths) { vlog("uk load empty: reason=too-many-failed-months ok=$ok/${results.size} newest=$newest"); return null }
        val records = ArrayList<CrimeRecord>()
        var rawTotal = 0
        for ((_, month) in results) {
            val m = month ?: continue
            rawTotal += m.rawCount
            records += m.records
        }
        // No offence of any kind in a year: outside the forces this API serves, never a quiet place.
        if (rawTotal == 0) { vlog("uk load empty: reason=raw-total-zero ok=$ok/${results.size} newest=$newest"); return null }
        if (ok < 12 - maxFailedMonths - 1) { vlog("uk load empty: reason=too-few-months ok=$ok"); return null }
        val oldest = results.minOf { it.first }
        val latest = results.maxOf { it.first }
        val data = PointData(
            sourceId = id, records = records, monthsCovered = ok,
            periodLabel = "${SafetyScorer.monthLabel(oldest.atDay(1))} to ${SafetyScorer.monthLabel(latest.atDay(1))}",
            currentFromDay = oldest.atDay(1).toEpochDay(),
        )
        val ms = (System.nanoTime() - t0) / 1_000_000
        runCatching { android.util.Log.i("VelaSafety", "uk months=$ok/${results.size} ms=$ms retries=${retries.get()} source=network tier=point") }
        return data
    }

    /** The map heat layer's data: the wide one-mile request, one month at a time, with the old counting. */
    private suspend fun loadWide(req: SafetyRequest): SafetyData? {
        val newest = newestPublished(req.window.end)
        val retries = AtomicInteger(0)
        val results = fetchYear(req.center.lat, req.center.lng, newest, retries, point = false)
        if (results.count { it.second == null } > maxFailedMonths) return null
        val records = ArrayList<CrimeRecord>()
        var covered = 0
        var oldest: YearMonth? = null
        var latest: YearMonth? = null
        for ((m, month) in results) {
            if (month == null || month.rawCount == 0) continue
            covered++
            if (oldest == null || m < oldest) oldest = m
            if (latest == null || m > latest) latest = m
            records += month.records
        }
        if (covered < 12 - maxFailedMonths - 1) return null
        return PointData(
            sourceId = id, records = records, monthsCovered = covered,
            periodLabel = "${SafetyScorer.monthLabel(oldest!!.atDay(1))} to ${SafetyScorer.monthLabel(latest!!.atDay(1))}",
            currentFromDay = oldest.atDay(1).toEpochDay(),
        )
    }

    /** The 12 months ending at [newest], at most 3 requests at a time through the shared gate (the gate wraps only the request, never the retry wait). */
    private suspend fun fetchYear(lat: Double, lng: Double, newest: YearMonth, retries: AtomicInteger, point: Boolean): List<Pair<YearMonth, Month?>> = coroutineScope {
        newest.let { n -> (0 until 12).map { n.minusMonths(it.toLong()) } }.map { m ->
            async { m to fetchMonth(lat, lng, m, retries, point) }
        }.awaitAll()
    }

    /** One month, retried twice on 429/503 (Retry-After or 2 s, then 5 s) without backing off the host. */
    private suspend fun fetchMonth(lat: Double, lng: Double, month: YearMonth, retries: AtomicInteger, point: Boolean): Month? {
        var retryAfterMs: Long? = null
        for (attempt in 0..MAX_RETRIES) {
            if (attempt > 0) {
                retries.incrementAndGet()
                val waitMs = if (attempt == 1) (retryAfterMs ?: retryFirstMs) else retrySecondMs
                try {
                    delay(waitMs)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A broken clock never stops the lookup.
                }
            }
            val url = if (point) urlFor(lat, lng, month) else wideUrlFor(lat, lng, month)
            val t0 = System.nanoTime()
            val reply = try {
                GATE.withPermit { fetcher.getWithStatus(url, countThrottle = attempt == MAX_RETRIES) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vlog("uk month=$month try=$attempt exc=${e.javaClass.simpleName} ms=${(System.nanoTime() - t0) / 1_000_000}")
                null
            }
            if (reply == null) {
                vlog("uk month=$month try=$attempt reply=null (socket failure, timeout or host backoff) ms=${(System.nanoTime() - t0) / 1_000_000}")
                return null
            }
            if (reply.status == 429 || reply.status == 503) {
                retryAfterMs = reply.retryAfterMs
                if (attempt < MAX_RETRIES) continue else return null
            }
            val parsed = parseMonth(reply.body, month)
            vlog("uk month=$month try=$attempt status=${reply.status} bytes=${reply.body?.length ?: -1} raw=${parsed?.rawCount ?: -1} kept=${parsed?.records?.size ?: -1} ms=${(System.nanoTime() - t0) / 1_000_000}")
            return parsed
        }
        return null
    }

    /** The newest published month, asked once per session (6 hours); the two-month lag when it fails (a failed lookup is never cached, so recovery is retried). */
    internal suspend fun newestPublished(windowEnd: LocalDate): YearMonth {
        val now = clock()
        newestCache?.let { if (now - newestCacheAt in 0 until LAST_UPDATED_TTL_MS) return it }
        val fallback = YearMonth.from(windowEnd).minusMonths(lagMonths.toLong())
        var raw: String? = null
        val newest = try {
            fetcher.get(LAST_UPDATED_URL)?.also { raw = it }?.let { parseLastUpdated(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            vlog("uk last-updated exc=${e.javaClass.simpleName}")
            null
        }
        if (newest == null) {
            vlog("uk last-updated raw=${raw?.take(80)} parsed=null fallback=$fallback")
            return fallback
        }
        vlog("uk last-updated raw=${raw?.take(80)} newest=$newest months=${newest.minusMonths(11)}..$newest")
        newestCache = newest
        newestCacheAt = now
        return newest
    }

    internal fun parseLastUpdated(body: String): YearMonth? = try {
        YearMonth.parse((parseObject(body)?.s("date") ?: return null).substring(0, 7))
    } catch (e: Exception) {
        null
    }

    private fun vlog(msg: String) {
        runCatching { android.util.Log.i("VelaSafety", msg) }
    }

    companion object {
        /** One gate shared by every caller of this source: 3 crime-month requests at a time. */
        internal val GATE = Semaphore(3)

        /** Half-side of the point box: the 300 m counted circle plus a 50 percent margin. */
        const val POINT_HALF_M = 450.0

        /** The newest published month; at most one request per session (6 hours). */
        const val LAST_UPDATED_URL = "https://data.police.uk/api/crime-last-updated"
        const val LAST_UPDATED_TTL_MS = 6L * 60 * 60 * 1_000

        /** A 429 or 503 is retried twice: after Retry-After or 2 s, then after 5 s. */
        const val MAX_RETRIES = 2
    }

    @Volatile private var newestCache: YearMonth? = null
    @Volatile private var newestCacheAt: Long = 0L

    /** [rawCount] counts every offence the API listed; [records] only the traveller categories among them. */
    private class Month(val rawCount: Int, val records: List<CrimeRecord>)

    private fun parseMonth(body: String?, month: YearMonth): Month? {
        if (body == null) return null
        val list = try {
            SAFETY_JSON.decodeFromString(ListSerializer(Crime.serializer()), body)
        } catch (e: Exception) {
            vlog("uk month=$month parse failed exc=${e.javaClass.simpleName} msg=${e.message?.take(120)}")
            return null
        }
        val out = ArrayList<CrimeRecord>()
        for (c in list) {
            val cat = categories[c.category] ?: continue
            val loc = c.location ?: continue
            val lat = loc.latitude?.toDoubleOrNull() ?: continue
            val lng = loc.longitude?.toDoubleOrNull() ?: continue
            val day = try { YearMonth.parse(c.month ?: continue).atDay(1).toEpochDay() } catch (e: Exception) { continue }
            out += CrimeRecord(lat, lng, cat, day, null, cat == SafetyCategory.WEAPONS)
        }
        return Month(list.size, out)
    }
}
