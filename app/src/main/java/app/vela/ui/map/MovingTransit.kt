package app.vela.ui.map

import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.vela.core.data.transit.Transitous
import app.vela.ui.LiveVehicles
import app.vela.ui.MovingTransitLayer
import app.vela.ui.VehicleIds
import app.vela.ui.VehicleRoads
import app.vela.ui.map.transit3d.Transit3d
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.geojson.Point

/** Runs [LiveVehicles] while its layer is on, the app is on screen and no drive is going. */
@Composable
internal fun MovingTransitEffect(style: Style?, mapView: MapView, map: MapLibreMap?, navigating: Boolean, transitLines: List<Transitous.MapLine>, darkMap: Boolean) {
    val on = MovingTransitLayer.on.value && !navigating
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    Transit3d.dark = darkMap
    LaunchedEffect(mapView) { Transit3d.attach(mapView) }
    LaunchedEffect(transitLines) { VehicleRoads.routeSource = transitLines }
    LaunchedEffect(on, style, map) {
        if (!on || style == null || map == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { LiveVehicles.run(context, map, style, MapLayerOrder.MARKERS) }
    }
}

/** The picked vehicle's card. Call it after the map view in the same box: what is composed before the map is drawn under it. */
@Composable
internal fun MovingTransitCard(navigating: Boolean) {
    if (MovingTransitLayer.on.value && !navigating) LiveVehicleCardHost()
}

/** Picks the vehicle nearest the finger within 24 dp; a tap anywhere else lets the picked one go. True when a vehicle took the tap. */
internal fun tapMovingVehicle(map: MapLibreMap, at: LatLng, density: Float): Boolean {
    if (!MovingTransitLayer.on.value) return false
    val p = map.projection.toScreenLocation(at)
    val r = 24f * density
    // The 3D vehicles are tested against what they drew last.
    Transit3d.hit(p.x, p.y, r)?.let { LiveVehicles.tapVid(it); return true }
    val hit = runCatching { map.queryRenderedFeatures(RectF(p.x - r, p.y - r, p.x + r, p.y + r), *VehicleIds.TAP_LAYERS) }.getOrDefault(emptyList())
        .filter { it.hasProperty("vid") }
        .minByOrNull { f ->
            val g = f.geometry() as? Point ?: return@minByOrNull Double.MAX_VALUE
            val s = map.projection.toScreenLocation(LatLng(g.latitude(), g.longitude()))
            Math.hypot((s.x - p.x).toDouble(), (s.y - p.y).toDouble())
        }
    if (hit != null) LiveVehicles.tapFeature(hit) else LiveVehicles.clearSelection()
    return hit != null
}
