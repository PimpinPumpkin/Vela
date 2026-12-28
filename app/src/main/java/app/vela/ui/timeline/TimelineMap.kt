package app.vela.ui.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.vela.core.data.tiles.MapStyle
import app.vela.core.model.LatLng
import app.vela.core.timeline.TimelineCamera
import app.vela.core.timeline.TimelineSegment
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlinx.coroutines.suspendCancellableCoroutine
import org.maplibre.android.camera.CameraUpdate
import org.maplibre.android.camera.CameraUpdateFactory
import kotlin.coroutines.resume
import org.maplibre.android.geometry.LatLng as MLLatLng
import org.maplibre.android.geometry.LatLngBounds as MLLatLngBounds

/**
 * One trip's drawn line: the fixes between its start and end, colored by [mode].
 */
data class TimelineTripLine(val id: String, val mode: TimelineSegment.Mode, val path: List<LatLng>)

/** One visit's dot on the day map. */
data class TimelinePin(val id: String, val at: LatLng, val selected: Boolean)

/** Trip line color by mode, hex for the MapLibre line layer. */
fun timelineModeHex(mode: TimelineSegment.Mode): String = when (mode) {
    TimelineSegment.Mode.WALKING -> "#34A853"
    TimelineSegment.Mode.CYCLING -> "#009688"
    TimelineSegment.Mode.DRIVING -> "#1A73E8"
    TimelineSegment.Mode.TRANSIT -> "#9334E6"
    TimelineSegment.Mode.MOVING -> "#9AA0A6"
}

/** True for the modes drawn dashed, for foot and bike. */
fun timelineModeDashed(mode: TimelineSegment.Mode): Boolean = when (mode) {
    TimelineSegment.Mode.WALKING, TimelineSegment.Mode.CYCLING -> true
    TimelineSegment.Mode.DRIVING, TimelineSegment.Mode.TRANSIT, TimelineSegment.Mode.MOVING -> false
}

/**
 * The day view map: one MapLibre [MapView] on the app's default style, a dot per
 * visit and one polyline per trip colored by mode. No new map library: same MapLibre SDK and tile
 * style the browse map uses, so offline packs and the dark variant behave the same way.
 *
 * [dayKey] refits the whole day when it changes; [focusId] eases the camera to that visit (a close
 * street view, [TimelineCamera]) or fits that trip when the user taps its row, and [focusTick] repeats
 * the move for the same row after the map was panned. [focusPoints] (with a new [focusTick]) fits those
 * points instead, for a trip or city card. The first view of a map is placed before its style loads, so
 * it never opens on the world. The view is not focusable so D-pad keys keep flowing to the rows.
 */
