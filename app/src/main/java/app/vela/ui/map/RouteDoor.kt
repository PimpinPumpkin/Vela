package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/** The small rings from where a planned walk or ride ends on the street to the place itself (SPEC 4.8c). A drive has none. */
internal object RouteDoor {
    const val LAYER = MapLayerOrder.ROUTE_DOOR
    /** Nearer than this the line ends at the place; farther off a row of rings would claim a way nobody has checked. */
    private const val MIN_M = 6.0
    private const val MAX_M = 400.0
    private const val RADIUS_DP = 3.7f
    private const val RING_DP = 1.7f
    private const val SPACING_DP = 11f

    fun way(route: List<LatLng>, place: LatLng?): List<LatLng> {
        val end = route.takeIf { it.size >= 2 }?.last() ?: return emptyList()
        return if (place != null && end.distanceTo(place) in MIN_M..MAX_M) listOf(end, place) else emptyList()
    }

    fun show(style: Style, way: List<LatLng>, density: Float) {
        val data = FeatureCollection.fromFeatures(if (way.isEmpty()) emptyList() else listOf(Feature.fromGeometry(LineString.fromLngLats(way.map { Point.fromLngLat(it.lng, it.lat) }))))
        val src = style.getSource(LAYER) as? GeoJsonSource
        if (src != null) { src.setGeoJson(data); return }
        if (way.isEmpty() || style.getLayer(UNDER) == null) return
        style.addImage(LAYER, ring(density))
        style.addSource(GeoJsonSource(LAYER, data))
        style.addLayerAbove(
            SymbolLayer(LAYER, LAYER).withProperties(
                PropertyFactory.iconImage(LAYER), PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE), PropertyFactory.symbolSpacing(SPACING_DP),
                PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
            ),
            UNDER,
        )
    }

    /** The dotted line of a walk or a ride, on every loaded style. */
    private const val UNDER = "vela-route-dash"

    private fun ring(density: Float): Bitmap {
        val size = kotlin.math.ceil(2 * RADIUS_DP * density).toInt() + 2
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val m = size / 2f
        p.color = 0xFFFFFFFF.toInt(); c.drawCircle(m, m, RADIUS_DP * density, p)
        p.color = 0xFF5F6368.toInt(); c.drawCircle(m, m, (RADIUS_DP - RING_DP) * density, p)
        return bmp
    }
}

/** [place] is the trip's destination while a walk or a ride is planned, else null. */
@Composable
internal fun RouteDoorEffect(style: Style?, route: List<LatLng>, place: LatLng?) {
    val density = LocalContext.current.resources.displayMetrics.density
    LaunchedEffect(style, route, place) { style?.let { runCatching { RouteDoor.show(it, RouteDoor.way(route, place), density) } } }
}
