package app.vela.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import app.vela.core.data.footprint.Footprint
import app.vela.core.data.footprint.HighlightKind
import app.vela.core.model.LatLng
import app.vela.ui.PlaceOutline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon

/**
 * Draws [PlaceOutline.shown] (SPEC 6.4, The open place): a building filled with an edge, an area as a
 * dotted border with no fill, a street as a blue line. One source, each feature tagged `k` = fill |
 * edge | dots | street; the layers are added with the first outline. The data is set once per place and
 * nothing runs per frame.
 */
@Composable
internal fun PlaceOutlineEffect(style: Style?, dark: Boolean) {
    val shown = PlaceOutline.shown.value
    LaunchedEffect(style, shown, dark) {
        // A switch of the map's look ends a style at once, before this effect restarts with the new one, and any call on the old one throws.
        val st = style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        if (shown == null && st.getSource(SRC) == null) return@LaunchedEffect
        val data = withContext(Dispatchers.Default) { shown?.let { features(it.outline) } ?: FeatureCollection.fromFeatures(emptyList()) }
        if (!st.isFullyLoaded) return@LaunchedEffect
        runCatching {
            if (st.getSource(SRC) == null) install(st)
            val (fill, edge) = buildingColors(dark)
            st.getLayer(FILL)?.setProperties(PropertyFactory.fillColor(fill))
            st.getLayer(EDGE)?.setProperties(PropertyFactory.lineColor(edge))
            st.getLayer(DOTS)?.setProperties(PropertyFactory.lineColor(dotsColor(dark)))
            st.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(data)
        }.onFailure { android.util.Log.w("VelaOutline", "not drawn: ${it.javaClass.simpleName}") }
    }
}

private const val SRC = "vela-outline-src"
private const val FILL = "vela-outline-fill"
private const val EDGE = "vela-outline-edge"
private const val DOTS = "vela-outline-dots"
private const val STREET_CASING = "vela-outline-street-casing"
private const val STREET = "vela-outline-street"

/** Fill and edge of the open building: a rose off every other building on the map. */
internal fun buildingColors(dark: Boolean): Pair<String, String> = if (dark) "#574755" to "#7f4d53" else "#f6dfdd" to "#f1cbca"

/** The dotted border of a park or an area. */
internal fun dotsColor(dark: Boolean): String = if (dark) "#e25142" else "#ea4335"

private fun install(style: Style) {
    style.addSource(GeoJsonSource(SRC))
    fun line(layer: LineLayer, k: String, color: String?, width: Float) = layer.apply {
        setFilter(kind(k))
        setProperties(PropertyFactory.lineWidth(width), PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND))
        if (color != null) setProperties(PropertyFactory.lineColor(color))
    }
    // The pieces of one building meet at the tile edges: an antialiased edge would draw a seam there.
    val fill = FillLayer(FILL, SRC).apply { setFilter(kind("fill")); setProperties(PropertyFactory.fillAntialias(false)) }
    style.place(fill, MapLayerOrder.placeOutline(StyleStack(style)))
    // Dots: a dash of no length with round caps, one every two widths.
    val dots = line(LineLayer(DOTS, SRC), "dots", null, 1.9f).apply { setProperties(PropertyFactory.lineDasharray(arrayOf(0.01f, 2.1f))) }
    var below = FILL
    for (l in listOf(line(LineLayer(EDGE, SRC), "edge", null, 1.5f), dots, line(LineLayer(STREET_CASING, SRC), "street", "#0d22f5", 9.2f), line(LineLayer(STREET, SRC), "street", "#2665ff", 5.4f))) {
        style.addLayerAbove(l, below)
        below = l.id
    }
}

private fun kind(k: String) = Expression.eq(Expression.get("k"), Expression.literal(k))

private fun features(fp: Footprint): FeatureCollection {
    fun points(l: List<LatLng>) = l.map { Point.fromLngLat(it.lng, it.lat) }
    fun closed(r: List<LatLng>) = if (r.size > 1 && r.first() != r.last()) r + r.first() else r
    val out = ArrayList<Feature>()
    fp.fills.forEach { piece -> out += Feature.fromGeometry(Polygon.fromLngLats(piece.map { points(closed(it)) })).apply { addStringProperty("k", "fill") } }
    if (fp.lines.isNotEmpty()) {
        val k = when (fp.kind) { HighlightKind.BUILDING -> "edge"; HighlightKind.STREET -> "street"; else -> "dots" }
        out += Feature.fromGeometry(MultiLineString.fromLngLats(fp.lines.map { points(it) })).apply { addStringProperty("k", k) }
    }
    return FeatureCollection.fromFeatures(out)
}
