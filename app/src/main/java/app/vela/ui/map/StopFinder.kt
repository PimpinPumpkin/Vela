package app.vela.ui.map

import app.vela.core.data.MapDataSource
import app.vela.core.data.RouteCorridor
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.Route
import app.vela.core.model.distanceTo
import app.vela.core.nav.DetourEstimate
import app.vela.core.nav.RouteProjection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** A stop search leaves the drive unchanged until [StopFinderControl.confirm]. */
data class StopFinder(
    val query: String = "", // blank while editing
    val text: String = "",
    val searching: Boolean = false,
    val failed: Boolean = false,
    val pricing: Boolean = false,
    val places: List<Place> = emptyList(),
    val pickedId: String? = null,
    val checks: Map<String, StopCheck> = emptyMap(),
    val folded: Boolean = false,
    val frameTick: Int = 0,
    val look: Look = Look.ALL,
    val tookCamera: Boolean = false, // recenter on close
    val framed: Boolean = false, // glide after the first framing
) {
    /** A pin tap keeps the current view unless the sheet covers the stop. */
    enum class Look { ALL, PLACE, TAPPED }

    val picked: Place? get() = places.getOrNull(pickedIndex)
    val pickedIndex: Int get() = if (pickedId == null) -1 else places.indexOfFirst { it.id == pickedId }

    /** Prefer the live route. A fallback estimate under half a minute rounds to zero (on the way). */
    fun minutes(p: Place): Int? = checks[p.id]?.minutes ?: p.detourSeconds?.let { (it / 60.0).roundToInt().coerceAtLeast(0) }

    companion object {
        const val FRAME_PLACES = 10
        const val STRETCH_M = 1_500.0

        /** Frame the nearest stops and the route up to them. A full trip can span 200 km. */
        fun frame(car: LatLng?, ahead: List<LatLng>, places: List<Place>, all: Boolean = false): List<LatLng> {
            val shown = if (all) places else places.sortedBy { it.distanceMeters ?: Double.MAX_VALUE }.take(FRAME_PLACES)
            val reach = shown.maxOfOrNull { it.distanceMeters ?: 0.0 } ?: 0.0
            val points = ArrayList<LatLng>()
            if (car != null) points += car
            var gone = 0.0
            for (i in ahead.indices) {
                if (i > 0) gone += ahead[i - 1].distanceTo(ahead[i])
                if (gone > reach) break
                points += ahead[i]
            }
            return shown.mapTo(points) { it.location }
        }

        fun closeUp(ahead: List<LatLng>, at: LatLng): List<LatLng> {
            if (ahead.size < 2) return listOf(at)
            val cum = RouteProjection.cumulative(ahead)
            val along = RouteProjection.alongMeters(ahead, cum, at, Double.MAX_VALUE) ?: return listOf(at)
            val start = along - STRETCH_M
            val end = along + STRETCH_M
            val points = arrayListOf(at, RouteProjection.pointAt(ahead, cum, start), RouteProjection.pointAt(ahead, cum, end))
            return ahead.filterIndexedTo(points) { i, _ -> cum[i] in start..end }
        }
    }
}

/** The detour line remains useful even when the times could not be compared. */
data class StopCheck(val minutes: Int?, val line: List<LatLng>)

/** The blocking router can outlive the wait. Keep it outside the caller's job and cancel on exit. */
internal suspend fun MapDataSource.priceDetours(route: List<LatLng>, places: List<Place>, waitMs: Long): List<Place>? {
    if (places.isEmpty()) return null
    val asked = CoroutineScope(Dispatchers.IO).async { detourAlongRoute(route, places) }
    return try {
        withTimeoutOrNull(waitMs) { asked.await() }
    } finally {
        asked.cancel()
    }
}

