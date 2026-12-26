package app.vela.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import app.vela.core.data.LowDataMode
import app.vela.core.data.transit.StopLine
import app.vela.core.data.transit.StopLines
import app.vela.core.data.transit.Transitous
import app.vela.core.model.LatLng
import app.vela.core.model.StopDepartures
import app.vela.ui.StopLinesPref
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/** The open stop's lines on the map. A holder, not map state, like [BikeShareTripsShown]: MapScreen takes no new parameter. */
internal object StopLinesShown {
    val lines = mutableStateOf<List<StopLine>>(emptyList())
}

/**
 * Draws the lines that call at the open stop (SPEC 8, Lines of a stop), while [StopLinesPref] is on: one run of each line and
 * direction from the board, its path from Transitous. A path is kept for the session, and a failed one is not asked again for this
 * stop. Nothing is asked with "Use less data" or offline, and nothing is drawn in a drive or with directions open.
 *
 * Call [bind] from the view model's `init`.
 */
internal class StopLinesLoader(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<MapUiState>,
    private val path: suspend (tripId: String) -> List<LatLng>?,
) {
    constructor(scope: CoroutineScope, state: MutableStateFlow<MapUiState>, http: OkHttpClient) :
        this(scope, state, { id -> withContext(Dispatchers.IO) { runCatching { Transitous.tripPath(http, id) }.getOrNull() } })

    /** The stop whose lines are wanted, and the runs that stand for them. */
    private data class Wanted(val stop: String, val runs: List<StopLines.Run>)

    private val kept = object : LinkedHashMap<String, List<LatLng>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<LatLng>>) = size > 64
    }

    fun bind() {
        scope.launch {
            var open: Wanted? = null
            combine(state, snapshotFlow { StopLinesPref.on.value }) { s, on -> boardOf(s)?.takeIf { on } }
                .distinctUntilChanged()
                .collectLatest { found ->
                    // The board is asked again every 30 s and its next runs move on: the lines of a stop stay the ones it opened with.
                    val want = found?.let { (stop, board) -> open?.takeIf { it.stop == stop } ?: Wanted(stop, StopLines.runs(board)) }
                    if (want == null) { open = null; show(emptyList()); return@collectLatest }
                    if (want === open) return@collectLatest
                    show(emptyList())
                    if (!LowDataMode.enabled && !state.value.offline) fetch(want.runs)
                    show(StopLines.lines(want.runs, kept))
                    open = want
                }
        }
    }

    private fun boardOf(s: MapUiState): Pair<String, StopDepartures>? {
        val stop = s.selected?.id ?: return null
        if (s.navigating || s.directionsOpen || s.stopDeparturesFor != stop) return null
        return s.stopDepartures?.let { stop to it }
    }

    private suspend fun fetch(runs: List<StopLines.Run>) = coroutineScope {
        val gate = Semaphore(PARALLEL)
        runs.map { it.tripId }.distinct().filter { it !in kept }.map { id -> async { id to gate.withPermit { path(id) } } }
            .awaitAll().forEach { (id, p) -> if (p != null) kept[id] = p }
    }

    private fun show(lines: List<StopLine>) {
        if (lines != StopLinesShown.lines.value) StopLinesShown.lines.value = lines
    }

    private companion object { const val PARALLEL = 3 }
}

/** The lines' own source and two layers, a white casing and the color, over the transit highlight and under every label. An empty list takes them off. */
internal object StopLinesLayer {
    private const val SRC = "vela-stop-lines-src"
    private const val CASING = "vela-stop-lines-casing"
    private const val LINE = "vela-stop-lines"

    fun apply(style: Style, lines: List<StopLine>) {
        val standing = style.getSourceAs<GeoJsonSource>(SRC)
        if (lines.isEmpty()) {
            if (standing != null) { for (id in listOf(LINE, CASING)) runCatching { style.removeLayer(id) }; runCatching { style.removeSource(SRC) } }
            return
        }
        // The soonest line last, so it lies on top where several share a street.
        val fc = FeatureCollection.fromFeatures(
            lines.asReversed().map { l ->
                Feature.fromGeometry(LineString.fromLngLats(l.points.map { Point.fromLngLat(it.lng, it.lat) })).apply { addStringProperty("color", "#" + l.color) }
            },
        )
        if (standing != null) { standing.setGeoJson(fc); return }
        style.addSource(GeoJsonSource(SRC, fc))
        fun width(more: Float) = Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(10f, 2.5f + more), Expression.stop(16f, 6f + more))
        style.place(LineLayer(LINE, SRC).withProperties(
            PropertyFactory.lineColor(Expression.toColor(Expression.get("color"))), PropertyFactory.lineWidth(width(0f)),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ), MapLayerOrder.stopLines(StyleStack(style)))
        style.place(LineLayer(CASING, SRC).withProperties(
            PropertyFactory.lineColor("#FFFFFF"), PropertyFactory.lineWidth(width(2.5f)),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ), MapLayerOrder.Slot.Below(LINE))
    }
}

/** Keeps the lines in step with the open stop and the style. The list is read inside a snapshot flow, so it never recomposes the map view. */
@Composable
internal fun StopLinesEffect(style: Style?) {
    LaunchedEffect(style) {
        if (style == null) return@LaunchedEffect
        // A line page shows its own run alone.
        snapshotFlow { if (LinePageShown.run.value == null) StopLinesShown.lines.value else emptyList() }
            .collect { runCatching { StopLinesLayer.apply(style, it) } }
    }
}
