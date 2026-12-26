package app.vela.ui.map

import android.content.Context
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import app.vela.core.config.CalibrationStore
import app.vela.core.data.camera.CameraThinning
import app.vela.core.data.camera.TrafficCamera
import app.vela.core.data.camera.TrafficCameraDataset
import app.vela.core.model.LatLng
import app.vela.ui.TrafficCamerasLayer
import app.vela.ui.camera.CameraBrowse
import app.vela.ui.camera.CameraHome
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
    private val plays: (TrafficCameraDataset) -> (Int) -> Boolean = { { true } },
    private val read: () -> TrafficCameraDataset?,
) {
    constructor(context: Context, scope: CoroutineScope, state: MutableStateFlow<MapUiState>) :
        this(
            scope, state, { CameraHome.filter(context, it) },
            { context.assets.open(ASSET).use { TrafficCameraDataset.parse(it) { why -> Log.e(TAG, "camera list refused: $why") } } },
        )

    init { TrafficCamerasShown.here = { state.value.myLocation } }

    /** The last settled view, `[south, west, north, east, zoom]`. */
    private var view: DoubleArray? = null
    private var loading: Job? = null

    fun bind() {
        scope.launch {
            // The kind picked in the browse list narrows the pins to it.
            val layer = snapshotFlow { TrafficCamerasLayer.on.value to CameraBrowse.pinCategory.value }
            combine(layer, state.map { it.navigating }.distinctUntilChanged()) { (on, _), nav -> on to nav }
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
        if (!TrafficCamerasLayer.on.value || state.value.navigating || zoom < MIN_ZOOM) { show(emptyList()); return }
        val all = TrafficCamerasShown.all.value
        if (all == null) { load(); return }
        val b = BikeShareStations.padded(south, west, north, east)
        val skip = CalibrationStore.latest.trafficCameraSkip.orEmpty().toSet()
        val kind = CameraBrowse.pinCategory.value
        val here = plays(all)
        val inView = all.inBox(b[0], b[1], b[2], b[3])
            .filter { (kind == null || all.category(it) == kind) && here(it) && (skip.isEmpty() || all.camera(it).source !in skip) }.toIntArray()
        // The pins the user sees now, without the margin around the view: they keep their places.
        val standing = TrafficCamerasShown.list.value.filter { it.lat in south..north && it.lng in west..east }.map { it.index }.toIntArray()
        val (roads, sights) = CameraThinning.select(all, inView, zoom.toFloat(), standing, MIN_ZOOM.toFloat()).map(all::camera).partition { it.category == "traffic" }
        show(sights + roads.sortedByDescending { it.moving })
    }

    private fun load() {
        if (loading?.isActive == true) return
        loading = scope.launch {
            val from = System.nanoTime()
            val got = withContext(Dispatchers.IO) {
                runCatching(read).onFailure { Log.e(TAG, "camera list failed", it) }.getOrNull()?.also { it.inBox(0.0, 0.0, 0.0, 0.0) /* builds its grid here */ }
            }
            // With no list the layer stays empty; the reason is in the line before this one.
            Log.i(TAG, if (got == null) "traffic cameras: no list" else "traffic cameras: ${got.size} (${got.bytesHeld / 1024} KB) in ${(System.nanoTime() - from) / 1_000_000} ms")
            if (got == null || !TrafficCamerasLayer.on.value) return@launch
            TrafficCamerasShown.all.value = got
            refresh()
        }
    }

    private fun show(next: List<TrafficCamera>) {
        if (next != TrafficCamerasShown.list.value) TrafficCamerasShown.list.value = next
    }

    companion object {
        /** Pins are drawn from this zoom, a region on a phone, spread evenly over the view ([CameraThinning]). */
        const val MIN_ZOOM = 8.0
        private const val ASSET = "cameras/traffic_cameras.bin"
        private const val TAG = "VelaCameras"
    }
}
