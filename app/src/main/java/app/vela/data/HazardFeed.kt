package app.vela.data

import android.content.Context
import android.util.Log
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import app.vela.core.data.HazardClient
import app.vela.core.hazard.Hazard
import app.vela.core.hazard.HazardCacheCodec
import app.vela.core.hazard.HazardPolicy
import app.vela.core.hazard.HazardSnapshot
import app.vela.core.hazard.HazardSource
import app.vela.core.hazard.HazardSurfaces
import app.vela.core.hazard.WorldAlertFeeds
import app.vela.core.hazard.isExpired
import app.vela.core.model.LatLng
import app.vela.ui.AppLocale
import app.vela.ui.WeatherHazards
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Process-wide severe weather and disaster feed . Polls NWS, Environment Canada, GDACS,
 * and NASA EONET
 * only while [WeatherHazards.on] is true, caches the last snapshot and resolved NWS zones in
 * `filesDir`, and wipes both files immediately when toggled off.
 */
object HazardFeed {

    private const val TAG = "VelaHazards"
    private const val CACHE_FILE = "hazard_cache.json"
    private const val ZONES_FILE = "nws_zones.json"
    /** More than all zones in force on one day (about 1,500 on a winter day). At 600 the outlines in use pushed each other out, so
     *  every pass found some missing, fetched them and lost others. */
    internal const val MAX_CACHED_ZONES = 2500
    private const val ROUTE_ZONE_PASSES = 8
    private const val ZONES_PER_PASS = 160
    private const val SINGLE_ZONES_PER_PASS = 10
    private const val VIEWPORT_THROTTLE_MS = 20_000L
    private const val HERE_FIX_REUSE_MS = 15_000L

    data class Selection(
        val items: List<Hazard>,
        val index: Int = 0,
        val tapped: LatLng? = null,
        /** Opened from the route preview's card: the sheet stands over the planner and Back returns to it. */
        val fromRoute: Boolean = false,
    ) {
        val current: Hazard get() = items[index.coerceIn(0, items.lastIndex)]
    }

    /** True while a route is planned on screen: the map then shows the route's warnings. */
    val planning = mutableStateOf(false)

    val snapshot = mutableStateOf(HazardSnapshot.EMPTY)
    val selected = mutableStateOf<Selection?>(null)

    /** Counts every new list and every new zone outline: a route check runs again on it although the view's [snapshot] is unchanged. */
    val listsRev = mutableIntStateOf(0)

    /** The far route's marker (empty for a near one); set by the route check. */
    val routeMark = mutableStateOf(HazardSnapshot.EMPTY)

    /** What the browse map draws: the [snapshot], and the opened alert when its kind has no marker of its own. */
    val homeMap by derivedStateOf {
        val s = snapshot.value
        val open = selected.value?.current
        if (open == null || s.hazards.any { it.id == open.id }) s else s.copy(hazards = listOf(open) + s.hazards)
    }

    /** What a planned route's map draws: the alert opened from it, else the far route's marker and the kinds that get a marker
     *  but no route card. */
    val routeMap by derivedStateOf {
        selected.value?.takeIf { it.fromRoute }?.let { HazardSnapshot(listOf(it.current)) }
            ?: HazardSnapshot(routeMark.value.hazards + snapshot.value.hazards.filterNot(HazardSurfaces::onRoute))
    }

    /**
     * The alerts that cover the location the map shows as "you" (the simulated point, else the last fix), worst
     * first: the ONLY ones that may pop up (the peek card). An alert elsewhere is a shape on the layer and a tap
     * away, never a popup. Taken from the full fetched list,
     * not from the view-capped [snapshot], so panning or the view caps never hide the alert over you.
     */
    val here = mutableStateOf<List<Hazard>>(emptyList())

    /**
     * The alerts the peek card may show, worst first: alerts of a kind the map shows that cover "you" and meet the map view the last
     * camera idle reported; empty on a continent-wide view.
     */
    val peek = mutableStateOf<List<Hazard>>(emptyList())

    @Volatile private var peekView: HazardPolicy.Box? = null
    private var peekJob: Job? = null

    private val _lastZoom = mutableStateOf<Double?>(null)