/** Show the places immediately, then update their fuel prices and detours independently. */
internal class StopFinderControl(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<MapUiState>,
    private val dataSource: MapDataSource,
    private val host: Host,
) {
    interface Host {
        fun remember(query: String)
        suspend fun along(query: String, route: List<LatLng>): List<Place>
        suspend fun fuel(places: List<Place>): List<Place>
        suspend fun routeThrough(state: MapUiState, p: Place): Route?
        fun isStop(p: Place): Boolean
        fun add(p: Place)
        fun remove(p: Place)
    }

    private var searchJob: Job? = null
    private var checkJob: Job? = null

    private inline fun edit(crossinline change: (StopFinder) -> StopFinder) =
        state.update { s -> s.stopFinder?.let { s.copy(stopFinder = change(it)) } ?: s }

    fun open() {
        if (!state.value.navigating) return
        cancel()
        state.update { it.copy(stopFinder = StopFinder(), navTapCandidate = null, navTapDetourMin = null) }
    }

    fun close() {
        cancel()
        state.update { s ->
            val f = s.stopFinder ?: return@update s
            if (!f.tookCamera) s.copy(stopFinder = null)
            else s.copy(stopFinder = null, navCameraDetached = false, inNavOverview = false, navRecenterAsk = s.navRecenterAsk + 1)
        }
    }

    fun cancel() {
        searchJob?.cancel(); searchJob = null
        checkJob?.cancel(); checkJob = null
    }

    fun back() { if (state.value.stopFinder?.pickedId != null) unpick() else close() }

    fun mapTapped() {
        val f = state.value.stopFinder ?: return
        if (f.pickedId != null) unpick() else if (f.query.isBlank()) close()
    }

    fun type(text: String) = edit { it.copy(text = text) }

    /** Keep the current pins until the next search. */
    fun change() {
        cancel()
        edit { it.copy(text = it.query, query = "", searching = false, failed = false, pricing = false, pickedId = null) }
    }

    fun search(query: String) {
        val q = query.trim()
        val s = state.value
        val line = s.activeRoute?.polyline ?: return
        if (q.isEmpty() || !s.navigating || line.size < 2) return
        cancel()
        host.remember(q)
        // Only the road ahead counts, and the distances run from the car.
        val route = RouteCorridor.ahead(line, s.nav.traveledM)
        state.update {
            val was = it.stopFinder
            it.copy(stopFinder = StopFinder(query = q, text = q, searching = true, frameTick = was?.frameTick ?: 0, tookCamera = was?.tookCamera == true))
        }
        searchJob = scope.launch {
            val along = try {
                host.along(q, route).filterNot { it.permanentlyClosed }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                edit { it.copy(searching = false, failed = true) }
                return@launch
            }
            ensureActive()
            state.update { st ->
                val f = st.stopFinder ?: return@update st
                val next = f.copy(searching = false, pricing = along.isNotEmpty(), places = along, frameTick = f.frameTick + 1, look = StopFinder.Look.ALL)
                // The places own the camera, as the overview does: the drive goes on under it.
                if (along.isEmpty()) st.copy(stopFinder = next)
                else st.copy(stopFinder = next.copy(tookCamera = true), navCameraDetached = true, inNavOverview = false, previewStepIndex = null)
            }
            if (along.isEmpty()) return@launch
            launch {
                val filled = host.fuel(along)
                ensureActive()
                if (filled !== along) {
                    val by = filled.associateBy { it.id }
                    edit { f -> f.copy(places = f.places.map { p -> if (p.fuelPrice != null) p else p.copy(fuelPrice = by[p.id]?.fuelPrice) }) }
                }
            }
            val ranked = dataSource.priceDetours(route, along, PRICE_TIMEOUT_MS)
            edit { f -> priced(f, ranked) }
        }
    }

    fun fold(down: Boolean) = edit {
        if (it.folded == down) it else it.copy(folded = down, frameTick = it.frameTick + 1, look = StopFinder.Look.ALL)
    }

    fun pick(id: String, tapped: Boolean = false) {
        val p = state.value.stopFinder?.places?.firstOrNull { it.id == id } ?: return
        edit { it.copy(pickedId = id, framed = true, frameTick = it.frameTick + 1, look = if (tapped) StopFinder.Look.TAPPED else StopFinder.Look.PLACE) }
        check(p)
    }

    fun step(by: Int) {
        val f = state.value.stopFinder ?: return
        val i = f.pickedIndex
        if (i < 0 || f.places.size < 2) return
        pick(f.places[Math.floorMod(i + by, f.places.size)].id)
    }

    fun unpick() {
        checkJob?.cancel()
        edit {
            if (it.look == StopFinder.Look.PLACE) it.copy(pickedId = null, frameTick = it.frameTick + 1, look = StopFinder.Look.ALL)
            else it.copy(pickedId = null)
        }
    }

    fun isStop(p: Place): Boolean = host.isStop(p)

    fun confirm() {
        val p = state.value.stopFinder?.picked ?: return
        close()
        if (host.isStop(p)) host.remove(p) else host.add(p)
    }

    /** Wait for the driver to stop stepping through the results before routing. */
    private fun check(p: Place) {
        checkJob?.cancel()
        if (host.isStop(p) || state.value.stopFinder?.checks?.containsKey(p.id) == true) return
        checkJob = scope.launch {
            delay(CHECK_SETTLE_MS)
            val s = state.value
            val baseline = s.nav.remainingDuration
            val route = host.routeThrough(s, p)
            ensureActive()
            if (route == null) return@launch
            val via = route.durationInTrafficSeconds ?: route.durationSeconds
            edit { it.copy(checks = it.checks + (p.id to StopCheck(DetourEstimate.minutesFor(baseline, via), route.polyline))) }
        }
    }

    companion object {
        private const val PRICE_TIMEOUT_MS = 12_000L
        private const val CHECK_SETTLE_MS = 350L

        /** Keep the order stable while looking at a place, and retain any fuel prices. */
        internal fun priced(f: StopFinder, ranked: List<Place>?): StopFinder {
            if (ranked == null) return f.copy(pricing = false)
            val shown = f.places.associateBy { it.id }
            fun merged(p: Place) = shown[p.id]?.copy(detourSeconds = p.detourSeconds, distanceMeters = p.distanceMeters)
            val places = if (f.pickedId == null) {
                val (closed, open) = ranked.partition { it.openNow == false }
                val results = open.mapNotNullTo(ArrayList(ranked.size), ::merged)
                closed.mapNotNullTo(results, ::merged)
            } else {
                val byId = ranked.associateBy { it.id }
                f.places.map { p -> byId[p.id]?.let(::merged) ?: p }
            }
            return f.copy(pricing = false, places = places)
        }
    }
}

