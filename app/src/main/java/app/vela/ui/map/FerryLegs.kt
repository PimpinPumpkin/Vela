package app.vela.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import app.vela.core.data.FerrySteps
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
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

/** The stretches of the shown route that are on the water, drawn as a white dashed line on the route (SPEC 4.9). */
internal object FerryLegs {
    val lines = MutableStateFlow<List<List<LatLng>>>(emptyList())
}

private const val FERRY_LEG_SRC = "vela-ferry-leg-src"
private const val FERRY_LEG_LAYER = "vela-ferry-leg"

/** Works out [route]'s crossings, once per route. */
@Composable
internal fun PublishFerryLegs(route: Route?) {
    LaunchedEffect(route) { FerryLegs.lines.value = route?.let(FerrySteps::crossingLines).orEmpty() }
}

/** Draws them. Runs when the crossings or the style change, never per frame. */
@Composable
internal fun FerryLegEffect(style: Style?) {
    val lines by FerryLegs.lines.collectAsState()
    LaunchedEffect(lines, style) {
        val st = style ?: return@LaunchedEffect
        runCatching {
            val data = FeatureCollection.fromFeatures(lines.map { l -> Feature.fromGeometry(LineString.fromLngLats(l.map { Point.fromLngLat(it.lng, it.lat) })) })
            val src = st.getSourceAs<GeoJsonSource>(FERRY_LEG_SRC)
            if (src != null) src.setGeoJson(data) else if (lines.isNotEmpty()) st.addSource(GeoJsonSource(FERRY_LEG_SRC, data))
            if (lines.isEmpty() || st.getLayer(FERRY_LEG_LAYER) != null) return@LaunchedEffect
            // The route's layers come with the first data pass, which may follow this effect.
            var under: String? = null
            var tries = 0
            while (under == null && tries++ < 10) {
                under = st.layers.lastOrNull { it.id in MapLayerOrder.ROUTE_PIECES }?.id
                if (under == null) delay(300)
            }
            val layer = LineLayer(FERRY_LEG_LAYER, FERRY_LEG_SRC).withProperties(
                PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(6, 1.5f), Expression.stop(12, 3f), Expression.stop(17, 5f))),
                PropertyFactory.lineColor("#FFFFFF"),
                PropertyFactory.lineOpacity(0.85f),
                PropertyFactory.lineDasharray(arrayOf(2f, 2f)),
                PropertyFactory.lineCap(Property.LINE_CAP_BUTT),
            )
            under?.let { st.addLayerAbove(layer, it) }
        }
    }
}