    /** The last viewport zoom the map reported: the peek card reads it to follow the marker gate. */
    val lastZoom: androidx.compose.runtime.State<Double?> get() = _lastZoom

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
    }

    private data class ViewBox(
        val south: Double,
        val west: Double,
        val north: Double,
        val east: Double,
        val zoom: Double,
        val offline: Boolean,
    )

    private val stateLock = Any()
    private var appFilesDir: File? = null
    private var lastView: ViewBox? = null
    private var settledView: ViewBox? = null
    private var lastPassAtMs = 0L
    private var appContext: Context? = null
    @Volatile private var hereFix: LatLng? = null
    @Volatile private var hereFixAtMs = 0L
    /** True while [hereFix] was taken from the simulated point, so unpinning it drops that point. */
    @Volatile private var hereFromSim = false

    private val bySource = EnumMapHolder()
    private val fetchedAtMs = HashMap<HazardSource, Long>()
    private val failures = HashMap<HazardSource, Int>()
    private val notBeforeMs = HashMap<HazardSource, Long>()
    private val sourceMutex = mapOf(
        HazardSource.NWS to Mutex(),
        HazardSource.ECCC to Mutex(),
        HazardSource.GDACS to Mutex(),
        HazardSource.EONET to Mutex(),
        HazardSource.CAP to Mutex(),
    )

    // The national feeds outside the US: each one has its own list, clock and back-off.
    private val worldLists = HashMap<String, List<Hazard>>()
    private val worldFetchedAt = HashMap<String, Long>()
    private val worldFails = HashMap<String, Int>()
    private val worldNotBefore = HashMap<String, Long>()

    private val zoneLru = object : LinkedHashMap<String, HazardCacheCodec.DecodedZone>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, HazardCacheCodec.DecodedZone>?): Boolean =
            size > MAX_CACHED_ZONES
    }
    private val gdacsGeomCache = HashMap<String, List<List<List<LatLng>>>>()

    private var activeJob: Job? = null
    private var pollJob: Job? = null
    private var persistJob: Job? = null
    private var selectJob: Job? = null
    private var trailingJob: Job? = null
    private var observerStarted = false

    private class EnumMapHolder {
        val map = HashMap<HazardSource, List<Hazard>>()
    }

    fun init(context: Context) {
        synchronized(stateLock) {
            appFilesDir = context.applicationContext.filesDir
            appContext = context.applicationContext
            if (observerStarted) return
            observerStarted = true
        }
        scope.launch {
            // The first emission is the persisted value, so the cache loads exactly once at start.
            snapshotFlow { WeatherHazards.on.value }.collectLatest { enabled ->
                if (enabled) {
                    loadDiskCache()
                    val v = synchronized(stateLock) { lastView }
                    if (v != null) triggerRefresh(v, force = true)
                } else {
                    clearAllAndDeleteCache()
                }
            }
        }
    }

    fun onViewport(south: Double, west: Double, north: Double, east: Double, zoom: Double, offline: Boolean) {
        val v = ViewBox(south, west, north, east, zoom, offline)
        _lastZoom.value = zoom
        peekView = HazardPolicy.Box(south, west, north, east)
        // Camera idle, plus a 300 ms settle, so a card never flickers between two quick gestures.
        peekJob?.cancel()
        peekJob = scope.launch { delay(300); refreshHere() }
        val shouldRun: Boolean
        val movedFifth: Boolean
        synchronized(stateLock) {
            lastView = v
            if (!WeatherHazards.on.value) return
            val now = System.currentTimeMillis()
            val prev = settledView
            movedFifth = prev == null ||
                abs((south + north) * 0.5 - (prev.south + prev.north) * 0.5) >= (north - south) * 0.20 ||
                abs((west + east) * 0.5 - (prev.west + prev.east) * 0.5) >= (east - west) * 0.20
            val due = anySourceDueLocked(v, now)
            shouldRun = (now - lastPassAtMs >= VIEWPORT_THROTTLE_MS && (movedFifth || due)) || lastPassAtMs == 0L
        }
        if (shouldRun) {
            triggerRefresh(v, force = false)
        } else if (offline || isLowDataMode()) {
            // refreshHere reads the LocationManager: keep that binder call off the camera-idle (main) path.
            scope.launch { publishCurrent(v, forceStale = true) }
        } else if (movedFifth) {
            // Throttled: the cached alerts are re-capped for the new view at once, and one trailing
            // pass runs when the throttle opens, so a pan that stops inside the 20 s window still
            // gets its own region's sources and NWS zones instead of waiting for a TTL.
            scope.launch { publishCurrent(v, forceStale = false) }
            scheduleTrailingPass()
        }
    }

    private fun scheduleTrailingPass() = synchronized(stateLock) {
        trailingJob?.cancel()
        val wait = (lastPassAtMs + VIEWPORT_THROTTLE_MS - System.currentTimeMillis()).coerceAtLeast(0L)
        trailingJob = scope.launch {
            delay(wait)
            if (!WeatherHazards.on.value) return@launch
            val v = synchronized(stateLock) { lastView } ?: return@launch
            triggerRefresh(v, force = false)
        }
    }

    fun onForeground() {
        if (!WeatherHazards.on.value) return
        val v = synchronized(stateLock) { lastView } ?: return
        triggerRefresh(v, force = false)
    }

    fun startPolling() {
        if (pollJob != null) return
        pollJob = scope.launch {
            while (true) {
                delay(60_000L)
                if (!WeatherHazards.on.value) continue
                refreshHere() // the fix moves while the view does not
                val v = synchronized(stateLock) { lastView } ?: continue
                val now = System.currentTimeMillis()
                val due = synchronized(stateLock) { anySourceDueLocked(v, now) }
                if (due) triggerRefresh(v, force = false)
            }
        }
    }

    fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    /** The alert the planned route warns of; set by the route check, opened by its card and by its marker. */
    @Volatile var routeAlert: Hazard? = null

    /** Opens the route's own alert over the planner. */
    fun openOnRoute(h: Hazard) {
        selectJob?.cancel()
        selected.value = Selection(listOf(h), tapped = h.representativePoint(), fromRoute = true)
    }

    fun select(id: String, lat: Double, lng: Double, fromRoute: Boolean = false) {
        if (!WeatherHazards.on.value) return
        if (fromRoute) { (routeAlert?.takeIf { it.id == id } ?: snapshot.value.hazards.firstOrNull { it.id == id })?.let(::openOnRoute); return }
        val tapPt = LatLng(lat, lng)
        val currentList = snapshot.value.hazards
        val hit = currentList.firstOrNull { it.id == id }
            ?: peek.value.firstOrNull { it.id == id }
            ?: here.value.firstOrNull { it.id == id }
            ?: synchronized(stateLock) { bySource.map.values.asSequence().flatten().firstOrNull { it.id == id } }
            ?: return
        selected.value = Selection(items = listOf(hit), index = 0, tapped = tapPt)
        selectJob?.cancel()
        if (hit.source == HazardSource.ECCC || hit.source == HazardSource.CAP) {
            // Environment Canada alerts all carry their own outline, so the alerts covering the
            // tapped spot are found in memory: no request, and no location leaves the phone.
            // The full Environment Canada list, not the published one: the view caps (120 polygons,
            // the vertex budget) strip or drop outlines there, and a stripped alert covers no point.
            val now = System.currentTimeMillis()
            val ecccAll = synchronized(stateLock) { bySource.map[hit.source].orEmpty() }
            val covering = LinkedHashMap<String, Hazard>()
            covering[hit.id] = ecccAll.firstOrNull { it.id == hit.id } ?: hit
            for (a in ecccAll) {
                if (!a.isExpired(now) && HazardPolicy.coversPoint(a, lat, lng)) {
                    covering.putIfAbsent(a.id, a)
                }
            }
            val ordered = HazardPolicy.sortWorstFirst(covering.values.toList(), tapPt)
            val idx = ordered.indexOfFirst { it.id == hit.id }.coerceAtLeast(0)
            selected.value = Selection(items = ordered, index = idx, tapped = tapPt)
            return
        }
        val v = synchronized(stateLock) { lastView }
        if (v?.offline == true || isLowDataMode()) return

        selectJob = scope.launch(Dispatchers.IO) {
            when (hit.source) {
                HazardSource.NWS -> {
                    val pointAlerts = HazardClient.fetchNwsPoint(http, lat, lng) ?: return@launch
                    if (!WeatherHazards.on.value) return@launch
                    val mergedById = LinkedHashMap<String, Hazard>()
                    mergedById[hit.id] = hit
                    for (a in pointAlerts.filter(HazardPolicy::isShown)) {
                        val existing = currentList.firstOrNull { it.id == a.id }
                        // The point reply is raw: its outlines get the same 250-point ring cap as a pass's.
                        val base = existing ?: if (a.polygons.isEmpty()) a else {
                            val sp = HazardPolicy.simplifyPolygons(a.polygons)
                            a.copy(polygons = sp, point = a.point ?: HazardPolicy.largestRingCentroid(sp))
                        }
                        val resolved = applyCachedZones(base)
                        mergedById[a.id] = resolved
                    }
                    val ordered = HazardPolicy.sortWorstFirst(mergedById.values.toList(), tapPt)
                    if (ordered.isNotEmpty() && selected.value?.tapped == tapPt) {
                        val idx = ordered.indexOfFirst { it.id == hit.id }.coerceAtLeast(0)
                        selected.value = Selection(items = ordered, index = idx, tapped = tapPt)
                    }
                }
                HazardSource.GDACS -> {
                    if (hit.polygons.isNotEmpty()) return@launch
                    val geomUrl = hit.zoneIds.firstOrNull() ?: return@launch
                    val eventType = hit.id.split('_').getOrNull(1) ?: return@launch
                    val cached = synchronized(stateLock) { gdacsGeomCache[hit.id] }
                    val rawPolys = cached ?: HazardClient.fetchGdacsGeometry(http, geomUrl, eventType)?.let {
                        HazardPolicy.simplifyPolygons(it)
                    }
                    if (rawPolys.isNullOrEmpty() || !WeatherHazards.on.value) return@launch
                    synchronized(stateLock) {
                        gdacsGeomCache[hit.id] = rawPolys
                        val curGdacs = bySource.map[HazardSource.GDACS].orEmpty()
                        bySource.map[HazardSource.GDACS] = curGdacs.map {
                            if (it.id == hit.id) it.copy(polygons = rawPolys) else it
                        }
                    }
                    val updated = hit.copy(polygons = rawPolys)
                    val curSel = selected.value
                    if (curSel != null && curSel.current.id == hit.id) {
                        val newItems = curSel.items.map { if (it.id == hit.id) updated else it }
                        selected.value = curSel.copy(items = newItems)
                    }
                    val box = synchronized(stateLock) { lastView }
                    if (box != null) publishCurrent(box, forceStale = false)
                }
                HazardSource.ECCC, HazardSource.EONET, HazardSource.CAP -> Unit
            }
        }
    }

    fun stepSelection(delta: Int) {
        val cur = selected.value ?: return
        if (cur.items.size <= 1) return
        val next = (cur.index + delta).mod(cur.items.size)
        selected.value = cur.copy(index = next)
    }

    fun dismiss() {
        selectJob?.cancel()
        selectJob = null
        selected.value = null
    }

    private fun triggerRefresh(v: ViewBox, force: Boolean) = synchronized(stateLock) {
        // One pass at a time: cancelling a pass mid-request throws its reply away (the blocking
        // call still completes), so the next pass waits on the source lock and fetches again.
        // Only a toggle-on restarts a running pass.
        if (!force && activeJob?.isActive == true) return@synchronized
        activeJob?.cancel()
        activeJob = scope.launch {
            if (!WeatherHazards.on.value) return@launch
            if (v.offline || isLowDataMode()) {
                publishCurrent(v, forceStale = true)
                return@launch
            }
            val now = System.currentTimeMillis()
            synchronized(stateLock) {
                settledView = v
                lastPassAtMs = now
            }
            updateHere()
            val inUs = inUs(v)
            val jobs = HazardPolicy.sourcesToFetch(inUs).map { src -> async { refreshSourceIfDue(src, v, force) } } +
                async { refreshWorld(worldAreas(v), force) }
            val changed = jobs.awaitAll().any { it }

            var zonesChanged = false
            if (inUs && WeatherHazards.on.value) {
                zonesChanged = resolveMissingNwsZones(v)
            }
            if (WeatherHazards.on.value) {
                publishCurrent(v, forceStale = false)
                if (changed || zonesChanged) schedulePersist()
            }
        }
    }

    private suspend fun refreshSourceIfDue(source: HazardSource, v: ViewBox, force: Boolean): Boolean {
        val mutex = sourceMutex[source] ?: return false
        // Waits for a cancelled pass still inside its blocking call instead of skipping the source:
        // that pass throws its reply away, so skipping would leave the source unfetched until the
        // next timer tick (a toggle-on or the cold-start cache load right after a first settle).
        mutex.lock()
        try {
            val now = System.currentTimeMillis()
            val shouldFetch = synchronized(stateLock) {
                val gate = notBeforeMs[source] ?: 0L
                val last = fetchedAtMs[source] ?: 0L
                if (!force && now < gate) false
                else force || last <= 0L || (now - last) >= HazardPolicy.ttlFor(source)
            }
            if (!shouldFetch) return false

            val t0 = System.currentTimeMillis()
            val got = withContext(Dispatchers.IO) {
                when (source) {
                    HazardSource.NWS -> HazardClient.fetchNwsList(http, t0)
                    HazardSource.ECCC -> HazardClient.fetchEccc(http, isFrench(), t0, worldAreas(v))
                    HazardSource.GDACS -> HazardClient.fetchGdacs(http, t0)
                    HazardSource.EONET -> HazardClient.fetchEonet(http)
                    HazardSource.CAP -> null // the national feeds have their own pass (refreshWorld)
                }
            }
            val dt = System.currentTimeMillis() - t0
            if (!WeatherHazards.on.value) return false

            if (got == null) {
                val failCount = synchronized(stateLock) {
                    val f = (failures[source] ?: 0) + 1
                    failures[source] = f
                    notBeforeMs[source] = System.currentTimeMillis() + backoffDelayMs(f)
                    f
                }
                Log.d(TAG, "pass source=${source.name} count=-1 ms=$dt failures=$failCount err=${HazardClient.lastError}")
                return false
            }

            val simplified = got.map { h ->
                if (h.polygons.isEmpty()) h else {
                    val sp = HazardPolicy.simplifyPolygons(h.polygons)
                    h.copy(polygons = sp, point = h.point ?: HazardPolicy.largestRingCentroid(sp))
                }
            }
            synchronized(stateLock) {
                failures[source] = 0
                notBeforeMs[source] = 0L
                fetchedAtMs[source] = System.currentTimeMillis()
                bySource.map[source] = simplified
                listsRev.intValue++
            }
            Log.d(TAG, "pass source=${source.name} count=${simplified.size} ms=$dt failures=0")
            return true
        } finally {
            mutex.unlock()
        }
    }

    /** Where a national feed may be wanted: the view (unless it spans a continent) and the place the map calls "you". */
    private fun worldAreas(v: ViewBox?): List<HazardPolicy.Box> {
        val out = ArrayList<HazardPolicy.Box>(2)
        if (v != null && v.north - v.south <= 20.0) out.add(HazardPolicy.Box(v.south, v.west, v.north, v.east))
        hereFix?.let { out.add(HazardPolicy.Box(it.lat, it.lng, it.lat, it.lng)) }
        return out
    }

    private fun worldDueLocked(areas: List<HazardPolicy.Box>, nowMs: Long): Boolean =
        WorldAlertFeeds.covering(areas).any { a ->
            nowMs >= (worldNotBefore[a.id] ?: 0L) && nowMs - (worldFetchedAt[a.id] ?: 0L) >= a.ttlMs
        }

    /** Reads the national feeds that cover [areas] and are due. True when any list changed. */
    private suspend fun refreshWorld(areas: List<HazardPolicy.Box>, force: Boolean): Boolean {
        val adapters = WorldAlertFeeds.covering(areas)
        if (adapters.isEmpty()) return false
        val mutex = sourceMutex[HazardSource.CAP] ?: return false
        mutex.lock()
        try {
            val now = System.currentTimeMillis()
            val due = synchronized(stateLock) {
                adapters.filter { a ->
                    force || (now >= (worldNotBefore[a.id] ?: 0L) && now - (worldFetchedAt[a.id] ?: 0L) >= a.ttlMs)
                }
            }
            if (due.isEmpty()) return false
            val french = isFrench()
            val t0 = System.currentTimeMillis()
            val results = withContext(Dispatchers.IO) {
                due.map { a -> async { a to HazardClient.fetchWorld(http, a, french, t0, areas) } }.awaitAll()
            }
            if (!WeatherHazards.on.value) return false
            // Outline simplification is the heavy part: done before the lock is taken.
            val simplified = results.map { (a, got) ->
                a to got?.map { h ->
                    if (h.polygons.isEmpty()) h else {
                        val sp = HazardPolicy.simplifyPolygons(h.polygons)
                        h.copy(polygons = sp, point = h.point ?: HazardPolicy.largestRingCentroid(sp))
                    }
                }
            }
            var changed = false
            synchronized(stateLock) {
                if (!WeatherHazards.on.value) return@synchronized // cleared while the feeds were read: write nothing back
                for ((a, got) in simplified) {
                    if (got == null) {
                        val f = (worldFails[a.id] ?: 0) + 1
                        worldFails[a.id] = f
                        worldNotBefore[a.id] = System.currentTimeMillis() + backoffDelayMs(f)
                        Log.d(TAG, "pass source=CAP:${a.id} count=-1 failures=$f err=${HazardClient.lastError}")
                        continue
                    }
                    worldLists[a.id] = got
                    worldFetchedAt[a.id] = System.currentTimeMillis()
                    worldFails[a.id] = 0
                    worldNotBefore[a.id] = 0L
                    changed = true
                    Log.d(TAG, "pass source=CAP:${a.id} count=${got.size}")
                }
                // A feed not read for six of its own intervals belongs to a place the user left: it goes.
                val stale = worldLists.keys.filter { id ->
                    val ttl = WorldAlertFeeds.ALL.firstOrNull { it.id == id }?.ttlMs ?: HazardPolicy.CAP_TTL_MS
                    System.currentTimeMillis() - (worldFetchedAt[id] ?: 0L) > 6 * ttl
                }
                stale.forEach { worldLists.remove(it); worldFetchedAt.remove(it) }
                if (changed || stale.isNotEmpty()) {
                    bySource.map[HazardSource.CAP] = worldLists.values.flatten()
                    listsRev.intValue++
                    fetchedAtMs[HazardSource.CAP] = System.currentTimeMillis()
                }
            }
            return changed
        } finally {
            mutex.unlock()
        }
    }

    /**
     * The alert [route] warns of ([HazardPolicy.routeAlert]) as far as the lists and outlines in memory tell, at once and with
     * no request: the full fetched lists, not the view-capped [snapshot]. [refreshForRoute] brings what is missing. They were one
     * function, and it answered only after every fetch: a Blizzard Warning already in memory never reached its own route.
     */
    fun alertOnRoute(route: List<LatLng>): Hazard? {
        if (!WeatherHazards.on.value || route.size < 2) return null
        val now = System.currentTimeMillis()
        val cand = ArrayList<Hazard>()
        synchronized(stateLock) {
            bySource.map[HazardSource.NWS]?.forEach { h -> if (HazardSurfaces.onRoute(h)) cand.add(applyCachedZonesLocked(h)) }
            bySource.map[HazardSource.CAP]?.let(cand::addAll)
        }
        return HazardPolicy.routeAlert(cand, route, now)
    }

    /** Unit tests only: the NWS list and the zone outlines in memory. */
    internal fun seedForTest(nws: List<Hazard>, zones: List<HazardCacheCodec.DecodedZone>) = synchronized(stateLock) {
        bySource.map[HazardSource.NWS] = nws
        zoneLru.clear()
        zones.forEach { zoneLru[it.id] = it }
    }

    /** Fetches the feeds covering [route] that are due, then the NWS outlines near it; each arrival moves [listsRev]. */
    suspend fun refreshForRoute(route: List<LatLng>) {
        if (!WeatherHazards.on.value || route.size < 2) return
        var s = Double.MAX_VALUE
        var n = -Double.MAX_VALUE
        var w = Double.MAX_VALUE
        var e = -Double.MAX_VALUE
        for (p in route) {
            if (p.lat < s) s = p.lat
            if (p.lat > n) n = p.lat
            if (p.lng < w) w = p.lng
            if (p.lng > e) e = p.lng
        }
        val offline = synchronized(stateLock) { lastView?.offline == true } || isLowDataMode()
        if (!offline) {
            val box = ViewBox(s, w, n, e, 0.0, false)
            val nws = HazardPolicy.inNwsCoverage(s, w, n, e)
            // Sampled points, not the route's one box: a box over a long or antimeridian-crossing route would name
            // every country in between (and the world) and fetch all their feeds.
            val step = maxOf(1, route.size / 60)
            val spots = (route.indices step step).map { route[it] } + route.last()
            val areas = spots.map { HazardPolicy.Box(it.lat, it.lng, it.lat, it.lng) }
            val changed = coroutineScope {
                listOf(
                    async { if (nws) refreshSourceIfDue(HazardSource.NWS, box, false) else false },
                    async { refreshWorld(areas, false) },
                ).awaitAll().any { it }
            }
            var zones = false
            if (nws && e - w <= 180.0) {
                for (i in 0 until ROUTE_ZONE_PASSES) {
                    if (!resolveMissingNwsZones(box)) break
                    zones = true
                }
            }
            // The map's own lists catch up now, not at the next pan.
            if (changed || zones) synchronized(stateLock) { lastView }?.let { publishCurrent(it, forceStale = false) }
        }
    }

    private suspend fun resolveMissingNwsZones(v: ViewBox): Boolean {
        val now = System.currentTimeMillis()
        val (nwsList, cachedIds) = synchronized(stateLock) {
            pruneExpiredZonesLocked(now)
            (bySource.map[HazardSource.NWS].orEmpty().filter(HazardSurfaces::any)) to zoneLru.keys.toSet()
        }
        val viewZones = HazardPolicy.zonesToResolve(
            alertsWithoutGeometry = nwsList,
            south = v.south,
            west = v.west,
            north = v.north,
            east = v.east,
            cachedZoneIds = cachedIds,
            max = ZONES_PER_PASS,
        )
        // The outlines near "you" come first: an alert whose outline is unknown cannot be judged to cover you.
        val me = hereFix
        val hereZones = if (me == null) emptyList() else HazardPolicy.zonesToResolve(
            alertsWithoutGeometry = nwsList,
            south = me.lat,
            west = me.lng,
            north = me.lat,
            east = me.lng,
            cachedZoneIds = cachedIds,
            max = ZONES_PER_PASS,
        )
        val toFetch = (hereZones + viewZones).distinct().take(ZONES_PER_PASS)
        if (toFetch.isEmpty()) return false

        var anyResolved = false
        val t0 = System.currentTimeMillis()
        // One batched read of the weather.gov map service covers most zones in a request or two; the ones it does
        // not hold (some fire zones) fall back to api.weather.gov one by one, a few per pass.
        val batch = withContext(Dispatchers.IO) { HazardClient.fetchNwsZoneBatch(http, toFetch) }
        val got = batch.orEmpty()
        if (!currentCoroutineContext().isActive) throw kotlinx.coroutines.CancellationException()
        if (!WeatherHazards.on.value) return false
        // Simplifying up to 160 outlines is CPU work: off the caller's dispatcher, one lock for all the writes.
        val simplified = withContext(Dispatchers.Default) {
            got.mapValues { (_, polys) -> HazardPolicy.simplifyPolygons(polys) }.filterValues { it.isNotEmpty() }
        }
        if (simplified.isNotEmpty() && WeatherHazards.on.value) {
            synchronized(stateLock) {
                val at = System.currentTimeMillis()
                for ((key, simp) in simplified) zoneLru[key] = HazardCacheCodec.DecodedZone(key, simp, at)
                listsRev.intValue++
                anyResolved = true
            }
        }
        val rest = toFetch.filter { HazardPolicy.zoneKey(it) !in got }.take(SINGLE_ZONES_PER_PASS)
        if (rest.isNotEmpty() && WeatherHazards.on.value) {
            val sem = Semaphore(2)
            withContext(Dispatchers.IO) {
                rest.map { zone ->
                    async {
                        sem.withPermit {
                            if (!WeatherHazards.on.value) return@withPermit
                            val polys = HazardClient.fetchNwsZone(http, zone) ?: return@withPermit
                            val simp = HazardPolicy.simplifyPolygons(polys)
                            if (simp.isEmpty()) return@withPermit
                            val key = HazardPolicy.zoneKey(zone)
                            synchronized(stateLock) {
                                zoneLru[key] = HazardCacheCodec.DecodedZone(key, simp, System.currentTimeMillis())
                                listsRev.intValue++
                                anyResolved = true
                            }
                        }
                    }
                }.awaitAll()
            }
        }
        Log.d(
            TAG,
            "pass source=NWS_ZONES count=${toFetch.size} batch=${got.size} single=${rest.size} " +
                "ms=${System.currentTimeMillis() - t0} resolved=$anyResolved",
        )
        return anyResolved
    }

    private fun publishCurrent(v: ViewBox, forceStale: Boolean) {
        val now = System.currentTimeMillis()
        val merged = ArrayList<Hazard>()
        val fetchedCopy: Map<HazardSource, Long>
        val anyStale: Boolean
        synchronized(stateLock) {
            pruneExpiredZonesLocked(now)
            val inUs = inUs(v)
            // Only what gets a marker (HazardSurfaces.marked): also drops older caches' other sources.
            if (inUs) {
                bySource.map[HazardSource.NWS]?.forEach { h ->
                    if (HazardSurfaces.marked(h) && !h.isExpired(now)) merged.add(applyCachedZonesLocked(h))
                }
            }
            bySource.map[HazardSource.CAP]?.forEach { h ->
                if (HazardSurfaces.marked(h) && !h.isExpired(now)) merged.add(h)
            }
            fetchedCopy = HashMap(fetchedAtMs)
            val sourcesToCheck = HazardPolicy.sourcesToFetch(inUs)
            anyStale = forceStale || v.offline || isLowDataMode() || sourcesToCheck.any { src ->
                val ts = fetchedCopy[src] ?: 0L
                ts > 0L && HazardPolicy.isStale(src, ts, now)
            }
        }
        val capped = HazardPolicy.capForView(merged, v.south, v.west, v.north, v.east)
        val budgeted = HazardPolicy.enforceVertexBudget(capped)
        if (WeatherHazards.on.value) {
            snapshot.value = HazardSnapshot(
                hazards = budgeted,
                fetchedAtMs = fetchedCopy,
                stale = anyStale,
            )
            refreshHere()
        }
    }

    /** True when the view, or the place the map calls "you", is in NWS coverage: either one needs the US list. */
    private fun inUs(v: ViewBox): Boolean =
        HazardPolicy.inNwsCoverage(v.south, v.west, v.north, v.east) ||
            hereFix?.let { HazardPolicy.inNwsCoverage(it.lat, it.lng, it.lat, it.lng) } == true

    /**
     * The place the map calls "you": the simulated point when one is pinned, else the newest system fix. The system
     * read is a few binder calls, so it is reused for 15 s (this runs from the camera-idle path).
     */
    internal fun updateHere(): LatLng? {
        val sim = app.vela.ui.SimLocation.point.value
        if (sim != null) {
            hereFix = sim
            hereFromSim = true
            return sim
        }
        // The simulated point was unpinned: the system fix is read afresh and, when it gives none, the old point is dropped
        // (hereFix keeps it until then, so a caller during the read never sees "nowhere").
        val dropSim = hereFromSim
        if (dropSim) { hereFromSim = false; hereFixAtMs = 0L }
        val now = System.currentTimeMillis()
        if (now - hereFixAtMs < HERE_FIX_REUSE_MS) return hereFix
        val ctx = appContext ?: run { if (dropSim) hereFix = null; return hereFix }
        hereFixAtMs = now
        val fix = runCatching {
            val mgr = ctx.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
            listOf(
                android.location.LocationManager.GPS_PROVIDER,
                android.location.LocationManager.NETWORK_PROVIDER,
                android.location.LocationManager.PASSIVE_PROVIDER,
            ).filter { mgr.allProviders.contains(it) }
                .mapNotNull { runCatching { mgr.getLastKnownLocation(it) }.getOrNull() }
                .maxByOrNull { it.time }
        }.getOrNull()
        hereFix = fix?.let { LatLng(it.latitude, it.longitude) } ?: if (dropSim) null else hereFix
        return hereFix
    }

    /** Recomputes [here] from the full fetched list (zone outlines applied); cheap, in memory, ids compared. */
    fun refreshHere() {
        if (!WeatherHazards.on.value) {
            if (here.value.isNotEmpty()) here.value = emptyList()
            if (peek.value.isNotEmpty()) peek.value = emptyList()
            return
        }
        val p = updateHere()
        val now = System.currentTimeMillis()
        val cand = ArrayList<Hazard>()
        synchronized(stateLock) {
            bySource.map[HazardSource.NWS]?.forEach { h ->
                if (HazardPolicy.isShown(h) && !h.isExpired(now)) cand.add(applyCachedZonesLocked(h))
            }
            bySource.map[HazardSource.CAP]?.forEach { h ->
                if (HazardPolicy.isShown(h) && !h.isExpired(now)) cand.add(h)
            }
        }
        val covering = if (p == null) emptyList() else HazardPolicy.coveringPoint(cand, p.lat, p.lng, now)
        if (differs(covering, here.value)) here.value = covering
        val inView = peekView?.let { v ->
            // Only an alert over the place you are at, and only a kind that is shown: never an area elsewhere.
            val list = HazardPolicy.peekAlerts(covering.filter(HazardSurfaces::any), v, p, now)
            // The card shows the first: it names that alert's zone here, not the first zone of the alert's list.
            val top = list.firstOrNull()?.let { h ->
                HazardPolicy.withAreaInView(h, v, p) { z -> synchronized(stateLock) { zoneLru[HazardPolicy.zoneKey(z)]?.polygons } }
            }
            if (top == null) list else listOf(top) + list.drop(1)
        } ?: emptyList()
        if (differs(inView, peek.value)) peek.value = inView
    }

    private fun differs(a: List<Hazard>, b: List<Hazard>): Boolean = a.size != b.size || a.indices.any { i ->
        val x = a[i]
        val y = b[i]
        x.id != y.id || x.title != y.title || x.severity != y.severity || x.description != y.description || x.expiresMs != y.expiresMs ||
            x.polygons.size != y.polygons.size || x.areaDesc != y.areaDesc
    }

    private fun applyCachedZones(h: Hazard): Hazard = synchronized(stateLock) {
        applyCachedZonesLocked(h)
    }

    private fun applyCachedZonesLocked(h: Hazard): Hazard {
        if (h.polygons.isNotEmpty() || h.zoneIds.isEmpty()) return h
        val combined = ArrayList<List<List<LatLng>>>()
        for (raw in h.zoneIds) {
            val z = zoneLru[HazardPolicy.zoneKey(raw)] ?: continue
            combined.addAll(z.polygons)
        }
        if (combined.isEmpty()) return h
        return h.copy(
            polygons = combined,
            point = h.point ?: HazardPolicy.largestRingCentroid(combined),
        )
    }

    private fun pruneExpiredZonesLocked(nowMs: Long) {
        val it = zoneLru.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (nowMs - e.value.fetchedAtMs > HazardPolicy.ZONE_TTL_MS) {
                it.remove()
            }
        }
    }

    private fun anySourceDueLocked(v: ViewBox, nowMs: Long): Boolean {
        val sources = HazardPolicy.sourcesToFetch(inUs(v))
        return sources.any { src ->
            val gate = notBeforeMs[src] ?: 0L
            val last = fetchedAtMs[src] ?: 0L
            nowMs >= gate && (last <= 0L || (nowMs - last) >= HazardPolicy.ttlFor(src))
        } || worldDueLocked(worldAreas(v), nowMs)
    }

    private suspend fun loadDiskCache() = withContext(Dispatchers.IO) {
        val dir = synchronized(stateLock) { appFilesDir } ?: return@withContext
        val cacheFile = File(dir, CACHE_FILE)
        val zonesFile = File(dir, ZONES_FILE)
        val now = System.currentTimeMillis()

        val decodedZones = runCatching {
            if (zonesFile.exists()) HazardCacheCodec.decodeZones(zonesFile.readText()) else null
        }.getOrNull()

        val decodedSnap = runCatching {
            if (cacheFile.exists()) HazardCacheCodec.decode(cacheFile.readText())?.snapshot else null
        }.getOrNull()

        synchronized(stateLock) {
            if (decodedZones != null) {
                for (z in decodedZones) {
                    if (now - z.fetchedAtMs <= HazardPolicy.ZONE_TTL_MS && z.id !in zoneLru) {
                        zoneLru[z.id] = z
                    }
                }
            }
            if (decodedSnap != null && bySource.map.isEmpty()) {
                val grouped = decodedSnap.hazards.filter { !it.isExpired(now) }.groupBy { it.source }
                for ((src, list) in grouped) {
                    bySource.map[src] = list
                }
                for ((src, ts) in decodedSnap.fetchedAtMs) {
                    if (src !in fetchedAtMs) fetchedAtMs[src] = ts
                }
            }
            listsRev.intValue++
        }
        val box = synchronized(stateLock) { lastView }
        if (box != null && WeatherHazards.on.value) {
            publishCurrent(box, forceStale = false)
        } else if (decodedSnap != null && WeatherHazards.on.value && snapshot.value.hazards.isEmpty()) {
            val valid = decodedSnap.hazards.filter { HazardSurfaces.marked(it) && !it.isExpired(now) }.map { applyCachedZones(it) }
            val anyStale = decodedSnap.fetchedAtMs.entries.any { (src, ts) ->
                HazardPolicy.isStale(src, ts, now)
            }
            snapshot.value = HazardSnapshot(
                hazards = HazardPolicy.enforceVertexBudget(
                    HazardPolicy.sortWorstFirst(valid).take(HazardPolicy.MAX_VIEW_HAZARDS),
                ),
                fetchedAtMs = decodedSnap.fetchedAtMs,
                stale = anyStale,
            )
        }
    }

    private fun schedulePersist() {
        persistJob?.cancel()
        persistJob = scope.launch(Dispatchers.IO) {
            delay(2_000L)
            if (!WeatherHazards.on.value) return@launch
            val dir = synchronized(stateLock) { appFilesDir } ?: return@launch
            val (snapToSave, zonesToSave) = synchronized(stateLock) {
                val all = bySource.map.values.flatten()
                HazardSnapshot(hazards = all, fetchedAtMs = HashMap(fetchedAtMs), stale = false) to zoneLru.values.toList()
            }
            writeAtomic(File(dir, CACHE_FILE), HazardCacheCodec.encode(snapToSave))
            writeAtomic(File(dir, ZONES_FILE), HazardCacheCodec.encodeZones(zonesToSave))
        }
    }

    private fun writeAtomic(target: File, content: String) {
        runCatching {
            val tmp = File(target.parentFile, target.name + ".tmp")
            tmp.writeText(content)
            if (!tmp.renameTo(target)) {
                target.writeText(content)
                tmp.delete()
            }
        }
    }

    private suspend fun clearAllAndDeleteCache() {
        activeJob?.cancel()
        activeJob = null
        trailingJob?.cancel()
        trailingJob = null
        persistJob?.cancel()
        persistJob = null
        selectJob?.cancel()
        selectJob = null
        selected.value = null
        snapshot.value = HazardSnapshot.EMPTY
        here.value = emptyList()
        val dir = synchronized(stateLock) {
            bySource.map.clear()
            fetchedAtMs.clear()
            failures.clear()
            notBeforeMs.clear()
            zoneLru.clear()
            gdacsGeomCache.clear()
            worldLists.clear()
            HazardClient.clearWorldCaches()
            worldFetchedAt.clear()
            worldFails.clear()
            worldNotBefore.clear()
            lastPassAtMs = 0L
            settledView = null
            appFilesDir
        }
        if (dir != null) {
            withContext(Dispatchers.IO) {
                runCatching { File(dir, CACHE_FILE).delete() }
                runCatching { File(dir, ZONES_FILE).delete() }
                runCatching { File(dir, "$CACHE_FILE.tmp").delete() }
                runCatching { File(dir, "$ZONES_FILE.tmp").delete() }
            }
        }
    }

    /** Environment Canada text comes in both languages; the app language picks which one is kept. */
    private fun isFrench(): Boolean =
        AppLocale.effective().language.equals("fr", ignoreCase = true)

    private fun isLowDataMode(): Boolean = app.vela.core.data.LowDataMode.enabled

    /** The wait after [failures] failed reads in a row: 30 s, doubled each time, at most 15 minutes. */
    private fun backoffDelayMs(failures: Int): Long = if (failures <= 0) 0L else (30_000L shl (failures - 1).coerceAtMost(5)).coerceAtMost(900_000L)
}
