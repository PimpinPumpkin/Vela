package app.vela.core.safety

import app.vela.core.model.LatLng
import app.vela.core.util.AtomicFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.floor

/** Where assessments and city baselines are kept between launches. Entries older than the repository's TTL are ignored. */
interface SafetyStore {
    fun get(key: String): Pair<Long, String>?
    fun put(key: String, atMs: Long, json: String)
}

class MemorySafetyStore : SafetyStore {
    private val map = HashMap<String, Pair<Long, String>>()
    @Synchronized override fun get(key: String) = map[key]
    @Synchronized override fun put(key: String, atMs: Long, json: String) { map[key] = atMs to json }
}

/** One JSON file holding every entry; written atomically, capped at [maxEntries] (oldest dropped). */
class FileSafetyStore(private val file: File, private val maxEntries: Int = 200) : SafetyStore {
    private var map: MutableMap<String, Pair<Long, String>>? = null

    @Synchronized private fun load(): MutableMap<String, Pair<Long, String>> {
        map?.let { return it }
        val m = LinkedHashMap<String, Pair<Long, String>>()
        try {
            if (file.exists()) {
                (parseObject(file.readText()) ?: JsonObject(emptyMap())).forEach { (k, v) ->
                    val o = v as? JsonObject ?: return@forEach
                    val at = o["at"].dbl()?.toLong() ?: return@forEach
                    val j = o.s("json") ?: return@forEach
                    m[k] = at to j
                }
            }
        } catch (e: Exception) {
            m.clear()
        }
        map = m
        return m
    }

    @Synchronized override fun get(key: String) = load()[key]

    @Synchronized override fun put(key: String, atMs: Long, json: String) {
        val m = load()
        m.remove(key)
        m[key] = atMs to json
        while (m.size > maxEntries) m.remove(m.keys.first())
        val out = buildJsonObject {
            m.forEach { (k, v) -> put(k, buildJsonObject { put("at", v.first); put("json", v.second) }) }
        }
        try {
            file.parentFile?.mkdirs()
            AtomicFiles.writeText(file, out.toString())
        } catch (e: Exception) {
            // A cache that cannot be written is only a cache miss next time.
        }
    }
}

/**
 * The seam the app calls (BUILD B draws from it). Nothing here runs on a timer: a lookup happens when a place sheet,
 * route card or safety page asks. A place is snapped to a [CELL_DEG] grid cell first, so every place in a cell shares
 * one answer and one cache entry; an answer is kept [ttlMs] (30 days, the data is monthly), the city baseline the
 * same. A failed or empty lookup is remembered for [failTtlMs] (30 minutes) in memory only so a re-open does not hammer a
 * refused host, and a source whose load or city totals failed is not asked again by ANY cell or map-layer box for
 * [SOURCE_WAIT_MS] (the UK street-level source keeps its own one-minute cell rule: one bad request of twelve must not hide
 * a whole country).
 * Concurrent callers for one cell share one lookup. No Google request is ever made. Every method returns null or an
 * empty list on failure and never throws except [CancellationException].
 */