@Composable
fun TimelineMap(
    pins: List<TimelinePin>,
    lines: List<TimelineTripLine>,
    focusId: String?,
    dayKey: String,
    modifier: Modifier = Modifier,
    focusTick: Int = 0,
    focusPoints: List<LatLng>? = null,
) {
    val context = LocalContext.current
    val mapView = remember {
        MapView(context).apply {
            onCreate(null)
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }
    var mapRef by remember { mutableStateOf<MapLibreMap?>(null) }
    var styleRef by remember { mutableStateOf<Style?>(null) }
    val latestPins = rememberUpdatedState(pins)
    val latestLines = rememberUpdatedState(lines)
    val latestPoints = rememberUpdatedState(focusPoints)
    val latestKey = rememberUpdatedState(dayKey)
    /** The dayKey whose view was already placed before the style loaded (no second move for it). */
    var placedKey by remember { mutableStateOf<String?>(null) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        mapView.onStart()
        mapView.onResume()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }

    AndroidView(factory = { mapView }, modifier = modifier) { mv ->
        if (mv.isFocusable) {
            mv.isFocusable = false
            mv.isFocusableInTouchMode = false
            mv.descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        if (mapRef == null) {
            mv.getMapAsync { map ->
                mapRef = map
                map.uiSettings.isLogoEnabled = false
                map.uiSettings.isAttributionEnabled = false
                if (placeFirstView(map, mv, latestPins.value, latestLines.value)) placedKey = latestKey.value
                map.setStyle(Style.Builder().fromUri(MapStyle.DEFAULT.uri)) { style ->
                    addDayLayers(style)
                    styleRef = style
                }
            }
        }
    }

    LaunchedEffect(pins, lines, styleRef) {
        val style = styleRef ?: return@LaunchedEffect
        runCatching { renderDay(style, pins, lines) }
    }
    LaunchedEffect(dayKey, styleRef) {
        val map = mapRef ?: return@LaunchedEffect
        if (styleRef == null) return@LaunchedEffect
        val placed = placedKey == dayKey
        placedKey = null
        if (placed) return@LaunchedEffect
        // A focused row wins until the day itself changes: never overwrite its camera.
        if (focusId != null || latestPoints.value != null) return@LaunchedEffect
        val mv = mapView
        val p = latestPins.value
        val l = latestLines.value
        mv.awaitLaidOut()
        if (focusId != null || latestPoints.value != null) return@LaunchedEffect
        runCatching { fitDay(map, mv, p, l) }
    }
    LaunchedEffect(focusId, focusTick, styleRef) {
        val map = mapRef ?: return@LaunchedEffect
        if (styleRef == null || (focusId == null && latestPoints.value == null)) return@LaunchedEffect
        mapView.awaitLaidOut()
        runCatching { focusRow(map, mapView, latestPins.value, latestLines.value, focusId, latestPoints.value) }
    }
}

private const val TL_PIN_SRC = "tl-pin-src"
private const val TL_PIN_LAYER = "tl-pin-layer"
private const val TL_PIN_SEL_SRC = "tl-pin-sel-src"
private const val TL_PIN_SEL_LAYER = "tl-pin-sel-layer"

private fun lineSrcOf(mode: TimelineSegment.Mode) = "tl-line-src-${mode.name}"
private fun lineLayerOf(mode: TimelineSegment.Mode) = "tl-line-${mode.name}"

/** Visit pins: white-ringed blue dots, larger and darker when selected. */
private const val TL_PIN_BLUE = "#1A73E8"
private const val TL_PIN_SEL_BLUE = "#174EA6"

private fun addDayLayers(style: Style) {
    for (mode in TimelineSegment.Mode.entries) {
        if (style.getSource(lineSrcOf(mode)) == null) {
            style.addSource(GeoJsonSource(lineSrcOf(mode), FeatureCollection.fromFeatures(emptyList<Feature>())))
        }
        if (style.getLayer(lineLayerOf(mode)) == null) {
            val props = buildList {
                add(PropertyFactory.lineColor(timelineModeHex(mode)))
                add(PropertyFactory.lineWidth(5f))
                add(PropertyFactory.lineOpacity(0.9f))
                add(PropertyFactory.lineCap(Property.LINE_CAP_ROUND))
                add(PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND))
                if (timelineModeDashed(mode)) add(PropertyFactory.lineDasharray(arrayOf(2f, 1.5f)))
            }
            style.addLayer(LineLayer(lineLayerOf(mode), lineSrcOf(mode)).withProperties(*props.toTypedArray()))
        }
    }
    if (style.getSource(TL_PIN_SRC) == null) {
        style.addSource(GeoJsonSource(TL_PIN_SRC, FeatureCollection.fromFeatures(emptyList<Feature>())))
    }
    if (style.getLayer(TL_PIN_LAYER) == null) {
        style.addLayer(
            CircleLayer(TL_PIN_LAYER, TL_PIN_SRC).withProperties(
                PropertyFactory.circleRadius(7f),
                PropertyFactory.circleColor(TL_PIN_BLUE),
                PropertyFactory.circleStrokeWidth(2f),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
            ),
        )
    }
    if (style.getSource(TL_PIN_SEL_SRC) == null) {
        style.addSource(GeoJsonSource(TL_PIN_SEL_SRC, FeatureCollection.fromFeatures(emptyList<Feature>())))
    }
    if (style.getLayer(TL_PIN_SEL_LAYER) == null) {
        style.addLayer(
            CircleLayer(TL_PIN_SEL_LAYER, TL_PIN_SEL_SRC).withProperties(
                PropertyFactory.circleRadius(9f),
                PropertyFactory.circleColor(TL_PIN_SEL_BLUE),
                PropertyFactory.circleStrokeWidth(2.5f),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
            ),
        )
    }
}

private fun renderDay(style: Style, pins: List<TimelinePin>, lines: List<TimelineTripLine>) {
    for (mode in TimelineSegment.Mode.entries) {
        val feats = lines.filter { it.mode == mode && it.path.size >= 2 }.map { l ->
            Feature.fromGeometry(LineString.fromLngLats(l.path.map { Point.fromLngLat(it.lng, it.lat) }))
        }
        style.getSourceAs<GeoJsonSource>(lineSrcOf(mode))?.setGeoJson(FeatureCollection.fromFeatures(feats))
    }
    val (sel, rest) = pins.partition { it.selected }
    style.getSourceAs<GeoJsonSource>(TL_PIN_SRC)?.setGeoJson(
        FeatureCollection.fromFeatures(rest.map { Feature.fromGeometry(Point.fromLngLat(it.at.lng, it.at.lat)) }),
    )
    style.getSourceAs<GeoJsonSource>(TL_PIN_SEL_SRC)?.setGeoJson(
        FeatureCollection.fromFeatures(sel.map { Feature.fromGeometry(Point.fromLngLat(it.at.lng, it.at.lat)) }),
    )
}

private const val TL_EASE_MS = 700

/** The camera for [points]: a close street view for one spot, a padded fit for a spread. */
private fun cameraFor(view: MapView, points: List<LatLng>): CameraUpdate? = when (val t = TimelineCamera.targetFor(points)) {
    null -> null
    is TimelineCamera.Target.Point -> CameraUpdateFactory.newLatLngZoom(MLLatLng(t.at.lat, t.at.lng), t.zoom)
    is TimelineCamera.Target.Fit -> {
        val pad = (32 * view.resources.displayMetrics.density).toInt()
        CameraUpdateFactory.newLatLngBounds(MLLatLngBounds.from(t.north, t.east, t.south, t.west), pad, pad, pad, pad)
    }
}

private fun pointsOf(pins: List<TimelinePin>, lines: List<TimelineTripLine>): List<LatLng> =
    pins.map { it.at } + lines.flatMap { it.path }

/** Puts the camera on the day (or the one place) at once, before the style loads; false when it could not (no size yet). */
private fun placeFirstView(map: MapLibreMap, view: MapView, pins: List<TimelinePin>, lines: List<TimelineTripLine>): Boolean {
    val t = TimelineCamera.targetFor(pointsOf(pins, lines)) ?: return false
    return runCatching {
        when (t) {
            is TimelineCamera.Target.Point -> map.moveCamera(CameraUpdateFactory.newLatLngZoom(MLLatLng(t.at.lat, t.at.lng), t.zoom))
            is TimelineCamera.Target.Fit -> {
                val pad = (32 * view.resources.displayMetrics.density).toInt()
                if (view.width <= 2 * pad || view.height <= 2 * pad) return false // not laid out yet: the fit after the style loads places it
                val cp = map.getCameraForLatLngBounds(MLLatLngBounds.from(t.north, t.east, t.south, t.west), intArrayOf(pad, pad, pad, pad)) ?: return false
                map.moveCamera(CameraUpdateFactory.newCameraPosition(cp))
            }
        }
        true
    }.getOrDefault(false)
}

/** Suspends until the view is larger than twice the fit padding on both axes; the listener is removed on cancellation. */
private suspend fun MapView.awaitLaidOut() {
    val pad = (32 * resources.displayMetrics.density).toInt()
    if (width > 2 * pad && height > 2 * pad) return
    suspendCancellableCoroutine { cont ->
        val listener = object : android.view.View.OnLayoutChangeListener {
            override fun onLayoutChange(v: android.view.View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, orr: Int, ob: Int) {
                if (v.width > 2 * pad && v.height > 2 * pad) {
                    v.removeOnLayoutChangeListener(this)
                    if (cont.isActive) cont.resume(Unit)
                }
            }
        }
        addOnLayoutChangeListener(listener)
        cont.invokeOnCancellation { removeOnLayoutChangeListener(listener) }
        if (width > 2 * pad && height > 2 * pad) {
            removeOnLayoutChangeListener(listener)
            if (cont.isActive) cont.resume(Unit)
        }
    }
}

private fun fitDay(map: MapLibreMap, view: MapView, pins: List<TimelinePin>, lines: List<TimelineTripLine>) {
    val up = cameraFor(view, pointsOf(pins, lines)) ?: return
    map.easeCamera(up, TL_EASE_MS)
}

private fun focusRow(map: MapLibreMap, view: MapView, pins: List<TimelinePin>, lines: List<TimelineTripLine>, id: String?, points: List<LatLng>?) {
    val spot = points ?: pins.firstOrNull { it.id == id }?.let { listOf(it.at) }
        ?: lines.firstOrNull { it.id == id && it.path.size >= 2 }?.path
        ?: return
    val up = cameraFor(view, spot) ?: return
    map.easeCamera(up, TL_EASE_MS)
}
