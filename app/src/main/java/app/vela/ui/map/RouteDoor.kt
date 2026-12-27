package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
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

/**
 * What a planned trip shows beside its line (SPEC 4.8c): small rings from where it ends on the street to the place itself, by car too, and
 * from where one stands to the line's start; and under a drive that can be walked in [WALK_MAX_S], the walk as gray dots, its time in a bubble
 * of its own ([rememberRouteBubbles]). A tap on either asks for the walk.
 */
internal object RouteDoor {
    /** A walk short enough to stand beside a drive: its line and the seconds it takes. */
    class ShortWalk(val line: List<LatLng>, val seconds: Double)

    /** The walk beside the planned drive, null when there is none to show. The view model writes it. */
    val walk = mutableStateOf<ShortWalk?>(null)
    /** The walk's place in the list of routes: a tap on its bubble or dots asks for the walk. */
    const val WALK_INDEX = -2
    const val WALK_LAYER = MapLayerOrder.ROUTE_SHORT_WALK
    const val WALK_MAX_S = 20 * 60.0

    const val LAYER = MapLayerOrder.ROUTE_DOOR
    /** Nearer than this the line ends at the place; farther off a row of rings would claim a way nobody has checked. */
    private const val MIN_M = 6.0
    private const val MAX_M = 400.0
    private const val RADIUS_DP = 3.7f
    private const val RING_DP = 1.7f
    private const val SPACING_DP = 11f
    private const val WALK_SPACING_DP = 21f

    fun way(route: List<LatLng>, place: LatLng?): List<LatLng> {
        val end = route.takeIf { it.size >= 2 }?.last() ?: return emptyList()
        return if (place != null && end.distanceTo(place) in MIN_M..MAX_M) listOf(end, place) else emptyList()
    }

    private fun lines(ways: List<List<LatLng>>): FeatureCollection = FeatureCollection.fromFeatures(
        ways.filter { it.size >= 2 }.map { way -> Feature.fromGeometry(LineString.fromLngLats(way.map { Point.fromLngLat(it.lng, it.lat) })) },
    )

    private fun dots(layer: SymbolLayer, spacingDp: Float) = layer.withProperties(
        PropertyFactory.iconImage(layer.id), PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE), PropertyFactory.symbolSpacing(spacingDp),
        PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
    )

    /** The rings along each of [ways]. */
    fun show(style: Style, ways: List<List<LatLng>>, density: Float) {
        val data = lines(ways)
        val src = style.getSource(LAYER) as? GeoJsonSource
        if (src != null) { src.setGeoJson(data); return }
        // Over the dashed line of a walk or a ride, which every loaded style has.
        if (ways.all { it.size < 2 } || style.getLayer(UNDER) == null) return
        style.addImage(LAYER, ring(density, 0xFF5F6368.toInt()))
        style.addSource(GeoJsonSource(LAYER, data))
        style.addLayerAbove(dots(SymbolLayer(LAYER, LAYER), SPACING_DP), UNDER)
    }

    /** The gray dots of the walk beside a drive, under the car's line. */
    fun showWalk(style: Style, walk: List<LatLng>, density: Float) {
        val data = FeatureCollection.fromFeatures(lines(listOf(walk)).features().orEmpty().onEach { it.addNumberProperty(ALT_INDEX_PROP, WALK_INDEX) })
        val src = style.getSource(WALK_LAYER) as? GeoJsonSource
        if (src != null) { src.setGeoJson(data); return }
        if (walk.size < 2 || style.getLayer(MapLayerOrder.ROUTE) == null) return
        style.addImage(WALK_LAYER, ring(density, 0xFF9AA0A6.toInt(), 5.6f, 1.5f))
        style.addSource(GeoJsonSource(WALK_LAYER, data))
        style.addLayerBelow(dots(SymbolLayer(WALK_LAYER, WALK_LAYER), WALK_SPACING_DP), MapLayerOrder.ROUTE)
    }

    /** The dotted line of a walk or a ride, on every loaded style. */
    private const val UNDER = "vela-route-dash"

    private fun ring(density: Float, fill: Int, radiusDp: Float = RADIUS_DP, ringDp: Float = RING_DP): Bitmap {
        val size = kotlin.math.ceil(2 * radiusDp * density).toInt() + 2
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val m = size / 2f
        p.color = 0xFFFFFFFF.toInt(); c.drawCircle(m, m, radiusDp * density, p)
        p.color = fill; c.drawCircle(m, m, (radiusDp - ringDp) * density, p)
        return bmp
    }
}

/** [place] is the trip's destination and [from] its start while a trip is planned, else null. */
@Composable
internal fun RouteDoorEffect(style: Style?, route: List<LatLng>, place: LatLng?, from: LatLng?) {
    val density = LocalContext.current.resources.displayMetrics.density
    val walk = if (place != null) RouteDoor.walk.value?.line.orEmpty() else emptyList()
    LaunchedEffect(style, route, place, from) { style?.let { runCatching { RouteDoor.show(it, listOf(RouteDoor.way(route, place), RouteDoor.way(route.asReversed(), from)), density) } } }
    LaunchedEffect(style, walk) { style?.let { runCatching { RouteDoor.showWalk(it, walk, density) } } }
}
