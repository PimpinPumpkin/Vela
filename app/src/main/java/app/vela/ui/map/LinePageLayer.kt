package app.vela.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.vela.core.model.TransitStep
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/** The run on the open line's page. A holder, not map state, like [StopLinesShown]: MapScreen takes no new parameter. */
internal object LinePageShown {
    val run = mutableStateOf<TransitStep?>(null)

    /** The share of the screen the page takes at rest (`LinePage`), and so the map below the framed line. */
    const val SHEET_REST = 0.552f
}

/** Draws the open line's run and frames it above the page (SPEC 8, A line's page). */
@Composable
internal fun LinePageEffect(map: MapLibreMap?, style: Style?, dark: Boolean) {
    val step = LinePageShown.run.value
    val density = LocalContext.current.resources.displayMetrics.density
    val portrait = LocalConfiguration.current.screenHeightDp > LocalConfiguration.current.screenWidthDp
    LaunchedEffect(step, style, dark) {
        runCatching { LinePageLayer.apply(style ?: return@LaunchedEffect, step, dark) }
            .onFailure { android.util.Log.w("VelaLinePage", "draw failed", it) }
    }
    // By the ride's ends, not its points: a way laid on the track afterwards does not move the camera again.
    val fit = remember(step) { step?.let { it.boardStop?.location.hashCode() * 31 + it.alightStop?.location.hashCode() } }
    LaunchedEffect(fit, map) {
        val run = step ?: return@LaunchedEffect
        val m = map ?: return@LaunchedEffect
        if (!portrait) return@LaunchedEffect // in landscape the page covers the map
        // From the stop one came from to the end, as Google frames it; the passed part may run off the screen.
        val pts = TripSheetWay.splitAt(TripSheetWay.coords(run), run.boardStop?.location).second
        if (pts.size < 2) return@LaunchedEffect
        val bounds = LatLngBounds.Builder().apply { pts.forEach { include(LatLng(it.lat, it.lng)) } }.build()
        val saved = m.padding // the fit replaces the padding the sheets set; it goes back when the page closes
        val side = (40 * density).toInt()
        val top = (165 * density).toInt() // under the search bar and the chips
        val bottom = (m.height * LinePageShown.SHEET_REST).toInt() + (24 * density).toInt()
        try {
            runCatching { m.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, side, top, side, bottom)) }
            kotlinx.coroutines.awaitCancellation()
        } finally {
            runCatching { m.setPadding(saved[0], saved[1], saved[2], saved[3]) }
        }
    }
}

/** The run's own source and three layers: the line in the agency's color (the passed part gray) under the route's place,
 *  the stops as dots, their names closer in. A null run takes them off. */
internal object LinePageLayer {
    private const val SRC = "vela-line-page-src"
    private const val LINE = "vela-line-page"
    private const val STOPS = "vela-line-page-stops"
    private const val NAMES = "vela-line-page-names"
    private const val PASSED = "#9AA0A6"
    private const val FALLBACK = "#4285F4" // a line whose agency sends no color

    fun apply(style: Style, step: TransitStep?, dark: Boolean) {
        val pts = step?.let { TripSheetWay.coords(it) }.orEmpty()
        if (step == null || pts.size < 2) {
            for (id in listOf(NAMES, STOPS, LINE)) runCatching { style.removeLayer(id) }
            runCatching { style.removeSource(SRC) }
            return
        }
        val color = step.line?.colorHex?.takeIf { it.startsWith("#") } ?: FALLBACK
        val (passed, ahead) = TripSheetWay.splitAt(pts, step.boardStop?.location)
        val stops = step.priorStops + listOfNotNull(step.boardStop) + step.intermediateStops + listOfNotNull(step.alightStop)
        // The passed part first, so that the way ahead lies over it.
        val fc = FeatureCollection.fromFeatures(
            listOf(passed to PASSED, ahead to color).filter { it.first.size >= 2 }.map { (way, ink) ->
                Feature.fromGeometry(LineString.fromLngLats(way.map { Point.fromLngLat(it.lng, it.lat) }))
                    .apply { addStringProperty("c", ink) }
            } + stops.mapNotNull { st ->
                st.location?.let {
                    Feature.fromGeometry(Point.fromLngLat(it.lng, it.lat)).apply {
                        addStringProperty("n", st.name)
                        addBooleanProperty("mid", st !== step.boardStop && st !== step.alightStop)
                    }
                }
            },
        )
        val ink = if (dark) "#FFFFFF" else "#202124"
        val halo = if (dark) "#202124" else "#FFFFFF"
        style.getSourceAs<GeoJsonSource>(SRC)?.let {
            it.setGeoJson(fc)
            style.getLayer(NAMES)?.setProperties(PropertyFactory.textColor(ink), PropertyFactory.textHaloColor(halo))
            return
        }
        style.addSource(GeoJsonSource(SRC, fc))
        val line = LineLayer(LINE, SRC).apply {
            setFilter(Expression.eq(Expression.geometryType(), Expression.literal("LineString")))
            setProperties(
                PropertyFactory.lineColor(Expression.toColor(Expression.get("c"))),
                PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(10f, 4f), Expression.stop(16f, 9f))),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
        }
        style.addLayerBelow(line, MapLayerOrder.ROUTE)
        val point = Expression.eq(Expression.geometryType(), Expression.literal("Point"))
        // A stop in between shows from zoom 12, the two ends always: farther out the dots would cover the line.
        fun size(value: Float) = Expression.interpolate(
            Expression.linear(), Expression.zoom(),
            Expression.stop(11f, Expression.switchCase(Expression.get("mid"), Expression.literal(0f), Expression.literal(value))),
            Expression.stop(12f, value),
        )
        style.addLayerBelow(
            CircleLayer(STOPS, SRC).apply {
                setFilter(point)
                setProperties(
                    PropertyFactory.circleRadius(size(3.4f)), PropertyFactory.circleStrokeWidth(size(0.9f)),
                    PropertyFactory.circleColor("#FFFFFF"), PropertyFactory.circleStrokeColor("#1F1F1F"),
                )
            },
            MapLayerOrder.ROUTE,
        )
        style.addLayer(
            SymbolLayer(NAMES, SRC).apply {
                setFilter(point)
                setProperties(
                    PropertyFactory.textField(Expression.get("n")),
                    PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                    PropertyFactory.textSize(12f),
                    PropertyFactory.textVariableAnchor(arrayOf(Property.TEXT_ANCHOR_LEFT, Property.TEXT_ANCHOR_RIGHT, Property.TEXT_ANCHOR_BOTTOM)),
                    PropertyFactory.textRadialOffset(0.8f),
                    PropertyFactory.textMaxWidth(10f),
                    PropertyFactory.textColor(ink),
                    PropertyFactory.textHaloColor(halo),
                    PropertyFactory.textHaloWidth(1.6f),
                )
                minZoom = 13f
            },
        )
    }
}
