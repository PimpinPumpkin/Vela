package app.vela.ui.map

import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import app.vela.core.incident.IncidentBox
import app.vela.core.incident.IncidentFetch
import app.vela.core.incident.IncidentMath
import app.vela.core.incident.RoadIncident
import app.vela.core.model.LatLng
import app.vela.core.model.TravelMode
import app.vela.ui.AppVisibility
import app.vela.ui.RoadIncidentsLayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** What the road incident layer draws and which sign is open. A holder, not map state, like
 *  [BikeShareTripsShown]: MapScreen takes no new parameter. */
internal object RoadIncidentsShown {
    val list = mutableStateOf<List<RoadIncident>>(emptyList())
    val opened = mutableStateOf<RoadIncident?>(null)

    /** A drive is on: an opened sign shows on the drive's card ([DriveIncidentCard]), not as a dialog. */
    val inDrive = mutableStateOf(false)

    /** The ones on the route shown, worst first, and the line they were found on. */
    val route = mutableStateOf<Pair<List<LatLng>, List<RoadIncident>>?>(null)

    /** Reads what the feed says about an incident; set by the view model's [RoadIncidents]. */
    @Volatile var detail: (suspend (RoadIncident) -> String)? = null
}

/**
 * Road closures, crashes and roadworks for the map (SPEC 4.9a): while [RoadIncidentsLayer] wants them and the
 * map is at [MIN_ZOOM] or closer, the feeds that cover the view are asked ([IncidentFetch]) and the
 * incidents around it land in [RoadIncidentsShown]. Asked again every [REFRESH_MS] while the app is on
 * screen; the feeds' own cache times decide what goes out. The route on the map is looked at once when it
 * changes ([onRoute]). Nothing is asked with "Use less data", offline, or with the app in the background.
 *
 * Call [bind] from the view model's `init`.
 */
internal class RoadIncidents(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<MapUiState>,
    private val source: IncidentFetch,
    /** The wait after the view settles. A test passes 0. */
    private val settleMs: Long = SETTLE_MS,
    private val inView: suspend (IncidentBox) -> List<RoadIncident>? = source::inView,
) {
    /** The last settled view, `[south, west, north, east, zoom]`. */
    private var view: DoubleArray? = null
    /** The box the drawn incidents came from, `[south, west, north, east]`. */
    private var box: DoubleArray? = null
    private val requests = ViewFetch(scope)

    fun bind() {
        RoadIncidentsShown.detail = source::detail
        // Turning the layer on (or off) acts at once.
        scope.launch {
            snapshotFlow { RoadIncidentsLayer.wanted() }.collect { view?.let { v -> onViewport(v[0], v[1], v[2], v[3], v[4]) } }
        }
        scope.launch {
            combine(state.map(::routeOf).distinctUntilChanged { a, b -> a === b }, snapshotFlow { RoadIncidentsLayer.auto.value }) { line, on -> line?.takeIf { on } }
                .distinctUntilChanged { a, b -> a === b }.collectLatest { onRoute(it) }
        }
        scope.launch {
            combine(
                snapshotFlow { RoadIncidentsLayer.wanted() },
                AppVisibility.foreground,
            ) { on, seen -> on && seen }
                .distinctUntilChanged()
                .collectLatest { live ->
                    while (live) {
                        delay(REFRESH_MS)
                        if (box != null) fetch(settle = 0)
                    }
                }
        }
    }

    /** The line of the drive being planned or driven. */
    private fun routeOf(s: MapUiState): List<LatLng>? = s.activeRoute?.polyline?.takeIf { s.travelMode == TravelMode.DRIVE && (s.directionsOpen || s.navigating) }

    /** Marks what lies on [line], worst first: the feeds along it, at most ten boxes, through the same kept replies. */
    private suspend fun onRoute(line: List<LatLng>?) {
        if (line == null || line.size < 2 || app.vela.core.data.LowDataMode.enabled || state.value.offline) { RoadIncidentsShown.route.value = null; return }
        if (RoadIncidentsShown.route.value?.first !== line) RoadIncidentsShown.route.value = null
        val all = coroutineScope { IncidentMath.boxesAlong(line).map { b -> async { inView(b).orEmpty() } }.awaitAll().flatten() }
        val found = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            IncidentMath.onRoute(IncidentMath.dedupe(all.distinctBy { it.id }.sortedBy { it.kind.rank }), line)
        }
        Log.i(TAG, "road incidents on the route: ${found.size}")
        RoadIncidentsShown.route.value = line to found
    }

    fun onViewport(south: Double, west: Double, north: Double, east: Double, zoom: Double) {
        view = doubleArrayOf(south, west, north, east, zoom)
        if (!RoadIncidentsLayer.wanted() || zoom < MIN_ZOOM) {
            box = null
            requests.cancel()
            if (RoadIncidentsShown.list.value.isNotEmpty()) RoadIncidentsShown.list.value = emptyList()
            return
        }
        box?.let { b -> if (BikeShareStations.covers(b, south, west, north, east)) return }
        fetch(settleMs)
    }

    private fun fetch(settle: Long) {
        // "Use less data" and offline keep what is drawn and ask for nothing.
        if (app.vela.core.data.LowDataMode.enabled || state.value.offline) return
        requests.ask(settle, send = send@{
            val v = view ?: return@send false
            val b = BikeShareStations.padded(v[0], v[1], v[2], v[3])
            // Null: feeds cover the view and none answered. What is drawn stays, the next view asks again.
            val got = inView(IncidentBox(b[0], b[1], b[2], b[3])) ?: return@send false
            if (!RoadIncidentsLayer.wanted()) return@send false
            box = b
            Log.i(TAG, "road incidents: ${got.size} from ${got.map { it.source }.distinct().size} feeds")
            // The feeds list closures first, so the cap drops roadworks before closures.
            val next = got.take(MAX_SHOWN)
            if (next != RoadIncidentsShown.list.value) RoadIncidentsShown.list.value = next
            true
        }, landed = {
            // The map moved on while the request was out: ask for where it is now.
            val b = box
            val nv = view
            if (b != null && nv != null && !BikeShareStations.covers(b, nv[0], nv[1], nv[2], nv[3])) onViewport(nv[0], nv[1], nv[2], nv[3], nv[4])
        })
    }

    companion object {
        /** The feeds are asked and signs drawn from this zoom, about a metro area on a phone. */
        const val MIN_ZOOM = 10.0
        const val SETTLE_MS = 350L
        const val REFRESH_MS = 3 * 60_000L
        /** The most signs drawn, the worst kinds first. */
        const val MAX_SHOWN = 400
        private const val TAG = "VelaIncidents"
    }
}