/** Where the stop search's sheet begins, for the map to frame its places above. */
internal object StopFinderEdge {
    val topPx = androidx.compose.runtime.mutableIntStateOf(0)

    /** Its right edge: in landscape the speed box sits just past it, as it does past the drive's bar. */
    val rightPx = androidx.compose.runtime.mutableIntStateOf(0)

    private const val PIN_DP = 44
    private const val EDGE_DP = 36

    /** Landscape reserves a column. Portrait keeps a strip between the turn card and sheet. */
    fun padding(widthPx: Int, heightPx: Int, leftPx: Int, bannerPx: Int, sheetTopPx: Int, density: Float): IntArray {
        val edge = (EDGE_DP * density).toInt()
        val pin = (PIN_DP * density).toInt()
        if (leftPx > 0) return intArrayOf(leftPx + edge, edge + pin, edge, edge)
        val top = bannerPx.coerceIn(0, heightPx / 2) + pin
        val below = if (sheetTopPx in 1 until heightPx) heightPx - sheetTopPx else heightPx / 3
        val bottom = (below + edge / 2).coerceAtMost((heightPx * 0.9f).toInt() - top).coerceAtLeast(0)
        return intArrayOf(edge, top, edge, bottom)
    }
}

/** The found places as pins, in the list's order, so a pin's index is its place's. */
internal fun foundStopMarkers(f: StopFinder, context: android.content.Context): List<MapMarker> = f.places.map { p ->
    val picked = p.id == f.pickedId
    MapMarker(
        p.name, p.location, p.category, rating = p.rating, fuelPrice = p.fuelPrice, placeType = p.placeType, picked = picked, placeId = p.id,
        // A picked place whose time is not known still stands out: its bubble waits with dots.
        stopLabel = f.minutes(p)?.let { app.vela.ui.nav.stopMinutesText(context, it) } ?: if (picked) "…" else null,
    )
}

/** The route through the found place being looked at, as the map takes an alternate; its index is
 *  no route's, so a tap on it picks nothing. */
internal fun foundStopLine(state: MapUiState): List<Pair<Int, List<LatLng>>> {
    val f = state.stopFinder ?: return emptyList()
    val line = f.pickedId?.let { f.checks[it] }?.line ?: return emptyList()
    return listOf(-1 to line)
}

/** What the map should frame for the search as it stands; null when it has nothing to show. */
internal fun stopFrameOf(state: MapUiState): StopFrame? {
    val f = state.stopFinder ?: return null
    if (f.places.isEmpty()) return null
    val ahead = RouteCorridor.ahead(state.activeRoute?.polyline.orEmpty(), state.nav.traveledM)
    val picked = f.picked
    if (f.look == StopFinder.Look.ALL || picked == null) return StopFrame(StopFinder.frame(state.myLocation, ahead, f.places, all = f.folded), cut = !f.framed || f.folded)
    return StopFrame(StopFinder.closeUp(ahead, picked.location), only = picked.location.takeIf { f.look == StopFinder.Look.TAPPED })
}
