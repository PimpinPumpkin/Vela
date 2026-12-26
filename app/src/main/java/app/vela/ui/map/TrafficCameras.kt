package app.vela.ui.map

import android.content.Context
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import app.vela.core.config.CalibrationStore
import app.vela.core.data.camera.CameraCategories
import app.vela.core.data.camera.CameraThinning
import app.vela.core.data.camera.TrafficCamera
import app.vela.core.data.camera.TrafficCameraDataset
import app.vela.core.model.LatLng
import app.vela.ui.TrafficCamerasLayer
import app.vela.ui.camera.CameraBrowse
import app.vela.ui.camera.CameraMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The camera pins on the map and the open camera. A holder, not map state, like [BikeShareTripsShown]: MapScreen takes no new parameter. */
internal object TrafficCamerasShown {
    val list = mutableStateOf<List<TrafficCamera>>(emptyList())
    val opened = mutableStateOf<TrafficCamera?>(null)

    /** The list that ships with the app while the layer is on, once it is read. */
    val all = mutableStateOf<TrafficCameraDataset?>(null)

    /** Where the user is, for the distances in the browse list; set by the view model's [TrafficCameras]. */
    @Volatile var here: () -> LatLng? = { null }
}

/**
 * Public cameras for the map (SPEC 4.9c): while [TrafficCamerasLayer] is on, the cameras in view come out of the list that ships with the
 * app. Nothing is asked of anyone until one is opened or pinned. The list is read once, the first time the layer is on, and let go when it
 * is switched off.
 *
 * Call [bind] from the view model's `init`.
 */
internal class TrafficCameras(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<MapUiState>,
    private val read: () -> TrafficCameraDataset?,
) {
    constructor(context: Context, scope: CoroutineScope, state: MutableStateFlow<MapUiState>) :
        this(scope, state, { context.assets.open(ASSET).use { TrafficCameraDataset.parse(it) } })

    init { TrafficCamerasShown.here = { state.value.myLocation } }

    /** The last settled view, `[south, west, north, east, zoom]`. */
    private var view: DoubleArray? = null
    private var views = IntArray(0)
    private var loading: Job? = null

    fun bind() {
        scope.launch {
            combine(snapshotFlow { TrafficCamerasLayer.on.value }, state.map { it.navigating }.distinctUntilChanged()) { on, nav -> on to nav }
                .distinctUntilChanged()
                .collect { (on, nav) ->
                    if (!on) TrafficCamerasShown.all.value = null
                    if (!on || nav) {
                        TrafficCamerasShown.opened.value = null
                        CameraBrowse.open.value = false
                        CameraMonitor.open.value = false
                    }
                    refresh()
                }
        }
    }

    fun onViewport(south: Double, west: Double, north: Double, east: Double, zoom: Double) {
        view = doubleArrayOf(south, west, north, east, zoom)
        refresh()
    }

    private fun refresh() {
        val (south, west, north, east, zoom) = view ?: return
        if (!TrafficCamerasLayer.on.value || state.value.navigating || zoom < VIEWS_MIN_ZOOM) { show(emptyList()); return }
        val all = TrafficCamerasShown.all.value
        if (all == null) { load(); return }
        val b = BikeShareStations.padded(south, west, north, east)
        val skip = CalibrationStore.latest.trafficCameraSkip.orEmpty().toSet()
        // The views that are no road are few and never thinned, so a beach is not lost to the road camera beside it.
        val sights = views.filter { all.lat(it) in b[0]..b[2] && all.lng(it) in b[1]..b[3] }.take(MAX_VIEWS)
        val roads = if (zoom < MIN_ZOOM) emptyList() else {
            val inView = all.inBox(b[0], b[1], b[2], b[3]).filter { all.category(it) == "traffic" }.toIntArray()
            CameraThinning.select(all, inView, zoom.toFloat()).toList()
        }
        show((sights + roads).map(all::camera).filter { it.source !in skip })
    }

    private fun load() {
        if (loading?.isActive == true) return
        loading = scope.launch {
            val got = withContext(Dispatchers.IO) { runCatching(read).getOrNull()?.also { it.inBox(0.0, 0.0, 0.0, 0.0) /* builds its grid here */ } }
            Log.i(TAG, "traffic cameras: ${got?.size ?: "no list"}")
            if (got == null || !TrafficCamerasLayer.on.value) return@launch
            views = CameraCategories.nonTraffic(got)
            TrafficCamerasShown.all.value = got
            refresh()
        }
    }

    private fun show(next: List<TrafficCamera>) {
        if (next != TrafficCamerasShown.list.value) TrafficCamerasShown.list.value = next
    }

    companion object {
        /** Road cameras are drawn from this zoom, a few city districts on a phone. */
        const val MIN_ZOOM = 11.0
        /** Views of cities, beaches, airports and railways, about 2,000 in the world, from this one. */
        const val VIEWS_MIN_ZOOM = 8.0
        private const val MAX_VIEWS = 400
        private const val ASSET = "cameras/traffic_cameras.bin"
        private const val TAG = "VelaCameras"
    }
}