class SafetyRepository(
    private val sources: Map<String, SafetySource>,
    private val exposure: ExposureSource? = null,
    private val cityAlert: CityAlertSource? = null,
    private val store: SafetyStore = MemorySafetyStore(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val today: () -> LocalDate = { LocalDate.now() },
    private val ttlMs: Long = 30L * 24 * 3_600_000,
    private val failTtlMs: Long = 30L * 60_000,
    private val recentTtlMs: Long = 15L * 60_000,
    private val world: SafetyWorldSource? = null,
) {
    private val locks = HashMap<String, Mutex>()
    private val failures = HashMap<String, Long>()
    private val recent = HashMap<String, Pair<Long, List<RecentIncident>>>()
    private val sourceFailures = HashMap<String, Long>()

    /** Answers made this run, by place: what a page draws in its first frame. */
    private val ready = java.util.concurrent.ConcurrentHashMap<String, SafetyAssessment>()
    private val warmed = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    private fun readyKey(p: LatLng, preferHood: Boolean) = "%.4f:%.4f:$preferHood".format(java.util.Locale.ROOT, p.lat, p.lng)
    private fun regionKey(p: LatLng) = "${floor(p.lat * 2)}:${floor(p.lng * 2)}"

    /** The held answer for the place: a map read only, safe on the main thread. */
    fun ready(p: LatLng, preferHood: Boolean = false): SafetyAssessment? = ready[readyKey(p, preferHood)]

    /** True once [ahead] ran in this half degree cell: its bundled tables are parsed and another [ahead] takes milliseconds. */
    fun isWarm(p: LatLng): Boolean = warmed.containsKey(regionKey(p))

    /** The answer that needs no request (stored, else the bundled neighborhood, city or country tier), kept for [ready] until [assess] has a finer one. */
    fun ahead(p: LatLng, placeIso: String? = null, preferHood: Boolean = false): SafetyAssessment? {
        val a = try {
            (if (preferHood) classified(p, hoodAssess(p), placeIso) else null)
                ?: cached(p, placeIso)
                ?: classified(p, world?.assess(snap(p), clock(), placeIso), placeIso)
        } catch (e: Exception) {
            null
        }
        if (ready.size > MAX_BOOKKEEPING) ready.clear()
        if (a != null) ready.putIfAbsent(readyKey(p, preferHood), a)
        warmed[regionKey(p)] = true
        return a
    }

    /** The id of the source a lookup at [p] would have to send a request to; null when it is bundled or already stored. */
    fun requestSource(p: LatLng, placeIso: String? = null): String? {
        val c = snap(p)
        val profile = SafetyProfiles.matching(c, placeIso).firstOrNull { it.sourceId in sources } ?: return null
        if (sources[profile.sourceId] is AreaTableSource || pointCachedQuiet(profile, c) != null) return null
        return profile.sourceId
    }

    /**
     * True while [profile]'s source failed a load or its city totals within [SOURCE_WAIT_MS]: every cell of that profile
     * skips it to the next tier. Keyed by profile, so one crimemapping agency that fails never holds back another city.
     */
    @Synchronized private fun sourceWaiting(profile: SafetyProfile): Boolean {
        val at = sourceFailures[profile.id] ?: return false
        if (clock() - at in 0 until SOURCE_WAIT_MS) return true
        sourceFailures.remove(profile.id)
        return false
    }

    @Synchronized private fun markSourceFailed(profile: SafetyProfile) {
        if (profile.sourceId != "uk-police") sourceFailures[profile.id] = clock()
    }

    /** Background refreshes and late exposure refinements; never blocks a published answer. */
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Synchronized private fun lockFor(k: String): Mutex {
        if (locks.size > MAX_BOOKKEEPING) locks.entries.removeAll { !it.value.isLocked }
        return locks.getOrPut(k) { Mutex() }
    }

    /** The failure marker for [k] when it is still inside [failTtlMs]; expired markers are dropped so the map stays small. */
    @Synchronized private fun recentFailure(k: String): Boolean {
        if (failures.size > MAX_BOOKKEEPING) failures.entries.removeAll { clock() - it.value !in 0 until failTtlMs }
        val at = failures[k] ?: return false
        // A street-level UK lookup is 12 plain requests: one bad link must not hide the place's own data for ten minutes.
        val ttl = if (k.startsWith("a:uk-police:")) minOf(failTtlMs, UK_FAIL_TTL_MS) else failTtlMs
        return clock() - at in 0 until ttl
    }

    /** The center of the grid cell holding [p]: what every place in the cell is scored at. */
    fun snap(p: LatLng): LatLng = LatLng(
        (floor(p.lat / CELL_DEG) + 0.5) * CELL_DEG,
        (floor(p.lng / CELL_DEG) + 0.5) * CELL_DEG,
    )

    /** True when a crime source is wired for the place (cheap, no request): the cue to show a safety row at all. */
    fun covers(p: LatLng): Boolean =
        SafetyProfiles.matching(snap(p)).any { it.sourceId in sources } || (world != null && SafetyWorld.countryAt(snap(p)) != null)

    private fun key(profile: SafetyProfile, c: LatLng, end: LocalDate = today()): String {
        val base = "a:${profile.sourceId}:${"%.4f".format(java.util.Locale.ROOT, c.lat)}:${"%.4f".format(java.util.Locale.ROOT, c.lng)}"
        // UK answers cover a published month range that moves monthly; the window month keeps ranges apart.
        return if (profile.sourceId == "uk-police") "$base:${YearMonth.from(end)}" else base
    }

    /** UK point answers expire after 14 days; everything else keeps the repository TTL. */
    private fun ttlFor(sourceId: String): Long = if (sourceId == "uk-police") UK_TTL_MS else ttlMs

    private fun worldKey(c: LatLng, placeIso: String? = null): String? {
        val iso = SafetyWorld.countryIsoAt(c, placeIso) ?: return null
        val city = SafetyWorld.cityAt(c)?.takeIf { it.iso2 == iso }
        return if (city != null) "wc:$iso:${if (city.borough) "b:" else ""}${city.name}" else "w:$iso"
    }

    /** The stored answer for the place, without a request; null when absent or older than the TTL. Carries the place's classification. */
    fun cached(p: LatLng, placeIso: String? = null): SafetyAssessment? = classified(p, cachedRaw(p, placeIso), placeIso)

    private fun cachedRaw(p: LatLng, placeIso: String? = null): SafetyAssessment? {
        val c = snap(p)
        // Every profile that holds the cell, in the order assessRaw tries them: the first stored answer wins.
        for (profile in SafetyProfiles.matching(c, placeIso)) {
            if (coarserThanHoods(profile)) hoodAssess(p)?.let { return it }
            val stored = store.get(key(profile, c))?.takeIf { (at, _) -> clock() - at in 0 until ttlFor(profile.sourceId) }
            if (stored == null) { hoodAssess(p)?.let { return it }; continue }
            return SafetyCodec.decode(stored.second)
        }
        return worldCached(c, p, placeIso)
    }

    /**
     * Every answer carries one label from the finest bundled tier that holds the place (neighborhood, then city, then
     * country), whichever tier supplied the figures, so a place never changes label because a different source answered.
     */
    private fun classified(p: LatLng, a: SafetyAssessment?, placeIso: String? = null): SafetyAssessment? {
        if (a == null || a.classification != null) return a
        a.areaSource?.let { d -> SafetyScorer.areaClassification(d, a.center, a.attribution)?.let { return a.withClassification(it) } }
        val c = try { SafetyClassifier.at(p, placeIso) } catch (e: Exception) { null }
        return a.withClassification(c)
    }

    /** A municipality-wide source answers one figure for a whole city: a bundled neighborhood table is finer and wins. */
    private fun coarserThanHoods(profile: SafetyProfile): Boolean = profile.sourceId.startsWith("fbi-")

    /**
     * Canada's bundled levels (the census metropolitan area, the municipal police service, the province: the chain behind the `ca-cma`
     * source) answer a Canadian place that no finer source answered, ahead of the country row. The tables are bundled, so this is
     * a lookup, and a miss is never counted against the source.
     */
    private fun canadaProfile(p: LatLng, placeIso: String?): Pair<SafetyProfile, SafetySource>? {
        val source = sources["ca-cma"] ?: return null
        val profile = SafetyProfiles.byId("ca-cma") ?: return null
        return if (SafetyWorld.countryIsoAt(p, placeIso) == "CA") profile to source else null
    }

    private fun canadaCached(c: LatLng, p: LatLng, placeIso: String?): SafetyAssessment? {
        val (profile, _) = canadaProfile(p, placeIso) ?: return null
        return pointCached(key(profile, c), profile.sourceId)?.first
    }

    private suspend fun canadaAssess(c: LatLng, p: LatLng, placeIso: String?): SafetyAssessment? {
        val (profile, source) = canadaProfile(p, placeIso) ?: return null
        val k = key(profile, c)
        pointCached(k, profile.sourceId)?.let { return it.first }
        return lockFor(k).withLock {
            val r = try { compute(profile, source, c, k) } catch (e: CancellationException) { throw e } catch (e: Exception) { Pair(null, "error") }
            if (r.first == null) runCatching { android.util.Log.i("VelaSafety", "fall-through to country reason=${r.second ?: "no-area"}") }
            r.first
        }
    }

    private fun worldCached(c: LatLng, p: LatLng = c, placeIso: String? = null): SafetyAssessment? {
        hoodAssess(p)?.let { return it }
        if (world != null) canadaCached(c, p, placeIso)?.let { return it }
        val k = worldKey(c, placeIso) ?: return null
        val (at, json) = store.get(k) ?: return null
        if (clock() - at !in 0 until ttlMs) return null
        return SafetyCodec.decode(json)
    }

    suspend fun assess(p: LatLng, placeIso: String? = null, preferHood: Boolean = false): SafetyAssessment? {
        val a = classified(p, assessRaw(p, placeIso, preferHood), placeIso)
        if (a != null) ready[readyKey(p, preferHood)] = a
        runCatching { android.util.Log.i("VelaSafety", "assess hood=$preferHood -> ${a?.tier?.name?.lowercase() ?: "none"}") }
        return a
    }

    /**
     * The NEIGHBORHOOD tier: a bundled city table's unit (synchronous, no request); null outside every table. Like the
     * city and country tiers it is part of the bundled fallback, so it answers only when [world] is wired.
     */
    private fun hoodAssess(p: LatLng): SafetyAssessment? =
        if (world == null) null else try { SafetyHoods.assess(p, clock()) } catch (e: Exception) { null }

    private suspend fun assessRaw(p: LatLng, placeIso: String? = null, preferHood: Boolean = false): SafetyAssessment? {
        // A park, a neighborhood or another named area asks for the city's neighborhood table first: its figures cover the area and carry per-category levels.
        if (preferHood) hoodAssess(p)?.let { return it }
        val c = snap(p)
        return assessThrough(SafetyProfiles.matching(c, placeIso), c, p, placeIso)
    }

    /**
     * The first profile of [profiles] answers when it can; a profile with no source, a source that is waiting or failed, or one with no
     * data for the cell hands over to the next matching profile (a later box, then the bundled region tables), and only after the last
     * one do the neighborhood, city and country tiers of [worldAssess] answer.
     */
    private suspend fun assessThrough(profiles: List<SafetyProfile>, c: LatLng, p: LatLng, placeIso: String?): SafetyAssessment? {
        val profile = profiles.firstOrNull() ?: return worldAssess(c, p, placeIso)
        val rest = profiles.drop(1)
        // The bundled neighborhood table is finer than any profile after this one, so it answers before the hand-over goes on.
        suspend fun handOver(why: String): SafetyAssessment? {
            runCatching { android.util.Log.i("VelaSafety", "hand-over reason=$why left=${rest.size}") }
            return hoodAssess(p) ?: assessThrough(rest, c, p, placeIso)
        }
        if (coarserThanHoods(profile)) hoodAssess(p)?.let { return it }
        // Finest level first: a bundled city row is finer than a NUTS region, so it answers before the region profiles (Spain's municipal table is a city level of its own and keeps its place).
        if (profile.sourceId == "eurostat-region" && profile.id != "eu-es" && world != null && cityRowHolds(p, placeIso)) return worldAssess(c, p, placeIso)
        val source = sources[profile.sourceId] ?: return handOver("no-source")
        if (sourceWaiting(profile) && pointCachedQuiet(profile, c) == null) return handOver("source-waiting")
        val k = key(profile, c)
        val isUk = profile.sourceId == "uk-police"
        // A stored point answer shows at once; when older than 7 days it is refreshed in the background.
        pointCached(k, profile.sourceId)?.let { (a, ageMs, json) ->
            if (isUk) logUkStore(a, json)
            if (ageMs > UK_STALE_MS && !recentFailure(k) && !held(k)) refreshScope.launch { refreshInBackground(profile, source, c, k) }
            return a
        }
        if (recentFailure(k)) {
            val w = handOver("recent-failure")
            if (isUk) logUkFallback("recent-failure", w)
            return w
        }
        val result: Pair<SafetyAssessment?, String?> = lockFor(k).withLock {
            pointCached(k, profile.sourceId)?.let { (a, ageMs, json) ->
                if (isUk) logUkStore(a, json)
                if (ageMs > UK_STALE_MS && !recentFailure(k) && !held(k)) refreshScope.launch { refreshInBackground(profile, source, c, k) }
                return@withLock Pair<SafetyAssessment?, String?>(a, null)
            }
            if (recentFailure(k)) return@withLock Pair<SafetyAssessment?, String?>(null, "recent-failure")
            val out = try {
                compute(profile, source, c, k)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Pair<SafetyAssessment?, String?>(null, "error")
            }
            if (out.first == null) synchronized(this) { failures[k] = clock() }
            // A source that could not load or total at all is held back for every cell; an empty circle is a cell matter.
            // A bundled table never goes down: its miss (a point in none of its units) is a cell matter too, and holding the profile back would blank every
            // other cell of the country for 30 minutes (a cell answered by the finer table would read the coarser region or country row instead).
            if (out.first == null && out.second != "no-local-data" && !(source is AreaTableSource && out.second == "no-data")) markSourceFailed(profile)
            out
        }
        val (local, reason) = result
        if (local != null) return local
        val w = handOver(reason ?: "unknown")
        if (isUk) logUkFallback(reason ?: "unknown", w)
        return w
    }

    /** True when a bundled city row holds [p] inside the place's own country (the row [SafetyWorldSource.assess] would answer with). */
    private fun cityRowHolds(p: LatLng, placeIso: String?): Boolean =
        SafetyWorld.cityHitAt(p)?.row?.iso2.let { it != null && SafetyWorld.countryIsoAt(p, placeIso).let { c -> c == null || c == it } }

    /** The stored answer for the cell, if any, so a waiting source still shows what it answered before. */
    private fun pointCachedQuiet(profile: SafetyProfile, c: LatLng): SafetyAssessment? = pointCached(key(profile, c), profile.sourceId)?.first

    /** The stored point/neighborhood answer with its age and raw JSON; null when absent, expired or undecodable. */
    private fun pointCached(k: String, sourceId: String): Triple<SafetyAssessment, Long, String>? {
        val (at, json) = store.get(k) ?: return null
        val ageMs = clock() - at
        if (ageMs !in 0 until ttlFor(sourceId)) return null
        val a = SafetyCodec.decode(json) ?: return null
        if (a.tier != SafetyTier.POINT && a.tier != SafetyTier.NEIGHBOURHOOD) return null
        return Triple(a, ageMs, json)
    }

    /** Recomputes a stale answer off the caller's thread; a failure keeps the stale answer (remembered briefly so retries are throttled, never a stored failure). */
    private suspend fun refreshInBackground(profile: SafetyProfile, source: SafetySource, c: LatLng, k: String) {
        lockFor(k).withLock {
            val (at, _) = store.get(k) ?: return@withLock
            if (clock() - at <= UK_STALE_MS) return@withLock
            if (recentFailure(k) || held(k)) return@withLock
            val ok = try {
                compute(profile, source, c, k).first != null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            if (!ok) synchronized(this) { failures[k] = clock() }
        }
    }

    private fun logUkStore(a: SafetyAssessment, json: String) {
        val mc = SafetyCodec.monthsOf(json) ?: 12
        runCatching { android.util.Log.i("VelaSafety", "uk months=$mc/12 ms=0 retries=0 source=store tier=${a.tier.name.lowercase()}") }
    }

    private fun logUkFallback(reason: String, world: SafetyAssessment?) {
        val to = world?.tier?.name?.lowercase() ?: "none"
        runCatching { android.util.Log.i("VelaSafety", "uk fallback from=point to=$to reason=$reason") }
    }

    /** Neighborhood tier, then city tier, then country tier; fills only when no finer tier answered. */
    private suspend fun worldAssess(c: LatLng, p: LatLng = c, placeIso: String? = null): SafetyAssessment? {
        hoodAssess(p)?.let { return it }
        val w = world ?: return null
        canadaAssess(c, p, placeIso)?.let { return it }
        worldCached(c, p, placeIso)?.let { return it }
        val k = worldKey(c, placeIso) ?: return null
        return lockFor(k).withLock {
            worldCached(c, p, placeIso)?.let { return@withLock it }
            try { w.refreshIfStale() } catch (e: CancellationException) { throw e } catch (e: Exception) { }
            val base = try { w.assess(c, clock(), placeIso) } catch (e: CancellationException) { throw e } catch (e: Exception) { null } ?: return@withLock null
            store.put(k, clock(), SafetyCodec.encode(base))
            base
        }
    }

    private suspend fun compute(profile: SafetyProfile, source: SafetySource, c: LatLng, k: String): Pair<SafetyAssessment?, String?> {
        val window = SafetyWindow(today())
        val baseline = (if (profile.placeBaseline) placeBaseline(source, c, window) else baselineFor(profile, source, window))
            ?: return Pair(olderAnswer(profile, k, 0), "no-baseline")
        val req = SafetyRequest(c, window)
        val data = try {
            source.load(req)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return Pair(olderAnswer(profile, k, 0), "no-data")
        val now = clock()
        var keptAt: () -> Long = { now }
        val a = when (data) {
            is PointData -> {
                if (!SafetyScorer.hasLocalData(data, req)) return Pair(olderAnswer(profile, k, 0), "no-local-data")
                val deferred = exposure?.let { ex ->
                    refreshScope.async {
                        try {
                            ex.at(c.lat, c.lng, req.radiusM)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                    }
                }
                val e = deferred?.let { d ->
                    try {
                        withTimeoutOrNull(EXPOSURE_TIMEOUT_MS) { d.await() }
                    } catch (e: CancellationException) {
                        d.cancel()
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
                val scored = SafetyScorer.scorePoints(data, req, baseline, e, source.attribution, now)
                olderAnswer(profile, k, scored.counts.values.sum())?.let { deferred?.cancel(); return Pair(it, null) }
                keptAt = checkedAgainstCity(profile, source, window, k, now)
                if (e == null && deferred != null) launchExposureRefine(deferred, data, req, baseline, source, k, keptAt)
                scored
            }
            is AreaData -> {
                val e = try {
                    exposure?.let { ex -> withTimeoutOrNull(EXPOSURE_TIMEOUT_MS) { ex.at(c.lat, c.lng, SafetyModel.AREA_RADIUS_M) } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                SafetyScorer.scoreArea(data, c, source.attribution, now, e)
            }
        }
        store.put(k, keptAt(), SafetyCodec.encode(a, (data as? PointData)?.monthsCovered))
        return Pair(a, null)
    }

    /** The answers kept for an hour only, with its end: their stored time is old, and that alone must not ask for them again at once. */
    private val heldTo = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private fun held(k: String): Boolean = (heldTo[k] ?: 0L) > clock()

    /** The time to store the answer of [k] under so that it runs out in an hour. */
    private fun hourOnly(k: String, sourceId: String): Long {
        if (heldTo.size > MAX_BOOKKEEPING) heldTo.clear()
        heldTo[k] = clock() + HOUR_MS
        return clock() - ttlFor(sourceId) + HOUR_MS
    }

    /**
     * Some feeds empty and refill their table every day (Edmonton: 56 of a place's 560 crimes for some ten minutes, none at the start). An answer of [rows] crimes counts as such a part when it is under [THIN_SHARE]
     * of the last answer kept for the same place: that one is shown on and the feed asked again after an hour, for at most [THIN_GRACE_MS] beyond its time, after which the new count is believed.
     * The UK source has its own refresh.
     */
    private fun olderAnswer(profile: SafetyProfile, k: String, rows: Int): SafetyAssessment? {
        val json = store.get(k)?.second ?: return null
        val old = SafetyCodec.decode(json)?.takeIf { it.tier == SafetyTier.POINT && profile.sourceId != "uk-police" } ?: return null
        val was = old.counts.values.sum()
        if (was < THIN_FROM || rows >= was * THIN_SHARE || clock() - old.computedAtMs > ttlFor(profile.sourceId) + THIN_GRACE_MS) return null
        store.put(k, hourOnly(k, profile.sourceId), json)
        return old
    }

    private val cityRows = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Int>>()

    /**
     * For a place without an older answer the city decides: the crimes counted with its rates (kept as `t:`) against the count of this hour. The answer is shown at once and kept for an hour; when
     * the city's count, asked in the background, is whole, it is kept for its full time. Gives the time to store under, read at each store.
     */
    private fun checkedAgainstCity(profile: SafetyProfile, source: SafetySource, window: SafetyWindow, k: String, now: Long): () -> Long {
        val was = store.get("t:${profile.id}")?.second?.toIntOrNull()?.takeIf { it >= THIN_FROM } ?: return { now }
        val known = cityRows[profile.id]?.takeIf { clock() - it.first in 0 until HOUR_MS }?.second
        if (known != null && known >= was * THIN_SHARE) return { now }
        val hour = hourOnly(k, profile.sourceId)
        if (known != null) return { hour }
        val at = java.util.concurrent.atomic.AtomicLong(hour)
        refreshScope.launch {
            if (cityIsRefilling(profile, source, window, was)) return@launch
            lockFor(k).withLock {
                at.set(now)
                store.get(k)?.takeIf { it.first == hour }?.let { store.put(k, now, it.second) }
            }
        }
        return at::get
    }

    /** True when the city's count is under [THIN_SHARE] of [was]. The other way round its rates came from a part themselves: they are taken anew, and the answer scored with them counts as a part too. */
    private suspend fun cityIsRefilling(profile: SafetyProfile, source: SafetySource, window: SafetyWindow, was: Int): Boolean {
        val at = clock()
        val totals = try { source.cityTotals(window) } catch (e: CancellationException) { throw e } catch (e: Exception) { null } ?: return false
        val n = totals.values.sum()
        if (was < n * THIN_SHARE) { keepCity(profile, totals); return true }
        cityRows[profile.id] = at to n
        return n < was * THIN_SHARE
    }

    /** Stores a city's rates and the count they came from; null when the totals give no rate. */
    private fun keepCity(profile: SafetyProfile, totals: Map<SafetyCategory, Int>): CityBaseline? {
        val b = CityBaseline.fromTotals(profile.cityName, totals, profile.residents)
        // No usable total: a baseline of "1.0 everywhere" would silently mean London's rates, so it is no baseline.
        if (b.scale.isEmpty()) return null
        store.put("b:${profile.id}", clock(), SafetyCodec.encodeBaseline(b))
        store.put("t:${profile.id}", clock(), "${totals.values.sum()}")
        cityRows[profile.id] = clock() to totals.values.sum()
        return b
    }

    /** Rescores with the exposure reading when it arrives (bounded wait); the crime answer is already published. */
    private fun launchExposureRefine(
        deferred: Deferred<Exposure?>,
        data: PointData,
        req: SafetyRequest,
        baseline: CityBaseline,
        source: SafetySource,
        k: String,
        keptAt: () -> Long,
    ) {
        refreshScope.launch {
            val e = try {
                withTimeoutOrNull(EXPOSURE_TIMEOUT_MS) { deferred.await() }
            } catch (e: CancellationException) {
                return@launch
            } catch (e: Exception) {
                null
            }
            if (e == null) { deferred.cancel(); return@launch }
            lockFor(k).withLock {
                try {
                    val refined = SafetyScorer.scorePoints(data, req, baseline, e, source.attribution, clock())
                    store.put(k, keptAt(), SafetyCodec.encode(refined, data.monthsCovered))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The published crime answer stands.
                }
            }
        }
    }

    /** The city's rates relative to London's: computed once per city (one aggregate request per table), kept 30 days. */
    private suspend fun baselineFor(profile: SafetyProfile, source: SafetySource, window: SafetyWindow): CityBaseline? {
        if (profile.fixedBaseline) return CityBaseline(profile.cityName, emptyMap())
        val k = "b:${profile.id}"
        fun stored(): CityBaseline? = store.get(k)?.let { (at, json) ->
            if (clock() - at in 0 until ttlMs) SafetyCodec.decodeBaseline(profile.cityName, json) else null
        }
        stored()?.let { return it }
        // One lock per city (not per cell): cells of one city opened together share one set of aggregate requests.
        return lockFor(k).withLock {
            stored()?.let { return@withLock it }
            val totals = source.cityTotals(window)
            // Rates of a table that is being refilled do not replace the ones before it either ([olderAnswer]).
            val (at, was) = store.get("t:${profile.id}")?.let { it.first to (it.second.toIntOrNull() ?: 0) } ?: (0L to 0)
            val old = store.get(k)?.second
            totals?.let { cityRows[profile.id] = clock() to it.values.sum() }
            if (old != null && was >= THIN_FROM && (totals?.values?.sum() ?: 0) < was * THIN_SHARE && clock() - at <= ttlMs + THIN_GRACE_MS) {
                store.put(k, clock() - ttlMs + HOUR_MS, old)
                return@withLock SafetyCodec.decodeBaseline(profile.cityName, old)
            }
            keepCity(profile, totals ?: return@withLock null)
        }
    }

    /** A baseline the source works out per place (a force, the wide area): shared by every cell with the same key, kept 30 days. */
    private suspend fun placeBaseline(source: SafetySource, c: LatLng, window: SafetyWindow): CityBaseline? {
        val key = source.baselineKey(c)?.let { "b:${source.id}:$it" } ?: return source.localBaseline(c, window, exposure)
        fun stored(): CityBaseline? = store.get(key)?.let { (at, json) -> if (clock() - at in 0 until ttlMs) SafetyCodec.decodeBaseline(source.id, json) else null }
        stored()?.let { return it }
        return lockFor(key).withLock {
            stored()?.let { return@withLock it }
            val b = source.localBaseline(c, window, exposure) ?: return@withLock null
            store.put(key, clock(), SafetyCodec.encodeBaseline(b))
            b
        }
    }

    /** The map layer's raw data for one view box: the point records inside it, or the area answer for its center. Null = no data here. */
    sealed interface LayerData {
        class Points(val records: List<CrimeRecord>, val periodLabel: String, val windowEndDay: Long) : LayerData
        class Area(val data: AreaData) : LayerData
    }

    /** One load at the box center with the box's half-diagonal as radius (capped); point records are cut to the box and the current period. */
    suspend fun layerData(south: Double, west: Double, north: Double, east: Double): LayerData? {
        val eastU = if (west > east) east + 360.0 else east
        val center = LatLng((south + north) / 2, centerLng(west, east))
        val profile = SafetyProfiles.matching(snap(center)).firstOrNull { it.sourceId in sources } ?: return null
        val source = sources[profile.sourceId] ?: return null
        if (sourceWaiting(profile)) return null
        val halfDiagM = SafetyScorer.distanceM(center.lat, (west + eastU) / 2, north, eastU).toInt().coerceIn(SAFETY_RADIUS_M, 12_000)
        val window = SafetyWindow(today())
        val data = try {
            source.load(SafetyRequest(center, window, halfDiagM))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (data == null) {
            if (source !is AreaTableSource) markSourceFailed(profile)
            return null
        }
        return when (data) {
            is PointData -> {
                val from = data.currentFromDay ?: window.currentStart.toEpochDay()
                val to = window.end.toEpochDay()
                LayerData.Points(
                    data.records.filter { it.lat in south..north && lngInBox(it.lng, west, east) && it.epochDay in from..to },
                    data.periodLabel, to,
                )
            }
            is AreaData -> LayerData.Area(data)
        }
    }

    /** Last 7 days of exact-point police incidents near the place (CityAlert), kept 15 minutes; empty when none or on failure. */
    suspend fun recentIncidents(p: LatLng, radiusM: Int = 1000): List<RecentIncident> {
        val src = cityAlert ?: return emptyList()
        // Keyed by the exact point (about 11 m): distances in the cached list are measured from it, so a neighbor must not reuse them.
        val k = "r:${"%.4f".format(java.util.Locale.ROOT, p.lat)}:${"%.4f".format(java.util.Locale.ROOT, p.lng)}:$radiusM"
        fun fresh(): List<RecentIncident>? = synchronized(this) {
            if (recent.size > MAX_BOOKKEEPING) recent.entries.removeAll { clock() - it.value.first !in 0 until recentTtlMs }
            recent[k]?.takeIf { clock() - it.first in 0 until recentTtlMs }?.second
        }
        fresh()?.let { return it }
        return lockFor(k).withLock {
            fresh()?.let { return@withLock it }
            val list = try {
                src.near(p.lat, p.lng, radiusM)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: return@withLock emptyList()
            synchronized(this) { recent[k] = clock() to list }
            list
        }
    }

    companion object {
        /** About 275 m of latitude: finer than the 300 m radius so a cell's answer is a fair answer for any place in it. */
        const val CELL_DEG = 0.0025

        /** How long a source whose load or city totals failed is skipped by every cell and map-layer box. */
        const val SOURCE_WAIT_MS = 30L * 60_000

        /** An answer under this share of what the place or the city had before is a table being refilled ([olderAnswer]); fewer than [THIN_FROM] crimes prove nothing. */
        const val THIN_SHARE = 0.6
        const val THIN_FROM = 30
        const val THIN_GRACE_MS = 3L * 24 * 3_600_000
        private const val HOUR_MS = 3_600_000L

        /** How long a failed street-level UK lookup is remembered (the other sources keep [failTtlMs]). */
        const val UK_FAIL_TTL_MS = 60_000L

        /** Size at which expired lock, failure and recent-incident entries are swept out. */
        private const val MAX_BOOKKEEPING = 256

        /** UK point answers: stored 14 days, refreshed in the background after 7. */
        const val UK_TTL_MS = 14L * 24 * 3_600_000
        const val UK_STALE_MS = 7L * 24 * 3_600_000

        /** Exposure never blocks a fresh answer longer than this; a late reading refines the stored answer. */
        const val EXPOSURE_TIMEOUT_MS = 8_000L

        /** Longitude helpers for boxes that may cross the antimeridian (west > east). */
        fun normLng(lng: Double): Double {
            var x = lng
            while (x > 180.0) x -= 360.0
            while (x < -180.0) x += 360.0
            return x
        }

        /** The wrapped distance between two longitudes, in degrees (0..180). */
        fun lngDelta(a: Double, b: Double): Double {
            var d = a - b
            while (d > 180.0) d -= 360.0
            while (d < -180.0) d += 360.0
            return kotlin.math.abs(d)
        }

        /** Center longitude of a box, unwrapping a box that crosses the antimeridian. */
        fun centerLng(west: Double, east: Double): Double {
            val e = if (west > east) east + 360.0 else east
            return normLng((west + e) / 2)
        }

        /** True when [lng] lies in a box that may cross the antimeridian. */
        fun lngInBox(lng: Double, west: Double, east: Double): Boolean =
            if (west <= east) lng in west..east else lng >= west || lng <= east

        /** Width of a box in degrees, unwrapping a box that crosses the antimeridian. */
        fun boxWidthDeg(west: Double, east: Double): Double =
            if (west <= east) east - west else east + 360.0 - west
    }
}

/** JSON for the stored assessment and baseline. */
internal object SafetyCodec {
    fun encode(a: SafetyAssessment, monthsCovered: Int? = null): String = buildJsonObject {
        put("lat", a.center.lat); put("lng", a.center.lng); put("src", a.sourceId); put("attr", a.attribution)
        put("period", a.periodLabel); put("unit", a.unitPhrase); put("city", a.cityName)
        put("exp", a.exposureAdjusted); put("trunc", a.truncated); put("at", a.computedAtMs)
        if (a.generalTheft) put("gt", true)
        a.areaSource?.let { d ->
            put("ad", buildJsonObject {
                put("n", d.areaName); put("u", d.unit.name); put("res", d.residents ?: 0); put("ref", d.referenceName); put("per", d.period); put("gt", d.generalTheft)
                put("c", buildJsonObject { d.counts.forEach { (c, n) -> put(c.key, n) } })
                put("r", buildJsonObject { d.referencePer1000.forEach { (c, v) -> put(c.key, v) } })
            })
        }
        put("tier", a.tier.name); put("tierLabel", a.tierLabel); put("area", a.areaName); a.dataYear?.let { put("year", it) }
        if (monthsCovered != null) put("mc", monthsCovered)
        put("rates", buildJsonObject { a.ratesPer100k.forEach { (c, v) -> put(c.key, v) } })
        a.busiest?.let { put("busyStart", it.startHour); put("busyShare", it.share) }
        put("counts", buildJsonObject { a.counts.forEach { (c, n) -> put(c.key, n) } })
        put(
            "notices",
            buildJsonArray {
                a.notices.forEach { n ->
                    add(
                        buildJsonObject {
                            put("cat", n.category.key); put("lvl", n.level.name); put("n", n.count); put("exp", n.expected)
                            put("ratio", n.ratio); put("w", n.weaponCount); n.trendPct?.let { put("trend", it) }
                            put("unit", n.unitPhrase); put("head", n.headline); put("text", n.text)
                        },
                    )
                }
            },
        )
    }.toString()

    fun decode(json: String): SafetyAssessment? = try {
        val o = parseObject(json)!!
        val notices = (o["notices"] as JsonArray).map { e ->
            val n = e as JsonObject
            SafetyNotice(
                category = cat(n.s("cat")!!), level = SafetyLevel.valueOf(n.s("lvl")!!), count = n["n"].dbl()!!.toInt(),
                expected = n["exp"].dbl()!!, ratio = n["ratio"].dbl()!!, weaponCount = n["w"].dbl()!!.toInt(),
                trendPct = n["trend"].dbl()?.toInt(), unitPhrase = n.s("unit")!!, headline = n.s("head")!!, text = n.s("text")!!,
            )
        }
        val counts = o["counts"] as JsonObject
        SafetyAssessment(
            center = LatLng(o["lat"].dbl()!!, o["lng"].dbl()!!), sourceId = o.s("src")!!, attribution = o.s("attr")!!,
            periodLabel = o.s("period")!!, unitPhrase = o.s("unit")!!, cityName = o.s("city")!!, notices = notices,
            counts = SafetyCategory.entries.mapNotNull { c -> counts[c.key].dbl()?.toInt()?.let { c to it } }.toMap(),
            busiest = o["busyStart"].dbl()?.let { BusiestHours(it.toInt(), o["busyShare"].dbl() ?: 0.0) },
            exposureAdjusted = (o["exp"] as JsonPrimitive).content == "true", truncated = (o["trunc"] as JsonPrimitive).content == "true",
            computedAtMs = o["at"].dbl()!!.toLong(),
            tier = o.s("tier")?.let { SafetyTier.valueOf(it) } ?: SafetyTier.POINT,
            tierLabel = o.s("tierLabel") ?: (o.s("tier")?.let { SafetyTier.valueOf(it) } ?: SafetyTier.POINT).label,
            areaName = o.s("area") ?: o.s("city")!!, dataYear = o["year"].dbl()?.toInt(),
            ratesPer100k = (o["rates"] as? JsonObject)?.let { r -> SafetyCategory.entries.mapNotNull { c -> r[c.key].dbl()?.let { c to it } }.toMap() } ?: emptyMap(),
            generalTheft = (o["gt"] as? JsonPrimitive)?.content == "true",
            areaSource = (o["ad"] as? JsonObject)?.let { ad ->
                val cs = ad["c"] as JsonObject; val rs = ad["r"] as JsonObject
                val counts = SafetyCategory.entries.mapNotNull { c -> cs[c.key].dbl()?.toInt()?.let { c to it } }.toMap()
                AreaData(
                    o.s("src")!!, ad.s("n")!!, AreaUnit.valueOf(ad.s("u")!!), counts, ad["res"].dbl()?.toInt(),
                    SafetyCategory.entries.mapNotNull { c -> rs[c.key].dbl()?.let { c to it } }.toMap(), ad.s("ref")!!, ad.s("per")!!,
                    counts.keys, (ad["gt"] as? JsonPrimitive)?.content == "true", compare = true,
                )
            },
        )
    } catch (e: Exception) {
        null
    }

    private fun cat(key: String): SafetyCategory = SafetyCategory.entries.first { it.key == key }

    /** The stored month count for the store-hit log (null when an older entry has none). */
    fun monthsOf(json: String): Int? = try {
        parseObject(json)?.get("mc").dbl()?.toInt()
    } catch (e: Exception) {
        null
    }

    fun encodeBaseline(b: CityBaseline): String = buildJsonObject { put("_name", b.cityName); b.scale.forEach { (c, v) -> put(c.key, v) } }.toString()

    fun decodeBaseline(cityName: String, json: String): CityBaseline? = try {
        val o = parseObject(json)!!
        CityBaseline(o.s("_name") ?: cityName, SafetyCategory.entries.mapNotNull { c -> o[c.key].dbl()?.let { c to it } }.toMap())
    } catch (e: Exception) {
        null
    }
}
