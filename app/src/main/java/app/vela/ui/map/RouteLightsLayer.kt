package app.vela.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import app.vela.core.model.LatLng
import app.vela.core.nav.RouteProjection
import app.vela.ui.place.RouteExtrasShown
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/**
 * The traffic lights of the route open in the picker, on its line (SPEC 4.9a): the same junctions
 * the picker counts, from [MIN_ZOOM] until the map's own controls take over at [MAX_ZOOM]. In a
 * drive the controls layer draws them already. Two that would touch: the one nearer the start stays.
 */
@Composable
internal fun RouteLightsPreviewEffect(style: Style?, line: List<LatLng>, driving: Boolean) {
    val shown = RouteExtrasShown.byRoute.value
    LaunchedEffect(style, line, driving, shown) {
        // A switch of the map's look ends a style at once, before this effect restarts with the new one, and any call on the old one throws.
        val st = style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        val along = if (driving || line.size < 2) null else RouteExtrasShown.lightsOf(line)
        if (along == null && st.getSource(SRC) == null) return@LaunchedEffect // nothing to draw or to clear
        val features = withContext(Dispatchers.Default) {
            val cum = if (along == null) null else RouteProjection.cumulative(line)
            along?.map { m ->
                val p = RouteProjection.pointAt(line, cum!!, m)
                Feature.fromGeometry(Point.fromLngLat(p.lng, p.lat)).apply { addNumberProperty("along", m) }
            }.orEmpty()
        }
        if (!st.isFullyLoaded) return@LaunchedEffect
        runCatching {
            if (st.getSource(SRC) == null) {
                st.addSource(GeoJsonSource(SRC))
                val layer = SymbolLayer(LAYER, SRC).apply {
                    setMinZoom(MIN_ZOOM)
                    setMaxZoom(MAX_ZOOM)
                    setProperties(
                        PropertyFactory.iconImage(SIGNAL_IMAGE),
                        PropertyFactory.iconSize(
                            Expression.interpolate(
                                Expression.linear(), Expression.zoom(),
                                Expression.stop(MIN_ZOOM, 0.7f), Expression.stop(15.5f, 0.98f), Expression.stop(19f, 1.95f),
                            ),
                        ),
                        PropertyFactory.iconPadding(2f),
                        PropertyFactory.symbolSortKey(Expression.get("along")),
                    )
                }
                st.place(layer, if (st.getLayer(MapLayerOrder.CONTROLS) != null) MapLayerOrder.Slot.Above(MapLayerOrder.CONTROLS) else MapLayerOrder.Slot.Top)
            }
            st.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(FeatureCollection.fromFeatures(features))
        }
    }
}

private const val SRC = "vela-route-lights-src"
private const val LAYER = MapLayerOrder.ROUTE_LIGHTS
private const val SIGNAL_IMAGE = "vela-signal" // the controls layer's image, added with it

/** The zoom a route through a town is read at. */
private const val MIN_ZOOM = 13.8f

/** From here the browse map draws every light in view (CONTROLS_BROWSE_SHOW_ZOOM). */
private const val MAX_ZOOM = 19f
