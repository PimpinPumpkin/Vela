package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.offline.OfflineMaps
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.gestures.MoveGestureDetector
import org.maplibre.android.gestures.ShoveGestureDetector
import org.maplibre.android.gestures.StandardScaleGestureDetector
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.HillshadeLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.android.style.sources.RasterDemSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.background
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import org.maplibre.android.geometry.LatLng as MLLatLng
import org.maplibre.android.geometry.LatLngBounds as MLLatLngBounds

private const val ROUTE_SRC = "vela-route-src"
// A search from a view this tall (meters, north to south) keeps its camera when enough results
// land in the visible strip, instead of flying out to frame every hit. How many is enough
// depends on what was searched (the caller says, `holdViewMinHits`): a NAME ("Safeway") needs
// one, since the place asked for is on screen; a KIND of place ("food") needs three, since one
// cafe in view is no reason to hide the ten just outside it.
private const val HOLD_VIEW_SPAN_M = 2_500.0
internal const val HOLD_VIEW_HITS_NAME = 1
internal const val HOLD_VIEW_HITS_KIND = 3
private const val ROUTE_LAYER = MapLayerOrder.ROUTE

// The active route stripe's zoom curve (and the alt routes a step thinner): 6 px was constant at
// every zoom and read THIN at nav zooms next to Google's fat stripe (user 2026-07-15). Values are
// Google-eyeballed: browse ~unchanged, street-level noticeably wider. Widened again at street zoom
// with the roads (2026-10-03): at the old 11-17 px it sat inside a real-width street like a pencil line.
private fun routeWidth(f: Double = routeLineScale()): Expression = realWidthCurve(ROUTE_BASE_STOPS, ROUTE_REAL_M, ROUTE_CAP_DP, scale = f)
private val ROUTE_BASE_STOPS = floatArrayOf(10f, 7f, 14f, 11.2f, 15f, 11.5f, 16f, 11f, 17.5f, 17f, 18.5f, 20.4f)
// The stripe in meters from street zoom in (2026-10-03, "the blue line is thinner than the road"):
// at the old pixel curve it was half a real-width arterial at nav zoom. 8.5 m (10 m until the owner
// asked for 15% narrower, same day) sits inside a two-lane street or one carriageway of a divided
// road with a little road showing each side, as Google's does. From z16 up every stop is 0.85 of the
// old one; up to z14 (where the route picker shows a whole trip) the old widths stand, since the
// line is pixels there, not meters, and narrowing it only made the picker's lines read thin.
private const val ROUTE_REAL_M = 8.5
private const val ROUTE_CAP_DP = 32.0
/** Settings > Navigation > Route line thickness ([app.vela.ui.RouteLineWidth]): every route width
 *  curve, the outline, the alternates and the turn arrows included, is multiplied by it at every zoom. */
private fun routeLineScale(): Double = app.vela.ui.RouteLineWidth.factor()
// Alternates draw nearly as wide as the selected route (2026-10-01, discussion #639): at the old
// 4 to 8 px they were no wider than the streets under them at city zooms and read as roads.
private fun altRouteWidth(f: Double = routeLineScale()): Expression = realWidthCurve(ALT_BASE_STOPS, ALT_REAL_M, ALT_CAP_DP, scale = f)
private val ALT_BASE_STOPS = floatArrayOf(10f, 6.3f, 14f, 9.8f, 15f, 10.2f, 16f, 10.2f, 17.5f, 15.3f, 18.5f, 18.7f)
private const val ALT_REAL_M = 7.65
private const val ALT_CAP_DP = 30.0
// The alternate's outline sits INSIDE its width (the gap is the width less both edges), so an
// alternate with its outline is never wider than the selected route (discussion #639).
private fun altRouteEdgeWidth(f: Double = routeLineScale()): Expression = Expression.interpolate(
    Expression.linear(), Expression.zoom(),
    Expression.stop(10, 1f * f.toFloat()), Expression.stop(14, 1.5f * f.toFloat()), Expression.stop(16, 2f * f.toFloat()),
)
private fun altRouteEdgeGap(f: Double = routeLineScale()): Expression = realWidthCurve(ALT_BASE_STOPS, ALT_REAL_M, ALT_CAP_DP, scale = f) { z ->
    // the edge's own width each side: 1 dp at z10, 1.5 at z14, 2 from z16 (altRouteEdgeWidth)
    2 * when { z <= 10 -> 1.0; z <= 14 -> 1.0 + (z - 10) / 8; z <= 16 -> 1.5 + (z - 14) / 4; else -> 2.0 }
}
// A second line on the SAME route source, drawn dashed (Google-style for walking/biking).
// Two layers + visibility toggle, because MapLibre's line-dasharray DISABLES line-gradient —
// so the solid driving line (traffic gradient) and the dashed foot/bike line can't share one.
private const val ROUTE_DASH_LAYER = "vela-route-dash"
private const val ROUTE_DOT_IMG = "vela-route-dot"
private const val ROUTE_DOT_SRC = "vela-route-dot-src"
// The dots already walked or ridden past, gray, drawn over their blue ones (grayPassedDots).
private const val ROUTE_DASH_PAST_LAYER = "vela-route-dash-past"
private const val ROUTE_DOT_PAST_IMG = "vela-route-dot-past"
private const val ROUTE_DOT_PAST_SRC = "vela-route-dot-past-src"
// Target center-to-center dot spacing in MapLibre's density-independent px (dp) — the unit
// getMetersPerPixelAtLatitude works in. ~17dp = a ~10dp dot + a ~7dp gap, Google's dense chain.
// Held constant at EVERY zoom by regenerating the dot POINTS ourselves (see regenRouteDots).
private const val ROUTE_DOT_SPACING_PX = 17.0
// The AHEAD half of the nav route. During nav the driven/ahead cut is a GEOMETRY split, not a
// gradient stop: MapLibre rasterizes line-gradient into a 256×1 LINEAR-filtered texture, so a
// "hard" step() cut renders as a gray→blue fade of routeLength/256 meters (~39 m on a 10 km
// route — the "gradient appears if we zoom in" bug) with the center quantized to the nearest
// texel. Geometry is pixel-exact at any zoom/length: ROUTE_LAYER shows the full line in
// traversed gray underneath; this layer draws the REMAINING suffix from the puck forward
// (frame-ticker-updated, traffic spans remapped onto the suffix).
private const val ROUTE_AHEAD_SRC = "vela-route-ahead-src"
private const val ROUTE_AHEAD_LAYER = "vela-route-ahead"
// AUDIT FIX 9 (2026-07-15): the ahead line is split again into a short leading WINDOW (re-uploaded
// every ~150 ms as the puck moves) and a far TAIL (uploaded once per few km) - re-tessellating the
// whole remaining route each tick burned frame budget for the entire drive, even during the
// overview flight. Same paint on both layers; the seam point is computed identically on each side.
private const val ROUTE_TAIL_SRC = "vela-route-tail-src"
private const val ROUTE_TAIL_LAYER = "vela-route-tail"
private const val NAV_WINDOW_M = 3000.0   // leading window length
private const val NAV_WINDOW_SLACK_M = 500.0 // re-anchor when the puck gets this close to the seam
// The CUT piece (see the nav ticker): a short overlay on top of the ahead line whose line-gradient
// paints traversed-gray up to the arrow and route color past it. Its geometry moves every
// NAV_CUT_M - NAV_CUT_SLACK_M meters; only its PAINT changes per frame.
private const val ROUTE_CUT_SRC = "vela-route-cut-src"
private const val ROUTE_CUT_LAYER = "vela-route-cut"
// Each moving route piece (cut, ahead window, far tail) has a SECOND copy. A source's new geometry
// reaches the screen a frame or more after setGeoJson (worker tiling), while a paint change lands on
// the next frame, so re-anchoring one layer in place painted the new gradient over the OLD geometry
// for a frame or two: the driven route flashed back in and the traffic colors jumped along the line
// (user 2026-10-02). A re-anchor now uploads into the hidden copy with its own gradient and swaps
// opacities once the copy's tiles hold the new geometry (`ROUTE_GEN_PROP` tags each upload).
private const val ROUTE_CUT_SRC_B = "vela-route-cut-b-src"
private const val ROUTE_CUT_LAYER_B = "vela-route-cut-b"
private const val ROUTE_AHEAD_SRC_B = "vela-route-ahead-b-src"
private const val ROUTE_AHEAD_LAYER_B = "vela-route-ahead-b"
private const val ROUTE_TAIL_SRC_B = "vela-route-tail-b-src"
private const val ROUTE_TAIL_LAYER_B = "vela-route-tail-b"
private const val ROUTE_GEN_PROP = "g"
// The route preview draws each traffic stretch as its own line over the route: the line-gradient
// is baked into 256 texels over the WHOLE route, about 120 m each on a 30 km trip, so a short jam
// at the start got one or two texels and was easy to miss on the overview (user 2026-10-02).
private const val ROUTE_TRAFFIC_SRC = "vela-route-traffic-src"
private const val ROUTE_TRAFFIC_LAYER = "vela-route-traffic"
// A pending copy is drawn at this opacity: at 0 MapLibre skips the layer and never tiles its source.
private const val ROUTE_PENDING_OPACITY = 0.004f
private const val ROUTE_PENDING_MAX_PASSES = 40
// A pending cut piece shorter than this on screen (dp) is shown without waiting for its tiles.
// The tiler drops a line under 0.375 px of its tile (0.75 dp at most on screen), so the tiles of
// a piece that small never report, and a few dp under the arrow cannot be seen to flash.
private const val ROUTE_PENDING_MIN_DP = 4.0
// Camera-idle work while the camera keeps moving: at most once a second, plus once this long
// after the last idle event (see the idle listener).
// The 3D puck overlay waits this long after a gesture's last camera move before it replaces the
// map's own symbol (see the detached branch of the nav ticker).
private const val PUCK_GESTURE_SETTLE_MS = 180L
/** Two fingers moving together count as a pan past this much travel with no tilt or pinch begun. */
private const val TWO_FINGER_PAN_DP = 44f
/** A two-finger tilt on the browse map that ends below this is dropped, not kept. */
private const val BROWSE_TILT_KEEP_MIN_DEG = 8.0
/** A turn of the browse map that ends within this of north is dropped the same way. */
private const val BROWSE_TURN_KEEP_MIN_DEG = 12.0
/** Twist before a two-finger turn begins: MapLibre's own value, and the one while a pinch that
 *  started first is under way. A hand's pinch twists some, and at 3 that turned the map. */
private const val TURN_START_DEG = 3f
private const val TURN_START_PINCHING_DEG = 15f
/** With "Keep north up" on, a resting camera turned more than this from north is put back. */
private const val NORTH_LOCK_SLACK_DEG = 0.05

/** How far [bearing] is from north, either way, in degrees (0 to 180). */
private fun bearingOffNorth(bearing: Double): Double {
    val b = bearing.mod(360.0)
    return minOf(b, 360.0 - b)
}
/**
 * The steepest tilt the drive camera takes at a zoom the user pinched to: all of [full] from
 * [NAV_TILT_FULL_ZOOM] in, flat from [NAV_TILT_FLAT_ZOOM] out, a straight line between. A view
 * tilted 55 degrees at city-wide zoom reaches to the horizon and loads the tiles for all of it:
 * on a Pixel 4a in San Francisco, eight zoom sweeps between z16.7 and z10.6 in a drive drew
 * 4,195 frames tilted (16 stalls over 250 ms, the longest 943 ms) and 5,728 flat (2 stalls).
 * Without "Zoom to the next turn" the camera's own zoom never goes below 15.5
 * (NavFraming.ZOOM_FLOOR), so only a pinch meets this; with it, the zoom to a far turn meets it
 * too (NavFraming.tiltAt).
 */
internal fun navTiltCap(zoom: Double, full: Double = 55.0): Double =
    full * ((zoom - NAV_TILT_FLAT_ZOOM) / (NAV_TILT_FULL_ZOOM - NAV_TILT_FLAT_ZOOM)).coerceIn(0.0, 1.0)
internal const val NAV_TILT_FULL_ZOOM = 15.0
internal const val NAV_TILT_FLAT_ZOOM = 12.5
private const val TILE_LOD_PITCH_DEG = 30.0
private const val TILE_LOD_RADIUS = 1.0
private const val TILE_LOD_SCALE = 6.0
/** The browse zooms (dials, SPEC 11.5), each held to 12 to 18: the launch fly-to, Re-center with
 *  nothing open and a fly to a place with its sheet up (~1000 ft); a fly to a target with no sheet
 *  up; Re-center with a sheet or side panel up. */
private fun browseZoom() = app.vela.ui.AppTune.value("browseZoom", 15.5).coerceIn(12.0, 18.0)
private fun browseZoomWide() = app.vela.ui.AppTune.value("browseZoomWide", 14.5).coerceIn(12.0, 18.0)
private fun browseZoomFocus() = app.vela.ui.AppTune.value("browseZoomFocus", 16.5).coerceIn(12.0, 18.0)
private const val IDLE_WORK_GAP_MS = 1000L
/** In a drive the house-number box only moves below this speed (10 mph). */
private const val HOUSE_NUMBER_NAV_MAX_MPS = 4.5f
private const val IDLE_WORK_TRAIL_MS = 250L
private const val NAV_CUT_M = 400.0       // cut piece length: 256 gradient texels over 400 m = 1.6 m each
private const val NAV_CUT_SOFT = 0.6f / 256f // the cut's ramp, half its width: a little over a texel in all (routeGradient)
private const val NAV_CUT_SLACK_M = 100.0 // slide the piece forward when the arrow gets this close to its end
private const val NAV_CUT_BACK_M = 20.0   // the piece starts this far behind the arrow when it slides
private const val NAV_CUT_HIDE_M = 12.0   // the ahead line goes gray up to here past the piece start (one texel of its own
                                          // gradient, so its soft edge lies entirely under the piece's gray)
// Traversed-route gray, per theme — dimmer than and distinct from the alternates' #9AA0A6 so
// the driven tail doesn't read as another tappable route.
private const val TRAVERSED_LIGHT = "#B9BDC2"
private const val TRAVERSED_DARK = "#54585C"
private const val TRAVERSED_AMOLED = "#26282B"
private const val ALT_ROUTE_SRC = "vela-alt-route-src"
private const val ALT_ROUTE_LAYER = MapLayerOrder.ALT_ROUTE
private const val ALT_ROUTE_EDGE_LAYER = "vela-alt-route-edge" // a darker outline on both sides of an alternate

// Transit itinerary preview (issue #233): the expanded chooser row's legs drawn on the map.
private const val TRANSIT_PREV_SRC = "vela-transit-prev-src"
private const val TRANSIT_PREV_WALK_LAYER = "vela-transit-prev-walk"
private const val TRANSIT_PREV_RIDE_LAYER = "vela-transit-prev-ride"
private const val TRANSIT_PREV_STOPS_LAYER = "vela-transit-prev-stops"
private const val TRANSIT_PREV_FALLBACK_COLOR = "#4285F4" // rides whose agency sends no line color
private const val TRANSIT_PREV_BIKE_SHARE_COLOR = "#007B8B" // a bike-share leg: the stations' badge teal (BikeShareMapLayer)
private const val TRANSIT_PREV_WALK_COLOR = "#7C8A99" // dotted walk links, legible on both themes
private const val ALT_INDEX_PROP = "vela-alt-index"
private const val ROUTE_BUBBLE_SRC = "vela-route-bubble-src"
private const val ROUTE_BUBBLE_LAYER = "vela-route-bubbles"
private const val ROUTE_BUBBLE_SEL_IMG = "vela-rb-sel"
private const val ROUTE_BUBBLE_ALT_IMG = "vela-rb-alt"

/** A route's travel-time bubble on the map (the Google-style chooser experiment): [index] is the
 *  route's position in the chooser list, [at] a point on that route where it runs apart from the
 *  others, [selected] draws it filled in the route color. Tapping one selects that route. */
data class RouteBubble(
    val index: Int,
    val at: LatLng,
    val label: String,
    val selected: Boolean,
    /** A second line under the time (distance, or how much longer than the fastest); shown while
     *  the alternates list is open, so the map carries the same detail the rows do. */
    val sub: String? = null,
)
private const val MARKERS_SRC = "vela-markers-src"
private const val MARKERS_LAYER = MapLayerOrder.MARKERS
// Collapsed search results: the same source drawn as small red dots UNDER the pins. The pin layer
// collides (best rank wins the slot); a result whose pin is culled still shows as its dot, which
// "expands" into the pin as you zoom in - Google's dense-results behavior.
private const val MARKERS_DOTS_LAYER = "vela-markers-dots"
private const val PIN_IMG = "vela-pin"
// The saved parking spot: one teal "P" pin, tappable (opens the parked-car sheet).
private const val PARKING_SRC = "vela-parking-src"
private const val PARKING_LAYER = "vela-parking"
private const val PARKING_IMG = "vela-parking-img"
private const val SAVED_SRC = "vela-saved-src"
private const val SAVED_LAYER = "vela-saved"
private const val SAVED_INDEX_PROP = "savedIdx"
private const val SAVED_ICON_PROP = "savedIcon"
private const val SAVED_PIN_SCALE = 1.35f
/** Saved pins draw at every zoom (issue #791): the full pin from this zoom, under half of it by
 *  the far zoom, so a far-out map still says where you have places. */
private const val SAVED_PIN_FULL_ZOOM = 8f
/** The place's name draws under its saved pin from this zoom (issue #823). */
private const val SAVED_LABEL_ZOOM = 14f
private const val SAVED_PIN_FAR_ZOOM = 3f
private const val SAVED_PIN_FAR_SCALE = 0.45f

/** The saved pin's size by zoom, [sc] the UI scale. */
private fun savedPinSize(sc: Float): Expression = Expression.interpolate(
    Expression.linear(), Expression.zoom(),
    Expression.stop(SAVED_PIN_FAR_ZOOM, SAVED_PIN_SCALE * SAVED_PIN_FAR_SCALE * sc),
    Expression.stop(SAVED_PIN_FULL_ZOOM, SAVED_PIN_SCALE * sc),
)
// Street View pose: the open pano's position + live view direction (a rotating cone, pegman-style),
// shown while the half-screen pano viewer is up so the map underneath says where you're looking.
private const val SV_SRC = "vela-sv-src"
private const val SV_LAYER = "vela-sv"
private const val SV_IMG = "vela-sv-img"
private const val MARKER_INDEX_PROP = "vela-marker-index"
// Ambient Google POIs — small category dots (reusing PoiIcons' `vela-poi-<group>` images), the
// "Google for the businesses" layer that replaces the OSM business POIs on the bare browse map.
private const val AMBIENT_SRC = "vela-ambient-src"
private const val LOCAL_BASEMAP_SRC = app.vela.offline.OfflineStyleJson.LOCAL_SRC // the installed offline basemap archive, see withLocalBasemap

/** The id of the basemap vector source on [style]: OpenFreeMap's "openmaptiles" online, the local
 *  archive's id when an installed region drives the map. Every helper that reads or extends the
 *  basemap (theme, hillshade, house numbers, contrast layers, satellite roads, the road-name
 *  dictionary) goes through this, so the offline map gets the same dressing as the online one. */
private fun basemapSrc(style: StyleLayers): String? = when {
    style.getSource("openmaptiles") != null -> "openmaptiles"
    style.getSource(LOCAL_BASEMAP_SRC) != null -> LOCAL_BASEMAP_SRC
    else -> null
}
private fun basemapSrc(style: Style): String? = basemapSrc(StyleHost(style))

private val localBasemapLayerIds = HashSet<String>() // the JSON layers re-pointed at it, re-attached after load
private const val AMBIENT_LAYER = MapLayerOrder.AMBIENT
private const val AMBIENT_DOT_LAYER = MapLayerOrder.AMBIENT_DOTS
// Fraction of viewport grid-sample points that must sit on an OSM building for the (redundant) MS
// footprint overlay to be HIDDEN. We measure AREA coverage, not feature COUNT: OSM building tiles are
// generalized, so a dense block (Manhattan) merges into 2-3 giant polygons - a feature count read that
// as "sparse" (<4) and drew MS right over downtown NYC at 500ft (user 2026-07-17). A merged block-blob
// still covers every sample point under it, so coverage is robust to generalization. Low bar because
// the gate is global (all-or-nothing): if OSM covers even a chunk of the view, hide the overlay rather
// than let its footprints peek through the redundant MS ones. A true gap reads ~0 and keeps its fill.
private const val OSM_COVER_FRAC = 0.18f
// 3D buildings rise once the map is tilted past ON and drop below OFF (degrees), fading over FADE.
private const val B3D_TILT_ON = 20.0
private const val B3D_TILT_OFF = 12.0
private const val B3D_FADE_MS = 350L
// The style light for extrusions. 0 draws every face in the palette color (no wall reads as a
// wall); at 0.25 a roof stays within ~1% of the palette on the dark map and ~3% under it on the
// light one, and walls facing away from the light draw up to 25% darker.
private const val B3D_LIGHT = 0.25f
private const val NAV_OVL_FIRST_MS = 2500L // the first verdict of a drive, after the start cut has drawn
private const val NAV_OVL_TICK_MS = 4000L // then how often the drive asks (a no-op inside one cell)

private const val CONTROLS_SRC = "vela-controls-src" // OSM traffic lights + stop signs drawn at high zoom
private const val CONTROLS_LAYER = MapLayerOrder.CONTROLS
private const val CONTROLS_CLAIM_LAYER = MapLayerOrder.CONTROLS_CLAIM // invisible collision box over the labels
private const val SIGNAL_IMG = "vela-signal"
private const val STOP_IMG = "vela-stop"
private const val RAILX_IMG = "vela-railx" // railway level crossing (static OSM road aid, 2026-08-08)
private const val HUMP_IMG = "vela-hump" // speed hump/bump/table/cushion (same aid family)
private const val SPEEDCAM_SRC = "vela-speedcam-src" // fixed radar cameras (OSM), opt-in layer
private const val SPEEDCAM_LAYER = "vela-speedcam"
private const val SPEEDCAM_IMG = "vela-speedcam-badge"
private const val WAZE_JAMS_SRC = "vela-waze-jams-src"
private const val WAZE_JAMS_CASING_LAYER = "vela-waze-jams-casing"
private const val WAZE_JAMS_LAYER = "vela-waze-jams"
private const val WAZE_POLICE_SRC = "vela-waze-police-src" // live police & incident reports from Waze
private const val WAZE_DOTS_LAYER = "vela-waze-dots"
private const val WAZE_POLICE_LAYER = "vela-waze-police"
private const val WAZE_POLICE_CLUSTER_M = 45.0
private const val WAZE_POLICE_IMG = "vela-waze-police-badge"
private const val WAZE_ACCIDENT_IMG = "vela-waze-accident-badge"
private const val WAZE_HAZARD_IMG = "vela-waze-hazard-badge"
private const val WAZE_POTHOLE_IMG = "vela-waze-pothole-badge"
private const val WAZE_CLOSURE_IMG = "vela-waze-closure-badge"
private const val WAZE_JAM_IMG = "vela-waze-jam-badge"
private const val WAZE_DOT_POLICE_IMG = "vela-waze-dot-police"
private const val WAZE_DOT_RED_IMG = "vela-waze-dot-red"
private const val WAZE_DOT_HAZARD_IMG = "vela-waze-dot-hazard"
private const val WAZE_DOT_CLOSURE_IMG = "vela-waze-dot-closure"
private const val WAZE_POLICE_INDEX_PROP = "vela-police-idx"
private const val FLOCK_SRC = "vela-flock-src" // ALPR/Flock cameras (DeFlock/OSM) drawn at high zoom
private const val FLOCK_LAYER = MapLayerOrder.FLOCK
// Below street zoom the per-head nodes of one install merge to a single badge (Flock corners
// typically mount 2-4 single-direction heads); the raw per-camera layer + cones take over at
// FLOCK_DETAIL_ZOOM where the facing data is actually legible.
private const val FLOCK_CLUSTER_SRC = "vela-flock-cluster-src"
private const val FLOCK_CLUSTER_LAYER = "vela-flock-cluster"
private const val FLOCK_DETAIL_ZOOM = 16f
private const val FLOCK_CLUSTER_M = 40.0
private const val FLOCK_IMG = "vela-flock-cam"
private const val FLOCK_DIR_LAYER = "vela-flock-dir" // facing cone under the badge (dir-tagged nodes)
private const val FLOCK_DIR_IMG = "vela-flock-cone"
private const val FLOCK_DIR_PROP = "dir"
private const val FLOCK_COUNT_PROP = "cams" // heads on one corner (the badge shows no count: zoom in for each head's cone)
// A plate camera is usually mounted on a signal mast, so its badge sat squarely on the stoplight
// icon (user 2026-09-23). Badges with a drawn control this close are nudged up and to the right in
// SCREEN pixels, which keeps the two apart at every zoom; the cones stay on the real point.
private const val FLOCK_NUDGE_PROP = "nudge"
private const val FLOCK_NUDGE_M = 25.0
private const val CONTROL_NUDGE_PROP = "cnudge"
/** Browse map: lights, stop signs, crossings and humps from here (scale bar ~50 ft on a 4a). */
private const val CONTROLS_BROWSE_SHOW_ZOOM = 19.0f
private const val TRANSIT_STOPS_SRC = "vela-transit-stops-src" // canonical GTFS stops (Transitous)
private const val TRANSIT_STOPS_LAYER = MapLayerOrder.TRANSIT_STOPS
private const val TRANSIT_STOP_IMG = "vela-transit-stop"
private const val TRANSIT_STOP_INDEX_PROP = "vela_transit_stop_index"
// Rail and subway stations from the basemap's poi layer (issue #999), below street zoom.
private const val OSM_STATIONS_LAYER = "vela-osm-stations"
private var lastOsmStationsKey: List<Boolean>? = null
private const val AMBIENT_INDEX_PROP = "vela-ambient-index"
private const val ACCURACY_SRC = "vela-me-accuracy-src"
private const val ACCURACY_LAYER = "vela-me-accuracy"
// Only a genuinely vague fix earns the halo: coarse-permission and network fixes report hundreds to
// thousands of meters; normal GPS (3-30 m) stays a plain dot.
private const val ACCURACY_HALO_MIN_M = 100f
private const val ME_SRC = "vela-me-src"
private const val ME_LAYER = "vela-me"
private const val ME_ARROW_LAYER = "vela-me-arrow"
private const val ME_ARROW_IMG = "vela-arrow"
private const val NAV_PUCK_IMG = "vela-nav-puck"
private const val PREVIEW_SRC = "vela-preview-src"
private const val PREVIEW_LAYER = "vela-preview"
/** Camera-bearing damping (issue #251). Heavy while the camera is essentially tracking a straight
 *  road, so digitization wiggle does not rotate the map; quick once the error is turn-sized. */
private const val NAV_IDLE_TICK_MS = 120L
// Standing still (under 0.5 m/s), the free-drive camera ignores target moves smaller than this.
private const val FOLLOW_STILL_DEADBAND_M = 2.0
/** The free-drive follow turns heading-up once its speed, averaged over this many seconds, passes
 *  [FREE_HEADING_UP_MPS]: sustained riding or driving, not one noisy fix on foot. */
private const val FREE_HEADING_UP_TAU_S = 4.0
/** The follow's glide in from a pan is over once the camera is this close to the fix. */
private const val SEEK_DONE_M = 3.0
/** The gap between the fix and the eased camera fades out over this when the dot switches between
 *  them; a gap wider than DOT_HANDOFF_MAX_M is a jump and is not carried. */
private const val DOT_HANDOFF_TAU_S = 0.25f
/** Seconds over which the no-route dot slides onto a road and back off it (RoadSnap, #803). */
private const val SNAP_EASE_S = 0.6f
private const val DOT_HANDOFF_MAX_M = 30.0
private const val FREE_HEADING_UP_MPS = 3.0
private const val BROWSE_IDLE_FRAMES = 30 // settled frames before the free-drive follow loop slows down
private const val BROWSE_IDLE_TICK_MS = 200L // its pace while settled // the nav loop's pace while parked and settled (issue #605)
// SPEC 4.7a: the opening tilt after the start cut. 3 s held the 4a's worst second at 29-36 fps
// (0.55 s: one 5-9 fps second as the horizon's tiles all arrived together).
private const val NAV_START_TILT_TAU_S = 3.0
/** How often the live route overview refits to the road still ahead. */
private const val OVERVIEW_REFIT_MS = 4_000
// Layers hidden while the nav overview shows (by id prefix): places, minor road and path names,
// house numbers, one-way arrows, controls, cameras, transit stops, nav callouts, 3D buildings.
private val OVERVIEW_HIDE_PREFIXES = listOf(
    "vela-places", "vela-ambient", "poi_", "vela-addr-", "vela-housenumber",
    "highway-name-minor", "highway-name-path", "road_one_way_arrow", "label_other", "label_village",
    "vela-controls", "vela-flock", "vela-speedcam", "vela-waze-police", "vela-transit-stops", "vela-nav-",
    "building-3d", "vela-ovl-",
)
// The veil over a camera cut: how opaque it starts and how long it takes to fade off.
private const val CUT_VEIL_ALPHA = 0.85f
private const val CUT_FADE_MS = 320
// Re-attaching the follow camera from more than this many zoom levels out cuts instead of flying.
private const val CUT_BACK_ZOOM_GAP = 1.5
private const val CAM_BRG_TAU_STILL = 1.6
// A detached nav camera counts as moving for this long after its last change (the turn declutter).
private const val DETACHED_MOVING_MS = 250L
private const val CAM_BRG_TAU_TURN = 0.35
/** Error at which the damping is fully in "this is a real turn" mode. Well above the few degrees
 *  of geometry noise, well below a junction turn. */
private const val CAM_BRG_TURN_DEG = 25.0
/** An error this big is a turn, not geometry noise (2 to 7 degrees): the turn's constant then holds... */
private const val CAM_BRG_LATCH_DEG = 12.0
/** ...until the camera is this close to its target. */
private const val CAM_BRG_SETTLED_DEG = 3.0
/**
 * The zoom house numbers start appearing at, shared by the basemap `vela-housenumber` layer and the
 * streamed `vela-addr-*` overlay so the two can never disagree (they draw the same addresses from
 * different sources; a mismatch shows one set of numbers arriving before the other).
 *
 * Was a hard 19 (the ~50 ft scale-bar view). Issue #257: people zoomed in on a residential street,
 * saw street names but no numbers, and reasonably concluded Vela had no house numbers at all - the
 * feature was one zoom step past where they stopped. 18.3 is close enough that a block does not
 * carpet itself (17.5 did exactly that, user 2026-07-13) while being reachable by an ordinary
 * zoom-in, and [houseNumberFade] brings them in over the last stretch instead of popping them on.
 */
/** The house-number zoom gate is a SETTING now (issue #329, `HouseNumbers`); read at style-apply
 *  time, and the level rides `styleKey` so a change reloads the style like a theme flip. */
private fun houseNumberMinZoom(): Float = app.vela.ui.HouseNumbers.minZoom()

/**
 * A vector source for an overlay archive. A downloaded file (`pmtiles://file://`) goes to MapLibre
 * as it is; a streamed one (`pmtiles://https://`) is served tile by tile through Vela's own reader
 * (`StreamedPmtiles`), since MapLibre 13's PMTiles path fails a streamed archive's metadata and the
 * source then draws nothing. Null when the archive's header could not be read.
 */
private fun overlaySource(srcId: String, uri: String): VectorSource? =
    if (app.vela.offline.StreamedPmtiles.serves(uri)) app.vela.offline.StreamedPmtiles.tileSet(uri)?.let { VectorSource(srcId, it) }
    else VectorSource(srcId, uri)

/** Reads the headers of the streamed archives among [uris] off the main thread, so [overlaySource] answers from memory. */
private suspend fun prefetchStreamed(uris: List<String>) {
    val streamed = uris.filter { app.vela.offline.StreamedPmtiles.serves(it) }
    if (streamed.isEmpty()) return
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { streamed.forEach { runCatching { app.vela.offline.StreamedPmtiles.tileSet(it) } } }
}

/**
 * House numbers only AROUND THE SCREEN (issue #655, 2026-10-04). The basemap's tiles stop at z14,
 * so past that one tile holds a whole neighborhood's numbers and every one of them is drawn each
 * frame, on screen or not: in a dense residential part of Montreal at z19 the 4a panned at 33 fps,
 * 60 with the layer hidden (skipping collision made no difference; it is the drawing). The layer's
 * filter is a box one screen wider than the view on every side, moved when the settled view comes
 * within a quarter screen of its edge or has shrunk to under a fifth of it. A filter change re-lays
 * the layer on a worker, so this runs from the throttled idle work, never per frame.
 *
 * Not while the layer is hidden (an address overlay draws the numbers instead, the nav overview, a
 * turn): MapLibre re-lays out every basemap tile for a filter change on a hidden layer too. Whoever
 * shows the layer again calls this in the same frame, or the next idle work does.
 */
private fun restrictHouseNumbers(map: MapLibreMap, view: MLLatLngBounds, applied: Array<Any?>) {
    val style = map.style ?: return
    val layer = style.getLayer("vela-housenumber") as? SymbolLayer ?: return
    if (layer.visibility.value == Property.NONE) return
    if (map.cameraPosition.zoom < houseNumberMinZoom() - 0.7) return
    val h = view.latitudeNorth - view.latitudeSouth
    val w = view.longitudeEast - view.longitudeWest
    if (h <= 0 || w <= 0) return
    val have = (applied[1] as? DoubleArray).takeIf { applied[0] === style } // [s, w, n, e]
    if (have != null) {
        val inside = view.latitudeSouth - h * 0.25 >= have[0] && view.longitudeWest - w * 0.25 >= have[1] &&
            view.latitudeNorth + h * 0.25 <= have[2] && view.longitudeEast + w * 0.25 <= have[3]
        if (inside && (have[2] - have[0]) <= h * 15) return
    }
    val box = doubleArrayOf(view.latitudeSouth - h, view.longitudeWest - w, view.latitudeNorth + h, view.longitudeEast + w)
    val ring = listOf(
        Point.fromLngLat(box[1], box[0]), Point.fromLngLat(box[3], box[0]), Point.fromLngLat(box[3], box[2]),
        Point.fromLngLat(box[1], box[2]), Point.fromLngLat(box[1], box[0]),
    )
    runCatching { layer.setFilter(Expression.within(org.maplibre.geojson.Polygon.fromLngLats(listOf(ring)))) }
        .onSuccess { applied[0] = style; applied[1] = box }
}

/** Numbers fade in across [houseNumberMinZoom()]..+0.6, so they arrive as you zoom rather than
 *  appearing all at once - the density change at street zoom is abrupt enough without a pop. */
private fun houseNumberFade(): Expression = Expression.interpolate(
    Expression.linear(), Expression.zoom(),
    Expression.stop(houseNumberMinZoom(), 0f),
    Expression.stop(houseNumberMinZoom() + 0.6f, 1f),
)

private const val DEM_SRC = "vela-dem"
private const val HILLSHADE_LAYER = MapLayerOrder.HILLSHADE
// Keyless open elevation tiles (AWS Open Data, terrarium-encoded) — no key, and
// no CORS to worry about on native. Gives Google-style terrain relief.
private const val TERRARIUM_TILES = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png"

/** Before the nav puck engages, the map turns with the GPS course at or above this speed (m/s). */
private const val PRE_ENGAGE_COURSE_MPS = 2.0f
private const val TRAFFIC_SRC = "vela-traffic-src"
private const val STOPNUM_SRC = "vela-stopnums-src"
private const val STOPNUM_LAYER = "vela-stopnums"
private const val TRAFFIC_LAYER = MapLayerOrder.TRAFFIC
// Rail-highlight layer (train + subway/tram), drawn over the basemap's own transportation lines.
private const val TRANSIT_LAYER = "vela-transit"
private const val TRANSIT_RAIL = "#7E57C2"   // heavy rail — purple
private const val TRANSIT_SUBWAY = "#12B5A5" // subway / light rail / tram — teal

/** A tappable search-result pin on the map. [prominence] (0 = unknown/low) drives the ambient dot's
 *  size + keep-distance so anchor stores read bigger and show from farther, Google-style. */
data class MapMarker(
    val name: String, val location: LatLng, val category: String? = null, val prominence: Double = 0.0, val rating: Double? = null,
    val fuelPrice: String? = null, val houseNumber: String? = null, val drawn: Boolean = true,
    /** An area result's own framing zoom (`Place.areaZoom`, issue #752); null for a place. */
    val areaZoom: Double? = null,
    /** Google's language-independent type (`Place.placeType`), which picks the icon first. */
    val placeType: String? = null,
)

/** What the results fit keys on: the markers without their fuel prices, which can land after
 *  the results do (UK prices, SPEC 5.8) and must not frame the cluster again. */
private fun markerFitKey(markers: List<MapMarker>): Int =
    markers.fold(markers.size) { h, m -> 31 * h + m.copy(fuelPrice = null).hashCode() }

// Last marker/ambient lists actually pushed to the GeoJSON sources, so applyData can skip a redundant
// setGeoJson (a full symbol re-tessellation) when they're unchanged. Nulled on style reload (the fresh
// source is empty and must repopulate). Single map instance, so file scope is fine.
private var lastAppliedMarkers: List<MapMarker>? = null
private var lastAppliedAmbient: List<MapMarker>? = null
private var lastAppliedParking: LatLng? = null
private var lastSavedIconTick = -1
private var lastAppliedSavedPins: List<SavedPin>? = null // saved-place pins (issue #171), same gate pattern
private var lastAccuracyLoc: LatLng? = null
private var lastAccuracyM: Float? = null
private var parkingApplied = false // distinguishes "never applied" from "applied null"
private var lastAppliedSvPose: DoubleArray? = null // Street View pose identity-gate (same pattern)
private var lastAppliedControls: List<app.vela.core.data.TrafficControl>? = null
// The drawn light or stop sign the turn bubble shows in its text (TurnCallout.controlAt), left out
// of the controls layer while the bubble is up.
private var navTurnHiddenControl: LatLng? = null
private var lastFlockControls: List<app.vela.core.data.TrafficControl>? = null
private var lastAppliedFlock: List<app.vela.core.data.AlprCamera>? = null
private var lastAppliedSpeedCams: List<app.vela.core.data.SpeedCamera>? = null
private var lastAppliedWazePolice: List<app.vela.core.data.WazePoliceAlert>? = null
private var lastAppliedTransitStops: List<app.vela.core.data.transit.Transitous.MapStop>? = null

/** One saved place drawn on the browse map (issue #171): its list's icon key + color. */
data class SavedPin(val lat: Double, val lng: Double, val icon: String, val color: Long, val iconUrl: String? = null, val name: String = "")
private var lastTransitBusHidden: Boolean? = null // gate the poi_transit filter flip
private var origPoiTransitFilter: Expression? = null // basemap filter to restore when coverage goes
private var lastOsmPoiVis: String? = null // identity-gate the basemap-POI visibility flips
private var lastPreviewTransitHidden: Boolean? = null // route preview: transit icons step aside too
private var lastPoiFuelOnly: Boolean? = null // identity-gate the nav gas-stations-only filter flips
// Open-place ids filtered out of the layer. `openHiddenIds` is the persisted closed-listing set
// (from MapUiState); `openDisplacedIds` is transient, written by the Both-mode dedupe for every
// open feature Google also returned. In BOTH mode Google's copy WINS outright (user 2026-09-16):
// its coordinate is the storefront where Overture stacks a building's tenants on one parcel point
// (the bake then spreads the stack onto an invented 8-20 m ring), and its ranking is drawn from
// review counts rather than a category prior, which is the same reason a store outranks its own
// pharmacy there. So the open twin steps aside and Google's pin is the one drawn; the open layer
// keeps the places Google did not return, which is what Both is for. Offline nothing is hidden,
// because there are no ambient places to hide against.
private var openHiddenIds: Set<String> = emptySet()
private var openDisplacedIds: Set<String> = emptySet()
/** Open places that are another copy of a drawn bike-share station ([hideBikeTwins]). */
private var openBikeTwinIds: Set<String> = emptySet()
private var lastBikeTwinPassMs = 0L
private var lastBikeTwinZoom = -1
private const val DEDUPE_NAME_M = 80.0 // agreeing names within this range = the same business, twice
// The SAME name (after normalizing) reaches farther: Overture often pins a store at its parcel's
// centroid, out in the parking lot, which put a chain's second copy past 80 m (user 2026-09-17).
private const val DEDUPE_SAME_NAME_M = 150.0
private fun normName(s: String) = app.vela.core.util.PlaceNames.normalized(s)
private class Twin(val name: String, val norm: String, val at: LatLng, val kind: String? = null, val hn: String? = null)
private fun twinOf(n: String, kind: String?, hn: String?, ll: LatLng, set: List<Twin>, localGeneric: Set<String>): Boolean {
    val norm = normName(n)
    return set.any { m ->
        val d = m.at.distanceTo(ll)
        (d < DEDUPE_SAME_NAME_M && norm.isNotEmpty() && norm == m.norm) ||
            // One forecourt per lot, named after different things by the two sources (a Chevron in
            // the archive, the operator's name on Google, user 2026-09-22): the same station. Two
            // across the street from each other differ by house number and are left alone.
            app.vela.core.util.PlaceNames.sameFuelLot(kind, m.kind, d, hn, m.hn) ||
            (d < DEDUPE_NAME_M && app.vela.core.util.PlaceNames.sameBusiness(n, kind, m.name, m.kind, localGeneric))
    }
}

/** Both mode: filter out every open feature ON SCREEN whose name agrees with a Google place that
 *  is itself DRAWN on screen (Google's copy wins, see openDisplacedIds). Drawn, not merely in the
 *  pool: a Google copy that lost its collision or sat past the zoom cap used to hide its open twin
 *  anyway, and the business flashed and vanished (user 2026-09-17). Rendered icons only on the open
 *  side: an open place too low-ranked to have an icon is a dot, and a dot beside Google's icon reads
 *  as the same place anyway. Runs debounced after an ambient upload, never inline.
 *
 *  The same pass purges what Google says is gone: an open place matching a [closed] place from the
 *  same response (and no open Google copy of that name nearby, so a store that moved down the block
 *  keeps its pin) is reported through [onClosed], which hides it for good. */
private fun hideOpenTwins(map: MapLibreMap, style: Style, pois: List<MapMarker>, closed: List<MapMarker>, onClosed: (String) -> Unit) {
    if (pois.isEmpty() && closed.isEmpty()) { if (openDisplacedIds.isNotEmpty()) { openDisplacedIds = emptySet(); applyOpenPlacesHidden(style) }; return }
    val iconLayers = style.layers.map { it.id }.filter { it.startsWith("vela-places-") && !it.startsWith("vela-places-dots-") }
    if (iconLayers.isEmpty()) return
    val screen = RectF(0f, 0f, map.width, map.height)
    val rendered = runCatching { map.queryRenderedFeatures(screen, *iconLayers.toTypedArray()) }.getOrNull() ?: return
    val shown = runCatching { map.queryRenderedFeatures(screen, AMBIENT_LAYER, AMBIENT_DOT_LAYER) }.getOrNull().orEmpty().mapNotNull { f ->
        val n = f.getStringProperty("name") ?: return@mapNotNull null
        val pt = f.geometry() as? Point ?: return@mapNotNull null
        val kind = runCatching { f.getStringProperty("icon") }.getOrNull()?.removePrefix("vela-poi-")
        val hn = runCatching { f.getStringProperty("hn") }.getOrNull()
        Twin(n, normName(n), LatLng(pt.latitude(), pt.longitude()), kind, hn)
    }
    val gone = closed.mapNotNull { c ->
        val norm = normName(c.name)
        // An OPEN Google listing of the same name close by: the business moved, not closed.
        if (pois.any { o -> normName(o.name) == norm && o.location.distanceTo(c.location) < DEDUPE_SAME_NAME_M }) null
        else Twin(c.name, norm, c.location)
    }
    // Words shared by three or more names on screen are the neighborhood's, not a business's
    // ("Bryant Park", "Flatiron", "Memorial Heights"): generic for these comparisons.
    val localGeneric = app.vela.core.util.PlaceNames.localGeneric(shown.map { it.name } + rendered.mapNotNull { it.getStringProperty("name") })
    val displaced = HashSet<String>()
    rendered.forEach { f ->
        val id = f.getStringProperty("id") ?: return@forEach
        val n = f.getStringProperty("name") ?: return@forEach
        val pt = f.geometry() as? Point ?: return@forEach
        val ll = LatLng(pt.latitude(), pt.longitude())
        val kind = runCatching { f.getStringProperty("group") }.getOrNull()
        val hn = app.vela.core.util.PlaceNames.houseNumber(runCatching { f.getStringProperty("addr") }.getOrNull())
        // The baked English name too: Google answers in English under hl=en, so a Japanese tile
        // name never agreed with its own Google twin (2026-09-22).
        val en = runCatching { f.getStringProperty("name_en") }.getOrNull()?.takeIf { it.isNotBlank() }
        if (gone.isNotEmpty() && gone.any { m -> m.at.distanceTo(ll) < DEDUPE_NAME_M && (namesAgree(n, m.name) || (en != null && namesAgree(en, m.name))) }) onClosed(id)
        else if (twinOf(n, kind, hn, ll, shown, localGeneric) || (en != null && twinOf(en, kind, hn, ll, shown, localGeneric))) displaced += id
    }
    // A twin already hidden is no longer RENDERED, so the query above cannot see it, and dropping
    // it from the set would flip it back on until the next pass. So re-check the hidden ones
    // directly: fetch just those ids from the source (the filter runs natively, so only a handful
    // of features cross JNI) and keep each one whose Google partner is still drawn. One whose
    // partner has gone - a new fetch elsewhere, or it lost its spot - is released, so an open
    // place is never left hidden with nothing drawn in its place.
    val prev = openDisplacedIds - displaced
    if (prev.isNotEmpty()) {
        val byId = Expression.`in`(Expression.get("id"), Expression.literal(prev.toTypedArray<Any>()))
        style.sources.filter { it.id.startsWith("vela-places-src-") }.forEach { src ->
            runCatching { (src as? VectorSource)?.querySourceFeatures(arrayOf("places"), byId) }.getOrNull()?.forEach { f ->
                val id = f.getStringProperty("id") ?: return@forEach
                val n = f.getStringProperty("name") ?: return@forEach
                val pt = f.geometry() as? Point ?: return@forEach
                val kind = runCatching { f.getStringProperty("group") }.getOrNull()
                val hn = app.vela.core.util.PlaceNames.houseNumber(runCatching { f.getStringProperty("addr") }.getOrNull())
                val en = runCatching { f.getStringProperty("name_en") }.getOrNull()?.takeIf { it.isNotBlank() }
                val at = LatLng(pt.latitude(), pt.longitude())
                if (twinOf(n, kind, hn, at, shown, localGeneric) || (en != null && twinOf(en, kind, hn, at, shown, localGeneric))) displaced += id
            }
        }
    }
    val next: Set<String> = displaced
    if (next != openDisplacedIds) { openDisplacedIds = next; applyOpenPlacesHidden(style) }
}

/** DRIVE navigation: the open places layer shows fuel only and no dots, the same rule the OSM
 *  poi tiers follow (user drive 2026-09-16: every business along the route drew, labels sat on
 *  the road, and the frame rate fell apart on an off-ramp). Set by the nav declutter effect. */
private var placesNavFuelOnly = false
/** Drive nav with "tap places while driving" on: the layer widens from fuel-only to the groups you
 *  would actually divert for, so there is something to tap. Still no dots and still the icon budget. */
private var placesNavDriveSet = false
private val NAV_DRIVE_GROUPS = arrayOf<Any>("fuel", "food")
private const val NAV_DRIVE_BLOCK_TOP = 2 // best two per ~100 m block while driving
/** ROUTE PREVIEW (the chooser is open, not navigating): no places draw at all, so the route and
 *  the trip's own pins read before Start (user 2026-09-30; it kept landmarks until then, which
 *  after the one-set bake meant every park and school along the way). */
private var placesPreviewHidden = false
// "Parks, schools and civic places" off: the open layer drops those groups too (2026-09-23). They
// used to reach the map only through Google's pool and the basemap, which the switch covered; the
// places bake carries them now.
private var placesHideCivic = false
/** The first seconds of a DRIVE: the places layers stay hidden while the follow camera flies in
 *  from the route overview, and appear once it has settled (`NAV_PLACES_HOLD_MS`). Visible, every
 *  zoom the fly-in passes through loads and filters the dense places tiles of every mounted
 *  archive; hidden, the source is not asked for tiles at all. Measured on a 4a, demo drive, fps in
 *  seconds 4 to 6 after Start: 16/7/23 with the layers up, 29/45/50 hidden. */
private var placesNavHold = false
private const val NAV_PLACES_HOLD_MS = 7000L

/** Re-apply the id exclusions (and the drive-nav fuel-only rule) to the open places layers
 *  (icons + dots) without rebuilding them. */
/** The open places that are another copy of a drawn bike-share station: a bike rental or bike
 *  share place within [BikeShareStations.TWIN_M] of one leaves the open icon and dot layers, the
 *  station's live counts standing in for it (SPEC 8, Bike-share stations). Reads only the loaded
 *  tiles, through a native filter on the class, so it runs again as tiles load ([onCameraRest]). */
private fun hideBikeTwins(style: Style, stations: List<app.vela.core.data.transit.Transitous.BikeStation>) {
    lastBikeTwinPassMs = android.os.SystemClock.uptimeMillis()
    val next = if (stations.isEmpty()) emptySet() else {
        val bike = Expression.`in`(Expression.get("class"), Expression.literal(BikeShareStations.OPEN_TWIN_CLASSES))
        val out = HashSet<String>()
        style.sources.filter { it.id.startsWith("vela-places-src-") }.forEach { src ->
            runCatching { (src as? VectorSource)?.querySourceFeatures(arrayOf("places"), bike) }.getOrNull()?.forEach { f ->
                val id = f.getStringProperty("id") ?: return@forEach
                val pt = f.geometry() as? Point ?: return@forEach
                if (BikeShareStations.nearStation(LatLng(pt.latitude(), pt.longitude()), stations)) out += id
            }
        }
        out
    }
    if (next != openBikeTwinIds) {
        android.util.Log.i("VelaTransit", "bike share: ${next.size} open places hidden as copies of drawn stations")
        openBikeTwinIds = next
        applyOpenPlacesHidden(style)
    }
}

/** The basemap's own bike rental points leave its icon tiers while bike-share stations are drawn:
 *  the tiers show only where no open places archive covers the view, and carry no id to hide one
 *  point by. Read by [applyPoiTierFilters], the car map's too. */
@Volatile internal var poiTiersSkipBikeRental = false

private fun applyOpenPlacesHidden(style: Style) {
    val ids = openHiddenIds + openDisplacedIds + openBikeTwinIds
    val byId: Expression? = if (ids.isEmpty()) null
    else Expression.not(Expression.`in`(Expression.get("id"), Expression.literal(ids.toTypedArray<Any>())))
    val civic: Expression? = if (!placesHideCivic) null
    else Expression.not(Expression.`in`(Expression.coalesce(Expression.get("group"), Expression.literal("")), Expression.literal(MapViewModel.CIVIC_GROUPS.toTypedArray<Any>())))
    val idFilter: Expression? = listOfNotNull(byId, civic).let { if (it.isEmpty()) null else if (it.size == 1) it[0] else Expression.all(*it.toTypedArray()) }
    val fuel = Expression.eq(Expression.get("group"), Expression.literal("fuel"))
    val modeFilter = when {
        // In nav the same block budget is too generous: at speed every icon is placement work on a
        // moving camera, so the drive set takes only the best few per block (user 2026-09-17: the 4a
        // dropped frames with the tap-places set on).
        placesNavDriveSet -> Expression.all(
            Expression.`in`(Expression.get("group"), Expression.literal(NAV_DRIVE_GROUPS)),
            Expression.lte(Expression.coalesce(Expression.get("frank"), Expression.literal(1)), Expression.literal(NAV_DRIVE_BLOCK_TOP)),
        )
        placesNavFuelOnly -> fuel
        else -> null
    }
    val iconFilter = listOfNotNull(idFilter, modeFilter)
        .let { if (it.isEmpty()) Expression.literal(true) else if (it.size == 1) it[0] else Expression.all(*it.toTypedArray()) }
    runCatching {
        style.layers.filter { it.id.startsWith("vela-places-") }.forEach { l ->
            when (l) {
                is SymbolLayer -> {
                    l.setFilter(iconFilter)
                    l.setProperties(PropertyFactory.visibility(if (placesNavHold || placesPreviewHidden) Property.NONE else Property.VISIBLE))
                }
                is CircleLayer -> {
                    l.setFilter(idFilter ?: Expression.literal(true))
                    l.setProperties(PropertyFactory.visibility(if (placesNavFuelOnly || placesNavDriveSet || placesPreviewHidden) Property.NONE else Property.VISIBLE))
                }
                else -> Unit
            }
        }
    }
}
// OSM basemap POIs the open places layer already draws (by name, within 80 m): filtered out of
// the poi tiers so OSM FILLS IN what Overture lacks instead of doubling what it has. Recomputed
// on camera idle by osmFillIn; applyPoiTierFilters folds it into the tier filters.
private var osmPoiExclude: List<String> = emptyList()
private val osmFillHandler = android.os.Handler(android.os.Looper.getMainLooper())
private val osmFillPending = arrayOfNulls<Runnable>(1)
private var lastControlsVis: String? = null // identity-gate the traffic-control visibility flips
private val lastRouteProgress = floatArrayOf(0f) // held so a momentary gap never redraws the line un-driven
private var lastProgressKey: String? = null // which line that held fraction belongs to
private var lastAppliedRouteLine: List<LatLng>? = null // identity-gate the route upload — applyData runs
                                                       // every recomposition and re-tessellating a
                                                       // thousands-of-vertices linestring per fix burned
                                                       // frame budget exactly while the ticker eased the camera
private var lastNavRouteMode = false                   // nav→browse transition clears the ahead-suffix layer once
// AUDIT FIX 3 (2026-07-15): the rest of applyData's tail gets the same identity gates the
// markers/ambient/route uploads already had - with the route CHOOSER open, every recomposition
// (a compass tick, a scale-bar step during the fit flight) re-uploaded all alternate polylines
// and re-set gradients mid-flight. All reset in the style-reload block (fresh style = empty
// sources + default props) or the layers go invisible after a theme/palette/satellite flip.
private var lastAppliedAlternates: List<Pair<Int, List<LatLng>>>? = null
private var lastAppliedAltColor: String? = null
private var lastAppliedMe: LatLng? = null
private var lastAppliedMeBearing: Float? = null
private var lastAppliedPreview: LatLng? = null
private var previewApplied = false // distinguishes "never applied" from "applied null"
private var lastRouteMode = -1     // 0=dashed 1=browse 2=nav; transition one-shots key off this
private var lastBrowseGradKey: Int? = null
private var lastMeLayerKey: Int? = null
/** True while the follow-mode Compose overlay draws the puck: applyData must then keep the symbol
 *  puck hidden whatever its own key says, or a pinch/re-center that spans no fix brought BOTH pucks
 *  back for the rest of the drive (review 2026-09-06). Set by the ticker, cleared by dropPuckOverlay. */
@Volatile private var puckOverlayOwnsArrow = false
private val lastEnsureKey = intArrayOf(-1)

// AUDIT FIX 6 (2026-07-15): discrete animateCamera FLIGHTS (locate, route fit, overview,
// marker fit - never the per-frame follow tickers, which would starve paints for whole drives)
// bump this depth counter via flightCb. While it's up, the ambient upload in applyData defers:
// a whole-layer symbol re-placement landing mid-flight is the "dots pop in during the locate
// flight" stutter. The data isn't lost - lastAppliedAmbient stays stale, so the next
// recomposition after landing (a 1 Hz fix, a compass tick - always <=1 s away) uploads it at
// camera-idle, where placement is invisible.
private val flightDepth = intArrayOf(0)
private val ambientRedoHandler = android.os.Handler(android.os.Looper.getMainLooper())
private val ambientRedo = arrayOfNulls<Runnable>(1) // the pending Both-mode twin pass (early)
private val ambientRedo2 = arrayOfNulls<Runnable>(1) // ... and the late one
// Uptime of the last camera-move frame. The Both-mode twin pass is a full-screen rendered query
// plus a filter change on every places layer, 80 to 190 ms on a 4a in Manhattan; run mid-pan it
// was the hitch (measured 2026-09-16: ten stalls per scrub in Both, none in either single mode).
// It now waits until the map has been still for TWIN_PASS_STILL_MS.
private val lastCameraMoveMs = longArrayOf(0L)
private val lastMapFrameMs = longArrayOf(0L) // uptime of the last frame the map finished drawing
private const val TWIN_PASS_STILL_MS = 700L
// Uptime a waiting twin pass last found nothing of the map shown (MapHidden). The pass waits
// TWIN_PASS_STILL_MS past it too, so it never queries a map that has only just come back.
private val twinHiddenMs = longArrayOf(0L)
private const val TWIN_PASS_HIDDEN_POLL_MS = 250L
/** Free-drive look-ahead (speed x 5 m) time constant: slow on purpose, see the free-drive ticker. */
private const val FOLLOW_JUMP_M = 1000.0
private const val FREE_LOOKAHEAD_TAU_S = 2.5f

private fun flightCb() = object : org.maplibre.android.maps.MapLibreMap.CancelableCallback {
    override fun onFinish() { if (flightDepth[0] > 0) flightDepth[0]-- }
    override fun onCancel() { if (flightDepth[0] > 0) flightDepth[0]-- }
}

// The painted-roads test dial's own client (Overpass or `debug.vela.paintUrl`, never Google). One
// per process, built on the first fetch: a client per style load sets up TLS on the main thread at
// every theme flip, for a dial that is off outside a developer's phone.
private val paintedRoadsHttp by lazy { okhttp3.OkHttpClient() }

/**
 * MapLibre wrapped for Compose. Three camera behaviors:
 *  - [navMode]: heading-up, tilted, close follow (drives like a nav app);
 *  - a fresh route preview: fit the whole route to the screen once;
 *  - otherwise: gentle north-up follow of the camera target.
 * The location dot also shows a heading arrow when a GPS bearing is available.
 */
@Composable
fun VelaMapView(
    styleUri: String,
    myLocation: LatLng?,
    myBearing: Float?,
    myAccuracyM: Float? = null,
    mySpeed: Float? = null,
    myFixRaw: LatLng? = null, // last accepted raw fix (pre low-pass), for the free-drive follow estimator
    mySpeedRaw: Float? = null, // THIS fix's own measurement (null = fix had none) — Kalman feed
    // Trip-replay time scale (1 = live). The recorded fixes arrive speedup× faster than real time
    // but carry REAL speeds, so all the puck's wall-clock physics (dead-reckon integration, blind
    // window, easing time-constants, plausibility caps) must run in TRACE time or the puck reckons
    // 1/speedup of the ground covered per fix and surges to catch up — the "stuttery arrow +
    // pulsing mph" replay artifact. At speedup=1 every formula is byte-identical to before.
    replaySpeedup: Float = 1f,
    replaying: Boolean = false, // trip replay: synthetic fixes, so LIVE sensors must stay out of the puck
    compassHeading: Float? = null, // device facing (sensor); points the browse cone when stopped
    locationStale: Boolean = false,
    cameraTarget: LatLng?,
    cameraTargetZoom: Double? = null, // deep-link z= override for the target fly (null = default framing)
    openZoom: Double? = null, // the map is created on cameraTarget at this zoom (the start view): nothing to fly to
    recenterTick: Int = 0, // bumped on each recenter tap → force a move even if already "centered"
    cameraBottomInsetPx: Int = 0,
    // Landscape side-panel width (the place/results sheets as a left column): the optical center
    // shifts RIGHT instead of up, so a focused pin lands in the map strip beside the panel.
    cameraLeftInsetPx: Int = 0,
    cameraTopInsetPx: Int = 0, // measured top chrome (the endpoints card) - the route fit clears it
    routePolyline: List<LatLng>,
    routeColor: String,
    routeDashed: Boolean = false, // draw the route dashed (walking / biking), Google-style
    // The transit itinerary whose drill-down is open in the chooser (issue #233): its ride legs
    // draw as agency-colored lines through the stops with white stop dots, walk legs as dotted
    // links. Null = nothing drawn. The caller gates it to the open, non-navigating chooser — or
    // to step-by-step transit nav (issue #232), where [transitNavLeg] is the guided leg's index
    // and the camera frames THAT leg instead of the whole trip, re-framing on each advance.
    transitPreview: app.vela.core.model.TransitItinerary? = null,
    transitNavLeg: Int? = null,
    // The trip's own points (start, stops, destination) while the transit chooser is up with no
    // row expanded: the camera frames the trip like the route fit does for drive. Without it the
    // tab switch dropped the drive fit and the next frame flew to the destination alone.
    tripEndpoints: List<LatLng> = emptyList(),

    // Per-segment live traffic as (startFraction, endFraction, level) along the route
    // — colors the route line like Google (free-flow elsewhere). Empty = no live data.
    routeTrafficSpans: List<Triple<Float, Float, Int>> = emptyList(),
    alternates: List<Pair<Int, List<LatLng>>> = emptyList(),
    altColor: String = "#9AA0A6",
    onSelectAlternate: (Int) -> Unit = {},
    routeBubbles: List<RouteBubble> = emptyList(), // Google-style chooser experiment: time bubbles on the routes
    markers: List<MapMarker>,
    holdViewMinHits: Int = HOLD_VIEW_HITS_KIND, // results that must be in a close view for a search to keep it
    // Intermediate trip stops in VISIT ORDER - drawn as numbered teal pins (1, 2, ...) while a
    // trip is planned or driven; reordering the stops re-numbers the pins (list identity keys it).
    stopPins: List<LatLng> = emptyList(),
    destinationPin: LatLng? = null, // the trip's END, drawn as a flag beside the numbered stops
    // Drive nav, tap-to-stop: the place the card is offering, drawn as a red "+" teardrop so the
    // driver can see WHERE the offer is before the button changes the drive.
    candidatePin: LatLng? = null,
    frameMarkers: Boolean,
    // True while a PLACE SHEET owns the camera (a result is open): the marker-cluster fit is
    // remembered, not forgotten, so closing the sheet returns to the results WITHOUT re-framing
    // the whole cluster (the "zooms me out when I exit the POI" report, user 2026-07-18). The
    // forget still happens when the sheet closes with no place open (a pan away + reopening the
    // list deliberately re-frames).
    holdMarkerFit: Boolean = false,
    navMode: Boolean,
    navDriveMode: Boolean = false, // navigating a DRIVE route -> the aggressive car-mode declutter
    navLabelExclude: List<String> = emptyList(), // roads already DRIVEN: never bubble-label the road you're ON
    navUpcomingRoads: List<String> = emptyList(), // the next turns' target roads: always bubble-labeled
    // Foreign-name romanizing (issue #184): as nav road tiles load, report each road's local name ->
    // its basemap name:latin, so guidance can SAY/SHOW the real romanized name instead of the ICU
    // consonant skeleton. Accumulates across the drive; called only when the map grows.
    onNavRoadLatin: (Map<String, String>) -> Unit = {},
    navFollowing: Boolean = true,
    navNorthUp: Boolean = false,
    // Free-drive follow (no route open): when true the camera tracks the live fix north-up and
    // the heading beam is smoothed per frame, the way the puck is during nav. The caller drops it
    // to false on a user pan and raises it again on the locate tap.
    driveFollowing: Boolean = false,
    /** A drive is on but paused, or off its route until a new one lands: [navMode] is off and the
     *  bare map's follow draws it, from the drive's camera as it was (SPEC 4.6, Pause). */
    navFreeDrawn: Boolean = false,
    onNavPanned: () -> Unit = {},
    ambientCoversView: Boolean = false, // viewport inside the ambient-Google fetch area → OSM POIs yield
    onUserPan: () -> Unit = {},
    onMapTap: () -> Unit = {}, // ANY map tap, before POI/marker resolution - dismiss-transients hook
    onScaleChanged: (metersPerPixel: Double) -> Unit = {},
    // Debug badge feed: reports the fill-buildings overlay state on each settle - "none" (no overlay
    // in this region), "hidden" (auto-suppressed because OSM is dense here) or "drawing" (visible).
    // Only wired when the Building-overlay-debug developer toggle is on; a no-op otherwise.
    onOverlayState: (String) -> Unit = {},
    darkTheme: Boolean,
    amoled: Boolean = false,
    applyKeylessTheme: Boolean,
    trafficOn: Boolean,
    transitOn: Boolean = false, // highlight rail (train + subway/tram) lines from the basemap tiles
    transitMetro: Boolean = true,  // ...subway, tram and light rail among them
    transitTrains: Boolean = true, // ...and trains
    transitLines: List<app.vela.core.data.transit.Transitous.MapLine> = emptyList(), // track in each line's own color, drawn over the plain highlight
    satelliteOn: Boolean = false, // Esri World Imagery raster under the symbol layers (map button)
    satDeep: Int = 0, // deep imagery for this area (issues #244, #1018): see SatDeep
    topographyOn: Boolean = false, // terrain-relief hillshade; OFF by default (Google-style)
    previewTarget: LatLng?,
    navOverviewTick: Int = 0, // bumped by the in-nav Overview button — fly the camera out to the whole route
    navRecenterTick: Int = 0, // bumped by the nav Re-center button — drop the pinch zoom/tilt overrides back to auto
    // Reports whether a manual pinch/shove override is active during nav (true on set, false on
    // clear) so the screen can show Re-center for a zoomed-but-still-following camera (issue #238).
    onNavZoomOverride: (Boolean) -> Unit = {},
    /** The drawn puck's position in SCREEN px while navigating, so the caller can hang the
     *  current-road label off it (issue #288). Reported only when it actually moves. */
    onPuckScreen: (Float, Float) -> Unit = { _, _ -> },
    onPoiTap: (name: String, location: LatLng, poiKind: String?) -> Unit,
    onMarkerTap: (index: Int) -> Unit,
    parkingSpot: LatLng? = null, // saved "parked here" pin; tap → onParkingTap
    savedPins: List<SavedPin> = emptyList(), // saved/list places while browsing (issue #171)
    shapes: List<app.vela.core.model.MapShape> = emptyList(), // custom-map lines and areas (issue #669)
    onShapeTap: (index: Int, at: LatLng) -> Unit = { _, _ -> },
    fitLeadCount: Int = Int.MAX_VALUE, // frame only this many leading results (a search); a list frames all
    drawDots: List<LatLng>? = null, // non-null = drawing mode: taps add points, these are its vertices
    onDrawTap: (LatLng) -> Unit = {},
    onDrawMove: (index: Int, to: LatLng) -> Unit = { _, _ -> }, // a drawn point dragged
    onDrawRemove: (index: Int) -> Unit = {}, // a drawn point tapped
    onSavedPinTap: (index: Int) -> Unit = {},
    onParkingTap: () -> Unit = {},
    // Street View pose while the half-screen pano viewer is open: [lat, lng, compassYawDeg].
    // Draws the rotating view cone at the pano and eases the camera there on each pano hop.
    svPose: DoubleArray? = null,
    // Height (px) of the Street View pane covering the top of the screen: applied as camera TOP
    // padding while the viewer is open so the pose puck centers in the VISIBLE strip below it.
    svTopInsetPx: Int = 0,
    // Tap on the mini-map while Street View is open = "take me there": the viewer jumps to the
    // nearest pano at the tapped point. Pre-empts all POI/pin tap resolution while the pane is up.
    onSvMapTap: (LatLng) -> Unit = {},
    ambientPois: List<MapMarker> = emptyList(),
    onAmbientTap: (index: Int) -> Unit = {},
    onTransitStopTap: (app.vela.core.data.transit.Transitous.MapStop) -> Unit = {},
    buildingOverlays: List<String> = emptyList(), // full pmtiles:// source URIs (file:// downloaded / https:// streamed)
    addressOverlays: List<String> = emptyList(), // pmtiles:// URIs for house-number labels (streamed, OpenAddresses)
    maxspeedOverlays: List<String> = emptyList(), // pmtiles:// URIs for the posted-speed overlay (streamed); read under the puck
    hiddenOpenPlaceIds: Set<String> = emptySet(), // Overture ids whose Google listing said permanently closed: never drawn
    ambientClosed: List<MapMarker> = emptyList(), // permanently closed places in Google's last nearby answer (Both mode purge)
    onOpenPlaceClosed: (id: String) -> Unit = {}, // an open place matched one of [ambientClosed]: hide it for good
    placesPending: Boolean = false, // the open places source is on but its lookup has not answered yet
    placesOneSet: Boolean = false, // the covering places archive carries OSM's landmarks: hide the basemap's point layers
    osmBusinesses: Boolean = false, // draw OSM's businesses under the open places layer too (deduped by name)
    hideCivic: Boolean = false, // "Parks, schools and civic places" off: the open layer drops those groups
    navExitCallout: Pair<LatLng, String>? = null, // the exit you are taking: green bubble with its number
    navTurnCallout: TurnCallout? = null, // the street the next turn enters: blue bubble at the corner
    navShields: List<app.vela.core.nav.RouteShields.Shield> = emptyList(), // the driven road's number, on the route line
    inNavOverview: Boolean = false, // the view model's word on whether the route overview is up
    navTapPlaces: Boolean = false, // drive nav: show the divert-worthy places and let a tap offer one as a stop
    placesOverlays: List<String> = emptyList(),   // pmtiles:// URIs of the open-data places layer (Overture), file:// or streamed
    basemapArchive: String? = null,               // pmtiles://file:// of an installed offline basemap covering the view (swaps the style's tile source), BasemapPick.CACHED (streamed, offline: fonts and sprite from files), or null
    onOpenPlaceTap: (app.vela.core.model.Place) -> Unit = {}, // a tapped open-places feature, seeded from its tile attributes
    onRoadLimitKmh: (Double?, LatLng?) -> Unit = { _, _ -> }, // reports the maxspeed (km/h) read under the sampled fix, or null
    speedOverlayOn: Boolean = false, // only query the overlay while it can matter (driving / navigating)
    trafficControls: List<app.vela.core.data.TrafficControl> = emptyList(), // OSM lights + stop signs drawn at high zoom
    flockCameras: List<app.vela.core.data.AlprCamera> = emptyList(), // ALPR/Flock cameras drawn at high zoom
    speedCameras: List<app.vela.core.data.SpeedCamera> = emptyList(), // fixed radar cameras (issue #229)
    wazePolice: List<app.vela.core.data.WazePoliceAlert> = emptyList(), // live police reports from Waze
    onPoliceAlertTap: (app.vela.core.data.WazePoliceAlert) -> Unit = {}, // a tapped police report, opens report info sheet
    transitStops: List<app.vela.core.data.transit.Transitous.MapStop> = emptyList(), // canonical GTFS stops at street zoom
    bikeStations: List<app.vela.core.data.transit.Transitous.BikeStation> = emptyList(), // bike-share stations, empty while the layer is off
    onBikeStationTap: (app.vela.core.data.transit.Transitous.BikeStation) -> Unit = {},
    navBannerBottomPx: Int = 0, // measured screen-Y of the maneuver banner's bottom edge; drops the compass below it during nav
    navBarTopPx: Float = 0f, // the nav bar's top edge in window px (0 = unknown); passed street bubbles fade out above it
    // Compass tap: return true to CONSUME (nav uses it to toggle heading-up/north-up); false runs
    // the default reorient-to-north animation.
    onCompassTap: () -> Boolean = { false },
    poisEnabled: Boolean = true, // master "Show places on the map" - also hides the OSM fallback POIs
    poiIconScale: Float = 1f, // Settings icon-size multiplier (low-density car screens want < 1)
    // LABELS do not take the low-density correction. That correction exists because an icon is a
    // fixed-pixel BITMAP, which a 120 dpi head unit draws physically huge; text is rendered from
    // SDF glyphs at a size that already accounts for the pixel ratio, so shrinking it by the same
    // factor just made it unreadable in a car (user 2026-09-19, "text next to POIs is way too
    // small" with the icons finally right). This is the Settings multiplier alone.
    poiLabelScale: Float = 1f,
    onCameraIdle: (center: LatLng) -> Unit,
    onMapLongPress: (location: LatLng) -> Unit,
    onAddressLabelTap: (number: String, location: LatLng, tileStreet: String?) -> Unit = { _, _, _ -> },
    onViewport: (south: Double, west: Double, north: Double, east: Double, zoom: Double) -> Unit = { _, _, _, _, _ -> },
    dpadController: MapDpadController? = null, // key-driven pan/zoom/select for D-pad-only devices (docs/dpad.md)
    modifier: Modifier = Modifier,
) {
    // The Bike tab's expanded bike-share trip draws like a transit preview (SPEC 8, Bike share in
    // directions). It comes from a holder because MapScreen takes no new parameter; the view
    // model empties the holder whenever the Bike tab is not on screen. While it is open the bike
    // route, its alternates and their time bubbles stand aside: dotted like a walk, the route
    // read as part of the trip it lay under.
    val bikeSharePreview = BikeShareTripsShown.preview.value
    @Suppress("NAME_SHADOWING") val transitPreview = transitPreview ?: bikeSharePreview
    @Suppress("NAME_SHADOWING") val routePolyline = if (bikeSharePreview != null) emptyList() else routePolyline
    @Suppress("NAME_SHADOWING") val alternates = if (bikeSharePreview != null) emptyList() else alternates
    @Suppress("NAME_SHADOWING") val routeBubbles = if (bikeSharePreview != null) emptyList() else routeBubbles
    val context = LocalContext.current
    val density = LocalDensity.current
    // Push MapLibre's compass below the status bar (it defaults to the top-right corner, which sits
    // *under* the status bar). During NAV the full-width maneuver banner also sits at the top and painted
    // OVER the compass — so while navigating, drop it below the banner. The banner's height VARIES (lane
    // guidance + a "then" row make it much taller), so a fixed guess couldn't clear it; MapScreen measures
    // the banner's actual bottom edge ([navBannerBottomPx]) and we sit the compass 8 dp under that. Fall back
    // to a generous fixed offset until the first measurement lands (or if it's somehow 0).
    val statusBarTopPx = WindowInsets.statusBars.getTop(density)
    val gap8Px = with(density) { 8.dp.roundToPx() }
    val landscapeNow = LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    val mapHeightPx = remember { androidx.compose.runtime.mutableIntStateOf(0) } // the map view's height, for the compass
    val compassTopPx = when {
        // LANDSCAPE NAV: the banner is a left COLUMN (issue #297), so it does not cover the
        // top-right at all and there is nothing to drop below - sitting the compass under the
        // banner's measured bottom just floated it down the middle of the right edge, into the
        // FAB stack. Straight under the status bar instead; the stack is cleared sideways below.
        // NAV: the compass is the first button of the column on the right (Google's place for it),
        // the column's own size, once the column has been measured.
        navMode && navFabTopPx.intValue > 0 -> (navFabTopPx.intValue - with(density) { (56.dp + 10.dp).roundToPx() }).coerceAtLeast(statusBarTopPx + gap8Px)
        navMode && landscapeNow -> statusBarTopPx + gap8Px
        navMode && navBannerBottomPx > 0 -> navBannerBottomPx + gap8Px
        navMode -> statusBarTopPx + with(density) { 176.dp.roundToPx() }
        // Browse: in the layers button's column, under the category chips while they show and
        // under the search bar once they go (TopButtons, issue #1141). 8dp under the status bar
        // put the compass exactly behind the bar. With the layers button on, the compass drops
        // below the button's touch target, not just its circle; landscape (chips beside the bar)
        // takes a shorter step, or the compass met the parking/locate FABs on a ~390dp-tall phone.
        else -> TopButtons.topPx(density, statusBarTopPx) + TopButtons.compassStepPx(density, landscapeNow)
    }
    // The nav FAB stack (overview, mute, search, and re-center when detached) grows UP the right
    // edge from the bottom bar. Portrait it never gets near the compass; a landscape phone is only
    // ~390 dp tall, so four 56 dp buttons reach the status bar and sat right on it (user
    // 2026-09-19). Step the compass in by the column's width so the two cannot meet, whatever the
    // stack currently holds.
    // The drive compass under the drive's column: a 48 dp view whose center is on the buttons' line.
    val compassRightPx = with(density) { (if (navMode && navFabTopPx.intValue > 0) MAP_BUTTON_CENTER_DP - 24.dp else if (navMode && landscapeNow) 8.dp + NAV_FAB_COLUMN_DP else 8.dp).roundToPx() }
    // Browsing, the zoom buttons ("Prefer buttons over swipes", or a D-pad) stand over the
    // bottom-right stack, and higher still while results are minimized. On a screen too short for
    // them and the compass (a landscape phone), the compass moves one column in, beside them. The
    // worst case decides, so the compass does not hop when the results bar comes and goes.
    val dpadNow = app.vela.ui.rememberDpadMode()
    val compassBesideZoom = !navMode && mapHeightPx.intValue > 0 &&
        (app.vela.ui.PreferButtons.on.value || dpadNow) &&
        with(density) {
            val zoomTop = mapHeightPx.intValue - WindowInsets.navigationBars.getBottom(density) -
                (ZOOM_PILL_BOTTOM_DP + RESULTS_BAR_LIFT_DP + ZOOM_PILL_HEIGHT_DP).roundToPx()
            compassTopPx + (48.dp + 8.dp).roundToPx() > zoomTop
        }
    // The map runs under a navigation bar on the side (landscape on Android 8 head units, #953),
    // and the compass is placed from the map's edge, so it sat half under the bar while the
    // buttons beside it, which pad for it, did not.
    val sideNavRightPx = WindowInsets.navigationBars.getRight(density, androidx.compose.ui.platform.LocalLayoutDirection.current)
    val leftInsetHolder = rememberUpdatedState(cameraLeftInsetPx)
    // The map buttons' column down the right side: centered MAP_BUTTON_CENTER_DP from the edge,
    // 48 dp across, so a fit keeps twice the center distance clear.
    val mapButtonsPx = with(density) { (MAP_BUTTON_CENTER_DP * 2).roundToPx() }
    val compassStock = remember { arrayOfNulls<android.graphics.drawable.Drawable>(1) }
    val compassIsNav = remember { booleanArrayOf(false) }
    val poiTap = rememberUpdatedState(onPoiTap)
    val openPlaceTap = rememberUpdatedState(onOpenPlaceTap)
    val mapTap = rememberUpdatedState(onMapTap)
    val svMapTap = rememberUpdatedState(onSvMapTap)
    val svActive = rememberUpdatedState(svPose != null)
    val markerTap = rememberUpdatedState(onMarkerTap)
    val markersNow = rememberUpdatedState(markers)
    // The view to return to when a place opened from the results closes, and the tapped result
    // pin that shows without a zoom (issue #1003).
    // The results are the same when they would frame the same (a fuel price may land later).
    val resultCam = remember { ResultCamera<MapMarker> { a, b -> markerFitKey(a) == markerFitKey(b) } }
    val savedPinTap = rememberUpdatedState(onSavedPinTap)
    val ambientTap = rememberUpdatedState(onAmbientTap)
    val transitStopTap = rememberUpdatedState(onTransitStopTap)
    val transitStopsNow = rememberUpdatedState(transitStops)
    val policeAlertTap = rememberUpdatedState(onPoliceAlertTap)
    val wazePoliceNow = rememberUpdatedState(wazePolice)
    val bikeStationTap = rememberUpdatedState(onBikeStationTap)
    val bikeStationsNow = rememberUpdatedState(bikeStations)
    val parkingTap = rememberUpdatedState(onParkingTap)
    val cameraIdle = rememberUpdatedState(onCameraIdle)
    val longPress = rememberUpdatedState(onMapLongPress)
    val shapeTap = rememberUpdatedState(onShapeTap)
    // Custom map marker icons: fetch what the pins name, redraw when one lands.
    val mmIconTick = MyMapIcons.tick.intValue
    LaunchedEffect(savedPins) { MyMapIcons.load(context, savedPins.mapNotNull { it.iconUrl }) }
    val drawActive = rememberUpdatedState(drawDots != null)
    val drawTap = rememberUpdatedState(onDrawTap)
    val drawDotsHolder = rememberUpdatedState(drawDots)
    val drawMove = rememberUpdatedState(onDrawMove)
    val drawRemove = rememberUpdatedState(onDrawRemove)
    val addrLabelTap = rememberUpdatedState(onAddressLabelTap)
    val navPanned = rememberUpdatedState(onNavPanned)
    val zoomOverride = rememberUpdatedState(onNavZoomOverride)
    val puckScreenCb = rememberUpdatedState(onPuckScreen)
    // Last reported puck screen position, so the label is not re-laid-out 60x a second: the
    // follow camera holds the puck at essentially ONE screen spot, so this fires a handful of
    // times per drive instead of per frame.
    val lastPuckScreen = remember { floatArrayOf(Float.NaN, Float.NaN) }
    val userPan = rememberUpdatedState(onUserPan)
    val scaleChanged = rememberUpdatedState(onScaleChanged)
    val overlayState = rememberUpdatedState(onOverlayState)
    // MS-overlay gate state, COMPOSABLE-scoped on purpose: getMapAsync can run more than once
    // (the AndroidView update block re-enters before the async callback lands), so listener-local
    // state meant every registration kept its own probe floor - the Davis logs showed interleaved
    // ~500ms evaluations from two registrations, each individually honoring the 1.2s floor.
    // Shared holders make a duplicate registration harmless: the second fire hits the floor.
    val ovlGateKey = remember { arrayOf("") } // coarse pos+zoom key of the last verdict; "" = stale
    val ovlDirty = remember { booleanArrayOf(true) } // a render finished since the last verdict
    val ovlGate = remember { OverlayGate() } // when the gate may start a run of probes
    val ovlRenderSettled = remember { booleanArrayOf(false) } // a full render finished since the camera last moved
    val selectAlt = rememberUpdatedState(onSelectAlternate)
    val navModeHolder = rememberUpdatedState(navMode)
    // The drive's look (DriveLive): on from Start to the end of the drive, through a stretch off the
    // route and a reroute, off while paused. navMode is off whenever the arrow is not held to a
    // route, so keying the declutter on it undid the drive's setup at every missed turn.
    val driveLive = navMode || DriveLive.on.value
    // A stopped activity (the screen off, another app in front) pauses the frame loops but not a
    // sensor listener or a loop on a timer, and does not recompose, so an effect keyed on the drive
    // runs on after the drive ends there. Those effects wait on the lifecycle themselves.
    val mapLifecycle = LocalLifecycleOwner.current.lifecycle
    val ovlGateHook = remember { arrayOfNulls<() -> Unit>(1) } // the gate, callable from effects
    val ovlProbeStat = remember { longArrayOf(0L, 0L, 0L) } // probes, their main-thread ms, the longest: per second, for the VelaFps line
    val tilted3d = remember { mutableStateOf(false) } // camera tilted enough for 3D buildings (hysteresis)
    val b3dStyle = remember { arrayOfNulls<Style>(1) } // the style whose building-3d layer is visible (raised or at opacity 0)
    val b3dRaised = remember { booleanArrayOf(false) } // ... and drawn, at opacity 1
    val houseNumberBox = remember { arrayOfNulls<Any>(2) } // [style it was applied to, the box], see restrictHouseNumbers
    val navFollowingHolder = rememberUpdatedState(navFollowing)
    // Settings > Map "Keep north up" (NorthLock): no rotation gesture, every drive north-up, and a
    // bearing that arrives any other way goes back to north when the camera rests.
    val northLock = app.vela.ui.NorthLock.on.value
    val northLockHolder = rememberUpdatedState(northLock)
    val navNorthUpOn = navNorthUp || northLock
    val navNorthUpHolder = rememberUpdatedState(navNorthUpOn)
    val navTiltEase = remember { doubleArrayOf(55.0) } // eased so the compass toggle glides, not snaps
    val navTiltCeiling = remember { doubleArrayOf(Double.NaN) } // the pitch MapLibre holds the drive camera under, once seen (SPEC 4.7, Tilt)
    // The drive's first camera move is a CUT to the car, flat, and the tilt then eases in over
    // NAV_START_TILT_TAU_S (SPEC 4.7a). navStartCutMs = when it happened, 0 = not yet.
    val navStartCutMs = remember { longArrayOf(0L) }
    val navStartTilting = remember { booleanArrayOf(false) }
    val preEngageAnimUntil = remember { longArrayOf(0L) } // a pre-engage re-point flight is running until this uptime
    // CAMERA CUTS (SPEC 4.7a): the drive start, the overview and the way back to the car jump
    // instead of flying across zoom levels, and a veil in the map's land color fades off over the
    // new view so its tiles arriving read as a fade, not a pop (user 2026-09-30, P9: "laggy").
    val cutFade = remember { androidx.compose.animation.core.Animatable(0f) }
    val cutScope = androidx.compose.runtime.rememberCoroutineScope()
    fun cutReveal() {
        cutScope.launch {
            cutFade.snapTo(CUT_VEIL_ALPHA)
            cutFade.animateTo(0f, androidx.compose.animation.core.tween(CUT_FADE_MS))
        }
    }
    val navPadEase = remember { doubleArrayOf(0.0) } // puck-low top padding as a height fraction, eased on (re)attach
    val wasNavRef = remember { booleanArrayOf(false) } // a drive actually ran - gates the one-shot camera teardown
    val onCompassTapHolder = rememberUpdatedState(onCompassTap)
    // A two-finger drag is not yet a pan: the tilt (shove) detector needs 20 dp of travel before it
    // claims the gesture, and until then the fingers also move the map. [0] = the move in flight
    // began with two fingers and is undecided, [1] = its travel so far in px.
    val twoFingerMove = remember { floatArrayOf(0f, 0f) }
    val shoving = remember { booleanArrayOf(false) } // two-finger tilt gesture in flight - ticker steps aside
    // Two fingers are on the map. A pinch is only recognized after some travel, and until then the
    // fingers still slide and turn the map a little while the follow loops put it back every frame:
    // the grab at the start of a pinch out during a drive (2026-10-07). The loops step aside from
    // the second finger down, as they do for a recognized pinch.
    val twoDown = remember { booleanArrayOf(false) }
    val navUserTilt = remember { doubleArrayOf(Double.NaN) } // shove-set tilt override (like navUserZoom)
    val browseUserTilt = remember { doubleArrayOf(Double.NaN) } // kept until the compass is tapped or a drive starts
    val browseZoomGoal = remember { doubleArrayOf(Double.NaN) } // locate-tap standard zoom, eased by the browse ticker
    val browseFlying = remember { booleanArrayOf(false) } // cold-engage flight in progress - ticker parks until it lands
    // Has this follow SESSION already engaged? The cold-engage fly-to-street-zoom below must run
    // once per session, not on every re-seed: a pinch releases the camera (browseCam -> NaN) and
    // the next frame re-seeds, so pinching out past z14 while still following flew you straight
    // back in, over and over, until you panned (which drops follow). User report 2026-09-16.
    val browseEngaged = remember { booleanArrayOf(false) }
    // True while the follow glides in from where a pan left the camera: the dot stays on the fix
    // until the camera reaches it (#889).
    val browseSeeking = remember { booleanArrayOf(false) }
    val myBearingHolder = rememberUpdatedState(myBearing) // vehicle course for the accel projection
    val myLocationHolder = rememberUpdatedState(myLocation)     // live fix, for the free-drive follow ticker
    val mySpeedHolder = rememberUpdatedState(mySpeed)           // live speed, for the free-drive dead reckon
    val myFixRawHolder = rememberUpdatedState(myFixRaw)         // raw fix, for the free-drive follow estimator
    val browseEst = remember { FollowEstimator() }              // the continuously integrated follow position
    // The no-route dot snap onto the road under it (issue #803), and the offset [dlat,dlng] the
    // dot carries now, eased toward the snap's so it slides on and off the road.
    val roadSnap = remember { app.vela.core.location.RoadSnap() }
    val roadQuery = remember { RoadSnapQuery() }
    val snapOff = remember { doubleArrayOf(0.0, 0.0) }
    val snapQueryMs = remember { doubleArrayOf(0.0) } // the last snap's query and pick, for the dotLog line
    // [0] 1 while the snap's offset moves the dot (`roadSnapOff` not set), [1] the heading the
    // road steers the view by (`roadHeading`, #1131), NaN while the course does.
    val snapUse = remember { doubleArrayOf(1.0, Double.NaN) }
    val compassHeadingHolder = rememberUpdatedState(compassHeading) // device facing, for the beam
    val driveFollowingHolder = rememberUpdatedState(driveFollowing)
    val navFreeHolder = rememberUpdatedState(navFreeDrawn)
    val browseCam = remember { doubleArrayOf(Double.NaN, Double.NaN) } // eased free-drive camera [lat,lng]; NaN = re-seed
    // Where the follow ticker last drew the dot [lat,lng] (NaN = not yet), the offset it carries
    // across a hand-over between the fix and the eased camera [dlat,dlng], and which it was on.
    val browseDot = remember { doubleArrayOf(Double.NaN, Double.NaN, 0.0, 0.0) }
    val browseDotOnFix = remember { booleanArrayOf(true) }
    val browseBeam = remember { floatArrayOf(Float.NaN) }              // smoothed browse heading (NaN = idle, use raw)
    val browseAtt = remember { doubleArrayOf(0.0, 0.0) } // next-frame [bearing (signed), tilt], recomputed from the LIVE camera each frame
    // Free-drive dead reckon: the last fix + its speed/course, so the follow target GLIDES between
    // the ~1 Hz fixes instead of jumping and sitting (the per-second surge-and-stall jitter).
    val browseFix = remember { doubleArrayOf(0.0, 0.0, 0.0, 0.0, Double.NaN) } // [lat, lng, atMs, speed m/s, course deg]
    val browseFixRef = remember { arrayOfNulls<Any>(1) } // identity of the fix browseFix was taken from
    // Free-drive DRIVING mode (user 2026-07-15): [0] smoothed speed m/s, [1] engaged flag (latches
    // on at driving speed, released only by the follow ending - a red light must HOLD the heading,
    // not level the camera out), [2] the course the camera is easing toward, [3] eased forward
    // lookahead meters (the padding-free puck-low).
    val browseDrive = remember { doubleArrayOf(0.0, 0.0, Double.NaN, 0.0, 0.0) }
    val lastBrowse = remember { doubleArrayOf(Double.NaN, Double.NaN, Double.NaN) } // last applied [lat,lng,bearing] (skip no-op frames)
    val viewport = rememberUpdatedState(onViewport)
    val dpadHolder = rememberUpdatedState(dpadController)
    val gestureMove = remember { booleanArrayOf(false) }
    // A key-driven move (MapKeys, the zoom buttons): its scrollBy or setZoom starts as an API move,
    // and the move-start listener's REASON_API_GESTURE test turned gestureMove back off before the
    // camera rested, so a key pan never offered "Search this area". Kept apart and read at idle.
    val keyMove = remember { booleanArrayOf(false) }
    val navZoomSpeed = remember { floatArrayOf(0f) }          // low-passed speed driving the nav zoom
    val scaling = remember { booleanArrayOf(false) }          // a pinch-zoom is in progress
    // The camera move that closes a zoom gesture (MapZoomGestures) is on its way: it is the user's,
    // though made through the camera API. Cleared at the next camera idle.
    val zoomSettling = remember { booleanArrayOf(false) }
    val navUserZoom = remember { doubleArrayOf(Double.NaN) }  // manual nav zoom override (NaN = auto)
    val camState = remember { doubleArrayOf(Double.NaN, 0.0, 0.0, 0.0) } // eased follow-camera [lat,lng,bearing,zoom]; lat NaN = needs re-seed
    val routeColorHolder = rememberUpdatedState(routeColor)
    val routeSpansHolder = rememberUpdatedState(routeTrafficSpans)
    val darkHolder = rememberUpdatedState(darkTheme)
    val amoledHolder = rememberUpdatedState(amoled)
    val dashHolder = rememberUpdatedState(routeDashed)
    val speedupHolder = rememberUpdatedState(replaySpeedup)
    val lastGradM = remember { doubleArrayOf(-1e9) } // progressM the route split was last set at
    val splitReset = remember { booleanArrayOf(false) } // style reload: re-anchor the window + coarse cut (layers came back hidden)
    // Paint-only changes (trail, color, traffic) repaint the pieces where they are. They used to set
    // splitReset, which re-uploaded the cut piece and the ahead window from new anchors: the new
    // gradients applied at once, the new geometry a few frames later (GeoJSON is parsed off the
    // main thread), so the new fractions painted the OLD, longer pieces and a strip of blue or
    // slate showed behind the arrow on every pause and resume (user 2026-09-25).
    val paintReset = remember { booleanArrayOf(false) }
    // "Road behind you": the driven part of the route stays gray (on) or disappears (off, the
    // default). Read per frame by the ticker through a holder; a flip mid-drive repaints the
    // pieces in place (paintReset), so the gradients and the full line's visibility are re-applied.
    val trailOn = app.vela.ui.RouteTrail.on.value
    val trailHolder = rememberUpdatedState(trailOn)
    LaunchedEffect(trailOn) { paintReset[0] = true; lastGradM[0] = -1e9 } // -1e9 so the block runs even while stopped
    // A route COLOR change (pause turns the line lavender, resume turns it back) repaints too: the
    // ahead line's gradient is only re-uploaded when the cut piece slides, so without this only
    // the 400 m around the arrow changed color and the rest stayed blue (4a, 2026-09-21).
    LaunchedEffect(routeColor) { paintReset[0] = true; lastGradM[0] = -1e9 }
    // New traffic on the SAME line (the recheck's upgrade) repaints the same way, without the
    // clear-and-reseed a real route swap gets (user 2026-09-23: that reseed was the flicker).
    LaunchedEffect(routeTrafficSpans) { paintReset[0] = true; lastGradM[0] = -1e9 }
    val mPerPxHolder = remember { doubleArrayOf(10.0) } // meters/pixel at the camera (scale-bar feed) —
                                                        // sizes the split-update throttle to sub-pixel
    val lastScaleReport = remember { doubleArrayOf(-1.0) } // last mpp PUSHED to compose (gate, see reportScale)
    // A manual pinch sets a zoom override (navUserZoom) that we keep following at; it's cleared
    // when you PAN (in the move listener, so a pan→Re-center returns to auto-zoom) and when nav
    // ends. Keyed on navMode, NOT navFollowing — navFollowing flips while panning and would
    // otherwise nuke a just-set pinch zoom, snapping it back to auto a beat later.
    LaunchedEffect(navMode) {
        if (!navMode) {
            navUserZoom[0] = Double.NaN
            zoomOverride.value(false)
        }
    }
    // Re-center during nav also returns a pinch-zoomed/tilted camera to auto (issue #238: the
    // override kept following, so navCameraDetached stayed false and no Re-center path existed).
    val overviewLive = remember { booleanArrayOf(false) }   // live overview refit loop running (issue #352)
    val overviewTickSeen = remember { intArrayOf(0) }
    LaunchedEffect(navRecenterTick) {
        if (navRecenterTick > 0) {
            overviewLive[0] = false
            navUserZoom[0] = Double.NaN
            navUserTilt[0] = Double.NaN
            zoomOverride.value(false)
        }
    }
    // The overview also ends without a Re-center tick: a return to the app re-attaches the
    // camera, and a drive can end with the overview up. The loop reads this flag to stop.
    // Not when the drive is only drawn free (paused, or off its route until a new one lands).
    LaunchedEffect(inNavOverview, navMode, navFreeDrawn) { if (!inNavOverview || (!navMode && !navFreeDrawn)) overviewLive[0] = false }
    remember { MapLibre.getInstance(context).also { app.vela.offline.LocalBasemapTiles.installIntoMapLibre() } }
    // D-pad-only operation (docs/dpad.md): MapLibre's MapView calls requestFocus() on
    // itself and overrides onKeyDown to handle hardware D-pad keys (DPAD_CENTER = zoom in,
    // arrows = scroll). On a keypad phone it therefore SWALLOWS every D-pad key before
    // Compose focus ever sees it — the "literally nothing happens with the D-pad" bug.
    // We drive the map through MapDpadController instead, so make the MapView (and its
    // surface child) non-focusable, unconditionally: touch gestures don't need view focus,
    // so nothing is lost, and key events now flow to the Compose focus system.
    val mapView = remember {
        // GPU-driver crash fallback (issue #95): some budget tablets' GL drivers (Samsung's
        // Android 14 update on Unisoc/Mali chips) kill the process the instant the map's GL
        // surface initializes - before the user can reach any setting. Sentinel: mark
        // "initializing" here, clear it on the first finished render (the didBecomeIdle
        // listener). Two consecutive launches dying mid-init flip the map to TEXTUREVIEW
        // rendering (`texture_render`) - a different EGL path that dodges most of these driver
        // bugs at a small perf cost - and the flag sticks until the Developer toggle clears it.
        // A healthy device clears the sentinel every launch and never accumulates a count.
        val prefs = context.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
        if (prefs.getBoolean("map_init_inflight", false)) {
            // Only a death the OS recorded as a NATIVE crash counts (that is what a GL driver
            // fault is). Anything else that ends a process before its first render used to count
            // too - a force-stop, a swipe from Recents, a low-memory kill, `adb` during testing,
            // a Java crash elsewhere in the app - and two of those flipped a healthy Pixel 4a into
            // TextureView for good, unnoticed: the renderer ran at 89% CPU and the resulting
            // judder was chased as puck jitter for weeks (2026-09-03).
            if (lastExitWasNativeCrash(context)) {
                val n = prefs.getInt("map_init_crashes", 0) + 1
                if (n >= 2) {
                    prefs.edit().putBoolean("texture_render", true).putInt("map_init_crashes", 0)
                        .putLong("texture_render_auto_ms", System.currentTimeMillis()).apply()
                } else {
                    prefs.edit().putInt("map_init_crashes", n).apply()
                }
            } else {
                prefs.edit().putInt("map_init_crashes", 0).apply()
            }
        }
        prefs.edit().putBoolean("map_init_inflight", true).apply()
        val opts = org.maplibre.android.maps.MapLibreMapOptions.createFromAttributes(context)
            .textureMode(prefs.getBoolean("texture_render", fragileGpuDefault()))
        // Open where the app already thinks it is (last known fix or the simulated point), at
        // street zoom: from MapLibre's world default the first follow flew in through every zoom.
        // A start view (Settings > Map, "Where the map opens") comes with its own zoom.
        (cameraTarget ?: myLocation)?.let { p ->
            val zoom = openZoom?.takeIf { cameraTarget != null } ?: 15.5
            opts.camera(org.maplibre.android.camera.CameraPosition.Builder().target(MLLatLng(p.lat, p.lng)).zoom(zoom).build())
        }
        MapView(context, opts).apply {
            onCreate(null)
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }

    var mapRef by remember { mutableStateOf<MapLibreMap?>(null) }
    var mapInitRequested by remember { mutableStateOf(false) }
    // Settings > Map "Tilt with two fingers" applies at once, not at the next map start.
    val tiltGestures = app.vela.ui.MapTilt.on.value
    LaunchedEffect(tiltGestures, mapRef) { mapRef?.uiSettings?.isTiltGesturesEnabled = tiltGestures }
    // "Keep north up" applies at once too. A following drive camera eases itself to north (the
    // ticker reads navNorthUpHolder); any other camera is turned back here.
    LaunchedEffect(northLock, mapRef) {
        val m = mapRef ?: return@LaunchedEffect
        m.uiSettings.isRotateGesturesEnabled = !northLock && !app.vela.ui.PipMode.active.value
        if (northLock && !(navModeHolder.value && navFollowingHolder.value) && bearingOffNorth(m.cameraPosition.bearing) > NORTH_LOCK_SLACK_DEG) {
            m.animateCamera(CameraUpdateFactory.bearingTo(0.0), 300)
        }
    }
    // A pinch may also turn the map (see the gesture settings at map start), except while a drive
    // follows the car: the bearing is the camera's there, and a turn would only swing back.
    LaunchedEffect(navMode, navFollowing, mapRef) { mapRef?.uiSettings?.isDisableRotateWhenScaling = navMode && navFollowing }
    // The frame cap of a hot drive (HeatCap). A map nothing of which can be seen (MapHidden) is not
    // capped: nothing is written to it.
    val capApplied = remember(mapView) { intArrayOf(HeatCap.UNCAPPED) }
    HeatCap.Apply(mapView, mapRef != null, driveLive, capApplied)
    // When a ticker last found the map shown again, for the frame probe's line (0 = logged).
    val shownAgainMs = remember { longArrayOf(0L) }
    fun mapShownAgain() {
        shownAgainMs[0] = android.os.SystemClock.elapsedRealtime()
    }
    // DRAWING: a finger that comes down on a drawn point owns the gesture. Dragging moves the
    // point, a plain tap removes it; anything else falls through to the map (pan, zoom, and the
    // tap that adds a point). The listener sees the touch before the map's own gestures.
    // The zoom gestures (MapZoomGestures) see what the drawing leaves. With "Smooth zoom" off they
    // are MapLibre's, and its scale listener runs the same hooks.
    // The same effect lends the voice search's retry the loaded street names (VoiceStreetRetry).
    val smoothZoom = app.vela.ui.SmoothZoom.on.value
    DisposableEffect(mapView, mapRef, smoothZoom) {
        val map = mapRef
        if (map == null) onDispose { } else {
            val streets: (LatLng, Double) -> List<String> = { c, r -> streetNamesNear(map, c, r) }
            VoiceStreetRetry.mapStreets = streets
            val grabPx = 26f * context.resources.displayMetrics.density
            val slopPx = 8f * context.resources.displayMetrics.density
            var held = -1
            var downX = 0f; var downY = 0f
            var moved = false
            val zoomHooks = object : MapZoomGestures.Listener {
                override fun onZoomBegin() {
                    scaling[0] = true
                    overviewLive[0] = false
                    browseZoomGoal[0] = Double.NaN // fingers beat a pending locate-tap zoom
                    val turn = map.gesturesManager.rotateGestureDetector
                    if (!turn.isInProgress) turn.angleThreshold = TURN_START_PINCHING_DEG
                }
                // Capture the zoom CONTINUOUSLY (not only on end) so the override is set even
                // if the end callback is missed; we keep FOLLOWING at it and never detach.
                override fun onZoom() {
                    if (navModeHolder.value) {
                        val cp = map.cameraPosition
                        navUserZoom[0] = cp.zoom
                        zoomOverride.value(true)
                        // Flatten as the pinch zooms out, while it is happening: the ticker
                        // stands aside during a gesture, and a tilted view of a whole city is
                        // what stalls (navTiltCap).
                        val cap = navTiltCap(cp.zoom)
                        if (cp.tilt > cap + 0.5) runCatching {
                            map.moveCamera(CameraUpdateFactory.tiltTo(cap))
                            navTiltEase[0] = cap
                        }
                    }
                }
                override fun onZoomEnd() {
                    if (navModeHolder.value) {
                        navUserZoom[0] = map.cameraPosition.zoom
                        zoomOverride.value(true)
                    }
                    scaling[0] = false
                    map.gesturesManager.rotateGestureDetector.angleThreshold = TURN_START_DEG
                }
                override fun following() = (navModeHolder.value && navFollowingHolder.value) || driveFollowingHolder.value
                override fun onSettle() { zoomSettling[0] = true }
            }
            val zoomGestures = if (smoothZoom) MapZoomGestures(map, mapView, zoomHooks) else null
            val scaleListener = if (smoothZoom) null else object : MapLibreMap.OnScaleListener {
                override fun onScaleBegin(detector: StandardScaleGestureDetector) = zoomHooks.onZoomBegin()
                override fun onScale(detector: StandardScaleGestureDetector) = zoomHooks.onZoom()
                override fun onScaleEnd(detector: StandardScaleGestureDetector) = zoomHooks.onZoomEnd()
            }.also { map.addOnScaleListener(it) }
            mapView.setOnTouchListener { _, ev ->
                val dots = drawDotsHolder.value
                twoDown[0] = when (ev.actionMasked) {
                    android.view.MotionEvent.ACTION_POINTER_DOWN, android.view.MotionEvent.ACTION_MOVE -> ev.pointerCount >= 2
                    android.view.MotionEvent.ACTION_POINTER_UP -> ev.pointerCount - 1 >= 2
                    else -> false // down, up, cancel: one finger or none
                }
                val drawTook = when (ev.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        held = -1
                        if (dots != null && dots.isNotEmpty()) {
                            var best = grabPx * grabPx
                            dots.forEachIndexed { i, d ->
                                val p = map.projection.toScreenLocation(MLLatLng(d.lat, d.lng))
                                val dd = (p.x - ev.x) * (p.x - ev.x) + (p.y - ev.y) * (p.y - ev.y)
                                if (dd <= best) { best = dd; held = i }
                            }
                        }
                        downX = ev.x; downY = ev.y; moved = false
                        held >= 0
                    }
                    android.view.MotionEvent.ACTION_MOVE -> if (held < 0) false else {
                        if (!moved && kotlin.math.hypot(ev.x - downX, ev.y - downY) > slopPx) moved = true
                        if (moved) map.projection.fromScreenLocation(android.graphics.PointF(ev.x, ev.y)).let { drawMove.value(held, LatLng(it.latitude, it.longitude)) }
                        true
                    }
                    android.view.MotionEvent.ACTION_UP -> if (held < 0) false else {
                        if (!moved) drawRemove.value(held)
                        held = -1; true
                    }
                    android.view.MotionEvent.ACTION_CANCEL -> if (held < 0) false else { held = -1; true }
                    else -> held >= 0 // a second finger while a point is held: ignored
                }
                drawTook || zoomGestures?.onTouch(ev) == true
            }
            onDispose {
                mapView.setOnTouchListener(null)
                zoomGestures?.release()
                scaleListener?.let { map.removeOnScaleListener(it) }
                // The switch can flip in mid-zoom, and the end of that zoom is never told.
                scaling[0] = false
                zoomSettling[0] = false
                map.gesturesManager.rotateGestureDetector.angleThreshold = TURN_START_DEG
                if (VoiceStreetRetry.mapStreets === streets) VoiceStreetRetry.mapStreets = null
            }
        }
    }
    // Ending nav returns the camera to Google's flat north-up browse view — the follow camera's
    // last bearing/tilt used to linger, which also left the compass pinned on the map (it only
    // hides facing north; user 2026-07-10). Below mapRef so the handle is in scope.
    LaunchedEffect(navMode, mapRef) {
        if (navMode) return@LaunchedEffect
        val m = mapRef ?: return@LaunchedEffect
        val cam = m.cameraPosition
        if (kotlin.math.abs(cam.bearing) > 0.5 || cam.tilt > 0.5) {
            m.animateCamera(
                org.maplibre.android.camera.CameraUpdateFactory.newCameraPosition(
                    org.maplibre.android.camera.CameraPosition.Builder(cam).bearing(0.0).tilt(0.0).build(),
                ),
                600,
            )
        }
    }
    var styleRef by remember { mutableStateOf<Style?>(null) }
    val navPuck = remember { NavPuck() }
    // Bumped when the nav ticker restarts with a fresh fix in hand: the recomposition takes that fix
    // as new and engages the puck on it (see the restart in the nav ticker's effect).
    val navReengage = remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val turnArrowCut = remember { TurnArrowCut() }
    val turnDeclutter = remember { TurnDeclutter() }
    // The cross-street bubbles this map hid because the camera left the car (ids, to put back).
    val detachedBubblesHidden = remember { ArrayList<String>() }
    // The follow-mode puck OVERLAY (see the ticker): screen position + transform, written per
    // frame by the ticker and read in the DRAW phase (graphicsLayer lambdas), so a frame costs
    // one layer redraw and no recomposition.
    val puckOverlayOn = remember { mutableStateOf(false) }
    val puckOverlayX = remember { androidx.compose.runtime.mutableFloatStateOf(Float.NaN) }
    val puckOverlayY = remember { androidx.compose.runtime.mutableFloatStateOf(Float.NaN) }
    val puckOverlayRot = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val puckOverlaySquash = remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
    val puckOverlayTilt = remember { androidx.compose.runtime.mutableFloatStateOf(0f) } // degrees, for the 3D icons
    // The heading and tilt the 3D icons are drawn at, in PuckMesh.STEP_DEG steps: the follow camera
    // turns the heading relative to it by a few hundredths of a degree every frame on a straight,
    // and a new value redrew every face of the model. The flat arrow turns by the exact value.
    val puckMeshRot = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val puckMeshTilt = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val puckOverlayHidLayer = remember { booleanArrayOf(false) } // ME_ARROW_LAYER hidden for the overlay
    fun showPuckOverlay(style: Style, x: Float, y: Float, relBearing: Double, tiltDeg: Double) {
        puckOverlayX.floatValue = x
        puckOverlayY.floatValue = y
        puckOverlayRot.floatValue = ((relBearing.toFloat() % 360f) + 360f) % 360f
        puckOverlaySquash.floatValue = kotlin.math.cos(Math.toRadians(tiltDeg)).toFloat().coerceIn(0.2f, 1f)
        puckOverlayTilt.floatValue = tiltDeg.toFloat()
        puckMeshRot.floatValue = PuckMesh.step(puckOverlayRot.floatValue)
        puckMeshTilt.floatValue = PuckMesh.step(tiltDeg.toFloat())
        if (!puckOverlayOn.value) puckOverlayOn.value = true
        if (!puckOverlayHidLayer[0]) {
            puckOverlayHidLayer[0] = true
            puckOverlayOwnsArrow = true
            style.getLayer(ME_ARROW_LAYER)?.setProperties(PropertyFactory.visibility(Property.NONE))
        }
    }
    fun dropPuckOverlay() {
        if (puckOverlayOn.value) puckOverlayOn.value = false
        lastPuckScreen[0] = Float.NaN
        lastPuckScreen[1] = Float.NaN
        if (puckOverlayHidLayer[0]) {
            puckOverlayHidLayer[0] = false
            puckOverlayOwnsArrow = false
            lastMeLayerKey = null // applyData re-derives the symbol puck's visibility on its next pass
            styleRef?.let { st ->
                // The source was not fed while the overlay drew (see the ticker), so put the symbol
                // where the arrow last was before showing it.
                navPuck.drawn?.let { setMeSource(st, it, navPuck.displayBearing) }
                st.getLayer(ME_ARROW_LAYER)?.setProperties(PropertyFactory.visibility(Property.VISIBLE))
            }
        }
    }
    var appliedStyleKey by remember { mutableStateOf<String?>(null) }
    // A map created on its start view (openZoom) is already framed where it should be. Three
    // things otherwise move the camera in the first second of every launch, each to the fix or
    // to the default zoom: the camera pass's first run of the recenter branch and of the target
    // fly below, and the launch-center effect. All three start as already done.
    val startFramed = remember { openZoom != null && cameraTarget != null }
    var lastCameraTarget by remember { mutableStateOf<LatLng?>(if (startFramed) cameraTarget else null) }
    var lastInsetPx by remember { mutableStateOf(if (startFramed) 0 else -1) }
    var lastFittedRouteKey by remember { mutableStateOf<Int?>(null) }
    var lastFittedTransitKey by remember { mutableStateOf<Int?>(null) }
    // Whole-trip coords for the chooser fit; during transit NAV the fit narrows to the guided
    // leg's own coords (falling back to the whole trip when a leg carries no geometry).
    val transitPrevCoords = remember(transitPreview, transitNavLeg) {
        val all = transitPreviewCoords(transitPreview)
        val leg = transitNavLeg?.let { transitLegCoords(transitPreview, it) }
        if (!leg.isNullOrEmpty()) leg else all
    }
    val transitFitCoords = transitPrevCoords.ifEmpty { tripEndpoints }
    var lastRecenterTick by remember { mutableStateOf(if (startFramed) recenterTick else -1) }
    var lastFittedMarkersKey by remember { mutableStateOf<Int?>(null) }
    var lastPreviewTarget by remember { mutableStateOf<LatLng?>(null) }
    // The last Street View pano POSITION the camera eased to - re-ease on a walk, not per yaw frame.
    var lastSvPos by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    // The last fix we actually re-pointed the nav camera at, so we can skip the
    // redundant re-animations that make the follow shimmer/lag (see the nav branch).
    var lastNavTarget by remember { mutableStateOf<LatLng?>(null) }
    var lastNavBearing by remember { mutableStateOf<Float?>(null) }
    // Re-arm the pre-engage nav camera whenever follow is REGAINED (the re-center tap): its
    // moved-4m/turned-2deg gate compares against the last fix it used, so a stationary driver
    // who panned away and tapped re-center matched "nothing changed" and the camera never came
    // back (user 2026-07-14). Nulling the baselines makes the next pass move unconditionally.
    LaunchedEffect(navFollowing) {
        if (navFollowing) { lastNavTarget = null; lastNavBearing = null }
    }
    val routeCum = remember(routePolyline) { cumLengths(routePolyline) }
    // The ARROW SITS ON THE DRAWN LINE and takes its HEADING from a smoothed copy of it
    // (2026-10-07). The copy has short jogs around a median or an island straightened
    // (2026-10-03), so the arrow and the camera do not turn into a jog and back out of it. The
    // arrow rode that copy too, which put it up to 12 m off the line wherever one was straightened:
    // the line stays on the carriageway, because straightened it sat on the median. `puckAt` maps
    // a distance on the drawn line to the same place on the copy.
    val puckLine = remember(routePolyline) { app.vela.core.nav.RouteSmoothing.straightenJogs(routePolyline) }
    val puckCum = remember(puckLine) { cumLengths(puckLine) }
    val puckAt = remember(puckLine) { app.vela.core.nav.RouteSmoothing.alongOriginal(routePolyline, puckLine) }

    // CROSS-STREET-ONLY nav labels (user 2026-07-16: "only show roads we are on or that we
    // directly cross"). Once per 400 m quantum of progress (the loop ticks every 2 s), take the loaded
    // transportation_name features, keep the streets that CROSS or T into the route within a window
    // of 200 m behind to 2,200 m past the quantum, and upload one callout point per street. This is what kills both the parallel-street callouts AND the "ghosts": the
    // include set only changes as the drive progresses, so symbols stop churning through
    // MapLibre's placement fade. The query runs at most once per tick on the main thread (cheap,
    // loaded tiles only); the geometry math runs off it. An empty QUERY (tiles not loaded yet)
    // leaves the previous filter alone; an empty CROSSER set legitimately hides the tier.
    val labelExcludeHolder = rememberUpdatedState(navLabelExclude)
    val navFurniture = remember(trafficControls, flockCameras, speedCameras, wazePolice) {
        trafficControls.map { it.loc } + flockCameras.map { it.loc } + speedCameras.map { it.loc } + wazePolice.map { it.loc }
    }
    val navFurnitureHolder = rememberUpdatedState(navFurniture)
    val upcomingRoadsHolder = rememberUpdatedState(navUpcomingRoads)
    val navRoadLatinHolder = rememberUpdatedState(onNavRoadLatin)
    LaunchedEffect(navMode, routePolyline, styleRef) {
        val style = styleRef ?: return@LaunchedEffect
        if (!navMode || routePolyline.size < 2) return@LaunchedEffect
        resetNavLabelsForLine(style)
        var lastApplied: List<String>? = null
        // QUANTIZED (2026-07-16, the "camera dropping frames since the bubbles" report): the
        // first cut ran the query every 4 s and re-filtered whenever the sliding window moved a
        // name in or out - querySourceFeatures materializes every loaded road-name feature on
        // the MAIN thread, and each setFilter re-runs symbol placement, so the pass itself was
        // a periodic frame hitch. Now the window snaps to 400 m quanta of progress: the whole
        // pass (query + geometry + setFilter) runs only when the drive crosses into a new
        // quantum or the upcoming turn targets change - once per ~400 m instead of 15x/minute -
        // and the query carries a class filter so far fewer features are materialized at all.
        var lastQuantum = Long.MIN_VALUE
        var lastUpcoming: List<String>? = null
        // Accumulate local-name -> basemap Latin name across the whole drive (issue #184). Grows as
        // tiles for upcoming roads load; emitted to the VM (voice + banner) only when it gains entries.
        val latinAcc = HashMap<String, String>()
        val classFilter = Expression.match(
            Expression.get("class"), Expression.literal(false),
            *(NAV_LABEL_MAJOR_CLASSES + NAV_LABEL_SLOW_CLASSES).map { Expression.stop(it, true) }.toTypedArray(),
        )
        // While the romanized-name dict is still GROWING (an area's higher-zoom tiles loading in), we
        // re-query every 2 s tick; once it settles (STALE_TICKS with no new name) we stop until the
        // next quantum. This resolves a local road's real name within a couple seconds of its
        // nav-zoom tile loading instead of waiting a full 400 m - the route-overview tile that is
        // loaded when a drive STARTS carries only major road names, so the first turn onto a minor
        // road would otherwise speak the ICU skeleton (issue #184). The expensive crossing geometry
        // stays per-quantum, so this never puts a heavy pass on the every-frame path.
        // The dict only exists for names in another script: where a full pass over the loaded
        // roads adds nothing and the dict is still EMPTY, the region's names are all Latin and the
        // warm-up has nothing to warm, so the tick settles at once (2026-10-03). The query itself
        // is a blocking render-thread round trip that materializes every loaded road name on the
        // main thread (4a at the nav zoom: 100-430 features, 14-58 ms, and a 50 ms frame each time),
        // and the three-tick warm-up ran it three times per 400 m on every Latin-script drive.
        // One callout point per crossing street (the pass below, and again when the camera's zoom
        // settles at another distance level, XLabelScale).
        // Each street keeps the side and rung it was placed on ([XLabelPick]): a rescale or the next
        // pass slides its bubble along the street. Picked afresh, a bubble could jump across the
        // road, and a moved bubble pops where a matched one fades.
        var keptPicks: Map<String, XLabelPick> = emptyMap()
        suspend fun placeLabels(
            feats: List<Feature>, window: List<LatLng>, avoidHere: List<LatLng>, exclude: List<String>, upcoming: List<String>, scale: Double,
        ): LinkedHashMap<String, Feature> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val out = LinkedHashMap<String, Feature>()
            val keep = keptPicks
            val picks = HashMap<String, XLabelPick>()
            // Matched as one street however it is spelled: the route's "W Covell Blvd" is the map's
            // "West Covell Boulevard" (xlabelKey).
            val excludeKeys = exclude.mapTo(HashSet(), ::xlabelKey)
            val upcomingKeys = upcoming.mapTo(HashSet(), ::xlabelKey)
            for (f in feats) {
                val name = runCatching { f.getStringProperty("name") }.getOrNull() ?: continue
                if (name.isBlank() || name in out) continue
                val key = xlabelKey(name)
                if (key in excludeKeys) continue
                val ref = runCatching { f.getStringProperty("ref") }.getOrNull()
                if (ref != null && ref in exclude) continue
                val cls = runCatching { f.getStringProperty("class") }.getOrNull() ?: continue
                val tier = when (cls) {
                    in NAV_LABEL_MAJOR_CLASSES -> "major"
                    in NAV_LABEL_SLOW_CLASSES -> "minor"
                    else -> continue
                }
                val geom = f.geometry() ?: continue
                val lines: List<List<org.maplibre.geojson.Point>> = when (geom) {
                    is org.maplibre.geojson.LineString -> listOf(geom.coordinates())
                    is org.maplibre.geojson.MultiLineString -> geom.coordinates()
                    else -> emptyList()
                }
                // Proper crossings OR a T-junction endpoint on the route (arterials
                // are T-heavy); a next-turn target gets a wider touch radius because
                // it meets the route at a shared vertex the crossing test can miss.
                val touch = if (key in upcomingKeys) 60.0 else 25.0
                val pick = lines.firstNotNullOfOrNull { pts ->
                    crossLabelPoint(pts.map { it.longitude() to it.latitude() }, window, touch, avoidHere, scale, keep[name])
                } ?: continue
                picks[name] = pick
                val at = pick.lng to pick.lat
                // Null = the point did not project onto the route; leave the
                // property OFF so the layer's coalesce keeps the callout rather
                // than treating it as "already passed" (which hid whole streets).
                val atM = app.vela.core.nav.RouteProjection.alongMeters(
                    routePolyline, routeCum, LatLng(at.second, at.first), 400.0,
                )
                out[name] = Feature.fromGeometry(Point.fromLngLat(at.first, at.second)).apply {
                    addStringProperty("name", name)
                    addStringProperty("tier", tier)
                    // Where this callout sits along the route, so the layer can drop it
                    // the moment the puck is past it (user 2026-09-17: bubbles hung
                    // behind the car and ran into the bottom bar).
                    atM?.let { addNumberProperty(NAV_XLABEL_AT_PROP, it) }
                    runCatching { f.getStringProperty("name:en") }.getOrNull()?.let { addStringProperty("name:en", it) }
                    runCatching { f.getStringProperty("name:latin") }.getOrNull()?.let { addStringProperty("name:latin", it) }
                }
                if (out.size >= 60) break
            }
            keptPicks = picks
            out
        }
        class PlacedPass(val feats: List<Feature>, val window: List<LatLng>, val avoid: List<LatLng>, val exclude: List<String>, val upcoming: List<String>)
        var placedPass: PlacedPass? = null
        var placedScale = 1.0
        val xScale = XLabelScale()
        var dictStaleTicks = 0
        var emptyPassTicks = 0 // consecutive quantum passes that placed no label (tiles still loading)
        while (true) {
            MapHidden.awaitShown(mapLifecycle) // its query waits on the render thread; nobody sees the result
            val quantum = (navPuck.progressM / 400.0).toLong()
            val upcomingNow = upcomingRoadsHolder.value
            val quantumChanged = quantum != lastQuantum || upcomingNow != lastUpcoming
            if (quantumChanged) { dictStaleTicks = 0; emptyPassTicks = 0 } // new area: re-warm the dict as its tiles land
            if (quantumChanged || dictStaleTicks < 3) {
                // A style reload (satellite, the map look, light or dark, mid-drive from the step
                // list) kills this style before the effect restarts on the new one, and any call
                // on it throws. Stop here; the new style starts its own loop.
                if (!style.isFullyLoaded) return@LaunchedEffect
                val src = basemapSrc(style)?.let { style.getSource(it) } as? VectorSource
                // ZOOMED OUT, the pass is skipped (2026-10-04, a Pixel 9 at about 1 fps while
                // looking around a zoomed-out map mid-drive): the query hands back every road
                // name in every loaded tile, on the main thread, and a view that takes in a
                // metro holds tens of thousands. No callout draws that far out anyway. The
                // quantum is left open, so the pass runs as soon as the view is close again.
                val camZoom = mapRef?.cameraPosition?.zoom ?: 0.0
                if (camZoom < NAV_LABEL_PASS_MIN_ZOOM && !NAV_LABEL_PASS_PROBE) { kotlinx.coroutines.delay(2_000); continue }
                val passT0 = android.os.SystemClock.elapsedRealtime()
                val feats = if (src != null) runCatching {
                    src.querySourceFeatures(arrayOf("transportation_name"), classFilter)
                }.getOrNull().orEmpty() else emptyList()
                (android.os.SystemClock.elapsedRealtime() - passT0).let { ms ->
                    if (ms >= 40) android.util.Log.d("VelaNavLabels", "road-name query: ${feats.size} features in $ms ms at z=${"%.1f".format(camZoom)}")
                    if (ms >= 100) MapPerf.slowPass("road names (${feats.size})", ms)
                }
                if (feats.isNotEmpty()) {
                    // DICT (cheap: two string props per feature): capture each named road's romanized
                    // alias once. Runs every qualifying tick so names resolve as tiles load.
                    val latinBefore = latinAcc.size
                    for (f in feats) {
                        val name = runCatching { f.getStringProperty("name") }.getOrNull() ?: continue
                        if (name.isBlank() || name in latinAcc) continue
                        latinAliasOf(f, name)?.let { latinAcc[name] = it }
                    }
                    if (latinAcc.size != latinBefore) {
                        navRoadLatinHolder.value(HashMap(latinAcc))
                        dictStaleTicks = 0
                    } else if (latinAcc.isEmpty()) {
                        dictStaleTicks = 3 // a Latin-script region: nothing to warm (see above)
                    } else {
                        dictStaleTicks++
                    }
                    // LABEL crossing + setFilter (the expensive geometry pass): only per quantum.
                    if (quantumChanged) {
                        // Window of route geometry around the current QUANTUM (not the live puck, so
                        // the include set is byte-stable between quanta): a little behind, ~2 km ahead.
                        val fromM = quantum * 400.0 - 200.0
                        val toM = quantum * 400.0 + 2200.0
                        val window = ArrayList<LatLng>()
                        for (k in routePolyline.indices) {
                            if (routeCum[k] in fromM..toM) window.add(routePolyline[k])
                        }
                        if (window.size >= 2) {
                            // The furniture near this window (drawn lights, stop signs, cameras).
                            val wLatLo = window.minOf { it.lat } - 0.002; val wLatHi = window.maxOf { it.lat } + 0.002
                            val wLngLo = window.minOf { it.lng } - 0.003; val wLngHi = window.maxOf { it.lng } + 0.003
                            val avoidHere = navFurnitureHolder.value.filter { it.lat in wLatLo..wLatHi && it.lng in wLngLo..wLngHi }
                            val exclude = labelExcludeHolder.value
                            val upcoming = upcomingRoadsHolder.value
                            // The level in force, so a pass alone does not change the distances.
                            val scale = if (xlabelFixed()) 1.0 else xScale.current(camZoom)
                            val points = placeLabels(feats, window, avoidHere, exclude, upcoming, scale)
                            placedPass = PlacedPass(feats, window, avoidHere, exclude, upcoming)
                            placedScale = scale
                            val names = points.keys.toList()
                            navLabelFeatures = points.values.toList()
                            if (names != lastApplied) {
                                lastApplied = names
                                runCatching {
                                    style.getSourceAs<GeoJsonSource>(NAV_XLABEL_SRC)
                                        ?.setGeoJson(FeatureCollection.fromFeatures(points.values.toList()))
                                    // The new set's window starts behind the car: move the cut up to
                                    // the puck with it, so nothing already passed shows for a beat.
                                    resetNavLabelCut(style, navPuck.progressM)
                                }
                            }
                            // Mark the quantum done only after a usable pass, so an early empty
                            // query (tiles still loading) retries on the next tick. A pass that
                            // found the roads but placed NO label is not usable either: the cross
                            // streets' tiles often land a beat later, and the quantum being marked
                            // done held the map label-less until the next 400 m (user 2026-09-17,
                            // "they don't show up until I pan a little").
                            if (points.isNotEmpty() || emptyPassTicks >= 4) {
                                emptyPassTicks = 0
                                lastQuantum = quantum
                                lastUpcoming = upcomingNow
                            } else {
                                emptyPassTicks++
                            }
                        }
                    }
                }
            }
            // Between passes: the camera's zoom picks the bubbles' distance level (XLabelScale), and
            // they are placed again from the last pass's streets when the level changes.
            repeat((2_000L / NAV_XLABEL_RESCALE_MS).toInt()) {
                kotlinx.coroutines.delay(NAV_XLABEL_RESCALE_MS)
                val pass = placedPass ?: return@repeat
                val z = mapRef?.cameraPosition?.zoom ?: return@repeat
                val sc = if (xlabelFixed()) 1.0 else xScale.update(z, android.os.SystemClock.uptimeMillis())
                if (sc == placedScale) return@repeat
                placedScale = sc
                val pts = placeLabels(pass.feats, pass.window, pass.avoid, pass.exclude, pass.upcoming, sc)
                if (pts.isEmpty()) return@repeat
                navLabelFeatures = pts.values.toList()
                runCatching {
                    style.getSourceAs<GeoJsonSource>(NAV_XLABEL_SRC)?.setGeoJson(FeatureCollection.fromFeatures(pts.values.toList()))
                    val names = pts.keys.toList()
                    if (names != lastApplied) { lastApplied = names; resetNavLabelCut(style, navPuck.progressM) }
                }
            }
        }
    }
    // Accelerometer feed for the puck's speed Kalman — collected only during nav, written into a
    // PLAIN array (not compose state: sensor-rate updates through MutableState would recompose
    // the world 60×/s; the frame ticker below reads it directly instead).
    // The passed-callout cut and the fade-out run on their own short tick (2026-09-25): on the 2 s
    // label loop a bubble could hang up to two seconds past its cut, then vanish in one frame.
    val navBarTopHolder = rememberUpdatedState(navBarTopPx)
    LaunchedEffect(navMode, routePolyline, styleRef) {
        val style = styleRef ?: return@LaunchedEffect
        if (!navMode || routePolyline.size < 2) return@LaunchedEffect
        val margin = 28f * context.resources.displayMetrics.density
        while (true) {
            MapHidden.awaitShown(mapLifecycle)
            runCatching {
                val map = mapRef
                val w = mapView.width.toFloat()
                val h = mapView.height.toFloat()
                val barTop = navBarTopHolder.value.takeIf { it > 0f } ?: h
                applyNavLabelProgress(
                    style, navPuck.progressM, android.os.SystemClock.uptimeMillis(),
                    zoom = { map?.cameraPosition?.zoom ?: 17.0 },
                    offScreen = { lat, lng ->
                        val p = map?.projection?.toScreenLocation(org.maplibre.android.geometry.LatLng(lat, lng))
                        p == null || p.y > barTop - margin || p.y > h || p.x < -margin || p.x > w + margin
                    },
                )
            }
            kotlinx.coroutines.delay(NAV_XLABEL_TICK_MS)
        }
    }
    val motionProvider = remember { app.vela.core.location.MotionProvider(context) }
    val worldAccel = remember { floatArrayOf(0f, 0f) }
    val worldAccelAt = remember { longArrayOf(0L) } // elapsedRealtime of its last reading
    // NOT during a replay (2026-07-16): the trace's fixes are synthetic, but this feed is the
    // phone's REAL accelerometer - a handset sitting on a desk fed live sensor noise into the
    // Kalman while the trace played, and the puck jittered "very slightly all over" (and the
    // camera, which follows it). Replays dead-reckon on the recorded speeds alone.
    LaunchedEffect(navMode, replaying) {
        worldAccel[0] = 0f
        worldAccel[1] = 0f
        if (!navMode || replaying) return@LaunchedEffect
        DriveLive.sensorsWanted(mapLifecycle).collectLatest { on ->
            if (on) motionProvider.worldAccel().collect { a ->
                worldAccel[0] = a[0]
                worldAccel[1] = a[1]
                worldAccelAt[0] = android.os.SystemClock.elapsedRealtime()
            }
        }
    }

    // The car's rate of turn for the gyroscope-turned arrow (GyroTurn, Settings > Diagnostics):
    // [rate in deg/s, elapsedRealtime of the reading, 1 when it is played from a nav trace]. Only
    // while that switch is on in a live drive. With the adb dial gyroTrace the rate is a recorded
    // trace's, played by time (YawSource), for a mock drive on a phone lying still.
    val gyroYaw = remember { doubleArrayOf(Double.NaN, 0.0, 0.0) }
    LaunchedEffect(navMode, replaying, app.vela.ui.GyroTurn.on.value) {
        gyroYaw[0] = Double.NaN
        gyroYaw[2] = 0.0
        if (!navMode || replaying || !app.vela.ui.GyroTurn.on.value) return@LaunchedEffect
        val played = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.vela.ui.YawSource.playback(context) }
        gyroYaw[2] = if (played != null) 1.0 else 0.0
        DriveLive.sensorsWanted(mapLifecycle).collectLatest { on ->
            gyroYaw[0] = Double.NaN
            if (on) app.vela.ui.YawSource.rates(motionProvider.yawRate(), played).collect { r ->
                gyroYaw[0] = r.toDouble()
                gyroYaw[1] = android.os.SystemClock.elapsedRealtime().toDouble()
            }
        }
    }

    // Declutter POIs during turn-by-turn (Google-style): POI labels re-run symbol collision on
    // every nav camera rotate/zoom and pop in and out at zoom thresholds. Hide ALL POI tiers
    // while navigating (keeping even the top rank still left labels flickering at the threshold)
    // for a clean nav map, and restore on exit. Keyed on styleRef so it re-applies after a style
    // (re)load (dark/light flip), which recreates the layers at default visibility.
    // Drive start: the places layers stay off through the fly-in (see placesNavHold). Its own
    // effect, keyed on the drive alone: a style reload mid-hold rebuilds the layers through
    // applyOpenPlacesHidden, which reads the flag, and ending the drive early releases it.
    // The building-overlay gate during a drive. Its other triggers are camera-idle events, which
    // a follow camera never produces, so a drive that began from the route overview (below z16,
    // where the gate does nothing) kept the footprints hidden to the end: a street OSM has no
    // buildings for drew none (user 2026-09-30). Asked every few seconds; the gate itself probes
    // only when the car has entered a new ~550 m cell.
    LaunchedEffect(navMode) {
        if (!navMode) return@LaunchedEffect
        ovlGateKey[0] = ""
        kotlinx.coroutines.delay(NAV_OVL_FIRST_MS)
        while (true) {
            MapHidden.awaitShown(mapLifecycle)
            ovlGateHook[0]?.invoke()
            kotlinx.coroutines.delay(NAV_OVL_TICK_MS)
        }
    }
    LaunchedEffect(driveLive && navDriveMode) {
        if (!(driveLive && navDriveMode)) return@LaunchedEffect
        placesNavHold = true
        styleRef?.let { applyOpenPlacesHidden(it) }
        try {
            kotlinx.coroutines.delay(NAV_PLACES_HOLD_MS)
        } finally {
            placesNavHold = false
            styleRef?.let { applyOpenPlacesHidden(it) }
        }
    }
    LaunchedEffect(driveLive, navDriveMode, styleRef, topographyOn) {
        val style = styleRef ?: return@LaunchedEffect
        val vis = if (driveLive) Property.NONE else Property.VISIBLE
        runCatching {
            listOf("poi_r1", "poi_r7", "poi_r20", "poi_transit", OSM_STATIONS_LAYER).forEach { id ->
                style.getLayer(id)?.setProperties(PropertyFactory.visibility(vis))
            }
        }
        // This write races applyData's ambient/search suppression of the same layers: forcing
        // VISIBLE on nav end while its gate still says NONE left doubled icons until the next
        // state flip. Nulling the gate makes the next applyData frame re-assert the right value.
        lastOsmPoiVis = null; lastOsmParkVis = null; lastPreviewTransitHidden = null
        lastPoiFuelOnly = null
        // Stop signs + lights are a NAV aid from z15.4 — a hair UNDER the nav camera's 15.5 zoom
        // floor, so they can't blink out at highway speed (the old 16 sat above the floor and the
        // icons vanished exactly when the auto-zoom pulled back, half of issue #248). On the browse
        // map they used to hold back until 17.5, which is nearly on top of a junction: zooming in
        // while browsing showed nothing until you were practically parked (user 2026-09-18), so
        // they moved to the fetch zoom (16). That proved too early once every street was named
        // (user 2026-10-03): browsing now shows them from CONTROLS_BROWSE_SHOW_ZOOM, where the
        // scale bar reads about 50 ft, Google's level. The fetch stays at 16, so they are already
        // loaded when the zoom reaches them.
        runCatching {
            val minZ = if (driveLive) 15.4f else CONTROLS_BROWSE_SHOW_ZOOM
            (style.getLayer(CONTROLS_LAYER))?.minZoom = minZ
            (style.getLayer(CONTROLS_CLAIM_LAYER))?.minZoom = minZ
        }
        // Bus-stop icons + their name labels are browse furniture, not a driving aid — hide the
        // canonical GTFS stops layer during turn-by-turn (user drive 2026-07-14) and restore on
        // exit. The per-viewport stop FETCH is also skipped while navigating (MapViewModel).
        runCatching {
            style.getLayer(TRANSIT_STOPS_LAYER)
                ?.setProperties(PropertyFactory.visibility(if (driveLive) Property.NONE else Property.VISIBLE))
        }
        // CAR-MODE strip (drive nav only, 2026-07-16 - the battery report): basemap highway
        // shields (a wall of badges including the other carriageway's; the banner's chips carry
        // the route refs), bike/trail accent lines, hillshade, the transit-lines accent, and the
        // address-overlay number layers (their minZoom arms at 17 during slow nav, fetching tiles
        // for labels nobody reads while driving - the VM also skips their per-viewport refresh
        // while DRIVE-navigating). Walking and biking keep all of it: a bike route NEEDS the bike
        // accents and a walk to an address needs the house numbers - only the car declutters this
        // hard. Every one is a plain-visibility layer with no competing owner, so a blanket
        // restore on nav end is safe (ensureTransit adds/removes its layer by the toggle - a
        // missing layer just no-ops here).
        //
        // THE HILLSHADE IS NOT IN THAT LIST, and must not be (issue #261). It is the one layer
        // here whose visibility has a SECOND owner - the Settings > Map "Topography" toggle,
        // which ensureTopography applies to a layer that is always present. This effect runs at
        // startup with navMode false, so a blanket restore turned terrain relief ON for everyone
        // regardless of the pref; flipping the toggle then hid it "correctly" and the bug looked
        // session-specific. Restore it to the TOGGLE instead, and key the effect on it so a flip
        // mid-drive is not lost.
        val dvis = if (driveLive && navDriveMode) Property.NONE else Property.VISIBLE
        runCatching {
            ensureTopography(style, topographyOn && !(driveLive && navDriveMode))
        }
        val driveSet = driveLive && navDriveMode && navTapPlaces
        if (driveSet != placesNavDriveSet) {
            placesNavDriveSet = driveSet
            applyOpenPlacesHidden(style)
        }
        if (placesNavFuelOnly != (driveLive && navDriveMode && !navTapPlaces)) {
            placesNavFuelOnly = driveLive && navDriveMode && !navTapPlaces
            applyOpenPlacesHidden(style)
        }
        runCatching {
            (
                listOf(
                    "highway-shield-non-us", "highway-shield-us-interstate", "road_shield_us", "highway_ref",
                    "vela-bikeroutes", "vela-trails", TRANSIT_LAYER,
                    // Neighborhood/hamlet titles (2026-07-16): the read-by-nobody label tier.
                    // WATER names deliberately STAY (user 2026-07-16: liked them, and rivers are
                    // real landmarks - Google keeps major water names in nav too; a viewport has
                    // a handful at most, so the cost is noise). Town/city/state stay likewise.
                    "label_other", "label_village",
                ).mapNotNull { style.getLayer(it) } +
                    // Every look's one-way arrows (2026-09-29): a symbol every few dozen meters
                    // along every one-way street from z16, the nav zoom; the route line says which
                    // way to go.
                    MapLayerOrder.ONE_WAY_ARROWS.mapNotNull { style.getLayer(it) } +
                    style.layers.filter { it.id.startsWith("vela-addr-") }
                ).forEach { it.setProperties(PropertyFactory.visibility(dvis)) }
        }
        // Water names along a line read level while driving, so they cannot flip (DriveWaterLabels).
        runCatching { DriveWaterLabels.apply(style, driveLive && navDriveMode) }
    }

    // Open building-footprint overlays (Microsoft, ODbL — PMTiles): render each region's footprints in a fill
    // layer BENEATH the OSM `building` layer, so it only fills GAPS where OSM is thin (a suburb the Microsoft→OSM
    // import missed) — OSM draws on top where it has data. Each entry is a full `pmtiles://` URI: `file://` for a
    // downloaded region (offline), or `https://` for the region in view that isn't downloaded — MapLibre 11.7+
    // streams that one via PMTiles HTTP range requests, fetching only the visible tiles, so footprints appear
    // with no download. Keyed on styleRef (re-add after a style reload) + darkTheme (fill matches the themed OSM
    // building color, indistinguishable from a real OSM footprint).
    // ---- Idle building warm-up (2026-07-23) ----------------------------------------------------
    // Zooming to street level waited a beat for the building-overlay PMTiles range-fetches (the
    // z15/16 footprint tiles only start downloading once the camera is already there). When the
    // browse map has been SITTING STILL a moment at a mid zoom, warm the landing area ahead of
    // time: an off-screen MapSnapshotter render of ONLY the overlay sources at z16 pulls exactly
    // those tiles through MapLibre's shared ambient cache (the same file source the live map
    // reads - the Android Auto renderer already relies on that sharing), so the later zoom paints
    // from cache. Disk cache, not RAM; one warm per area bucket; canceled the moment the camera
    // moves; browse-map only. The 2.5 s idle delay keeps it far behind the POI fetch and the
    // overlay gate probes, so it never competes with visible work.
    val warmHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val warmPending = remember { arrayOf<Runnable?>(null) }
    val warmSnapshotter = remember { arrayOf<org.maplibre.android.snapshotter.MapSnapshotter?>(null) }
    val warmDoneBuckets = remember { HashSet<Long>() }
    val warmCtx = rememberUpdatedState(Pair(buildingOverlays, navMode))
    DisposableEffect(Unit) {
        onDispose {
            warmPending[0]?.let { warmHandler.removeCallbacks(it) }
            warmSnapshotter[0]?.cancel(); warmSnapshotter[0] = null
        }
    }

    // Deep satellite imagery (issue #244): the base source is capped at z19, so past that the
    // renderer stretched the z19 tile. Where the VM's availability probe found deeper Esri tiles,
    // a second raster layer serves them; where Esri tops out, Google's imagery tiles fill the deep
    // zooms instead. Both slot directly above the base imagery, below the ghost roads + labels.
    LaunchedEffect(satelliteOn, satDeep, styleRef) {
        val style = styleRef ?: return@LaunchedEffect
        // -1 is the Google imagery fallback where Esri tops out; without Google, no deep layer.
        runCatching { ensureSatelliteDeep(style, satelliteOn, SatDeep.forStyle(satDeep, app.vela.ui.GoogleFree.on.value)) }
    }

    // Transit itinerary preview (issue #233): draw/clear the expanded chooser row's legs.
    val transitShapesVersion = TransitShapes.version.intValue
    LaunchedEffect(transitPreview, styleRef, transitShapesVersion) {
        val style = styleRef ?: return@LaunchedEffect
        runCatching { ensureTransitPreview(style, transitPreview) }
    }

    LaunchedEffect(buildingOverlays, styleRef, darkTheme) {
        val style = styleRef ?: return@LaunchedEffect
        // runCatching the enumerations too: the style can die between the null-check and this walk
        // (theme flip mid-effect), and a dead style throws on ANY access, not just mutation.
        runCatching { style.layers.filter { it.id.startsWith("vela-ovl-") }.forEach { style.removeLayer(it) } }
        runCatching { style.sources.filter { it.id.startsWith("vela-ovl-src-") }.forEach { style.removeSource(it) } }
        // MUST equal the OSM `building` fill/outline in applyDark/applyLight AND
        // applyClassicDark/applyClassicLight, or the Microsoft-only footprints read as a second
        // building color beside the OSM ones. This pair is keyed on darkTheme but ALSO has to honor
        // the Modern/Classic palette: it was hardcoded to Modern, so switching to Classic left the
        // overlay houses Google-navy while the OSM ones went gray ("houses still bluish in classic",
        // user 2026-07-12). MapColors.current() feeds the styleKey, so a palette switch reloads the
        // style and re-runs this effect; reading classic() here picks up the new palette.
        val classic = app.vela.ui.MapColors.classic()
        val contrast = app.vela.ui.MapColors.contrast()
        val fill = when {
            classic && darkTheme -> "#383d45" // == applyClassicDark building
            classic -> "#dde1e7"              // == applyClassicLight building
            contrast && darkTheme -> CONTRAST_DARK.building
            darkTheme -> MODERN_DARK.building
            else -> "#e2e3e9"                 // == applyLight building
        }
        val line = when {
            classic && darkTheme -> "#464c56"
            contrast && darkTheme -> CONTRAST_DARK.buildingLine
            darkTheme -> MODERN_DARK.buildingLine
            else -> "#c4c9d1" // classic-light + modern-light share this outline
        }
        val below = runCatching { MapLayerOrder.buildingOverlay(StyleStack(style)) }.getOrNull() ?: MapLayerOrder.Slot.Top // beneath OSM buildings so they win wherever OSM has them
        prefetchStreamed(buildingOverlays)
        buildingOverlays.forEachIndexed { i, uri ->
            runCatching {
                val srcId = "vela-ovl-src-$i"
                style.addSource(overlaySource(srcId, uri) ?: return@runCatching) // pmtiles://file:// straight to MapLibre, https:// through Vela's reader
                val layer = FillLayer("vela-ovl-$i", srcId).apply {
                    setSourceLayer("building") // the tippecanoe layer name (build-overlay-region.sh: -l building)
                    setMinZoom(16f) // match the OSM `building` layer: footprints only at close (Google-like ~250ft) zoom, where the density gate can also compare accurately
                    // Born HIDDEN. The density gate reveals the overlay only after it has confirmed
                    // OSM is actually sparse here. Visible-by-default did it the other way round -
                    // MS painted immediately on every load and got yanked once the gate caught up
                    // ("loading ms first then pulling it away", user 2026-07-17). Worst case now is
                    // a beat with no footprints in a true gap, which reads as normal tile loading.
                    setProperties(
                        PropertyFactory.fillColor(fill),
                        PropertyFactory.fillOutlineColor(line),
                        PropertyFactory.visibility(Property.NONE),
                    )
                }
                style.place(layer, below)
            }
        }
        ovlGateKey[0] = "" // fresh layers -> stale verdict; next idle/render pass re-evaluates
        overlayGateHidden = true // born hidden at opacity 0, so the gate's first reveal fades in
        applyBuildingFloor(StyleHost(style)) // a drive's far tiles keep the new layers' houses too
    }

    // Posted-speed-limit overlay (OSM maxspeed PMTiles, streamed): an INVISIBLE-but-queryable line layer.
    // We never draw it, but a wide-ish line means queryRenderedFeatures under the puck reliably hits the
    // road segment, and reading its `maxspeed` tag gives the "Speed B" online limit without a downloaded
    // routing graph. minZoom low so it's present at nav/free-drive zoom (z16 tiles overzoom).
    // ONLY added while speedOverlayOn (driving/nav) - the poll reads it only then, and adding it during a
    // plain browse was pure overhead AND rendered a BLACK stripe over every road: MapLibre's color parser
    // rejected the 8-digit "#00000000" and fell back to its default OPAQUE BLACK. Fixed by the transparent
    // @ColorInt overload (no string parsing) and by not carrying the layer on the browse map at all.
    // The open-data places layer (Overture PMTiles): one symbol layer plus one dot layer per source,
    // dressed like the Google ambient layer (same icon images by group, the same prominence-driven
    // size) so the switch is invisible. Density is decided by RANK, not by collision alone: the bake
    // ranks every place against its neighbors inside a ~400 m cell (`rank`) and a ~1.6 km cell
    // (`crank`), and at each zoom only the top few per cell get an icon and fewer still a label;
    // the rest draw as small category-colored dots, the way Google thins a downtown to its
    // landmarks at z15 and fills in the shops as you zoom. A strong prominence (a hospital, a
    // supermarket, a branded chain) bypasses the rank so a lone landmark is never demoted by a
    // busier neighbor. The tile minzoom (bake) already leaves the long tail out of the z13-z16
    // tiles, so this is a cheap second cut on what the tile carries.
    // Route time bubbles (chooser experiment). Their own effect rather than applyData: they change
    // only when the route set or the selection does, never per recomposition.
    LaunchedEffect(routeBubbles, styleRef, darkTheme) {
        val style = styleRef ?: return@LaunchedEffect
        // Experiment off (or no chooser open) on a fresh style: add nothing, so the default map is unchanged.
        if (routeBubbles.isEmpty() && style.getSource(ROUTE_BUBBLE_SRC) == null) return@LaunchedEffect
        runCatching {
            val d = context.resources.displayMetrics.density
            val sel = android.graphics.Color.parseColor("#1A73E8")
            // Google keeps the other routes' bubbles WHITE with dark text in both themes.
            val surf = 0xFFFFFFFF.toInt()
            val edge = 0xFFDADCE0.toInt()
            addRouteBubbleImage(style, ROUTE_BUBBLE_SEL_IMG, sel, sel, d)
            addRouteBubbleImage(style, ROUTE_BUBBLE_ALT_IMG, surf, edge, d)
            if (style.getSource(ROUTE_BUBBLE_SRC) == null) {
                style.addSource(GeoJsonSource(ROUTE_BUBBLE_SRC))
                val layer = SymbolLayer(ROUTE_BUBBLE_LAYER, ROUTE_BUBBLE_SRC).withProperties(
                    PropertyFactory.textField(
                        Expression.switchCase(
                            Expression.has("sub"),
                            Expression.concat(Expression.get("label"), Expression.literal("\n"), Expression.get("sub")),
                            Expression.get("label"),
                        ),
                    ),
                    PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
                    PropertyFactory.textSize(13f),
                    PropertyFactory.textLineHeight(1.15f),
                    PropertyFactory.textJustify(Property.TEXT_JUSTIFY_CENTER),
                    PropertyFactory.textColor(
                        Expression.switchCase(Expression.get("sel"), Expression.color(android.graphics.Color.WHITE),
                            Expression.color(0xFF202124.toInt())),
                    ),
                    PropertyFactory.iconImage(
                        Expression.switchCase(Expression.get("sel"), Expression.literal(ROUTE_BUBBLE_SEL_IMG), Expression.literal(ROUTE_BUBBLE_ALT_IMG)),
                    ),
                    PropertyFactory.iconTextFit(Property.ICON_TEXT_FIT_BOTH),
                    PropertyFactory.textAnchor(Property.TEXT_ANCHOR_BOTTOM),
                    PropertyFactory.textOffset(arrayOf(0f, -0.9f)), // the tail hangs below onto the route
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.textAllowOverlap(true),
                    PropertyFactory.symbolSortKey(Expression.switchCase(Expression.get("sel"), Expression.literal(0), Expression.literal(1))),
                    PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
                    PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_VIEWPORT),
                )
                style.addLayer(layer) // on top: a bubble must never hide under a place icon
            }
            val fc = FeatureCollection.fromFeatures(
                routeBubbles.map { b ->
                    Feature.fromGeometry(Point.fromLngLat(b.at.lng, b.at.lat)).apply {
                        addStringProperty("label", b.label)
                        b.sub?.let { addStringProperty("sub", it) }
                        addBooleanProperty("sel", b.selected)
                        addNumberProperty(ALT_INDEX_PROP, b.index)
                    }
                },
            )
            style.getSourceAs<GeoJsonSource>(ROUTE_BUBBLE_SRC)?.setGeoJson(fc)
        }
    }
    // The open places source is on but its lookup (the manifest, on a cold start) has not answered:
    // keep OSM's business icons down meanwhile, or they flash up and vanish again when the source
    // lands (user 2026-09-17). A lookup that answers with nothing hands them back.
    osmBusinessesOn = osmBusinesses
    // The exit callout's one feature (or none). Cheap enough to push on every change of the
    // maneuver; the layer itself is built with the rest of the nav labels.
    // Houses in a drive's far, lower-detail tiles (applyBuildingFloor).
    LaunchedEffect(driveLive, styleRef) {
        val style = styleRef ?: return@LaunchedEffect
        navBuildingFloor = driveLive
        applyBuildingFloor(StyleHost(style))
    }
    LaunchedEffect(navExitCallout, styleRef, navMode) {
        val style = styleRef ?: return@LaunchedEffect
        val src = style.getSourceAs<GeoJsonSource>(NAV_EXIT_SRC) ?: return@LaunchedEffect
        val c = navExitCallout.takeIf { navMode }
        src.setGeoJson(
            if (c == null) FeatureCollection.fromFeatures(emptyList())
            else FeatureCollection.fromFeatures(
                listOf(
                    Feature.fromGeometry(Point.fromLngLat(c.first.lng, c.first.lat)).apply {
                        addStringProperty("name", c.second)
                    },
                ),
            ),
        )
    }
    // Light or dark matters only to a bubble that shows a light or stop sign (its drawn frame).
    LaunchedEffect(navTurnCallout, styleRef, navMode, navTurnCallout?.control?.let { darkTheme }) {
        val style = styleRef ?: return@LaunchedEffect
        // The source is made with the nav labels, which can land a moment after nav starts.
        var src = style.getSourceAs<GeoJsonSource>(NAV_TURN_SRC)
        var waits = 0
        while (src == null && navMode && waits++ < 20) {
            kotlinx.coroutines.delay(250)
            src = style.getSourceAs<GeoJsonSource>(NAV_TURN_SRC)
        }
        if (src == null) return@LaunchedEffect
        val c = navTurnCallout.takeIf { navMode }
        val d = context.resources.displayMetrics.density
        // A turn at a light or a stop sign: the whole bubble is one image with the sign in a tile
        // at the tail's end (turnCardBitmap), drawn again when the bubble changes sides.
        val rtl = context.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        var cardW = 0f
        fun card(side: String): String? {
            val ctl = c?.control ?: return null
            // The sign's height can be tried on a phone without a build (adb only).
            val glyph = (app.vela.ui.AppTune.local("turnCardGlyphDp") ?: TURN_CARD_GLYPH_DP.toDouble()).coerceIn(10.0, TURN_CARD_GLYPH_MAX_DP.toDouble()).toFloat()
            // The whole callout, name included, at the turnCardScale dial (TURN_CARD_SCALE).
            val scale = app.vela.ui.AppTune.value("turnCardScale", TURN_CARD_SCALE.toDouble()).coerceIn(TURN_CARD_SCALE_MIN.toDouble(), TURN_CARD_SCALE_MAX.toDouble()).toFloat()
            val bmp = turnCardBitmap(c.label, ctl, side, rtl, darkTheme, d, NAV_TURN_TEXT_DP, NAV_TURN_MAX_EM, NAV_TURN_TAIL_DP, glyph, scale)
            cardW = bmp.width - 2 * TURN_CARD_SHADOW_ROOM_DP * d
            val id = "$NAV_TURN_CARD_IMG-$side"
            style.addImage(id, bmp)
            return id
        }
        fun upload(side: String?) {
            val card = if (c == null || side == null) null else card(side)
            src.setGeoJson(
                if (c == null || side == null) FeatureCollection.fromFeatures(emptyList())
                else FeatureCollection.fromFeature(
                    Feature.fromGeometry(Point.fromLngLat(c.at.lng, c.at.lat)).apply {
                        addStringProperty("name", c.label)
                        addStringProperty("side", side)
                        card?.let { addStringProperty(NAV_TURN_CARD_PROP, it) }
                    },
                ),
            )
        }
        upload(c?.side)
        // The map's own glyph for that light or stop sign steps aside while the bubble shows it,
        // so one corner never draws it twice. Re-sent only when the corner changes.
        val hidden = c?.controlAt
        if (hidden != navTurnHiddenControl) {
            navTurnHiddenControl = hidden
            lastAppliedControls?.let { runCatching { uploadControls(style, it) } }
        }
        // A light, stop sign or camera on the corner: the bubble moves a fixed few dp along the
        // cross street, away from the turn (TurnCallout.nudgeDeg), the same on screen at any zoom.
        val off = c?.nudgeDeg?.let { d ->
            val r = Math.toRadians(d)
            arrayOf((Math.sin(r) * NAV_TURN_NUDGE_DP).toFloat(), (-Math.cos(r) * NAV_TURN_NUDGE_DP).toFloat())
        } ?: arrayOf(0f, 0f)
        runCatching {
            style.getLayer(NAV_TURN_LAYER)?.setProperties(
                PropertyFactory.iconTranslate(off), PropertyFactory.textTranslate(off),
                PropertyFactory.iconTranslateAnchor(Property.ICON_TRANSLATE_ANCHOR_MAP),
                PropertyFactory.textTranslateAnchor(Property.TEXT_TRANSLATE_ANCHOR_MAP),
            )
            style.getLayer(NAV_TURN_CARD_LAYER)?.setProperties(
                PropertyFactory.iconTranslate(off), PropertyFactory.iconTranslateAnchor(Property.ICON_TRANSLATE_ANCHOR_MAP),
            )
        }
        // A bubble reaching off the screen's edge goes to the other side of its corner while
        // its own side has no room, and comes back once it does (user drive 2026-12-02: a left
        // turn near the right edge had its street name cut off). One point feature, re-sent
        // only when the side changes.
        if (c == null || c.side == TurnCallout.CENTER) return@LaunchedEffect
        val bubbleW = if (cardW > 0f) cardW else run {
            val p = android.graphics.Paint().apply { typeface = android.graphics.Typeface.DEFAULT_BOLD; textSize = NAV_TURN_TEXT_DP * d }
            minOf(p.measureText(c.label), NAV_TURN_MAX_EM * NAV_TURN_TEXT_DP * d) + NAV_TURN_BUBBLE_PAD_DP * d
        }
        var shown = c.side
        while (true) {
            kotlinx.coroutines.delay(NAV_TURN_SIDE_TICK_MS)
            MapHidden.awaitShown(mapLifecycle)
            val side = runCatching {
                val map = mapRef ?: return@runCatching null
                val x = map.projection.toScreenLocation(org.maplibre.android.geometry.LatLng(c.at.lat, c.at.lng)).x
                turnCalloutSide(c.side, shown, x, mapView.width.toFloat(), bubbleW, NAV_TURN_EDGE_DP * d, NAV_TURN_BACK_SLACK_DP * d)
            }.getOrNull() ?: continue
            if (side != shown) {
                shown = side
                runCatching { upload(side) }
            }
        }
    }
    // ROUTE SHIELDS: the number of the road being driven, on the route line (RouteShields). The
    // basemap's own shield layers are hidden in a drive, so without these the driven road has no
    // number on the map. A handful of points per route, uploaded once.
    LaunchedEffect(navShields, styleRef, navMode) {
        val style = styleRef ?: return@LaunchedEffect
        val shields = navShields.takeIf { navMode }.orEmpty()
        if (shields.isEmpty() && style.getSource(NAV_SHIELD_SRC) == null) return@LaunchedEffect
        runCatching {
            ensureNavShieldLayer(style)
            style.getSourceAs<GeoJsonSource>(NAV_SHIELD_SRC)?.setGeoJson(
                FeatureCollection.fromFeatures(
                    shields.map { sh ->
                        Feature.fromGeometry(Point.fromLngLat(sh.at.lng, sh.at.lat)).apply {
                            addStringProperty("icon", RoadShields.routeIcon(sh.type, sh.text))
                            addStringProperty("text", sh.text)
                            addBooleanProperty("light", RoadShields.lightText(sh.type))
                        }
                    },
                ),
            )
        }
    }
    LaunchedEffect(hideCivic, styleRef) {
        placesHideCivic = hideCivic
        styleRef?.let { runCatching { applyOpenPlacesHidden(it) } }
    }
    LaunchedEffect(placesOneSet, styleRef) {
        osmOneSet = placesOneSet
        lastOsmPoiVis = null; lastOsmParkVis = null; lastPreviewTransitHidden = null // applyData re-decides the basemap point layers' visibility
        styleRef?.let { st -> if (placesOneSet) OSM_POI_LAYERS.forEach { id -> st.getLayer(id)?.setProperties(PropertyFactory.visibility(Property.NONE)) } }
    }
    LaunchedEffect(placesPending, styleRef, osmBusinesses) {
        val style = styleRef ?: return@LaunchedEffect
        val hide = (placesOverlays.isNotEmpty() || placesPending) && !osmBusinesses
        if (hide != osmHideBusiness) {
            osmHideBusiness = hide
            fillLast[0] = Double.NaN // the fill-in pass now has businesses to dedupe: run it on the next idle
            applyPoiTierFilters(style, lastPoiFuelOnly ?: false)
        }
    }
    ambientClosedNow = ambientClosed
    openPlaceClosedCb = onOpenPlaceClosed
    // poiIconScale is a KEY, not just a value read inside: these layers are rebuilt from scratch
    // here, so a size baked in at creation is the only one they ever get, and a settings change has
    // to rebuild them to take effect (user 2026-09-18, on a head unit).
    // A newly closed place only changes the filter: re-creating every places source for it (it was
    // a key of the effect below) reloaded every places tile and flashed the layer.
    LaunchedEffect(hiddenOpenPlaceIds, styleRef) {
        if (openHiddenIds == hiddenOpenPlaceIds) return@LaunchedEffect
        openHiddenIds = hiddenOpenPlaceIds
        styleRef?.let { runCatching { applyOpenPlacesHidden(it) } }
    }
    // Settings > Places > Place names: every icon and name step below moves out by this many zooms.
    val namesSooner = app.vela.ui.MapPoiPrefs.namesSooner.intValue
    LaunchedEffect(placesOverlays, styleRef, darkTheme, poiIconScale, poiLabelScale, namesSooner) {
        val style = styleRef ?: return@LaunchedEffect
        fun z(at: Float) = at - namesSooner
        // A pin whose Google listing came back permanently closed (Overture lags Google by months)
        // is filtered out of both tiers the moment the tap resolved, and stays out across restarts.
        openHiddenIds = hiddenOpenPlaceIds
        openDisplacedIds = emptySet() // fresh sources/style: the dedupe recomputes on its next pass
        openBikeTwinIds = emptySet()
        val hiddenFilter = if (hiddenOpenPlaceIds.isEmpty()) null else Expression.not(
            Expression.`in`(Expression.get("id"), Expression.literal(hiddenOpenPlaceIds.toTypedArray<Any>())),
        )
        runCatching { style.layers.filter { it.id.startsWith("vela-places-") }.forEach { style.removeLayer(it) } }
        runCatching { style.sources.filter { it.id.startsWith("vela-places-src-") }.forEach { style.removeSource(it) } }
        prefetchStreamed(placesOverlays)
        placesOverlays.forEachIndexed { i, uri ->
            runCatching {
                val srcId = "vela-places-src-$i"
                style.addSource(overlaySource(srcId, uri) ?: return@runCatching)
                // "top `n` in the cell, or prominent enough on its own" -> the value, else nothing.
                // COALESCE the rank to 0 so a tile baked before the property existed passes the
                // test instead of failing it: `frank` (the per-block icon budget) only appears in
                // archives baked from 2026-09-16, and without this an older region drew NO icons
                // at all past z17.5 until it was rebaked.
                fun topOr(rankProp: String, n: Int, prom: Double, value: Expression) = Expression.switchCase(
                    Expression.any(
                        Expression.lte(Expression.coalesce(Expression.get(rankProp), Expression.literal(0)), Expression.literal(n)),
                        Expression.gte(Expression.get("prominence"), Expression.literal(prom)),
                        // A LANDMARK the bake admitted (its own per-cell budget: Bryant Park, Grand
                        // Central, a hospital) always gets its icon and name at the zoom it arrives.
                        Expression.eq(Expression.coalesce(Expression.get("landmark"), Expression.literal(0)), Expression.literal(1)),
                    ),
                    value, Expression.literal(""),
                )
                val icon = Expression.get("icon") // "vela-poi-<group>", baked
                // A Latin-script UI reads the baked English name where the place has one (name_en,
                // carried from OSM for a non-Latin name, 2026-09-22), else the local name.
                val name = if (uiWantsLatinLabels()) Expression.coalesce(Expression.get("name_en"), Expression.get("name"))
                    else Expression.get("name")
                // The per-block icon budget. `frank` is the ~100 m rank; an archive baked before it
                // existed falls back to the 400 m `rank` with a 4x looser cut (it used to pass every
                // place, so a pre-frank city drew every tenant from z17.5, measured in Midtown).
                // From z19.5 the budget is `openIconCapMax` per block, not unlimited: a diamond-
                // district block holds hundreds of jewellers.
                val iconCapMax = app.vela.ui.AppTune.value("openIconCapMax", 40.0).coerceIn(1.0, 200.0).toInt()
                // Street-zoom budget per 400 m cell (2026-09-17, against Google Maps on the same
                // Midtown blocks: Google drew ~15 icons where Vela drew ~25, and this layer was the
                // largest remaining frame cost there, 45 -> 58 fps when hidden). Google holds a dense
                // block back until you are close; these are the dials.
                val rankZ16 = app.vela.ui.AppTune.value("openRankZ16", 3.0).coerceIn(0.0, 50.0).toInt()
                val promZ16 = app.vela.ui.AppTune.value("openPromZ16", 5.5).coerceIn(0.0, 15.0)
                val rankZ17 = app.vela.ui.AppTune.value("openRankZ17", 8.0).coerceIn(0.0, 50.0).toInt()
                val promZ17 = app.vela.ui.AppTune.value("openPromZ17", 5.0).coerceIn(0.0, 15.0)
                fun blockBudget(n: Int, prom: Double, value: Expression) = Expression.switchCase(
                    Expression.any(
                        Expression.switchCase(
                            Expression.has("frank"),
                            Expression.lte(Expression.get("frank"), Expression.literal(n)),
                            Expression.lte(Expression.coalesce(Expression.get("rank"), Expression.literal(0)), Expression.literal(n * 4)),
                        ),
                        Expression.gte(Expression.get("prominence"), Expression.literal(prom)),
                    ),
                    value, Expression.literal(""),
                )
                // GENERIC tenants stay dots in dense blocks (2026-09-16, measured in Midtown: dozens
                // of gray office pins and small-practice health pins per block, one per tenant of a
                // tower, which both crowded taps and cost frames). A place in the default or health
                // group gets an icon or label only if it is among the top `openGenericBlockTop` of its
                // ~100 m block (`frank`, or the 400 m `rank` with a 4x cut on older archives) or
                // prominent on its own; the rest draw as dots. A suburban office or clinic is usually
                // the top of its block, so it keeps its icon.
                val genericCap = app.vela.ui.AppTune.value("openGenericBlockTop", 3.0).coerceIn(0.0, 50.0)
                val genericMinProm = app.vela.ui.AppTune.value("openGenericMinProminence", 4.0).coerceIn(0.0, 15.0)
                // A shop's own counters (its pharmacy, its coffee bar, a Redbox, a Coinstar, the
                // brand's fuel kiosk out in the lot) are baked with `tenant` = 1 and only reach the
                // z17 tiles. They stay DOTS until 18.5, so the store keeps the block's icon and its
                // insides fill in when you are right on top of them (user 2026-09-17: a Safeway
                // showing as a pharmacy, a sushi counter and a Coinstar).
                fun unlessTenant(value: Expression) = Expression.switchCase(
                    Expression.all(
                        Expression.eq(Expression.coalesce(Expression.get("tenant"), Expression.literal(0)), Expression.literal(1)),
                        // A store's own fuel station is still a place you drive to, so it keeps its pin.
                        Expression.neq(Expression.get("group"), Expression.literal("fuel")),
                    ),
                    Expression.literal(""), value,
                )
                fun unlessCrowdedGeneric(value: Expression) = Expression.switchCase(
                    Expression.all(
                        Expression.match(
                            Expression.get("group"), Expression.literal(false),
                            Expression.stop("default", true), Expression.stop("health", true),
                        ),
                        Expression.lt(Expression.get("prominence"), Expression.literal(genericMinProm)),
                        Expression.switchCase(
                            Expression.has("frank"),
                            Expression.gt(Expression.get("frank"), Expression.literal(genericCap)),
                            Expression.gt(Expression.coalesce(Expression.get("rank"), Expression.literal(0)), Expression.literal(genericCap * 4)),
                        ),
                    ),
                    Expression.literal(""), value,
                )
                // In a PACKED area the same low-ranked generic places are not drawn at all, dot
                // included (user 2026-10-04, after issue #655: downtown Montreal and Manhattan are a
                // carpet of gray office dots). "Packed" is the place's rank in its ~400 m cell: past
                // `openGenericHideRank` there are that many better-ranked places around it. A home
                // office on a residential street or a tenant in a business park ranks far above
                // that in its cell and stays. Zoomed right in they come back: dots from
                // GENERIC_REVEAL_ZOOM, pins and names from GENERIC_ICON_ZOOM. Search finds them at any zoom.
                val genericHideRank = app.vela.ui.AppTune.value("openGenericHideRank", GENERIC_HIDE_RANK).coerceIn(10.0, 1000.0)
                val packedGeneric = Expression.all(
                    // Only where the archive says which rows are landmarks or named buildings
                    // (`mark`, baked from 2026-10-04): a famous tower's own listing is often a
                    // low-ranked "corporate office", and it must never be one of the hidden.
                    Expression.has("mark"),
                    Expression.neq(Expression.get("mark"), Expression.literal(1)),
                    Expression.neq(Expression.coalesce(Expression.get("landmark"), Expression.literal(0)), Expression.literal(1)),
                    Expression.match(
                        Expression.get("group"), Expression.literal(false),
                        Expression.stop("default", true), Expression.stop("health", true),
                    ),
                    Expression.lt(Expression.get("prominence"), Expression.literal(genericMinProm)),
                    Expression.gt(Expression.coalesce(Expression.get("rank"), Expression.literal(0)), Expression.literal(genericHideRank)),
                )
                val labelCap = app.vela.ui.AppTune.value("openLabelCap", 20.0).coerceIn(1.0, 100.0).toInt()
                val iconCapNear = app.vela.ui.AppTune.value("openIconCapNear", 8.0).coerceIn(1.0, 100.0).toInt()
                val iconCapClose = app.vela.ui.AppTune.value("openIconCapClose", 16.0).coerceIn(1.0, 100.0).toInt()
                // Dots come in by rank too, Google-style: none at z14 (icons only), the top six
                // per 400 m cell at z15, the top fifteen at z16, everything from z17. Opacity, not
                // a filter: a hidden dot still costs nothing, and MapLibre filters cannot read
                // the zoom. Tap queries only see drawn dots either way.
                fun dotsAbove(n: Int) = Expression.switchCase(
                    Expression.lte(Expression.get("rank"), Expression.literal(n)),
                    Expression.literal(0.92f), Expression.literal(0f),
                )
                val dotsUnlessPacked = Expression.switchCase(packedGeneric, Expression.literal(0f), Expression.literal(0.92f))
                val dots = CircleLayer("vela-places-dots-$i", srcId).apply {
                    setSourceLayer("places")
                    setMinZoom(15f)
                    setProperties(
                        PropertyFactory.circleColor(PoiIcons.groupColor()),
                        PropertyFactory.circleRadius(
                            Expression.interpolate(
                                Expression.linear(), Expression.get("prominence"),
                                Expression.stop(0.0, 2.2f * poiIconScale), Expression.stop(8.0, 3.6f * poiIconScale),
                            ),
                        ),
                        PropertyFactory.circleStrokeWidth(1.2f),
                        PropertyFactory.circleStrokeColor(if (darkTheme) "#162640" else "#f8f7f7"),
                        PropertyFactory.circleOpacity(
                            Expression.step(
                                Expression.zoom(),
                                dotsAbove(6),
                                Expression.stop(16f, dotsAbove(15)),
                                Expression.stop(17f, dotsUnlessPacked),
                                Expression.stop(GENERIC_REVEAL_ZOOM, Expression.literal(0.92f)),
                            ),
                        ),
                        PropertyFactory.circleStrokeOpacity(
                            Expression.step(
                                Expression.zoom(),
                                dotsAbove(6),
                                Expression.stop(16f, dotsAbove(15)),
                                Expression.stop(17f, dotsUnlessPacked),
                                Expression.stop(GENERIC_REVEAL_ZOOM, Expression.literal(0.92f)),
                            ),
                        ),
                    )
                }
                val layer = SymbolLayer("vela-places-$i", srcId).apply {
                    setSourceLayer("places") // tippecanoe layer name (tools/build-places-region.sh: -l places)
                    // z11/z12 tiles carry only the landmarks (airports, hospitals, universities,
                    // malls: `landmark` + `xrank` in the bake), the ones Google keeps drawing
                    // zoomed out, so below z13 everything present gets an icon and a label.
                    setMinZoom(11f)
                    setProperties(
                        PropertyFactory.iconImage(
                            Expression.step(
                                Expression.zoom(),
                                icon,
                                Expression.stop(z(13f), topOr("crank", 2, 6.0, icon)),
                                Expression.stop(z(15f), topOr("rank", 1, 5.0, icon)),
                                // Prominence escapes tightened 2026-09-16 (4.0 -> 5.0 at z16, 3.0 -> 4.5 at
                                // z17): a Manhattan 400 m cell holds 3,000+ places and any shop with a
                                // website scores about 4, so the old escape drew hundreds per block.
                                Expression.stop(z(16f), topOr("rank", rankZ16, promZ16, icon)),
                                Expression.stop(z(17f), topOr("rank", rankZ17, promZ17, icon)),
                                // FULL-FAT ICON BUDGET at street zoom (user 2026-09-16: "have a
                                // limit to the full fat POIs period if too many are on screen...
                                // minimizing to little circle dots is an alternative if we are too
                                // crowded"). `frank` is the place's rank inside a ~100 m cell, so
                                // these are per-block budgets that OPEN UP as you zoom: the best
                                // eight per block get an icon at 17.5, sixteen at 18.5, everything
                                // from 19.5. A place below the cut still draws as a dot (the dots
                                // tier is unfiltered from z17), which is the "see more later when
                                // we zoom in" behavior rather than a place disappearing.
                                Expression.stop(z(17.5f), unlessTenant(unlessCrowdedGeneric(blockBudget(iconCapNear, 6.0, icon)))),
                                Expression.stop(z(18.5f), unlessCrowdedGeneric(blockBudget(iconCapClose, 5.0, icon))),
                                Expression.stop(z(19.5f), unlessCrowdedGeneric(blockBudget(iconCapMax, 4.5, icon))),
                                // Right on top of a building its offices get their pins too.
                                Expression.stop(z(GENERIC_ICON_ZOOM), blockBudget(iconCapMax, 4.5, icon)),
                            ),
                        ),
                        // Scaled like every other icon layer. Without this the open places layer
                        // was the ONE thing that ignored the icon-size setting and the low-density
                        // correction, so on a car screen the businesses drew huge while the road
                        // shields and street names beside them were tiny (user 2026-09-18).
                        PropertyFactory.iconSize(
                            Expression.interpolate(
                                Expression.linear(), Expression.get("prominence"),
                                Expression.stop(0.0, 0.78f * poiIconScale), Expression.stop(8.0, 1.3f * poiIconScale),
                            ),
                        ),
                        // Collide below z18; from z18 (about 40 ft) every icon draws even on top of a
                        // neighbor. Overture stacks a building's tenants on one parcel point, so
                        // with collision on, the shop under a stack never appeared at any zoom (user
                        // 2026-09-15: a sandwich shop missing at 20 ft). The bake also spreads such
                        // stacks a few meters; this is the belt for archives baked before that.
                        PropertyFactory.iconAllowOverlap(
                            Expression.step(Expression.zoom(), Expression.literal(false), Expression.stop(18f, Expression.literal(true))),
                        ),
                        PropertyFactory.iconIgnorePlacement(false),
                        PropertyFactory.iconPadding(1.5f),
                        PropertyFactory.symbolSortKey(Expression.subtract(Expression.literal(10f), Expression.get("prominence"))),
                        // Every icon carries its name, the way Google's do (an unlabeled pin reads as
                        // clutter, user 2026-09-14): the label steps equal the icon steps, and
                        // collision alone decides which labels survive a crowded block.
                        PropertyFactory.textField(
                            Expression.step(
                                Expression.zoom(),
                                name,
                                Expression.stop(z(13f), topOr("crank", 2, 6.0, name)),
                                Expression.stop(z(15f), topOr("rank", 1, 5.0, name)),
                                Expression.stop(z(16f), topOr("rank", rankZ16, promZ16, name)),
                                Expression.stop(z(17f), topOr("rank", rankZ17, promZ17, name)),
                                // Labels stay THINNED at max zoom (2026-09-16). Icons come in for
                                // everything from 17.5 (the stop below), but labeling every one of
                                // them is what costs: each label is glyph layout plus a collision
                                // pass over four anchors, and a mall or a downtown block puts
                                // dozens in one cell ("shit be laggin in areas with a lot of POIs").
                                // The top `labelCap` per 400 m cell keep their name, the rest read
                                // as icons until you zoom past them - which is what Google does in
                                // a dense block. Remote-tunable so the number can be trimmed on
                                // real devices without a release.
                                // A label only where its ICON draws (the same budget and generic
                                // rule), then the label cap on top: a name floating with no icon
                                // read as broken (Midtown, 2026-09-16).
                                Expression.stop(z(17.5f), unlessTenant(unlessCrowdedGeneric(blockBudget(iconCapNear, 6.0, topOr("rank", labelCap, 3.0, name))))),
                                Expression.stop(z(18.5f), unlessCrowdedGeneric(blockBudget(iconCapClose, 5.0, topOr("rank", labelCap, 3.0, name)))),
                                Expression.stop(z(19.5f), unlessCrowdedGeneric(blockBudget(iconCapMax, 4.5, topOr("rank", labelCap, 3.0, name)))),
                                Expression.stop(z(GENERIC_ICON_ZOOM), blockBudget(iconCapMax, 4.5, name)),
                            ),
                        ),
                        PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                        PropertyFactory.textSize(
                            Expression.interpolate(
                                Expression.linear(), Expression.get("prominence"),
                                Expression.stop(0.0, 11f * poiLabelScale), Expression.stop(8.0, 14f * poiLabelScale),
                            ),
                        ),
                        // Two anchors, not the ambient layer's four: this layer carries hundreds of
                        // features per view where the ambient one carries dozens, and each anchor
                        // is another placement attempt per label per frame.
                        // Four slots like the ambient layer: with only right/left, a strip mall's row of
                        // icons dropped every second label (textOptional keeps the icon), and Google
                        // labels every pin it draws. Below z15 only the coarse-cell winners carry text,
                        // so the extra slots cost nothing where the view holds hundreds of features.
                        PropertyFactory.textVariableAnchor(
                            arrayOf(
                                Property.TEXT_ANCHOR_RIGHT, Property.TEXT_ANCHOR_LEFT,
                                Property.TEXT_ANCHOR_TOP, Property.TEXT_ANCHOR_BOTTOM,
                            ),
                        ),
                        PropertyFactory.textRadialOffset(1.4f),
                        PropertyFactory.textJustify(Property.TEXT_JUSTIFY_AUTO),
                        PropertyFactory.textMaxWidth(7f),
                        PropertyFactory.textOptional(true),
                        PropertyFactory.textAllowOverlap(false),
                        // The ambient layer's own label colors: per-group tints, pastel in dark.
                        PropertyFactory.textColor(PoiIcons.ambientLabelColor(darkTheme)),
                        PropertyFactory.textHaloColor(if (darkTheme) "#11161C" else "#FFFFFF"),
                        // Wider than the 0.9 it was (user 2026-09-18: a label sitting half on a
                        // road read as mush). MapLibre's collision engine avoids other SYMBOLS, not
                        // LINES, so a label over a road cannot be prevented the way an icon over an
                        // icon can; the halo is what makes it legible when it happens. Same reason
                        // the road-name layers carry a fatter halo than everything else.
                        PropertyFactory.textHaloWidth(1.3f),
                    )
                }
                // Above the Google ambient layer, so in the "both" setting the open layer's icons
                // win the collision slots and Google's extras fill the gaps, not the other way
                // around. Dots under icons: an icon that renders simply covers its own dot.
                if (hiddenFilter != null) { layer.setFilter(hiddenFilter); dots.setFilter(hiddenFilter) }
                style.place(layer, MapLayerOrder.openPlaces(StyleStack(style)))
                // Dots go under the route and so under every label (basemap street names
                // included), so a label's halo covers its dot and no dot ever sits on text. See
                // the ambient dot tier.
                style.place(dots, MapLayerOrder.openPlaceDots(StyleStack(style), layer.id))
            }
        }
        // The OSM basemap business POIs stay up under the open layer; osmFillIn (camera idle)
        // filters out the ones the open features already draw. A source change resets the list
        // so the next idle recomputes it against the new tiles.
        osmPoiExclude = emptyList()
        fillLast[0] = Double.NaN // new sources: the next idle runs the pass regardless of movement
        osmHideBusiness = (placesOverlays.isNotEmpty() || placesPending) && !osmBusinesses
        lastPoiFuelOnly = null // forces applyData to re-apply the tier filters with the new flag
        lastOsmPoiVis = null; lastOsmParkVis = null; lastPreviewTransitHidden = null
        // Rebuilt mid-drive (a new region in view): keep the drive-nav fuel-only rule on the new layers.
        if (placesNavFuelOnly || placesNavDriveSet || placesPreviewHidden) applyOpenPlacesHidden(style)
    }

    // The posted limit under the car from the streamed speed-limit archive (~2.5 s) while driving
    // or navigating, so a sign shows online with no downloaded region. Read from the archive's own
    // tile under the car (StreamedSpeedLimit), never a map layer: mounted on the map it loaded
    // every tile the tilted view covered. A style from before this may still hold the old layer.
    LaunchedEffect(styleRef) {
        val style = styleRef ?: return@LaunchedEffect
        runCatching { style.layers.filter { it.id.startsWith("vela-ms-") }.forEach { style.removeLayer(it) } }
        runCatching { style.sources.filter { it.id.startsWith("vela-ms-src-") }.forEach { style.removeSource(it) } }
    }
    val latestFix = rememberUpdatedState(myLocation)
    val latestMs = rememberUpdatedState(maxspeedOverlays)
    val overlayActive = speedOverlayOn || app.vela.ui.DrivingMode.on.value
    LaunchedEffect(overlayActive) {
        if (!overlayActive) { onRoadLimitKmh(null, null); return@LaunchedEffect }
        while (true) {
            val fix = latestFix.value
            val uris = latestMs.value
            if (fix != null && uris.isNotEmpty()) {
                val kmh = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { app.vela.data.StreamedSpeedLimit.limitAt(uris, fix.lat, fix.lng) }.getOrNull()
                }
                onRoadLimitKmh(kmh, fix)
            }
            kotlinx.coroutines.delay(2500)
        }
    }

    // House-number labels from the open ADDRESS overlay (OpenAddresses PMTiles of points): a SymbolLayer of the
    // `number` field, STREAMED for the region in view — fills in house numbers where OSM has no `addr:housenumber`
    // (the same gap the building overlay fills for footprints). Matched to the basemap `vela-housenumber` style
    // (Noto Sans 10, gray + white halo). minZoom 19 so numbers only appear when truly close (~50 ft scale) and
    // collision thins dense blocks. INSERTED BELOW the controls CLAIM layer (which sits below the ambient POI
    // icons) — NOT addLayer/top: MapLibre places symbols TOPMOST-LAYER-FIRST, so numbers stacked above the
    // ambient layer grabbed their collision boxes before the business icons placed, EVICTING them at z16+
    // (device-reproduced: Applebee's icon on the "5710" building vanished the moment numbers appeared; small
    // neighbors survived because the prominence-scaled big icons collide the most). Below the icons, numbers
    // place last and yield — Google's exact behavior (a house number never displaces a business icon).
    // Numbered stop pins: one teal pin per intermediate stop, numbered in visit order. The
    // whole feature set re-uploads whenever the list (or its order) changes, so a reorder in
    // the stops editor re-numbers the map immediately. Icons register on demand per number.
    LaunchedEffect(stopPins, destinationPin, candidatePin, styleRef) {
        val style = styleRef ?: return@LaunchedEffect
        runCatching {
            if (stopPins.isEmpty() && destinationPin == null && candidatePin == null) {
                style.getLayer(STOPNUM_LAYER)?.let { style.removeLayer(it) }
                style.getSource(STOPNUM_SRC)?.let { style.removeSource(it) }
                return@LaunchedEffect
            }
            val feats = stopPins.mapIndexed { i, p ->
                PoiIcons.ensureStopNumberIcon(style, i + 1)
                Feature.fromGeometry(Point.fromLngLat(p.lng, p.lat)).apply {
                    addStringProperty("icon", "vela-stopnum-${i + 1}")
                }
            } + listOfNotNull(
                destinationPin?.let { d ->
                    val key = PoiIcons.ensureDestinationPin(style, context)
                    Feature.fromGeometry(Point.fromLngLat(d.lng, d.lat)).apply { addStringProperty("icon", key) }
                },
                candidatePin?.let { c ->
                    val key = PoiIcons.ensureStopNumberIcon(style, PoiIcons.CANDIDATE_PIN, context)
                    Feature.fromGeometry(Point.fromLngLat(c.lng, c.lat)).apply { addStringProperty("icon", key) }
                },
            )
            val existing = style.getSource(STOPNUM_SRC) as? GeoJsonSource
            if (existing != null) {
                existing.setGeoJson(FeatureCollection.fromFeatures(feats))
            } else {
                style.addSource(GeoJsonSource(STOPNUM_SRC, FeatureCollection.fromFeatures(feats)))
            }
            if (style.getLayer(STOPNUM_LAYER) == null) {
                val layer = SymbolLayer(STOPNUM_LAYER, STOPNUM_SRC).withProperties(
                    PropertyFactory.iconImage(Expression.get("icon")),
                    PropertyFactory.iconSize(0.9f),
                    PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM), // tip marks the stop
                    PropertyFactory.iconAllowOverlap(true), // a handful of pins, always visible
                    PropertyFactory.iconIgnorePlacement(true),
                )
                // Beside the result markers in the stack: above the route line and geometry,
                // below the basemap labels the markers already sit under.
                style.place(layer, MapLayerOrder.besideResults(StyleStack(style)))
            }
        }
    }

    // The plain two-color highlight steps aside for a kind once that kind has colored lines in
    // view (two drawings of one track, a few meters apart, read as a smear).
    val accentMetro = transitMetro && transitLines.none { it.kind == app.vela.core.data.transit.Transitous.Kind.METRO }
    val accentTrains = transitTrains && transitLines.none { it.kind == app.vela.core.data.transit.Transitous.Kind.TRAIN }
    val driveNavNow = driveLive && navDriveMode
    LaunchedEffect(transitLines, transitOn, transitMetro, transitTrains, styleRef, driveNavNow, darkTheme) {
        val style = styleRef ?: return@LaunchedEffect
        runCatching { ensureTransitLines(style, if (transitOn && !driveNavNow) transitLines else emptyList(), transitMetro, transitTrains, darkTheme) }
        runCatching { ensureTransit(style, transitOn, accentMetro, accentTrains) }
    }
    // Bike-share stations (SPEC 8): their own source and layer, rebuilt on a new style or theme.
    LaunchedEffect(bikeStations, styleRef, darkTheme, amoled, poiIconScale, poiLabelScale) {
        val style = styleRef ?: return@LaunchedEffect
        runCatching {
            BikeShareMapLayer.apply(context, style, bikeStations, darkTheme, amoled, poiIconScale, poiLabelScale, below = TRANSIT_STOPS_LAYER)
        }
        // Other copies of the drawn stations step aside: the basemap's bike rental points, and
        // the open places near a station, now and once the tiles under them have loaded.
        val skipTiers = bikeStations.isNotEmpty()
        if (skipTiers != poiTiersSkipBikeRental) {
            poiTiersSkipBikeRental = skipTiers
            runCatching { applyPoiTierFilters(style, lastPoiFuelOnly ?: false) }
        }
        runCatching { hideBikeTwins(style, bikeStations) }
        kotlinx.coroutines.delay(2_000)
        runCatching { hideBikeTwins(style, bikeStations) }
    }
    // The shape being drawn is the last of `shapes` once it has two points (MapSurface appends it).
    // It draws from a source of its own, so a dragged point uploads that one shape: on one shared
    // source every move event would re-upload and re-tile every saved shape.
    val shapeDraft = drawDots?.takeIf { it.size >= 2 }?.let { dots ->
        shapes.lastOrNull()?.takeIf { it.pts.size == dots.size * 2 && it.pts[0] == dots[0].lat && it.pts[1] == dots[0].lng }
    }
    val savedShapes = if (shapeDraft != null) shapes.dropLast(1) else shapes
    LaunchedEffect(savedShapes, styleRef) {
        val style = styleRef ?: return@LaunchedEffect
        runCatching { ensureShapes(style, savedShapes) }.onFailure { android.util.Log.w("VelaShapes", "shapes: ${it.message}") }
    }
    // Turn arrows on the route at the turns ahead (issue #804), during a drive alone, up to the next
    // stop. Cut from the line drawn here (routePolyline), not the guidance line, which can run
    // meters to one side of it; off the main thread, since the drawn line is the long, smoothed one.
    // The step before the one in hand keeps its arrow: the car is still driving through the part
    // past the corner, and the drive ticker cuts it away as the car goes (TurnArrowCut).
    val turnArrowsFor = app.vela.ui.TurnArrows.input.value
    LaunchedEffect(turnArrowsFor, routePolyline, navMode, styleRef) {
        val style = styleRef ?: return@LaunchedEffect
        val f = turnArrowsFor
        val arrows = if (!navMode || f == null) emptyList() else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching { app.vela.core.nav.TurnArrowGeometry.arrows(f.route, f.step - 1, routePolyline.takeIf { it.size >= 2 } ?: f.route.polyline, f.untilM) }
                .getOrDefault(emptyList())
        }
        runCatching { ensureTurnArrows(style, arrows, turnArrowCut) }.onFailure { android.util.Log.w("VelaTurnArrows", "arrows: ${it.message}") }
        if (turnArrowCut.anyPending()) {
            kotlinx.coroutines.delay(TURN_ARROW_SHOW_MS)
            runCatching { turnArrowCut.showPending(style) }
        }
    }
    RouteLineWidthSync(styleRef)
    LaunchedEffect(shapeDraft, drawDots, styleRef) {
        val style = styleRef ?: return@LaunchedEffect
        runCatching { ensureShapeDraft(style, shapeDraft, drawDots.orEmpty()) }.onFailure { android.util.Log.w("VelaShapes", "draft: ${it.message}") }
    }
    LaunchedEffect(addressOverlays, styleRef, darkTheme, satelliteOn) {
        val style = styleRef ?: return@LaunchedEffect
        runCatching { style.layers.filter { it.id.startsWith("vela-addr-") }.forEach { style.removeLayer(it) } }
        runCatching { style.sources.filter { it.id.startsWith("vela-addr-src-") }.forEach { style.removeSource(it) } }
        // The overlay statewide data covers what OSM has too — hide the basemap number layer while the overlay
        // is active, or the SAME address renders twice at a slight offset (device-seen: "5611" / "5607" doubled).
        runCatching {
            val numbers = style.getLayer("vela-housenumber") ?: return@runCatching
            val wasHidden = numbers.visibility.value == Property.NONE
            numbers.setProperties(PropertyFactory.visibility(if (addressOverlays.isEmpty()) Property.VISIBLE else Property.NONE))
            // Shown again: its box stood still while it was hidden. Moved here it costs nothing
            // more, the visibility change re-lays out the tiles in this frame anyway.
            if (wasHidden && addressOverlays.isEmpty()) {
                mapRef?.let { m -> restrictHouseNumbers(m, m.projection.visibleRegion.latLngBounds, houseNumberBox) }
            }
        }
        // Over satellite imagery: white-with-black-halo like every other label (these layers
        // mount AFTER applySatelliteLabels' style-load sweep, so they style themselves).
        val txt = if (satelliteOn) "#ffffff" else if (darkTheme) "#9aa0a6" else "#8a8a8a"
        val halo = if (satelliteOn) "#000000" else if (darkTheme) "#1b2432" else "#ffffff"
        prefetchStreamed(addressOverlays)
        addressOverlays.forEachIndexed { i, uri ->
            runCatching {
                val srcId = "vela-addr-src-$i"
                style.addSource(overlaySource(srcId, uri) ?: return@runCatching)
                val layer =
                    SymbolLayer("vela-addr-$i", srcId).apply {
                        setSourceLayer("address") // tippecanoe layer name (build-address-region.sh: -l address)
                        // The archive carries tiles only at z16-17, and MapLibre's pmtiles path never
                        // cold-fetches a tile clamped 2+ levels below the camera - a layer minZoom of 19
                        // meant a cold source (fresh launch, zoom straight in) fetched nothing, silently,
                        // until some lower-zoom browse made tiles resident. So the layer arms at 17
                        // (in-zoom-range is what drives fetching) and the 50 ft UX gate lives in the
                        // TEXT FIELD: empty below z19, the number at 19+. Empty text means no symbols
                        // exist below the gate at all - an opacity-0 gate was tried first and worked,
                        // but it left every number doing invisible placement work each frame in the
                        // densest band on the map.
                        //
                        // The gate was a hard 19 (~50 ft) until issue #257: people zoomed in
                        // "closely" on a residential street, saw street names but no numbers, and
                        // concluded the feature did not exist. 18.3 is roughly one zoom step out -
                        // still close enough that a block does not carpet itself in numbers (which
                        // is what 17.5 did, user 2026-07-13), but reachable by an ordinary zoom-in.
                        // The last stretch FADES (see textOpacity) so they arrive rather than pop.
                        setMinZoom(17f)
                        setProperties(
                            PropertyFactory.textField(
                                Expression.step(
                                    Expression.zoom(), Expression.literal(""),
                                    Expression.stop(houseNumberMinZoom(), Expression.get("number")),
                                ),
                            ),
                            PropertyFactory.textOpacity(houseNumberFade()),
                            PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                            PropertyFactory.textSize(10f),
                            PropertyFactory.textColor(txt),
                            PropertyFactory.textHaloColor(halo),
                            PropertyFactory.textHaloWidth(if (satelliteOn) 1.8f else 1f),
                            // Numbers still YIELD to icons/labels (allow-overlap stays false), but they
                            // never enter the collision index themselves: nothing needs to dodge a house
                            // number, and keeping hundreds of them out of the index makes each placement
                            // pass at street zoom cheaper (they're the densest symbols on screen there).
                            PropertyFactory.textIgnorePlacement(true),
                        )
                    }
                // Anchor to the CLAIM twin, which sits where the visible controls layer used to
                // (above the basemap labels, below the ambient icons). Anchoring to the VISIBLE
                // controls layer broke the moment it moved to the bottom of the symbol stack
                // (2026-07-09): the numbers sank with it, below bridge geometry and the building
                // extrusions - drawn "under the buildings", and yielding to every basemap label
                // so only the odd out-of-footprint number survived.
                style.place(layer, MapLayerOrder.addressNumbers(StyleStack(style))) // top if neither: better than absent
            }
        }
    }

    // "3D buildings" setting → the basemap's building-3d fill-extrusion layer (z16+).
    // Extrusion is the most fragment-expensive thing the map draws, so this is the direct
    // lever for zoomed-in pan stutter on weaker GPUs. applyLight/applyDark color the layer
    // but never touch visibility, so this effect owns it (re-applied on style reload too).
    // Extrusions also hide while SATELLITE imagery is on: the gray 3D boxes drew on top of the
    // photo roofs (they sit above the raster in the layer stack) - wrong-looking AND the most
    // fragment-expensive thing on screen (user 2026-07-13).
    // Also forced off DURING NAV (2026-07-17): the tilted nav camera at z16+ is exactly where
    // extrusion's per-pixel cost peaks, for scenery nobody studies mid-drive - the battery lever.
    // And only while the map is TILTED (2026-09-30): seen straight down, the perspective camera
    // leans every tower away from the screen center and over the streets beside it (Midtown),
    // with nothing a top-down view gains from it; flat, the footprints draw alone, as Google's do.
    // The change fades (opacity transition) so tilting does not pop the buildings in.
    // The tilt gate is PAINT ONLY once the layer has been shown on a style: flat, it stays visible
    // at opacity 0, which MapLibre skips at render. A visibility change re-lays out every basemap
    // tile, which a gate on visibility pays twice per tilt. It is hidden outright only with the
    // setting off and in a drive, where the car-mode strip above re-lays out the basemap in the
    // same frame anyway. A walk or a ride keeps it at opacity 0.
    val b3dKeep = app.vela.ui.Buildings3d.on.value && !satelliteOn && !driveNavNow
    val buildings3d = b3dKeep && !driveLive && tilted3d.value
    LaunchedEffect(buildings3d, b3dKeep, styleRef) {
        runCatching {
            val style = styleRef ?: return@runCatching
            val l = style.getLayer("building-3d") as? FillExtrusionLayer ?: return@runCatching
            l.fillExtrusionOpacityTransition = org.maplibre.android.style.layers.TransitionOptions(B3D_FADE_MS, 0)
            val inStyle = b3dStyle[0] === style // visible on this style, drawn or at opacity 0
            when {
                buildings3d -> {
                    l.setProperties(PropertyFactory.visibility(Property.VISIBLE), PropertyFactory.fillExtrusionOpacity(1f))
                    b3dStyle[0] = style; b3dRaised[0] = true
                }
                // Flat again: a paint change, and the next tilt is one too.
                inStyle && b3dKeep -> {
                    l.setProperties(PropertyFactory.fillExtrusionOpacity(0f))
                    b3dRaised[0] = false
                }
                // On screen and no longer wanted: fade, then hide.
                inStyle && b3dRaised[0] -> {
                    b3dStyle[0] = null; b3dRaised[0] = false
                    l.setProperties(PropertyFactory.fillExtrusionOpacity(0f))
                    kotlinx.coroutines.delay(B3D_FADE_MS + 60)
                    // By id on the style: the layer object is not kept across the wait.
                    style.getLayer("building-3d")?.setProperties(PropertyFactory.visibility(Property.NONE))
                }
                // Nothing drawn (never shown on this style, or at opacity 0): no fade to play, and
                // the opacity is left at 0 so the next show fades in from nothing.
                else -> {
                    b3dStyle[0] = null; b3dRaised[0] = false
                    l.setProperties(PropertyFactory.visibility(Property.NONE), PropertyFactory.fillExtrusionOpacity(0f))
                }
            }
        }
    }

    // POI icon-size multiplier (user 2026-07-15): re-set the size expressions with the scale
    // baked in. The base curves live at layer creation; this re-applies them scaled on style
    // (re)load and whenever the Settings value changes. Low-density screens (car head units)
    // render the fixed-px bitmaps physically huge - a 0.7x here is the fix that doesn't touch
    // phones (their default stays 1.0).
    // The ambient layer is made once per style with the setting it had then; a change re-sets its names.
    LaunchedEffect(styleRef, namesSooner) {
        val st = styleRef ?: return@LaunchedEffect
        runCatching { st.getLayer(AMBIENT_LAYER)?.setProperties(PropertyFactory.textField(ambientLabelField(namesSooner))) }
    }
    LaunchedEffect(styleRef, poiIconScale, poiLabelScale) {
        val st = styleRef ?: return@LaunchedEffect
        val sc = poiIconScale
        val lc = poiLabelScale
        runCatching {
            st.getLayer(AMBIENT_LAYER)?.setProperties(
                PropertyFactory.iconSize(
                    Expression.interpolate(
                        Expression.linear(), Expression.get("prominence"),
                        Expression.stop(0.0, 0.78f * sc), Expression.stop(8.0, 1.3f * sc),
                    ),
                ),
                PropertyFactory.textSize(
                    Expression.interpolate(
                        Expression.linear(), Expression.get("prominence"),
                        Expression.stop(0.0, 11f * lc), Expression.stop(8.0, 14f * lc),
                    ),
                ),
            )
            st.getLayer(AMBIENT_DOT_LAYER)?.setProperties(
                PropertyFactory.circleRadius(
                    Expression.interpolate(
                        Expression.linear(), Expression.get("prominence"),
                        Expression.stop(0.0, 2.6f * sc), Expression.stop(8.0, 4.2f * sc),
                    ),
                ),
            )
            listOf("poi_r1", "poi_r7", "poi_r20").forEach { id ->
                st.getLayer(id)?.setProperties(PropertyFactory.iconSize(0.8f * sc))
            }
            st.getLayer(TRANSIT_STOPS_LAYER)?.setProperties(
                PropertyFactory.iconSize(transitStopSize(sc)),
                PropertyFactory.textSize(10.5f * lc),
            )
            st.getLayer(OSM_STATIONS_LAYER)?.setProperties(
                PropertyFactory.iconSize(osmStationSize(sc)),
                PropertyFactory.textSize(11f * lc),
            )
            val controlsScaled = Expression.interpolate(
                Expression.linear(), Expression.zoom(),
                Expression.stop(15.5f, 0.98f * sc), Expression.stop(17f, 1.37f * sc), Expression.stop(19f, 1.95f * sc),
            )
            st.getLayer(CONTROLS_LAYER)?.setProperties(PropertyFactory.iconSize(controlsScaled))
            st.getLayer(CONTROLS_CLAIM_LAYER)?.setProperties(PropertyFactory.iconSize(controlsScaled))
            // Layers the first cut MISSED (2026-07-20, car-screen report "POIs still a bit large
            // sometimes"): search-result pins/rating bubbles, the collapsed result dots, saved-place
            // pins and the flock badges all kept their fixed-px size while everything around them
            // shrank - on a low-density head unit exactly these (a gas search, a saved spot) were
            // the "sometimes" giants. Base values mirror layer creation; keep them in lockstep.
            st.getLayer(MARKERS_LAYER)?.setProperties(
                PropertyFactory.iconSize(1.15f * sc),
                PropertyFactory.textSize(13f * lc),
            )
            st.getLayer(MARKERS_DOTS_LAYER)?.setProperties(PropertyFactory.iconSize(sc))
            // 1.35x: measured on the Davis fixture at browse zoom, a typical POI icon's disc is 65 px
            // on screen and a prominent one 77; the list pin was 48 at 1x and 60 at 1.25x, so it read
            // smaller than every icon beside it (issue #618). 1.35x puts its ringed disc at 65.
            st.getLayer(SAVED_LAYER)?.setProperties(PropertyFactory.iconSize(savedPinSize(sc)))
            st.getLayer(FLOCK_LAYER)?.setProperties(
                PropertyFactory.iconSize(
                    Expression.interpolate(
                        Expression.linear(), Expression.zoom(),
                        Expression.stop(14f, 0.7f * sc), Expression.stop(17f, 1.0f * sc), Expression.stop(19f, 1.35f * sc),
                    ),
                ),
            )
        }
    }

    // Free-drive follow (no route open, driveFollowing on): a per-frame ticker that does for
    // browsing what the nav ticker does for navigating - it OWNS the location source so the
    // heading beam eases smoothly (killing the per-recomposition compass jitter) and glides the
    // camera onto the live fix north-up (the user's own zoom, no tilt/rotation). Keyed on
    // driveFollowing so it only spins while the user is actually being followed; a pan drops the
    // flag and this relaunches into the reset branch, handing the source back to applyData.
    LaunchedEffect(navMode, driveFollowing) {
        if (navMode || !driveFollowing) {
            browseBeam[0] = Float.NaN   // applyData paints the raw fix again once we're not following
            browseCam[0] = Double.NaN
            browseDot[0] = Double.NaN; browseDot[2] = 0.0; browseDot[3] = 0.0
            lastBrowse[0] = Double.NaN
            browseDrive[1] = 0.0; browseDrive[2] = Double.NaN; browseDrive[3] = 0.0; browseDrive[4] = 0.0
            browseZoomGoal[0] = Double.NaN
            if (navMode) browseUserTilt[0] = Double.NaN // a pan or a sheet keeps the angle, like Google's
            browseEst.reset()
            roadSnap.clear(); snapOff[0] = 0.0; snapOff[1] = 0.0; roadQuery.clear(); snapUse[1] = Double.NaN
            browseEngaged[0] = false; browseSeeking[0] = false
            browseFlying[0] = false // whatever canceled the follow also canceled the flight (onCancel), but never leak
            return@LaunchedEffect
        }
        // A drive drawn free (paused, or off its route) hands over heading-up at the drive's speed. Started north-up, the map
        // turned to north and back while the slow speed average caught up (SPEC 4.6, Pause).
        if (navFreeHolder.value) {
            browseDrive[1] = 1.0
            browseDrive[0] = navPuck.speed; browseDrive[4] = navPuck.speed
            browseDrive[2] = mapRef?.cameraPosition?.bearing ?: Double.NaN
        }
        var lastNanos = 0L
        // IDLE PACING (2026-09-29): this loop ran every frame for as long as the bare map was
        // open with follow on (the default), settled or not: Perfetto on the 4a showed ~59
        // animation frames a second and ~9% of a core on the main thread with nothing on screen
        // changing. After BROWSE_IDLE_FRAMES frames with nothing to move it waits
        // BROWSE_IDLE_TICK_MS between checks; the first frame that moves anything resets it.
        var idleFrames = 0
        var wasHidden = false
        while (true) {
            if (idleFrames > BROWSE_IDLE_FRAMES) kotlinx.coroutines.delay(BROWSE_IDLE_TICK_MS)
            val now = withFrameNanos { it }
            idleFrames++
            val dt = (if (lastNanos == 0L) 0.0 else ((now - lastNanos) / 1e9)).toFloat().coerceIn(0f, 0.1f)
            lastNanos = now
            val style = styleRef ?: continue
            val loc = myLocationHolder.value ?: continue
            // Nothing of the map can be seen (MapHidden): the follow estimate and the camera's
            // position keep moving at the idle pace, and nothing is written. The frame the map
            // shows again, the bearing and tilt, which ease from the live camera, land at once.
            val hidden = MapHidden.now
            var snapAtt = false
            if (hidden != wasHidden) {
                wasHidden = hidden
                if (!hidden) {
                    mapShownAgain()
                    lastBrowse[0] = Double.NaN
                    snapAtt = true
                    idleFrames = 0
                }
            }
            // Ease the beam toward the freshest heading (compass when stopped, GPS course when
            // moving). Hold the last angle when neither is available so the cone doesn't snap to 0.
            // While DRIVING the GPS course leads - a car body wrecks the magnetometer, and the
            // heading-up camera below keys off course, so the puck and the map must agree. With
            // the road heading on, the snapped road's direction stands in for the course.
            val course = myBearingHolder.value
            val drivenBrg = if (course != null && !snapUse[1].isNaN()) snapUse[1].toFloat() else course
            val tgt = if (browseDrive[1] > 0.5) drivenBrg ?: compassHeadingHolder.value
            else compassHeadingHolder.value ?: myBearingHolder.value
            if (tgt != null) browseBeam[0] = if (browseBeam[0].isNaN()) tgt else smoothBearing(browseBeam[0], tgt, dt, 0.15f)
            val beam = if (browseBeam[0].isNaN()) 0f else browseBeam[0]
            // The follow target is a continuously integrated ESTIMATE (FollowEstimator): a new fix
            // is a partial correction, not a new anchor, and the speed keeps integrating along the
            // course every frame. The old dead-reckon re-anchored on each fix, and since the fix it
            // anchored to is the VM's parked-hold low-passed position (lagging at city speed), every
            // re-anchor stepped the target back: the camera surged and stalled once a second (user
            // 2026-09-16). While moving the estimator eats the RAW accepted fix, which has no lag;
            // slow or stopped it follows the smoothed one so a parked car's noise stays held.
            if (browseFixRef[0] !== loc) {
                browseFixRef[0] = loc
                val nowMs = android.os.SystemClock.elapsedRealtime()
                val spd = (mySpeedHolder.value ?: 0f).toDouble()
                val crs = myBearingHolder.value?.toDouble()
                val raw = myFixRawHolder.value
                val fx = if (spd > 1.5 && raw != null) raw else loc
                // Driving with no route: move the fix onto the road it runs along (RoadSnap), from
                // the roads the map has drawn. The query blocks on the render thread, so one answer
                // covers the next few seconds of road (RoadSnapQuery). With `roadHeading` on, the
                // road's direction there also turns the view, in place of the course (#1131).
                val snapMap = mapRef
                val snapPos = !app.vela.ui.AppTune.on("roadSnapOff", false)
                val snapHdg = RoadHeadingDials.on()
                if (browseDrive[1] > 0.5 && snapMap != null && (snapPos || snapHdg)) {
                    val t0 = System.nanoTime()
                    // Not on a hidden map: the query waits on the render thread, which the cap slows.
                    val roads = if (!hidden && spd >= app.vela.core.location.RoadSnap.START_MPS && crs != null)
                        roadQuery.roadsNear(snapMap, style, fx.lat, fx.lng, spd, nowMs) else null
                    if (snapHdg) roadSnap.onFix(fx.lat, fx.lng, spd, crs, roads, nowMs, RoadHeadingDials.spanM(), RoadHeadingDials.bendDeg(), vertexNotRival = true)
                    else roadSnap.onFix(fx.lat, fx.lng, spd, crs, roads, nowMs)
                    snapQueryMs[0] = (System.nanoTime() - t0) / 1e6
                    snapUse[0] = if (snapPos) 1.0 else 0.0
                    snapUse[1] = if (snapHdg && crs != null && !roadSnap.roadDeg.isNaN()) RoadHeadingDials.steer(roadSnap, crs) else Double.NaN
                    // adb only (`setprop debug.vela.tune.dotLog 1`): meters and angles, never a position.
                    if (app.vela.ui.AppTune.localOn("dotLog")) android.util.Log.d("VelaDot", String.format(java.util.Locale.US,
                        "snap: %s, %d roads near, %.1f ms (query %d: %.1f, read %.1f), road %s", if (!roadSnap.lastDistM.isNaN()) String.format(java.util.Locale.US, "%.1f m to the road", roadSnap.lastDistM)
                            else if (roadSnap.snapped) "held" else "none", roads?.size ?: -1, snapQueryMs[0], roadQuery.queries, roadQuery.lastQueryMs, roadQuery.lastConvertMs,
                        if (crs == null || roadSnap.roadDeg.isNaN()) "none" else String.format(java.util.Locale.US, "%+.1f deg off the course%s", app.vela.car.CarLiveMath.angleDelta(crs, roadSnap.roadDeg), if (snapUse[1].isNaN()) "" else ", steering")))
                } else {
                    if (roadSnap.snapped) roadSnap.clear()
                    snapUse[1] = Double.NaN
                }
                // The course the follow glides along and turns by: the road's direction while it steers.
                val steerCrs = if (crs != null && !snapUse[1].isNaN()) snapUse[1] else crs
                // The fix is about 150 ms old (FixAge): carried along its course to now, as on a drive.
                val leadM = if (steerCrs != null && spd > 1.5 && app.vela.ui.AppTune.value("fixLead", 1.0) >= 0.5)
                    spd * FixAge.ageMs(loc) / 1000.0 else 0.0
                val leadBr = Math.toRadians(steerCrs ?: 0.0)
                val leadLat = leadM * kotlin.math.cos(leadBr) / 111_320.0
                val leadLng = leadM * kotlin.math.sin(leadBr) / (111_320.0 * kotlin.math.cos(Math.toRadians(fx.lat)).coerceAtLeast(0.1))
                browseEst.onFix(fx.lat + roadSnap.offLat * snapUse[0] + leadLat, fx.lng + roadSnap.offLng * snapUse[0] + leadLng, spd, steerCrs, nowMs)
                browseFix[3] = spd
                browseFix[4] = steerCrs ?: Double.NaN
            }
            browseEst.step(dt.toDouble(), android.os.SystemClock.elapsedRealtime())
            val tgtLat = if (browseEst.lat.isNaN()) loc.lat else browseEst.lat
            val tgtLng = if (browseEst.lng.isNaN()) loc.lng else browseEst.lng
            // Ease the camera toward the (reckoned) target (paused during pinch and tilt gestures).
            val cam = mapRef
            var camLat = tgtLat; var camLng = tgtLng
            var lookLat = tgtLat; var lookLng = tgtLng // camera aim point (ahead of the puck while driving)
            var attSettling = false // true while bearing/tilt are still easing (to course-up or north-up)
            if (cam != null && !scaling[0] && !shoving[0] && !twoDown[0] && !browseFlying[0]) {
                if (browseCam[0].isNaN()) {
                    val cp = cam.cameraPosition
                    // First follow-engagement. If the camera is zoomed OUT past street level - a cold
                    // launch, a crash relaunch, or a locate tap from a far view - FLY to the fix at
                    // street zoom (AUDIT FIX 4, 2026-07-15: this used to be an instant moveCamera
                    // teleport that also canceled the launch flight). One owned animateCamera; the
                    // ticker parks (browseFlying) until it lands. The flag clears in BOTH onFinish
                    // and onCancel - a leaked flag would kill follow for the session, and a missing
                    // cancel path would resurrect the "came back zoomed to the whole US" bug this
                    // snap was added for. browseCam stays NaN through the flight, so the next frame
                    // reseeds from the LANDED camera - if the fix moved mid-flight, the ease just
                    // glides the difference. A normal street camera is still preserved (else branch).
                    if (cp.zoom < 14.0 && !browseEngaged[0]) {
                        browseEngaged[0] = true
                        browseFlying[0] = true
                        flightDepth[0]++
                        cam.animateCamera(
                            CameraUpdateFactory.newLatLngZoom(MLLatLng(loc.lat, loc.lng), 15.5),
                            650,
                            object : MapLibreMap.CancelableCallback {
                                override fun onFinish() { browseFlying[0] = false; if (flightDepth[0] > 0) flightDepth[0]-- }
                                override fun onCancel() { browseFlying[0] = false; if (flightDepth[0] > 0) flightDepth[0]-- }
                            },
                        )
                        continue
                    } else {
                        browseEngaged[0] = true
                        browseSeeking[0] = true
                        browseCam[0] = cp.target?.latitude ?: loc.lat
                        browseCam[1] = cp.target?.longitude ?: loc.lng
                    }
                }
                // tau 0.22 s (was 0.16): a slightly longer time-constant keeps the camera CHASING
                // between the ~1 Hz fixes instead of coasting to each one and stopping, so the follow
                // reads as a continuous glide (closer to the nav feel) rather than a per-second ease.
                val k = (1f - kotlin.math.exp(-dt / 0.22f)).toDouble()
                // A target past FOLLOW_JUMP_M (a stale last-known spot replaced by a fresh fix, a
                // relaunch far from where the app last was) is a jump, not motion: easing across it
                // dragged the map through every tile in between.
                val farLat = (tgtLat - browseCam[0]) * 111_320.0
                val farLng = (tgtLng - browseCam[1]) * 111_320.0 * kotlin.math.cos(Math.toRadians(tgtLat))
                val far2 = farLat * farLat + farLng * farLng
                if (far2 > FOLLOW_JUMP_M * FOLLOW_JUMP_M) {
                    browseCam[0] = tgtLat; browseCam[1] = tgtLng
                } else if (browseFix[3] < 0.5 && far2 < FOLLOW_STILL_DEADBAND_M * FOLLOW_STILL_DEADBAND_M) {
                    // Standing still: a fix's meter of noise is not motion. Easing after it reset
                    // the idle count every second, so the loop never slowed down with real GPS
                    // (it was measured idle with a simulated, noiseless location).
                } else {
                    browseCam[0] += (tgtLat - browseCam[0]) * k
                    browseCam[1] += (tgtLng - browseCam[1]) * k
                }
                camLat = browseCam[0]; camLng = browseCam[1]
                lookLat = camLat; lookLng = camLng
                val cp = cam.cameraPosition
                // DRIVING mode latches on at driving speed (smoothed, so one noisy fix can't
                // flip it) and only the follow ending releases it - a red light HOLDS the
                // heading-up attitude rather than levelling out (user 2026-07-15: the free-drive
                // camera must track the heading like navigation; the earlier north-up ask turned
                // out to be about the puck moving SIDEWAYS, and course-up is what Google does).
                browseDrive[0] += (browseFix[3] - browseDrive[0]) * (1.0 - kotlin.math.exp(-dt / 1.0))
                // The latch reads a slower average (FREE_HEADING_UP_TAU_S). On the 1 s average a
                // single noisy 4 m/s fix on foot passed 2.5, and the map then turned with the
                // walker for the rest of the follow.
                browseDrive[4] += (browseFix[3] - browseDrive[4]) * (1.0 - kotlin.math.exp(-dt / FREE_HEADING_UP_TAU_S))
                if (browseDrive[1] < 0.5 && browseDrive[4] > FREE_HEADING_UP_MPS && !browseFix[4].isNaN()) browseDrive[1] = 1.0
                // "Keep north up", or "Turn the map as you drive" off: still driving (the beam keeps
                // preferring the GPS course), but the camera takes the north-up branch below.
                val headingUp = browseDrive[1] > 0.5 && !northLockHolder.value && app.vela.ui.TurnWithTravel.on.value
                val tiltGoal = if (!browseUserTilt[0].isNaN()) browseUserTilt[0]
                    else if (headingUp) 55.0 else 0.0
                if (headingUp) {
                    // Heading-up, nav-style: ease the live camera toward the course (updated only
                    // while the course is trustworthy - above walking speed), tilt toward nav's 55,
                    // and aim the camera a speed-scaled distance AHEAD of the puck so the road
                    // ahead owns the view. Nav gets that framing from sticky camera padding; a
                    // projected aim point does the same job with nothing to un-stick when the
                    // follow drops.
                    if (browseFix[3] > 2.0 && !browseFix[4].isNaN()) browseDrive[2] = browseFix[4]
                    val crs = if (browseDrive[2].isNaN()) cp.bearing else browseDrive[2]
                    val db = ((crs - cp.bearing + 540.0) % 360.0) - 180.0
                    // The course and the speed only change once per ~1 Hz fix. Eased at the 0.22 s
                    // position constant, each fix's small course and speed noise became a quick
                    // rotate / quick aim shift followed by a pause: the "jump, pause, jump, pause"
                    // the user still saw on free drives (2026-09-16). Same cure as the nav camera:
                    // the bearing's time constant follows the SIZE of its error (slow for noise,
                    // quick for a real turn), and the speed-scaled look-ahead eases slowly, since it
                    // only needs to track town versus highway.
                    val brgTau = (CAM_BRG_TAU_STILL + (CAM_BRG_TAU_TURN - CAM_BRG_TAU_STILL) *
                        (kotlin.math.abs(db) / CAM_BRG_TURN_DEG).coerceAtMost(1.0)).toFloat()
                    val kBrg = if (snapAtt) 1.0 else (1f - kotlin.math.exp(-dt / brgTau)).toDouble()
                    browseAtt[0] = (cp.bearing + db * kBrg + 360.0) % 360.0
                    browseAtt[1] = cp.tilt + (tiltGoal - cp.tilt) * (if (snapAtt) 1.0 else k)
                    val kLook = (1f - kotlin.math.exp(-dt / FREE_LOOKAHEAD_TAU_S)).toDouble()
                    // Drawn free, the drive's camera padding still frames the road ahead.
                    val lookGoal = if (navFreeHolder.value) 0.0 else (browseDrive[0] * 5.0).coerceAtMost(250.0)
                    browseDrive[3] += (lookGoal - browseDrive[3]) * kLook
                    val lr = Math.toRadians(crs)
                    lookLat = camLat + browseDrive[3] * kotlin.math.cos(lr) / 111_320.0
                    lookLng = camLng + browseDrive[3] * kotlin.math.sin(lr) /
                        (111_320.0 * kotlin.math.cos(Math.toRadians(camLat)).coerceAtLeast(0.1))
                    // Settling while any of the three still moves visibly. It was simply true here,
                    // so a car parked after a drive with no route kept the loop (and the map) at
                    // 60 fps for as long as the app stayed open.
                    attSettling = kotlin.math.abs(db) > 0.15 || kotlin.math.abs(tiltGoal - cp.tilt) > 0.15 ||
                        kotlin.math.abs(lookGoal - browseDrive[3]) > 0.3
                } else {
                    // North-up with automatic flat tilt or the user-selected tilt, against the live camera every
                    // frame, not a one-shot shadow: the first cut copied bearing/tilt once when
                    // follow engaged and eased that copy, so any rotation arriving from OUTSIDE the
                    // ticker afterwards (a camera animation, a restored rotated camera - anything
                    // that isn't a follow-dropping gesture) was invisible to it and the map stayed
                    // rotated (user drive 2026-07-14). Reading the real values each frame
                    // self-corrects no matter where the rotation came from; the built-in compass
                    // shows while it settles and fades at north. A manual rotate is a gesture,
                    // which drops follow, so fingers still win.
                    val realBrg = ((cp.bearing + 540.0) % 360.0) - 180.0 // signed, eases to 0
                    attSettling = kotlin.math.abs(realBrg) > 0.15 || kotlin.math.abs(tiltGoal - cp.tilt) > 0.15
                    browseAtt[0] = realBrg * (if (snapAtt) 0.0 else 1.0 - k)
                    browseAtt[1] = cp.tilt + (tiltGoal - cp.tilt) * (if (snapAtt) 1.0 else k)
                }
            } else {
                browseCam[0] = Double.NaN // released (pinch) → re-seed from the live camera on re-attach
            }
            // Skip the native calls when nothing moved enough to see (a settled follow at a red
            // light shouldn't re-upload the point + re-drive the camera 60×/s). ~1e-6 deg is well
            // under a pixel at street zoom; 0.4 deg of heading is invisible on the cone.
            // WHERE THE DOT IS DRAWN. Following a move, at the eased camera position (at the raw fix
            // the dot teleported forward on the map each 1 Hz fix while the camera eased to catch
            // up). On the fix itself while standing still (the camera rests up to
            // FOLLOW_STILL_DEADBAND_M off it), while a pinch or a pan has the camera, and while the
            // camera glides back to the fix after one (#889). Switching between the two used to
            // jump the dot by the gap, up to 3 m: 40 px at z20, at the end of every pinch and when
            // a pinch began (user 2026-11-18). The gap is now carried across the switch and faded
            // out over DOT_HANDOFF_TAU_S, so the dot never jumps.
            if (browseSeeking[0] && !browseCam[0].isNaN() && loc.distanceTo(LatLng(browseCam[0], browseCam[1])) < SEEK_DONE_M) browseSeeking[0] = false
            val onFix = cam == null || scaling[0] || shoving[0] || twoDown[0] || browseFlying[0] || browseSeeking[0] || browseFix[3] < 0.5
            // The road snap's offset, eased in and out (the follow estimate takes it with each fix).
            val snapK = 1.0 - kotlin.math.exp(-dt / SNAP_EASE_S).toDouble()
            val snapLat = roadSnap.offLat * snapUse[0]; val snapLng = roadSnap.offLng * snapUse[0]
            snapOff[0] += (snapLat - snapOff[0]) * snapK
            snapOff[1] += (snapLng - snapOff[1]) * snapK
            if (kotlin.math.abs(snapOff[0] - snapLat) < 1e-8 && kotlin.math.abs(snapOff[1] - snapLng) < 1e-8) { snapOff[0] = snapLat; snapOff[1] = snapLng }
            val baseLat = if (onFix) loc.lat + snapOff[0] else camLat
            val baseLng = if (onFix) loc.lng + snapOff[1] else camLng
            if (onFix != browseDotOnFix[0]) {
                browseDotOnFix[0] = onFix
                if (!browseDot[0].isNaN() && LatLng(browseDot[0], browseDot[1]).distanceTo(LatLng(baseLat, baseLng)) < DOT_HANDOFF_MAX_M) {
                    browseDot[2] = browseDot[0] - baseLat; browseDot[3] = browseDot[1] - baseLng
                }
            }
            val fade = kotlin.math.exp(-dt / DOT_HANDOFF_TAU_S).toDouble()
            browseDot[2] *= fade; browseDot[3] *= fade
            if (kotlin.math.abs(browseDot[2]) < 1e-8 && kotlin.math.abs(browseDot[3]) < 1e-8) { browseDot[2] = 0.0; browseDot[3] = 0.0 }
            val dotLat = baseLat + browseDot[2]
            val dotLng = baseLng + browseDot[3]
            val dotMoved = browseDot[0].isNaN() || kotlin.math.abs(dotLat - browseDot[0]) > 1e-7 || kotlin.math.abs(dotLng - browseDot[1]) > 1e-7
            val moved = lastBrowse[0].isNaN() || attSettling || dotMoved ||
                kotlin.math.abs(camLat - lastBrowse[0]) > 1e-6 ||
                kotlin.math.abs(camLng - lastBrowse[1]) > 1e-6 ||
                kotlin.math.abs(beam - lastBrowse[2]) > 0.4
            // The locate tap's standard zoom rides the ticker (an animateCamera would be canceled
            // by the ticker's own writes a frame later): ease toward the goal, retire it on arrival.
            var zoomEase = Double.NaN
            if (cam != null && !scaling[0] && !shoving[0] && !twoDown[0] && !browseFlying[0] && !browseZoomGoal[0].isNaN()) {
                val z = cam.cameraPosition.zoom
                if (kotlin.math.abs(browseZoomGoal[0] - z) < 0.02) browseZoomGoal[0] = Double.NaN
                else zoomEase = z + (browseZoomGoal[0] - z) * (1f - kotlin.math.exp(-dt / 0.22f)).toDouble()
            }
            // Nothing is written to a hidden map, so a move under it does not hold this loop at the
            // display's rate: it keeps its idle pace until the map shows again (MapHidden).
            if (MapHidden.keepsFrameRate(moved || !zoomEase.isNaN() || browseFlying[0], hidden)) idleFrames = 0
            if (!hidden && (moved || !zoomEase.isNaN())) {
                // The dot where the block above put it (the eased position, or the fix).
                setMeSource(style, LatLng(dotLat, dotLng), beam)
                browseDot[0] = dotLat; browseDot[1] = dotLng
                if (cam != null && !scaling[0] && !shoving[0] && !twoDown[0] && !browseFlying[0]) {
                    if (attSettling || !zoomEase.isNaN() || (browseDrive[1] > 0.5 && !northLockHolder.value && app.vela.ui.TurnWithTravel.on.value)) {
                        // Easing attitude (course-up while driving, back to north-up flat
                        // otherwise): drive it alongside the aim point (zoom left unset =
                        // preserved, so a pinch level survives). While driving the aim point
                        // rides AHEAD of the puck, which puts the puck low on the screen.
                        cam.moveCamera(
                            CameraUpdateFactory.newCameraPosition(
                                CameraPosition.Builder()
                                    .target(MLLatLng(lookLat, lookLng))
                                    .bearing((browseAtt[0] + 360.0) % 360.0)
                                    .tilt(browseAtt[1].coerceAtLeast(0.0))
                                    .apply { if (!zoomEase.isNaN()) zoom(zoomEase) }
                                    .build(),
                            ),
                        )
                    } else {
                        cam.moveCamera(CameraUpdateFactory.newLatLng(MLLatLng(camLat, camLng)))
                    }
                }
                lastBrowse[0] = camLat; lastBrowse[1] = camLng; lastBrowse[2] = beam.toDouble()
            }
        }
    }

    // The in-nav ROUTE OVERVIEW (Google's fly-over): fit the road AHEAD while the drive keeps
    // navigating - the VM marked the camera detached, so the follow ticker has already stepped
    // aside and the existing Re-center button glides back into the puck-low follow. Camera only;
    // guidance, voice and the puck (which keeps moving along the overview) are untouched.
    // LIVE (issue #352): Google's overview keeps refitting to the road still ahead as you drive,
    // so the frame tightens towards the destination and the last turns are readable. Ours was a
    // one-shot fit of the whole route, origin to destination. After the first fit the effect
    // keeps refitting arrow-to-destination every few seconds until a pan, a pinch or Re-center
    // ends it (`overviewLive`, cleared by those handlers). Keyed on the polyline too, so a
    // reroute refits the NEW route; a polyline change while the overview is not live is ignored
    // (the tick is the user's request, the polyline key is not). Paused or off the route
    // (`navFreeDrawn`) it stays up, with the car itself in the frame.
    LaunchedEffect(navOverviewTick, routePolyline) {
        val fresh = overviewTickSeen[0] != navOverviewTick
        overviewTickSeen[0] = navOverviewTick
        fun driving() = navModeHolder.value || navFreeHolder.value
        if (navOverviewTick == 0 || !driving() || routePolyline.size < 2) return@LaunchedEffect
        if (!fresh && !overviewLive[0]) return@LaunchedEffect
        val map = mapRef ?: return@LaunchedEffect
        fun fitRemaining(animMs: Int) {
            val cum = routeCum
            if (cum.size != routePolyline.size || cum.isEmpty()) return
            // A new route's arrow is not placed until its first fix: its progress is still the old
            // route's, which framed the end of the new one.
            val me = myLocationHolder.value
            val fromM = (if (navPuck.engaged || me == null) navPuck.progressM else progressAlong(routePolyline, me) * cum.last()).coerceIn(0.0, cum.last())
            val b = MLLatLngBounds.Builder()
            if (!navPuck.engaged && me != null) b.include(MLLatLng(me.lat, me.lng))
            val (p0, _) = pointAtMeters(routePolyline, cum, fromM)
            b.include(MLLatLng(p0.lat, p0.lng))
            for (i in indexAtMeters(cum, fromM) until routePolyline.size) b.include(MLLatLng(routePolyline[i].lat, routePolyline[i].lng))
            b.include(MLLatLng(routePolyline.last().lat, routePolyline.last().lng))
            // What the fit keeps clear. Portrait: the turn card above, the bar below, the route bar
            // strip at the left, the button column at the right. Landscape: the turn card and the
            // bar are a column down the LEFT side, so the whole column is kept clear and the top
            // and bottom need little; at the portrait margins the start of the route sat under
            // that column (issue #682).
            val padDens = context.resources.displayMetrics.density
            val leftCol = leftInsetHolder.value
            val pad = if (leftCol > 0) intArrayOf(
                leftCol + (28 * padDens).toInt(), (map.height * 0.12).toInt(), (104 * padDens).toInt(), (map.height * 0.12).toInt(),
            ) else intArrayOf(
                (40 * padDens).toInt(), (map.height * 0.30).toInt(), (104 * padDens).toInt(), (map.height * 0.22).toInt(),
            )
            if (animMs <= 0) {
                // A fresh overview CUTS to the fit (no flight across zoom levels) under the veil.
                val dens = context.resources.displayMetrics.density
                runCatching {
                    map.moveCamera(
                        CameraUpdateFactory.newLatLngBounds(
                            b.build(), 0.0, 0.0,
                            pad[0], pad[1], pad[2], pad[3],
                        ),
                    )
                    cutReveal()
                }
                return
            }
            runCatching {
                // Fit NORTH-UP and FLAT (the bearing/tilt overload): the plain bounds fit kept the
                // follow's rotated 55-degree camera, and a tilted, rotated fit shows LESS than the
                // whole route however correct the math (user 2026-07-15: "doesn't quite show the
                // full route") - Google's overview levels out too.
                flightDepth[0]++
                // The RIGHT margin clears the nav FAB column (overview / mute / search, ~88 dp
                // wide with its margin): at a flat 70 px a destination to the south-east could sit
                // under the buttons, which Google never lets happen (issue #352 follow-up). The
                // left keeps room for the route bar strip.
                val dens = context.resources.displayMetrics.density
                map.animateCamera(
                    CameraUpdateFactory.newLatLngBounds(
                        b.build(), 0.0, 0.0,
                        pad[0], pad[1], pad[2], pad[3],
                    ),
                    animMs,
                    flightCb(),
                )
            }
        }
        // The puck-low top padding would skew a bounds fit; the follow re-applies it per frame
        // when Re-center re-attaches.
        if (fresh) map.moveCamera(CameraUpdateFactory.paddingTo(0.0, 0.0, 0.0, 0.0))
        overviewLive[0] = true
        // OVERVIEW DECLUTTER (user 2026-09-30, "still laggy when it zooms out"): the whole route on
        // screen is many tiles of places, street names and signs to place at once, none of which
        // the overview is for. They go before the cut and come back in `finally`, which runs
        // however the overview ends (Re-center, a pan, a reroute re-keying this effect). Major
        // road names and the shields stay, so the roads you drive still read.
        // The turn declutter hands its layers back first, or the overview would not see them as
        // visible and would leave them up when the declutter restores them.
        turnDeclutter.restore(styleRef) { applyOpenPlacesHidden(it) }
        // Ids and the style they were hidden on, never the layer objects: after a style reload
        // (a theme flip at dusk, the offline basemap mounting) those belong to a style that is
        // gone, and a call on one goes into freed native memory.
        val hiddenForOverview = ArrayList<String>()
        val hiddenOn = styleRef?.takeIf { it.isFullyLoaded }
        hiddenOn?.let { st ->
            for (layer in st.layers) {
                val id = layer.id
                if (OVERVIEW_HIDE_PREFIXES.any { id.startsWith(it) } && layer.visibility.value != Property.NONE) {
                    layer.setProperties(PropertyFactory.visibility(Property.NONE))
                    hiddenForOverview += id
                }
            }
        }
        try {
            fitRemaining(if (fresh) 0 else 700)
            while (overviewLive[0] && driving()) {
                // Waits in short steps, so whatever ends the overview gets its layers back at once.
                var waited = 0
                while (waited < OVERVIEW_REFIT_MS && overviewLive[0] && driving()) {
                    kotlinx.coroutines.delay(250)
                    waited += 250
                }
                if (!overviewLive[0] || !driving()) break
                if (!MapHidden.now) fitRemaining(600) // a flight nobody can see is frames for nothing
            }
        } finally {
            val st = styleRef
            if (st != null && st === hiddenOn && st.isFullyLoaded) hiddenForOverview.forEach { id ->
                runCatching { st.getLayer(id)?.setProperties(PropertyFactory.visibility(Property.VISIBLE)) }
            }
        }
    }

    // Center on the user ONCE per session, the moment the map AND the first fix are both ready. A cold
    // launch gets this for free, but a crash relaunch restores MapLibre's last (wide) camera and the
    // seeded center doesn't reliably override it (user 2026-07-12: "came back zoomed to the whole US;
    // it can take a sec for the location to resolve"). Runs in the VIEW layer, so it fires AFTER the map
    // is ready and the fix has landed - and waits for that fix however long it takes. Skipped once the
    // user has taken the wheel (a pan, or a search/route already owns the camera).
    val didLaunchCenter = remember { booleanArrayOf(startFramed) }
    LaunchedEffect(mapRef, myLocation, navMode) {
        if (didLaunchCenter[0]) return@LaunchedEffect
        val cam = mapRef ?: return@LaunchedEffect
        val loc = myLocation ?: return@LaunchedEffect
        // Nav owns the camera, or the user already took control → don't grab it; just retire the one-shot.
        if (navMode || gestureMove[0] || keyMove[0] || markers.isNotEmpty() || routePolyline.isNotEmpty()) {
            didLaunchCenter[0] = true
            return@LaunchedEffect
        }
        didLaunchCenter[0] = true
        runCatching {
            flightDepth[0]++
            cam.animateCamera(CameraUpdateFactory.newLatLngZoom(MLLatLng(loc.lat, loc.lng), browseZoom()), 650, flightCb())
        }
    }

    // Nav puck motion model (Google-style): a per-frame ticker glides the displayed
    // position forward along the route. Two pieces, both copied from how Google's puck
    // behaves: (1) **dead reckoning** — between the ~1 Hz GPS fixes, the goal keeps
    // advancing at the last known speed (predicted = lastFix + speed·timeSinceFix), so the
    // puck never stalls mid-second; a fresh fix simply re-anchors it. (2) **eased,
    // monotonic** along-route progress + **smoothed heading**, so it rides forward without
    // the per-fix teleport, never jitters backward, and rotates smoothly through bends
    // instead of snapping at every vertex. It owns the location source while navigating;
    // off-route or in browse, applyData drives the source from the raw fix instead.
    // Re-keyed on routePolyline too: a mid-nav reroute swaps the route geometry, so the
    // ticker relaunches with the fresh route + cum and re-acquires the puck onto it at the
    // next fix (engaged=false) instead of gliding along stale geometry.
    // PAINTED ROADS TEST (developer dial `debug.vela.tune.paintedRoads`, user 2026-10-03): lane lines,
    // center lines, bike lanes, crosswalks, stop lines, turn arrows and medians from OpenStreetMap,
    // drawn at real scale from z16.5 (PaintedRoads, PaintedRoadsLayer). 1 = the California bake,
    // streamed; 2 = built on the phone for a ~650 m box (Overpass, or `debug.vela.paintUrl`).
    LaunchedEffect(styleRef, darkTheme) {
        val style = styleRef ?: return@LaunchedEffect
        var box: DoubleArray? = null
        var marks: List<app.vela.core.data.PaintedRoads.Mark> = emptyList()
        var mode = 0
        while (true) {
            MapHidden.awaitShown(mapLifecycle)
            val dial = app.vela.ui.AppTune.local("paintedRoads")?.toInt() ?: 0
            if (dial != mode) { runCatching { PaintedRoadsLayer.clear(style) }; box = null; marks = emptyList(); mode = dial }
            when (dial) {
                1 -> runCatching { PaintedRoadsLayer.applyBaked(style, darkTheme) }
                2 -> {
                    val cam = mapRef?.cameraPosition
                    val t = cam?.target
                    if (cam != null && t != null && cam.zoom >= PaintedRoadsLayer.MIN_ZOOM - 0.5) {
                        val b = box
                        val h = 0.006; val w = 0.0075
                        val inside = b != null && t.latitude in (b[0] + h / 2)..(b[2] - h / 2) && t.longitude in (b[1] + w / 2)..(b[3] - w / 2)
                        if (!inside) {
                            val nb = doubleArrayOf(t.latitude - h, t.longitude - w, t.latitude + h, t.longitude + w)
                            val url = runCatching {
                                @Suppress("PrivateApi")
                                val m = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
                                (m.invoke(null, "debug.vela.paintUrl") as? String).orEmpty().trim()
                            }.getOrDefault("")
                            val got = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                val http = paintedRoadsHttp // first use builds it, here on the IO thread
                                if (url.isNotEmpty()) app.vela.core.data.PaintedRoads.fetchFrom(http, url)
                                else runCatching { app.vela.core.data.PaintedRoads.fetch(http, nb[0], nb[1], nb[2], nb[3]) }.getOrNull()
                            }
                            if (got != null) {
                                marks = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { app.vela.core.data.PaintedRoads.build(got.first, got.second) }
                                box = nb
                                android.util.Log.i("VelaPaint", "${got.first.size} ways, ${got.second.size} nodes, ${marks.size} marks")
                            } else android.util.Log.i("VelaPaint", "fetch failed")
                        }
                        runCatching { PaintedRoadsLayer.apply(style, marks, darkTheme) }
                    }
                }
            }
            kotlinx.coroutines.delay(if (dial == 0) 2000 else 1000)
        }
    }

    LaunchedEffect(navMode, routePolyline, navFreeDrawn) {
        if (!navMode) {
            // AUDIT FIX 7 (2026-07-15): only tear the camera down on an ACTUAL nav exit. This
            // effect is keyed on routePolyline too (so reroutes relaunch the puck ticker), which
            // meant every route swap in the CHOOSER (picking an alternate, editing stops) re-ran
            // this branch and its moveCamera killed the route-fit flight at frame ~0 - the
            // "picking an alternate kills the fly-over" hitch. wasNavRef makes the teardown
            // one-shot per real drive.
            // Nav ended (or never ran): the ticker that owns the overlay is gone, so drop it HERE -
            // the in-ticker drops never run once the effect is canceled (the arrow stayed on the
            // browse map after ending a demo, user 2026-09-03).
            dropPuckOverlay()
            turnDeclutter.restore(styleRef) { applyOpenPlacesHidden(it) }
            if (!wasNavRef[0]) return@LaunchedEffect
            // Drawn free, the drive's bearing, tilt and padding stay: snapping them flat spun the map
            // to north-up and back. This runs when the drive ends (paused is cleared then).
            if (navFreeDrawn) return@LaunchedEffect
            wasNavRef[0] = false
            navPuck.kalman.reset() // nav ended — don't carry a stale speed into the next trip
            navPuck.speed = 0.0
            navUserTilt[0] = Double.NaN // shove-set tilt is a per-drive override
            navTiltEase[0] = 55.0 // next drive starts at the default pitch, not wherever this one ended
            navTiltCeiling[0] = Double.NaN // the next drive's padding may differ
            navStartCutMs[0] = 0L
            navStartTilting[0] = false
            navPuck.framer.resetSlide()
            // Camera padding is STICKY MapLibre state: the nav view's puck-low offset (top padding,
            // set on every follow frame + the pre-engage case) would otherwise shift the browse
            // camera's center for the rest of the session. Bearing + tilt are sticky the same way.
            // ONE INSTANT move, not an animate: the 450 ms level-out used to get CANCELED
            // mid-flight by the next camera write (a browse recenter, the follow ticker seeding)
            // and left the map PARTIALLY rotated after a drive - the "still not quite north-up"
            // report (user 2026-07-14). A snap can't be interrupted; the free-drive follow's
            // live-read ease still smooths any rotation that arrives later.
            mapRef?.moveCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder()
                        .bearing(0.0)
                        .tilt(0.0)
                        .padding(0.0, 0.0, 0.0, 0.0)
                        .build(),
                ),
            )
            return@LaunchedEffect
        }
        wasNavRef[0] = true
        navPuck.engaged = false
        // A restart (a new route after a reroute, the route back after a stretch off it) engages on
        // the fix already in hand when it is fresh. Waiting for the next one held the camera still
        // for up to a second, and it then swung round whatever turn the car made meanwhile.
        if (FixAge.ageMs(myLocationHolder.value) > 0L) { navPuck.lastFixLoc = null; navReengage.intValue++ }
        // The camera picks up from where it is: off the route the free follow turned it with the
        // car, and the eased bearing kept from before snapped it back by that much, then swung
        // it round again.
        camState[0] = Double.NaN
        navPuck.lastFixV = Double.NaN; navPuck.gpsBrake = 0.0 // a new drive measures its own braking
        navPuck.gyro.reset()
        // The arrow starts from the car's course when the car is moving: the angle kept from before
        // a reroute spun it round on the first frames when the car had turned meanwhile.
        val courseNow = myBearingHolder.value
        if (courseNow != null && (mySpeedHolder.value ?: 0f) >= 2f) navPuck.displayBearing = courseNow
        val navWin = doubleArrayOf(Double.NaN) // route-split window end (m); relaunch = fresh route = re-anchor
        val cutStart = doubleArrayOf(Double.NaN) // cut piece [start, end] along the route (m)
        val cutEnd = doubleArrayOf(Double.NaN)
        val aheadAnchor = doubleArrayOf(Double.NaN) // where the uploaded ahead line begins (m)
        // Double-buffered pieces (see ROUTE_CUT_SRC_B): per slot, the range its geometry covers;
        // which slot is shown; which slot holds an upload not yet on screen (-1 none), its tag, and
        // how many frames its tiles have been seen.
        val cutLo = doubleArrayOf(Double.NaN, Double.NaN); val cutHi = doubleArrayOf(Double.NaN, Double.NaN)
        val winLo = doubleArrayOf(Double.NaN, Double.NaN); val winHi = doubleArrayOf(Double.NaN, Double.NaN)
        // Each copy's bounding box (south, west, north, east), for the off-screen test below.
        val cutBox = Array(2) { DoubleArray(4) { Double.NaN } }
        val winBox = Array(2) { DoubleArray(4) { Double.NaN } }
        val slotState = intArrayOf(0, -1, 0, 0, 0, -1, 0, 0, 0, 0) // cut: active, pending, gen, seen; window: same; ages
        var routeGen = 0
        // Test dial `debug.vela.tune.camTurnTau` (seconds): how quickly the camera swings through a
        // turn; read once per drive.
        val camTurnTau = app.vela.ui.AppTune.local("camTurnTau")?.takeIf { it in 0.1..3.0 } ?: CAM_BRG_TAU_TURN
        // Test dial `debug.vela.tune.puckGestureSwap 1`: swap to the map's own symbol while a
        // gesture moves the camera. Off: on a 4a the car vanished for several frames at each end
        // of a pinch, because the symbol is not on screen the frame the overlay is dropped.
        val puckGestureSwap = app.vela.ui.AppTune.local("puckGestureSwap")?.let { it != 0.0 } ?: false
        // Test dial `debug.vela.tune.turnDeclutter 0`: never hide layers in turns or gestures (A/B).
        val turnDeclutterTune = app.vela.ui.AppTune.local("turnDeclutter")?.let { it != 0.0 } ?: true
        val gestureDeclutterTune = app.vela.ui.AppTune.local("gestureDeclutter")?.let { it != 0.0 } ?: false
        var buffersReset = true
        var lastNanos = 0L
        // STANDING STILL COSTS NOTHING (issue #605, 2026-09-25): the loop used to redraw the map at
        // 60 fps whatever happened, so a route left up in a parked car held a core at ~93% and ran
        // the phone hot (4a: 59 fps and 93% CPU while stationary). The camera write below is now
        // skipped when it would not change anything, and once the puck is stopped and nothing has
        // been written for a second the loop checks 8 times a second instead of every frame. Any
        // movement brings it straight back to full rate.
        val lastCamWrite = DoubleArray(9) { Double.NaN }
        var idleFrames = 0
        val detachedCam = DoubleArray(5) { Double.NaN } // live camera last frame, while detached
        val detachedMovedMs = longArrayOf(0L) // when the detached camera last moved (a gesture)
        // The dot's source only when it moved: a GeoJSON upload is a re-render, and before the arrow
        // engages (a parked car) this ran on every frame with the same point.
        val lastMe = DoubleArray(3) { Double.NaN }
        fun writeMe(style: Style, p: LatLng, bearing: Float): Boolean {
            if (kotlin.math.abs(p.lat - lastMe[0]) < 1e-8 && kotlin.math.abs(p.lng - lastMe[1]) < 1e-8 &&
                kotlin.math.abs(bearing - lastMe[2]) < 0.1) return false
            lastMe[0] = p.lat; lastMe[1] = p.lng; lastMe[2] = bearing.toDouble()
            setMeSource(style, p, bearing)
            return true
        }
        var wasHidden = false
        while (true) {
            // Before the arrow engages (a car parked off the road) its speed is not modeled: only
            // whether anything moved decides.
            if (idleFrames > 60 && (!navPuck.engaged || navPuck.speed < 0.3)) kotlinx.coroutines.delay(NAV_IDLE_TICK_MS)
            val now = withFrameNanos { it }
            // Two frame deltas: dtRaw (true wall-clock, for the PHYSICS — a janky 150 ms frame
            // must integrate 150 ms of travel, else the puck loses distance and lurches at each
            // fix) and dt (clamped, for the EASING filters only, where a huge step just means
            // "snap most of the way" and 0.1 s keeps them stable).
            val dtRaw = if (lastNanos == 0L) 0.0 else ((now - lastNanos) / 1e9)
            val dt = dtRaw.toFloat().coerceIn(0f, 0.1f)
            lastNanos = now
            val style = styleRef ?: continue
            // NOTHING OF THE MAP CAN BE SEEN (MapHidden: the turn wake's glance, Settings, the search
            // page). The arrow, the camera's eases and the route's progress keep moving below, and
            // nothing is written to the map or the overlay. The frame it shows again, everything is
            // written once from where it has got to, so there is no catch-up.
            val hidden = MapHidden.now
            if (hidden != wasHidden) {
                wasHidden = hidden
                if (!hidden) {
                    mapShownAgain()
                    lastCamWrite.fill(Double.NaN)
                    lastMe.fill(Double.NaN)
                    lastGradM[0] = -1e9
                    paintReset[0] = true
                    lastPuckScreen[0] = Float.NaN
                    idleFrames = 0
                }
            }
            // TRACE-time frame deltas: during a replay the world runs speedup× faster than the
            // wall clock, so every physics/easing step must integrate speedup× as much time or
            // the puck falls behind each fix and surges to catch up (the replay stutter). Live
            // (speedup = 1) these are identical to dtRaw/dt.
            // A PAUSED replay sends 0: the car's own clock stops (it coasted on at its last speed
            // for seconds after Pause, at real-time), while the eases keep running so the map can
            // still be dragged and re-centered.
            val paused = speedupHolder.value <= 0f
            val ts = speedupHolder.value.toDouble().coerceAtLeast(1.0)
            val dtT = if (paused) 0.0 else dtRaw * ts
            val dtE = (dt * ts.toFloat()).coerceAtMost(0.3f)
            // EASE-ONLY time step, capped at ~4 smooth frames (issue #251, video-diagnosed): a
            // main-thread hitch (the 400 m road-label pass lands near junctions) delivered one
            // frame with dtE up to 0.3 s, and the exponential eases then moved 45-70% of their
            // remaining error in that SINGLE visible frame - the puck is drawn at its own point,
            // so the whole map lurched sideways under a rock-steady puck (the reporter's clip:
            // steady forward glide, 10-16 px lateral yanks in bursts at the intersection). The
            // INTEGRATION steps (Kalman predict, dead-reckoning) keep real dtT - physics must
            // not lose time - but the cosmetic eases below (progress, bearing, camera, zoom,
            // tilt, padding) use this capped step, so a hitch's catch-up spreads over the next
            // few frames instead of hitting the glass at once.
            // The cap is FOUR WALL FRAMES of trace time: at a replay's 3x a plain 23 ms frame was
            // already over a flat 65 ms, so the eases lost time on every slightly slow frame,
            // fell behind the 3x world and caught up in jumps, worst through turns where the
            // camera's bearing ease has the most to do (the replay stutter, 2026-10-02).
            val dtEase = dtE.coerceAtMost(0.065f * ts.toFloat())
            if (navPuck.engaged && routePolyline.size >= 2) {
                // Kalman-predict the speed each frame: fold the MEASURED forward acceleration
                // into the modeled speed, so braking kills the prediction NOW — not at the next
                // GPS fix. The old last-fix-speed × elapsed reckoning glided at full speed for up
                // to a second after you hit the brakes, and monotonic progress could never walk
                // it back (the "puck sits ahead of me when I stop" weirdness). The projection
                // bearing is the VEHICLE's course (myBearing), not the drawn puck's route bearing
                // — when the puck has overshot around a corner those diverge, and projecting onto
                // the puck's own bearing attenuates (90°) or even INVERTS (U-turn) the braking
                // signal exactly when it matters most.
                val vehBrg = myBearingHolder.value?.toDouble()
                    ?: (if (navPuck.displayBearing.isNaN()) null else navPuck.displayBearing.toDouble())
                val fwd = if (vehBrg == null) 0.0
                    else app.vela.core.location.forwardAccel(
                        worldAccel[0].toDouble(), worldAccel[1].toDouble(), vehBrg,
                    )
                // Clamp the predict step (an app-pause gap shouldn't integrate minutes of stale
                // accel); the GPS fix after the gap re-measures anyway.
                FrameJank.tick((dtT * 1000).toInt()) // trip flight-recorder: UI frame pacing during nav
                MapPerf.uiFrame((dtT * 1000).toInt(), parked = idleFrames > 60)
                mapRef?.cameraPosition?.let { cp -> MapPerf.zoom = cp.zoom; MapPerf.tilt = cp.tilt }
                MapPerf.following = navFollowingHolder.value
                MapPerf.symbolsHidden = turnDeclutter.active
                navPuck.kalman.predict(if (navPuck.gpsBrake < 0.0) minOf(fwd, navPuck.gpsBrake) else fwd, dtT.coerceAtMost(0.5))
                navPuck.speed = navPuck.kalman.speed
                // Dead-reckon by INTEGRATING the live modeled speed — over THIS frame's part of
                // the blind window since the fix (TRACE time; the window caps how far a dropped
                // GPS signal can run the puck away down the route).
                // Blind window = 3 s (was 2): some chipsets deliver fixes 2.5-3.5 s apart under
                // canopy, and a 2 s cap made the puck glide-stall-lurch every cycle at exactly
                // that cadence. 3 s still bounds a dropped-signal runaway to ~100 m at highway
                // speed, and the decay below shaves the model right after it.
                // A heading miss (see the fix block) pins the reckoning clock past its cap: the
                // car turned off this line, so gliding the arrow further along it is fiction.
                val sinceFix = if (navPuck.holdReckon) DEAD_RECKON_S + 1.0
                    else (android.os.SystemClock.elapsedRealtime() - navPuck.targetAtMs) / 1000.0 * ts
                // Past the dead-reckon window with no accepted fix = a measurement outage: decay
                // the modeled speed toward 0 (there's no evidence we're still moving) so the
                // zoom/look-ahead don't ride a stale speed forever. A resumed fix re-measures.
                if (sinceFix > DEAD_RECKON_S) navPuck.kalman.decay(dtT.coerceAtMost(0.5))
                // ALONG-ROUTE POSITION FILTER, predict step (issue #251). The puck's SPEED has
                // been Kalman-filtered since June; its POSITION never was — `targetM` took the
                // snapped fix RAW, so every meter of along-route GPS noise was a meter the puck
                // actually had to travel, once a second, for the whole drive. Here the estimate
                // dead-reckons forward at the modeled speed and its variance grows with time;
                // the fix folds in at the ingest site below as a MEASUREMENT weighted against
                // that variance, rather than replacing the estimate outright. The reckoning is
                // bounded by the same blind window as before, so a dropped signal still can't
                // run the puck away down the route.
                val tEnd = sinceFix.coerceIn(0.0, DEAD_RECKON_S)
                val tStart = (sinceFix - dtT).coerceIn(0.0, DEAD_RECKON_S)
                navPuck.along.predict(
                    if (tEnd > tStart) navPuck.kalman.speed * (tEnd - tStart) else 0.0,
                    dtT,
                )
                // FRONT-TO-BACK SMOOTHNESS (issue #251). The puck used to ease toward the predicted
                // position and then get clamped monotonic. Both halves are individually reasonable
                // and together they surge and stall at exactly the fix cadence: every fix reset the
                // reckoning, so the target JUMPED by however much it had over- or under-shot. An
                // overshoot put the target BEHIND the puck, the ease pulled backward, and the
                // monotonic clamp FROZE the puck until the reckoning caught up. A few meters of
                // ordinary GPS noise did that once a second, forever.
                //
                // Corrected in the RATE domain instead: the puck always advances at the modeled
                // speed, and the estimate error enters as a BOUNDED nudge to that rate. It cannot
                // stall (the floor is 0 only when the model says stopped), it cannot lurch (the
                // nudge is capped as a fraction of speed), and it is still monotonic.
                val err = navPuck.along.alongM - navPuck.progressM
                // 1.5x + 2, up from 0.5x + 1 (2026-09-06, from a shared real drive): cutting a
                // corner makes the along-route measurement jump ~30 m in one fix (the route's
                // corner is longer than the path the car took), and at city speed the old cap
                // needed 7 s to drain it - the arrow "kept going straight" after the car had
                // turned. Replayed against that trip: the jump drains to 7 m in 2.5 s now, and the
                // per-fix speed step on ordinary driving is unchanged (p50 0.27 m/s both ways).
                // The Kalman gain was NOT the limiter (raising Q changed nothing); this cap was.
                val maxCatchUp = navPuck.speed * 1.5 + 2.0   // m/s of extra closing speed
                val maxHoldBack = navPuck.speed * 0.25 + 0.5 // ...and of braking, so it never reverses
                val corr = (err / PUCK_CORRECT_TIME_S).coerceIn(-maxHoldBack, maxCatchUp)
                navPuck.progressM += ((navPuck.speed + corr) * dtT.coerceAtMost(0.5)).coerceAtLeast(0.0)
                // The one way back: stopped past where the car is (STOP_SETTLE_*), glide back onto it.
                if (!navPuck.settleToM.isNaN()) {
                    if (navPuck.progressM <= navPuck.settleToM) navPuck.settleToM = Double.NaN
                    else navPuck.progressM = maxOf(navPuck.settleToM, navPuck.progressM - STOP_SETTLE_RATE_MPS * dtT.coerceAtMost(0.5))
                }
                // CORNER HOLD (gyroscope arrow on, SPEC 4.7): between fixes the arrow glides along
                // the route, so at a corner the car drives straight through it went round the turn
                // for a second or two. While the gyroscope says the car is not turning that way and
                // no fix has come in out along the road the corner turns onto, it waits there,
                // pointing along the road it is on. The car turning, or such a fix, lets it go.
                navPuck.holdDeg = Double.NaN
                navPuck.holdAtM = Double.NaN
                val gyroLive = !gyroYaw[0].isNaN() && android.os.SystemClock.elapsedRealtime() - gyroYaw[1] < GYRO_FRESH_MS &&
                    app.vela.ui.GyroTurn.on.value
                if (gyroLive && navPuck.speed >= CORNER_HOLD_MIN_MPS) {
                    if (navPuck.cornersOf !== routePolyline) {
                        navPuck.cornersOf = routePolyline
                        navPuck.corners = app.vela.core.nav.RouteCorners.find(routePolyline, routeCum)
                        navPuck.cornerFreed = Double.NaN
                    }
                    val c = navPuck.corners.firstOrNull { !app.vela.core.nav.RouteCorners.passed(it, navPuck.targetM, navPuck.lastFixLoc) }
                    // From CORNER_REF_M before it the heading is held to the road it is on too: the
                    // reference chord spans the corner from that far out and leaned the arrow into it.
                    if (c != null && c.atM != navPuck.cornerFreed && navPuck.progressM > c.atM - CORNER_REF_M) {
                        val yaw = navPuck.gyro.rate
                        val turning = kotlin.math.abs(yaw) >= CORNER_YAW_DPS && kotlin.math.sign(yaw) == kotlin.math.sign(c.turnDeg)
                        if (turning) navPuck.cornerFreed = c.atM
                        else {
                            if (navPuck.progressM > c.atM + CORNER_HOLD_SLACK_M) navPuck.progressM = c.atM + CORNER_HOLD_SLACK_M
                            navPuck.holdDeg = c.inDeg
                            navPuck.holdAtM = c.atM
                        }
                    }
                }
                val puckM = puckAt?.let { app.vela.core.nav.RouteSmoothing.mapAlong(it, puckCum, navPuck.progressM) }
                    ?: (navPuck.progressM * (if (routeCum.isNotEmpty() && routeCum.last() > 0.0 && puckCum.isNotEmpty()) puckCum.last() / routeCum.last() else 1.0))
                val (_, segBrg) = pointAtMeters(puckLine, puckCum, puckM)
                // Lateral de-jitter: drawn straight off the polyline, the puck traced every
                // lane-level micro-kink of the dense OSM geometry - side-to-side wiggle "like a
                // record needle" (user 2026-07-16, STILL visible 2026-07-24: the old 3-point
                // average only cut each kink to a third, and in heading-up nav the puck is the
                // screen anchor so every leftover millimeter moves the whole map). Real boxcar
                // now: average evenly spaced samples across an along-route window that grows
                // with speed (at highway speed a kink spans more meters per second of travel),
                // so wiggle shorter than the window CANCELS instead of shrinking. Pure geometry
                // smoothing, no temporal lag; corners round by a couple of meters at speed,
                // which is what Google's puck does too.
                // ...but the window WIDTH must not follow the LIVE speed (issue #251). On a curve
                // the averaged point sits inside the arc by about win^2/(6R), so the width IS a
                // lateral position, and `navPuck.speed` is the Kalman speed, which the per-frame
                // accelerometer predict ripples. The width now eases with a long time constant: it
                // still tracks town-vs-motorway, which is all it was ever for, but per-fix speed
                // wobble cannot reach it. Rule: a fast-moving smoother is not a smoother.
                val winTarget = (navPuck.speed * 0.7).coerceIn(5.0, 14.0)
                navPuck.smoothWin = if (navPuck.smoothWin.isNaN()) winTarget
                    else navPuck.smoothWin + (winTarget - navPuck.smoothWin) * (1f - kotlin.math.exp(-dtEase / PUCK_WIN_TAU_S))
                val win = navPuck.smoothWin
                var sLat = 0.0
                var sLng = 0.0
                for (k in 0 until PUCK_SMOOTH_SAMPLES) {
                    val off = -win + 2.0 * win * k / (PUCK_SMOOTH_SAMPLES - 1)
                    val (sp, _) = pointAtMeters(routePolyline, routeCum, navPuck.progressM + off)
                    sLat += sp.lat
                    sLng += sp.lng
                }
                val pt = LatLng(sLat / PUCK_SMOOTH_SAMPLES, sLng / PUCK_SMOOTH_SAMPLES)
                // Heading from the window ENDS, not the local segment: the segment bearing steps
                // at every vertex and the temporal smoothing only softened the step - the chord
                // across the window barely moves on a straight road with kinked geometry. The
                // clamped ends coincide only at a degenerate route edge; fall back to the
                // segment there rather than aiming the arrow north.
                // A car starts its arc well before the corner's point (a 90 degree turn on a 15 m
                // radius bends 15 m out), so the heading's chord is at least HEAD_WIN_MIN_M either
                // side, which starts it turning where the car does; and it is taken HEAD_LEAD_S ahead
                // of the puck, the time the drawn heading's ease below takes to land.
                val tuneNow = android.os.SystemClock.elapsedRealtime()
                if (tuneNow - navPuck.headTuneAtMs > 2_000L) {
                    navPuck.headTuneAtMs = tuneNow
                    navPuck.headWinMin = app.vela.ui.AppTune.value("headWinMin", HEAD_WIN_MIN_M).coerceIn(0.0, 40.0)
                    navPuck.headLeadS = app.vela.ui.AppTune.value("headLeadS", HEAD_LEAD_S).coerceIn(0.0, 2.0)
                    navPuck.camLeadS = app.vela.ui.AppTune.value("camLeadS", CAM_LEAD_S).coerceIn(0.0, 2.0)
                    navPuck.gyroCourseOn = app.vela.ui.AppTune.value("gyroCourse", 1.0) >= 0.5
                }
                val headWin = maxOf(win, navPuck.headWinMin)
                val headM = puckM + navPuck.speed * navPuck.headLeadS
                val (wA, _) = pointAtMeters(puckLine, puckCum, headM - headWin)
                val (wB, _) = pointAtMeters(puckLine, puckCum, headM + headWin)
                val chordBrg = if (kotlin.math.abs(wA.lat - wB.lat) + kotlin.math.abs(wA.lng - wB.lng) < 1e-7) segBrg
                    else bearingDeg(wA, wB)
                // The camera's own ease trails a turn by about CAM_LEAD_S, so it aims that much further on.
                navPuck.camChord = if (navPuck.camLeadS <= 0.0) Float.NaN else {
                    val camM = headM + navPuck.speed * navPuck.camLeadS
                    val (cA, _) = pointAtMeters(puckLine, puckCum, camM - headWin)
                    val (cB, _) = pointAtMeters(puckLine, puckCum, camM + headWin)
                    if (kotlin.math.abs(cA.lat - cB.lat) + kotlin.math.abs(cA.lng - cB.lng) < 1e-7) Float.NaN else bearingDeg(cA, cB)
                }
                // GYROSCOPE MODE (GyroTurn, Settings > Diagnostics): the arrow turns at the rate the
                // phone measures the car turning, held to the road's bearing AT the arrow (no
                // look-ahead), and the camera leads it only by that measured rate. The chord above
                // turns where the line's corner is drawn, which can be a second off the car's turn.
                val gyroRate = gyroYaw[0].takeIf { !it.isNaN() && tuneNow - gyroYaw[1] < GYRO_FRESH_MS && app.vela.ui.GyroTurn.on.value }
                if (gyroRate != null) {
                    // Switched on mid-drive, or a reading back after a gap: start from what is drawn.
                    if (navPuck.gyro.heading.isNaN() && !navPuck.displayBearing.isNaN()) navPuck.gyro.seed(navPuck.displayBearing.toDouble())
                    val (rA, _) = pointAtMeters(puckLine, puckCum, puckM - headWin)
                    val (rB, _) = pointAtMeters(puckLine, puckCum, puckM + headWin)
                    val refBrg = if (!navPuck.holdDeg.isNaN()) navPuck.holdDeg // held at a corner (above): the road it is on
                        else if (kotlin.math.abs(rA.lat - rB.lat) + kotlin.math.abs(rA.lng - rB.lng) < 1e-7) segBrg.toDouble()
                        else bearingDeg(rA, rB).toDouble()
                    // Held to the directions the route takes around the arrow, so a wobbling mount
                    // cannot turn it on a straight.
                    val env = navPuck.gyroEnv
                    gyroEnvelope(puckLine, puckCum, puckM, refBrg,
                        backM = maxOf(GYRO_ENV_BACK_MIN_M, navPuck.speed * GYRO_ENV_BACK_S),
                        aheadM = maxOf(GYRO_ENV_AHEAD_MIN_M, navPuck.speed * GYRO_ENV_AHEAD_S), out = env)
                    val gh = navPuck.gyro
                    // Capped at the turn the sideways push allows, so a twisting mount is clipped.
                    // Not for a played trace: the phone's accelerometer did not ride that drive.
                    val cap = if (gyroYaw[2] == 1.0 || android.os.SystemClock.elapsedRealtime() - worldAccelAt[0] > GYRO_FRESH_MS) null
                        else app.vela.core.location.GyroHeading.accelCapDps(
                            kotlin.math.hypot(worldAccel[0].toDouble(), worldAccel[1].toDouble()), navPuck.speed)
                    val course = navPuck.fixCourse.takeIf {
                        navPuck.gyroCourseOn && !it.isNaN() && navPuck.fixCourseV >= GYRO_COURSE_MIN_MPS &&
                            tuneNow - navPuck.fixCourseAtMs <= GYRO_COURSE_FRESH_MS
                    }
                    navPuck.displayBearing = gh.update(dtEase.toDouble(), gyroRate, refBrg, navPuck.speed, env[0], env[1], cap, course).toFloat()
                    // The camera leads by the low-passed rate, inside the same envelope.
                    val lead = (gh.rate * CAM_GYRO_LEAD_S).coerceIn(-CAM_GYRO_LEAD_MAX_DEG, CAM_GYRO_LEAD_MAX_DEG)
                    val camRel = (app.vela.core.location.GyroHeading.delta(refBrg, gh.heading) + lead)
                        .coerceIn(app.vela.core.location.GyroHeading.lowEdge(env[0]), app.vela.core.location.GyroHeading.highEdge(env[1]))
                    navPuck.camChord = if (!navPuck.holdDeg.isNaN()) navPuck.holdDeg.toFloat()
                        else (((refBrg + camRel) % 360.0 + 360.0) % 360.0).toFloat()
                } else {
                    navPuck.gyro.reset()
                    // 0.3 (was 0.2): with the camera's own bearing damping this is two-stage
                    // filtering - the polyline's vertex-level bearing steps stop reaching the glass.
                    navPuck.displayBearing = if (navPuck.displayBearing.isNaN()) chordBrg
                        else smoothBearing(navPuck.displayBearing, chordBrg, dtEase, 0.3f)
                }
                // Nav smoothness trace (issue #251, Settings > Diagnostics, off by default): one
                // row per frame of the numbers behind the camera, so a real drive can be diagnosed
                // instead of a simulated one. No-op unless the user turned it on; carries no
                // position data (see NavTrace).
                if (app.vela.diag.NavTrace.active(android.os.SystemClock.elapsedRealtime())) {
                    app.vela.diag.NavTrace.record(
                        android.os.SystemClock.elapsedRealtime(), navPuck.progressM, navPuck.speed,
                        win, chordBrg, navPuck.displayBearing,
                        mapRef?.cameraPosition?.bearing ?: Double.NaN, dtE,
                        gyroRate?.toFloat() ?: Float.NaN, navPuck.holdAtM, navPuck.camChord,
                    )
                }
                navPuck.drawn = pt // the camera follows this smoothed point, not the raw fix
                // While the Compose overlay draws the puck the symbol layer is hidden, so the
                // per-frame source upload is pure waste (review 2026-09-06); dropPuckOverlay
                // re-feeds it once before the symbol comes back.
                if (!hidden && !puckOverlayHidLayer[0] && writeMe(style, pt, navPuck.displayBearing)) idleFrames = 0
                // Drive the follow-camera HERE, per frame (60 fps) with a continuous ease, instead
                // of the recomposition-driven block below (which re-pointed only ~1-3×/s in
                // throttled 550 ms eases — the "stiff" feel). Ease the camera toward the smooth
                // puck each frame (~0.12 s) so it glides; seed from the live camera on (re)attach
                // for a smooth hand-off from the pre-engage framing / a Re-center. Skipped while
                // panning (detached) or pinching (the user's fingers win).
                val cam = mapRef
                if (cam != null && navFollowingHolder.value && !scaling[0] && !shoving[0] && !twoDown[0]) {
                    val sp = navPuck.speed.toFloat().coerceIn(0f, 30f)
                    navZoomSpeed[0] += (sp - navZoomSpeed[0]) * (1f - kotlin.math.exp(-dtEase / 0.6f))
                    // FRAMING (SPEC 4.7): the arrow's height and the zoom's pull-back follow the map
                    // the chrome leaves visible. Change-gated inside: a new frame only when the
                    // measured chrome moved a dp or more and held still.
                    navPuck.framer.track(android.os.SystemClock.uptimeMillis(), context, cam.width.toInt(), cam.height.toInt(), navBarTopHolder.value, navNorthUpHolder.value)
                    val navPad = navPuck.framer.pad
                    // Tilt: north-up = flat; else a shove-set override wins over the 55 default.
                    val tiltWanted = when {
                        navNorthUpHolder.value -> 0.0
                        !navUserTilt[0].isNaN() -> navUserTilt[0]
                        else -> 55.0
                    }
                    val speedZoom = NavFraming.zoom(18.5 - (navZoomSpeed[0] / 30f) * (18.5 - 15.8), navPuck.framer.zoomOffset) // even closer default (user 2026-07-15, was 18.0-15.5); speed still zooms out
                    // MapLibre holds the pitch under a ceiling set by the top padding (SPEC 4.7, Tilt):
                    // the camera then sits below the eased target. The turn framing takes the tilt
                    // the camera really holds, or it zooms in for ground the rows never reach.
                    val liveTilt = cam.cameraPosition.tilt
                    if (navTiltEase[0] - liveTilt > 0.3) navTiltCeiling[0] = liveTilt
                    val tiltForTurn = if (navTiltCeiling[0].isNaN()) tiltWanted else minOf(tiltWanted, navTiltCeiling[0])
                    // NORTH-UP SLIDE (#1138, SPEC 4.7 Framing): with Zoom to the next turn the arrow slides
                    // away from the next turn so the zoom can stay closer. Solved again only on a new
                    // turn, a bearing change past the dead band or new room; held under a pinch's zoom.
                    navPuck.framer.slideTarget(context.resources.displayMetrics.density, navNorthUpHolder.value && app.vela.ui.ZoomToTurn.on.value, !navUserZoom[0].isNaN(), pt, speedZoom, cam.height.toInt())
                    // ZOOM TO THE NEXT TURN (issue #781, SPEC 4.7 Framing): heading-up, the zoom
                    // pulls out until the next maneuver sits under the turn card, never closer than
                    // the speed's and never below the floor (turnZoomMin). The same ease as the speed zoom.
                    // With "Turn toward the next turn" on (#1122) the camera also turns toward the
                    // maneuver, up to 90 degrees off the heading (NavFraming.turnYaw); off, it stays
                    // heading-up and the zoom also fits the turn's distance to the side. North-up
                    // (#1138) the zoom keeps the maneuver inside the flat map around the arrow,
                    // whichever way it lies (NavFraming.northUpZoom), and the bearing stays 0.
                    val turnToward = app.vela.ui.ZoomToTurn.turn.value
                    val turnZoomRaw = if (app.vela.ui.ZoomToTurn.on.value && navUserZoom[0].isNaN())
                        navPuck.framer.turnZoom(context, cam.width.toInt(), cam.height.toInt(), pt, tiltForTurn, if (turnToward) Double.NaN else navPuck.displayBearing.toDouble(), navNorthUpHolder.value) else Double.NaN
                    val tgtZoom = if (!navUserZoom[0].isNaN()) navUserZoom[0] else NavFraming.withTurn(speedZoom, turnZoomRaw, NavFraming.turnFloor())
                    val navYaw = if (!turnToward) 0.0 else NavTurnTarget.point?.let { t -> NavFraming.turnYaw(navPuck.displayBearing.toDouble(), bearingDeg(pt, t).toDouble(), speedZoom, turnZoomRaw) } ?: 0.0
                    if (camState[0].isNaN()) { // (re)seed from the live camera for a smooth hand-off
                        val cp = cam.cameraPosition
                        camState[0] = cp.target?.latitude ?: pt.lat
                        camState[1] = cp.target?.longitude ?: pt.lng
                        camState[2] = cp.bearing
                        camState[3] = if (cp.zoom > 1.0) cp.zoom else tgtZoom
                        // AUDIT FIX 1 (2026-07-15): seed tilt AND the puck-low padding from the
                        // live camera too. Position/zoom/bearing were seeded but tilt snapped to
                        // its eased remainder and the 0.45x top padding landed whole on frame ONE -
                        // re-attaching from the flat, unpadded overview slammed 55 degrees of tilt
                        // plus a 22%-of-screen center jump in a single frame (the overview->follow
                        // jolt). Both now ease in with the same k as everything else.
                        navTiltEase[0] = cp.tilt
                        navPadEase[0] = (cp.padding?.getOrNull(1) ?: 0.0) / cam.height.toDouble().coerceAtLeast(1.0)
                        navPuck.framer.seedSlide(cp.padding, leftInsetHolder.value.toDouble(), navNorthUpHolder.value && app.vela.ui.ZoomToTurn.on.value)
                        if (navStartCutMs[0] != 0L && cp.zoom < tgtZoom - CUT_BACK_ZOOM_GAP) {
                            // Back to the car from far out (the overview, a wide pan): the same cut as
                            // the start, flat then tilting in, instead of flying down through every
                            // zoom level in between.
                            navStartCutMs[0] = android.os.SystemClock.uptimeMillis()
                            navStartTilting[0] = !navNorthUpHolder.value
                            camState[0] = pt.lat; camState[1] = pt.lng
                            camState[2] = if (navNorthUpHolder.value) 0.0 else navPuck.displayBearing.toDouble()
                            camState[3] = tgtZoom
                            navTiltEase[0] = 0.0
                            navPadEase[0] = navPad
                            navPuck.framer.slideHome()
                            cutReveal()
                        }
                        if (navStartCutMs[0] == 0L) {
                            // Engaged before the pre-engage camera ran: make the same start cut here.
                            navStartCutMs[0] = android.os.SystemClock.uptimeMillis()
                            navStartTilting[0] = !navNorthUpHolder.value
                            camState[0] = pt.lat; camState[1] = pt.lng
                            camState[2] = if (navNorthUpHolder.value) 0.0 else navPuck.displayBearing.toDouble()
                            camState[3] = tgtZoom
                            navTiltEase[0] = 0.0
                            navPadEase[0] = navPad
                            navPuck.framer.slideHome()
                            cutReveal()
                        }
                    }
                    // SPLIT time constants (user 2026-07-16, "moving through a thick liquid"):
                    // one fast 0.12 s k drove everything, so every road kink became camera
                    // rotation within a third of a second - the "squirrely" feel. Google's
                    // grammar is a crisp puck under a HEAVY camera: position stays fairly tight
                    // (the puck is drawn at its own point, so camera lag reads as glide, not
                    // error), while bearing and zoom get much heavier damping - turns sweep
                    // around over ~a second and the zoom breathes instead of twitching.
                    val kPos = (1f - kotlin.math.exp(-dtEase / 0.25f)).toDouble()
                    val kBrg = (1f - kotlin.math.exp(-dtEase / 0.55f)).toDouble()
                    val kZoom = (1f - kotlin.math.exp(-dtEase / 0.5f)).toDouble()
                    camState[0] += (pt.lat - camState[0]) * kPos
                    camState[1] += (pt.lng - camState[1]) * kPos
                    // Back on the car: the cross-street bubbles hidden for the free camera return.
                    if (detachedBubblesHidden.isNotEmpty()) {
                        runCatching { detachedBubblesHidden.forEach { id -> style.getLayer(id)?.setProperties(PropertyFactory.visibility(Property.VISIBLE)) } }
                        detachedBubblesHidden.clear()
                    }
                    // Compass toggle (user 2026-07-15): north-up keeps the follow (position, zoom,
                    // puck-low framing) but eases bearing to 0 and the tilt flat; the puck arrow
                    // then rotates on the north-up map instead of the map rotating under it.
                    val camHead = navPuck.camChord.takeUnless { it.isNaN() } ?: navPuck.displayBearing
                    val brgTgt = if (navNorthUpHolder.value) 0.0 else (camHead.toDouble() + navYaw + 360.0) % 360.0
                    val db = ((brgTgt - camState[2] + 540.0) % 360.0) - 180.0 // shortest arc
                    // CAMERA BEARING IS ADAPTIVELY DAMPED (issue #251, the "crinkly roads" residual).
                    // A road digitized from imagery wiggles even where it is physically straight, and
                    // the bearing drawn off that geometry swings 2-7 degrees - measured, and several
                    // times bigger than anything the earlier fixes addressed. The camera is anchored
                    // to the puck, so that rotation swings the WHOLE MAP under a steady arrow.
                    //
                    // A flat heavier damping would fix the wiggle and make real turns sluggish, so the
                    // time constant follows the SIZE of the error instead. That discriminator works
                    // here precisely where the crinkle-vs-curve one failed: geometry noise is a couple
                    // of degrees and a turn is tens, an order of magnitude apart, whereas a real bend
                    // and a crinkle both read ~3-4 degrees and could not be told apart at all.
                    // Small error -> tau 1.6 s (keeps ~24% of the wiggle, vs 59% before); a genuine
                    // turn -> tau 0.35 s, which is actually QUICKER around a corner than the old flat
                    // 0.55. Tilt keeps its own constant - it is not part of this problem.
                    // Once the error passes CAM_BRG_LATCH_DEG the turn's constant holds until the camera
                    // is within CAM_BRG_SETTLED_DEG: easing back toward the slow one as the error shrank
                    // left the map turning for two seconds after the car had finished the turn.
                    val absDb = kotlin.math.abs(db)
                    if (absDb >= CAM_BRG_LATCH_DEG) navPuck.camTurning = true
                    else if (absDb < CAM_BRG_SETTLED_DEG) navPuck.camTurning = false
                    val brgTau = if (navPuck.camTurning) camTurnTau.toFloat() else (CAM_BRG_TAU_STILL +
                        (camTurnTau - CAM_BRG_TAU_STILL) *
                        (absDb / CAM_BRG_TURN_DEG).coerceAtMost(1.0)).toFloat()
                    val kBrgAdaptive = (1f - kotlin.math.exp(-dtEase / brgTau)).toDouble()
                    camState[2] = (camState[2] + db * kBrgAdaptive + 360.0) % 360.0
                    // TURN DECLUTTER (user 2026-10-02): while the camera swings, only street names
                    // stay; the rest returns once it is calm (TurnDeclutter, SPEC 4.7b).
                    val swingDeg = kotlin.math.abs(db)
                    if (!hidden) turnDeclutter.update(
                        style,
                        app.vela.ui.TurnDeclutterPref.on.value && turnDeclutterTune &&
                            swingDeg >= (if (turnDeclutter.active) TurnDeclutter.CALM_DEG else TurnDeclutter.START_DEG),
                        android.os.SystemClock.uptimeMillis(),
                    ) { applyOpenPlacesHidden(it) }
                    camState[3] += (tgtZoom - camState[3]) * kZoom
                    // Zoomed out by hand or to a far turn, the camera lies flatter (navTiltCap).
                    val tiltTgt = NavFraming.tiltAt(tgtZoom, tiltWanted)
                    // The drive's opening tilt eases in slowly after the start cut; everything else
                    // (the compass toggle, a shove) keeps the bearing's constant.
                    val tiltTau = if (navStartTilting[0]) NAV_START_TILT_TAU_S.toFloat() else 0.55f
                    navTiltEase[0] += (tiltTgt - navTiltEase[0]) * (1f - kotlin.math.exp(-dtEase / tiltTau)).toDouble()
                    if (navStartTilting[0] && kotlin.math.abs(tiltTgt - navTiltEase[0]) < 0.5) navStartTilting[0] = false
                    navPadEase[0] += (navPad - navPadEase[0]) * kPos
                    if (kotlin.math.abs(navPad - navPadEase[0]) < 0.002) navPadEase[0] = navPad // terminate exactly
                    navPuck.framer.easeSlide(dtEase.toDouble())
                    val camNow = doubleArrayOf(camState[0], camState[1], camState[2], camState[3], navTiltEase[0], navPadEase[0], leftInsetHolder.value.toDouble(), navPuck.framer.slideX, navPuck.framer.slideY)
                    val camTol = doubleArrayOf(1e-7, 1e-7, 0.01, 0.0005, 0.01, 0.0005, 0.5, 0.5, 0.5)
                    val camSettled = camNow.indices.all { k -> kotlin.math.abs(camNow[k] - lastCamWrite[k]).let { d -> !d.isNaN() && d < camTol[k] } }
                    if (camSettled) idleFrames++ else { idleFrames = 0; camNow.copyInto(lastCamWrite) }
                    if (!camSettled && !hidden) cam.moveCamera(
                        CameraUpdateFactory.newCameraPosition(
                            CameraPosition.Builder()
                                .target(MLLatLng(camState[0], camState[1]))
                                .bearing(camState[2])
                                .zoom(camState[3])
                                .tilt(navTiltEase[0])
                                // Puck LOW on the screen, Google-style: a top padding of ~0.45x
                                // the view height renders the target at ~72% down, so the road
                                // AHEAD owns the view instead of splitting it with what's behind
                                // (user 2026-07-14). Less when large chrome under the arrow needs
                                // the room (navPad, NavFraming). Eased in on (re)attach - see the seed above.
                                // Padding is sticky camera state - the nav teardown below resets
                                // it for the browse map. The LEFT inset is the landscape nav
                                // column (issue #297): this per-frame write replaces the whole
                                // padding, so without it here the setPadding call in the inset
                                // effect was undone on the first frame and the puck sat on the
                                // column's seam (review 2026-09-12). The north-up slide moves both
                                // (NavFramer.padLeft and the rest); with none they are these two and zero.
                                .padding(
                                    navPuck.framer.padLeft(leftInsetHolder.value.toDouble()), navPuck.framer.padTop(cam.height * navPadEase[0]),
                                    navPuck.framer.padRight(leftInsetHolder.value.toDouble()), navPuck.framer.padBottom(cam.height * navPadEase[0]),
                                )
                                .build(),
                        ),
                    )
                    // SCREEN-SPACE PUCK (issue #251, "the puck itself moves", 2026-09-03). The
                    // arrow is a GeoJSON symbol: its per-frame source update goes through
                    // MapLibre's async workers while the camera move above is synchronous, so
                    // the symbol lands on time or a frame late at random and the arrow jitters
                    // by a frame of travel against a calm map (measured on a straight highway:
                    // the white glyph moved 1-2 px on 95% of frames). In follow mode the puck is
                    // therefore a Compose overlay at the projection of the SAME point through the
                    // camera state just set, so the two cannot disagree by a frame. Same look:
                    // rotated by the bearing relative to the camera, squashed by the tilt.
                    val scr = if (hidden) null else cam.projection.toScreenLocation(MLLatLng(pt.lat, pt.lng))
                    if (scr != null) showPuckOverlay(style, scr.x, scr.y, navPuck.displayBearing - camState[2], navTiltEase[0])
                    // Where the arrow sits on screen, for the road label pinned under it (issue
                    // #288). Reported only while FOLLOWING (the camera parks the arrow, so this
                    // fires on the rare real move) and from the same projection the overlay uses,
                    // so the label can never trail the arrow by a frame. Reporting from a detached
                    // camera recomposed the whole screen at 60 Hz while the arrow crossed it
                    // (review 2026-09-06).
                    if (scr != null && (lastPuckScreen[0].isNaN() ||
                        kotlin.math.abs(scr.x - lastPuckScreen[0]) > 2f ||
                        kotlin.math.abs(scr.y - lastPuckScreen[1]) > 2f)
                    ) {
                        lastPuckScreen[0] = scr.x
                        lastPuckScreen[1] = scr.y
                        puckScreenCb.value(scr.x, scr.y)
                    }
                } else {
                    camState[0] = Double.NaN // reset → re-attach eases in from the live camera
                    // CROSS-STREET BUBBLES ARE FOR THE FOLLOWING CAMERA (user 2026-10-06). They tell
                    // the driver what is coming up along the route; under a hand they are one more
                    // set of symbols to place on every frame the tilted view turns or zooms (4a,
                    // spin and zoom together over a drive: 40 fps with them, 46 without). Hidden
                    // once when the camera leaves the car, shown again when it returns; the turn
                    // and exit callouts stay. Dial `navBubblesDetached` 1 keeps them.
                    if (detachedBubblesHidden.isEmpty() && !overviewLive[0]) {
                        if (!app.vela.ui.AppTune.on("navBubblesDetached", false))
                        runCatching {
                            for (id in arrayOf(NAV_ROADLABEL_LAYER, NAV_ROADLABEL_MINOR_LAYER, NAV_ROADLABEL_FADE_LAYER)) {
                                val l = style.getLayer(id) ?: continue
                                if (l.visibility.value == Property.NONE) continue
                                l.setProperties(PropertyFactory.visibility(Property.NONE))
                                detachedBubblesHidden += id
                            }
                        }
                        // Asked once per detach, whatever it found (the dial and three lookups are not per-frame work).
                        if (detachedBubblesHidden.isEmpty()) detachedBubblesHidden += ""
                    }
                    // DETACHED (a pan, a rotate, a pinch, the overview): the overlay stays, projected
                    // through the camera the gesture just set. Handing the puck back to the map
                    // symbol here made it flat (the 3D icons too) and brought back the async-upload
                    // jitter the overlay exists to fix (user 2026-09-29).
                    val live = cam?.cameraPosition
                    if (cam != null && live != null) {
                        // A parked car slows this loop to NAV_IDLE_TICK_MS; a moving camera (the
                        // user's pan or rotate) must keep it at frame rate or the overlay trails.
                        val t = live.target
                        // (A first frame has nothing to compare with and counts as moved: every
                        // comparison with the NaN the array starts as is false, so this was never
                        // true and the loop idled at 8 Hz under a moving map.)
                        val camMoved = t == null || detachedCam[0].isNaN() || kotlin.math.abs(t.latitude - detachedCam[0]) > 1e-7 ||
                            kotlin.math.abs(t.longitude - detachedCam[1]) > 1e-7 ||
                            kotlin.math.abs(live.zoom - detachedCam[2]) > 1e-4 ||
                            kotlin.math.abs(live.bearing - detachedCam[3]) > 0.01 || kotlin.math.abs(live.tilt - detachedCam[4]) > 0.01
                        val nowMs = android.os.SystemClock.uptimeMillis()
                        if (camMoved) {
                            idleFrames = 0
                            detachedCam[0] = t?.latitude ?: 0.0; detachedCam[1] = t?.longitude ?: 0.0
                            detachedCam[2] = live.zoom; detachedCam[3] = live.bearing; detachedCam[4] = live.tilt
                            detachedMovedMs[0] = nowMs
                        } else idleFrames++
                        // A pan, pinch or rotate does NOT drop the labels the way a turn of the
                        // follow camera does. A hand moves the map in short strokes with rests
                        // between, so the labels were hidden and restored once per stroke, and
                        // each flip re-lays out every tile: on a 4a turning the map in one-second
                        // strokes through a city, 51 fps with freezes of 435 to 742 ms with the
                        // hiding, 55 fps and no gap over 86 ms without (2026-10-05). Passing "not
                        // moving" also restores a set hidden by a turn the gesture interrupted.
                        // Test dial `debug.vela.tune.gestureDeclutter 1` brings the hiding back.
                        if (!hidden) turnDeclutter.update(
                            style,
                            gestureDeclutterTune && app.vela.ui.TurnDeclutterPref.on.value && turnDeclutterTune && !overviewLive[0] &&
                                nowMs - detachedMovedMs[0] < DETACHED_MOVING_MS,
                            nowMs,
                        ) { applyOpenPlacesHidden(it) }
                        // WHILE THE CAMERA MOVES under a pan, pinch or rotate the puck is the map's own
                        // symbol (the flat image of the same shape): it renders in the map's frame, so it
                        // moves in lockstep. The overlay is drawn by the app window, which can land a
                        // frame apart from the map's surface, and the ship visibly swam against the map
                        // while the user panned (2026-10-02). The 3D overlay returns once the camera has
                        // been still for PUCK_GESTURE_SETTLE_MS.
                        if (hidden) {
                            // Nothing to draw it on.
                        } else if (puckGestureSwap && nowMs - detachedMovedMs[0] < PUCK_GESTURE_SETTLE_MS) {
                            dropPuckOverlay()
                            idleFrames = 0
                        } else {
                            val scr = cam.projection.toScreenLocation(MLLatLng(pt.lat, pt.lng))
                            showPuckOverlay(style, scr.x, scr.y, navPuck.displayBearing - live.bearing, live.tilt)
                        }
                    } else dropPuckOverlay()
                }
                // Keep the driven/ahead cut EXACTLY under the arrow WITHOUT moving geometry for it.
                // The cut moves every frame, but any geometry re-upload for it - even at the old
                // 150 ms throttle - dropped a map frame at a fixed 6.7 Hz for the whole drive
                // (Perfetto 2026-09-03: over-budget renders spaced 133-167 ms, 46 in 8 s; a whole-map
                // vibration that read as puck jitter, issue #251). A per-frame line source is worse
                // still (a LineString re-tiles on every worker thread; only a POINT source is cheap).
                // So the geometry is three static-ish pieces and the per-frame change is PAINT only:
                //  * ROUTE_LAYER: the full line, traversed-gray (uploaded once per route);
                //  * ROUTE_AHEAD_LAYER: the leading window, from `aheadAnchor` to `navWin` (AUDIT
                //    FIX 9: a window, not the whole route, so the far tail on ROUTE_TAIL_LAYER only
                //    refreshes every few km). Its gradient goes gray up to just past the cut piece's
                //    start, color beyond, updated when the piece slides (every ~300 m);
                //  * ROUTE_CUT_LAYER: a NAV_CUT_M piece drawn over the ahead line from just behind
                //    the arrow, sliding forward every NAV_CUT_M - NAV_CUT_SLACK_M meters. Its
                //    line-gradient is the actual cut - gray before the arrow's fraction, the traffic
                //    spans' colors after - and THAT is what changes per frame. MapLibre bakes a
                //    gradient into 256 texels, which over the whole route smeared the cut into a
                //    routeLength/256-meter ramp (the zoomed-in "gradient" once reported); over 400 m
                //    a texel is 1.6 m, a few px, under the arrow.
                // (Dashed walk/bike lines keep their plain style - dasharray disables gradients.)
                val piecesPending = slotState[1] >= 0 || slotState[5] >= 0
                if (!dashHolder.value && routeCum.isNotEmpty() && routeCum.last() > 0.0 && (piecesPending || buffersReset ||
                    kotlin.math.abs(navPuck.progressM - lastGradM[0]) > (mPerPxHolder[0] * 0.5).coerceIn(0.25, 3.0))
                ) {
                    lastGradM[0] = navPuck.progressM
                    if (splitReset[0]) {
                        splitReset[0] = false
                        navWin[0] = Double.NaN
                        cutStart[0] = Double.NaN
                        buffersReset = true
                    }
                    val cutLayerOf = { s: Int -> if (s == 0) ROUTE_CUT_LAYER else ROUTE_CUT_LAYER_B }
                    val cutSrcOf = { s: Int -> if (s == 0) ROUTE_CUT_SRC else ROUTE_CUT_SRC_B }
                    val aheadLayerOf = { s: Int -> if (s == 0) ROUTE_AHEAD_LAYER else ROUTE_AHEAD_LAYER_B }
                    val aheadSrcOf = { s: Int -> if (s == 0) ROUTE_AHEAD_SRC else ROUTE_AHEAD_SRC_B }
                    val tailLayerOf = { s: Int -> if (s == 0) ROUTE_TAIL_LAYER else ROUTE_TAIL_LAYER_B }
                    val tailSrcOf = { s: Int -> if (s == 0) ROUTE_TAIL_SRC else ROUTE_TAIL_SRC_B }
                    if (buffersReset) {
                        // A fresh route or a style reload: copy A of the ahead line keeps whatever
                        // applyData seeded it with (the whole new route) until the first window
                        // swap; everything else starts hidden and every range unknown.
                        buffersReset = false
                        slotState[0] = 0; slotState[1] = -1; slotState[4] = 0; slotState[5] = -1
                        cutLo.fill(Double.NaN); cutHi.fill(Double.NaN); winLo.fill(Double.NaN); winHi.fill(Double.NaN)
                        for (id in arrayOf(ROUTE_CUT_LAYER, ROUTE_CUT_LAYER_B, ROUTE_AHEAD_LAYER_B, ROUTE_TAIL_LAYER_B)) {
                            style.routeSet(id, PropertyFactory.visibility(Property.NONE))
                        }
                    }
                    val gInt = runCatching { android.graphics.Color.parseColor(routeColorHolder.value) }
                        .getOrDefault(ROUTE_FREEFLOW)
                    val total = routeCum.last()
                    val prog = navPuck.progressM.coerceIn(0.0, total)
                    // The turn arrows the car is on lose the part it has driven over.
                    if (!hidden) turnArrowCut.frame(style, prog)
                    val spans = routeSpansHolder.value
                    fun remap(lo: Double, hi: Double): List<Triple<Float, Float, Int>> {
                        val g0 = (lo / total).toFloat()
                        val g1 = (hi / total).toFloat()
                        if (g1 - g0 <= 0.001f) return emptyList()
                        return spans.mapNotNull { (sp, e, lvl) ->
                            val s2 = ((sp - g0) / (g1 - g0)).coerceIn(0f, 1f)
                            val e2 = ((e - g0) / (g1 - g0)).coerceIn(0f, 1f)
                            if (e2 <= s2) null else Triple(s2, e2, lvl)
                        }
                    }
                    fun lineFrom(lo: Double, hi: Double, gen: Int, box: DoubleArray? = null): FeatureCollection {
                        box?.fill(Double.NaN)
                        if (hi - lo < 1.0) return FeatureCollection.fromFeatures(emptyList<Feature>())
                        val i0 = indexAtMeters(routeCum, lo)
                        val (p0, _) = pointAtMeters(routePolyline, routeCum, lo)
                        val wholeRest = hi >= total - 1.0
                        val i1 = if (wholeRest) routePolyline.size else indexAtMeters(routeCum, hi)
                        val pts = ArrayList<Point>(maxOf(i1 - i0, 0) + 2)
                        pts.add(Point.fromLngLat(p0.lng, p0.lat))
                        for (i in i0 until i1) pts.add(Point.fromLngLat(routePolyline[i].lng, routePolyline[i].lat))
                        if (!wholeRest) {
                            val (p1, _) = pointAtMeters(routePolyline, routeCum, hi)
                            pts.add(Point.fromLngLat(p1.lng, p1.lat))
                        }
                        if (box != null) {
                            box[0] = pts.minOf { it.latitude() }; box[1] = pts.minOf { it.longitude() }
                            box[2] = pts.maxOf { it.latitude() }; box[3] = pts.maxOf { it.longitude() }
                        }
                        val f = Feature.fromGeometry(LineString.fromLngLats(pts))
                        f.addNumberProperty(ROUTE_GEN_PROP, gen)
                        return FeatureCollection.fromFeature(f)
                    }
                    // True once the source's tiles hold the upload tagged `gen`, i.e. the next frame
                    // draws the new geometry.
                    fun tilesHold(src: String, gen: Int): Boolean = runCatching {
                        style.getSourceAs<GeoJsonSource>(src)?.querySourceFeatures(Expression.eq(Expression.get(ROUTE_GEN_PROP), Expression.literal(gen)))
                            ?.isNotEmpty() == true
                    }.getOrDefault(false)
                    // Whether a copy's box touches the view. A piece off screen (the map panned
                    // away from the car) is never seen by the tiles query, and that query is a
                    // blocking round trip to the render thread: an unseen piece cost 40 of them,
                    // one per frame, on every slide, under the thread that moves the user's pan
                    // (4a 2026-10-03: 3 to 45 ms each). Nothing off screen can flash, so such a copy
                    // swaps at once. One visible-region read per frame at most, and only while a
                    // copy is pending or the camera is detached.
                    var visibleNow: org.maplibre.android.geometry.LatLngBounds? = null
                    fun onScreen(box: DoubleArray): Boolean {
                        if (box[0].isNaN()) return true
                        val b = visibleNow ?: (mapRef?.projection?.visibleRegion?.latLngBounds ?: return true).also { visibleNow = it }
                        return box[2] >= b.latitudeSouth && box[0] <= b.latitudeNorth && box[3] >= b.longitudeWest && box[1] <= b.longitudeEast
                    }
                    // 1. Show a pending copy whose geometry is in (one frame after its tiles are
                    // seen), hiding the old copy in the same frame. Paint changes land together.
                    var cutSwapped = false
                    if (slotState[1] >= 0) {
                        val ps = slotState[1]
                        // Zoomed far out the piece is under ROUTE_PENDING_MIN_DP long and may be
                        // in no tile (below about z6 it never is): waiting would cost the query
                        // on all ROUTE_PENDING_MAX_PASSES frames of every slide. mPerPxHolder is
                        // meters per dp.
                        // Nothing on a hidden map can flash, and its tiles are not drawn to be seen.
                        val blind = hidden || cutHi[ps] - cutLo[ps] < maxOf(1.0, mPerPxHolder[0] * ROUTE_PENDING_MIN_DP) || !onScreen(cutBox[ps])
                        if (!blind && tilesHold(cutSrcOf(ps), slotState[2])) slotState[3]++
                        // ROUTE_PENDING_MAX_PASSES is the backstop for a copy on screen whose tiles
                        // never report, so nothing stays stale.
                        if (blind || slotState[3] >= 2 || ++slotState[8] >= ROUTE_PENDING_MAX_PASSES) {
                            style.routeSet(cutLayerOf(ps), PropertyFactory.visibility(Property.VISIBLE), PropertyFactory.lineOpacity(1f))
                            style.routeSet(cutLayerOf(1 - ps), PropertyFactory.visibility(Property.NONE))
                            slotState[0] = ps; slotState[1] = -1
                            cutSwapped = true
                        }
                    }
                    var winSwapped = false
                    if (slotState[5] >= 0) {
                        val ps = slotState[5]
                        val blind = hidden || winHi[ps] - winLo[ps] < 1.0 || !onScreen(winBox[ps])
                        // Only the window is waited on: the far tail starts 3 km ahead, usually
                        // off screen, where its tiles never load.
                        if (!blind && tilesHold(aheadSrcOf(ps), slotState[6])) slotState[7]++
                        if (blind || slotState[7] >= 2 || ++slotState[9] >= ROUTE_PENDING_MAX_PASSES) {
                            style.routeSet(aheadLayerOf(ps), PropertyFactory.visibility(Property.VISIBLE), PropertyFactory.lineOpacity(1f))
                            style.routeSet(tailLayerOf(ps),
                                PropertyFactory.visibility(if (winHi[ps] >= total - 1.0) Property.NONE else Property.VISIBLE),
                                PropertyFactory.lineOpacity(1f),
                            )
                            style.routeSet(aheadLayerOf(1 - ps), PropertyFactory.visibility(Property.NONE))
                            style.routeSet(tailLayerOf(1 - ps), PropertyFactory.visibility(Property.NONE))
                            slotState[4] = ps; slotState[5] = -1
                            winSwapped = true
                        }
                    }
                    // 2. Uploads go to the hidden copy, drawn near-transparent until step 1 shows it.
                    // The cut piece slides when the arrow nears its end (or a reroute/reset left it
                    // off the route). It starts a little BEHIND the arrow so the arrow's fraction is
                    // never at the piece's very edge. A piece that already reaches the route's end
                    // has nowhere to slide to: without that test the last NAV_CUT_SLACK_M of every
                    // drive re-uploaded it on EVERY frame (the same for the window over its last
                    // NAV_WINDOW_SLACK_M), the per-frame line upload SPEC 4.7 forbids, and the final
                    // half kilometer ran at 33-52 fps on a 4a (2026-10-03).
                    val slide = cutStart[0].isNaN() || (prog > cutEnd[0] - NAV_CUT_SLACK_M && cutEnd[0] < total - 0.5) ||
                        prog < cutStart[0] || cutEnd[0] > total + 1.0
                    if (slide) {
                        cutStart[0] = (prog - NAV_CUT_BACK_M).coerceAtLeast(0.0)
                        cutEnd[0] = (cutStart[0] + NAV_CUT_M).coerceAtMost(total)
                        val ps = 1 - slotState[0]
                        routeGen++
                        cutLo[ps] = cutStart[0]; cutHi[ps] = cutEnd[0]
                        style.getSourceAs<GeoJsonSource>(cutSrcOf(ps))?.setGeoJson(lineFrom(cutStart[0], cutEnd[0], routeGen, cutBox[ps]))
                        style.routeSet(cutLayerOf(ps), PropertyFactory.visibility(Property.VISIBLE), PropertyFactory.lineOpacity(ROUTE_PENDING_OPACITY))
                        slotState[1] = ps; slotState[2] = routeGen; slotState[3] = 0; slotState[8] = 0
                    }
                    // The leading window re-anchors when the arrow nears its seam with the tail; the
                    // ahead line is uploaded from the cut piece's start (the gray behind it is the
                    // full line's).
                    val repaint = paintReset[0]
                    paintReset[0] = false
                    var winUploaded = false
                    if (navWin[0].isNaN() || (prog > navWin[0] - NAV_WINDOW_SLACK_M && navWin[0] < total - 0.5) || navWin[0] > total) {
                        navWin[0] = (prog + NAV_WINDOW_M).coerceAtMost(total)
                        val tw = navWin[0]
                        val tailDone = tw >= total - 1.0
                        aheadAnchor[0] = cutStart[0]
                        val ps = 1 - slotState[4]
                        routeGen++
                        winLo[ps] = aheadAnchor[0]; winHi[ps] = tw
                        style.getSourceAs<GeoJsonSource>(aheadSrcOf(ps))?.setGeoJson(lineFrom(aheadAnchor[0], tw, routeGen, winBox[ps]))
                        style.getSourceAs<GeoJsonSource>(tailSrcOf(ps))?.setGeoJson(
                            if (tailDone) FeatureCollection.fromFeatures(emptyList<Feature>()) else lineFrom(tw, total, routeGen),
                        )
                        style.routeSet(aheadLayerOf(ps), PropertyFactory.visibility(Property.VISIBLE), PropertyFactory.lineOpacity(ROUTE_PENDING_OPACITY))
                        style.routeSet(tailLayerOf(ps),
                            PropertyFactory.visibility(if (tailDone) Property.NONE else Property.VISIBLE),
                            PropertyFactory.lineOpacity(ROUTE_PENDING_OPACITY),
                        )
                        slotState[5] = ps; slotState[6] = routeGen; slotState[7] = 0; slotState[9] = 0
                        winUploaded = true
                    }
                    // Driven color: gray with the trail on, fully transparent with it off (the
                    // full gray line beneath is hidden too, so only the road ahead is drawn).
                    val driven = drivenColor(trailHolder.value)
                    // 3. Window paint, per copy, against that copy's own range and the SHOWN cut
                    // piece: with the trail off the ahead line is clear up to a texel before the
                    // shown piece's END (the piece alone decides what is drawn there); with it on,
                    // gray to one texel past the piece's start.
                    if (repaint || cutSwapped || winSwapped || winUploaded) {
                        val ac = slotState[0]
                        for (s in intArrayOf(slotState[4], slotState[5])) {
                            if (s < 0 || winLo[s].isNaN()) continue
                            val a0 = winLo[s]
                            val a1 = winHi[s]
                            val pa = if (a1 - a0 <= 1.0 || cutLo[ac].isNaN()) 0f else if (trailHolder.value)
                                ((cutLo[ac] + NAV_CUT_HIDE_M - a0) / (a1 - a0)).toFloat().coerceIn(0f, 0.999f)
                            else
                                ((cutHi[ac] - a0) / (a1 - a0) - 1.5 / 256.0).toFloat().coerceIn(0f, 0.999f)
                            style.routeSet(aheadLayerOf(s),
                                PropertyFactory.lineGradient(routeGradient(pa, gInt, remap(a0, a1), driven, spans.isNotEmpty())),
                                outline = routeOutlineGradient(pa, darkHolder.value),
                            )
                            if (a1 < total - 1.0) style.routeSet(tailLayerOf(s),
                                PropertyFactory.lineGradient(routeGradient(0f, gInt, remap(a1, total), routeHasSpans = spans.isNotEmpty())),
                                outline = routeOutlineGradient(0f, darkHolder.value),
                            )
                        }
                    }
                    // The full traversed-gray line beneath follows the trail setting once a window of
                    // its own is on screen (before that, it is the route the driver can see).
                    if ((repaint || winSwapped) && !winLo[slotState[4]].isNaN()) {
                        val traversed = android.graphics.Color.parseColor(
                            when {
                                amoledHolder.value -> TRAVERSED_AMOLED
                                darkHolder.value -> TRAVERSED_DARK
                                else -> TRAVERSED_LIGHT
                            },
                        )
                        style.routeSet(ROUTE_LAYER,
                            PropertyFactory.visibility(if (trailHolder.value) Property.VISIBLE else Property.NONE),
                            PropertyFactory.lineGradient(routeGradient(0f, traversed, emptyList())),
                            // The driven trail carries no outline: only the road ahead is outlined.
                            outline = routeOutlineGradient(1f, darkHolder.value),
                        )
                    }
                    // Per frame: only PAINT moves, and only on the 400 m cut piece, whose 256
                    // gradient texels are 1.6 m each. Trail ON it paints gray up to the arrow;
                    // trail OFF it paints nothing up to the arrow, over an ahead line that is
                    // itself clear under the whole piece (see `pa` above). The cut used to ride
                    // the AHEAD line's gradient with the trail off, whose texel is the 3 km
                    // window / 256 = 12 m: the line vanished in 12 m chunks with a dithered
                    // edge a texel ahead of the arrow (real drive 2026-09-07). The pending copy
                    // gets its own paint too, so it is right the frame it is shown. Hidden, the pieces
                    // still slide (a few times a kilometer) and are painted the frame the map shows.
                    if (!hidden) for (s in intArrayOf(slotState[0], slotState[1])) {
                        if (s < 0 || cutLo[s].isNaN()) continue
                        // A piece the user has panned off screen is not repainted per frame; the
                        // next frame it is back in view paints it (progress keeps moving).
                        if (!navFollowingHolder.value && !onScreen(cutBox[s])) continue
                        val c0 = cutLo[s]
                        val c1 = cutHi[s]
                        val pc = if (c1 - c0 <= 1.0) 0f else ((prog - c0) / (c1 - c0)).toFloat().coerceIn(0.0001f, 0.9999f)
                        style.routeSet(cutLayerOf(s),
                            PropertyFactory.lineGradient(routeGradient(pc, gInt, remap(c0, c1), driven, spans.isNotEmpty(), soft = NAV_CUT_SOFT)),
                            outline = routeOutlineGradient(pc, darkHolder.value, soft = NAV_CUT_SOFT),
                        )
                    }
                }
            } else {
                // NOT ENGAGED (issue #633): a phone parked in a driveway or a lot is farther than the
                // snap tolerance from the route, so the puck engages only once the car reaches the
                // road. Until then: the drive's opening tilt still eases in on its own clock (the
                // start cut lands flat, and a parked car sends no fixes that would re-point the
                // camera), and the chosen icon draws at the raw fix through the same overlay the
                // engaged puck uses, so the 3D models do not fall back to the flat symbol.
                val cam = mapRef
                val nowMs = android.os.SystemClock.uptimeMillis()
                if (cam != null && !hidden && navFollowingHolder.value && navStartTilting[0] && !scaling[0] && !shoving[0] && !twoDown[0] &&
                    nowMs >= preEngageAnimUntil[0]
                ) {
                    val want = if (navNorthUpHolder.value) 0.0
                        else 55.0 * (1.0 - kotlin.math.exp(-(nowMs - navStartCutMs[0]) / 1000.0 / NAV_START_TILT_TAU_S))
                    if (kotlin.math.abs(cam.cameraPosition.tilt - want) > 0.05) {
                        cam.moveCamera(CameraUpdateFactory.tiltTo(want))
                        idleFrames = 0
                    }
                }
                val raw = navPuck.raw
                if (hidden) {
                    idleFrames++
                } else if (cam != null && raw != null) {
                    val live = cam.cameraPosition
                    val scr = cam.projection.toScreenLocation(MLLatLng(raw.lat, raw.lng))
                    val brg = (navPuck.rawBearing?.toDouble() ?: live.bearing)
                    val moved = kotlin.math.abs(scr.x - lastPuckScreen[0]) > 0.5f || kotlin.math.abs(scr.y - lastPuckScreen[1]) > 0.5f
                    showPuckOverlay(style, scr.x, scr.y, brg - live.bearing, live.tilt)
                    lastPuckScreen[0] = scr.x; lastPuckScreen[1] = scr.y
                    if (moved) idleFrames = 0 else idleFrames++
                } else {
                    dropPuckOverlay()
                    val moved = raw?.let { writeMe(style, it, navPuck.rawBearing ?: 0f) } == true
                    if (moved) idleFrames = 0 else idleFrames++
                }
            }
        }
    }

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
        // MapLibre keeps its tile, glyph and sprite caches in NATIVE memory, and the only way to ask
        // it to shrink them is onLowMemory(). Nothing called it before (ported from vela-dpad,
        // 2026-07-23), so the map held its full cache through every trim the OS sent. Registered in
        // the map's own DisposableEffect so the listener can never outlive the MapView it points at.
        val trim = app.vela.ui.MemoryPressure.register { level ->
            if (app.vela.ui.MemoryPressure.isSevere(level)) {
                runCatching { mapView.onLowMemory() }
            }
        }
        onDispose {
            trim.close()
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }

    androidx.compose.foundation.layout.Box(modifier) {
    AndroidView(factory = { mapView }, modifier = Modifier.matchParentSize().onSizeChanged { if (mapHeightPx.intValue != it.height) mapHeightPx.intValue = it.height }) { mv ->
        // Re-assert non-focusability each pass — MapLibre re-enables it on surface
        // (re)creation, which would let it eat D-pad keys again (docs/dpad.md).
        if (mv.isFocusable) {
            mv.isFocusable = false
            mv.isFocusableInTouchMode = false
            mv.descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        if (!mapInitRequested && mapRef == null) {
            mapInitRequested = true
            mv.getMapAsync { map ->
                map.uiSettings.isLogoEnabled = false
                // Hide the bottom-left attribution "ⓘ" — open-tile attribution lives
                // in Settings → About instead, so the map stays clean (Google-style).
                map.uiSettings.isAttributionEnabled = false
                // Two-finger vertical drag tilts the map (3D ↔ flat), like Google. Enable it
                // explicitly so it can't be off, and lift the default ~60° cap to 70° so a
                // satisfying near-horizon 3D is reachable; browse-camera moves use
                // newLatLngZoom (which preserves pitch), so a tilt the user sets sticks.
                map.uiSettings.isTiltGesturesEnabled = app.vela.ui.MapTilt.on.value
                map.uiSettings.isRotateGesturesEnabled = !app.vela.ui.NorthLock.on.value
                // Zoom and turn in one gesture, as on Google's map. MapLibre's defaults make each
                // shut the other out: a pinch recognized first disables rotation until the fingers
                // lift, and a rotation recognized first interrupts the pinch until its span has
                // changed by 75 dp. A pinch that came first asks more twist before the map turns
                // (TURN_START_PINCHING_DEG, the zoom gesture's onZoomBegin), so a plain one stays put.
                map.uiSettings.isDisableRotateWhenScaling = false
                map.uiSettings.isIncreaseScaleThresholdWhenRotating = false
                // Two-finger tilt was nearly impossible to trigger (user 2026-07-11): stock
                // shove detection wants the fingers within 20 degrees of level. Widen the
                // accepted angle so a casual two-finger drag tilts. The START threshold stays
                // near stock (20 dp of vertical travel of the fingers' midpoint; stock is 16):
                // at 8 px, the wobble of a pinch's fingers settling started a tilt before the
                // pinch's 7 dp zoom threshold, and MapLibre makes tilt and zoom mutually
                // exclusive, so the pinch tilted instead of zooming (issue #627).
                runCatching {
                    map.gesturesManager.shoveGestureDetector.maxShoveAngle = 55f
                    map.gesturesManager.shoveGestureDetector.pixelDeltaThreshold = 20f * context.resources.displayMetrics.density
                }
                map.setMaxPitchPreference(70.0)
                // TILE LEVEL OF DETAIL on a tilted view (MapLibre 11.10+). Past the pitch threshold
                // the engine loads the far part of the view at lower zoom instead of every tile to
                // the horizon at full zoom. Its own threshold is 60 degrees and a drive runs at 55,
                // so the defaults never engage; 45 degrees with a one-tile full-detail radius and a
                // scale of 3 does. 4a, zoom strokes over a drive in San Francisco: 52 fps and 189
                // map requests with it off, 55 fps and 95 requests with it on, the near field the
                // same in screenshots. A zoom shift of -1 goes further (55 fps, 66 requests) but
                // drops the whole view a level: no buildings near the car. Dials: lodPitch
                // (degrees; 90 turns it off), lodRadius, lodScale, lodShift, each held to a narrow
                // range because MapLibre's native code takes them as they are.
                runCatching {
                    map.setTileLodPitchThreshold(Math.toRadians(app.vela.ui.AppTune.value("lodPitch", TILE_LOD_PITCH_DEG).coerceIn(20.0, 90.0)))
                    map.setTileLodMinRadius(app.vela.ui.AppTune.value("lodRadius", TILE_LOD_RADIUS).coerceIn(0.5, 4.0))
                    map.setTileLodScale(app.vela.ui.AppTune.value("lodScale", TILE_LOD_SCALE).coerceIn(1.0, 10.0))
                    map.setTileLodZoomShift(app.vela.ui.AppTune.value("lodShift", 0.0).coerceIn(-1.0, 0.0))
                }
                // Tap a labeled POI on the map to open it. (Named so the D-pad
                // controller's OK-at-crosshair runs the EXACT same resolution path;
                // docs/dpad.md.)
                val handleTap = handleTap@{ tapped: MLLatLng ->
                    mapTap.value()
                    // Street View open: a mini-map tap means "take me there" - hand the location
                    // to the viewer and skip every other tap resolution (POIs, pins, labels).
                    if (svActive.value) {
                        svMapTap.value(LatLng(tapped.latitude, tapped.longitude))
                        return@handleTap true
                    }
                    // Drawing a shape: every tap is its next point, nothing else resolves.
                    if (drawActive.value) {
                        drawTap.value(LatLng(tapped.latitude, tapped.longitude))
                        return@handleTap true
                    }
                    // The arrow while navigating: a tap on it picks its icon (PuckPicker). It is the
                    // follow overlay or, off follow, the symbol at the last applied fix.
                    if (navModeHolder.value && !app.vela.ui.PipMode.active.value) {
                        val tp = map.projection.toScreenLocation(tapped)
                        val at = if (puckOverlayOn.value) android.graphics.PointF(puckOverlayX.floatValue, puckOverlayY.floatValue)
                            else lastAppliedMe?.let { map.projection.toScreenLocation(MLLatLng(it.lat, it.lng)) }
                        val hitPx = maxOf(density.density * 28f, 101f * app.vela.ui.PuckStyle.phoneScale())
                        if (at != null && !at.x.isNaN() && kotlin.math.hypot(tp.x - at.x, tp.y - at.y) <= hitPx) {
                            PuckPicker.open.value = true
                            return@handleTap true
                        }
                    }
                    val p = map.projection.toScreenLocation(tapped)
                    // Generous hit radius (~16dp) so taps near a POI icon register —
                    // a tight box made the bigger markers feel un-tappable.
                    val r = density.density * 24f
                    val feats = map.queryRenderedFeatures(RectF(p.x - r, p.y - r, p.x + r, p.y + r))
                    // NEAREST-TO-FINGER, in screen pixels. queryRenderedFeatures returns render-stack
                    // order, and every pick here used to take firstOrNull - so with the generous 48dp
                    // hit box swallowing several icons at street zoom, "whichever the renderer listed
                    // first" won, not the icon under the finger (user 2026-07-14, dense strip mall:
                    // taps kept opening a neighbor even dead-on the right icon).
                    fun screenDist2(f: Feature): Double {
                        val pt = f.geometry() as? Point ?: return Double.MAX_VALUE
                        val sp = map.projection.toScreenLocation(MLLatLng(pt.latitude(), pt.longitude()))
                        val dx = (sp.x - p.x).toDouble()
                        val dy = (sp.y - p.y).toDouble()
                        return dx * dx + dy * dy
                    }
                    // The parking pin outranks everything — it's a single deliberate object.
                    if (map.queryRenderedFeatures(RectF(p.x - r, p.y - r, p.x + r, p.y + r), PARKING_LAYER).isNotEmpty()) {
                        parkingTap.value()
                        return@handleTap true
                    }
                    // Our own search-result pins take priority over basemap POI labels.
                    val pin = feats.filter { it.hasProperty(MARKER_INDEX_PROP) }.minByOrNull(::screenDist2)
                    if (pin != null) {
                        val i = pin.getNumberProperty(MARKER_INDEX_PROP).toInt()
                        markersNow.value.getOrNull(i)?.let { resultCam.tapped(map, it.location) }
                        markerTap.value(i)
                        return@handleTap true
                    }
                    // A saved-place pin (issue #171): a deliberate user object, opens its place.
                    val savedHit = map.queryRenderedFeatures(RectF(p.x - r, p.y - r, p.x + r, p.y + r), SAVED_LAYER)
                        .filter { it.hasProperty(SAVED_INDEX_PROP) }.minByOrNull(::screenDist2)
                    if (savedHit != null) {
                        savedPinTap.value(savedHit.getNumberProperty(SAVED_INDEX_PROP).toInt())
                        return@handleTap true
                    }
                    // A canonical GTFS stop icon (Transitous layer): opens the stop's board directly
                    // by stop id, no name resolution at all. It COMPETES BY DISTANCE with the
                    // businesses below rather than outranking them (user 2026-09-18): a stop icon
                    // anywhere in the 48dp box used to win outright, so a fuel station on a corner
                    // with a stop beside it opened the departures board however dead-on the tap was.
                    // The same lesson the ambient dots taught, applied to the third layer.
                    val gtfsStop = feats.filter { it.hasProperty(TRANSIT_STOP_INDEX_PROP) }.minByOrNull(::screenDist2)
                    val policeHit = feats.filter { it.hasProperty(WAZE_POLICE_INDEX_PROP) }.minByOrNull(::screenDist2)
                    // Ambient Google POIs and NAMED basemap POIs are the same kind of thing at street
                    // zoom - two interleaved layers of businesses - so they compete by DISTANCE, not by
                    // class: the old absolute priority let an ambient DOT (a few px wide, all but
                    // invisible) anywhere in the box steal a tap landed dead on a basemap icon. The
                    // nearest candidate across both wins; ambient still carries its richer data when
                    // it IS the nearest. (Handled below, after the alternate-route check, so a route
                    // pick keeps its priority.)
                    // WHAT YOU TOUCHED WINS (user 2026-09-18: tapping a supermarket kept opening a
                    // coin machine, a coffee counter inside it, or the brand's fuel station). Two
                    // things were wrong with ranking the box's contents by distance to the feature's
                    // POINT. A place icon is a teardrop anchored at its TIP, so the blob you aim at
                    // sits ~40 px above the point the distance is measured to, while a tenant DOT is
                    // drawn on its own point - so a dot meters away routinely measured nearer to the
                    // finger than the icon under it. And a 4 px dot had the same claim as a 60 px
                    // labeled pin. A rendered query at the finger's own pixel asks MapLibre what is
                    // actually DRAWN there, icons only; when something is, nothing else can win.
                    val tapStyle = map.style
                    val bizIconLayers = if (tapStyle == null) emptyList() else (
                        listOf(AMBIENT_LAYER, WAZE_POLICE_LAYER, WAZE_DOTS_LAYER, OSM_STATIONS_LAYER) +
                            tapStyle.layers.map { l -> l.id }.filter { id -> id.startsWith("vela-places-") && !id.startsWith("vela-places-dots-") } +
                            OSM_POI_LAYERS
                        ).filter { id -> tapStyle.getLayer(id) != null }
                    val underFinger = if (bizIconLayers.isEmpty()) emptyList() else
                        runCatching { map.queryRenderedFeatures(p, *bizIconLayers.toTypedArray()) }.getOrNull().orEmpty()
                    // A rendered Waze badge drawn right under the finger always takes priority over
                    // underlying POI icons/labels so alerts near shops or landmarks stay tappable.
                    underFinger.filter { it.hasProperty(WAZE_POLICE_INDEX_PROP) }.minByOrNull(::screenDist2)
                        ?.let { directWaze ->
                            wazePoliceNow.value.getOrNull(directWaze.getNumberProperty(WAZE_POLICE_INDEX_PROP).toInt())
                                ?.let { alert -> policeAlertTap.value(alert); return@handleTap true }
                        }
                    // Dots stay tappable, and so does a tap a hair off an icon: the pixel answer is
                    // used only when it actually holds a named place, otherwise the old box rules run.
                    val bizPool = underFinger.takeIf { u ->
                        u.any { f ->
                            f.geometry() is Point &&
                                sequenceOf("name", "name:latin", "name:en").any { k ->
                                    f.hasProperty(k) && !f.getStringProperty(k).isNullOrBlank()
                                }
                        }
                    } ?: feats
                    val amb = bizPool.filter { it.hasProperty(AMBIENT_INDEX_PROP) }.minByOrNull(::screenDist2)
                    // Tap a grayed alternate route line to switch to it (Google-style).
                    val altHit = map.queryRenderedFeatures(
                        RectF(p.x - r, p.y - r, p.x + r, p.y + r), ROUTE_BUBBLE_LAYER, ALT_ROUTE_LAYER,
                    ).firstOrNull { it.hasProperty(ALT_INDEX_PROP) }
                    if (altHit != null) {
                        selectAlt.value(altHit.getNumberProperty(ALT_INDEX_PROP).toInt())
                        return@handleTap true
                    }
                    // POIs are named Points; some only carry name:latin/name:en, so
                    // try those too — more icons become directly tappable that way.
                    fun nameOf(f: Feature): String? = sequenceOf("name", "name:latin", "name:en")
                        .firstOrNull { f.hasProperty(it) && !f.getStringProperty(it).isNullOrBlank() }
                        ?.let { f.getStringProperty(it) }
                    val hit = bizPool
                        .filter {
                            it.geometry() is Point && nameOf(it) != null &&
                                !it.hasProperty(AMBIENT_INDEX_PROP) && !it.hasProperty(MARKER_INDEX_PROP) &&
                                !it.hasProperty(TRANSIT_STOP_INDEX_PROP) && !it.hasProperty(WAZE_POLICE_INDEX_PROP)
                        }
                        .minByOrNull(::screenDist2)
                    // The stop or police alert wins only when it really is the icon under the finger.
                    val business = listOfNotNull(amb, hit).minByOrNull(::screenDist2)
                    val policeDist2 = policeHit?.let(::screenDist2) ?: Double.MAX_VALUE
                    val stopDist2 = gtfsStop?.let(::screenDist2) ?: Double.MAX_VALUE
                    val bizDist2 = business?.let(::screenDist2) ?: Double.MAX_VALUE
                    // A bike-share station competes the same way, with the businesses and the stop.
                    val bikeHit = feats.filter { it.hasProperty(BikeShareMapLayer.KEY_PROP) }.minByOrNull(::screenDist2)
                    val bikeDist2 = bikeHit?.let(::screenDist2) ?: Double.MAX_VALUE
                    if (policeHit != null && policeDist2 <= stopDist2 && policeDist2 <= bizDist2 && policeDist2 <= bikeDist2) {
                        wazePoliceNow.value.getOrNull(policeHit.getNumberProperty(WAZE_POLICE_INDEX_PROP).toInt())
                            ?.let { alert -> policeAlertTap.value(alert); return@handleTap true }
                    }
                    if (bikeHit != null && bikeDist2 < bizDist2 && bikeDist2 <= stopDist2) {
                        val key = bikeHit.getStringProperty(BikeShareMapLayer.KEY_PROP)
                        bikeStationsNow.value.firstOrNull { it.key == key }
                            ?.let { st -> bikeStationTap.value(st); return@handleTap true }
                    }
                    if (gtfsStop != null && (business == null || screenDist2(gtfsStop) < screenDist2(business))) {
                        transitStopsNow.value.getOrNull(gtfsStop.getNumberProperty(TRANSIT_STOP_INDEX_PROP).toInt())
                            ?.let { st -> transitStopTap.value(st); return@handleTap true }
                    }
                    // The BUSINESS pick: ambient vs basemap POI by distance to the finger (see above).
                    if (amb != null && (hit == null || screenDist2(amb) <= screenDist2(hit))) {
                        ambientTap.value(amb.getNumberProperty(AMBIENT_INDEX_PROP).toInt())
                        return@handleTap true
                    }
                    if (hit != null && hit.hasProperty("src") && hit.getStringProperty("src") == "overture") {
                        // An open-places feature: seed the sheet from the tile's own attributes so it
                        // reads offline, then let the VM correlate it to Google's listing.
                        val pt = hit.geometry() as Point
                        fun prop(k: String) = if (hit.hasProperty(k)) hit.getStringProperty(k)?.takeIf { it.isNotBlank() && it != "null" } else null
                        val place = app.vela.core.model.Place(
                            id = "overture:" + (prop("id") ?: nameOf(hit)!!.hashCode().toString()),
                            // The baked English name for a Latin-script UI (what the label showed);
                            // it is also what Google answers with under hl=en, so the lookup agrees.
                            name = (if (uiWantsLatinLabels()) prop("name_en") else null) ?: nameOf(hit)!!,
                            location = LatLng(pt.latitude(), pt.longitude()),
                            category = prop("class"),
                            // The street line plus the tile's `loc` (city, region, postcode), baked
                            // apart because the bake joins on the street line (2026-09-22).
                            address = listOfNotNull(prop("addr"), prop("loc")).joinToString(", ").ifBlank { null },
                            phone = prop("phone"),
                            website = prop("website"),
                            // `hours` (OSM opening_hours syntax, baked from AllThePlaces for chain
                            // rows) as Google-style day lines so the sheet shows them and computes
                            // open/closed offline; the raw string when the syntax is exotic.
                            hours = app.vela.core.util.OsmHours.lines(prop("hours")),
                        )
                        openPlaceTap.value(place)
                        return@handleTap true
                    }
                    if (hit != null) {
                        val pt = hit.geometry() as Point
                        // The POI's kind (OMT subclass, e.g. "bus_stop"/"station", else class) tells
                        // onPoiTap whether it's a transit stop, so it can resolve to the STOP rather than
                        // the road junction its intersection-name would otherwise search to (issue #71).
                        val kind = hit.getStringProperty("subclass") ?: hit.getStringProperty("class")
                        poiTap.value(nameOf(hit)!!, LatLng(pt.latitude(), pt.longitude()), kind)
                        return@handleTap true
                    }
                    val box = RectF(p.x - r, p.y - r, p.x + r, p.y + r)
                    // A tapped HOUSE-NUMBER label — the basemap `vela-housenumber` (OSM addr:housenumber)
                    // or the streamed address overlay (`vela-addr-*`). Snap the pin to that LABEL'S OWN
                    // point, not the finger, so tapping "5611" resolves to 5611's address instead of a
                    // fuzzy reverse-geocode of wherever the tap landed. The reverse-geocode at that exact
                    // point returns the house (offline: nearest mapped house ≤60 m == this one).
                    val addrLayers = (sequenceOf("vela-housenumber") +
                        (map.style?.layers?.asSequence()?.map { it.id }?.filter { it.startsWith("vela-addr-") }
                            ?: emptySequence())).toList().toTypedArray()
                    val addrHit = if (addrLayers.isNotEmpty()) {
                        // Nearest number to the finger, not render order — two house numbers can share
                        // the 48dp box on adjacent townhomes.
                        map.queryRenderedFeatures(box, *addrLayers).filter { it.geometry() is Point }
                            .minByOrNull(::screenDist2)
                    } else null
                    if (addrHit != null) {
                        val pt = addrHit.geometry() as Point
                        val num = when {
                            addrHit.hasProperty("housenumber") -> addrHit.getStringProperty("housenumber")
                            addrHit.hasProperty("number") -> addrHit.getStringProperty("number")
                            else -> null
                        }
                        if (!num.isNullOrBlank()) {
                            // The map's OWN street at this label (issue #231): Google's reverse
                            // geocode snaps to the nearest ADDRESSABLE point, which around corners
                            // is routinely the wrong road - the tapped number then got composed
                            // onto a street the point isn't on. Hand the VM the nearest tile
                            // street so it can veto a mismatched geocode street.
                            val street = nearestStreetName(map, pt.latitude(), pt.longitude())
                            addrLabelTap.value(num, LatLng(pt.latitude(), pt.longitude()), street)
                        } else {
                            longPress.value(LatLng(pt.latitude(), pt.longitude()))
                        }
                        return@handleTap true
                    }
                    // An unnamed POI icon (has a class but no name — an apartment
                    // gym, an unnamed park/playground, …) used to be a dead tap.
                    // Reverse-geocode the spot to a pin + address, like a long-press.
                    if (feats.any { it.geometry() is Point && it.hasProperty("class") }) {
                        longPress.value(LatLng(tapped.latitude, tapped.longitude))
                        return@handleTap true
                    }
                    // A tapped BUILDING footprint — OSM basemap fill (`building`/`building-3d`) or the
                    // streamed footprint overlay (`vela-ovl-*`). Makes a plain house/business building
                    // tappable, not only long-pressable: the finger is inside the polygon so reverse-
                    // geocoding the tapped point returns that building's address. Empty land has no
                    // footprint here, so it falls through to `false` and only a long-press drops a raw
                    // coordinate pin there (as before).
                    // A custom map's line or area (issue #669): its own sheet. After every place and
                    // pin above, before the building under it. A line wins over the area it crosses.
                    if (map.style?.getLayer(SHAPES_LINE) != null) {
                        val hit = map.queryRenderedFeatures(box, SHAPES_LINE).firstOrNull { it.geometry() is LineString }
                            ?: map.queryRenderedFeatures(p, SHAPES_FILL).firstOrNull()
                        val idx = hit?.getNumberProperty("idx")?.toInt()
                        if (idx != null) {
                            shapeTap.value(idx, LatLng(tapped.latitude, tapped.longitude))
                            return@handleTap true
                        }
                    }
                    val bldgLayers = (sequenceOf("building", "building-3d") +
                        (map.style?.layers?.asSequence()?.map { it.id }?.filter { it.startsWith("vela-ovl-") }
                            ?: emptySequence())).toList().toTypedArray()
                    if (map.queryRenderedFeatures(box, *bldgLayers).isNotEmpty()) {
                        longPress.value(LatLng(tapped.latitude, tapped.longitude))
                        return@handleTap true
                    }
                    false
                }
                map.addOnMapClickListener { handleTap(it) }
                // Only flag camera settling when the user dragged the map (not
                // our own programmatic framing) → drives "Search this area".
                map.addOnCameraMoveStartedListener { reason ->
                    gestureMove[0] = reason ==
                        MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE || zoomSettling[0]
                    if (gestureMove[0]) MapPerf.gesture()
                    if (zoomSettling[0]) return@addOnCameraMoveStartedListener
                    // The user grabbing the map is a signal in its own right — MapScreen uses it
                    // to drop the results sheet down out of the way (Google's behavior).
                    // A PINCH (or two-finger tilt) is NOT that signal: zooming while the free-drive
                    // follow is tracking you must keep tracking, just at the new zoom (user
                    // 2026-07-17 — same pan-vs-pinch split nav's onMove listener makes). By the
                    // time the camera first moves, onZoomBegin/onShoveBegin has set the flag:
                    // the ordering the nav listener already relies on. gestureMove stays set
                    // either way so "Search this area" still keys off a zoom change.
                    if (gestureMove[0] && !scaling[0] && !shoving[0] && twoFingerMove[0] == 0f) userPan.value()
                }
                // Tell a PAN from a PINCH during nav (the move-started reason can't): a pan
                // detaches the follow-camera so you can look around (the Re-center button
                // reattaches it), but a PINCH keeps following — it just changes the zoom you're
                // followed at. While actively pinching, `scaling` suppresses the follow animation
                // so it can't fight your fingers; on release we adopt your zoom as the override.
                map.addOnMoveListener(object : MapLibreMap.OnMoveListener {
                    override fun onMoveBegin(detector: MoveGestureDetector) {
                        twoFingerMove[0] = if (detector.pointersCount >= 2) 1f else 0f
                        twoFingerMove[1] = 0f
                    }
                    // Detach on a genuine PAN — decided in onMove, NOT onMoveBegin: by the time
                    // onMove fires, onZoomBegin has already set `scaling` for a pinch, so a pinch's
                    // incidental translation isn't mistaken for a pan (that misread is what made the
                    // camera detach + stop tracking the instant you zoomed). A pan drops the pinch
                    // zoom too, so a later Re-center returns to auto-zoom. navPanned is idempotent.
                    override fun onMove(detector: MoveGestureDetector) {
                        // A shove's incidental translation must not read as a pan either (same
                        // misread the scaling guard fixes for pinch) - it detached the camera the
                        // moment a two-finger tilt started.
                        // Two fingers: a pan only once they have gone farther than a tilt needs to
                        // begin without one beginning. Since the tilt threshold went to 20 dp
                        // (#627) the move started first, and every tilt dropped the follow.
                        if (twoFingerMove[0] != 0f) {
                            if (scaling[0] || shoving[0]) return
                            twoFingerMove[1] += kotlin.math.hypot(detector.lastDistanceX, detector.lastDistanceY)
                            if (twoFingerMove[1] < TWO_FINGER_PAN_DP * context.resources.displayMetrics.density) return
                            twoFingerMove[0] = 0f
                            if (!navModeHolder.value) userPan.value()
                        }
                        if ((navModeHolder.value || navFreeHolder.value) && !scaling[0] && !shoving[0]) {
                            overviewLive[0] = false
                            navPanned.value()
                            navUserZoom[0] = Double.NaN
                            zoomOverride.value(false)
                        }
                    }
                    override fun onMoveEnd(detector: MoveGestureDetector) { twoFingerMove[0] = 0f }
                })
                // Turning the map by hand is taking the camera: the browse follow lets go (it would
                // ease the bearing straight back). The two-finger wait above no longer does it.
                val turnEnded = booleanArrayOf(false)
                map.addOnRotateListener(object : MapLibreMap.OnRotateListener {
                    override fun onRotateBegin(detector: org.maplibre.android.gestures.RotateGestureDetector) {
                        if (!navModeHolder.value) userPan.value()
                    }
                    override fun onRotate(detector: org.maplibre.android.gestures.RotateGestureDetector) {}
                    // Checked once the camera rests (the idle listener below), because the
                    // turn's fling runs on after this call.
                    override fun onRotateEnd(detector: org.maplibre.android.gestures.RotateGestureDetector) {
                        turnEnded[0] = !navModeHolder.value
                    }
                })
                // Pinch zoom and one-finger zoom: set up with the touch listener (MapZoomGestures, or
                // MapLibre's own with "Smooth zoom" off).
                // Two-finger TILT (shove). Without this the nav ticker kept writing its own tilt
                // every frame and the gesture jittered and lost (user 2026-07-15). The shove flag
                // makes the ticker step aside like a pinch, and the resulting tilt sticks as an
                // override the same way a pinch zoom does. Cleared when nav ends.
                map.addOnShoveListener(object : MapLibreMap.OnShoveListener {
                    override fun onShoveBegin(detector: ShoveGestureDetector) {
                        shoving[0] = true
                        if (!navModeHolder.value) {
                            // The compass is the way back to flat, so it shows while a tilt is held.
                            map.uiSettings.setCompassFadeFacingNorth(false)
                            browseZoomGoal[0] = Double.NaN
                            // Cancel an owned locate flight before handing the camera to the fingers.
                            map.cancelTransitions()
                            browseUserTilt[0] = map.cameraPosition.tilt
                        }
                    }
                    override fun onShove(detector: ShoveGestureDetector) {
                        if (navModeHolder.value) {
                            navUserTilt[0] = map.cameraPosition.tilt
                            zoomOverride.value(true)
                        } else {
                            browseUserTilt[0] = map.cameraPosition.tilt
                        }
                    }
                    override fun onShoveEnd(detector: ShoveGestureDetector) {
                        if (navModeHolder.value) {
                            navUserTilt[0] = map.cameraPosition.tilt
                            zoomOverride.value(true)
                        } else {
                            // A few degrees is a pinch's wobble, not a chosen angle: back to automatic.
                            val t = map.cameraPosition.tilt
                            browseUserTilt[0] = if (t < BROWSE_TILT_KEEP_MIN_DEG) Double.NaN else t
                            if (browseUserTilt[0].isNaN()) map.uiSettings.setCompassFadeFacingNorth(true)
                        }
                        shoving[0] = false
                    }
                })
                // The MS building-footprint overlay gate (SPEC 6.4). Layers are born HIDDEN; this
                // decides when they may show: grid-sample OSM building coverage and reveal MS only
                // where OSM is genuinely sparse (the overlay's whole point), keep it hidden where OSM
                // covers the view (it would be occluded overdraw + offset outlines peeking through).
                // Asked by camera idle (the view moved), render idle (marks the verdict dirty first
                // when tiles landed: OSM tiles that land after the camera stops can change it), the
                // drive's timer and its own deferred retry. Each probe is a synchronous main-thread to render-thread
                // round trip and these events can fire every frame, so events only ask; OverlayGate
                // decides when a run of probes may start, and stops one whose probes wait long.
                // Self-reference holder so a time-blocked call can schedule a deferred retry of the
                // gate itself (a val lambda can't name itself).
                val idleEvents = intArrayOf(0) // camera-idle callbacks, counted for the VelaFps line
                val idleWork = arrayOfNulls<() -> Unit>(1)
                val idleTrail = arrayOfNulls<Runnable>(1)
                val idleWorkAt = longArrayOf(0L)
                val ovlGateRef = arrayOfNulls<() -> Unit>(1)
                val ovlRetryPending = booleanArrayOf(false)
                val runOvlGate = {
                    runCatching {
                        val zoomNow = map.cameraPosition.zoom
                        val style = map.style
                        // Buildings + the overlay only draw at z16+ (Google-like close zoom). Below
                        // that the query can't change anything - bail before any probing.
                        val navNow = navModeHolder.value
                        if (style == null || zoomNow < 16.0) {
                            if (ovlGateKey[0] != "off") { overlayState.value("none"); ovlGateKey[0] = "off" }
                            return@runCatching
                        }
                        // No overlay layers on this style: nothing to judge until the layer effect
                        // adds some, which clears the key. Saves listing every layer per frame.
                        if (ovlGateKey[0] == "none") return@runCatching
                        if (ovlGate.running) return@runCatching // a run is in flight
                        // Nothing of the map can be seen (MapHidden): nobody sees what a probe would
                        // decide, and the tickers write again when it shows.
                        if (MapHidden.now) return@runCatching
                        // The render thread owes a frame (a map just shown again, a slow phone): a
                        // probe would wait for it. The camera's next idle asks again.
                        if (OverlayGate.renderBehind(android.os.SystemClock.uptimeMillis(), lastCameraMoveMs[0], lastMapFrameMs[0])) return@runCatching
                        // In a drive, only while the camera follows the car: a detached camera is
                        // the user's pan, and hiding is always safe at once; the drive's timer
                        // probes again once the camera is back on the car.
                        if (navNow && !navFollowingHolder.value) return@runCatching
                        val c = map.cameraPosition.target
                        val key = if (c == null) "?" else "${(c.latitude * 200).toInt()}/${(c.longitude * 200).toInt()}/${if (navNow) "nav" else zoomNow.toInt().toString()}"
                        val now = android.os.SystemClock.elapsedRealtime()
                        val sinceMove = android.os.SystemClock.uptimeMillis() - lastCameraMoveMs[0]
                        val wait = ovlGate.decide(now, key, ovlGateKey[0], ovlDirty[0], navNow, sinceMove)
                        if (wait == OverlayGate.SKIP) return@runCatching
                        if (wait > 0) {
                            // Don't just drop a time-blocked call: on a fully idle map there may be
                            // NO later event to retry it, and an uncommitted verdict then sticks
                            // forever. One deferred retry keeps the bound and the evaluation.
                            if (!ovlRetryPending[0]) {
                                ovlRetryPending[0] = true
                                mv.postDelayed({
                                    ovlRetryPending[0] = false
                                    ovlGateRef[0]?.invoke()
                                }, wait + 50)
                            }
                            return@runCatching
                        }
                        // Ids, not the layer objects: the probe below runs over the next dozen
                        // frames, and a style swap in between leaves objects of a style that is gone.
                        val ovl = style.layers.filter { it.id.startsWith("vela-ovl-") }.map { it.id }
                        if (ovl.isEmpty()) {
                            overlayState.value("none"); ovlGateKey[0] = "none"
                            return@runCatching
                        }
                        ovlGateKey[0] = key
                        ovlDirty[0] = false
                        ovlGate.started(now)
                        val slowMs = app.vela.ui.AppTune.value("overlayProbeSlowMs", OverlayGate.SLOW_PROBE_MS.toDouble()).coerceIn(5.0, 2000.0).toLong()
                        // Grid-sample OSM building COVERAGE (area), not feature count: OSM tiles
                        // merge dense blocks into a few giant polygons (Manhattan read as "2
                        // features = sparse"), but a merged blob still covers every probe point
                        // beneath it. 12 points is plenty for a hide/show verdict, and each probe is
                        // a blocking IPC, so fewer is a feature. The flat `building` fill renders
                        // z16-24 and is toggle-independent (building-3d can be switched off by the
                        // 3D setting / nav / satellite), so it carries the signal.
                        // ONE POINT PER FRAME: run back to back, the 12 probes were the single
                        // largest main-thread stall of a drive (4a: 45-193 ms, each followed by a
                        // 50-150 ms frame). Spread over 12 animation frames each probe is one short
                        // wait (a few ms) and the verdict lands 200 ms later, which nothing waits for.
                        val dm = context.resources.displayMetrics
                        val w = dm.widthPixels.toFloat(); val h = dm.heightPixels.toFloat()
                        val cols = 3; val rows = 4; val r = 6f
                        val points = ArrayList<FloatArray>(cols * rows)
                        for (ix in 1..cols) for (iy in 1..rows) points += floatArrayOf(w * ix / (cols + 1), h * iy / (rows + 1))
                        val hits = intArrayOf(0); val idx = intArrayOf(0)
                        val step = object : Runnable {
                            override fun run() {
                                if (OverlayGate.renderBehind(android.os.SystemClock.uptimeMillis(), lastCameraMoveMs[0], lastMapFrameMs[0])) {
                                    // Fell behind since the run began: stop before waiting on it.
                                    ovlGate.busy(android.os.SystemClock.elapsedRealtime()); ovlGateKey[0] = ""
                                    android.util.Log.d("VelaOverlay", "render thread behind: run stopped")
                                    return
                                }
                                var waited = 0L
                                val ok = runCatching {
                                    if (map.style?.isFullyLoaded != true) return@runCatching false
                                    if (MapHidden.now) return@runCatching false // hidden since the run began
                                    val px = points[idx[0]][0]; val py = points[idx[0]][1]
                                    val q0 = android.os.SystemClock.uptimeMillis()
                                    if (map.queryRenderedFeatures(RectF(px - r, py - r, px + r, py + r), "building", "building-3d").isNotEmpty()) hits[0]++
                                    waited = android.os.SystemClock.uptimeMillis() - q0
                                    ovlProbeStat[0]++; ovlProbeStat[1] += waited; if (waited > ovlProbeStat[2]) ovlProbeStat[2] = waited
                                    idx[0]++
                                    true
                                }.getOrDefault(false)
                                val t = android.os.SystemClock.elapsedRealtime()
                                if (!ok) { ovlGate.ended(t); ovlGateKey[0] = ""; return } // style gone or map hidden: re-evaluate later
                                if (!ovlGate.probed(t, waited, slowMs)) {
                                    // The render thread is busy (a map shown again, a hot phone): no
                                    // verdict, and the next run waits OverlayGate.BUSY_GAP_MS.
                                    ovlGateKey[0] = ""
                                    MapPerf.slowPass("building overlay probe", waited)
                                    android.util.Log.d("VelaOverlay", "probe waited $waited ms: run stopped")
                                    return
                                }
                                if (idx[0] < points.size) { mv.postOnAnimation(this); return }
                                ovlGate.ended(t)
                                val cover = hits[0].toFloat() / points.size
                                val osmDense = cover >= app.vela.ui.AppTune.value("overlayCoverFrac", OSM_COVER_FRAC.toDouble()).toFloat()
                                val want = if (osmDense) Property.NONE else Property.VISIBLE
                                if (want == Property.VISIBLE && !ovlRenderSettled[0] && !navNow) {
                                    // Never REVEAL off a possibly-empty render: a "sparse" verdict before the
                                    // OSM tiles finish is indistinguishable from a real gap, and acting on it
                                    // is the NYC arrival flash (MS paints for ~3s, then gets yanked). Hiding
                                    // is always safe immediately; revealing waits for a finished render.
                                    // Un-commit the verdict so the next eligible ask re-evaluates; the key
                                    // stays, so a moving camera asks at OverlayGate's moving pace.
                                    ovlDirty[0] = true
                                } else {
                                    val now = map.style
                                    if (now == null || now !== style || !now.isFullyLoaded) { ovlGateKey[0] = ""; return } // another style: ask again on it
                                    runCatching { fadeOverlay(now, ovl, osmDense, mv) { map.style } }
                                    overlayState.value(if (osmDense) "hidden" else "drawing")
                                }
                                android.util.Log.d("VelaOverlay", "osmCover=${"%.2f".format(cover)} (${hits[0]}/${points.size}) dense=$osmDense settled=${ovlRenderSettled[0]} z=${"%.1f".format(zoomNow)}")
                            }
                        }
                        mv.postOnAnimation(step)
                    }
                    Unit
                }
                ovlGateRef[0] = runOvlGate
                ovlGateHook[0] = runOvlGate
                // The camera came to rest. A named function, so a key move (MapKeys), whose native
                // scrollBy / setZoom / setFocalBearing never report idle, runs the same work.
                fun onCameraRest() {
                    idleEvents[0]++
                    zoomSettling[0] = false
                    // Bike-share twins in the open places tiles that loaded with this view: at most
                    // every 3 s, or at once on a new whole zoom (new tiles).
                    if (bikeStationsNow.value.isNotEmpty()) {
                        val z = map.cameraPosition.zoom.toInt()
                        if (z != lastBikeTwinZoom || android.os.SystemClock.uptimeMillis() - lastBikeTwinPassMs > 3_000) {
                            lastBikeTwinZoom = z
                            map.style?.let { st -> runCatching { hideBikeTwins(st, bikeStationsNow.value) } }
                        }
                    }
                    // "Keep north up": whatever turned the map (a restored camera, an animation that
                    // carried a bearing), it goes back to north once the camera rests. A following
                    // drive camera is left to its ticker, which eases to north itself.
                    if (northLockHolder.value && !(navModeHolder.value && navFollowingHolder.value) &&
                        bearingOffNorth(map.cameraPosition.bearing) > NORTH_LOCK_SLACK_DEG
                    ) {
                        runCatching { map.animateCamera(CameraUpdateFactory.bearingTo(0.0), 180) }
                    }
                    // A turn that comes to rest within a few degrees of north was a pinch's wobble:
                    // back to north, as a slight tilt is dropped. A pinch can turn the map, and
                    // without this a sloppy one left it 5 degrees off for good.
                    if (turnEnded[0]) {
                        turnEnded[0] = false
                        val b = map.cameraPosition.bearing.mod(360.0)
                        val off = minOf(b, 360.0 - b)
                        if (!navModeHolder.value && off > 0.05 && off <= BROWSE_TURN_KEEP_MIN_DEG) {
                            runCatching { map.animateCamera(CameraUpdateFactory.bearingTo(0.0), 180) }
                        }
                    }
                    if (gestureMove[0] || keyMove[0]) {
                        gestureMove[0] = false
                        keyMove[0] = false
                        resultCam.movedByHand()
                        map.cameraPosition.target?.let { t ->
                            cameraIdle.value(LatLng(t.latitude, t.longitude))
                        }
                    }
                    // MapLibre reports idle after EVERY moveCamera, so while a ticker follows the
                    // car this listener runs every frame (VelaFps idle=60, 4a 2026-10-02). The work
                    // below (the view model's viewport pass reads region files on the main thread,
                    // the overlay gate lists every layer) runs at most once per IDLE_WORK_GAP_MS
                    // while the camera keeps moving, and once IDLE_WORK_TRAIL_MS after it stops.
                    idleTrail[0]?.let { mv.removeCallbacks(it) }
                    val sinceWork = android.os.SystemClock.elapsedRealtime() - idleWorkAt[0]
                    if (sinceWork < IDLE_WORK_GAP_MS) {
                        val trail = Runnable { idleTrail[0] = null; idleWork[0]?.invoke() }
                        idleTrail[0] = trail
                        mv.postDelayed(trail, IDLE_WORK_TRAIL_MS)
                        return
                    }
                    idleWork[0]?.invoke()
                }
                map.addOnCameraIdleListener { onCameraRest() }
                dpadHolder.value?.onMoveEnd = { onCameraRest() }
                idleWork[0] = {
                    idleWorkAt[0] = android.os.SystemClock.elapsedRealtime()
                    // Keep the VM's "area you're viewing" current so the offline
                    // download can be triggered from Settings, not a map FAB.
                    val b = map.projection.visibleRegion.latLngBounds
                    // A filter change re-lays out every basemap tile, and in a drive the view
                    // reaches the box's edge every few hundred meters. The box waits for the car
                    // to be slow: nobody reads house numbers at speed, and the relayout is a
                    // dropped frame under a moving map. A drive with no route whose map follows
                    // the car is a drive too.
                    val driving = navModeHolder.value || driveFollowingHolder.value
                    if (!(driving && (mySpeedHolder.value ?: 0f) > HOUSE_NUMBER_NAV_MAX_MPS)) restrictHouseNumbers(map, b, houseNumberBox)
                    viewport.value(
                        b.latitudeSouth, b.longitudeWest, b.latitudeNorth, b.longitudeEast,
                        map.cameraPosition.zoom,
                    )
                    // The point at the middle of the screen, for "Where the map opens". The box
                    // above is off-center on a tilted map and the camera target under a sheet.
                    runCatching { map.projection.fromScreenLocation(android.graphics.PointF(map.width / 2f, map.height / 2f)) }.getOrNull()?.let { c ->
                        app.vela.ui.StartCamera.of(c.latitude, c.longitude, map.cameraPosition.zoom)?.let { app.vela.ui.StartView.live = it }
                    }
                    runOvlGate()
                    // Idle building warm-up: schedule after a beat of stillness; any camera move
                    // cancels it (the move-started listener below).
                    warmPending[0]?.let { warmHandler.removeCallbacks(it) }
                    val warmRun = Runnable {
                        val (overlays, naving) = warmCtx.value
                        val z = map.cameraPosition.zoom
                        val t = map.cameraPosition.target
                        if (naving || overlays.isEmpty() || t == null || z < 13.5 || z >= 15.9) return@Runnable
                        // One warm per ~2 km bucket so sitting still doesn't re-render, and a
                        // revisit later in the session is already cached anyway.
                        val bucket = (Math.round(t.latitude / 0.02) shl 20) xor Math.round(t.longitude / 0.02)
                        if (!warmDoneBuckets.add(bucket)) return@Runnable
                        val sources = ArrayList<String>()
                        val layers = ArrayList<String>()
                        overlays.forEachIndexed { i, uri ->
                            // A streamed archive through Vela's reader, as on the map (overlaySource); one whose
                            // header is not in memory yet is left out of this warm-up.
                            val src = if (app.vela.offline.StreamedPmtiles.serves(uri)) app.vela.offline.StreamedPmtiles.sourceJson(uri) ?: return@forEachIndexed
                            else "{\"type\":\"vector\",\"url\":\"$uri\"}"
                            sources += "\"warm$i\":$src"
                            layers += "{\"id\":\"warm$i\",\"type\":\"fill\",\"source\":\"warm$i\",\"source-layer\":\"building\",\"paint\":{\"fill-color\":\"#000000\"}}"
                        }
                        if (sources.isEmpty()) return@Runnable
                        val styleJson = "{\"version\":8,\"sources\":{${sources.joinToString(",")}},\"layers\":[${layers.joinToString(",")}]}"
                        runCatching {
                            warmSnapshotter[0]?.cancel()
                            val snap = org.maplibre.android.snapshotter.MapSnapshotter(
                                context,
                                org.maplibre.android.snapshotter.MapSnapshotter.Options(768, 768)
                                    .withStyleJson(styleJson)
                                    .withCameraPosition(
                                        org.maplibre.android.camera.CameraPosition.Builder()
                                            .target(t).zoom(16.2).build(),
                                    ),
                            )
                            warmSnapshotter[0] = snap
                            android.util.Log.d("VelaWarm", "warming buildings z16 at bucket=$bucket overlays=${overlays.size}")
                            snap.start(
                                { warmSnapshotter[0] = null; android.util.Log.d("VelaWarm", "warm done") },
                                { warmSnapshotter[0] = null; android.util.Log.d("VelaWarm", "warm failed: $it") },
                            )
                        }
                    }
                    warmPending[0] = warmRun
                    warmHandler.postDelayed(warmRun, 2500)
                    Unit
                }
                // A finished render means tiles may have arrived after the camera stopped - the
                // verdict could be stale. ONLY mark dirty here (never probe): this event can fire
                // per frame, and probing from it is what froze the P4a. The next camera-idle tick
                // (also ~constant) runs the gate once the time floor allows. renderSettled arms the
                // gate's REVEAL path - before the first finished render a "sparse" verdict is just
                // unloaded tiles, and revealing on it is the arrival flash.
                // FRAME PROBE (2026-09-18). gfxinfo counts the Compose chrome and is blind to the
                // map, which draws on its own GL thread in a SurfaceView, so a pan that stutters
                // visibly can report zero janky frames. MapLibre's own end-of-frame callback is the
                // real signal. Off unless asked for, and asked for WITHOUT touching the user's
                // settings: `adb shell setprop debug.vela.fps true` (same escape hatch as
                // debug.vela.lowram), then read logcat VelaFps.
                val fpsProbeOn = runCatching {
                    @Suppress("PrivateApi")
                    val m = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
                    (m.invoke(null, "debug.vela.fps") as? String).orEmpty()
                }.getOrDefault("") == "true"
                // Always on, a counter per frame: the trip recorder's map frame rate (MapPerf).
                mv.addOnDidFinishRenderingFrameListener { fully, _, _ ->
                    lastMapFrameMs[0] = android.os.SystemClock.uptimeMillis()
                    ovlGate.frame(fully)
                    MapPerf.mapFrame(fully)
                }
                MapLayerDump.arm(map) // adb only: the live layer stack under VelaLayers
                if (fpsProbeOn) {
                    var frames = 0
                    var since = android.os.SystemClock.elapsedRealtime()
                    var zLo = 99.0; var zHi = 0.0; var b0 = Double.NaN; var b1 = Double.NaN
                    // A count per second hides what the eye sees: 55 frames with three 100 ms holes
                    // reads "55 fps" and looks like stutter. So the gaps are logged too.
                    var lastFrame = 0L; var worst = 0L; var over33 = 0; var over50 = 0
                    mv.addOnDidFinishRenderingFrameListener { _, _, _ ->
                        frames++
                        // The first frame after the map showed again (MapHidden): how long it lagged.
                        if (shownAgainMs[0] != 0L) {
                            android.util.Log.d("VelaFps", "shown again: first frame after ${android.os.SystemClock.elapsedRealtime() - shownAgainMs[0]} ms")
                            shownAgainMs[0] = 0L
                        }
                        android.os.SystemClock.elapsedRealtime().let { t ->
                            if (lastFrame != 0L) { val g = t - lastFrame; if (g > worst) worst = g; if (g > 33) over33++; if (g > 50) over50++ }
                            lastFrame = t
                        }
                        mapRef?.cameraPosition?.let { cp ->
                            zLo = minOf(zLo, cp.zoom); zHi = maxOf(zHi, cp.zoom)
                            if (b0.isNaN()) b0 = cp.bearing
                            b1 = cp.bearing
                        }
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - since >= 1000) {
                            // Zoom range and bearing change in the second: a dip that lines up with a
                            // whole-level zoom crossing or a turn reads straight off the log.
                            // With "Zoom to the next turn" on, where the next maneuver sits on screen against
                            // the turn card's bottom edge (window px), to check the framing on a drive.
                            // Beside it the row the framing model predicts for the same camera (pred), the
                            // edge the framer adopted (top), the arrow's pad and the ground distance, so a
                            // miss can be laid at the model or at its inputs.
                            val turn = NavTurnTarget.point?.let { t ->
                                mapRef?.let { m ->
                                    val cp = m.cameraPosition
                                    val dens = context.resources.displayMetrics.density.toDouble()
                                    val from = navPuck.drawn
                                    val dist = from?.distanceTo(t) ?: Double.NaN
                                    val arrowY = m.height * (1 + navPuck.framer.pad) / 2
                                    val pred = if (from == null) Double.NaN else arrowY - NavFraming.screenUp(dist / NavFraming.metersPerDp(cp.zoom, from.lat), cp.tilt, m.height / dens) * dens
                                    val sp = m.projection.toScreenLocation(org.maplibre.android.geometry.LatLng(t.lat, t.lng))
                                    " turnX=%.0f turnY=%.0f pred=%.0f card=%d top=%.0f tilt=%.1f dist=%.0f pad=%.3f hdg=%.0f slide=%.0f,%.0f".format(
                                        sp.x, sp.y, pred,
                                        NavChromeEdges.bannerBottomPx, navPuck.framer.chromeTopPx, cp.tilt, dist, navPuck.framer.pad, navPuck.displayBearing,
                                        navPuck.framer.slideX, navPuck.framer.slideY,
                                    )
                                }
                            } ?: ""
                            android.util.Log.d("VelaFps", "${frames * 1000L / (now - since)} fps (${frames} frames) z=%.2f-%.2f brg %.0f>%.0f idle=%d worst=%dms slow33=%d slow50=%d ovl=%d/%dms/%dms".format(zLo, zHi, b0, b1, idleEvents[0], worst, over33, over50, ovlProbeStat[0], ovlProbeStat[1], ovlProbeStat[2]) + turn)
                            ovlProbeStat.fill(0L)
                            worst = 0; over33 = 0; over50 = 0
                            idleEvents[0] = 0
                            frames = 0
                            since = now
                            zLo = 99.0; zHi = 0.0; b0 = Double.NaN
                        }
                    }
                    // LAYER BISECT (2026-09-23), same opt-in as the probe: `adb shell setprop
                    // debug.vela.hide "<tokens>"` hides every layer whose id starts with a token, or
                    // whose TYPE is named as `type:symbol` / `type:fill-extrusion` / `type:line` ...;
                    // an empty value restores them. Polled every 2 s; restores on change.
                    val bisectHandler = android.os.Handler(android.os.Looper.getMainLooper())
                    val hidden = mutableListOf<String>()
                    var lastSpec = ""
                    var lastCam = ""
                    val spinRate = doubleArrayOf(0.0)
                    val poll = object : Runnable {
                        override fun run() {
                            val spec = runCatching {
                                @Suppress("PrivateApi")
                                val m = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
                                (m.invoke(null, "debug.vela.hide") as? String).orEmpty().trim()
                            }.getOrDefault("")
                            // `debug.vela.cam "<tilt>,<zoom>"` eases the camera there once per change:
                            // adb has no two-finger gesture, and tilt-dependent drawing needs checking.
                            val cam = runCatching {
                                @Suppress("PrivateApi")
                                val m = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
                                (m.invoke(null, "debug.vela.cam") as? String).orEmpty().trim()
                            }.getOrDefault("")
                            // `debug.vela.spin <degrees per second>` turns the map steadily, the way a
                            // finger does: rotation is what re-places every label, and adb cannot do it.
                            val spin = runCatching {
                                @Suppress("PrivateApi")
                                val m = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
                                (m.invoke(null, "debug.vela.spin") as? String).orEmpty().trim()
                            }.getOrNull().orEmpty()
                            // "w70" is a hand's pattern, timed here so every run is the same: a one
                            // second stroke at 70 degrees a second, a 1.5 s rest, the other way, a rest.
                            // Toggling a plain rate from adb put the strokes wherever the shell landed
                            // them, and identical settings then measured 50 and 55 fps.
                            val strokes = spin.startsWith("w")
                            val spinDeg = spin.removePrefix("w").toDoubleOrNull() ?: 0.0
                            val spinKey = if (strokes) -spinDeg - 100_000.0 else spinDeg
                            if (spinKey != spinRate[0]) {
                                spinRate[0] = spinKey
                                if (spinDeg != 0.0) bisectHandler.post(object : Runnable {
                                    val began = android.os.SystemClock.elapsedRealtime()
                                    var last = began
                                    override fun run() {
                                        if (spinRate[0] != spinKey) return
                                        val now = android.os.SystemClock.elapsedRealtime()
                                        val rate = if (!strokes) spinDeg else when (((now - began) % 5_000L)) {
                                            in 0L until 1_000L -> spinDeg
                                            in 2_500L until 3_500L -> -spinDeg
                                            else -> 0.0
                                        }
                                        if (rate != 0.0 && !northLockHolder.value) runCatching { map.moveCamera(CameraUpdateFactory.bearingTo((map.cameraPosition.bearing + rate * (now - last) / 1000.0).mod(360.0))) }
                                        last = now
                                        bisectHandler.postDelayed(this, 16)
                                    }
                                })
                            }
                            if (cam != lastCam) {
                                lastCam = cam
                                val p = cam.split(',').mapNotNull { it.trim().toDoubleOrNull() }
                                if (p.isNotEmpty()) runCatching {
                                    val cur = map.cameraPosition
                                    map.animateCamera(CameraUpdateFactory.newCameraPosition(
                                        CameraPosition.Builder(cur).tilt(p[0]).zoom(p.getOrNull(1) ?: cur.zoom).build()), 1200)
                                }
                            }
                            val st = map.style
                            // Re-scanned every poll while a spec is set, so layers added later (nav adds its
                            // own at Start) are hidden too; a strip test must stay a strip.
                            if ((spec != lastSpec || spec.isNotEmpty()) && st != null && st.isFullyLoaded) {
                                if (spec != lastSpec) {
                                    hidden.forEach { id -> st.getLayer(id)?.setProperties(PropertyFactory.visibility(Property.VISIBLE)) }
                                    hidden.clear()
                                }
                                val before = hidden.size
                                val tokens = spec.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
                                if (tokens.isNotEmpty()) for (layer in st.layers) {
                                    val type = when (layer) {
                                        is SymbolLayer -> "symbol"; is FillExtrusionLayer -> "fill-extrusion"; is FillLayer -> "fill"
                                        is LineLayer -> "line"; is CircleLayer -> "circle"; is RasterLayer -> "raster"; else -> "other"
                                    }
                                    val hit = tokens.any { t -> if (t.startsWith("type:")) t.removePrefix("type:") == type else layer.id.startsWith(t) }
                                    if (hit && layer.visibility.value != Property.NONE) {
                                        layer.setProperties(PropertyFactory.visibility(Property.NONE)); hidden += layer.id
                                    }
                                }
                                if (spec != lastSpec || hidden.size != before) android.util.Log.d("VelaFps", "hide '$spec': ${hidden.size} layers")
                                lastSpec = spec
                            }
                            bisectHandler.postDelayed(this, if (spec.isNotEmpty()) 250 else 2000)
                        }
                    }
                    bisectHandler.postDelayed(poll, 2000)
                }
                mv.addOnDidBecomeIdleListener {
                    // First finished render = the GL surface survived init: clear the crash
                    // sentinel and decay the counter (texture_render itself is untouched, so an
                    // engaged fallback keeps carrying the device on future launches).
                    val prefs = context.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
                    if (prefs.getBoolean("map_init_inflight", false)) {
                        prefs.edit().putBoolean("map_init_inflight", false).putInt("map_init_crashes", 0).apply()
                    }
                    ovlRenderSettled[0] = true
                    // Only tiles that landed can change the verdict of a view. The puck alone redraws
                    // a still map every frame, and each redraw ends in this event.
                    if (ovlGate.tilesLanded()) ovlDirty[0] = true
                    runOvlGate()
                    osmFillPending[0]?.let { osmFillHandler.removeCallbacks(it) }
                    val fill = Runnable { osmFillPending[0] = null; map.getStyle()?.let { st -> if (st.isFullyLoaded) osmFillIn(map, st) } }
                    osmFillPending[0] = fill
                    osmFillHandler.postDelayed(fill, 500)
                }
                map.addOnCameraMoveListener {
                    lastCameraMoveMs[0] = android.os.SystemClock.uptimeMillis()
                    ovlRenderSettled[0] = false
                    val tiltNow = map.cameraPosition.tilt
                    if (!tilted3d.value && tiltNow >= B3D_TILT_ON) tilted3d.value = true
                    else if (tilted3d.value && tiltNow < B3D_TILT_OFF) tilted3d.value = false
                    warmPending[0]?.let { warmHandler.removeCallbacks(it); warmPending[0] = null }
                    warmSnapshotter[0]?.cancel(); warmSnapshotter[0] = null
                }
                // Feed the on-screen scale bar: meters-per-pixel at the center
                // latitude (varies with zoom AND latitude on a Mercator map).
                val reportScale = {
                    map.cameraPosition.target?.let { t ->
                        val mpp = map.projection.getMetersPerPixelAtLatitude(t.latitude)
                        mPerPxHolder[0] = mpp
                        // This fires on EVERY camera-change frame. Only push to compose state when the
                        // value moved enough to change the drawn bar (>1%): an unconditional write
                        // recomposed the scale bar per pan frame for invisible sub-percent latitude
                        // drift — wasted main-thread work right when a slow phone can least afford it.
                        if (lastScaleReport[0] <= 0.0 ||
                            kotlin.math.abs(mpp - lastScaleReport[0]) > lastScaleReport[0] * 0.01
                        ) {
                            lastScaleReport[0] = mpp
                            scaleChanged.value(mpp)
                        }
                    }
                    Unit
                }
                // Native camera transitions, including double-tap and button zooms, do not all
                // reach MapLibreMap's move listener. The MapView callback covers them per frame.
                mv.addOnCameraIsChangingListener { reportScale() }
                map.addOnCameraMoveListener {
                    // Keep the walk/bike dot spacing constant WHILE zooming, not just at idle —
                    // gated to ~0.2-zoom steps so it's a handful of cheap regens per zoom doubling.
                    if (dashDotPoly.isNotEmpty() &&
                        kotlin.math.abs(map.cameraPosition.zoom - dashDotZoom) > 0.2
                    ) {
                        map.getStyle { st -> regenRouteDots(map, st, dashDotPoly) }
                    }
                }
                // Double-tap zoom is a Java animator that issues an unanimated native setZoom
                // each frame. Those changes end with animated=false, not onCameraIsChanging.
                mv.addOnCameraDidChangeListener { reportScale() }
                reportScale()
                // Press-and-hold anywhere → drop a pin and reverse-geocode it.
                map.addOnMapLongClickListener { p ->
                    longPress.value(LatLng(p.latitude, p.longitude))
                    true
                }
                // D-pad control seam (docs/dpad.md): key-driven pan/zoom/select reuses the
                // SAME tap resolution, long-press, gesture-flag and nav-zoom-override paths
                // the touch listeners use, so behavior is identical either way in.
                dpadHolder.value?.let { c ->
                    c.mapView = mv
                    c.map = map
                    app.vela.ui.MapKeys.controller = c // the map keys (issue #694)
                    c.onTap = { handleTap(it) }
                    c.onLongPress = { pt -> longPress.value(LatLng(pt.latitude, pt.longitude)) }
                    c.markPan = {
                        keyMove[0] = true
                        // As a finger pan does: the results sheet drops out of the way, which is
                        // also what lets "Search this area" show.
                        if (!navModeHolder.value) userPan.value()
                        if (navModeHolder.value || navFreeHolder.value) {
                            overviewLive[0] = false
                            navPanned.value()
                            navUserZoom[0] = Double.NaN
                            zoomOverride.value(false)
                        }
                    }
                    // A key turn reports what a finger turn does (the rotate listener above).
                    c.markRotate = {
                        if (!navModeHolder.value) userPan.value()
                        resultCam.movedByHand() // the turn's own rest is not marked as a key move
                        turnEnded[0] = !navModeHolder.value
                    }
                    c.markZoom = { z ->
                        if (navModeHolder.value) {
                            navUserZoom[0] = z
                            zoomOverride.value(true)
                        } else keyMove[0] = true
                    }
                }
                // The built-in compass reorients to north on tap, which the nav follow overrides a
                // frame later - useless mid-drive. Route the tap through the app instead (nav
                // toggles heading-up/north-up with it, user 2026-07-15); unconsumed taps get the
                // stock reorient animation.
                runCatching {
                    // An `is` TYPE check, never a class-NAME match: R8 renames MapLibre's
                    // CompassView in release builds, so simpleName == "CompassView" silently
                    // found nothing and the toggle was dead in every release APK (caught by
                    // the 2026-07-15 simulated-drive smoke test).
                    fun findCompass(v: android.view.View): android.view.View? {
                        if (v is org.maplibre.android.maps.widgets.CompassView) return v
                        if (v is android.view.ViewGroup) {
                            for (i in 0 until v.childCount) findCompass(v.getChildAt(i))?.let { return it }
                        }
                        return null
                    }
                    findCompass(mapView)?.setOnClickListener {
                        if (!onCompassTapHolder.value()) {
                            // North up and flat, and the kept tilt is let go (Google's compass does both).
                            browseUserTilt[0] = Double.NaN
                            map.uiSettings.setCompassFadeFacingNorth(true)
                            map.animateCamera(CameraUpdateFactory.newCameraPosition(
                                CameraPosition.Builder(map.cameraPosition).bearing(0.0).tilt(0.0).build()), 300)
                        }
                    }
                }
                mapRef = map
            }
        }
        val map = mapRef ?: return@AndroidView
        // Keep the compass clear of the status bar (insets are ready post-layout). Its center sits
        // MAP_BUTTON_CENTER_DP from the edge like the other map buttons (#778), in a drive too:
        // the compass view is 48 dp whatever image it shows (the 56 dp drive image is scaled into
        // it), so both margins are measured from the stock image, never from the drive's.
        if (compassStock[0] == null) compassStock[0] = map.uiSettings.compassImage
        val browseRight = with(density) { MAP_BUTTON_CENTER_DP.roundToPx() } - (compassStock[0]?.intrinsicWidth ?: 0) / 2
        val browseStep = if (compassBesideZoom) with(density) { COMPASS_BESIDE_ZOOM_DP.roundToPx() } else 0
        map.uiSettings.setCompassMargins(0, compassTopPx, (if (navMode) compassRightPx else browseRight.coerceAtLeast(0) + browseStep) + sideNavRightPx, 0)
        // In a drive the compass wears the nav buttons' dress; browsing keeps the map's own.
        val wantNavCompass = navMode
        if (compassIsNav[0] != wantNavCompass) {
            compassIsNav[0] = wantNavCompass
            runCatching {
                if (wantNavCompass) map.uiSettings.setCompassImage(android.graphics.drawable.BitmapDrawable(context.resources, navCompassBitmap(context.resources.displayMetrics.density)))
                else compassStock[0]?.let { map.uiSettings.setCompassImage(it) }
            }
        }
        // Picture-in-picture (2026-09-13): no compass in a mini map (it sat on the road in the
        // window's corner), and NO GESTURES: the system's own tap/double-tap on the PiP window
        // reached the map as a gesture, which dropped the follow camera, so the restored app
        // came back detached and needed a Re-center every time (user report).
        val pipNow = app.vela.ui.PipMode.active.value
        map.uiSettings.isCompassEnabled = !pipNow
        map.uiSettings.setAllGesturesEnabled(!pipNow)
        // ("All" turns tilt and rotation back on, and this block runs on every update: the
        // settings come last.)
        if (!tiltGestures) map.uiSettings.isTiltGesturesEnabled = false
        if (northLock) map.uiSettings.isRotateGesturesEnabled = false
        // Browse keeps Google's fade-when-north; NAV shows the compass the whole drive - a
        // stationary route start is often still north-up, which faded it out right when the
        // user looked for it (user 2026-07-14; Google pins it during nav too). With "Keep north
        // up" the drive compass has nothing to switch, so it fades at north like the browse one.
        map.uiSettings.setCompassFadeFacingNorth((!navMode || northLock) && browseUserTilt[0].isNaN())

        // Fraction of the route already driven (for the traversed-gray gradient) —
        // 0 unless we're navigating and on the line.
        // Hold the last fraction while the puck is re-engaging: a route swap (the heal that follows
        // a degraded re-check, a reroute) drops `engaged` for a moment, and falling to 0 redrew the
        // WHOLE line as un-driven for a frame or two - the periodic blue flash (user 2026-09-17).
        // A fraction may only be held for the SAME line: a reroute builds a fresh route from where
        // we are, where 0 is the truth, and inheriting the old fraction would gray most of it out.
        val progressKey = routePolyline.lastOrNull()?.let { "${routePolyline.size}:${it.lat},${it.lng}" }
        if (progressKey != lastProgressKey) {
            lastProgressKey = progressKey
            lastRouteProgress[0] = 0f
        }
        val liveProgress = when {
            // Split the traversed-gray at the puck's DRAWN position (progressM — exactly where
            // the arrow is rendered), not the target it's easing toward (targetM). Using targetM
            // left the gray/color boundary a few meters off the arrow, so the transition peeked
            // out instead of sitting under the puck ("gradient not completely under the arrow").
            navMode && navPuck.engaged && routeCum.isNotEmpty() && routeCum.last() > 0.0 ->
                (navPuck.progressM / routeCum.last()).toFloat().coerceIn(0f, 1f)
            navMode && myLocation != null && routePolyline.size >= 2 ->
                maxOf(progressAlong(routePolyline, myLocation), lastRouteProgress[0])
            else -> null
        }
        // Paused or off the route the cut holds where the drive left it (drivenFraction).
        val routeProgress = drivenFraction(navMode, navFreeDrawn, liveProgress, lastRouteProgress[0])
            .also { lastRouteProgress[0] = it }
        // Nav puck map-matching, OsmAnd-style (modeled on its RoutingHelper): snap the fix
        // onto the route for a steady on-road puck + heading, but once engaged ONLY ever search
        // a bounded look-ahead FORWARD of our current progress — never behind, never the whole
        // route — so the camera can't be yanked onto a parallel or earlier leg where the route
        // runs near itself (the "pans to a random spot along the route" bug). Off-route / not
        // navigating → raw.
        val snap = if (navMode && myLocation != null && routePolyline.size >= 2) {
            if (navPuck.engaged) {
                // Bounded forward look-ahead, scaled with speed so a multi-second GPS gap still
                // catches up; a small back-tolerance absorbs standstill jitter. Strictly ahead,
                // so a self-approaching route can't pull us onto the other pass. The perpendicular
                // tolerance also scales with speed (22 m parked → ~35 m at highway speed): OSRM
                // geometry can sit half a road-width off the driven lane on wide/divided roads,
                // and at 70 mph a run of misses froze the puck mid-drive for 6-8 s ("glitching
                // out"). The heading gate is SKIPPED when stopped — myBearing holds its pre-stop
                // value through a light, and a stale bearing vetoing valid snaps right after a
                // turn was another way the puck wedged.
                // Size the look-ahead from the speed AT the last accepted fix, not the live
                // (decaying) model — during a 5-8 s outage the decay would otherwise SHRINK the
                // window exactly when the resume fix needs it big, costing a disengage cycle.
                val aheadSpeed = maxOf(navPuck.speed, navPuck.speedAtAccept)
                val ahead = (aheadSpeed * 8.0).coerceIn(150.0, 600.0)
                // Mode-aware tolerance (user 2026-09-12: "gets me unstuck slower than Google on
                // foot"). A car sits a lane off the centerline at speed, so it keeps 22 m plus
                // speed; a walker or cyclist is where the fix says, within its accuracy, so 8 m
                // plus a share of the reported accuracy, capped at 16 m: cutting a corner over a
                // crosswalk frees the arrow within a fix or two instead of dragging it along the
                // route. The heading gate needs a real course: GPS bearing is noise at walking
                // pace, so below 2.5 m/s off-road it is not consulted.
                snapToRouteWindowed(
                    myLocation,
                    if (navPuck.kalman.speed < (if (navDriveMode) 1.0 else 2.5)) null else myBearing,
                    routePolyline, routeCum, navPuck.targetM - 25.0, navPuck.targetM + ahead,
                    maxM = puckSnapTolerance(navDriveMode, aheadSpeed, myAccuracyM),
                )
            } else {
                // Not yet engaged (nav start, or the ticker just re-keyed on a reroute): one
                // global acquisition to find where we are on this route, then forward-only.
                snapToRouteWindowed(myLocation, myBearing, routePolyline, routeCum, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY)
            }
        } else null
        val displayLoc = snap?.first ?: myLocation
        // Browse cone points the device-facing compass (sensor) when we have it — a stopped
        // phone has no GPS course, so this is the only honest "which way am I facing". Nav is
        // unaffected: there `snap.second` (the road heading) wins, and off-route falls to myBearing.
        // Off-route/no-course fallback while NAVIGATING: use the engaged puck's own route-derived
        // heading (the ticker seeds displayBearing from the road segment) so the ARROW still renders.
        // This is the replay fix: recorded traces often carry no per-fix bearing (no doppler at low
        // speed / older devices), so `myBearing` is null and, with no snap, displayBearing went null —
        // which hid the arrow and left only the dot. The puck always has a route bearing when engaged.
        val displayBearing = snap?.second ?: (if (!navMode) compassHeading else null) ?: myBearing
            ?: (if (navMode && navPuck.engaged) navPuck.displayBearing.takeIf { !it.isNaN() } else null)
        // While the free-drive ticker owns the source, hand applyData the SMOOTHED beam so a
        // compass-driven recomposition can't repaint the raw (jittery) angle between frames.
        val meBearing = if (!navMode && driveFollowing && !browseBeam[0].isNaN()) browseBeam[0] else displayBearing
        // Same guard for the POSITION (user drive 2026-07-14: camera smooth, dot jolting once a
        // second): the ticker draws the puck at the EASED follow point, but each fix's
        // recomposition ran this paint with the RAW fix - the dot teleported forward and the
        // ticker's next frame pulled it back. Paint the eased point while the ticker owns it.
        // Following, the ticker owns the dot: a recomposition repaints where it last drew it.
        val mePaint = if (!navMode && driveFollowing && !browseDot[0].isNaN()) LatLng(browseDot[0], browseDot[1]) else displayLoc
        // Feed this fix to the puck motion model (the frame ticker above does the gliding).
        // Gated on the fix being NEW (identity — the ViewModel makes a fresh LatLng per fix and
        // recompositions re-pass the same instance): this block runs in a recomposing scope, and
        // kalman.update / the position-filter step / targetAtMs=now / missCount++ are NOT
        // idempotent — an
        // unrelated recomposition (stale-flag flip, mute toggle) would re-inject a stale GPS
        // speed at high gain (undoing the accelerometer's braking) and re-open the blind
        // reckoning window; the miss branch would count phantom misses toward disengage.
        val newFix = navReengage.intValue >= 0 && myLocation != null && myLocation !== navPuck.lastFixLoc
        if (navMode && newFix && snap != null) {
            navPuck.lastFixLoc = myLocation
            // A fix lands about 150 ms after the GPS measured it (FixAge). Carried forward at its
            // own speed, it says where the car is now; taken as is, the puck drew the car that
            // far back. The `fixLead` dial at 0 turns this off.
            val fixAgeMs = FixAge.ageMs(myLocation)
            val leadM = if (fixAgeMs > 0L && app.vela.ui.AppTune.value("fixLead", 1.0) >= 0.5)
                (mySpeedRaw?.toDouble() ?: navPuck.kalman.speed).coerceIn(0.0, 70.0) * fixAgeMs / 1000.0 else 0.0
            val m = snap.third + leadM
            val now = android.os.SystemClock.elapsedRealtime()
            var accepted = false
            var reanchor = false // a genuine discontinuity — reseed the filter rather than average it in
            if (!navPuck.engaged) {
                navPuck.progressM = m; navPuck.targetM = m; navPuck.engaged = true
                navPuck.smoothWin = Double.NaN // re-seed the boxcar window from the first real speed
                navPuck.fwdRejects = 0
                navPuck.holdReckon = false
                navPuck.headingMisses = 0
                reanchor = true
                accepted = true
            } else {
                // Monotonic forward only: ease in a plausible advance (speed × elapsed × 2.5 +
                // 60 m absorbs a real GPS gap), reject anything else and let dead reckoning hold.
                // Elapsed measured in TRACE time (replays deliver fixes speedup× faster than the
                // wall clock but the ground covered per fix is a full trace-second of travel).
                val dtFix = ((now - navPuck.targetAtMs) / 1000.0 * speedupHolder.value.toDouble().coerceAtLeast(1.0))
                    .coerceIn(0.0, 10.0)
                val maxStep = navPuck.speed.coerceAtLeast(1.0) * dtFix * 2.5 + 60.0
                val fwd = m - navPuck.targetM
                when {
                    // Parked-jitter gate: at ~zero modeled speed a small forward hop is GPS
                    // noise, not travel — don't ratchet targetM. The old code accepted EVERY
                    // forward wobble at a red light, so the puck crept ahead, and on pull-away
                    // the real position sat BEHIND the crept target → every fix rejected as
                    // backward → the puck froze until the car re-drove the phantom meters
                    // ("progression halts as if I'm not moving"). Thresholds sized for the
                    // slowest real traveler: a stroll is ~0.9-1.4 m/s (must flow fix-by-fix),
                    // parked doppler noise reads < ~0.4; queue-creep below even that still gets
                    // in once it accumulates past the 8 m noise floor.
                    // The fix's own Doppler speed counts too (PULL_AWAY_MPS): pulling away, the
                    // model still reads 0 from the stop, and the first moving fix was held as jitter.
                    fwd in 0.0..maxStep && (navPuck.kalman.speed > 0.5 || fwd > 8.0 || (mySpeedRaw ?: 0f) > PULL_AWAY_MPS) -> {
                        navPuck.targetM = m
                        accepted = true
                    }
                    // An over-cap forward jump that PERSISTS is the new reality (a long fix gap
                    // at speed) — accept on the 2nd consecutive one instead of deadlocking:
                    // maxStep is computed from the (near-zero, post-stop) modeled speed, so a
                    // genuine catch-up could exceed it every time while snaps kept succeeding,
                    // freezing targetM for 10+ s mid-drive.
                    fwd > maxStep -> {
                        navPuck.fwdRejects += 1
                        if (navPuck.fwdRejects >= 2) {
                            navPuck.targetM = m
                            // A persistent over-cap jump is a genuine discontinuity (a long fix
                            // gap at speed), not noise to be averaged down — snap the position
                            // filter to it, or the bounded correction would spend many seconds
                            // walking the puck across a gap it should simply be on the far side of.
                            reanchor = true
                            accepted = true
                        }
                    }
                    // Backward / parked-gated: hold — dead reckoning + monotonic draw cover it.
                    // ALSO break the over-cap streak: fwdRejects means CONSECUTIVE over-cap
                    // fixes; without this reset, two isolated multipath spikes minutes apart at
                    // a red light (hundreds of gated jitter fixes in between) would count as
                    // "persistent" and drive the puck ~100 m through the light.
                    else -> navPuck.fwdRejects = 0
                }
                if (accepted) navPuck.fwdRejects = 0
                // Stopped past the car. The arrow only ever moves forward, and dead reckoning through
                // a stop carries it on after the car has halted: a mock turn from a stop left it 4 to
                // 6 m past the car, where it then waited for the car to drive up to it. After
                // STOP_SETTLE_AFTER_MS at a standstill, when the median of the last three fixes is
                // more than STOP_SETTLE_MIN_M (or 0.6 of their accuracy) behind the arrow, it glides
                // back onto them. The `stopSettle` dial at 0 turns it off.
                // The fix's own Doppler speed says it first; the model takes seconds to decay to it.
                val stoppedNow = (mySpeedRaw?.toDouble() ?: navPuck.kalman.speed) < STOP_SETTLE_MPS
                if (!stoppedNow) { navPuck.stoppedSinceMs = 0L; navPuck.stopFixN = 0; navPuck.settleToM = Double.NaN }
                else {
                    if (navPuck.stoppedSinceMs == 0L) navPuck.stoppedSinceMs = now
                    navPuck.stopFixM[navPuck.stopFixN % 3] = m
                    navPuck.stopFixN += 1
                    if (navPuck.stopFixN >= 3 && navPuck.settleToM.isNaN() && now - navPuck.stoppedSinceMs >= STOP_SETTLE_AFTER_MS &&
                        app.vela.ui.AppTune.value("stopSettle", 1.0) >= 0.5
                    ) {
                        val med = navPuck.stopFixM.sorted()[1]
                        val gap = navPuck.progressM - med
                        if (gap > maxOf(app.vela.ui.AppTune.value("stopSettleMin", STOP_SETTLE_MIN_M).coerceIn(1.0, 20.0), 0.6 * (myAccuracyM ?: 5f))) {
                            navPuck.settleToM = med
                            navPuck.targetM = med
                            navPuck.along.reseed(med, myAccuracyM)
                        }
                    }
                }
            }
            navPuck.missCount = 0
            navPuck.headingMisses = 0
            if (accepted) {
                navPuck.holdReckon = false
                navPuck.targetAtMs = now // anchor for dead reckoning
                // (a REJECTED fix must NOT re-open the blind window: at a standstill that
                // re-armed the creep every second; the old anchor stays until a fix is accepted)
                // ALONG-ROUTE POSITION FILTER, measurement step (issue #251). `targetM` above is
                // still the raw accepted fix — the plausibility gate and the snap window are built
                // on it and keep their hard-won behavior. What the puck DRAWS now comes from
                // `alongM`, which takes this fix as a measurement weighted by the fix's own
                // reported accuracy against the estimate's grown variance. A clean 4 m fix pulls
                // most of the way; a 25 m urban-canyon one barely moves it, which is exactly the
                // fix that used to throw the puck a car-length down the road and back.
                if (reanchor) navPuck.along.reseed(m, myAccuracyM)
                else navPuck.along.update(m, myAccuracyM)
            }
            // The fix's OWN (spike-filtered) measurement is the Kalman MEASUREMENT; the
            // accelerometer steers between fixes (predict step in the frame ticker). Feeding the
            // held state speed here — the old code — re-injected the stale braking speed at
            // near-unity gain through every stop: the stuck-mph/creeping-puck bug. A doppler-less
            // fix simply doesn't measure (predict + decay carry the model).
            mySpeedRaw?.let { v ->
                // Braking, from two fixes in a row: the speed each one measured over the time
                // between them. Between fixes the arrow advances at the modeled speed, and the
                // accelerometer that slows it can read nothing useful (a phone loose in a
                // cupholder, on a desk in the rig): a 2.5 m/s2 stop left the arrow 5.6 m past the
                // car, and then it slid back. The model now slows at whichever is harder.
                val dtV = (now - navPuck.lastFixVAtMs) / 1000.0
                val trend = if (!navPuck.lastFixV.isNaN() && dtV in BRAKE_MIN_GAP_S..BRAKE_MAX_GAP_S) (v - navPuck.lastFixV) / dtV else 0.0
                navPuck.gpsBrake = if (trend <= -BRAKE_MIN_MPS2 && v < app.vela.ui.AppTune.value("gpsBrakeBelow", BRAKE_BELOW_MPS.toDouble()).coerceIn(0.0, 40.0) && app.vela.ui.AppTune.value("gpsBrake", 1.0) >= 0.5)
                    trend.coerceAtLeast(-BRAKE_MAX_MPS2) else 0.0
                navPuck.lastFixV = v.toDouble()
                navPuck.lastFixVAtMs = now
                navPuck.kalman.update(v.toDouble())
            }
            navPuck.speed = navPuck.kalman.speed
            // The fix's own course, for the gyroscope arrow's finish out of a turn (GyroHeading).
            if (myBearing != null && mySpeedRaw != null) {
                navPuck.fixCourse = myBearing.toDouble(); navPuck.fixCourseV = mySpeedRaw.toDouble()
                navPuck.fixCourseAtMs = now - fixAgeMs
            }
            app.vela.diag.NavTrace.fix(now, m, navPuck.speed, fixAgeMs, accepted)
            if (accepted) navPuck.speedAtAccept = navPuck.speed
        } else if (navMode && newFix && navPuck.engaged) {
            navPuck.lastFixLoc = myLocation
            // Nothing ahead on the route within tolerance: a GPS spike, or we've drifted off it.
            // HOLD — stay engaged so the ticker keeps dead-reckoning forward along the route —
            // rather than the old global re-snap that teleported the camera onto a random leg.
            // Leave targetM / targetAtMs untouched so the dead-reckoning clock keeps running from
            // the last good fix. A short run of misses disengages to re-acquire (3, not the old 6
            // — at 1 Hz that's still 3 s of frozen puck, and NavEngine's off-route detection
            // (45 m × 4 hits) drives the actual reroute in the meantime).
            navPuck.missCount += 1
            // WHICH kind of miss? Re-run the snap without the heading gate: if the fix is within
            // reach of the line but its course is 55°+ against it while moving, the driver has
            // turned off the route. That is not a spike to dead-reckon through: the arrow
            // used to glide straight on along the old line for 3 s and then freeze at the
            // corner while the car was already down the side street (real drive 2026-09-07,
            // "kept going on the correct route for too long"). Freeze the reckoning now and
            // drop to the raw fix on the 2nd such miss; a distance miss keeps the 3-miss
            // tolerance a canopy spike needs.
            val missSpeed = maxOf(navPuck.speed, navPuck.speedAtAccept)
            val nearLine = if (myLocation != null && myBearing != null && navPuck.kalman.speed >= (if (navDriveMode) 2.0 else 2.5)) {
                snapToRouteWindowed(
                    myLocation, null, routePolyline, routeCum,
                    navPuck.targetM - 25.0, navPuck.targetM + (missSpeed * 8.0).coerceIn(150.0, 600.0),
                    maxM = puckSnapTolerance(navDriveMode, missSpeed, myAccuracyM),
                )
            } else null
            val headingMiss = nearLine != null
            if (headingMiss) {
                navPuck.headingMisses += 1
                navPuck.holdReckon = true
                // Already a lane and more off the line while heading away (issue #745, a video:
                // the arrow turned with the route for five seconds while the car went straight
                // past the junction at 48 km/h): the driver is past the turn, not rounding a
                // corner the projection has yet to catch up with, where the car stays within a
                // lane of the line. Drop to the raw fix on this miss, not the second.
                // At least the fix's own accuracy: under city noise a corner's lagging projection
                // puts an on-route fix a lane off for a tick, and the arrow would jump to it.
                if (myLocation != null && myLocation.distanceTo(nearLine.first) >= maxOf(PUCK_LEAVE_NOW_M, (myAccuracyM ?: 0f).toDouble())) navPuck.engaged = false
            } else {
                navPuck.headingMisses = 0
            }
            if (navPuck.missCount >= 3 || navPuck.headingMisses >= 2) navPuck.engaged = false
            navPuck.raw = myLocation
            navPuck.rawBearing = myBearing
        } else if (!navMode || !navPuck.engaged) {
            navPuck.engaged = false
            navPuck.raw = myLocation
            navPuck.rawBearing = myBearing
        }
        // Palette in the key so a Settings color-set switch reloads the style, same as a theme flip.
        // The navigation icon does not: its image is swapped in place (below, at the overlay).
        // The offline basemap rides the key: entering or leaving an installed region reloads the
        // style with its tile source pointed at the local archive (or back at OpenFreeMap), and so
        // does the streamed map going offline (fonts and sprite from files, SPEC 7.5).
        val styleKey = "$styleUri|dark=$darkTheme|amoled=$amoled|pal=${app.vela.ui.MapColors.current()}|sat=$satelliteOn|hn=${app.vela.ui.HouseNumbers.level.value}|names=${app.vela.ui.MapNames.mode.value}|base=${basemapArchive ?: ""}"
        if (appliedStyleKey != styleKey) {
            appliedStyleKey = styleKey
            // An installed offline basemap, or the streamed map held offline, wins over every style
            // source: the remote Liberty URL cannot load with no signal, and the rewrite needs the
            // JSON in hand anyway. The MapFonts patch (Roboto glyphs) is used when it exists, else
            // the bundled Liberty asset.
            val look = app.vela.ui.MapLook.style.value
            val offline = basemapArchive?.let {
                // The chosen look's patched cache; a look never cached yet falls back to the
                // bundled Liberty asset, the one style that is always on the phone.
                val patched = MapFonts.effective(look.uri)
                val fromPatch = if (patched.startsWith("file://")) runCatching { java.io.File(patched.removePrefix("file://")).readText() }.getOrNull() else null
                MapFonts.offlineStyle(look, fromPatch) {
                    runCatching { context.assets.open("styles/liberty-roboto.json").bufferedReader().use { r -> r.readText() } }.getOrNull()
                }
            }
            // The Liberty-only passes follow the style that loads, not the look alone: offline,
            // the Liberty asset stands in for a look with no cache and is painted as the Vela look.
            val painted = offline?.painted ?: look.painted
            val builder = if (offline != null) {
                Style.Builder().fromJson(withLocalBasemap(context, offline.json, basemapArchive))
            } else if (styleUri.startsWith("asset://")) {
                // Bundled style JSON (Liberty re-pointed at Roboto glyphs). Its
                // tile/sprite/glyph URLs are absolute, so it still loads keyless.
                val json = context.assets.open(styleUri.removePrefix("asset://"))
                    .bufferedReader().use { it.readText() }
                Style.Builder().fromJson(withLocalBasemap(context, json, basemapArchive))
            } else if (styleUri.startsWith("file://")) {
                // MapFonts' patched Liberty (live style re-pointed at the Roboto
                // glyph host). Read + fromJson rather than trusting native file://
                // handling; a vanished/empty file falls back to the plain URL.
                val f = java.io.File(styleUri.removePrefix("file://"))
                val json = runCatching { f.readText() }.getOrNull()
                if (json.isNullOrBlank()) Style.Builder().fromUri(look.uri)
                else Style.Builder().fromJson(withLocalBasemap(context, json, basemapArchive))
            } else {
                Style.Builder().fromUri(styleUri)
            }
            // The moment setStyle is called the OLD Style object is dead: any access (even
            // .layers) throws "Calling getLayers when a newer style is loading". The manual
            // light/dark flip crashed exactly here - the overlay effects are keyed on darkTheme
            // too, so they re-ran in the load window against the stale reference. Null the ref
            // FIRST so every effect bails until the new style lands in the callback.
            styleRef = null
            map.setStyle(builder) { style ->
                styleRef = style
                if (app.vela.offline.BasemapPick.mounts(basemapArchive)) {
                    // The local source goes in AFTER the style has loaded and the layers using it
                    // are re-attached, the order the places archives use; a source declared in the
                    // JSON or handed to Style.Builder never got past the z0 tile (device 2026-09-14).
                    // Several downloaded regions on screen come joined through the file-tile hook (#902).
                    val joined = app.vela.offline.BasemapPick.joinedParts(basemapArchive)
                    runCatching {
                        style.addSource(
                            if (joined == null) VectorSource(LOCAL_BASEMAP_SRC, basemapArchive)
                            else VectorSource(LOCAL_BASEMAP_SRC, org.maplibre.android.style.sources.TileSet("2.2.0", joined.first).apply {
                                minZoom = 0f; maxZoom = joined.second.toFloat()
                            }),
                        )
                    }
                        .onFailure { android.util.Log.w("VelaBasemap", "local source add failed", it) }
                    runCatching {
                        style.layers.forEachIndexed { i, l ->
                            if (l.id in localBasemapLayerIds) { style.removeLayer(l); style.addLayerAt(l, i) }
                        }
                    }.onFailure { android.util.Log.w("VelaBasemap", "re-attach failed", it) }
                }
                ensureLayers(style, painted)
                lastAppliedMarkers = null // fresh style = empty sources; force applyData to repopulate
                lastOsmPoiVis = null; lastOsmParkVis = null; lastPreviewTransitHidden = null
                lastPoiFuelOnly = null
                lastNavLabelKey = null
                lastControlsVis = null
                parkingApplied = false
                lastAppliedSavedPins = null
                lastAppliedAmbient = null
                lastAppliedControls = null
                lastAppliedFlock = null
                lastAppliedSpeedCams = null
                lastAppliedWazePolice = null
                lastAppliedTransitStops = null
                lastTransitBusHidden = null
                lastOsmStationsKey = null
                origPoiTransitFilter = null
                lastAppliedRouteLine = null
                lastAppliedAlternates = null
                lastAppliedAltColor = null
                lastAppliedMe = null
                lastAppliedMeBearing = null
                lastAppliedPreview = null
                previewApplied = false
                lastRouteMode = -1
                lastBrowseGradKey = null
                lastMeLayerKey = null
                puckOverlayHidLayer[0] = false // fresh style re-created the symbol puck; the ticker re-hides it (puckOverlayOwnsArrow keeps applyData from showing it meanwhile)
                lastEnsureKey[0] = -1 // fresh style dropped the overlay layers - re-ensure on next pass
                lastGradM[0] = -1e9 // force the nav split to re-render on the fresh style
                splitReset[0] = true
                PoiIcons.satellite = satelliteOn
                PoiIcons.addTo(context, style)
                // The Vela look takes the palette; another OpenFreeMap look keeps its own and
                // takes only the look-independent passes.
                when {
                    !applyKeylessTheme -> tuneMapTiler(style, darkTheme)
                    painted -> applyMapTheme(StyleHost(style), darkTheme, amoled)
                    else -> applyLookTheme(StyleHost(style), darkTheme)
                }
                if (satelliteOn) applySatelliteLabels(style) else sinkWaterLabels(style)
                emphasizeShields(context, style)
                applyData(map, style, context, darkTheme, ambientCoversView, routePolyline, routeColor, routeDashed, routeTrafficSpans, alternates, altColor, markers, ambientPois, trafficControls, flockCameras, speedCameras, wazePolice, transitStops, mePaint, meBearing, myAccuracyM, locationStale, previewTarget, routeProgress, navMode, navDriveMode, driveLive, parkingSpot, savedPins, poisEnabled, svPose)
                ensureSatellite(style, satelliteOn)
                ensureNavRoadLabels(style, driveLive, darkTheme, context.resources.displayMetrics.density, navLabelExclude)
                // The traffic raster is Google's tile server; off entirely without Google, and
                // not during a drive: the route line carries the traffic, and in the tilted
                // drive view the raster's tiles load at a different zoom for every distance and
                // expire as you go, so the colored bands along a highway grew, shrank and
                // blinked (issue 733).
                ensureTraffic(style, trafficOn && !driveLive && !app.vela.ui.GoogleFree.on.value)
                ensureTransit(style, transitOn, accentMetro, accentTrains)
                ensureTopography(style, topographyOn)
            }
        } else {
            styleRef?.let {
                applyData(map, it, context, darkTheme, ambientCoversView, routePolyline, routeColor, routeDashed, routeTrafficSpans, alternates, altColor, markers, ambientPois, trafficControls, flockCameras, speedCameras, wazePolice, transitStops, mePaint, meBearing, myAccuracyM, locationStale, previewTarget, routeProgress, navMode, navDriveMode, driveLive, parkingSpot, savedPins, poisEnabled, svPose)
                // AUDIT FIX 3e (2026-07-15): the ensure* helpers are idempotent but each call
                // probes the style over JNI (getLayer/getSource) - per recomposition, that's
                // four probe sets during every camera flight for nothing. They only need to run
                // when their toggle actually flips; the style-reload branch above still calls
                // them unconditionally on a fresh style.
                val ensureKey = (if (satelliteOn) 1 else 0) or (if (trafficOn) 2 else 0) or
                    (if (transitOn) 4 else 0) or (if (topographyOn) 8 else 0) or
                    (if (driveLive) 16 else 0) or (if (darkTheme) 32 else 0) or
                    (if (accentMetro) 64 else 0) or (if (accentTrains) 128 else 0)
                if (ensureKey != lastEnsureKey[0]) {
                    lastEnsureKey[0] = ensureKey
                    ensureNavRoadLabels(it, driveLive, darkTheme, context.resources.displayMetrics.density, navLabelExclude)
                    ensureSatellite(it, satelliteOn)
                    ensureTraffic(it, trafficOn && !driveLive && !app.vela.ui.GoogleFree.on.value)
                    ensureTransit(it, transitOn, accentMetro, accentTrains)
                    ensureTopography(it, topographyOn)
                }
            }
        }

        if (previewTarget == null) lastPreviewTarget = null
        // Street View open: ease the map under the half-screen viewer to the pano, and again on
        // each walk (position change) - NOT per yaw frame; the cone rotation is data-driven.
        // Top padding shifts the optical center into the visible strip below the pane, so the
        // pose puck sits CENTERD in the mini-map (a plain center puts it under/behind the pane).
        if (svPose != null) {
            val pos = svPose[0] to svPose[1]
            if (pos != lastSvPos) {
                if (lastSvPos == null) map.setPadding(0, svTopInsetPx, 0, 0)
                lastSvPos = pos
                flightDepth[0]++
                map.animateCamera(
                    CameraUpdateFactory.newLatLngZoom(MLLatLng(svPose[0], svPose[1]), 17.5),
                    600,
                    flightCb(),
                )
            }
        } else if (lastSvPos != null) {
            lastSvPos = null
            map.setPadding(cameraLeftInsetPx, 0, 0, cameraBottomInsetPx) // hand padding back to the sheet logic
        }
        // Shift the map's optical center up by the bottom-sheet height so the
        // focused pin sits in the *visible* strip above the place sheet instead of
        // being hidden behind it. Padding is the map's single source of truth, so
        // every camera move below respects it. Reset to 0 when no sheet is up.
        // Bottom (portrait sheet) and left (landscape side panel) fold into ONE key so a change
        // on either axis re-applies padding; appearance on either axis re-frames.
        val insetKey = cameraBottomInsetPx * 31 + cameraLeftInsetPx
        if (insetKey != lastInsetPx) {
            // Only re-frame when the sheet APPEARS or grows (lift the pin above it). When it
            // shrinks to 0 (sheet closed) we must NOT null lastCameraTarget — doing so let the
            // else-branch below re-center on the now-stale cameraTarget at a zoomed-out level,
            // yanking the map back to the tapped place and zooming out after you'd panned away.
            val grew = insetKey > lastInsetPx
            lastInsetPx = insetKey
            // While Street View owns the camera padding (top inset), don't clobber it here -
            // the SV close path restores the sheet padding itself.
            if (svPose == null) map.setPadding(cameraLeftInsetPx, 0, 0, cameraBottomInsetPx)
            // Not while a route is up: the route fit re-frames for the new inset itself, and a
            // nulled target made the NEXT frame fly to the selected place, canceling that fit
            // (the chooser's "Compare routes" swap landed zoomed in on the destination, 2026-09-17).
            if (grew && !(routePolyline.size >= 2 && !navMode) && transitFitCoords.size < 2) lastCameraTarget = null // re-frame the current target against the new inset
        }
        // While the results sheet is closed forget the last marker fit, so pulling the list back
        // up frames the cluster again even after a manual pan away - EXCEPT while a place sheet
        // is open (holdMarkerFit): closing a result back to the list must not re-frame the whole
        // cluster under the user (the "zooms me out when I exit the POI" report, 2026-07-18).
        if (!frameMarkers && !holdMarkerFit) lastFittedMarkersKey = null
        // A place opened from the results that closes back to them returns the camera to the view
        // they had, unless the map was moved by hand meanwhile (issue #1003).
        val resultsView = resultCam.pass(holdMarkerFit, markers) {
            val cp = map.cameraPosition
            cp.target?.let { t -> ResultCamera.View(t.latitude, t.longitude, cp.zoom, cp.bearing, cp.tilt) }
        }
        when {
            // A recenter TAP always wins — even if we're already on the target (the
            // `target != lastCameraTarget` guard below used to swallow it after a manual pan) or a
            // route/markers would otherwise hold the camera. Force a move to the user, once per tap.
            recenterTick != lastRecenterTick -> {
                lastRecenterTick = recenterTick
                val t = myLocation ?: cameraTarget
                if (t != null) {
                    lastCameraTarget = t
                    // A vague fix (approximate permission / weak network) zooms out to FIT the
                    // accuracy circle: at street zoom a 2 km halo covers the whole screen as an
                    // invisible uniform wash - the blob only reads when its edge is on screen.
                    val acc = myAccuracyM
                    val zoom = when {
                        acc != null && acc > 100f -> {
                            // MapLibre's zoom scale is DENSITY-INDEPENDENT (m per dp, 512-tile
                            // constant), not physical pixels. The first cut used physical px +
                            // the 256-tile constant and landed ~2.5 levels too CLOSE on a 2.75x
                            // phone - the 2 km circle overflowed the screen as the same invisible
                            // uniform wash the fit exists to avoid.
                            val density = mapView.resources.displayMetrics.density
                            val screenDp = (mapView.width / density).coerceAtLeast(1f)
                            val mpd = (acc.toDouble() * 2 / 0.7) / screenDp
                            (Math.log((78271.517 * Math.cos(Math.toRadians(t.lat))) / mpd) / Math.log(2.0)).coerceIn(3.0, 15.0)
                        }
                        cameraBottomInsetPx > 0 || cameraLeftInsetPx > 0 -> browseZoomFocus()
                        // 15.5 (~1000ft), matching the launch-center and search flies - the tap
                        // used to land at 15.0 while every other path used 15.5, so a follow-up
                        // camera move visibly changed zoom (part of the locate rubber-band).
                        // All three browse zooms are fleet-tunable through calibration.json
                        // ("browseZoom" / "browseZoomWide" / "browseZoomFocus").
                        else -> browseZoom()
                    }
                    if (driveFollowing && !navMode) {
                        // The free-drive ticker owns the camera and its per-frame moveCamera
                        // CANCELS an animateCamera mid-flight - the zoom landed wherever the
                        // animation was when interrupted, a different level every tap (user
                        // 2026-07-15: "doesn't bring me back to the standard zoom consistently").
                        // Hand the ticker a zoom GOAL instead; it eases position and zoom together.
                        browseZoomGoal[0] = zoom
                    } else {
                        flightDepth[0]++
                        map.animateCamera(CameraUpdateFactory.newLatLngZoom(MLLatLng(t.lat, t.lng), zoom), 500, flightCb())
                    }
                }
            }
            // Previewing a step takes over the camera (and holds, suppressing
            // nav-follow) so you can look ahead at where you'd turn.
            previewTarget != null -> {
                lastNavTarget = null // so nav-follow re-centers cleanly when the preview ends
                // The live overview refits every few seconds and took the camera straight back.
                overviewLive[0] = false
                if (previewTarget != lastPreviewTarget) {
                    lastPreviewTarget = previewTarget
                    // JUMP, don't fly (2026-07-21, real-drive "lag when swiping through turns"):
                    // animateCamera interpolates the camera THROUGH every intermediate viewport
                    // for the whole flight, and at nav zoom + tilt each of those frames loads and
                    // places tiles along the way - swiping several steps queued 700 ms flights
                    // and the map fell behind the finger on a mid-range phone. A straight
                    // moveCamera renders exactly ONE new viewport per swipe (Google's step
                    // preview jumps too). The tilt/bearing reset to a flat top-down preview
                    // rides the same single move.
                    map.moveCamera(
                        CameraUpdateFactory.newCameraPosition(
                            org.maplibre.android.camera.CameraPosition.Builder()
                                .target(MLLatLng(previewTarget.lat, previewTarget.lng))
                                .zoom(16.5)
                                .tilt(0.0)
                                .bearing(0.0)
                                .build(),
                        ),
                    )
                }
            }

            navMode && myLocation != null && navFollowing -> {
                // The per-frame follow-camera now runs in the motion ticker above (continuous
                // glide — that's what fixes the "stiff" throttled-ease feel). Here we only handle
                // the PRE-ENGAGE / off-route case (puck not snapped to the route yet): a throttled
                // eased re-point to the raw fix until the ticker takes over. Keeping this case
                // matched even when engaged stops a mid-nav reroute from falling through to the
                // fit-route case and zooming the whole route out.
                if (!navPuck.engaged) {
                    val loc = displayLoc ?: myLocation
                    // Off the line (riding to a track's start, before a reroute lands) the map turns
                    // with the course while moving; stopped or at walking pace, where GPS course is
                    // noise, it holds the last heading. Taking the last heading first froze the map
                    // on its starting bearing until the puck engaged.
                    val course = displayBearing?.takeIf { (mySpeed ?: 0f) >= PRE_ENGAGE_COURSE_MPS }
                    val brg = course ?: lastNavBearing ?: displayBearing ?: 0f
                    val moved = lastNavTarget?.let { it.distanceTo(loc) > 4.0 } ?: true
                    val turned = lastNavBearing?.let { kotlin.math.abs(((brg - it + 540f) % 360f) - 180f) > 2f } ?: true
                    if ((moved || turned) && !scaling[0] && !twoDown[0]) {
                        lastNavTarget = loc
                        lastNavBearing = brg
                        val rawSp = (mySpeed ?: 0f).coerceIn(0f, 30f)
                        navZoomSpeed[0] += (rawSp - navZoomSpeed[0]) * 0.3f
                        val speedZoom = NavFraming.zoom(18.5 - (navZoomSpeed[0] / 30f) * (18.5 - 15.8), navPuck.framer.zoomOffset) // even closer default (user 2026-07-15, was 18.0-15.5); speed still zooms out
                        // The same zoom to the next turn as the ticker's, so a reroute does not
                        // zoom in while the car is off the line and back out when it is on the new one.
                        val zoom = when {
                            !navUserZoom[0].isNaN() -> navUserZoom[0]
                            app.vela.ui.ZoomToTurn.on.value ->
                                NavFraming.withTurn(speedZoom, navPuck.framer.turnZoom(context, map.width.toInt(), map.height.toInt(), loc, if (navTiltCeiling[0].isNaN()) 55.0 else minOf(55.0, navTiltCeiling[0]), if (app.vela.ui.ZoomToTurn.turn.value) Double.NaN else brg.toDouble(), navNorthUpOn), NavFraming.turnFloor())
                            else -> speedZoom
                        }
                        val preTilt = NavFraming.tiltAt(zoom, 55.0) // flatter when that zoom is far out
                        val now = android.os.SystemClock.uptimeMillis()
                        if (navStartCutMs[0] == 0L) {
                            // Google's start: cut straight to the car at street zoom, flat, then
                            // tilt in slowly. Flying from the overview down to the nav zoom loaded
                            // and placed a fresh tile set at every zoom it passed through (4a: 6-10
                            // fps for three seconds); a cut loads one viewport, and the slow tilt
                            // lets the horizon's tiles arrive a few at a time.
                            navStartCutMs[0] = now
                            navStartTilting[0] = !navNorthUpOn
                            navTiltEase[0] = 0.0
                            cutReveal()
                            map.moveCamera(
                                CameraUpdateFactory.newCameraPosition(
                                    CameraPosition.Builder()
                                        .target(MLLatLng(loc.lat, loc.lng))
                                        .zoom(zoom)
                                        .tilt(0.0)
                                        .bearing(if (navNorthUpOn) 0.0 else brg.toDouble())
                                        .padding(navPuck.framer.padLeft(0.0), navPuck.framer.padTop(map.height * navPuck.framer.pad), navPuck.framer.padRight(0.0), navPuck.framer.padBottom(map.height * navPuck.framer.pad))
                                        .build(),
                                ),
                            )
                        } else {
                            preEngageAnimUntil[0] = now + 600 // the ticker's parked tilt waits for this flight
                            map.animateCamera(
                            CameraUpdateFactory.newCameraPosition(
                                CameraPosition.Builder()
                                    .target(MLLatLng(loc.lat, loc.lng))
                                    .zoom(zoom)
                                    // Still tilting in from the cut: the same ease the ticker runs.
                                    .tilt(if (navNorthUpOn) 0.0 else if (navStartTilting[0])
                                        preTilt * (1.0 - kotlin.math.exp(-(now - navStartCutMs[0]) / 1000.0 / NAV_START_TILT_TAU_S))
                                        else preTilt)
                                    .bearing(if (navNorthUpOn) 0.0 else brg.toDouble())
                                    // The north-up slide held where the drive left it (NavFramer.slideTarget).
                                    .padding(navPuck.framer.padLeft(0.0), navPuck.framer.padTop(map.height * navPuck.framer.pad), navPuck.framer.padRight(0.0), navPuck.framer.padBottom(map.height * navPuck.framer.pad))
                                    .build(),
                            ),
                            550,
                        )
                        }
                    }
                }
            }

            // Keyed on the insets too, not just the geometry: minimizing the chooser shrinks the
            // bottom inset, and re-running the fit then re-frames the route CLOSER over the freed
            // map (user 2026-07-14); the top-card measurement landing a frame late corrects the
            // same way instead of leaving a fit that ignored it.
            // AUDIT FIX 2 (2026-07-15): this branch stays MATCHED during nav but its body is a
            // no-op swallow - once the nav camera detached (Overview tap, a mid-drive pan), the
            // nav follow branch above stopped matching and evaluation fell through HERE, whose
            // key always mismatches in nav (the chooser insets are gone), so the next ~1 Hz
            // recomposition fired an uninvited 800 ms whole-route flight: mid-drive pans got
            // yanked to a route overview, reroutes-while-detached teleported the view, and the
            // Overview tap raced its own dedicated fit (two flights, loser canceled mid-air) -
            // the "intermittent" transition hitch. Matched-but-swallowed (not !navMode on the
            // condition) so the branches BELOW stay unreachable during nav, same pattern as the
            // nav follow branch's own pre-engage swallow.
            // A drive drawn free (paused, off its route) is a drive too: followed, the branch below
            // has it, and with the camera taken (a pan, the overview) nothing here may move it.
            routePolyline.size >= 2 && !(navFreeDrawn && driveFollowing) &&
                (navMode || navFreeDrawn || (routePolyline.hashCode() * 31 + cameraBottomInsetPx * 7 + cameraLeftInsetPx * 13 + cameraTopInsetPx) != lastFittedRouteKey) -> {
                if (!navMode && !navFreeDrawn) { // in-nav framing is owned by the follow ticker + navOverviewTick
                    lastFittedRouteKey = routePolyline.hashCode() * 31 + cameraBottomInsetPx * 7 + cameraLeftInsetPx * 13 + cameraTopInsetPx
                    val builder = MLLatLngBounds.Builder()
                    routePolyline.forEach { builder.include(MLLatLng(it.lat, it.lng)) }
                    // Reserve room at the bottom for the directions panel AND at the top for the
                    // endpoints card, so the route's start/end frame in the VISIBLE strip between
                    // them instead of hiding behind either (user 2026-07-14).
                    val fp = fitPaddingBeside(map.width.toInt(), map.height.toInt(), cameraLeftInsetPx, cameraTopInsetPx, cameraBottomInsetPx, 140, mapButtonsPx)
                    val bounds = builder.build()
                    // A continental trip fit zooms out until nothing has context; past ~12 degrees
                    // of span, frame the DESTINATION area instead - the end point is the part worth
                    // seeing (user 2026-07-14), and the route line still leads off-screen toward it.
                    val huge = bounds.latitudeSpan > 12.0 || bounds.longitudeSpan > 14.0
                    runCatching {
                        if (huge) {
                            val end = routePolyline.last()
                            flightDepth[0]++
                            map.animateCamera(
                                CameraUpdateFactory.newLatLngZoom(MLLatLng(end.lat, end.lng), 9.0), 800, flightCb(),
                            )
                            return@runCatching
                        }
                        flightDepth[0]++
                        map.animateCamera(
                            CameraUpdateFactory.newLatLngBounds(bounds, fp[0], fp[1], fp[2], fp[3]), 800, flightCb(),
                        )
                    }
                }
            }

            // Transit itinerary preview fit (issue #233): frame the expanded row's legs in the
            // visible strip between the endpoints card and the chooser, once per (itinerary,
            // insets) - the same grammar as the route fit above. routePolyline is empty in
            // transit mode, so the branches never compete.
            transitFitCoords.size >= 2 &&
                (transitFitCoords.hashCode() * 31 + cameraBottomInsetPx * 7 + cameraTopInsetPx) != lastFittedTransitKey -> {
                lastFittedTransitKey = transitFitCoords.hashCode() * 31 + cameraBottomInsetPx * 7 + cameraTopInsetPx
                val builder = MLLatLngBounds.Builder()
                transitFitCoords.forEach { builder.include(MLLatLng(it.lat, it.lng)) }
                val fp = fitPaddingBeside(map.width.toInt(), map.height.toInt(), cameraLeftInsetPx, cameraTopInsetPx, cameraBottomInsetPx, 140, mapButtonsPx)
                runCatching {
                    flightDepth[0]++
                    map.animateCamera(
                        CameraUpdateFactory.newLatLngBounds(builder.build(), fp[0], fp[1], fp[2], fp[3]), 800, flightCb(),
                    )
                }
            }

            resultsView != null && !navMode && svPose == null -> {
                // The results are framed already: the view they had is the one coming back.
                if (frameMarkers) lastFittedMarkersKey = markerFitKey(markers)
                flightDepth[0]++
                map.animateCamera(
                    CameraUpdateFactory.newCameraPosition(
                        CameraPosition.Builder(map.cameraPosition)
                            .target(MLLatLng(resultsView.lat, resultsView.lng))
                            .zoom(resultsView.zoom).bearing(resultsView.bearing).tilt(resultsView.tilt)
                            .build(),
                    ),
                    flightCb(),
                )
            }

            frameMarkers && markers.isNotEmpty() && markerFitKey(markers) != lastFittedMarkersKey -> {
                lastFittedMarkersKey = markerFitKey(markers)
                // Consume the pending camera target: the results-sheet inset growing nulls
                // lastCameraTarget (to re-frame a place against the sheet), and with it null the
                // else-branch below re-fires on the STALE center (the VM center only updates on
                // user gestures) — one recomposition after this frame it yanked the camera back
                // to wherever you were before the search (device-seen 2026-07-09).
                lastCameraTarget = cameraTarget
                // HOLD THE VIEW when the user searched from a close zoom and enough hits landed in
                // it (user 2026-09-15: zoomed in to a few blocks, "food" flew the map out to frame
                // every hit; Google keeps the view and lets the list carry the rest). The strip
                // above the results sheet is the visible part, so hits under the sheet do not count.
                val holdView = run {
                    val vr = runCatching { map.projection.visibleRegion.latLngBounds }.getOrNull() ?: return@run false
                    val spanM = app.vela.core.model.LatLng(vr.latitudeSouth, vr.longitudeWest)
                        .distanceTo(app.vela.core.model.LatLng(vr.latitudeNorth, vr.longitudeWest))
                    if (spanM > HOLD_VIEW_SPAN_M) return@run false
                    val visibleBottom = map.height - cameraBottomInsetPx
                    val inside = markers.count { m ->
                        val pt = map.projection.toScreenLocation(MLLatLng(m.location.lat, m.location.lng))
                        pt.x >= 0f && pt.x <= map.width && pt.y >= 0f && pt.y <= visibleBottom
                    }
                    inside >= minOf(holdViewMinHits, markers.size)
                }
                val lead = markers.firstOrNull()
                if (!holdView && lead?.areaZoom != null) {
                    // A country, a state, a city or a postal code leads the results (issue #752):
                    // framed at its own zoom. The cluster fit below put a country at street level
                    // in its middle, with the hotels Google pads the list with.
                    flightDepth[0]++
                    map.animateCamera(CameraUpdateFactory.newLatLngZoom(MLLatLng(lead.location.lat, lead.location.lng), lead.areaZoom), 700, flightCb())
                } else if (!holdView) {
                // Frame the result CLUSTER, not every last pin: a single stray hit hundreds of
                // miles away (Google pads sparse local searches with far matches) used to zoom
                // the camera out to a continental view.
                // A SEARCH frames its leading results, not all sixty (2026-10-04): the list leads
                // with what is near you, and framing every hit in the metro flew the map out until
                // the near ones were dots ("it gave me options quite far away"). It frames them
                // around the area searched (ResultsFit.search); a list by its own middle.
                val pts = markers.take(fitLeadCount.coerceAtLeast(1)).map { it.location }
                val vr = if (fitLeadCount == Int.MAX_VALUE) null else runCatching { map.projection.visibleRegion.latLngBounds }.getOrNull()
                val cluster = if (vr == null) ResultsFit.list(pts)
                else ResultsFit.search(pts, myLocation, vr.latitudeSouth, vr.longitudeWest, vr.latitudeNorth, vr.longitudeEast)
                if (cluster.size == 1) {
                    flightDepth[0]++
                    map.animateCamera(
                        CameraUpdateFactory.newLatLngZoom(
                            MLLatLng(cluster[0].lat, cluster[0].lng), 15.0,
                        ),
                        flightCb(),
                    )
                } else {
                    val builder = MLLatLngBounds.Builder()
                    cluster.forEach { builder.include(MLLatLng(it.lat, it.lng)) }
                    // Keep the cluster above the results sheet (peek covers the bottom half).
                    val fp = fitPaddingBeside(map.width.toInt(), map.height.toInt(), cameraLeftInsetPx, 0, cameraBottomInsetPx, 160, mapButtonsPx)
                    runCatching {
                        flightDepth[0]++
                        map.animateCamera(CameraUpdateFactory.newLatLngBounds(builder.build(), fp[0], fp[1], fp[2], fp[3]), 700, flightCb())
                    }
                }
                }
            }

            // Free-drive follow owns the camera from the per-frame ticker above; swallow the
            // generic recenter-on-fix below so a new GPS fix (which changes myLocation every
            // second) doesn't fire an animateCamera that fights the smooth glide.
            !navMode && driveFollowing && myLocation != null -> {
                lastCameraTarget = myLocation // keep the else-branch baseline current for when follow ends
            }

            else -> {
                // The live fix is only a fallback target on an EMPTY map: with results/markers up,
                // falling back to it meant merely COLLAPSING the results sheet (inset change ->
                // recomposition) flew the camera away from the results to wherever the user
                // physically is - the "minimize the list and it snaps to my location" bug (user
                // 2026-07-18). An explicit cameraTarget still always wins.
                val target = cameraTarget ?: myLocation?.takeIf { markers.isEmpty() }
                if (target != null && target != lastCameraTarget) {
                    // GPS JITTER GATE (user 2026-07-18, "rubber band on the locate button"): when
                    // the target is the LIVE FIX (no explicit cameraTarget), a fresh fix a few
                    // meters off used to re-fly the camera right after the locate flight settled,
                    // and at THIS branch's own default zoom rather than the tap's - a visible
                    // snap. A fix that moved less than ~40 m is the same place: adopt it silently
                    // so the guard stays current, and never fly for it.
                    val prev = lastCameraTarget
                    // A result pin tapped with "Zoom in on a tapped result" off (issue #1003): the
                    // zoom stays and the map moves only as far as the pin needs to be seen.
                    val pinTap = resultCam.takeTap(target, android.os.SystemClock.uptimeMillis())
                        ?.takeIf { cameraTargetZoom == null && !app.vela.ui.ResultTapZoom.on.value }
                    if (cameraTarget == null && prev != null && target.distanceTo(prev) < 40.0) {
                        lastCameraTarget = target
                    } else if (pinTap != null) {
                        lastCameraTarget = target
                        val box = ResultCamera.clearBox(
                            map.width, map.height, cameraLeftInsetPx, cameraBottomInsetPx, statusBarTopPx,
                            density.density, landscapeNow,
                        )
                        pinTap.reveal(map, box) { flightDepth[0]++; flightCb() }
                    } else {
                        lastCameraTarget = target
                        // Zoom in closer when a place sheet is up (focusing a single pin),
                        // looser for a plain recenter - unless a deep link asked for its own zoom.
                        // 15.5 (~1000ft), not 16.5: the search fly-to used to land one notch past
                        // EVERY heavy tier at once (flat buildings z16, MS overlay z16, 3D z17, and a
                        // bigger POI cap) - searching a dense city hitched on arrival while all of it
                        // loaded (user 2026-07-17, London). At 15.5 arrival is roads+labels+POIs;
                        // buildings are one pinch away. Matches the locate-me fly (also 15.5).
                        val base = cameraTargetZoom ?: if (cameraBottomInsetPx > 0) browseZoom() else browseZoomWide()
                        // Focusing a place never zooms OUT (issue #636): tapping through places at
                        // street zoom used to drop the map to 15.5 on every tap, where the places
                        // being tapped through no longer draw. Farther out than 15.5 it still flies
                        // in; a link's own zoom still wins.
                        val zoom = if (cameraTargetZoom == null && cameraBottomInsetPx > 0) maxOf(base, map.cameraPosition.zoom.coerceAtMost(19.0)) else base
                        flightDepth[0]++
                        map.animateCamera(
                            CameraUpdateFactory.newLatLngZoom(MLLatLng(target.lat, target.lng), zoom), flightCb(),
                        )
                    }
                }
            }
        }
    }
    androidx.compose.foundation.layout.Box(
        // drawRect with an alpha, not graphicsLayer alpha: a layer alpha under 1 renders into an
        // offscreen buffer, a full-screen one during the cut's own tile burst.
        Modifier.matchParentSize().drawBehind {
            val a = cutFade.value
            // The land color of the palette in use, so the veil reads as the map dimming and not
            // as a flash of another color: black on AMOLED and over imagery, slate on classic dark.
            val classic = app.vela.ui.MapColors.classic()
            val land = when {
                amoled || satelliteOn -> 0xFF000000
                darkTheme -> if (classic) 0xFF2B2F36 else if (app.vela.ui.MapColors.contrast()) 0xFF293A4C else 0xFF162640
                else -> if (classic) 0xFFF2F1EE else 0xFFF8F7F7
            }
            if (a > 0f) drawRect(androidx.compose.ui.graphics.Color(land), alpha = a)
        },
    )
    // A new navigation icon replaces the symbol's image on the loaded style. The picker changes it
    // mid-drive, where a style reload blanked the map and rebuilt every layer.
    val puckImgKey = app.vela.ui.PuckStyle.key()
    LaunchedEffect(puckImgKey) { styleRef?.let { st -> runCatching { st.addImage(NAV_PUCK_IMG, navPuckBitmap()) } } }
    val puckMesh = if (puckOverlayOn.value) remember(app.vela.ui.PuckStyle.key()) {
        PuckModels.forShape(app.vela.ui.PuckStyle.shape.value, app.vela.ui.PuckStyle.carColor.value)
    } else null
    if (puckOverlayOn.value && puckMesh != null) {
        // The car, UFO, ship and duck are 3D models drawn from the camera's own tilt and the
        // heading each frame (both read in the draw phase, so no recomposition per frame).
        val sizePx = (202 * app.vela.ui.PuckStyle.phoneScale()).toInt()
        androidx.compose.foundation.Canvas(
            Modifier
                .graphicsLayer {
                    translationX = puckOverlayX.floatValue - sizePx / 2f
                    translationY = puckOverlayY.floatValue - sizePx / 2f
                }
                .size(with(density) { sizePx.toDp() }),
        ) {
            drawIntoCanvas { c ->
                puckMesh.draw(c.nativeCanvas, size.width / 2f, size.height / 2f, size.width, puckMeshRot.floatValue, puckMeshTilt.floatValue)
            }
        }
    } else if (puckOverlayOn.value) {
        val puckKey = app.vela.ui.PuckStyle.key()
        val puckImg = remember(puckKey) { navPuckBitmap().asImageBitmap() }
        val sizePx = puckImg.width
        androidx.compose.foundation.Image(
            bitmap = puckImg,
            contentDescription = null,
            modifier = Modifier
                // Outer layer: place the center at the projected point and squash by the tilt
                // (in SCREEN space, after the rotation below - hence two layers).
                .graphicsLayer {
                    translationX = puckOverlayX.floatValue - sizePx / 2f
                    translationY = puckOverlayY.floatValue - sizePx / 2f
                    scaleY = puckOverlaySquash.floatValue
                }
                // Inner layer: the heading, relative to the camera (the map rotates under it).
                .graphicsLayer { rotationZ = puckOverlayRot.floatValue }
                .size(with(density) { sizePx.toDp() }),
        )
    }
    if (PuckPicker.open.value) PuckPickerDialog(onClose = { PuckPicker.open.value = false })
    }
}

/** [painted] is whether the style that loaded is painted as the Vela look (the look, or the
 *  Liberty asset standing in for one offline). */
private fun ensureLayers(style: Style, painted: Boolean) {
    // Kill the style light: MapLibre lights fill-extrusion faces toward white (default
    // intensity 0.5), so at z16+ the building-3d tops rendered ~40% brighter than the
    // palette (#1c3b69 became #2e5590) while Google keeps buildings the SAME color at
    // every zoom (pixel-proven side by side, user 2026-07-11). Intensity 0 makes the
    // extrusion render its set color verbatim; the vertical-gradient flags on the
    // building-3d layers (applyLight/applyDark) kill the remaining side shading.
    // Since 2026-09-30 the intensity is B3D_LIGHT, not 0: low enough that roofs keep the palette
    // color, high enough that walls shade (user: "no shading", every tower one flat blob).
    runCatching { style.light?.setIntensity(B3D_LIGHT) }
    // FLAT vegetation, like Google (user 2026-07-11). Two parts. (1) Liberty's wetland +
    // pedestrian-plaza layers ship with a fill-PATTERN (fern hatch / dots), and setting
    // fill-pattern to an empty literal does NOT clear it on device (both themes tried - the
    // repeating icons kept rendering). So the patterned originals are hidden outright and
    // clean flat twins take their place; applyLight/applyDark color the twins.
    // The twins belong to the Vela look: the palette functions color them, and on another look
    // nothing would, so they would draw black.
    val twins = painted
    if (twins) {
        style.getLayer("landcover_wetland")?.setProperties(PropertyFactory.visibility(Property.NONE))
        style.getLayer("road_area_pattern")?.setProperties(PropertyFactory.visibility(Property.NONE))
    }
    if (twins && style.getLayer("vela-wetland") == null && style.getLayer("landcover_wetland") != null) {
        val wet = FillLayer("vela-wetland", basemapSrc(style) ?: "openmaptiles").withSourceLayer("landcover")
            .withFilter(Expression.eq(Expression.get("class"), "wetland"))
        wet.minZoom = 12f
        style.addLayerAbove(wet, "landcover_wetland")
        val plaza = FillLayer("vela-plaza", basemapSrc(style) ?: "openmaptiles").withSourceLayer("transportation")
            .withFilter(
                Expression.match(
                    Expression.geometryType(), Expression.literal(false),
                    Expression.stop("Polygon", true), Expression.stop("MultiPolygon", true),
                ),
            )
        // Guard the anchor itself: this block is gated on landcover_wetland existing, but a
        // Liberty drift could drop road_area_pattern alone and the addLayerAbove would throw
        // on every style load (review 2026-07-11).
        if (style.getLayer("road_area_pattern") != null) style.addLayerAbove(plaza, "road_area_pattern")
    }
    // Sports fields (pitch/playground/track/stadium) get their own accent fill - the Google
    // app tints them a touch lighter than the surrounding park (dark #0d4956 vs #0d3847,
    // sampled on the P9 side-by-side 2026-07-11). Drawn above the vegetation fills.
    if (twins && style.getLayer("vela-pitch") == null && style.getLayer("park") != null) {
        val pitch = FillLayer("vela-pitch", basemapSrc(style) ?: "openmaptiles").withSourceLayer("landuse")
            .withFilter(
                Expression.match(
                    Expression.get("class"), Expression.literal(false),
                    Expression.stop("pitch", true), Expression.stop("playground", true),
                    Expression.stop("track", true), Expression.stop("stadium", true),
                ),
            )
        pitch.minZoom = 13f
        style.addLayerAbove(pitch, "park")
    }
    // Commercial/retail blocks: the Google APP tints them cream in light mode (sampled
    // #fdf9ef on the P9, 2026-07-11) - Liberty ships no layer for those classes at all,
    // so this twin draws them; dark mode paints it the other-landuse navy (no change).
    if (twins && style.getLayer("vela-commercial") == null && style.getLayer("park") != null) {
        val comm = FillLayer("vela-commercial", basemapSrc(style) ?: "openmaptiles").withSourceLayer("landuse")
            .withFilter(
                Expression.match(
                    Expression.get("class"), Expression.literal(false),
                    Expression.stop("commercial", true), Expression.stop("retail", true),
                ),
            )
        comm.minZoom = 12f
        style.addLayerAbove(comm, "park")
    }
    // Park TRAILS, Google-style green lines (dark #167055, sampled 2026-07-11).
    // Liberty's own path layers stay hidden (class path+pedestrian = every sidewalk, the
    // June "weird walking tracks" clutter); this twin keeps ONLY the deliberate FOOT trail
    // network - subclass path/bridleway - and skips footway/steps/pedestrian. Dedicated bike
    // paths (subclass cycleway) get their OWN teal layer below (Google's bike-route accent).
    if (twins && style.getLayer("vela-trails") == null && style.getLayer("road_minor") != null) {
        val pathWidth = Expression.interpolate(
            Expression.exponential(1.4f), Expression.zoom(),
            Expression.stop(14f, 0.7f), Expression.stop(16f, 1.6f), Expression.stop(19f, 4f),
        )
        val trails = LineLayer("vela-trails", basemapSrc(style) ?: "openmaptiles").withSourceLayer("transportation")
            .withFilter(
                Expression.all(
                    Expression.match(
                        Expression.geometryType(), Expression.literal(false),
                        Expression.stop("LineString", true), Expression.stop("MultiLineString", true),
                    ),
                    Expression.eq(Expression.get("class"), Expression.literal("path")),
                    Expression.match(
                        Expression.get("subclass"), Expression.literal(false),
                        Expression.stop("path", true), Expression.stop("bridleway", true),
                    ),
                ),
            )
        trails.minZoom = 14f
        trails.setProperties(PropertyFactory.lineWidth(pathWidth), PropertyFactory.lineCap(Property.LINE_CAP_ROUND))
        // Under the real streets so a trail crossing merges beneath the road, like Google.
        style.addLayerBelow(trails, "road_minor")

        // Dedicated bike paths (OSM highway=cycleway) in Google's teal accent. NB the keyless
        // OMT tiles carry off-street cycleways only; ON-STREET painted lanes (cycleway=lane on
        // a road) aren't in the tile schema - those need an Overpass layer (see ROADMAP).
        val bike = LineLayer("vela-bikeroutes", basemapSrc(style) ?: "openmaptiles").withSourceLayer("transportation")
            .withFilter(
                Expression.all(
                    Expression.match(
                        Expression.geometryType(), Expression.literal(false),
                        Expression.stop("LineString", true), Expression.stop("MultiLineString", true),
                    ),
                    Expression.eq(Expression.get("class"), Expression.literal("path")),
                    Expression.eq(Expression.get("subclass"), Expression.literal("cycleway")),
                ),
            )
        bike.minZoom = 14f
        bike.setProperties(PropertyFactory.lineWidth(pathWidth), PropertyFactory.lineCap(Property.LINE_CAP_ROUND))
        style.addLayerBelow(bike, "road_minor")
    }
    // (2) The OSM poi tiers scatter park/garden/tree icons across every wood - Google keeps
    // forests flat color. Rebuild each tier's rank-band filter with vegetation excluded.
    applyPoiTierFilters(style, fuelOnly = false)
    // (2b) Car parks with no name (issue #935), for when the tiers hide under the open places
    // archive or Google's dots: neither has one. One layer over the poi source-layer with its
    // own filter, not the three tiers narrowed: in Shinjuku the tiers kept up but filtered to
    // parking cost about as much as drawing nothing with them hidden saved. Ranks as the tiers:
    // under 20 from z15, every one from z18. Below the tiers, so a business wins a collision.
    if (style.getLayer(OSM_PARKING_LAYER) == null && style.getLayer("poi_r20") != null) {
        val src = basemapSrc(style)
        if (src != null) {
            val unnamed = Expression.any(Expression.not(Expression.has("name")), Expression.eq(Expression.get("name"), Expression.literal("")))
            val ranked = Expression.any(Expression.lt(Expression.get("rank"), Expression.literal(20)), Expression.gte(Expression.zoom(), Expression.literal(18)))
            val park = SymbolLayer(OSM_PARKING_LAYER, src).withSourceLayer("poi")
                .withFilter(Expression.all(
                    Expression.match(Expression.geometryType(), Expression.literal(false), Expression.stop("Point", true), Expression.stop("MultiPoint", true)),
                    Expression.eq(Expression.get("class"), Expression.literal("parking")), unnamed, ranked,
                ))
                .withProperties(
                    PropertyFactory.iconImage("vela-poi-parking"),
                    PropertyFactory.iconSize(0.8f),
                    PropertyFactory.symbolSortKey(Expression.get("rank")),
                    PropertyFactory.visibility(Property.NONE),
                )
            park.minZoom = 15f
            runCatching { style.addLayerBelow(park, "poi_r20") }
            lastOsmParkVis = null
        }
    }

    if (style.getImage(ME_ARROW_IMG) == null) style.addImage(ME_ARROW_IMG, arrowBitmap())
    if (style.getImage(NAV_PUCK_IMG) == null) style.addImage(NAV_PUCK_IMG, navPuckBitmap())

    // Terrain relief — only over the OpenMapTiles basemap (the keyless path).
    if (basemapSrc(style) != null) ensureHillshade(style)

    // House numbers at high zoom. OpenFreeMap's tiles carry the OpenMapTiles
    // "housenumber" source-layer; the Liberty style just doesn't draw it.
    // Guarded to the openmaptiles vector source so other styles don't error.
    if (basemapSrc(style) != null && style.getLayer("vela-housenumber") == null) {
        style.addLayer(
            SymbolLayer("vela-housenumber", basemapSrc(style) ?: "openmaptiles").apply {
                setSourceLayer("housenumber")
                // OpenFreeMap DOES serve the OMT `housenumber` source-layer (verified against the
                // live TileJSON + z14 tiles), so this renders where OSM has `addr:housenumber`.
                // Numbers only when close, in lockstep with the address-overlay layers: 17.5 still
                // carpeted whole blocks in numbers (user 2026-07-13) and 16 carpeted the map
                // (2026-07-06), but a hard 19 read as "this app has no house numbers" to people who
                // zoomed in and gave up short of it (issue #257). Keep in lockstep with vela-addr.
                setMinZoom(houseNumberMinZoom())
                setProperties(
                    PropertyFactory.textField(Expression.get("housenumber")),
                    PropertyFactory.textOpacity(houseNumberFade()),
                    PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                    PropertyFactory.textSize(10f),
                    PropertyFactory.textColor("#8a8a8a"),
                    PropertyFactory.textHaloColor("#ffffff"),
                    PropertyFactory.textHaloWidth(1f),
                    // Same as the vela-addr overlay: numbers yield to everything but never occupy
                    // the collision index — cheaper placement at street zoom, and they can't evict
                    // a business icon whatever the layer order.
                    PropertyFactory.textIgnorePlacement(true),
                )
            },
        )
    }

    if (style.getSource(ROUTE_SRC) == null) {
        // lineMetrics → line-progress works, so we can gray the *traversed* part of the
        // route behind the vehicle (Google-style) with a line-gradient.
        style.addSource(GeoJsonSource(ROUTE_SRC, GeoJsonOptions().withLineMetrics(true)))
        // Insert the route line BELOW the basemap's first label layer (Google-style) so road
        // names and POI text stay legible *on top* of it, instead of being painted over.
        val routeLine = LineLayer(ROUTE_LAYER, ROUTE_SRC).withProperties(
            PropertyFactory.lineColor("#1F6FEB"),
            // Zoom-scaled like Google's stripe (user 2026-07-15: "the blue stripe looks bigger
            // in Google") - a constant 6 px reads THIN at nav zooms (17-18.5) where Google
            // draws it fat over the road. Browse zooms barely change.
            PropertyFactory.lineWidth(routeWidth()),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
        // Above the roads, bridges and buildings, under every label (MapLayerOrder.route). The
        // looks' lowest symbol layers sit among the roads (Liberty's and Black's one-way arrows),
        // and a route anchored on one went under a bridge or a road line.
        val routeSlot = MapLayerOrder.route(StyleStack(style))
        style.place(routeLine, routeSlot)
        // The route preview's traffic stretches, each its own exact line over the route (see
        // ROUTE_TRAFFIC_SRC). Hidden outside the preview.
        style.addSource(GeoJsonSource(ROUTE_TRAFFIC_SRC))
        style.addLayerAbove(
            LineLayer(ROUTE_TRAFFIC_LAYER, ROUTE_TRAFFIC_SRC).withProperties(
                PropertyFactory.lineColor(Expression.toColor(Expression.get("color"))),
                PropertyFactory.lineWidth(routeWidth()),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.visibility(Property.NONE),
            ),
            ROUTE_LAYER,
        )
        // The dotted foot/bike variant (hidden until a walk/bike route is shown). Google-style
        // CONSTANT-ON-SCREEN dots: a symbol layer placed along the line with a fixed
        // symbol-spacing, which is in SCREEN pixels and therefore zoom-invariant. A line
        // dasharray can never do this — its units are line-widths and MapLibre quantizes the
        // dash texture to integer zooms (compressing up to ~2x in between), so dash dots always
        // cram together zoomed out (user report 2026-07-08). The dot is an SDF template so
        // iconColor can restyle it like lineColor did.
        if (style.getImage(ROUTE_DOT_IMG) == null) style.addImage(ROUTE_DOT_IMG, routeDotBitmap())
        // POINT features on their own source, regenerated per zoom (regenRouteDots) — MapLibre's
        // line-placed symbol spacing is computed in tile space and stretches up to ~2x between
        // integer zooms (user: "the gaps between integers are rough"), so we do the spacing math
        // ourselves and the gap is EXACTLY constant on screen at every zoom.
        style.addSource(GeoJsonSource(ROUTE_DOT_SRC))
        val routeDash = SymbolLayer(ROUTE_DASH_LAYER, ROUTE_DOT_SRC).withProperties(
            PropertyFactory.iconImage(ROUTE_DOT_IMG),
            // The dots ARE the route line: they must never be collision-culled or thinned.
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconPadding(0f),
            PropertyFactory.visibility(Property.NONE),
        )
        style.place(routeDash, routeSlot)
        // The dots behind the traveler, on a source of their own over the blue ones: only the few
        // passed since the last fix change, and the blue set is not uploaded again for them.
        if (style.getImage(ROUTE_DOT_PAST_IMG) == null) style.addImage(ROUTE_DOT_PAST_IMG, routeDotBitmap(ROUTE_DRIVEN))
        style.addSource(GeoJsonSource(ROUTE_DOT_PAST_SRC))
        val routeDashPast = SymbolLayer(ROUTE_DASH_PAST_LAYER, ROUTE_DOT_PAST_SRC).withProperties(
            PropertyFactory.iconImage(ROUTE_DOT_PAST_IMG),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconPadding(0f),
            PropertyFactory.visibility(Property.NONE),
        )
        style.place(routeDashPast, routeSlot)
        // The nav ahead-suffix line (see ROUTE_AHEAD_SRC) — added after ROUTE_LAYER under the same
        // label anchor, so it draws ON TOP of the full (traversed-gray) line during nav.
        style.addSource(GeoJsonSource(ROUTE_AHEAD_SRC, GeoJsonOptions().withLineMetrics(true)))
        val routeAhead = LineLayer(ROUTE_AHEAD_LAYER, ROUTE_AHEAD_SRC).withProperties(
            PropertyFactory.lineColor("#1F6FEB"),
            PropertyFactory.lineWidth(routeWidth()),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            PropertyFactory.visibility(Property.NONE),
        )
        style.place(routeAhead, routeSlot)
        // The far-tail twin (AUDIT FIX 9): identical paint, uploaded once per window advance.
        style.addSource(GeoJsonSource(ROUTE_TAIL_SRC, GeoJsonOptions().withLineMetrics(true)))
        val routeTail = LineLayer(ROUTE_TAIL_LAYER, ROUTE_TAIL_SRC).withProperties(
            PropertyFactory.lineColor("#1F6FEB"),
            PropertyFactory.lineWidth(routeWidth()),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            PropertyFactory.visibility(Property.NONE),
        )
        style.addLayerBelow(routeTail, ROUTE_AHEAD_LAYER)
        // The cut piece: identical paint, drawn ABOVE the ahead line (it paints the driven part of
        // the ahead line gray and owns the seam under the arrow; its per-frame change is paint only).
        style.addSource(GeoJsonSource(ROUTE_CUT_SRC, GeoJsonOptions().withLineMetrics(true)))
        val routeCut = LineLayer(ROUTE_CUT_LAYER, ROUTE_CUT_SRC).withProperties(
            PropertyFactory.lineColor("#1F6FEB"),
            PropertyFactory.lineWidth(routeWidth()),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            PropertyFactory.visibility(Property.NONE),
        )
        style.addLayerAbove(routeCut, ROUTE_AHEAD_LAYER)
        // Second copies (see ROUTE_CUT_SRC_B), each directly above its twin: tail B under the
        // ahead lines, ahead B under both cuts, cut B on top.
        fun twin(src: String, id: String) = run {
            style.addSource(GeoJsonSource(src, GeoJsonOptions().withLineMetrics(true)))
            LineLayer(id, src).withProperties(
                PropertyFactory.lineColor("#1F6FEB"),
                PropertyFactory.lineWidth(routeWidth()),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.visibility(Property.NONE),
            )
        }
        style.addLayerAbove(twin(ROUTE_TAIL_SRC_B, ROUTE_TAIL_LAYER_B), ROUTE_TAIL_LAYER)
        style.addLayerAbove(twin(ROUTE_AHEAD_SRC_B, ROUTE_AHEAD_LAYER_B), ROUTE_AHEAD_LAYER)
        style.addLayerAbove(twin(ROUTE_CUT_SRC_B, ROUTE_CUT_LAYER_B), ROUTE_CUT_LAYER)
        // A copy is shown by its opacity going 0.004 -> 1. Opacity animates over 300 ms by default
        // while the other copy hides at once, so every swap dipped and faded the route back in
        // (user 2026-10-02): no transition on any of the six.
        for (id in arrayOf(ROUTE_CUT_LAYER, ROUTE_CUT_LAYER_B, ROUTE_AHEAD_LAYER, ROUTE_AHEAD_LAYER_B, ROUTE_TAIL_LAYER, ROUTE_TAIL_LAYER_B)) {
            (style.getLayer(id) as? LineLayer)?.lineOpacityTransition = org.maplibre.android.style.layers.TransitionOptions(0, 0)
        }
        // The outlines, one per piece on the piece's own source, all BELOW the lowest piece so an
        // outline's round cap never draws across another piece's fill. Each starts like its piece.
        // Dial `routeOutline` 0 leaves them out (read at style load).
        val outlines = app.vela.ui.AppTune.value("routeOutline", 1.0) > 0.0
        for (id in arrayOf(ROUTE_LAYER, ROUTE_TAIL_LAYER, ROUTE_TAIL_LAYER_B, ROUTE_AHEAD_LAYER, ROUTE_AHEAD_LAYER_B, ROUTE_CUT_LAYER, ROUTE_CUT_LAYER_B)) {
            if (!outlines) break
            val fill = style.getLayer(id) as? LineLayer ?: continue
            val ol = LineLayer(id + ROUTE_OUTLINE_SUFFIX, fill.sourceId).withProperties(
                PropertyFactory.lineWidth(routeOutlineWidth()),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineGradient(routeOutlineGradient(0f, false)),
                PropertyFactory.visibility(fill.visibility.value ?: Property.VISIBLE),
            )
            ol.lineOpacityTransition = org.maplibre.android.style.layers.TransitionOptions(0, 0)
            style.addLayerBelow(ol, ROUTE_LAYER)
        }
    }
    // Grayed, tappable alternate routes — drawn BELOW the active line (Google-style).
    if (style.getSource(ALT_ROUTE_SRC) == null) {
        style.addSource(GeoJsonSource(ALT_ROUTE_SRC))
        val alt = LineLayer(ALT_ROUTE_LAYER, ALT_ROUTE_SRC).withProperties(
            PropertyFactory.lineColor("#9AA0A6"),
            PropertyFactory.lineWidth(altRouteWidth()),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
        // Below the selected route's outline too, or a shared stretch loses the outline.
        style.place(alt, MapLayerOrder.alternates(StyleStack(style)))
        // The outline: a thin line each side of the fill (line-gap-width = the fill's width). A
        // gray fill alone sank into a dense street grid, whose roads are a blue-gray of about the
        // same weight (discussion #639).
        val edge = LineLayer(ALT_ROUTE_EDGE_LAYER, ALT_ROUTE_SRC).withProperties(
            PropertyFactory.lineColor("#4C7FD6"),
            PropertyFactory.lineWidth(altRouteEdgeWidth()),
            PropertyFactory.lineGapWidth(altRouteEdgeGap()),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
        style.addLayerAbove(edge, ALT_ROUTE_LAYER)
    }
    if (style.getImage(PIN_IMG) == null) style.addImage(PIN_IMG, pinBitmap())
    if (style.getSource(MARKERS_SRC) == null) {
        style.addSource(GeoJsonSource(MARKERS_SRC, GeoJsonOptions().withMaxZoom(18)))
        // Search results, Google's treatment: every result is a RED marker that keeps its
        // category glyph (rated food places get the wide rating bubble instead - see PoiIcons),
        // and the pins COLLIDE by rank instead of stacking - in a dense downtown the best
        // results keep their pins and the rest collapse to the little red dots below, expanding
        // back into pins as you zoom in. Labels sit under the pin and yield when crowded.
        PoiIcons.addResultDot(style)
        style.addLayer(
            SymbolLayer(MARKERS_DOTS_LAYER, MARKERS_SRC).withProperties(
                PropertyFactory.iconImage(PoiIcons.RESULT_DOT_IMG),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            ),
        )
        style.addLayer(
            SymbolLayer(MARKERS_LAYER, MARKERS_SRC).withProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                // 1.15 is the calibrated size and it survived a full re-litigation (2026-07-20):
                // a "too big" report led to 0.92 ("a little small"), then 1.0 ("kinda small"),
                // before the real culprit surfaced - satellite mode was on, and the white pin
                // backings over imagery read much heavier than the same bitmaps on the vector
                // basemap. On the vector map 1.15 was right all along. Don't re-shrink this over
                // a satellite-mode size report; car screens scale it via the Settings icon-size
                // multiplier (the poiIconScale effect re-applies it with sc baked in).
                PropertyFactory.iconSize(1.15f),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                PropertyFactory.iconAllowOverlap(false),
                PropertyFactory.iconIgnorePlacement(false),
                PropertyFactory.iconPadding(2f),
                PropertyFactory.symbolSortKey(Expression.get("rank")),
                PropertyFactory.textField(Expression.get("name")),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textSize(13f),
                // Labels try BELOW the pin first, then the pin's right side, then its left —
                // a below-only anchor made crowded results drop labels (or sit on a neighbor's
                // dot) when the space under the pin was taken; a side slot usually still fits.
                // (Anchor semantics: TOP = text below the point, LEFT = text right of it.)
                PropertyFactory.textVariableAnchor(
                    arrayOf(Property.TEXT_ANCHOR_TOP, Property.TEXT_ANCHOR_LEFT, Property.TEXT_ANCHOR_RIGHT),
                ),
                PropertyFactory.textRadialOffset(0.7f),
                PropertyFactory.textJustify(Property.TEXT_JUSTIFY_AUTO),
                PropertyFactory.textMaxWidth(7f),
                PropertyFactory.textOptional(true),
                PropertyFactory.textAllowOverlap(false),
                PropertyFactory.textColor("#3C4043"),
                PropertyFactory.textHaloColor("#FFFFFF"),
                PropertyFactory.textHaloWidth(0.9f),
            ),
        )
    }
    // The saved parking spot: one teal "P" pin above the search pins, tappable.
    if (style.getImage(PARKING_IMG) == null) style.addImage(PARKING_IMG, parkingBitmap())
    if (style.getSource(PARKING_SRC) == null) {
        style.addSource(GeoJsonSource(PARKING_SRC, GeoJsonOptions().withMaxZoom(12)))
        style.addLayer(
            SymbolLayer(PARKING_LAYER, PARKING_SRC).withProperties(
                PropertyFactory.iconImage(PARKING_IMG),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                PropertyFactory.iconAllowOverlap(true),
                // Always drawn, and it CLAIMS its spot: a POI label or icon under the pin is
                // dropped instead of drawn half-covered (ignorePlacement=true let everything
                // pile up underneath; user 2026-09-14, "the pins shouldn't cover things").
                PropertyFactory.iconIgnorePlacement(false),
            ),
        )
    }
    // Saved places while browsing (issue #171): every list place + quick-save draws its list's
    // icon on the map so a saved spot sticks out with no search needed. Sparse, deliberate
    // objects: from SAVED_PIN_FULL_ZOOM they always render (allowOverlap), like the parking pin.
    // Farther out the pins shrink and a pile collapses to the ones that fit (issue #791).
    if (style.getSource(SAVED_SRC) == null) {
        style.addSource(GeoJsonSource(SAVED_SRC, GeoJsonOptions().withMaxZoom(12)))
        style.addLayer(
            SymbolLayer(SAVED_LAYER, SAVED_SRC).withProperties(
                PropertyFactory.iconImage(Expression.get(SAVED_ICON_PROP)),
                PropertyFactory.iconSize(savedPinSize(1f)),
                PropertyFactory.iconAllowOverlap(
                    Expression.step(Expression.zoom(), Expression.literal(false), Expression.stop(SAVED_PIN_FULL_ZOOM, Expression.literal(true))),
                ),
                PropertyFactory.iconIgnorePlacement(false), // claims its spot, see the parking pin
                // The place's name under the pin from SAVED_LABEL_ZOOM (issue #823); the pin stays
                // when the name finds no room. The dark palette recolors every symbol layer's text.
                PropertyFactory.textField(Expression.step(Expression.zoom(), Expression.literal(""), Expression.stop(SAVED_LABEL_ZOOM, Expression.get("name")))),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textSize(12f),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
                PropertyFactory.textOffset(arrayOf(0f, 1.6f)),
                PropertyFactory.textMaxWidth(8f),
                PropertyFactory.textOptional(true),
                PropertyFactory.textColor("#3C4043"),
                PropertyFactory.textHaloColor("#FFFFFF"),
                PropertyFactory.textHaloWidth(1.3f),
            ),
        )
    }
    // Street View pose: a view-direction cone at the open pano, rotating with the viewer's compass
    // (pegman-style). Rotation is data-driven off the feature's "yaw", so each drag frame is one
    // cheap setGeoJson - no layer property churn.
    if (style.getImage(SV_IMG) == null) style.addImage(SV_IMG, svConeBitmap())
    if (style.getSource(SV_SRC) == null) {
        style.addSource(GeoJsonSource(SV_SRC, GeoJsonOptions().withMaxZoom(12)))
        style.addLayer(
            SymbolLayer(SV_LAYER, SV_SRC).withProperties(
                PropertyFactory.iconImage(SV_IMG),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconRotate(Expression.get("yaw")),
            ),
        )
    }
    // Ambient Google POIs: small category dots (the same `vela-poi-<group>` images as the OSM POIs,
    // so they read as native map POIs) + a decluttered label. Sits just under the search pins +
    // location dot. Labels themed per-mode in applyLight/applyDark.
    if (style.getSource(AMBIENT_SRC) == null) {
        // AUDIT FIX 8 (2026-07-15): point sources cap their internal tile pyramid at z12
        // (the accuracy circle at 14) - geojson-vt re-cuts the source into tiles at every
        // integer zoom crossed during a flight, and points gain nothing past z12. Strictly
        // less re-cut + placement invalidation per zoom change; line sources keep full
        // depth for vertex precision.
        // EXCEPT the ambient source (2026-09-16, measured): it holds up to a few hundred named
        // places, and past its maxzoom every visible overscaled tile lays out the WHOLE parent
        // tile's features again, so at street zoom a dense city paid for the pool many times over.
        // In Midtown on the 4a (Both mode, same scrub): maxzoom 12 -> 22 fps one zoom step in and
        // 30 fps at the browse zoom; 18 -> 43 and 51. Hiding the layer entirely gave 51 and 60, so
        // this layer was the single biggest cost there. Sparse point sources keep 12.
        style.addSource(GeoJsonSource(AMBIENT_SRC, GeoJsonOptions().withMaxZoom(18)))
        style.addLayerBelow(
            SymbolLayer(AMBIENT_LAYER, AMBIENT_SRC).withProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                // Data-driven size by prominence: low-signal dots ~0.78, anchor stores (Safeway ~7,
                // malls ~9) up to ~1.3 — bigger + more legible, Google-style, at zero per-frame CPU.
                PropertyFactory.iconSize(
                    Expression.interpolate(
                        Expression.linear(), Expression.get("prominence"),
                        Expression.stop(0.0, 0.78f), Expression.stop(8.0, 1.3f),
                    ),
                ),
                // DECLUTTER like Google: let the dots collide (hide when they'd overlap) instead of
                // stacking. allowOverlap+ignorePlacement were TRUE, so every ambient POI drew on top
                // of its neighbors — a pile at tight zooms. Collision + padding spaces them; more
                // appear as you zoom in. (Sorted by rank so the prominent ones win the slot.)
                // Collide below z17; from z17 (a strip of shops fills the screen) every Google pin
                // draws. In Both mode the open layers sit above this one and claim placement
                // first, so Google's extras for the shops the open layer thinned were losing the
                // collision to the open icons and labels beside them and never appeared (device,
                // 2026-09-15). Google's own map shows every pin at these zooms.
                PropertyFactory.iconAllowOverlap(
                    Expression.step(Expression.zoom(), Expression.literal(false), Expression.stop(17f, Expression.literal(true))),
                ),
                PropertyFactory.iconIgnorePlacement(false),
                PropertyFactory.iconPadding(1.5f),
                PropertyFactory.symbolSortKey(Expression.get("sort")),
                // LABEL DENSITY copies Google (user 2026-07-14): at browse zooms Google names only
                // the prominent places and lets the rest be bare icons/dots, with more named as you
                // close in - and even at z17 a chunk stays icon-only (A/B'd against the gmaps app on
                // the same downtown frame: ~7 named at z15, ~13 + bare dots at z17). Tiered by
                // zoom x prominence; thresholds map through ambientProminence (ln(reviews+1) x rating
                // factor): 6.0 ~ 400+ reviews, 5.0 ~ 120+, 3.0 ~ 20+. (7.0 was tried and named ZERO
                // downtown - the anchors mostly sit 6-7.) This is ALSO a frame win in
                // dense areas - every label is collision work with four candidate anchors, and an
                // EMPTY textField skips label placement entirely (a textOpacity of 0 would still
                // place and collide it, paying the cost invisibly).
                PropertyFactory.textField(ambientLabelField(app.vela.ui.MapPoiPrefs.namesSooner.intValue)),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textSize(
                    Expression.interpolate(
                        Expression.linear(), Expression.get("prominence"),
                        Expression.stop(0.0, 11f), Expression.stop(8.0, 14f),
                    ),
                ),
                // Google-style label placement. PREFER just to the LEFT of the icon; when that would
                // collide with a neighbor, FALL BACK to sitting UNDER the icon — text-variable-anchor
                // picks the first anchor (right = text left of point, top = text below point) that fits,
                // and hides the label (textOptional) only if neither does. The radial offset is the
                // center→text-edge gap in ems; 1.4 sits the label right up against the dot (was 2.7 → 2.0 →
                // 1.4 across "too far" reports) while still clearing it. justify=auto so the left form
                // right-justifies and the under form centers. (Tune from a device glance if it crowds the dot.)
                // Four anchor slots (left of the icon, right of it, below, above) instead of the
                // old two — with only left/below to try, a crowded block DROPPED labels (or let
                // one sit on a neighbor's dot) when both slots were taken; a third/fourth side
                // usually still fits. Icons still collide by design; this only helps the labels
                // of the icons that DO render find a clear side (user 2026-07-10).
                PropertyFactory.textVariableAnchor(
                    arrayOf(
                        Property.TEXT_ANCHOR_RIGHT, Property.TEXT_ANCHOR_LEFT,
                        Property.TEXT_ANCHOR_TOP, Property.TEXT_ANCHOR_BOTTOM,
                    ),
                ),
                PropertyFactory.textRadialOffset(1.4f),
                PropertyFactory.textJustify(Property.TEXT_JUSTIFY_AUTO),
                PropertyFactory.textMaxWidth(7f),
                PropertyFactory.textOptional(true),
                PropertyFactory.textAllowOverlap(false),
                PropertyFactory.textColor("#3C4043"),
                PropertyFactory.textHaloColor("#FFFFFF"),
                PropertyFactory.textHaloWidth(0.9f),
            ),
            MARKERS_LAYER,
        )
        // The DOT TIER, Google-style: every ambient place also draws as a small category-
        // colored circle UNDER the icon layer. Icons collide and only the prominent
        // survive a crowded view - the losers used to VANISH; now their dot still marks
        // them (tap works, the rect query reads any layer carrying the index prop), and
        // zooming in upgrades dots to icons as collision slots free up. Circles skip the
        // collision engine entirely, so 140 of them cost ~nothing on a weak GPU (the
        // icon that renders on top simply covers its own dot - the colored dot is the
        // marker bitmap's center). Radius scales gently with prominence.
        // Under the basemap's labels, not over them: circles skip collision, so a dot drawn
        // above the symbol layers could sit on a street name or a POI label. Under the route
        // line, which is under every label, each label's halo covers its dot instead (user
        // 2026-09-14, "small dots should never cover a large POI text or icon").
        style.place(
            CircleLayer(AMBIENT_DOT_LAYER, AMBIENT_SRC).withProperties(
                PropertyFactory.circleColor(Expression.toColor(Expression.get("dotColor"))),
                PropertyFactory.circleRadius(
                    Expression.interpolate(
                        Expression.linear(), Expression.get("prominence"),
                        Expression.stop(0.0, 2.6f), Expression.stop(8.0, 4.2f),
                    ),
                ),
                PropertyFactory.circleStrokeWidth(1.2f),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
                PropertyFactory.circleOpacity(0.92f),
            ),
            MapLayerOrder.ambientDots(StyleStack(style)),
        )
    }
    // Traffic controls (OSM `highway=traffic_signals`/`stop`): non-interactive icons drawn at high zoom
    // BENEATH the POI dots + pins. Two images keyed by the feature "icon" prop; collision (allowOverlap
    // false) keeps a dense grid of lights legible instead of a pile. minZoom matches the fetch gate.
    if (style.getImage(SIGNAL_IMG) == null) style.addImage(SIGNAL_IMG, trafficLightBitmap())
    if (style.getImage(STOP_IMG) == null) style.addImage(STOP_IMG, stopSignBitmap())
    if (style.getImage(RAILX_IMG) == null) style.addImage(RAILX_IMG, railCrossingBitmap())
    if (style.getImage(HUMP_IMG) == null) style.addImage(HUMP_IMG, speedHumpBitmap())
    if (style.getSource(CONTROLS_SRC) == null) {
        // MAXZOOM MATTERS MORE THAN IT LOOKS (the ambient layer's 22 -> 51 fps lesson, 2026-09-16,
        // applied to the rest of the dense point sources 2026-09-18). Past a GeoJSON source's
        // maxzoom every visible overscaled tile lays out ALL of its parent tile's features, so a
        // source holding hundreds of points and drawn several zooms above its maxzoom re-places the
        // lot, every frame. These three are the dense ones: up to CONTROLS_ROUTE_CAP (800) controls
        // along a drive, a city's transit stops, and a screenful of result pins.
        style.addSource(GeoJsonSource(CONTROLS_SRC, GeoJsonOptions().withMaxZoom(18)))
        // A third bigger than they were (user 2026-09-18, from a drive): a stop sign or a light is
        // something you act on in the next few seconds, and at the old size they read as map dust
        // next to the road shields.
        val controlsSize = Expression.interpolate(
            Expression.linear(), Expression.zoom(),
            Expression.stop(15.5f, 0.98f),
            Expression.stop(17f, 1.37f),
            Expression.stop(19f, 1.95f),
        )
        // The VISIBLE controls draw ABOVE the route lines and the bridge geometry but BELOW the
        // basemap text and every Vela POI layer. They used to sit at the very BOTTOM of the
        // symbol stack (under the bridges and both blue lines), so the route stripe painted
        // straight over the lights and stop signs along the drive - the icons that matter most
        // in nav were the most covered (user 2026-07-15; Google draws its signals ON the route
        // line). Street names can't be stomped by the move: the CLAIM twin below already places
        // an always-on collision box at every sign, so labels dodge sign positions no matter
        // where the visible icons paint. They still always draw (allowOverlap + ignorePlacement):
        // sparse, one per junction.
        val visible = SymbolLayer(CONTROLS_LAYER, CONTROLS_SRC).apply {
            setMinZoom(16f)
            setProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                // Zoom-scaled so they read at nav zoom (~16-17.5) and grow as you zoom in — the flat 0.55
                // was too small to spot, especially tilted in nav (user 2026-07-06 wanted them bigger).
                PropertyFactory.iconSize(controlsSize),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
PropertyFactory.iconPadding(2f),
                PropertyFactory.iconOffset(
                    Expression.switchCase(
                        Expression.has(CONTROL_NUDGE_PROP), Expression.literal(arrayOf(-12f, 12f)),
                        Expression.literal(arrayOf(0f, 0f)),
                    ),
                ),
            )
        }
        // Above the CUT piece too (the 400 m of route around the arrow, drawn over the ahead line):
        // anchored on the ahead line alone, the lights and stops nearest the driver were exactly
        // the ones painted over (user drive 2026-09-16).
        style.place(visible, MapLayerOrder.controls(StyleStack(style)))
        // An INVISIBLE claim twin sits where the visible layer used to (above the basemap
        // labels, below Vela's own pins/POIs): it places first with a real collision box, so
        // street names shift away from sign positions instead of printing right next to or on
        // one. Vela's own layers are above it and place before it, so it can never evict a POI.
        style.addLayerBelow(
            SymbolLayer(CONTROLS_CLAIM_LAYER, CONTROLS_SRC).apply {
                setMinZoom(16f)
                setProperties(
                    PropertyFactory.iconImage(Expression.get("icon")),
                    PropertyFactory.iconSize(controlsSize),
                    PropertyFactory.iconOpacity(0f),
                    PropertyFactory.iconAllowOverlap(true), // always claims (never yields itself)
                    PropertyFactory.iconIgnorePlacement(false), // ...and others must dodge the claim
                    PropertyFactory.iconPadding(2f),
                    PropertyFactory.iconOffset(
                        Expression.switchCase(
                            Expression.has(CONTROL_NUDGE_PROP), Expression.literal(arrayOf(-12f, 12f)),
                            Expression.literal(arrayOf(0f, 0f)),
                        ),
                    ),
                )
            },
            AMBIENT_LAYER,
        )
    }
    // ALPR / "Flock" surveillance cameras (community DeFlock mapping in OSM). Its own symbol
    // layer, populated only when the Settings toggle is on (empty source otherwise). Drawn BELOW
    // the ambient POIs (user 2026-07-13, was above): where a camera and a business icon/label
    // share a spot the business wins. The camera itself always draws (allowOverlap) AND claims
    // its collision box (ignorePlacement=false, the controls-claim trick): symbols placing after
    // it - the basemap street names and labels below this layer - dodge the badge instead of
    // rendering half-covered under it (user saw a camera sitting on a street name). The POI
    // stack places before this layer, so it is unaffected by the claim and still wins on top.
    if (style.getImage(FLOCK_IMG) == null) style.addImage(FLOCK_IMG, alprCameraBitmap())
    if (style.getImage(FLOCK_DIR_IMG) == null) style.addImage(FLOCK_DIR_IMG, alprConeBitmap())
    if (style.getSource(FLOCK_SRC) == null) {
        style.addSource(GeoJsonSource(FLOCK_SRC, GeoJsonOptions().withMaxZoom(16)))
        val flockSize = Expression.interpolate(
            Expression.linear(), Expression.zoom(),
            Expression.stop(11f, 0.55f),
            Expression.stop(14f, 0.7f),
            Expression.stop(17f, 1.0f),
            Expression.stop(19f, 1.35f),
        )
        val flockLayer =
            SymbolLayer(FLOCK_LAYER, FLOCK_SRC).apply {
                // One badge per install (the cone features in the same source are drawn by the
                // cone layer below, so this one takes only the badge features); the clustered twin
                // covers the zooms below street level.
                setMinZoom(FLOCK_DETAIL_ZOOM)
                setFilter(Expression.has(FLOCK_COUNT_PROP))
                setProperties(
                    PropertyFactory.iconImage(FLOCK_IMG),
                    PropertyFactory.iconSize(flockSize),
                    PropertyFactory.iconOffset(
                        Expression.switchCase(
                            Expression.has(FLOCK_NUDGE_PROP), Expression.literal(arrayOf(11f, -11f)),
                            Expression.literal(arrayOf(0f, 0f)),
                        ),
                    ),
                    PropertyFactory.iconAllowOverlap(true), // never yields itself...
                    PropertyFactory.iconIgnorePlacement(false), // ...and later symbols (street names) dodge it
                    PropertyFactory.iconPadding(2f),
                )
            }
        // Above the nav street bubbles when they exist (user drive 2026-09-25: a bubble sat on
        // a camera): the higher layer claims its space first and draws on top, so the bubble
        // now steps aside for the camera instead of covering it.
        style.place(flockLayer, MapLayerOrder.flock(StyleStack(style)))
        // The clustered twin: below street zoom a multi-head corner draws ONE badge at the
        // cluster centroid (no count, no cones - zooming in reveals the detail). Its own source
        // so the zoom handoff is pure renderer work, no re-uploads on zoom crossings.
        // minZoom must match the VM's FLOCK_MIN_ZOOM fetch gate: clamped at 13.5 this layer sat
        // on fetched cameras without drawing them (z13-13.5 was a dead band, and route-overview
        // zoom showed nothing at all - the half-done state vela-dpad caught, issue #131).
        style.addSource(GeoJsonSource(FLOCK_CLUSTER_SRC, GeoJsonOptions().withMaxZoom(16)))
        style.addLayerBelow(
            SymbolLayer(FLOCK_CLUSTER_LAYER, FLOCK_CLUSTER_SRC).apply {
                setMinZoom(11f)
                setMaxZoom(FLOCK_DETAIL_ZOOM)
                setProperties(
                    PropertyFactory.iconImage(FLOCK_IMG),
                    PropertyFactory.iconSize(flockSize),
                    PropertyFactory.iconOffset(
                        Expression.switchCase(
                            Expression.has(FLOCK_NUDGE_PROP), Expression.literal(arrayOf(11f, -11f)),
                            Expression.literal(arrayOf(0f, 0f)),
                        ),
                    ),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(false),
                    PropertyFactory.iconPadding(2f),
                )
            },
            FLOCK_LAYER,
        )
        // Facing cone UNDER the badge (2026-07-21, user: Flock units are single-direction and
        // DeFlock's own map shows facing) - only nodes with a dir tag get the FLOCK_DIR_PROP
        // property, so untagged cameras keep the bare badge. Map-aligned rotation: the cone
        // bitmap points NORTH and rotates by the tag's compass degrees; non-interactive
        // (ignorePlacement true keeps it out of the collision index - it's a glow, not a symbol).
        style.addLayerBelow(
            SymbolLayer(FLOCK_DIR_LAYER, FLOCK_SRC).apply {
                setMinZoom(FLOCK_DETAIL_ZOOM)
                setFilter(Expression.has(FLOCK_DIR_PROP))
                setProperties(
                    PropertyFactory.iconImage(FLOCK_DIR_IMG),
                    PropertyFactory.iconSize(flockSize),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                    PropertyFactory.iconRotate(Expression.get(FLOCK_DIR_PROP)),
                    PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    // The cone fans out FROM the camera: anchor at its base (the badge point).
                    PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                )
            },
            FLOCK_LAYER,
        )
    }
    // Fixed radar/speed cameras (issue #229): opt-in Overpass layer, same badge language as the
    // ALPR camera but amber so enforcement reads apart from surveillance. Sparse landmarks, so it
    // shares the flock zoom floor; no cones (facing is rarely tagged and matters less here).
    if (style.getImage(SPEEDCAM_IMG) == null) style.addImage(SPEEDCAM_IMG, speedCamBitmap())
    if (style.getSource(SPEEDCAM_SRC) == null) {
        style.addSource(GeoJsonSource(SPEEDCAM_SRC, GeoJsonOptions().withMaxZoom(16)))
        val camSize = Expression.interpolate(
            Expression.linear(), Expression.zoom(),
            Expression.stop(8f, 0.65f),
            Expression.stop(11f, 0.85f),
            Expression.stop(14f, 1.0f),
            Expression.stop(17f, 1.25f),
            Expression.stop(19f, 1.50f),
        )
        val camLayer = SymbolLayer(SPEEDCAM_LAYER, SPEEDCAM_SRC).apply {
            setMinZoom(8f)
            setProperties(
                PropertyFactory.iconImage(SPEEDCAM_IMG),
                PropertyFactory.iconSize(camSize),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(false),
                PropertyFactory.iconPadding(2f),
            )
        }
        style.place(camLayer, MapLayerOrder.speedCameras(StyleStack(style))) // over the callouts, as the Flock badges
    }

    // Live crowdsourced traffic jam lines from Waze (street/neighborhood zoom, drawn below routes).
    if (style.getSource(WAZE_JAMS_SRC) == null) {
        style.addSource(GeoJsonSource(WAZE_JAMS_SRC))
        val jamWidth = Expression.interpolate(
            Expression.linear(), Expression.zoom(),
            Expression.stop(12f, 2.8f),
            Expression.stop(14f, 4.5f),
            Expression.stop(18f, 7.2f),
        )
        val jamCasingWidth = Expression.interpolate(
            Expression.linear(), Expression.zoom(),
            Expression.stop(12f, 4.4f),
            Expression.stop(14f, 6.8f),
            Expression.stop(18f, 10.2f),
        )
        val jamColor = Expression.step(
            Expression.toNumber(Expression.get("level")),
            Expression.literal("#FFB300"),
            Expression.stop(2, Expression.literal("#FB8C00")),
            Expression.stop(3, Expression.literal("#F4511E")),
            Expression.stop(4, Expression.literal("#E53935")),
            Expression.stop(5, Expression.literal("#B71C1C")),
        )
        val jamCasing = LineLayer(WAZE_JAMS_CASING_LAYER, WAZE_JAMS_SRC).apply {
            setMinZoom(13.0f)
            setProperties(
                PropertyFactory.lineColor("#FFFFFF"),
                PropertyFactory.lineOpacity(0.75f),
                PropertyFactory.lineWidth(jamCasingWidth),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
        }
        val jamLine = LineLayer(WAZE_JAMS_LAYER, WAZE_JAMS_SRC).apply {
            setMinZoom(13.0f)
            setProperties(
                PropertyFactory.lineColor(jamColor),
                PropertyFactory.lineOpacity(0.92f),
                PropertyFactory.lineWidth(jamWidth),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
        }
        val anchor = when {
            style.getLayer(ALT_ROUTE_LAYER) != null -> ALT_ROUTE_LAYER
            style.getLayer(ROUTE_LAYER + ROUTE_OUTLINE_SUFFIX) != null -> ROUTE_LAYER + ROUTE_OUTLINE_SUFFIX
            style.getLayer(ROUTE_LAYER) != null -> ROUTE_LAYER
            else -> style.layers.firstOrNull { it is SymbolLayer }?.id
        }
        if (anchor != null) {
            style.addLayerBelow(jamCasing, anchor)
            style.addLayerAbove(jamLine, WAZE_JAMS_CASING_LAYER)
        } else {
            style.addLayer(jamCasing)
            style.addLayer(jamLine)
        }
    }

    // Live crowdsourced reports from Waze: compact dot pins when zoomed out (< 13), full speech-bubble badges when zoomed in (>= 13).
    style.addImage(WAZE_POLICE_IMG, policeBadgeBitmap())
    style.addImage(WAZE_ACCIDENT_IMG, accidentBadgeBitmap())
    style.addImage(WAZE_HAZARD_IMG, hazardBadgeBitmap())
    style.addImage(WAZE_POTHOLE_IMG, potholeBadgeBitmap())
    style.addImage(WAZE_CLOSURE_IMG, closureBadgeBitmap())
    style.addImage(WAZE_JAM_IMG, jamBadgeBitmap())
    style.addImage(WAZE_DOT_POLICE_IMG, wazeDotBitmap(0xFF2196F3.toInt()))
    style.addImage(WAZE_DOT_RED_IMG, wazeDotBitmap(0xFFFF5252.toInt()))
    style.addImage(WAZE_DOT_HAZARD_IMG, wazeDotBitmap(0xFFFFB300.toInt()))
    style.addImage(WAZE_DOT_CLOSURE_IMG, wazeDotBitmap(0xFFFF5252.toInt(), withClosureBar = true))
    if (style.getSource(WAZE_POLICE_SRC) == null) {
        style.addSource(GeoJsonSource(WAZE_POLICE_SRC, GeoJsonOptions().withMaxZoom(16)))
        val dotSize = Expression.interpolate(
            Expression.linear(), Expression.zoom(),
            Expression.stop(7f, 0.56f),
            Expression.stop(10f, 0.68f),
            Expression.stop(12.5f, 0.82f),
        )
        val dotsLayer = SymbolLayer(WAZE_DOTS_LAYER, WAZE_POLICE_SRC).apply {
            setMinZoom(7.0f)
            setMaxZoom(13.0f)
            setProperties(
                PropertyFactory.iconImage(Expression.coalesce(Expression.get("dotIcon"), Expression.literal(WAZE_DOT_POLICE_IMG))),
                PropertyFactory.iconSize(dotSize),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconPadding(1f),
            )
        }
        val policeSize = Expression.interpolate(
            Expression.linear(), Expression.zoom(),
            Expression.stop(13f, 0.88f),
            Expression.stop(15f, 1.06f),
            Expression.stop(17f, 1.24f),
            Expression.stop(19f, 1.42f),
        )
        val policeLayer = SymbolLayer(WAZE_POLICE_LAYER, WAZE_POLICE_SRC).apply {
            setMinZoom(13.0f)
            setProperties(
                PropertyFactory.iconImage(Expression.coalesce(Expression.get("icon"), Expression.literal(WAZE_POLICE_IMG))),
                PropertyFactory.iconSize(policeSize),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconPadding(2f),
            )
        }
        val topBubble = topNavBubbleLayer(style)
        when {
            style.getLayer(SPEEDCAM_LAYER) != null -> style.addLayerAbove(dotsLayer, SPEEDCAM_LAYER)
            style.getLayer(FLOCK_LAYER) != null -> style.addLayerAbove(dotsLayer, FLOCK_LAYER)
            topBubble != null -> style.addLayerAbove(dotsLayer, topBubble)
            style.getLayer(AMBIENT_LAYER) != null -> style.addLayerAbove(dotsLayer, AMBIENT_LAYER)
            else -> style.addLayer(dotsLayer)
        }
        style.addLayerAbove(policeLayer, WAZE_DOTS_LAYER)
    }

    // Canonical GTFS transit stops (Transitous). One icon per station (bays dedupe in the VM);
    // replaces the OSM basemap bus icons wherever this layer has coverage (poi_transit filter flips
    // in applyData). Drawn above the ambient POIs (and above the flock layer, which yields to both).
    if (style.getImage(TRANSIT_STOP_IMG) == null) style.addImage(TRANSIT_STOP_IMG, transitStopBitmap())
    // Stand-ins for the station badges, which PoiIcons.addTo draws from the icon font right after.
    listOf(PoiIcons.STOP_METRO_IMG, PoiIcons.STOP_TRAIN_IMG).forEach { if (style.getImage(it) == null) style.addImage(it, transitStopBitmap()) }
    if (style.getSource(TRANSIT_STOPS_SRC) == null) {
        style.addSource(GeoJsonSource(TRANSIT_STOPS_SRC, GeoJsonOptions().withMaxZoom(18)))
        // Deliberately a touch smaller than the POI markers (stops are dense), but not tiny -
        // the first cut (0.62-1.2) read too small on device (user 2026-07-13).
        val stopSize = transitStopSize(1f)
        style.addLayer(
            SymbolLayer(TRANSIT_STOPS_LAYER, TRANSIT_STOPS_SRC).apply {
                // Bus stops one step closer than the stops are FETCHED (user 2026-09-22, Midtown at
                // 1000 ft was a carpet of bus badges; Google holds them back too). The fetch still
                // starts at TRANSIT_STOPS_MIN_ZOOM (15) on purpose: while stops are loaded the
                // basemap's own OSM bus icons stay hidden, so z15 shows neither instead of the
                // basemap's. Stations show from the fetch on (issue #999), where the basemap's own
                // stations step aside for them.
                setMinZoom(15f)
                setFilter(
                    Expression.any(
                        Expression.neq(Expression.get("kind"), Expression.literal("bus")),
                        Expression.gte(Expression.zoom(), Expression.literal(16f)),
                    ),
                )
                setProperties(
                    // A station where a subway or a train calls wears its glyph; a bus stop the bus.
                    // Stations place first, so their names win a crowded corner (issue #900).
                    PropertyFactory.iconImage(
                        Expression.match(
                            Expression.get("kind"), Expression.literal(TRANSIT_STOP_IMG),
                            Expression.stop("train", PoiIcons.STOP_TRAIN_IMG),
                            Expression.stop("metro", PoiIcons.STOP_METRO_IMG),
                        ),
                    ),
                    PropertyFactory.symbolSortKey(
                        Expression.match(
                            Expression.get("kind"), Expression.literal(2f),
                            Expression.stop("train", 0f), Expression.stop("metro", 1f),
                        ),
                    ),
                    PropertyFactory.iconSize(stopSize),
                    // The flock pattern (2026-07-20, car-screen "icons bump into the text" report):
                    // the badge never yields itself (allowOverlap), but with ignorePlacement TRUE it
                    // also never claimed a collision box, so later-placed labels (ambient POI names,
                    // street names) printed straight under/over it. ignorePlacement FALSE keeps the
                    // badge always-drawn while text finds a clear spot around it.
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(false),
                    PropertyFactory.iconPadding(2f),
                    PropertyFactory.textField(Expression.get("name")),
                    PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                    PropertyFactory.textSize(10.5f),
                    PropertyFactory.textOptional(true),
                    PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
                    PropertyFactory.textOffset(arrayOf(0f, 1.1f)),
                    PropertyFactory.textColor("#7f8ba0"),
                    PropertyFactory.textHaloColor("#0e1626"),
                    PropertyFactory.textHaloWidth(1.1f),
                    // Google-style: bare bus badges, their NAMES only from z17 (user 2026-07-13) -
                    // a stop every block meant a wall of gray text at street zoom. Opacity step,
                    // not a second layer: the label still participates in collision (textOptional
                    // keeps the icon when a name can't fit), it's just invisible until close. A
                    // station's name shows with its badge (issue #999).
                    PropertyFactory.textOpacity(
                        Expression.step(
                            Expression.zoom(),
                            Expression.match(Expression.get("kind"), Expression.literal(0f), Expression.stop("train", 1f), Expression.stop("metro", 1f)),
                            Expression.stop(17f, 1f),
                        ),
                    ),
                )
            },
        )
    }
    // Rail and subway stations from the basemap tiles, from z13 (issue #999). Liberty's own
    // poi_transit layer matches a "rail" class the tiles never carry (they say "railway"), so no
    // station was drawn below the stop badges' street zoom. Under the stop layer and above the
    // ambient places, so a station wins a crowded corner over a shop or a landmark; it steps aside
    // where the stop layer has stations of its own (applyData), and a tap opens it as a stop.
    if (style.getLayer(OSM_STATIONS_LAYER) == null) basemapSrc(style)?.let { src ->
        val metro = Expression.literal(PoiIcons.STOP_METRO_IMG)
        val stations = SymbolLayer(OSM_STATIONS_LAYER, src).withSourceLayer("poi").apply {
            setMinZoom(13f)
            setFilter(osmStationsFilter(covered = false))
            setProperties(
                PropertyFactory.iconImage(
                    Expression.match(
                        Expression.get("subclass"), Expression.literal(PoiIcons.STOP_TRAIN_IMG),
                        Expression.stop("subway", metro), Expression.stop("light_rail", metro), Expression.stop("monorail", metro),
                    ),
                ),
                PropertyFactory.iconSize(osmStationSize(1f)),
                // The busier station first: two points for one station (the Underground and the
                // main line) collide, and the first placed is the one kept.
                PropertyFactory.symbolSortKey(Expression.coalesce(Expression.toNumber(Expression.get("rank")), Expression.literal(99))),
                PropertyFactory.iconPadding(2f),
                PropertyFactory.textField(osmStationTextField()),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textSize(11f),
                PropertyFactory.textMaxWidth(8f),
                PropertyFactory.textOptional(true),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
                PropertyFactory.textOffset(arrayOf(0f, 1.1f)),
                PropertyFactory.textColor("#7f8ba0"),
                PropertyFactory.textHaloColor("#0e1626"),
                PropertyFactory.textHaloWidth(1.1f),
            )
        }
        style.place(stations, MapLayerOrder.osmStations(StyleStack(style)))
    }
    if (style.getSource(ACCURACY_SRC) == null) {
        style.addSource(GeoJsonSource(ACCURACY_SRC, GeoJsonOptions().withMaxZoom(14)))
        // The accuracy halo: a translucent disc drawn at the fix's REAL uncertainty radius, so an
        // approximate-only permission (or a weak network fix) reads as "somewhere in this
        // blob" instead of a falsely-precise dot. A polygon in meters, so it scales with zoom.
        style.addLayer(
            FillLayer(ACCURACY_LAYER, ACCURACY_SRC).withProperties(
                PropertyFactory.fillColor("#4285F4"),
                // 0.22 + a real edge line: 0.12-0.15 vanished into the dark basemap's own blue.
                PropertyFactory.fillOpacity(0.22f),
            ),
        )
        style.addLayer(
            LineLayer(ACCURACY_LAYER + "-edge", ACCURACY_SRC).withProperties(
                PropertyFactory.lineColor("#4285F4"),
                PropertyFactory.lineOpacity(0.8f),
                PropertyFactory.lineWidth(1.5f),
            ),
        )
    }
    if (style.getSource(ME_SRC) == null) {
        // The full tile depth, unlike the other point sources: a point is placed on its tile's grid,
        // and at z12 that grid is about 0.9 m, so the moving dot stepped from one grid point to the
        // next, 13 px at z19 and 30 px past z20, while the map under it held still. One point costs
        // nothing to re-cut.
        style.addSource(GeoJsonSource(ME_SRC, GeoJsonOptions().withMaxZoom(22)))
        // Heading beam first so it sits BENEATH the dot (Google order): the
        // translucent cone fans out from under the dot in the facing direction.
        style.addLayer(
            SymbolLayer(ME_ARROW_LAYER, ME_SRC).withProperties(
                PropertyFactory.iconImage(ME_ARROW_IMG),
                PropertyFactory.iconRotate(Expression.get("bearing")),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            ),
        )
        // The location dot on top — Google's location blue with a white ring.
        style.addLayer(
            CircleLayer(ME_LAYER, ME_SRC).withProperties(
                PropertyFactory.circleColor("#4285F4"),
                PropertyFactory.circleRadius(7f),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
                PropertyFactory.circleStrokeWidth(3f),
            ),
        )
    }

    // Highlight dot for the step being previewed from the directions list.
    if (style.getSource(PREVIEW_SRC) == null) {
        style.addSource(GeoJsonSource(PREVIEW_SRC))
        style.addLayer(
            CircleLayer(PREVIEW_LAYER, PREVIEW_SRC).withProperties(
                PropertyFactory.circleColor("#1F6FEB"),
                PropertyFactory.circleRadius(9f),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
                PropertyFactory.circleStrokeWidth(3f),
            ),
        )
    }
}

/**
 * Subtle terrain relief like Google Maps, from the keyless open **terrarium** DEM
 * (AWS Open Data — no key; native fetch, so no CORS concern). Inserted just under
 * the road layers so roads + labels stay crisp on top, and capped at z16 so it's
 * terrain context for the overview/regional view and gone at street level. The
 * per-theme colors/strength are set in [applyLight]/[applyDark]. Verified in a
 * MapLibre GL JS harness before shipping (same render engine as MapLibre Native).
 */
private fun ensureHillshade(style: Style) {
    if (style.getSource(DEM_SRC) == null) {
        val tiles = TileSet("2.2.0", TERRARIUM_TILES)
        tiles.encoding = "terrarium" // else MapLibre decodes the elevation as mapbox-RGB → garbage
        style.addSource(RasterDemSource(DEM_SRC, tiles, 256))
    }
    if (style.getLayer(HILLSHADE_LAYER) == null) {
        val hs = HillshadeLayer(HILLSHADE_LAYER, DEM_SRC).withProperties(
            PropertyFactory.hillshadeExaggeration(0.32f),
            PropertyFactory.hillshadeShadowColor(arrayOf("#6b7280")),
            PropertyFactory.hillshadeHighlightColor(arrayOf("#ffffff")),
            PropertyFactory.hillshadeAccentColor("#9aa0a6"),
            // OFF by default (Google doesn't shade terrain unless you ask) - the Topography toggle
            // flips it via ensureTopography. Added hidden so a fresh style starts flat.
            PropertyFactory.visibility(Property.NONE),
        )
        hs.setMaxZoom(16f)
        // Below the first road layer → above water/landuse (so terrain shades the
        // land) but under roads + labels (which stay readable).
        style.place(hs, MapLayerOrder.hillshade(StyleStack(style)))
    }
}

/** Show/hide the terrain-relief hillshade per the Settings > Map "Topography" toggle. Mirrors
 *  ensureTraffic/ensureTransit: called from applyData on every recomposition, so flipping the pref
 *  re-applies without a style reload. The DEM raster + layer already exist (ensureHillshade); this
 *  only flips visibility, so turning it OFF costs nothing and stops the DEM tiles fetching. */
private fun ensureTopography(style: Style, on: Boolean) {
    style.getLayer(HILLSHADE_LAYER)?.setProperties(
        PropertyFactory.visibility(if (on) Property.VISIBLE else Property.NONE),
    )
}

/** Toggle Google's live-traffic raster overlay. Inserted below the route line +
 *  labels so they stay on top; keyless public tiles, removed cleanly when off. */
private const val NAV_ROADLABEL_LAYER = MapLayerOrder.NAV_LABELS
private const val NAV_ROADLABEL_MINOR_LAYER = MapLayerOrder.NAV_LABELS_MINOR
/** Camera badges the nav street bubbles must never cover (see topNavBubbleLayer). */
private val CAMERA_BADGE_LAYERS = setOf(FLOCK_LAYER, FLOCK_CLUSTER_LAYER, SPEEDCAM_LAYER, WAZE_POLICE_LAYER, WAZE_DOTS_LAYER)

/** The highest nav street-bubble layer on the map, or null; camera badges are added above it. */
private fun topNavBubbleLayer(style: Style): String? =
    style.layers.lastOrNull { it.id == NAV_ROADLABEL_LAYER || it.id == NAV_ROADLABEL_MINOR_LAYER }?.id
// The cross-street bubbles are POINTS we compute (2026-09-16): one per crossing street, placed a
// short way up that street from where it meets the route. Line-center placement on the basemap's
// road-name lines put a bubble at the middle of the street's piece in the tile, often a block or
// more from the route ("I want them near our actual path", user drive 2026-09-16).
private const val NAV_XLABEL_SRC = "vela-nav-xlabels-src"
private const val NAV_XLABEL_AT_PROP = "atM" // the callout's distance along the route; passed ones are filtered out
// A passed callout rides the map down the screen until its tail reaches the nav bar (or it leaves
// the side of the screen), then fades over NAV_XLABEL_FADE_MS (2026-09-25, user: bubbles vanished
// too early and all at once; the old filter dropped each one 12 m BEFORE its crossing, on a 2 s
// tick). NAV_XLABEL_DROP_BEHIND_M is only the backstop for a callout the projection never judges
// off screen. The fade layer is filled NAV_XLABEL_HANDOFF_MS before the main layer lets go, so the
// two overlap for a beat instead of leaving a gap (the first cut flickered: the main layer dropped
// the bubble, then the fade layer drew it again a few frames later).
private const val NAV_XLABEL_DROP_BEHIND_M = 600.0
private const val NAV_XLABEL_FADE_MS = 1_200L
private const val NAV_XLABEL_HANDOFF_MS = 250L
private const val NAV_XLABEL_TICK_MS = 80L
private const val NAV_XLABEL_FADE_SRC = "vela-nav-xlabels-fade-src"
private const val NAV_ROADLABEL_FADE_LAYER = "vela-nav-roadlabels-fade"
private var navLabelFeatures: List<Feature> = emptyList() // the uploaded callouts, for the fade hand-off
private val navLabelFading = ArrayList<Pair<Feature, Long>>() // callouts fading out, with their start time
private var navLabelFadeAlpha = -1f
private var navLabelCutAt = -1e12 // the main layers show callouts with atM above this
private var navLabelPendingCut = -1e12 // handed to the fade layer, main layer lets go at [navLabelPendingAt]
private var navLabelPendingAt = 0L
private val navLabelHanded = ArrayList<Pair<String, Double>>() // (name, atM) already handed off this drive
private const val NAV_XLABEL_OFFSET_M = 35.0
// Tried in turn until the bubble clears the route. The rungs are close together on purpose: the
// clearance a given step buys depends on the angle the street crosses at, and a coarse ladder
// overshot a perpendicular street by a whole block to win a few meters.
private val NAV_XLABEL_OFFSETS = doubleArrayOf(1.0, 1.4, 1.8, 2.4, 3.0)
// CLEARANCE IS MEASURED TO THE BUBBLE'S ANCHOR, WHICH IS THE TIP OF ITS TAIL - the chip body sits
// above that point and is far wider than it, so the gap on screen is always smaller than the number
// here, and more so with the camera tilted. 30 m measured clear still drew chips over the blue line
// (user drive 2026-09-19). These are deliberately a walk-back and not a reset: the callouts were
// moved close to the route on purpose in 2026-09-16, because line-center placement had been putting
// them a block away, and the fix for overlap is a few more meters, not the old behavior.
private const val NAV_XLABEL_CLEAR_M = 44.0
/** The cross-street bubbles' distances in meters ([NAV_XLABEL_OFFSET_M], [NAV_XLABEL_CLEAR_M],
 *  [NAV_XLABEL_MIN_CLEAR_M], [NAV_XLABEL_AVOID_M]) are multiplied by a level [XLabelScale] picks
 *  from the camera's zoom, checked every [NAV_XLABEL_RESCALE_MS]. On a new level the bubbles are
 *  placed again from the street shapes of the last pass, so it is arithmetic. */
private const val NAV_XLABEL_RESCALE_MS = 500L
/** The `xlabelFixed` dial: the bubbles at the fixed meters at every zoom, for A/B. */
private fun xlabelFixed() = app.vela.ui.AppTune.localOn("xlabelFixed")
private const val NAV_XLABEL_AVOID_M = 30.0 // a callout anchor no nearer a drawn light, stop sign or camera
private const val NAV_XLABEL_MIN_CLEAR_M = 26.0 // below this the bubble would sit on the driven road

/** Google-style floating road labels during NAV: horizontal, viewport-aligned name chips over the
 *  roads you're crossing or driving beside - far more legible than the line-following basemap
 *  labels, especially with the camera tilted (user 2026-07-16). A heavy rounded halo gives the
 *  chip look; LINE_CENTER placement puts one per road with the collision engine decluttering. */
/** The basemap business-POI tiers' filters. Browse mode = the rank bands with vegetation excluded
 *  (Google keeps forests flat color). During NAV [fuelOnly] narrows all three tiers to gas
 *  stations - the one POI class worth glancing at mid-drive (user 2026-07-17); everything else
 *  is clutter over the route. applyData flips the filter with navMode (identity-gated by
 *  lastPoiFuelOnly); ensureLayers seeds the browse form on every style load. */
private fun applyPoiTierFilters(style: Style, fuelOnly: Boolean) = applyPoiTierFilters(StyleHost(style), fuelOnly, namedOnly = true)

/** The basemap's place icon tiers: vegetation left out, and only fuel during a drive. Takes the
 *  style through [StyleLayers] so the car map runs the same filters. [namedOnly] keeps places
 *  with no name out, as the palette's pass leaves a freshly loaded style; the phone and the car
 *  both pass it, or every filter change (a drive starting or ending) would draw a bare icon for
 *  each nameless place until the palette ran again. Nameless car parks have their own layer. */
internal fun applyPoiTierFilters(style: StyleLayers, fuelOnly: Boolean, namedOnly: Boolean = false) {
    val isPoint = Expression.match(
        Expression.geometryType(), Expression.literal(false),
        Expression.stop("Point", true), Expression.stop("MultiPoint", true),
    )
    val named = Expression.has("name")
    if (fuelOnly) {
        val fuel = Expression.eq(Expression.get("class"), Expression.literal("fuel"))
        listOf("poi_r1", "poi_r7", "poi_r20").forEach { id ->
            (style.getLayer(id) as? SymbolLayer)?.setFilter(if (namedOnly) Expression.all(isPoint, fuel, named) else Expression.all(isPoint, fuel))
        }
        return
    }
    // VEGETATION, not DESTINATIONS (user 2026-09-18: a named park drew no icon and no label at
    // all). This list exists so a forest does not become icon confetti, and it used to hold `park`
    // and `garden` as well - which deleted parks from the map outright, because the open places
    // bake EXCLUDES the park category on the grounds that OSM has parks, and this filter then threw
    // away OSM's. Two reasonable decisions that between them left a hole. A named park is a place
    // people go and Google labels it; a wood, a tree or a patch of grass is scenery.
    val veg = Expression.match(
        Expression.get("class"), Expression.literal(false),
        Expression.stop("wood", true),
        Expression.stop("forest", true), Expression.stop("tree", true),
        Expression.stop("grass", true), Expression.stop("wetland", true),
    )
    fun tier(id: String, lo: Int, hi: Int?) {
        val parts = mutableListOf(isPoint, Expression.gte(Expression.get("rank"), Expression.literal(lo)), Expression.not(veg))
        if (poiTiersSkipBikeRental) parts += Expression.neq(Expression.get("class"), Expression.literal("bicycle_rental"))
        if (hi != null) parts += Expression.lt(Expression.get("rank"), Expression.literal(hi))
        if (osmHideBusiness) parts += Expression.not(Expression.`in`(Expression.get("class"), Expression.literal(OSM_BUSINESS_CLASSES)))
        if (osmPoiExclude.isNotEmpty()) parts += Expression.not(Expression.`in`(Expression.get("name"), Expression.literal(osmPoiExclude.toTypedArray<Any>())))
        if (namedOnly) parts += named
        (style.getLayer(id) as? SymbolLayer)?.setFilter(Expression.all(*parts.toTypedArray()))
    }
    tier("poi_r1", 1, 7)
    tier("poi_r7", 7, 20)
    tier("poi_r20", 20, null)
}

/** OSM fills in what the open places layer lacks (2026-09-15). The poi tiers used to hide
 *  outright while an open source covered the view, which also hid every business Overture does
 *  not have (an OSM-only museum vanished in Vela-data mode). Now they stay up and this drops, by
 *  name, the OSM points that an open feature within 80 m already draws: the open features in the
 *  loaded tiles keyed by their first two significant words, then every basemap `poi` point whose
 *  name (or its name:latin / name_en) keys to one of them nearby goes on [osmPoiExclude] and the
 *  tier filters re-apply. Runs on camera idle, debounced; cheap next to a fan-out, and a no-op
 *  when nothing changed. Without open sources the list clears so the tiers draw as before. */
private fun osmFillIn(map: MapLibreMap, style: Style) {
    // A rendered-feature query costs tens of milliseconds on the main thread in a dense view even
    // when it returns nothing (measured 37-55 ms with the layers hidden), so skip it when there is
    // nothing to test and THROTTLE it otherwise: once per 2.5 s at most, and only after the camera
    // has moved a fifth of the screen or changed zoom by 0.4. Idle fires after every tile load too.
    if ((style.getLayer("poi_r1") as? SymbolLayer)?.visibility?.value == Property.NONE) return
    val cam = map.cameraPosition
    val now = android.os.SystemClock.elapsedRealtime()
    val tgt = cam.target
    if (tgt != null && !fillLast[0].isNaN()) {
        val movedPx = kotlin.math.hypot(
            (tgt.latitude - fillLast[0]) * 111_320.0,
            (tgt.longitude - fillLast[1]) * 111_320.0 * kotlin.math.cos(Math.toRadians(tgt.latitude)),
        ) / map.projection.getMetersPerPixelAtLatitude(tgt.latitude)
        val dz = kotlin.math.abs(cam.zoom - fillLast[2])
        if (now - fillLastAt[0] < 2_500L || (movedPx < map.width / 5f && dz < 0.4)) return
    }
    if (tgt != null) { fillLast[0] = tgt.latitude; fillLast[1] = tgt.longitude; fillLast[2] = cam.zoom; fillLastAt[0] = now }
    val openLayers = style.layers.map { it.id }.filter { it.startsWith("vela-places-") && !it.startsWith("vela-places-dots-") } // icons
    if (openLayers.isEmpty() || map.cameraPosition.zoom < 12.0) {
        if (osmPoiExclude.isNotEmpty() && style.sources.none { it.id.startsWith("vela-places-src-") }) {
            osmPoiExclude = emptyList(); applyPoiTierFilters(style, lastPoiFuelOnly ?: false)
        }
        return
    }
    val poiLayers = OSM_POI_LAYERS.filter { style.getLayer(it) != null }
    if (poiLayers.isEmpty()) return
    val box = RectF(0f, 0f, map.width, map.height)
    // VIEWPORT ONLY, and only what is DRAWN (2026-09-16). The first cut asked querySourceFeatures
    // for every feature in every loaded tile on both sources, which marshals thousands of features
    // across JNI and stalled the main thread up to 169 ms per settle in downtown Davis (measured:
    // 47 map frames over 33 ms in a pan-and-zoom sequence there, 8 over farmland). Rendered queries
    // return what is on screen, and an OSM point already excluded is no longer drawn, so it is
    // never tested again.
    val osm = runCatching { map.queryRenderedFeatures(box, *poiLayers.toTypedArray()) }.getOrNull().orEmpty()
    if (osm.isEmpty()) return
    val open = HashMap<String, ArrayList<LatLng>>()
    // With OSM's businesses shown (osmBusinessesOn), every open icon can twin one, so the open side
    // is the whole icon set; otherwise only the groups an OSM non-business point can match.
    val nonBusiness = Expression.`in`(Expression.get("group"), Expression.literal(OPEN_NONBUSINESS_GROUPS))
    val openRendered = if (osmBusinessesOn && !osmHideBusiness) {
        runCatching { map.queryRenderedFeatures(box, *openLayers.toTypedArray()) }.getOrNull()
    } else {
        runCatching { map.queryRenderedFeatures(box, nonBusiness, *openLayers.toTypedArray()) }.getOrNull()
    }
    openRendered?.forEach { f ->
        val pt = f.geometry() as? Point ?: return@forEach
        val n = f.getStringProperty("name") ?: return@forEach
        open.getOrPut(fillKey(n)) { ArrayList() } += LatLng(pt.latitude(), pt.longitude())
    }
    if (open.isEmpty()) return
    val already = osmPoiExclude.toHashSet()
    val add = LinkedHashSet<String>()
    osm.forEach { f ->
        val pt = f.geometry() as? Point ?: return@forEach
        val n = f.getStringProperty("name") ?: return@forEach
        if (n in already) return@forEach
        val ll = LatLng(pt.latitude(), pt.longitude())
        val keys = sequenceOf(n, f.getStringProperty("name:latin"), f.getStringProperty("name_en")).filterNotNull().map(::fillKey).distinct()
        // A place that covers ground (a golf course, a park, a campus) has its OSM point at the
        // middle of its outline and its open-data point at the clubhouse or the gate, hundreds of
        // meters apart: the same name within OSM_AREA_TWIN_M is still one place.
        val reach = if (f.getStringProperty("class") in OSM_AREA_CLASSES) OSM_AREA_TWIN_M else 80.0
        if (keys.any { k -> open[k]?.any { it.distanceTo(ll) < reach } == true }) add += n
    }
    // GROW-ONLY within a source set (the overlay effect resets it). Every setFilter makes MapLibre
    // re-lay the whole poi source, so the filter changes only when something new turns up, never
    // just because the camera moved and a different set of names is in view.
    if (add.isEmpty()) return
    osmPoiExclude = (osmPoiExclude + add).takeLast(OSM_EXCLUDE_MAX)
    applyPoiTierFilters(style, lastPoiFuelOnly ?: false)
}

private val OSM_POI_LAYERS = listOf("poi_r1", "poi_r7", "poi_r20")
/** The basemap's unnamed car parks, shown where the tiers hide (issue #935). */
private const val OSM_PARKING_LAYER = "vela-osm-parking"
private var lastOsmParkVis: String? = null
// Basemap point classes that stand for an AREA, and how far such a point may sit from the open
// place of the same name and still be it.
private val OSM_AREA_CLASSES = setOf("golf", "park", "stadium", "cemetery", "zoo", "college", "school", "hospital", "campsite", "garden")
private const val OSM_AREA_TWIN_M = 1500.0
// OSM classes that are BUSINESSES (the style's food/shop/lodging/fuel groups plus the commercial
// health and money classes). Under the open places layer these stay hidden outright, the way all
// OSM places did before 2026-09-15: Overture, AllThePlaces and (in Both) Google cover businesses
// far better than OSM, and deduping them by name at runtime was the settle-time stall. What OSM
// keeps drawing is everything else - museums, attractions, parks, schools, civic buildings,
// places of worship, transit - which is where OSM is the better, sometimes the only, source.
private val OSM_BUSINESS_CLASSES = arrayOf(
    "restaurant", "fast_food", "cafe", "bar", "pub", "food_court", "ice_cream", "bakery", "food", "beer", "deli", "confectionery",
    "shop", "grocery", "supermarket", "convenience", "clothing_store", "mall", "department_store", "jewelry", "gift", "books",
    "furniture", "hardware", "florist", "mobile_phone", "optician", "hairdresser", "laundry", "butcher", "greengrocer",
    "marketplace", "car", "bicycle", "outdoor", "chemist", "shoes", "toys", "alcohol_shop", "car_repair", "beauty",
    "lodging", "fuel", "pharmacy", "doctors", "dentist", "veterinary", "clinic", "bank", "atm", "fitness_centre",
)
// Icon groups of the open places that CAN twin an OSM non-business point (the open side of the
// small runtime dedupe that remains).
private val OPEN_NONBUSINESS_GROUPS = arrayOf("culture", "civic", "edu", "sport", "health", "park", "default")
private var osmHideBusiness = false
/** The covering places archive is a ONE-SET bake (its tiles carry OSM's parks, temples, schools and
 *  museums, ranked and budgeted with the shops): the basemap's own copy of those points (Liberty's
 *  poi_r*) hides outright. In Shinjuku those layers were half the frame cost of a pan on a 4a. */
private var osmOneSet = false
private var osmBusinessesOn = false // the "OpenStreetMap shops too" setting, read by osmFillIn
private var ambientClosedNow: List<MapMarker> = emptyList() // latest composition's ambientClosed, read by the twin pass
private var openPlaceClosedCb: (String) -> Unit = {}
private val fillLast = doubleArrayOf(Double.NaN, Double.NaN, Double.NaN) // lat, lng, zoom of the last fill-in pass
private val fillLastAt = longArrayOf(0L)
private const val OSM_EXCLUDE_MAX = 1500
private fun fillKey(n: String): String =
    n.lowercase().replace(NAME_PUNCT, " ").split(NAME_SPACES).filter { it.length > 1 }.take(2).joinToString(" ")

/** The Google-style nav road-name BUBBLE: a rounded chip with a pointer tail at the bottom,
 *  registered as a STRETCHABLE style image (stretch zones skip the corners AND the tail so
 *  icon-text-fit can widen the body around any street name without smearing either). One
 *  bitmap per theme; addImage with the same id replaces, so a theme flip just re-registers. */
/** A route time bubble: the nav callout's chip-with-tail in a given fill, registered stretchable
 *  with the same zones so icon-text-fit widens it around any label. */
private fun addRouteBubbleImage(st: Style, id: String, fill: Int, edge: Int, d: Float) {
    val w = (46 * d).toInt(); val bodyH = 26 * d; val h = (bodyH + 7 * d).toInt(); val r = 8 * d
    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val inset = 0.8f * d
    val cx = w / 2f
    val p = android.graphics.Path().apply { addRoundRect(android.graphics.RectF(inset, inset, w - inset, bodyH), r, r, android.graphics.Path.Direction.CW) }
    val tail = android.graphics.Path().apply { moveTo(cx - 5.5f * d, bodyH - 2 * d); lineTo(cx + 5.5f * d, bodyH - 2 * d); lineTo(cx, h - inset); close() }
    p.op(tail, android.graphics.Path.Op.UNION)
    c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = fill })
    c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.1f * d; color = edge })
    st.addImage(
        id, bmp,
        listOf(
            org.maplibre.android.maps.ImageStretches(r + d, cx - 7 * d),
            org.maplibre.android.maps.ImageStretches(cx + 7 * d, w - r - d),
        ),
        listOf(org.maplibre.android.maps.ImageStretches(r + d, bodyH - r - d)),
        org.maplibre.android.maps.ImageContent(8 * d, 4 * d, w - 8 * d, bodyH - 4 * d),
    )
}

/** The callout chip with its tail under the middle, or, with [tail] -1 or 1, under its left or right
 *  end ([NAV_TURN_TAIL_DP] in from the edge), for a bubble that reaches right or left of its tail. */
private fun navBubbleBitmap(dark: Boolean, d: Float, green: Boolean = false, blue: Boolean = false, tail: Int = 0): android.graphics.Bitmap {
    val w = (46 * d).toInt()
    val body = 26 * d
    val h = (body + 7 * d).toInt() // + tail
    val r = 8 * d
    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val inset = 0.8f * d
    val rect = android.graphics.RectF(inset, inset, w - inset, body)
    val cx = w / 2f
    // One united path (chip + tail) so the outline strokes the whole teardrop cleanly.
    val p = android.graphics.Path().apply { addRoundRect(rect, r, r, android.graphics.Path.Direction.CW) }
    val tailPath = android.graphics.Path().apply {
        when {
            tail < 0 -> { val x = NAV_TURN_TAIL_DP * d; moveTo(x, body - 2 * d); lineTo(x + 9 * d, body - 2 * d); lineTo(x, h - inset) }
            tail > 0 -> { val x = w - NAV_TURN_TAIL_DP * d; moveTo(x - 9 * d, body - 2 * d); lineTo(x, body - 2 * d); lineTo(x, h - inset) }
            else -> { moveTo(cx - 5.5f * d, body - 2 * d); lineTo(cx + 5.5f * d, body - 2 * d); lineTo(cx, h - inset) }
        }
        close()
    }
    p.op(tailPath, android.graphics.Path.Op.UNION)
    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = when {
            // The exit callout wears the green of the signs on the road.
            green -> 0xFF14713C.toInt()
            // The turn callout wears the route's blue.
            blue -> 0xFF1A66D9.toInt()
            dark -> 0xFF3D4B63.toInt()
            else -> 0xFFFFFFFF.toInt()
        }
    }
    val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * d
        color = when {
            green -> 0xFFE8F5EC.toInt()
            blue -> 0xFFE8F0FE.toInt()
            dark -> 0xFF6B7C96.toInt()
            else -> 0xFFAEB7C2.toInt()
        }
    }
    c.drawPath(p, fill)
    c.drawPath(p, edge)
    return bmp
}

private const val NAV_BUBBLE_IMG = "vela-nav-bubble"
private const val NAV_EXIT_BUBBLE_IMG = "vela-nav-exit-bubble"
private const val NAV_EXIT_SRC = "vela-nav-exit-src"
private const val NAV_EXIT_LAYER = "vela-nav-exit"
private const val NAV_SHIELD_SRC = "vela-nav-shields-src"
private const val NAV_SHIELD_LAYER = MapLayerOrder.NAV_SHIELDS // "vela-nav-": kept through turns, hidden in the overview

/** The route shield layer: the basemap's shield images (RoadShields.install), upright, under the
 *  signs and the callouts so those win a collision. */
private fun ensureNavShieldLayer(style: Style) {
    if (style.getSource(NAV_SHIELD_SRC) == null) style.addSource(GeoJsonSource(NAV_SHIELD_SRC))
    if (style.getLayer(NAV_SHIELD_LAYER) != null) return
    val layer = SymbolLayer(NAV_SHIELD_LAYER, NAV_SHIELD_SRC).withProperties(
        PropertyFactory.iconImage(Expression.get("icon")),
        PropertyFactory.iconSize(1f),
        PropertyFactory.textField(Expression.get("text")),
        PropertyFactory.textSize(11f),
        PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
        PropertyFactory.textHaloWidth(0f),
        PropertyFactory.textColor(
            Expression.switchCase(Expression.get("light"), Expression.color(android.graphics.Color.WHITE), Expression.color(0xFF202124.toInt())),
        ),
        // The Interstate's number sits in the blue, under the red band (as on the basemap's).
        PropertyFactory.textOffset(
            Expression.switchCase(Expression.get("light"), Expression.literal(arrayOf(0f, 0.22f)), Expression.literal(arrayOf(0f, 0f))),
        ),
        PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
        PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_VIEWPORT),
        PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
        PropertyFactory.textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_VIEWPORT),
        PropertyFactory.iconPadding(6f),
        PropertyFactory.iconOptional(false),
        PropertyFactory.textOptional(false),
    ).apply { minZoom = 11f }
    style.place(layer, MapLayerOrder.routeShields(StyleStack(style)))
}

private const val NAV_TURN_BUBBLE_IMG = "vela-nav-turn-bubble"
private const val NAV_TURN_BUBBLE_R_IMG = "vela-nav-turn-bubble-r" // tail at its left end: reaches right
private const val NAV_TURN_BUBBLE_L_IMG = "vela-nav-turn-bubble-l" // tail at its right end: reaches left
// The side-tailed bubble's tail, in from its end: just past the 8 dp corner.
private const val NAV_TURN_TAIL_DP = 9f
private const val NAV_TURN_SRC = "vela-nav-turn-src"
private const val NAV_TURN_LAYER = MapLayerOrder.NAV_TURN
/** How far the turn bubble moves off a corner with a light, stop sign or camera on it, dp. */
private const val NAV_TURN_NUDGE_DP = 32.0
private const val NAV_TURN_CARD_LAYER = MapLayerOrder.NAV_TURN_CARD
private const val NAV_TURN_CARD_IMG = "vela-nav-turn-card" // + "-" + side: the bubble of a turn at a light or stop sign
private const val NAV_TURN_CARD_PROP = "card" // that image's id, on the feature of a turn at a light or stop sign
private const val NAV_TURN_TEXT_DP = 13.5f // the turn bubble's text size
private const val NAV_TURN_MAX_EM = 12f // the turn bubble's line width limit for the name, em
// The turn bubble's room check (turnCalloutSide): text padding and tail, the gap kept to the
// screen's edge, how much more room its own side needs before it goes back, and how often.
private const val NAV_TURN_BUBBLE_PAD_DP = 18f
private const val NAV_TURN_EDGE_DP = 8f
private const val NAV_TURN_BACK_SLACK_DP = 16f
private const val NAV_TURN_SIDE_TICK_MS = 150L

private var lastNavLabelKey: Any? = null // self-gate: (on, dark, exclude) - nulled on style reload

/** Below this camera zoom the nav road-name pass does not run (see the pass). The nav camera's own
 *  floor is 15.5 and the callouts fade in from 15, so nothing is lost. */
private const val NAV_LABEL_PASS_MIN_ZOOM = 14.6
/** Below this camera zoom the voice search's retry reads no street names from the map (see
 *  [streetNamesNear]). */
private const val STREET_NAMES_MIN_ZOOM = 12.0
/** Measuring only: `adb shell setprop debug.vela.navLabelProbe true` runs the pass at any zoom. */
private val NAV_LABEL_PASS_PROBE: Boolean by lazy {
    runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.vela.navLabelProbe") == "true" }.getOrDefault(false)
}
private val NAV_LABEL_MAJOR_CLASSES = arrayOf("motorway", "trunk", "primary", "secondary")
private val NAV_LABEL_SLOW_CLASSES = arrayOf("tertiary", "minor")

/** A street name folded so two spellings of one street match: street and direction words short,
 *  lowercased (`RoadNameShort.compareForm`). */
internal fun xlabelKey(name: String): String = app.vela.core.util.RoadNameShort.compareForm(name).lowercase()

/** Where [line] meets the route [window] (the first proper crossing in route order, else a
 *  T-junction endpoint within [touchM]), moved along the street by a rung of [NAV_XLABEL_OFFSETS] x
 *  [NAV_XLABEL_OFFSET_M], on whichever side gives the most clearance from the route, as (lng, lat). Null when the street does not meet the window.
 *  Planar maths at the window's latitude: at a few hundred meters the error is centimeters. */
private fun crossLabelPoint(line: List<Pair<Double, Double>>, window: List<LatLng>, touchM: Double = 25.0, avoid: List<LatLng> = emptyList(), scale: Double = 1.0, keep: XLabelPick? = null): XLabelPick? {
    if (line.size < 2 || window.size < 2) return null
    val k = Math.cos(Math.toRadians(window[0].lat)) * 111_320.0 // meters per degree of longitude
    val m = 111_320.0 // per degree of latitude
    fun x(lng: Double) = lng * k
    fun y(lat: Double) = lat * m
    // Street as meters, with cumulative length.
    val px = DoubleArray(line.size) { x(line[it].first) }
    val py = DoubleArray(line.size) { y(line[it].second) }
    val cum = DoubleArray(line.size)
    for (i in 1 until line.size) cum[i] = cum[i - 1] + Math.hypot(px[i] - px[i - 1], py[i] - py[i - 1])
    var hitAt = -1.0 // position along the street, meters
    loop@ for (j in 1 until window.size) {
        val ax = x(window[j - 1].lng); val ay = y(window[j - 1].lat)
        val bx = x(window[j].lng); val by = y(window[j].lat)
        for (i in 1 until line.size) {
            val cx = px[i - 1]; val cy = py[i - 1]; val dx = px[i]; val dy = py[i]
            val den = (bx - ax) * (dy - cy) - (by - ay) * (dx - cx)
            if (den == 0.0) continue
            val t = ((cx - ax) * (dy - cy) - (cy - ay) * (dx - cx)) / den
            val u = ((cx - ax) * (by - ay) - (cy - ay) * (bx - ax)) / den
            if (t in 0.0..1.0 && u in 0.0..1.0) { hitAt = cum[i - 1] + u * (cum[i] - cum[i - 1]); break@loop }
        }
    }
    fun distToWindow(qx: Double, qy: Double): Double {
        var best = Double.MAX_VALUE
        for (j in 1 until window.size) {
            val ax = x(window[j - 1].lng); val ay = y(window[j - 1].lat)
            val bx = x(window[j].lng); val by = y(window[j].lat)
            val ddx = bx - ax; val ddy = by - ay
            val len2 = ddx * ddx + ddy * ddy
            val t = if (len2 == 0.0) 0.0 else (((qx - ax) * ddx + (qy - ay) * ddy) / len2).coerceIn(0.0, 1.0)
            best = minOf(best, Math.hypot(ax + t * ddx - qx, ay + t * ddy - qy))
        }
        return best
    }
    if (hitAt < 0) {
        // T-junction: the end that touches the route.
        if (distToWindow(px[0], py[0]) <= touchM) hitAt = 0.0
        else if (distToWindow(px.last(), py.last()) <= touchM) hitAt = cum.last()
        else return null
    }
    fun at(pos: Double): Pair<Double, Double> {
        val p = pos.coerceIn(0.0, cum.last())
        var i = 1
        while (i < cum.size - 1 && cum[i] < p) i++
        val seg = cum[i] - cum[i - 1]
        val f = if (seg == 0.0) 0.0 else (p - cum[i - 1]) / seg
        return (px[i - 1] + f * (px[i] - px[i - 1])) to (py[i - 1] + f * (py[i] - py[i - 1]))
    }
    // Either side of the route, whichever clears it best, and farther out when the near offset
    // still leaves the bubble over the road (user 2026-09-17: callouts clipped the driven road).
    // The first candidate with real clearance wins; otherwise the farthest one does.
    // Drawn street furniture (lights, stop signs, cameras), in the same meters: a candidate this
    // close to one is skipped, since the chip would sit on it (2026-10-03; lights are often on a
    // corner, not the junction's middle, so the far side of the street is usually clear).
    val ax = DoubleArray(avoid.size) { x(avoid[it].lng) }
    val ay = DoubleArray(avoid.size) { y(avoid[it].lat) }
    fun nearFurniture(qx: Double, qy: Double): Boolean {
        for (i in ax.indices) if (Math.hypot(ax[i] - qx, ay[i] - qy) < NAV_XLABEL_AVOID_M * scale) return true
        return false
    }
    // The side and rung the street had: kept while the bubble still clears the route.
    if (keep != null && keep.rung in NAV_XLABEL_OFFSETS.indices) {
        val p = at(hitAt + keep.side * NAV_XLABEL_OFFSET_M * NAV_XLABEL_OFFSETS[keep.rung] * scale)
        if (!nearFurniture(p.first, p.second) && distToWindow(p.first, p.second) >= NAV_XLABEL_MIN_CLEAR_M * scale) {
            return XLabelPick(p.first / k, p.second / m, keep.side, keep.rung)
        }
    }
    var best: Pair<Double, Double>? = null
    var bestClear = -1.0
    var bestSide = 1
    var bestRung = 0
    for ((rung, mult) in NAV_XLABEL_OFFSETS.withIndex()) {
        for (side in intArrayOf(-1, 1)) {
            val p = at(hitAt + side * NAV_XLABEL_OFFSET_M * mult * scale)
            if (nearFurniture(p.first, p.second)) continue
            val clear = distToWindow(p.first, p.second)
            if (clear > bestClear) { bestClear = clear; best = p; bestSide = side; bestRung = rung }
        }
        if (bestClear >= NAV_XLABEL_CLEAR_M * scale) break
    }
    // No room on either side: no callout. A bubble that clips the road you are driving is worse
    // than a missing street name (user 2026-09-17).
    if (bestClear < NAV_XLABEL_MIN_CLEAR_M * scale) return null
    val pick = best ?: return null
    return XLabelPick(pick.first / k, pick.second / m, bestSide, bestRung)
}

/** A placed cross-street bubble (lng, lat), with the side of the street (-1 or 1) and the rung of
 *  [NAV_XLABEL_OFFSETS] it took. */
private class XLabelPick(val lng: Double, val lat: Double, val side: Int, val rung: Int)


/** The basemap's romanized alias for a road [name] (issue #184): its name:en (a real English name),
 *  else name:latin (which OpenMapTiles fills from name:en where OSM has one, otherwise a
 *  transliteration). Returned only when it is a genuinely Latin-script string that differs from the
 *  local name, so we never store another non-Latin alias as if it were romanized. */
private fun latinAliasOf(f: org.maplibre.geojson.Feature, name: String): String? {
    for (key in arrayOf("name:en", "name:latin")) {
        val v = runCatching { f.getStringProperty(key) }.getOrNull()
        if (v.isNullOrBlank() || v == name) continue
        val hasLatinLetter = v.any { it in 'a'..'z' || it in 'A'..'Z' }
        val noForeignLetter = v.none {
            Character.isLetter(it) && Character.UnicodeScript.of(it.code) != Character.UnicodeScript.LATIN
        }
        if (hasLatinLetter && noForeignLetter) return v
    }
    return null
}

// UI languages whose own script is NOT Latin - a user reading in one of these keeps map labels in the
// local script (a Hebrew UI shows Hebrew street names); everyone else gets the romanized name (issue
// #184: an English user in Israel wants "Sderot ..." on the map bubbles, not Hebrew). Mirrors the
// voice/banner rule (SpokenScript).
private val NON_LATIN_UI_LANGS =
    setOf("he", "iw", "ar", "fa", "ur", "ru", "uk", "bg", "sr", "mk", "el", "zh", "ja", "ko", "th", "hi")

private fun uiWantsLatinLabels(): Boolean =
    app.vela.ui.AppLocale.effective().language.lowercase() !in NON_LATIN_UI_LANGS

/** The textField expression for a road-name label, by Settings > Map > Names on the map
 *  ([app.vela.ui.MapNames], issue #738): for a Latin-script UI the real English name (name:en),
 *  then the basemap's romanized name:latin or the local `name` as chosen, or the local name alone;
 *  the plain local `name` for a user who reads a non-Latin script. The nav voice and banner keep
 *  the name:latin data whatever the choice. */
private fun roadLabelTextField(): Expression {
    val mode = app.vela.ui.MapNames.mode.value
    return when {
        mode == app.vela.ui.MapNames.LOCAL || !uiWantsLatinLabels() -> Expression.get("name")
        mode == app.vela.ui.MapNames.ENGLISH_LOCAL -> Expression.coalesce(Expression.get("name:en"), Expression.get("name"))
        mode == app.vela.ui.MapNames.LOCAL_ENGLISH -> localAndEnglish(line = true)
        else -> Expression.coalesce(Expression.get("name:en"), Expression.get("name:latin"), Expression.get("name"))
    }
}

/** The feature carries an English name that is not simply its local one. */
private fun hasOtherEnglishName(): Expression =
    Expression.all(Expression.has("name:en"), Expression.neq(Expression.get("name:en"), Expression.get("name")))

/** The local name, then the English one where it differs (issue #738): on two lines with the
 *  English a step smaller for a point label, on one line for a label placed along a [line], which
 *  cannot break (Liberty's own pairing of the two scripts, local first). */
private fun localAndEnglish(line: Boolean): Expression = Expression.switchCase(
    hasOtherEnglishName(),
    if (line) Expression.concat(Expression.get("name"), Expression.literal("  "), Expression.get("name:en"))
    else Expression.format(
        Expression.formatEntry(Expression.get("name")),
        Expression.formatEntry(Expression.literal("\n")),
        Expression.formatEntry(Expression.get("name:en"), Expression.FormatOption.formatFontScale(0.85)),
    ),
    Expression.get("name"),
)

/** The OpenMapTiles name fields for the UI language, most specific first.
 *
 *  Two codes do not map straight through. Android still reports Hebrew as `iw` while the tiles
 *  carry `name:he`. And Chinese splits by SCRIPT, not by language: a Traditional reader asking for
 *  `name:zh` gets Simplified where the tiles carry it, so `name:zh-Hant` is tried first for them
 *  and falls through where OSM has not tagged it. Same script split [NavStringsRegistry.tagOf]
 *  makes for the nav tables. */
private fun uiLangTagFields(): List<Expression> {
    val locale = app.vela.ui.AppLocale.effective()
    val lang = locale.language.lowercase()
    val tags = when {
        lang == "iw" -> listOf("he")
        lang == "zh" && isTraditionalChinese(locale) -> listOf("zh-Hant", "zh")
        else -> listOf(lang)
    }
    return tags.map { Expression.get("name:$it") }
}

/** Traditional where the locale says so by script, or by one of the regions that use it. */
private fun isTraditionalChinese(locale: java.util.Locale): Boolean =
    locale.script.equals("Hant", ignoreCase = true) ||
        locale.country.uppercase() in setOf("TW", "HK", "MO")

/** The textField for a PLACE label (country, state, city, town, village).
 *
 *  Liberty stacks `name:latin` over `name:nonlatin` where both exist, so an English phone shows a
 *  Hebrew or Japanese city twice, once in a script its reader cannot use. Issue #598 asked for one
 *  name, in the reader's own language. The UI language wins where the tiles carry it; a Latin-script
 *  reader then falls back through the English name (both spellings OpenMapTiles and Liberty use) and
 *  the romanized one, and everyone lands on the local `name` when nothing else is there. */
private fun placeLabelTextField(line: Boolean = false): Expression {
    val mode = app.vela.ui.MapNames.mode.value
    if (mode == app.vela.ui.MapNames.LOCAL) return Expression.get("name")
    val own = uiLangTagFields()
    // No transliteration for a reader of another script: their own tag, then the local name,
    // whatever the mode (the roads keep the same rule).
    if (!uiWantsLatinLabels()) return Expression.coalesce(*(own + listOf(Expression.get("name"))).toTypedArray())
    if (mode == app.vela.ui.MapNames.LOCAL_ENGLISH) return localAndEnglish(line)
    val rest = listOfNotNull(
        Expression.get("name:en"),
        Expression.get("name_en"),
        // The romanized name only when asked for (issue #738, the same choice as the roads).
        if (mode == app.vela.ui.MapNames.ENGLISH_LATIN) Expression.get("name:latin") else null,
        Expression.get("name"),
    )
    return Expression.coalesce(*(own + rest).toTypedArray())
}

/** Liberty's `place` source-layer labels, coarsest first, plus its shop and transit labels
 *  (2026-09-22): those stacked name:latin over name:nonlatin, two lines per shop in Tokyo, the
 *  local line unreadable to an English reader and twice the text to place in the densest views. */
private val PLACE_LABEL_LAYERS = listOf(
    "label_country_1", "label_country_2", "label_country_3", "label_state",
    "label_city_capital", "label_city", "label_town", "label_village", "label_other",
    "poi_r1", "poi_r7", "poi_r20", "poi_transit",
    // Seas, oceans, lakes and rivers (issue #619): Liberty labels them name:latin like places.
    "water_name_point_label", "water_name_line_label", "waterway_line_label",
    // The same layers under the ids OpenFreeMap's Fiord and Dark (Black in the app) looks use (Bright and
    // Positron share Liberty's).
    "place_continent", "place_country_major", "place_country_minor", "place_country_other", "place_state",
    "place_city_large", "place_city", "place_town", "place_village", "place_suburb", "place_other", "water_name",
)

/** The labels of [PLACE_LABEL_LAYERS] that Liberty places along a line: a line break in their
 *  text is ignored, so they take the one-line form of a two-script name. */
private val LINE_PLACED_LABEL_LAYERS = setOf("water_name_line_label", "waterway_line_label", "water_name")

/**
 * Water names draw under the roads and the route, as Google draws them: a road or bridge crossing
 * a river covers the name instead of the name running over the road. "Under every label"
 * (`MapLayerOrder.firstLabel`) is at the labels' level, so it still means above the roads. Each
 * water name layer (`MapLayerOrder.WATER_LABELS`) above the style's lowest road layer that is not a
 * tunnel moves to just below it, in their own order; Dark already has its `water_name` there.
 * Placement follows draw order, so the names place after the one-way arrows and yield to them; no
 * other symbol layer changes order. Run on every style load. Not with satellite imagery on: the
 * photo sits above the roads and would cover the names, which stay above it ([liftWaterLabels]).
 */
private fun sinkWaterLabels(style: Style) {
    val sink = MapLayerOrder.waterSink(StyleStack(style)) ?: return
    for (id in sink.move) runCatching {
        val l = style.getLayer(id) ?: return@runCatching
        style.removeLayer(l)
        style.addLayerBelow(l, sink.under)
    }
}

/** With imagery on, a water name the look draws under the roads (Black's `water_name`) moves to
 *  just above the photo, which would cover it (`MapLayerOrder.waterLift`). */
private fun liftWaterLabels(style: Style) {
    val lift = MapLayerOrder.waterLift(StyleStack(style)) ?: return
    var above = lift.above
    for (id in lift.move) runCatching {
        val l = style.getLayer(id) ?: return@runCatching
        style.removeLayer(l)
        style.addLayerAbove(l, above)
        above = id
    }
}

/**
 * During a drive the line-placed water names read level with the screen (`text-rotation-alignment`
 * viewport) and are put back to the style's own value when it ends. Along its line, MapLibre keeps
 * a name upright by flipping it whenever its first letter lands right of its last on screen, with
 * no margin, so a name on a stream that runs up the screen flips between reading upward and
 * downward with every small turn of the camera. A level name has no such test.
 * The value read before the change belongs to that style; a reload brings the style's own back
 * by itself, so a new style starts the record over.
 *
 * The names draw under the roads and the route ([sinkWaterLabels]), so in a drive the name of a creek
 * the route crosses was mostly road. A layer of unseen boxes (`MapLayerOrder.WATER_CLAIM`) runs along
 * the route and places just before the names, and a name that would touch one is left out. The other
 * roads have none: the basemap's tiles are over 2 km wide at a drive's zooms, and a box every few
 * meters of every big road in them halved the frame rate. Not with imagery on, where the names draw
 * over the roads.
 */
private object DriveWaterLabels {
    private var style = java.lang.ref.WeakReference<Style>(null)
    private val own = HashMap<String, String>()

    fun apply(style: Style, driving: Boolean) {
        if (this.style.get() !== style) {
            this.style = java.lang.ref.WeakReference(style)
            own.clear()
        }
        claims(style, driving)
        if (driving) {
            for (id in LINE_PLACED_LABEL_LAYERS) {
                val l = style.getLayer(id) as? SymbolLayer ?: continue
                val now = l.textRotationAlignment.value
                if (now == Property.TEXT_ROTATION_ALIGNMENT_VIEWPORT) continue
                own.getOrPut(id) { now ?: Property.TEXT_ROTATION_ALIGNMENT_AUTO }
                l.setProperties(PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_VIEWPORT))
            }
        } else {
            for ((id, v) in own) (style.getLayer(id) as? SymbolLayer)?.setProperties(PropertyFactory.textRotationAlignment(v))
            own.clear()
        }
    }

    private fun claims(style: Style, driving: Boolean) {
        val id = MapLayerOrder.WATER_CLAIM
        val on = driving && style.getLayer(MapLayerOrder.SATELLITE) == null && app.vela.ui.AppTune.on("waterNamesClear", true)
        if (!on) {
            if (style.getLayer(id) != null) style.removeLayer(id)
            return
        }
        if (style.getLayer(id) != null || style.getSource(ROUTE_SRC) == null) return
        val slot = MapLayerOrder.waterClaim(StyleStack(style)) ?: return
        if (style.getImage(WATER_CLAIM_IMG) == null) {
            val px = (WATER_CLAIM_DP * android.content.res.Resources.getSystem().displayMetrics.density).toInt().coerceAtLeast(1)
            style.addImage(WATER_CLAIM_IMG, android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888))
        }
        val boxes = SymbolLayer(id, ROUTE_SRC).withProperties(
            PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
            PropertyFactory.symbolSpacing(WATER_CLAIM_SPACING),
            PropertyFactory.iconImage(WATER_CLAIM_IMG),
            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
            PropertyFactory.iconOpacity(0f),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(false),
            PropertyFactory.iconPadding(0f),
        )
        boxes.setMinZoom(WATER_CLAIM_MIN_ZOOM)
        style.place(boxes, slot)
    }
}

/** The unseen box a water name keeps off: this many dp square, about a freeway's two sides at the
 *  drive's zooms, one every [WATER_CLAIM_SPACING] dp along the route. A name is about 17 dp tall, so
 *  one that crosses the route always meets a box. */
private const val WATER_CLAIM_DP = 36f
private const val WATER_CLAIM_SPACING = 40f
private const val WATER_CLAIM_MIN_ZOOM = 13f
private const val WATER_CLAIM_IMG = "vela-water-claim"

/** The road name layers, under Liberty's ids and under Fiord's and Dark's. */
private val ROAD_LABEL_LAYERS = listOf("highway-name-path", "highway-name-minor", "highway-name-major", "highway_name_other", "highway_name_motorway")

/** What an OpenFreeMap look other than Liberty gets: the label language (names on the map, the
 *  romanized road names) and the colors of Vela's own layers per theme. No palette, road widths,
 *  icons or twin fills: the look stays the style's own. */
internal fun applyLookTheme(style: StyleLayers, dark: Boolean) {
    applyPlaceLabelLanguage(style)
    ROAD_LABEL_LAYERS.forEach { id ->
        runCatching { style.getLayer(id)?.setProperties(PropertyFactory.textField(roadLabelTextField())) }
    }
    applyVelaLayerColors(style, dark, amoled = false)
}

private fun applyPlaceLabelLanguage(style: StyleLayers) {
    val point = placeLabelTextField(line = false)
    val line = placeLabelTextField(line = true)
    PLACE_LABEL_LAYERS.forEach { id ->
        runCatching { style.getLayer(id)?.setProperties(PropertyFactory.textField(if (id in LINE_PLACED_LABEL_LAYERS) line else point)) }
    }
    runCatching { style.getLayer(OSM_STATIONS_LAYER)?.setProperties(PropertyFactory.textField(osmStationTextField())) }
}

/** The tier filter plus "not behind the puck": every callout carries its own distance along the
 *  route, and [navLabelCutAt] is the last one handed to the fade layer. Callouts used to hang behind the car
 *  and slide under the ETA bar (user 2026-09-17). */
private fun navLabelPassedFilter(tier: Expression): Expression = Expression.all(
    tier,
    Expression.gt(
        Expression.coalesce(Expression.get(NAV_XLABEL_AT_PROP), Expression.literal(Double.MAX_VALUE)),
        Expression.literal(navLabelCutAt),
    ),
)

/** Moves passed callouts off the main layers once they have ridden down to the nav bar. The main
 *  layers are only re-filtered when a callout is actually let go (a setFilter re-runs that layer's
 *  placement: doing it every 25 m cost measurable main-thread time on a 4a, 126 ms worst message vs
 *  37 ms, 2026-09-17). The fade itself is a CONSTANT opacity on [NAV_ROADLABEL_FADE_LAYER], a
 *  paint-only change; a data-driven fade on the main layers would re-run their placement every
 *  tick. Only callouts the puck has passed are projected, usually none to two per tick. */
private fun applyNavLabelProgress(
    style: Style,
    progressM: Double,
    nowMs: Long,
    zoom: () -> Double,
    offScreen: (lat: Double, lng: Double) -> Boolean,
) {
    // Second half of a hand-off: the fade layer has had time to draw it, so the main layer lets go.
    if (navLabelPendingCut > navLabelCutAt && nowMs >= navLabelPendingAt) {
        setNavLabelCut(style, navLabelPendingCut)
    }
    val handoffFrom = maxOf(navLabelCutAt, navLabelPendingCut)
    var newest = Double.NEGATIVE_INFINITY
    val gone = ArrayList<Feature>()
    for (f in navLabelFeatures) {
        val a = navLabelAt(f) ?: continue
        if (a <= handoffFrom || a > progressM) continue
        val pt = f.geometry() as? Point ?: continue
        if (a < progressM - NAV_XLABEL_DROP_BEHIND_M || offScreen(pt.latitude(), pt.longitude())) {
            newest = maxOf(newest, a)
            gone += f
        }
    }
    if (gone.isNotEmpty()) {
        // Everything at or behind the newest one goes with it (the filter is a single threshold).
        val z = zoom()
        navLabelFeatures.filter { f ->
            val a = navLabelAt(f)
            a != null && a > handoffFrom && a <= newest &&
                (z >= 15.5 || f.getStringProperty("tier") == "major") &&
                navLabelFading.none { it.first === f }
        }.forEach { f ->
            navLabelFading.add(f to nowMs + NAV_XLABEL_HANDOFF_MS)
            navLabelHanded.add((f.getStringProperty("name") ?: "") to (navLabelAt(f) ?: 0.0))
        }
        uploadNavLabelFade(style)
        navLabelPendingCut = newest
        navLabelPendingAt = nowMs + NAV_XLABEL_HANDOFF_MS
    }
    if (navLabelFading.isEmpty()) return
    if (navLabelFading.removeAll { nowMs - it.second >= NAV_XLABEL_FADE_MS }) uploadNavLabelFade(style)
    val newestStart = navLabelFading.maxOfOrNull { it.second } ?: return
    val alpha = (1f - (nowMs - newestStart).toFloat() / NAV_XLABEL_FADE_MS).coerceIn(0f, 1f)
    if (kotlin.math.abs(alpha - navLabelFadeAlpha) < 0.03f) return
    navLabelFadeAlpha = alpha
    (style.getLayer(NAV_ROADLABEL_FADE_LAYER) as? SymbolLayer)?.setProperties(
        PropertyFactory.textOpacity(alpha), PropertyFactory.iconOpacity(alpha),
    )
}

private fun navLabelAt(f: Feature): Double? =
    if (f.hasProperty(NAV_XLABEL_AT_PROP)) f.getNumberProperty(NAV_XLABEL_AT_PROP).toDouble() else null

private fun setNavLabelCut(style: Style, cutAt: Double) {
    navLabelCutAt = cutAt
    (style.getLayer(NAV_ROADLABEL_LAYER) as? SymbolLayer)
        ?.setFilter(navLabelPassedFilter(Expression.eq(Expression.get("tier"), Expression.literal("major"))))
    (style.getLayer(NAV_ROADLABEL_MINOR_LAYER) as? SymbolLayer)
        ?.setFilter(navLabelPassedFilter(Expression.eq(Expression.get("tier"), Expression.literal("minor"))))
}

/** A freshly uploaded set recomputes every callout's atM, so a street already handed off can come
 *  back a meter or two above the old cut: lift the cut over any callout whose street was handed
 *  off within 60 m of it. Without this a passed bubble reappeared for a beat at each re-upload. */
private fun resetNavLabelCut(style: Style, @Suppress("UNUSED_PARAMETER") progressM: Double) {
    var cut = maxOf(navLabelCutAt, navLabelPendingCut)
    for (f in navLabelFeatures) {
        val a = navLabelAt(f) ?: continue
        val name = f.getStringProperty("name") ?: continue
        if (a > cut && navLabelHanded.any { it.first == name && kotlin.math.abs(it.second - a) < 60.0 }) cut = a
    }
    if (cut != navLabelCutAt) {
        navLabelPendingCut = maxOf(navLabelPendingCut, cut)
        setNavLabelCut(style, cut)
    }
}

/** A new route line measures its callouts from its own start. The cut kept the old line's
 *  progress, so after a reroute, a healed route, an added stop or an accepted faster route every
 *  white callout of the new line counted as passed, for as far as the old line had been driven:
 *  47 minutes into a drive, none showed for the rest of it (2026-10-07). */
private fun resetNavLabelsForLine(style: Style) {
    navLabelFeatures = emptyList()
    navLabelFading.clear()
    navLabelHanded.clear()
    navLabelPendingCut = -1e12
    runCatching {
        style.getSourceAs<GeoJsonSource>(NAV_XLABEL_SRC)?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        uploadNavLabelFade(style)
        setNavLabelCut(style, -1e12)
    }
}

private fun uploadNavLabelFade(style: Style) {
    navLabelFadeAlpha = -1f
    style.getSourceAs<GeoJsonSource>(NAV_XLABEL_FADE_SRC)
        ?.setGeoJson(FeatureCollection.fromFeatures(navLabelFading.map { it.first }))
    (style.getLayer(NAV_ROADLABEL_FADE_LAYER) as? SymbolLayer)?.setProperties(
        PropertyFactory.textOpacity(1f), PropertyFactory.iconOpacity(1f),
    )
}

private fun ensureNavRoadLabels(style: Style, on: Boolean, dark: Boolean, density: Float, exclude: List<String>) {
    // Cheap self-gate so callers can invoke per recomposition (audit-3e rule: no per-frame JNI
    // probes) - a change in theme, nav state or the route's own road list re-runs it.
    val key = listOf(on, dark, exclude, uiWantsLatinLabels())
    if (key == lastNavLabelKey) return
    lastNavLabelKey = key
    // A fresh drive starts at zero: without this the last drive's progress stayed in the filter and
    // the first callouts of the new one were treated as already passed.
    navLabelFeatures = emptyList()
    navLabelFading.clear()
    navLabelFadeAlpha = -1f
    navLabelCutAt = -1e12
    navLabelPendingCut = -1e12
    navLabelHanded.clear()
    val ids = listOf(NAV_ROADLABEL_LAYER, NAV_ROADLABEL_MINOR_LAYER, NAV_ROADLABEL_FADE_LAYER)
    // The bubbles REPLACE the basemap's line-following road names during nav - both drawing is a
    // doubled label ("2nd Street" along the road right under its own bubble, device-caught
    // 2026-07-17), and hiding the basemap set is placement work saved every frame (Google hides
    // them in nav too). Restored the moment nav ends.
    // Every look's road names: Fiord and Black name theirs highway_name_*, and kept up they drew
    // each street twice beside its bubble.
    ROAD_LABEL_LAYERS.forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.visibility(if (on) Property.NONE else Property.VISIBLE))
    }
    if (!on) {
        ids.forEach { (style.getLayer(it) as? SymbolLayer)?.setProperties(PropertyFactory.visibility(Property.NONE)) }
        style.getSourceAs<GeoJsonSource>(NAV_XLABEL_SRC)?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        style.getSourceAs<GeoJsonSource>(NAV_XLABEL_FADE_SRC)?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        return
    }
    if (style.getSource(NAV_XLABEL_SRC) == null) style.addSource(GeoJsonSource(NAV_XLABEL_SRC))
    // Stretch zones: the horizontal middle EXCLUDING the tail's span (two zones), the vertical
    // middle of the body only; content box = where text may sit (tail stays below it).
    val d = density
    val w = 46 * d; val body = 26 * d; val r = 8 * d; val cx = w / 2f
    style.addImage(
        NAV_BUBBLE_IMG, navBubbleBitmap(dark, d),
        listOf(
            org.maplibre.android.maps.ImageStretches(r + d, cx - 7 * d),
            org.maplibre.android.maps.ImageStretches(cx + 7 * d, w - r - d),
        ),
        listOf(org.maplibre.android.maps.ImageStretches(r + d, body - r - d)),
        org.maplibre.android.maps.ImageContent(6 * d, 3 * d, w - 6 * d, body - 3 * d),
    )
    // The green twin, for the exit you are taking (same geometry, so the same stretch zones).
    style.addImage(
        NAV_EXIT_BUBBLE_IMG, navBubbleBitmap(dark, d, green = true),
        listOf(
            org.maplibre.android.maps.ImageStretches(r + d, cx - 7 * d),
            org.maplibre.android.maps.ImageStretches(cx + 7 * d, w - r - d),
        ),
        listOf(org.maplibre.android.maps.ImageStretches(r + d, body - r - d)),
        org.maplibre.android.maps.ImageContent(6 * d, 3 * d, w - 6 * d, body - 3 * d),
    )
    // The exit you are taking gets its own green callout (user 2026-09-17): the exits you drive
    // past keep the basemap's shields, and this one says which is yours. Its own source so it
    // updates per maneuver without touching the cross-street set.
    if (style.getSource(NAV_EXIT_SRC) == null) style.addSource(GeoJsonSource(NAV_EXIT_SRC))
    if (style.getLayer(NAV_EXIT_LAYER) == null) {
        style.addLayer(
            SymbolLayer(NAV_EXIT_LAYER, NAV_EXIT_SRC).withProperties(
                PropertyFactory.textField(Expression.get("name")),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textSize(13.5f),
                PropertyFactory.textColor("#FFFFFF"),
                PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_POINT),
                PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_VIEWPORT),
                PropertyFactory.textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_VIEWPORT),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                PropertyFactory.iconImage(NAV_EXIT_BUBBLE_IMG),
                PropertyFactory.iconTextFit(Property.ICON_TEXT_FIT_BOTH),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_BOTTOM),
                PropertyFactory.textOffset(arrayOf(0f, -0.9f)),
                // Yours is the one callout that never yields: it is the next thing you must do.
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.textAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(false),
            ),
        )
    }
    // The blue twin, for the street the next turn enters (user 2026-10-02), and its two side-tailed
    // forms (TurnCallout.side), which stretch only on the far side of the tail.
    style.addImage(
        NAV_TURN_BUBBLE_IMG, navBubbleBitmap(dark, d, blue = true),
        listOf(
            org.maplibre.android.maps.ImageStretches(r + d, cx - 7 * d),
            org.maplibre.android.maps.ImageStretches(cx + 7 * d, w - r - d),
        ),
        listOf(org.maplibre.android.maps.ImageStretches(r + d, body - r - d)),
        org.maplibre.android.maps.ImageContent(6 * d, 3 * d, w - 6 * d, body - 3 * d),
    )
    val tailX = NAV_TURN_TAIL_DP * d
    style.addImage(
        NAV_TURN_BUBBLE_R_IMG, navBubbleBitmap(dark, d, blue = true, tail = -1),
        listOf(org.maplibre.android.maps.ImageStretches(tailX + 11 * d, w - r - d)),
        listOf(org.maplibre.android.maps.ImageStretches(r + d, body - r - d)),
        org.maplibre.android.maps.ImageContent(6 * d, 3 * d, w - 6 * d, body - 3 * d),
    )
    style.addImage(
        NAV_TURN_BUBBLE_L_IMG, navBubbleBitmap(dark, d, blue = true, tail = 1),
        listOf(org.maplibre.android.maps.ImageStretches(r + d, w - tailX - 11 * d)),
        listOf(org.maplibre.android.maps.ImageStretches(r + d, body - r - d)),
        org.maplibre.android.maps.ImageContent(6 * d, 3 * d, w - 6 * d, body - 3 * d),
    )
    if (style.getSource(NAV_TURN_SRC) == null) style.addSource(GeoJsonSource(NAV_TURN_SRC))
    if (style.getLayer(NAV_TURN_LAYER) == null) {
        style.addLayer(
            SymbolLayer(NAV_TURN_LAYER, NAV_TURN_SRC).withProperties(
                PropertyFactory.textField(Expression.get("name")),
                PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
                PropertyFactory.textSize(NAV_TURN_TEXT_DP),
                PropertyFactory.textColor("#FFFFFF"),
                PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_POINT),
                PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_VIEWPORT),
                PropertyFactory.textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_VIEWPORT),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                // The bubble reaches away from the turn (TurnCallout.side), its tail's tip on the
                // anchor: 3 dp in from the text's edge, about 0.22 em at this size.
                PropertyFactory.iconImage(
                    Expression.match(
                        Expression.get("side"), Expression.literal(NAV_TURN_BUBBLE_IMG),
                        Expression.stop(TurnCallout.RIGHT, NAV_TURN_BUBBLE_R_IMG), Expression.stop(TurnCallout.LEFT, NAV_TURN_BUBBLE_L_IMG),
                    ),
                ),
                PropertyFactory.iconTextFit(Property.ICON_TEXT_FIT_BOTH),
                PropertyFactory.textAnchor(
                    Expression.match(
                        Expression.get("side"), Expression.literal(Property.TEXT_ANCHOR_BOTTOM),
                        Expression.stop(TurnCallout.RIGHT, Property.TEXT_ANCHOR_BOTTOM_LEFT), Expression.stop(TurnCallout.LEFT, Property.TEXT_ANCHOR_BOTTOM_RIGHT),
                    ),
                ),
                PropertyFactory.textOffset(
                    Expression.match(
                        Expression.get("side"), Expression.literal(arrayOf(0f, -0.9f)),
                        Expression.stop(TurnCallout.RIGHT, Expression.literal(arrayOf(-0.22f, -0.9f))),
                        Expression.stop(TurnCallout.LEFT, Expression.literal(arrayOf(0.22f, -0.9f))),
                    ),
                ),
                PropertyFactory.textMaxWidth(NAV_TURN_MAX_EM),
                // Like the exit callout, it never yields: it names the next thing you do.
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.textAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(false),
            ).withFilter(Expression.not(Expression.has(NAV_TURN_CARD_PROP))),
        )
    }
    // The bubble of a turn at a light or a stop sign: one drawn image (turnCardBitmap), its tail's
    // tip on the corner, NAV_TURN_TAIL_DP in from the end it reaches from, inside the clear room the
    // image keeps for its shadow (TURN_CARD_SHADOW_ROOM_DP).
    if (style.getLayer(NAV_TURN_CARD_LAYER) == null) {
        style.addLayer(
            SymbolLayer(NAV_TURN_CARD_LAYER, NAV_TURN_SRC).withProperties(
                PropertyFactory.iconImage(Expression.get(NAV_TURN_CARD_PROP)),
                PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_POINT),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                PropertyFactory.iconAnchor(
                    Expression.match(
                        Expression.get("side"), Expression.literal(Property.ICON_ANCHOR_BOTTOM),
                        Expression.stop(TurnCallout.RIGHT, Property.ICON_ANCHOR_BOTTOM_LEFT), Expression.stop(TurnCallout.LEFT, Property.ICON_ANCHOR_BOTTOM_RIGHT),
                    ),
                ),
                PropertyFactory.iconOffset(
                    Expression.match(
                        Expression.get("side"), Expression.literal(arrayOf(0f, TURN_CARD_SHADOW_ROOM_DP)),
                        Expression.stop(TurnCallout.RIGHT, Expression.literal(arrayOf(-(TURN_CARD_SHADOW_ROOM_DP + NAV_TURN_TAIL_DP), TURN_CARD_SHADOW_ROOM_DP))),
                        Expression.stop(TurnCallout.LEFT, Expression.literal(arrayOf(TURN_CARD_SHADOW_ROOM_DP + NAV_TURN_TAIL_DP, TURN_CARD_SHADOW_ROOM_DP))),
                    ),
                ),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(false),
            ).withFilter(Expression.has(NAV_TURN_CARD_PROP)),
        )
    }
    fun layer(id: String, tier: String, minZ: Float, fade: Pair<Float, Float>? = null) {
        // Google only calls out OTHER streets - never the road you're driving. The crossing pass
        // in VelaMapView only emits points for streets that meet the route ahead and are not on
        // the route's own names/refs; the tier splits them by road class for the zoom gates.
        val filter = Expression.eq(Expression.get("tier"), Expression.literal(tier))
        (style.getLayer(id) as? SymbolLayer)?.let { it.setFilter(navLabelPassedFilter(filter)); return }
        run {
            // Under any camera badge already on the map (Flock, fixed speed cameras), so the badge
            // is placed first and the bubble dodges it; the camera layers do the same in reverse
            // when they arrive second (MapLayerOrder.topCallout).
            // ...and under the traffic-control claim and the POIs (2026-10-03, owner: "labels
            // occluding anything"): MapLibre places the top layer first, so a callout above the
            // claim won every collision and sat on the light. Below the LOWEST of them, the
            // callout yields to lights, stop signs, cameras and places alike.
            val underCamera = MapLayerOrder.callouts(StyleStack(style))
            val bubble = SymbolLayer(id, NAV_XLABEL_SRC)
                    .withFilter(navLabelPassedFilter(filter))
                    .withProperties(
                        PropertyFactory.textField(roadLabelTextField()),
                        PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                        PropertyFactory.textSize(12.5f),
                        PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_POINT),
                        // Horizontal + upright regardless of the road's angle or the camera tilt -
                        // the whole point vs the line-following basemap labels. The ICON pins to
                        // the viewport too, else the bubble would rotate with the road.
                        PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_VIEWPORT),
                        PropertyFactory.textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_VIEWPORT),
                        PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
                        PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                        // Google's callout: the chip floats over the road with the tail touching
                        // it - bottom anchor puts the tail tip on the line point.
                        PropertyFactory.iconImage(NAV_BUBBLE_IMG),
                        PropertyFactory.iconTextFit(Property.ICON_TEXT_FIT_BOTH),
                        PropertyFactory.textAnchor(Property.TEXT_ANCHOR_BOTTOM),
                        PropertyFactory.textOffset(arrayOf(0f, -0.9f)), // lift text into the body; the tail hangs below
                        // Big collision padding = sparse placement: the thinning lever (user
                        // 2026-07-16, "thin out the bubbles for rendering/efficiency").
                        PropertyFactory.textPadding(26f),
                        PropertyFactory.textHaloWidth(0f), // the bubble IS the backing now
                    ).apply { minZoom = minZ }
            style.place(bubble, underCamera)
        }
        // The nav camera's zoom is SPEED-SCALED (z18 crawling -> z15.5 at highway speed), so a
        // hard minZoom cut made the whole cross-street tier pop in/out at once as speed crossed
        // the boundary (user drive 2026-07-16). A zoom-interpolated opacity fades the tier over
        // ~half a zoom level instead; the layer arms slightly below the fade so tiles/placement
        // are ready when the labels become visible. The narrow invisible-but-placed band is the
        // cost of the smooth entrance - keep it half a level, not more.
        if (fade != null) {
            val op = Expression.interpolate(
                Expression.linear(), Expression.zoom(),
                Expression.stop(fade.first, 0f), Expression.stop(fade.second, 1f),
            )
            (style.getLayer(id) as? SymbolLayer)?.setProperties(
                PropertyFactory.textOpacity(op), PropertyFactory.iconOpacity(op),
            )
        }
    }
    // Cross-street tier: majors from z14; MINOR streets from z16 - in a neighborhood the streets
    // you cross ARE class minor (dropping them entirely made the layer near-mute on residential
    // drives, user 2026-07-17), and the nav camera only sits at z16+ at surface speeds, so the
    // minors show exactly when cross-streets matter and stay out of the highway view.
    // TERTIARY rides the slow tier with the minors (2026-07-16): at highway zoom collector roads
    // are noise, and every placed symbol is per-frame collision work - highway speed shows only
    // motorway..secondary crossings, town speed fades the rest in.
    layer(NAV_ROADLABEL_LAYER, "major", 14f)
    // Minor tier from z15 (2026-07-21, user: cross-street bubbles should show at highway speed
    // too) - the nav camera's speed-scaled zoom bottoms out at ~15.8, so the old z16.2-16.8 fade
    // kept minors invisible above ~town speed. The include-list filter (<= 60 crossing names) and
    // the fat textPadding keep placement bounded, so the per-frame collision cost stays tame.
    layer(NAV_ROADLABEL_MINOR_LAYER, "minor", 15f, fade = 15.2f to 15.7f)
    // Passed callouts fade out here (see applyNavLabelProgress). It never takes part in collision:
    // a bubble on its way out must not push away the ones ahead.
    if (style.getSource(NAV_XLABEL_FADE_SRC) == null) style.addSource(GeoJsonSource(NAV_XLABEL_FADE_SRC))
    style.getSourceAs<GeoJsonSource>(NAV_XLABEL_FADE_SRC)?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
    if (style.getLayer(NAV_ROADLABEL_FADE_LAYER) == null) {
        style.addLayer(
            SymbolLayer(NAV_ROADLABEL_FADE_LAYER, NAV_XLABEL_FADE_SRC).withProperties(
                PropertyFactory.textField(roadLabelTextField()),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textSize(12.5f),
                PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_POINT),
                PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_VIEWPORT),
                PropertyFactory.textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_VIEWPORT),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                PropertyFactory.iconImage(NAV_BUBBLE_IMG),
                PropertyFactory.iconTextFit(Property.ICON_TEXT_FIT_BOTH),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_BOTTOM),
                PropertyFactory.textOffset(arrayOf(0f, -0.9f)),
                PropertyFactory.textHaloWidth(0f),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.textAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.textIgnorePlacement(true),
                PropertyFactory.textOpacity(0f),
                PropertyFactory.iconOpacity(0f),
            ),
        )
    }
    ids.forEach {
        (style.getLayer(it) as? SymbolLayer)?.setProperties(
            PropertyFactory.visibility(Property.VISIBLE),
            PropertyFactory.textColor(if (dark) "#e8eaed" else "#202124"),
        )
    }
}

// Turn arrows on the route (issue #804): a short white arrow with a thin dark edge through each
// turn ahead, inside the blue line, as Google draws it. Read from the TurnArrows holder, so
// MapScreen carries no parameter for it.
private const val TURN_ARROW_SRC = "vela-turn-arrows-src"
private const val TURN_ARROW_CASING_LAYER = MapLayerOrder.TURN_ARROWS_CASING
private const val TURN_ARROW_LAYER = "vela-turn-arrows"
private const val TURN_ARROW_HEAD_CASING_LAYER = "vela-turn-arrows-head-casing"
private const val TURN_ARROW_HEAD_LAYER = "vela-turn-arrows-head"
private const val TURN_ARROW_HEAD_CASING_IMG = "vela-turn-arrow-head-casing"
private const val TURN_ARROW_HEAD_IMG = "vela-turn-arrow-head-fill"
// The arrow's width as shares of the blue line's at every zoom: its dark edge spans 72% and its
// white 54%, so it sits inside the stripe with blue showing each side, as Google's does. Before,
// a fixed 10 to 24 dp curve ran wider than the stripe from about z15 to z17.
private const val TURN_ARROW_CASING_OF_ROUTE = 0.72
private const val TURN_ARROW_BODY_OF_ROUTE = 0.54
private const val TURN_ARROW_EDGE = "#1A1470" // Google's dark indigo edge, on any route color
// The head at icon size 1, in dp, against a [TURN_ARROW_REF_DP] shaft (its dark edge's width): a
// plain triangle 1.45 shafts wide with a 74 degree tip and rounded corners, no swept-back barbs.
private const val TURN_ARROW_REF_DP = 10f
private const val TURN_ARROW_HEAD_W_DP = 14.5f
private const val TURN_ARROW_HEAD_TIP_DEG = 74f
private const val TURN_ARROW_HEAD_ROUND_DP = 1.5f
private const val TURN_ARROW_HEAD_PAD_DP = 1f
// The head's base sits this far behind the shaft's end, so the white shaft runs into the head.
private const val TURN_ARROW_HEAD_TUCK_DP = 1f

private fun turnArrowScaled(f: Double) = FloatArray(ROUTE_BASE_STOPS.size) { i -> if (i % 2 == 1) (ROUTE_BASE_STOPS[i] * f).toFloat() else ROUTE_BASE_STOPS[i] }
private fun turnArrowCasingWidth(f: Double = routeLineScale()) = realWidthCurve(turnArrowScaled(TURN_ARROW_CASING_OF_ROUTE), ROUTE_REAL_M * TURN_ARROW_CASING_OF_ROUTE, ROUTE_CAP_DP * TURN_ARROW_CASING_OF_ROUTE, scale = f)
private fun turnArrowBodyWidth(f: Double = routeLineScale()) = realWidthCurve(turnArrowScaled(TURN_ARROW_BODY_OF_ROUTE), ROUTE_REAL_M * TURN_ARROW_BODY_OF_ROUTE, ROUTE_CAP_DP * TURN_ARROW_BODY_OF_ROUTE, scale = f)
/** The head's icon size by zoom: the shaft's dark width over [TURN_ARROW_REF_DP], so the head keeps its proportions. */
private fun turnArrowHeadSize(f: Double = routeLineScale()): Expression {
    val stops = (28..40).map { it / 2.0 }.map { z ->
        val c = f * realWidthDp(turnArrowScaled(TURN_ARROW_CASING_OF_ROUTE), ROUTE_REAL_M * TURN_ARROW_CASING_OF_ROUTE, ROUTE_CAP_DP * TURN_ARROW_CASING_OF_ROUTE, z)
        Expression.stop(z.toFloat(), (c / TURN_ARROW_REF_DP).toFloat())
    }.toTypedArray()
    return Expression.interpolate(Expression.linear(), Expression.zoom(), *stops)
}

// The arrows the car can be on, the one it is driving through and the next, each come from a
// source of their own with line metrics, so the drive ticker cuts the shaft at the car with a
// paint change (SPEC 4.7, Turn arrows). The rest share TURN_ARROW_SRC.
private const val TURN_ARROW_NEAR = 2
private fun turnArrowNearSrc(i: Int) = "vela-turn-arrows-near$i-src"
private fun turnArrowNearIds(i: Int) = listOf(TURN_ARROW_CASING_LAYER, TURN_ARROW_HEAD_CASING_LAYER, TURN_ARROW_LAYER, TURN_ARROW_HEAD_LAYER).map { "$it-near$i" }
// A slot given a new arrow stays hidden this long, while the shared source still draws that
// arrow, so the slot never shows the arrow it held before its new one is tiled.
private const val TURN_ARROW_SHOW_MS = 250L
// Gradient texels along a shaft: the cut moves in steps of a 60 m arrow / 256, about 0.25 m.
private const val TURN_ARROW_TEXELS = 256

/** A near arrow's shaft: clear before [f], the part the car has driven over, [color] after. */
private fun turnArrowCutGradient(f: Float, color: Int): Expression =
    Expression.step(Expression.lineProgress(), Expression.color(if (f <= 0f) color else android.graphics.Color.TRANSPARENT),
        Expression.stop(f.coerceIn(0.0001f, 0.9999f), Expression.color(color)))

/**
 * The near arrow slots: which arrow each holds, whether it is still waiting to be shown
 * ([TURN_ARROW_SHOW_MS]), and the texel it was last cut at. An arrow keeps its slot from one
 * rebuild to the next, so the arrow the car is driving through is never moved between sources.
 */
private class TurnArrowCut {
    val arrows = arrayOfNulls<app.vela.core.nav.TurnArrowGeometry.Arrow>(TURN_ARROW_NEAR)
    val pending = BooleanArray(TURN_ARROW_NEAR)
    // -2 not painted since shown or seated, -1 whole, 0 until TURN_ARROW_TEXELS cut, TURN_ARROW_TEXELS gone.
    val painted = IntArray(TURN_ARROW_NEAR) { -2 }
    var rest: List<app.vela.core.nav.TurnArrowGeometry.Arrow> = emptyList()
    var style: Style? = null
    // The car's last meters along the drawn line, for painting a slot outside the ticker.
    var lastM = Double.NaN

    fun anyPending(): Boolean = pending.any { it }

    fun reset(s: Style?) {
        arrows.fill(null); pending.fill(false); painted.fill(-2); rest = emptyList(); style = s; lastM = Double.NaN
    }

    /** Per drive frame: cut each shown slot at [alongM], only when its texel changed. */
    fun frame(style: Style, alongM: Double) {
        lastM = alongM
        if (style !== this.style) return
        for (i in 0 until TURN_ARROW_NEAR) {
            val a = arrows[i] ?: continue
            if (pending[i]) continue
            val f = a.fraction(alongM)
            val texel = when { f <= 0.0 -> -1; f >= 1.0 -> TURN_ARROW_TEXELS; else -> (f * TURN_ARROW_TEXELS).toInt() }
            if (texel == painted[i]) continue
            paint(style, i, texel, f.toFloat())
        }
    }

    /** Paints slot [i] at the car's last position whatever it last showed. */
    fun repaint(style: Style, i: Int) {
        val a = arrows[i] ?: return
        val f = if (lastM.isNaN()) 0.0 else a.fraction(lastM)
        val texel = when { f <= 0.0 -> -1; f >= 1.0 -> TURN_ARROW_TEXELS; else -> (f * TURN_ARROW_TEXELS).toInt() }
        painted[i] = -2
        paint(style, i, texel, f.toFloat())
    }

    private fun paint(style: Style, i: Int, texel: Int, f: Float) {
        val ids = turnArrowNearIds(i)
        if (texel >= TURN_ARROW_TEXELS) {
            for (id in ids) style.getLayer(id)?.setProperties(PropertyFactory.visibility(Property.NONE))
        } else {
            if (painted[i] == -2 || painted[i] >= TURN_ARROW_TEXELS) {
                for (id in ids) style.getLayer(id)?.setProperties(PropertyFactory.visibility(Property.VISIBLE))
            }
            val cut = if (texel < 0) 0f else f
            style.getLayer(ids[0])?.setProperties(PropertyFactory.lineGradient(turnArrowCutGradient(cut, android.graphics.Color.parseColor(TURN_ARROW_EDGE))))
            style.getLayer(ids[2])?.setProperties(PropertyFactory.lineGradient(turnArrowCutGradient(cut, android.graphics.Color.WHITE)))
        }
        painted[i] = texel
    }

    /** Shows the slots given an arrow at the last rebuild and drops those arrows from the shared source. */
    fun showPending(style: Style) {
        if (style !== this.style) return
        for (i in 0 until TURN_ARROW_NEAR) if (pending[i]) { pending[i] = false; repaint(style, i) }
        (style.getSource(TURN_ARROW_SRC) as? GeoJsonSource)?.setGeoJson(turnArrowFeatures(rest))
    }
}

private fun turnArrowFeatures(arrows: List<app.vela.core.nav.TurnArrowGeometry.Arrow>): FeatureCollection =
    FeatureCollection.fromFeatures(arrows.flatMap { a ->
        val line = Feature.fromGeometry(LineString.fromLngLats(a.points.map { Point.fromLngLat(it.lng, it.lat) }))
        val end = a.points.last()
        val head = Feature.fromGeometry(Point.fromLngLat(end.lng, end.lat)).apply {
            addBooleanProperty("head", true); addNumberProperty("bearing", a.endBearingDeg)
        }
        listOf(line, head)
    })

private fun sameArrow(a: app.vela.core.nav.TurnArrowGeometry.Arrow, b: app.vela.core.nav.TurnArrowGeometry.Arrow) =
    kotlin.math.abs(a.fromM - b.fromM) < 0.01 && kotlin.math.abs(a.toM - b.toM) < 0.01 && a.points.size == b.points.size &&
        a.points.last() == b.points.last()

private fun ensureTurnArrows(style: Style, arrows: List<app.vela.core.nav.TurnArrowGeometry.Arrow>, cut: TurnArrowCut) {
    if (cut.style !== style) cut.reset(style)
    if (style.getSource(TURN_ARROW_SRC) == null) {
        if (arrows.isEmpty()) return
        style.addSource(GeoJsonSource(TURN_ARROW_SRC))
        for (i in 0 until TURN_ARROW_NEAR) style.addSource(GeoJsonSource(turnArrowNearSrc(i), GeoJsonOptions().withLineMetrics(true)))
        if (style.getImage(TURN_ARROW_HEAD_IMG) == null) style.addImage(TURN_ARROW_HEAD_IMG, turnArrowHeadBitmap(edge = false))
        if (style.getImage(TURN_ARROW_HEAD_CASING_IMG) == null) style.addImage(TURN_ARROW_HEAD_CASING_IMG, turnArrowHeadBitmap(edge = true))
    }
    // Seated directly above the topmost route piece, below the labels, and seated AGAIN when a
    // piece has come in above them since: the stretch ahead and the tail arrive with the drive,
    // each placed under the first label, which put them over the arrows (seen on a 4a).
    // Every route line layer, the pieces' pending "-b" copies included (vela-route-cut-b sat
    // above the arrows and hid their bodies on a 4a); the route's bubbles are symbols and skipped.
    val stack = StyleStack(style)
    val reseat = MapLayerOrder.turnArrowsNeedSeat(stack)
    if (reseat) {
        val seat = MapLayerOrder.turnArrows(stack) // read before the old arrows come off
        val nearIds = (0 until TURN_ARROW_NEAR).map { turnArrowNearIds(it) }
        for (id in listOf(TURN_ARROW_HEAD_LAYER, TURN_ARROW_LAYER, TURN_ARROW_HEAD_CASING_LAYER, TURN_ARROW_CASING_LAYER) + nearIds.flatten()) {
            runCatching { style.removeLayer(id) }
        }
        // Round caps: a soft tail, and the shaft's end tucks under the head. Opaque edge: the
        // shaft's and the head's edges overlap at the joint and must not darken there. A near
        // slot's shaft is colored by its cut gradient and starts hidden.
        fun shaft(id: String, src: String, color: String, width: Expression, near: Boolean) = LineLayer(id, src).withProperties(
            if (near) PropertyFactory.lineGradient(turnArrowCutGradient(0f, android.graphics.Color.parseColor(color))) else PropertyFactory.lineColor(color),
            PropertyFactory.lineWidth(width),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            PropertyFactory.visibility(if (near) Property.NONE else Property.VISIBLE),
        ).apply { minZoom = 14f }
        val padDp = TURN_ARROW_HEAD_PAD_DP + turnArrowHeadEdgeDp()
        fun head(id: String, img: String, src: String = TURN_ARROW_SRC, near: Boolean = false) = SymbolLayer(id, src)
            .withFilter(Expression.eq(Expression.get("head"), Expression.literal(true)))
            .withProperties(
                PropertyFactory.iconImage(img),
                PropertyFactory.iconRotate(Expression.get("bearing")),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                // The bitmap's bottom margin, plus the tuck, back along the shaft: the head's base
                // sits just behind the shaft's end, so the two read as one arrow.
                PropertyFactory.iconOffset(arrayOf(0f, padDp + TURN_ARROW_HEAD_TUCK_DP)),
                PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconSize(turnArrowHeadSize()),
                PropertyFactory.visibility(if (near) Property.NONE else Property.VISIBLE),
            ).apply { minZoom = 14f }
        // Every edge, then every head edge, every white shaft, every white head, the near slots'
        // with the shared source's: the head's edge lies under the white shaft, so no dark line
        // crosses the joint, and no arrow's edge draws over another's white where two overlap.
        val ordered = ArrayList<org.maplibre.android.style.layers.Layer>()
        ordered += shaft(TURN_ARROW_CASING_LAYER, TURN_ARROW_SRC, TURN_ARROW_EDGE, turnArrowCasingWidth(), near = false)
        for (i in 0 until TURN_ARROW_NEAR) ordered += shaft(nearIds[i][0], turnArrowNearSrc(i), TURN_ARROW_EDGE, turnArrowCasingWidth(), near = true)
        ordered += head(TURN_ARROW_HEAD_CASING_LAYER, TURN_ARROW_HEAD_CASING_IMG)
        for (i in 0 until TURN_ARROW_NEAR) ordered += head(nearIds[i][1], TURN_ARROW_HEAD_CASING_IMG, turnArrowNearSrc(i), near = true)
        ordered += shaft(TURN_ARROW_LAYER, TURN_ARROW_SRC, "#FFFFFF", turnArrowBodyWidth(), near = false)
        for (i in 0 until TURN_ARROW_NEAR) ordered += shaft(nearIds[i][2], turnArrowNearSrc(i), "#FFFFFF", turnArrowBodyWidth(), near = true)
        ordered += head(TURN_ARROW_HEAD_LAYER, TURN_ARROW_HEAD_IMG)
        for (i in 0 until TURN_ARROW_NEAR) ordered += head(nearIds[i][3], TURN_ARROW_HEAD_IMG, turnArrowNearSrc(i), near = true)
        var slot = seat
        for (l in ordered) { style.place(l, slot); slot = MapLayerOrder.Slot.Above(l.id) }
        // Seated again, the shown slots start hidden: paint them now, the car may be parked.
        for (i in 0 until TURN_ARROW_NEAR) if (!cut.pending[i] && cut.arrows[i] != null) cut.repaint(style, i)
    }
    // The first TURN_ARROW_NEAR arrows go to the near slots, an arrow already in one keeping it.
    val near = arrows.take(TURN_ARROW_NEAR)
    val next = arrayOfNulls<app.vela.core.nav.TurnArrowGeometry.Arrow>(TURN_ARROW_NEAR)
    for (i in 0 until TURN_ARROW_NEAR) cut.arrows[i]?.let { held -> next[i] = near.firstOrNull { sameArrow(it, held) } }
    for (a in near) if (next.none { it != null && sameArrow(it, a) }) {
        val free = (0 until TURN_ARROW_NEAR).firstOrNull { next[it] == null } ?: break
        next[free] = a
    }
    for (i in 0 until TURN_ARROW_NEAR) {
        val held = cut.arrows[i]
        val a = next[i]
        if (held != null && a != null && sameArrow(held, a)) { cut.arrows[i] = a; continue }
        // A new arrow, or none: hidden until it is tiled (showPending), its old one gone at once.
        for (id in turnArrowNearIds(i)) style.getLayer(id)?.setProperties(PropertyFactory.visibility(Property.NONE))
        (style.getSource(turnArrowNearSrc(i)) as? GeoJsonSource)?.setGeoJson(turnArrowFeatures(listOfNotNull(a)))
        cut.arrows[i] = a
        cut.pending[i] = a != null
        cut.painted[i] = -2
    }
    cut.rest = arrows.drop(TURN_ARROW_NEAR)
    // Until a slot shows its arrow, the shared source draws it as well.
    val shared = cut.rest + (0 until TURN_ARROW_NEAR).filter { cut.pending[it] }.mapNotNull { cut.arrows[it] }
    (style.getSource(TURN_ARROW_SRC) as? GeoJsonSource)?.setGeoJson(turnArrowFeatures(shared))
    android.util.Log.i("VelaTurnArrows", "set ${arrows.size} arrow(s), seated ${if (reseat) "now" else "before"}")
}

/**
 * Puts the route line's thickness (Settings > Navigation > Route line thickness, [app.vela.ui.RouteLineWidth])
 * on [style]'s route layers when the pick or the style changes. Layers made later read the pick
 * themselves. Keyed on the setting alone, never on drive progress. A composable of its own, so
 * VelaMapView carries one call for it.
 */
@Composable
private fun RouteLineWidthSync(style: Style?) {
    val f = app.vela.ui.RouteLineWidth.factor()
    LaunchedEffect(f, style) {
        val st = style ?: return@LaunchedEffect
        runCatching { applyRouteLineWidth(st, f) }.onFailure { android.util.Log.w("VelaMap", "route line width: ${it.message}") }
    }
}

/** Sets every route width for thickness [f] on the layers [style] has: the route pieces and their
 *  outlines, the preview's traffic stretches, the alternates and their edge, and the turn arrows.
 *  A line's width is paint; the arrowheads' icon size is layout, set only here. */
private fun applyRouteLineWidth(style: Style, f: Double) {
    val pieces = arrayOf(ROUTE_LAYER, ROUTE_TAIL_LAYER, ROUTE_TAIL_LAYER_B, ROUTE_AHEAD_LAYER, ROUTE_AHEAD_LAYER_B, ROUTE_CUT_LAYER, ROUTE_CUT_LAYER_B)
    val fill = routeWidth(f)
    val outline = routeOutlineWidth(f)
    for (id in pieces) {
        style.getLayer(id)?.setProperties(PropertyFactory.lineWidth(fill))
        style.getLayer(id + ROUTE_OUTLINE_SUFFIX)?.setProperties(PropertyFactory.lineWidth(outline))
    }
    style.getLayer(ROUTE_TRAFFIC_LAYER)?.setProperties(PropertyFactory.lineWidth(fill))
    style.getLayer(ALT_ROUTE_LAYER)?.setProperties(PropertyFactory.lineWidth(altRouteWidth(f)))
    style.getLayer(ALT_ROUTE_EDGE_LAYER)?.setProperties(PropertyFactory.lineWidth(altRouteEdgeWidth(f)), PropertyFactory.lineGapWidth(altRouteEdgeGap(f)))
    val near = (0 until TURN_ARROW_NEAR).map { turnArrowNearIds(it) }
    val casing = turnArrowCasingWidth(f)
    val body = turnArrowBodyWidth(f)
    val head = turnArrowHeadSize(f)
    for (id in listOf(TURN_ARROW_CASING_LAYER) + near.map { it[0] }) style.getLayer(id)?.setProperties(PropertyFactory.lineWidth(casing))
    for (id in listOf(TURN_ARROW_LAYER) + near.map { it[2] }) style.getLayer(id)?.setProperties(PropertyFactory.lineWidth(body))
    for (id in listOf(TURN_ARROW_HEAD_CASING_LAYER, TURN_ARROW_HEAD_LAYER) + near.flatMap { listOf(it[1], it[3]) }) {
        style.getLayer(id)?.setProperties(PropertyFactory.iconSize(head))
    }
}

/** The head's dark edge at icon size 1, in dp: the shaft's own, half the gap between its dark and white widths. */
private fun turnArrowHeadEdgeDp(): Float =
    (TURN_ARROW_REF_DP * (1.0 - TURN_ARROW_BODY_OF_ROUTE / TURN_ARROW_CASING_OF_ROUTE) / 2.0).toFloat()

/**
 * The arrowhead pointing up (north), the layer turns it: [edge] true is the dark edge drawn under
 * the white shaft, false the white triangle drawn over it. Built in dp with the screen's density
 * set on the bitmap, so the head keeps its size against the shaft on every screen.
 */
private fun turnArrowHeadBitmap(edge: Boolean): Bitmap {
    val dm = android.content.res.Resources.getSystem().displayMetrics
    val d = dm.density
    val e = turnArrowHeadEdgeDp()
    val fillW = TURN_ARROW_HEAD_W_DP - 2 * e
    val fillL = (fillW / 2) / kotlin.math.tan(Math.toRadians(TURN_ARROW_HEAD_TIP_DEG / 2.0)).toFloat()
    val pad = (TURN_ARROW_HEAD_PAD_DP + e) * d
    val w = kotlin.math.ceil(fillW * d + 2 * pad).toInt()
    val h = kotlin.math.ceil(fillL * d + 2 * pad).toInt()
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { density = dm.densityDpi }
    val cx = w / 2f
    val base = h - pad
    // Started mid-base, so the rounding reaches every corner.
    val path = Path().apply {
        moveTo(cx, base); lineTo(cx + fillW * d / 2, base); lineTo(cx, base - fillL * d); lineTo(cx - fillW * d / 2, base); close()
    }
    Canvas(bmp).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
        pathEffect = android.graphics.CornerPathEffect(TURN_ARROW_HEAD_ROUND_DP * d)
        if (edge) {
            color = android.graphics.Color.parseColor(TURN_ARROW_EDGE); style = Paint.Style.FILL_AND_STROKE
            strokeWidth = 2 * e * d; strokeJoin = Paint.Join.ROUND
        } else { color = 0xFFFFFFFF.toInt(); style = Paint.Style.FILL }
    })
    return bmp
}

private fun ensureTraffic(style: Style, on: Boolean) {
    val present = style.getLayer(TRAFFIC_LAYER) != null
    if (on && !present) {
        if (style.getSource(TRAFFIC_SRC) == null) {
            // Tiles up to z16 only (issue #800): past that MapLibre scales the z16 tile, which
            // Google draws with thin lines, so the close-up view reads the same everywhere. Asking
            // for z17 and z18 tiles meant up to 16 requests per z16 tile, Google throttled them
            // per connection, and the ones that never came left z13 tiles stretched into fat bands
            // next to bare patches.
            style.addSource(RasterSource(TRAFFIC_SRC, TileSet("2.2.0", app.vela.core.config.CalibrationStore.latest.trafficTileUrl).apply { maxZoom = 16f }, 256))
        }
        val layer = RasterLayer(TRAFFIC_LAYER, TRAFFIC_SRC).withProperties(
            // Subdue it: it's a browse-only overlay now (nav uses the per-segment route
            // line), and Google's baked tiles paint free-flow green everywhere — at
            // full opacity that buries the basemap and reads as noise. ~0.6 keeps the
            // red/amber congestion legible while the green recedes.
            PropertyFactory.rasterOpacity(0.6f),
            // Google's tiles expire while you drive, and a replaced tile used to pop: the old one
            // vanished and the new one appeared on the next frame, which reads as the whole
            // congestion layer flickering (user 2026-09-18). MapLibre cross-fades a tile over its
            // predecessor for this long; the default 300 ms is still a blink on a full-screen
            // overlay, and traffic has no detail that a slower fade can smear.
            PropertyFactory.rasterFadeDuration(900f),
        )
        // Below the labels, above the roads and buildings (MapLayerOrder.traffic). "Below the
        // first symbol layer" used to put it under Liberty's building fills: the first symbol is
        // the one-way arrow, which sits before `building` / `building-3d` in the style, so at
        // street zoom the gray footprints (and the 3D extrusions) painted over the congestion
        // colors (issue #521). The other looks draw their buildings under their roads, so the
        // anchor is the top road, bridge or building layer, whichever is last. With satellite on,
        // anchor above the imagery instead - the raster otherwise buries the traffic tiles entirely.
        style.place(layer, MapLayerOrder.traffic(StyleStack(style)))
    } else if (!on && present) {
        style.removeLayer(TRAFFIC_LAYER)
        style.getSource(TRAFFIC_SRC)?.let { runCatching { style.removeSource(it) } }
    }
}

/** Highlight rail lines (heavy rail + subway/light-rail/tram) drawn from the basemap's own
 *  `transportation` source-layer (OpenMapTiles `class` = rail / transit), Google-transit-layer style.
 *  No new data or network — just a colored LineLayer over the existing tiles, inserted below the first
 *  symbol layer so station/road labels stay on top. No-op if the basemap isn't OpenMapTiles (e.g. a
 *  MapTiler variant whose source id differs, or the demo style); removed cleanly when off. */
private fun ensureTransit(style: Style, on: Boolean, metro: Boolean = true, trains: Boolean = true) {
    val present = style.getLayer(TRANSIT_LAYER) != null
    // Which kinds the plain highlight draws: the Settings choice, less a kind the colored lines
    // already cover in this view. Set every call, the layer may outlive the choice.
    (style.getLayer(TRANSIT_LAYER) as? LineLayer)?.let { l ->
        if (on) l.setFilter(
            Expression.any(
                Expression.all(Expression.literal(trains), Expression.eq(Expression.get("class"), Expression.literal("rail"))),
                Expression.all(Expression.literal(metro), Expression.eq(Expression.get("class"), Expression.literal("transit"))),
            ),
        )
    }
    if (on && !present) {
        val basemapSource = basemapSrc(style) ?: return
        val layer = LineLayer(TRANSIT_LAYER, basemapSource).apply {
            setSourceLayer("transportation")
            // class = "rail" (heavy rail) or "transit" (subway / light_rail / tram / monorail).
            setFilter(
                Expression.any(
                    Expression.all(Expression.literal(trains), Expression.eq(Expression.get("class"), Expression.literal("rail"))),
                    Expression.all(Expression.literal(metro), Expression.eq(Expression.get("class"), Expression.literal("transit"))),
                ),
            )
            setProperties(
                // Subways/trams a brighter teal, heavy rail a purple — both read on light AND dark maps.
                PropertyFactory.lineColor(
                    Expression.match(
                        Expression.get("class"),
                        Expression.literal("transit"), Expression.literal(TRANSIT_SUBWAY),
                        Expression.literal(TRANSIT_RAIL),
                    ),
                ),
                PropertyFactory.lineWidth(
                    Expression.interpolate(
                        Expression.linear(), Expression.zoom(),
                        Expression.stop(8, 1.0f), Expression.stop(13, 2.4f), Expression.stop(16, 4.2f),
                    ),
                ),
                PropertyFactory.lineOpacity(0.9f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
        }
        // Above the satellite raster when imagery is on (the raster otherwise buries this -
        // same anchor bug the building overlay had); below the labels either way.
        style.place(layer, MapLayerOrder.transit(StyleStack(style)))
    } else if (!on && present) {
        runCatching { style.removeLayer(TRANSIT_LAYER) }
    }
}

// Transit lines go above the basemap's top road or bridge layer (MapLayerOrder.transit): under the
// bridges' casing and fill, a line crossing a river on a bridge vanished for its length (#648).

private const val TRANSIT_LINES_SRC = "vela-transit-lines-src"
private const val TRANSIT_LINES_LAYER = "vela-transit-lines"
private var lastTransitLines: List<app.vela.core.data.transit.Transitous.MapLine>? = null

/**
 * Rail track in each line's own color (discussion #648), from the open transit data. One
 * feature per line color on a stretch: where several lines share the track (a trunk under an
 * avenue) each gets its own strand, side by side, by a line offset that grows with zoom. A
 * line with no color of its own takes the plain highlight's color for its kind. Drawn where the
 * plain highlight is, under the labels. The source is rebuilt only when the list changes.
 */
private fun ensureTransitLines(style: Style, lines: List<app.vela.core.data.transit.Transitous.MapLine>, metro: Boolean, trains: Boolean, dark: Boolean = true) {
    runCatching { ensureTransitLabels(style, lines, metro, dark) }
    val src = style.getSourceAs<GeoJsonSource>(TRANSIT_LINES_SRC)
    if (lines.isEmpty()) {
        if (src != null) {
            runCatching { style.removeLayer(TRANSIT_LINES_LAYER) }
            runCatching { style.removeSource(TRANSIT_LINES_SRC) }
        }
        lastTransitLines = null
        return
    }
    if (src == null || lines !== lastTransitLines) {
        val features = ArrayList<Feature>(lines.size * 2)
        for (l in lines) {
            val geom = LineString.fromLngLats(l.points.map { Point.fromLngLat(it.lng, it.lat) })
            val isMetro = l.kind == app.vela.core.data.transit.Transitous.Kind.METRO
            val colors = l.colors.ifEmpty { listOf(if (isMetro) TRANSIT_SUBWAY else TRANSIT_RAIL) }
            colors.forEachIndexed { i, c ->
                features += Feature.fromGeometry(geom).apply {
                    addStringProperty("color", c)
                    addStringProperty("kind", if (isMetro) "metro" else "train")
                    // Strand position across the track, centered: -0.5 and 0.5 for two lines, -1, 0, 1 for three.
                    addNumberProperty("slot", i - (colors.size - 1) / 2.0)
                }
            }
        }
        val fc = FeatureCollection.fromFeatures(features)
        if (src == null) style.addSource(GeoJsonSource(TRANSIT_LINES_SRC, fc, GeoJsonOptions().withMaxZoom(14))) else src.setGeoJson(fc)
        lastTransitLines = lines
    }
    val filter = Expression.any(
        Expression.all(Expression.literal(metro), Expression.eq(Expression.get("kind"), Expression.literal("metro"))),
        Expression.all(Expression.literal(trains), Expression.eq(Expression.get("kind"), Expression.literal("train"))),
    )
    val existing = style.getLayer(TRANSIT_LINES_LAYER) as? LineLayer
    if (existing != null) { existing.setFilter(filter); return }
    fun width(z: Float) = when { z <= 8f -> 1.2f; z <= 11f -> 2.0f; z <= 14f -> 3.2f; else -> 4.6f }
    val layer = LineLayer(TRANSIT_LINES_LAYER, TRANSIT_LINES_SRC).apply {
        setFilter(filter)
        setProperties(
            PropertyFactory.lineColor(Expression.toColor(Expression.get("color"))),
            PropertyFactory.lineWidth(
                Expression.interpolate(
                    Expression.linear(), Expression.zoom(),
                    Expression.stop(8, width(8f)), Expression.stop(11, width(11f)), Expression.stop(14, width(14f)), Expression.stop(17, width(17f)),
                ),
            ),
            // Each strand sits one line-width from the next.
            PropertyFactory.lineOffset(
                Expression.interpolate(
                    Expression.linear(), Expression.zoom(),
                    Expression.stop(8, Expression.product(Expression.get("slot"), Expression.literal(width(8f)))),
                    Expression.stop(11, Expression.product(Expression.get("slot"), Expression.literal(width(11f)))),
                    Expression.stop(14, Expression.product(Expression.get("slot"), Expression.literal(width(14f)))),
                    Expression.stop(17, Expression.product(Expression.get("slot"), Expression.literal(width(17f)))),
                ),
            ),
            PropertyFactory.lineOpacity(0.95f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
    }
    style.place(layer, MapLayerOrder.transitLines(StyleStack(style)))
}

private const val TRANSIT_LABELS_SRC = "vela-transit-labels-src"
private const val TRANSIT_LABELS_LAYER = "vela-transit-labels"
private const val TRANSIT_PILL_PREFIX = "vela-transit-pill-"
private var lastTransitLabels: List<app.vela.core.data.transit.Transitous.MapLine>? = null
private var lastTransitPillDark: Boolean? = null

/** Black text on a light line color (the N Q R W yellow), white on everything else. */
private fun transitInk(hex: String): String {
    val c = runCatching { android.graphics.Color.parseColor(hex) }.getOrDefault(0xFF9AA0A6.toInt())
    fun lin(v: Int) = (v / 255.0).let { if (it <= 0.03928) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
    val lum = 0.2126 * lin(android.graphics.Color.red(c)) + 0.7152 * lin(android.graphics.Color.green(c)) + 0.0722 * lin(android.graphics.Color.blue(c))
    // The text color with the better contrast against the fill (WCAG ratio), so mid tones go white.
    return if ((lum + 0.05) / 0.05 > 1.05 / (lum + 0.05) * 1.6) "#000000" else "#FFFFFF"
}

/** One pill image per line color: filled with the color, a thin rim in the map's land color so it
 *  separates from the same-colored strand under it. Stretchable, so the text sizes it. */
private fun ensureTransitPill(style: Style, hex: String, dark: Boolean): String {
    val id = TRANSIT_PILL_PREFIX + hex.removePrefix("#").lowercase() + if (dark) "-d" else "-l"
    if (style.getImage(id) != null) return id
    val d = android.content.res.Resources.getSystem().displayMetrics.density
    val w = (30 * d).toInt(); val h = (22 * d).toInt(); val r = 7 * d
    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val rim = android.graphics.RectF(0.5f * d, 0.5f * d, w - 0.5f * d, h - 0.5f * d)
    c.drawRoundRect(rim, r + 0.5f * d, r + 0.5f * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (dark) 0xFF202124.toInt() else 0xFFFFFFFF.toInt() })
    val fill = android.graphics.RectF(2f * d, 2f * d, w - 2f * d, h - 2f * d)
    val fc = runCatching { android.graphics.Color.parseColor(hex) }.getOrDefault(0xFF9AA0A6.toInt())
    c.drawRoundRect(fill, r - d, r - d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fc })
    style.addImage(
        id, bmp,
        listOf(org.maplibre.android.maps.ImageStretches(r + 2 * d, w - r - 2 * d)),
        listOf(org.maplibre.android.maps.ImageStretches(r + 2 * d, h - r - 2 * d)),
        org.maplibre.android.maps.ImageContent(6 * d, 4 * d, w - 6 * d, h - 4 * d),
    )
    return id
}

/** The [from, to] fraction of a polyline, by length. */
private fun lineSlice(pts: List<LatLng>, from: Double, to: Double): List<LatLng> {
    if (pts.size < 2) return pts
    val cum = DoubleArray(pts.size)
    for (i in 1 until pts.size) cum[i] = cum[i - 1] + pts[i - 1].distanceTo(pts[i])
    val total = cum.last().takeIf { it > 0 } ?: return pts
    fun at(m: Double): LatLng {
        val i = cum.indexOfFirst { it >= m }.let { if (it <= 0) 1 else it }
        val seg = (cum[i] - cum[i - 1]).takeIf { it > 0 } ?: return pts[i]
        val t = (m - cum[i - 1]) / seg
        return LatLng(pts[i - 1].lat + (pts[i].lat - pts[i - 1].lat) * t, pts[i - 1].lng + (pts[i].lng - pts[i - 1].lng) * t)
    }
    val a = total * from; val b = total * to
    return listOf(at(a)) + pts.indices.filter { cum[it] > a && cum[it] < b }.map { pts[it] } + listOf(at(b))
}

/**
 * The metro lines' letters along their track (#648): lines that share a color share a strand
 * (the B, D, F and M are all orange), so only the letter tells them apart. One label per stretch,
 * at its middle, on a dark pill so every line color reads (yellow too), each letter in its own
 * line's color through a format expression over the feature's `n0..n5` / `c0..c5`. From z13, and
 * placed below the business icons so they keep their spots.
 */
private fun ensureTransitLabels(style: Style, lines: List<app.vela.core.data.transit.Transitous.MapLine>, metro: Boolean, dark: Boolean) {
    val src = style.getSourceAs<GeoJsonSource>(TRANSIT_LABELS_SRC)
    val labeled = if (metro) lines.filter { it.labels.isNotEmpty() } else emptyList()
    if (labeled.isEmpty()) {
        if (src != null) {
            runCatching { style.removeLayer(TRANSIT_LABELS_LAYER) }
            runCatching { style.removeSource(TRANSIT_LABELS_SRC) }
        }
        lastTransitLabels = null
        return
    }
    // BADGES IN THE LINE'S OWN COLOR (user 2026-10-03). Letters in the line color on a white pill
    // were unreadable for the light colors (the yellow N Q R W, the orange B D F M); the pill is
    // now filled with the line color and the letters are black or white by contrast, the MTA
    // bullet look, the same in both themes. A pill has one fill, so a stretch several colors
    // share gets one pill per color, each at the middle of its own share of the stretch.
    if (src == null || lines !== lastTransitLabels || lastTransitPillDark != dark) {
        val features = ArrayList<Feature>()
        for (l in labeled) {
            val groups = l.labels.groupBy { it.second }.entries.toList()
            groups.forEachIndexed { gi, (color, members) ->
                val part = if (groups.size == 1) l.points else lineSlice(l.points, gi.toDouble() / groups.size, (gi + 1.0) / groups.size)
                if (part.size < 2) return@forEachIndexed
                features += Feature.fromGeometry(LineString.fromLngLats(part.map { Point.fromLngLat(it.lng, it.lat) })).apply {
                    addStringProperty("n", members.joinToString("  ") { it.first }) // two spaces: one read as a run of letters
                    addStringProperty("ink", transitInk(color))
                    addStringProperty("pill", ensureTransitPill(style, color, dark))
                }
            }
        }
        val fc = FeatureCollection.fromFeatures(features)
        if (src == null) style.addSource(GeoJsonSource(TRANSIT_LABELS_SRC, fc, GeoJsonOptions().withMaxZoom(16))) else src.setGeoJson(fc)
        lastTransitLabels = lines
        lastTransitPillDark = dark
    }
    if (style.getLayer(TRANSIT_LABELS_LAYER) != null) return
    val layer = SymbolLayer(TRANSIT_LABELS_LAYER, TRANSIT_LABELS_SRC).withProperties(
        PropertyFactory.textField(Expression.get("n")),
        PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
        PropertyFactory.textSize(12.5f),
        PropertyFactory.textColor(Expression.toColor(Expression.get("ink"))),
        PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE_CENTER),
        PropertyFactory.iconImage(Expression.get("pill")),
        PropertyFactory.iconTextFit(Property.ICON_TEXT_FIT_BOTH),
        PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
        PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_VIEWPORT),
        PropertyFactory.textPadding(6f),
    ).apply { setMinZoom(13f) }
    style.place(layer, MapLayerOrder.transitLabels(StyleStack(style)))
}

private const val SAT_SRC = "vela-sat-src"
private const val SAT_LAYER = "vela-sat"
private const val SAT_ROADS_LAYER = "vela-sat-roads"
// Esri World Imagery, the openly usable satellite tile service (attribution shown by the map UI
// while the layer is on). z/y/x order; 19 is the safe global max.
private const val SAT_TILES = "https://services.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}"

private const val SAT_DEEP_LAYER = "vela-sat-deep"
private const val SAT_DEEP_SRC = "vela-sat-deep-src" // suffixed with the provider+level so a change swaps cleanly

/** The deep-imagery layer for the current area: Esri at its probed native max level, or the Google
 *  fallback to z21. The source id carries provider+level, so moving between areas with different
 *  coverage tears the stale source down instead of stretching its old cap. Idempotent like
 *  [ensureSatellite]; `deep == 0` (or satellite off) removes everything. */
private fun ensureSatelliteDeep(style: Style, on: Boolean, deep: Int) {
    val google = deep < 0
    val wantId = when {
        !on || deep == 0 -> null
        google -> "$SAT_DEEP_SRC-g$deep"
        else -> "$SAT_DEEP_SRC-esri-$deep"
    }
    val current = style.getLayer(SAT_DEEP_LAYER)
    val currentSrc = style.sources.firstOrNull { it.id.startsWith(SAT_DEEP_SRC) }?.id
    if (currentSrc == wantId && (current != null) == (wantId != null)) return
    if (current != null) style.removeLayer(current)
    style.sources.filter { it.id.startsWith(SAT_DEEP_SRC) }.forEach { runCatching { style.removeSource(it) } }
    if (wantId == null) return
    val base = style.getLayer(SAT_LAYER) ?: return // base imagery must exist to sit on
    // Google's imagery (calibration `satelliteTileUrl`) is the deep-zoom fallback only, where Esri's
    // coverage stops. Outside cities Google upsamples rather than 404s, so it never paints holes;
    // a true 404 (open ocean) falls back to the overzoomed parent tile like any failed raster fetch.
    val tiles = if (google) app.vela.core.config.CalibrationStore.latest.satelliteTileUrl else SAT_TILES
    // Google to z21; Esri at its own level, which MapLibre stretches past it.
    val max = if (google) 21f else deep.toFloat()
    val (fadeFrom, fadeTo) = SatDeep.fade(deep)
    style.addSource(RasterSource(wantId, TileSet("2.2.0", tiles).apply { maxZoom = max }, 256))
    val layer = RasterLayer(SAT_DEEP_LAYER, wantId).withProperties(
        // Same dim + desaturate as the base imagery so labels stay readable (see ensureSatellite).
        PropertyFactory.rasterBrightnessMax(0.80f),
        PropertyFactory.rasterSaturation(-0.1f),
        // CROSS-FADE the deep tiles in over ~a zoom level instead of popping: Esri's z20+ metro
        // tiles come from a DIFFERENT capture program (newer aerials) than the z17-19 satellite
        // mosaic, so the handover is an era/lighting flip in the data itself - Google's app has
        // the same seam and hides it exactly this way. Below the fade the base (era A) shows
        // through; by z19.6 the deep capture (era B) fully owns the view.
        // Where Esri stops at 17 or 18 (issue #1018) the fade sits lower and ends by the zoom the
        // base asks for the missing level, and Esri's own last level stretched needs none.
        PropertyFactory.rasterOpacity(
            if (fadeTo > fadeFrom) Expression.interpolate(
                Expression.linear(), Expression.zoom(),
                Expression.stop(fadeFrom, 0f),
                Expression.stop(fadeTo, 1f),
            ) else Expression.literal(1f),
        ),
    )
    // The fade's first stop: below it the layer would be invisible yet loading tiles.
    layer.minZoom = fadeFrom
    style.addLayerAbove(layer, base.id)
}

/** Satellite imagery under the SYMBOL stack: the raster covers the vector fills and road lines,
 *  but every label, POI, route line and Vela layer keeps drawing on top (hybrid look). Same
 *  add/remove idempotence as [ensureTransit]; removing restores the vector map untouched. */
/** All drawable coordinates of a transit itinerary in travel order, for the camera fit. */
private fun transitPreviewCoords(itin: app.vela.core.model.TransitItinerary?): List<LatLng> {
    if (itin == null) return emptyList()
    val out = mutableListOf<LatLng>()
    itin.steps.forEach { s ->
        if (s.mode == app.vela.core.model.TransitMode.WALK) {
            s.walkFrom?.let { out.add(it) }
            s.walkTo?.let { out.add(it) }
        } else {
            s.boardStop?.location?.let { out.add(it) }
            s.intermediateStops.forEach { st -> st.location?.let { out.add(it) } }
            s.alightStop?.location?.let { out.add(it) }
        }
    }
    return out
}

/** One leg's drawable coordinates (walk endpoints, or a ride's stop chain) for the per-leg
 *  camera framing during step-by-step transit nav (issue #232). Null/empty = no geometry. */
private fun transitLegCoords(itin: app.vela.core.model.TransitItinerary?, leg: Int): List<LatLng>? {
    val s = itin?.steps?.getOrNull(leg) ?: return null
    // A bike-share ride is framed by its path: its two stations alone leave the streets between
    // them off screen.
    if (s.mode == app.vela.core.model.TransitMode.BIKE_SHARE) TransitShapes.of(s)?.let { return it }
    return if (s.mode == app.vela.core.model.TransitMode.WALK) {
        listOfNotNull(s.walkFrom, s.walkTo)
    } else {
        buildList {
            s.boardStop?.location?.let { add(it) }
            s.intermediateStops.forEach { st -> st.location?.let { add(it) } }
            s.alightStop?.location?.let { add(it) }
        }
    }
}

/**
 * Issue #233: draw the expanded transit itinerary's legs on the map. Ride legs are a line in the
 * agency's own color THROUGH the stops (board + intermediates + alight all carry coordinates in
 * the itinerary payload; stop-to-stop chords, not the track geometry, which the keyless data does
 * not carry) with white stop dots on top (board/alight large, in-between small); walk legs are a
 * dotted gray link, Google's grammar. Null clears everything. Layers insert below the route line
 * layer, which is empty in transit mode, so the drawing sits exactly where a drawn route would:
 * above roads and the satellite raster, below every label.
 */
private fun ensureTransitPreview(style: Style, itin: app.vela.core.model.TransitItinerary?) {
    if (itin == null) {
        runCatching { style.removeLayer(TRANSIT_PREV_STOPS_LAYER) }
        runCatching { style.removeLayer(TRANSIT_PREV_RIDE_LAYER) }
        runCatching { style.removeLayer(TRANSIT_PREV_WALK_LAYER) }
        runCatching { style.removeSource(TRANSIT_PREV_SRC) }
        return
    }
    val feats = mutableListOf<Feature>()
    // Chains leg endpoints: a walk leg missing walkFrom (rare) starts from wherever the previous
    // leg ended instead of dropping the link.
    var cursor: LatLng? = null
    itin.steps.forEach { s ->
        if (s.mode == app.vela.core.model.TransitMode.WALK) {
            val a = s.walkFrom ?: cursor
            val b = s.walkTo
            val walked = TransitShapes.of(s)
            if (walked != null) {
                feats += Feature.fromGeometry(LineString.fromLngLats(walked.map { Point.fromLngLat(it.lng, it.lat) }))
                    .apply { addStringProperty("kind", "walk") }
            } else if (a != null && b != null && (a.lat != b.lat || a.lng != b.lng)) {
                feats += Feature.fromGeometry(
                    LineString.fromLngLats(listOf(Point.fromLngLat(a.lng, a.lat), Point.fromLngLat(b.lng, b.lat))),
                ).apply { addStringProperty("kind", "walk") }
            }
            if (b != null) cursor = b
        } else {
            val pts = buildList {
                s.boardStop?.location?.let { add(it) }
                s.intermediateStops.forEach { st -> st.location?.let { add(it) } }
                s.alightStop?.location?.let { add(it) }
            }
            if (pts.size >= 2) {
                val color = s.line?.colorHex?.takeIf { it.startsWith("#") }
                    ?: if (s.mode == app.vela.core.model.TransitMode.BIKE_SHARE) TRANSIT_PREV_BIKE_SHARE_COLOR else TRANSIT_PREV_FALLBACK_COLOR
                // The ride's real path where one is known (issue #677), else straight lines through
                // the stops. The stop dots below stay on the stops either way.
                val line = TransitShapes.of(s) ?: pts
                feats += Feature.fromGeometry(LineString.fromLngLats(line.map { Point.fromLngLat(it.lng, it.lat) }))
                    .apply { addStringProperty("kind", "ride"); addStringProperty("c", color) }
                pts.forEachIndexed { i, p ->
                    feats += Feature.fromGeometry(Point.fromLngLat(p.lng, p.lat)).apply {
                        addStringProperty("kind", "stop")
                        addStringProperty("c", color)
                        addNumberProperty("r", if (i == 0 || i == pts.lastIndex) 5f else 2.8f)
                    }
                }
                cursor = pts.last()
            }
        }
    }
    val fc = FeatureCollection.fromFeatures(feats)
    (style.getSource(TRANSIT_PREV_SRC) as? GeoJsonSource)?.let { it.setGeoJson(fc); return }
    style.addSource(GeoJsonSource(TRANSIT_PREV_SRC, fc))
    val walk = LineLayer(TRANSIT_PREV_WALK_LAYER, TRANSIT_PREV_SRC).apply {
        setFilter(Expression.eq(Expression.get("kind"), Expression.literal("walk")))
        setProperties(
            PropertyFactory.lineColor(TRANSIT_PREV_WALK_COLOR),
            PropertyFactory.lineWidth(
                Expression.interpolate(
                    Expression.linear(), Expression.zoom(),
                    Expression.stop(10f, 2.5f), Expression.stop(16f, 5f),
                ),
            ),
            // Round caps + a tight dash read as Google's walking DOTS, not a dashed line.
            PropertyFactory.lineDasharray(arrayOf(0.1f, 1.8f)),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
        )
    }
    style.addLayerBelow(walk, ROUTE_LAYER)
    val ride = LineLayer(TRANSIT_PREV_RIDE_LAYER, TRANSIT_PREV_SRC).apply {
        setFilter(Expression.eq(Expression.get("kind"), Expression.literal("ride")))
        setProperties(
            PropertyFactory.lineColor(Expression.toColor(Expression.get("c"))),
            PropertyFactory.lineWidth(
                Expression.interpolate(
                    Expression.linear(), Expression.zoom(),
                    Expression.stop(10f, 4f), Expression.stop(16f, 9f),
                ),
            ),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
    }
    style.addLayerBelow(ride, ROUTE_LAYER)
    val stops = CircleLayer(TRANSIT_PREV_STOPS_LAYER, TRANSIT_PREV_SRC).apply {
        setFilter(Expression.eq(Expression.get("kind"), Expression.literal("stop")))
        setProperties(
            PropertyFactory.circleRadius(Expression.get("r")),
            PropertyFactory.circleColor("#FFFFFF"),
            PropertyFactory.circleStrokeColor(Expression.toColor(Expression.get("c"))),
            PropertyFactory.circleStrokeWidth(2f),
        )
    }
    style.addLayerBelow(stops, ROUTE_LAYER)
}

private fun ensureSatellite(style: Style, on: Boolean) {
    val present = style.getLayer(SAT_LAYER) != null
    if (on && !present) {
        if (style.getSource(SAT_SRC) == null) {
            style.addSource(RasterSource(SAT_SRC, TileSet("2.2.0", SAT_TILES).apply { maxZoom = 19f }, 256))
        }
        val layer = RasterLayer(SAT_LAYER, SAT_SRC).withProperties(
            // Dim + desaturate a touch so the white-halo labels stay readable over bright
            // roofs/concrete (Google's hybrid does the same; full-brightness imagery drowned
            // street names, user 2026-07-13).
            PropertyFactory.rasterBrightnessMax(0.80f),
            PropertyFactory.rasterSaturation(-0.1f),
        )
        // Above the top road, bridge or building layer, where the basemap's geometry ends
        // (MapLayerOrder.satellite). Liberty draws its buildings above its roads, the other looks
        // under them, so a photo above `building` sat under their roads. "Below the first symbol
        // layer" sank it under half of Liberty's geometry the same way (user 2026-07-13).
        style.place(layer, MapLayerOrder.satellite(StyleStack(style)))
        // Ghost roads over the photo (Google hybrid does this): a single translucent white line
        // layer from the basemap's transportation source, above the raster, below the labels -
        // without it the road network disappears into tree cover and the map stops being
        // navigable as a map (user 2026-07-13).
        // Re-seat the overlay lines above the fresh raster: they were anchored for the vector
        // map and the raster would bury them (transit lines vanished under imagery, user
        // 2026-07-13). Removing here lets this same pass's ensureTraffic/ensureTransit re-add
        // them with the satellite-aware anchor.
        runCatching { style.removeLayer(TRANSIT_LAYER) }
        runCatching { style.removeLayer(TRAFFIC_LAYER) }
        // Drawings and custom maps the same way (issue #816): their fills and lines re-seat above
        // the raster, from the sources that still hold them.
        for (id in listOf(SHAPES_FILL, SHAPES_DRAFT_FILL, SHAPES_LINE, SHAPES_DRAFT_LINE)) runCatching { style.removeLayer(id) }
        if (style.getSource(SHAPES_SRC) != null) runCatching { ensureShapeLayers(style) }
        if (style.getLayer(SAT_ROADS_LAYER) == null && basemapSrc(style) != null) {
            val roads = LineLayer(SAT_ROADS_LAYER, basemapSrc(style) ?: "openmaptiles").apply {
                setSourceLayer("transportation")
                setProperties(
                    // Freeways read YELLOW like the Google app's hybrid layer; everything else
                    // stays the translucent white (user 2026-07-13).
                    PropertyFactory.lineColor(
                        Expression.match(
                            Expression.get("class"),
                            Expression.literal("motorway"), Expression.literal("#F7DD7C"),
                            Expression.literal("trunk"), Expression.literal("#F7DD7C"),
                            Expression.literal("#FFFFFF"),
                        ),
                    ),
                    PropertyFactory.lineOpacity(
                        Expression.match(
                            Expression.get("class"),
                            Expression.literal("motorway"), Expression.literal(0.55f),
                            Expression.literal("trunk"), Expression.literal(0.50f),
                            Expression.literal(0.38f),
                        ),
                    ),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineWidth(
                        Expression.interpolate(
                            Expression.exponential(1.5f), Expression.zoom(),
                            Expression.stop(8, Expression.match(
                                Expression.get("class"),
                                Expression.literal("motorway"), Expression.literal(1.6f),
                                Expression.literal("trunk"), Expression.literal(1.4f),
                                Expression.literal(0.6f),
                            )),
                            Expression.stop(18, Expression.match(
                                Expression.get("class"),
                                Expression.literal("motorway"), Expression.literal(14f),
                                Expression.literal("trunk"), Expression.literal(12f),
                                Expression.literal("primary"), Expression.literal(10f),
                                Expression.literal(7f),
                            )),
                        ),
                    ),
                )
            }
            style.addLayerAbove(roads, SAT_LAYER)
        }
        runCatching { liftWaterLabels(style) }
    } else if (!on && present) {
        runCatching { style.removeLayer(SAT_LAYER) }
        runCatching { style.removeLayer(SAT_ROADS_LAYER) }
        runCatching { ensureSatelliteDeep(style, false, 0) } // deep imagery rides the base layer off
    }
}

/**
 * Satellite label treatment: EVERY text on the map goes white with a robust black halo -
 * street names already got this look, and over imagery it's the only combination that reads
 * on both dark tree cover and bright rooftops (Google hybrid does the same for POIs, cities,
 * water, everything). Runs AFTER applyMapTheme/applyToLiberty so it overrides the category
 * tints; the satellite toggle reloads the style (styleKey carries sat=), so switching back
 * restores the normal palette from a clean slate. Shield layers are skipped - their text
 * sits INSIDE a shield icon and white-on-white would erase the route number.
 */
private fun applySatelliteLabels(style: Style) {
    style.layers.forEach { layer ->
        if (layer !is SymbolLayer) return@forEach
        if (layer.id.contains("shield")) return@forEach
        layer.setProperties(
            PropertyFactory.textColor("#FFFFFF"),
            PropertyFactory.textHaloColor("#000000"),
            PropertyFactory.textHaloWidth(1.8f),
        )
    }
}

/** Route shields: Google-style bitmaps over the sprite's outline-only ones plus text-fit on the
 *  three shield layers, see [RoadShields]. Runs after the theme pass on every style (re)load. */
private fun emphasizeShields(context: android.content.Context, style: Style) {
    RoadShields.install(style, context.resources.displayMetrics.density, basemapSrc(style))
}

/**
 * Recolor the OpenFreeMap (OpenMapTiles) style for a cleaner look and a proper
 * dark theme that follows the system. We reload the style when the theme flips
 * (see styleKey), so each pass starts from Liberty's defaults — no need to undo.
 * No-ops on non-OpenMapTiles styles (e.g. the MapLibre demo basemap). Keyless.
 */

/** Two business names for the same place, allowing for the usual drift between sources
 *  ("Panera Bread" vs "Panera", "Joe's Cafe" vs "Joes Cafe"): they share as many words as the
 *  shorter name has, capped at two. Mirrors MapViewModel.nameAgrees. */
// Compiled ONCE. Building a Regex per call put Pattern.compile on the main thread for every
// basemap POI in the loaded tiles (thousands in a dense city), and the OSM fill-in's idle pass
// hung the map for seconds on a San Francisco view (ANR, 2026-09-16).
private val NAME_PUNCT = Regex("[^\\p{L}\\p{N} ]")
private val NAME_SPACES = Regex("\\s+")

/** The shared same-business rule (`core/util/PlaceNames`): the old two-shared-words test read
 *  "Russell Park Apartments" and "Orchard Park Apartments" as one place and hid the open twin. */
private fun namesAgree(a: String, b: String): Boolean = app.vela.core.util.PlaceNames.agree(a, b)

/** The style JSON with its `openmaptiles` vector source pointed at [archive] (a `pmtiles://file://`
 *  URI of a planetiler bake in the same OpenMapTiles schema OpenFreeMap serves), so an installed
 *  region draws from disk. Same layers, same look; only the source changes. `BasemapPick.CACHED`
 *  keeps the source and takes only the fonts and sprite from disk. Null = unchanged. */
private fun withLocalBasemap(context: android.content.Context, json: String, archive: String?): String {
    if (archive == null) return json
    if (archive == app.vela.offline.BasemapPick.CACHED) return runCatching {
        // Offline away from the downloaded regions: the streamed source stays for MapLibre's tile
        // cache, and the fonts and sprite come from files/ as for a mounted archive.
        localBasemapLayerIds.clear()
        val out = app.vela.offline.OfflineStyleJson.filesFonts(
            json,
            glyphs = app.vela.offline.GlyphPackStore.glyphUrl(context),
            sprite = app.vela.offline.GlyphPackStore.spriteUrl(context),
        )
        android.util.Log.i("VelaBasemap", "style tile source -> streamed, from the map cache (fonts and sprite from files)")
        out
    }.getOrElse { android.util.Log.w("VelaBasemap", "style rewrite failed", it); json }
    return runCatching {
        // Every layer moves to a NEW id the map adds after the style loads (OfflineStyleJson.mount),
        // and the glyphs and sprite come from files/.
        val mounted = app.vela.offline.OfflineStyleJson.mount(
            json,
            glyphs = app.vela.offline.GlyphPackStore.glyphUrl(context),
            sprite = app.vela.offline.GlyphPackStore.spriteUrl(context),
        )
        localBasemapLayerIds.clear()
        localBasemapLayerIds += mounted.layerIds
        val shown = if (app.vela.offline.BasemapPick.joinedParts(archive) != null) "downloaded regions joined" else archive.substringAfterLast('/')
        android.util.Log.i("VelaBasemap", "style tile source -> $shown (${mounted.layerIds.size} layers re-pointed)")
        mounted.json
    }.getOrElse { android.util.Log.w("VelaBasemap", "style rewrite failed", it); json }
}

private const val SHAPES_SRC = "vela-shapes-src"
private const val SHAPES_FILL = "vela-shapes-fill"
private const val SHAPES_LINE = "vela-shapes-line"
private const val SHAPES_LABEL = "vela-shapes-label"
private const val SHAPES_AREA_LABEL = "vela-shapes-area-label"
// The shape being drawn and its points: a source of their own, so moving a point uploads one shape.
private const val SHAPES_DRAFT_SRC = "vela-shapes-draft-src"
private const val SHAPES_DRAFT_FILL = "vela-shapes-draft-fill"
private const val SHAPES_DRAFT_LINE = "vela-shapes-draft-line"

/**
 * The sources and layers of [ensureShapes] and [ensureShapeDraft], added together once per style
 * so their order never depends on which came first. Under the place dots and the route (on the
 * imagery when it is on): the saved areas' fill, the drawn area's, the saved outlines and lines,
 * the drawn one's. With the pins, under the stations and the location dot: the saved shapes'
 * names (along a line, in the middle of an area), then the drawn shape's points.
 */
private fun ensureShapeLayers(style: Style) {
    if (style.getSource(SHAPES_SRC) == null) {
        style.addSource(GeoJsonSource(SHAPES_SRC, GeoJsonOptions().withMaxZoom(16)))
        style.addSource(GeoJsonSource(SHAPES_DRAFT_SRC, GeoJsonOptions().withMaxZoom(16)))
    }
    if (style.getLayer(SHAPES_LINE) != null) return
    // Above the satellite imagery when it is on: anchored under the labels alone, the lines and
    // fills sat under the raster and a drawing showed as bare points (issue #816). The satellite
    // toggle drops these four layers and calls back here, so they re-seat on the fresh raster.
    var slot = MapLayerOrder.shapes(StyleStack(style))
    val isArea = Expression.eq(Expression.get("area"), Expression.literal(true))
    fun fill(id: String, src: String) = FillLayer(id, src).withFilter(isArea).withProperties(
        PropertyFactory.fillColor(Expression.toColor(Expression.get("fill"))),
        PropertyFactory.fillOpacity(Expression.get("fillOpacity")),
    )
    fun line(id: String, src: String) = LineLayer(id, src).withProperties(
        PropertyFactory.lineColor(Expression.toColor(Expression.get("color"))),
        PropertyFactory.lineOpacity(Expression.get("opacity")),
        PropertyFactory.lineWidth(Expression.get("width")),
        PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
    )
    for (l in listOf(
        fill(SHAPES_FILL, SHAPES_SRC), fill(SHAPES_DRAFT_FILL, SHAPES_DRAFT_SRC),
        line(SHAPES_LINE, SHAPES_SRC), line(SHAPES_DRAFT_LINE, SHAPES_DRAFT_SRC),
    )) {
        style.place(l, slot)
        if (slot is MapLayerOrder.Slot.Above) slot = MapLayerOrder.Slot.Above(l.id) // in order, each on the last
    }
    if (style.getLayer(SHAPES_LABEL) != null) return // the labels and the dots are in already
    fun label(id: String, area: Boolean) = SymbolLayer(id, SHAPES_SRC)
        .withFilter(if (area) isArea else Expression.not(isArea))
        .withProperties(
            PropertyFactory.textField(Expression.get("name")),
            PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
            PropertyFactory.textSize(12f),
            PropertyFactory.textColor(Expression.toColor(Expression.get("color"))),
            PropertyFactory.textHaloColor("#FFFFFF"), PropertyFactory.textHaloWidth(1.4f),
            PropertyFactory.symbolPlacement(if (area) Property.SYMBOL_PLACEMENT_POINT else Property.SYMBOL_PLACEMENT_LINE),
        ).apply { minZoom = 12f }
    // Each under the same layer, so each next one above the last.
    val labels = MapLayerOrder.drawingLabels(StyleStack(style))
    style.place(label(SHAPES_LABEL, area = false), labels); style.place(label(SHAPES_AREA_LABEL, area = true), labels)
    // The points of a shape being drawn.
    style.place(
        CircleLayer("vela-shapes-dots", SHAPES_DRAFT_SRC).withFilter(Expression.eq(Expression.get("dot"), Expression.literal(true))).withProperties(
            PropertyFactory.circleRadius(5f), PropertyFactory.circleColor("#FFFFFF"),
            PropertyFactory.circleStrokeWidth(2f), PropertyFactory.circleStrokeColor("#202124"),
        ),
        labels,
    )
}

/** One shape as a feature: an area when closed with three points or more, else a line. [idx] is
 *  what a tap on it hands to `onShapeTap`. */
private fun shapeFeature(s: app.vela.core.model.MapShape, idx: Int): Feature? {
    fun hex(c: Long) = String.format("#%06X", c and 0xFFFFFF)
    fun alpha(c: Long) = ((c shr 24) and 0xFF) / 255f
    val pts = s.pts.chunked(2).mapNotNull { if (it.size == 2) Point.fromLngLat(it[1], it[0]) else null }
    if (pts.size < 2) return null
    val f = if (s.closed && pts.size >= 3) {
        val ring = if (pts.first() == pts.last()) pts else pts + pts.first()
        Feature.fromGeometry(org.maplibre.geojson.Polygon.fromLngLats(listOf(ring)))
    } else Feature.fromGeometry(LineString.fromLngLats(pts))
    f.addBooleanProperty("area", s.closed && pts.size >= 3)
    f.addNumberProperty("idx", idx)
    f.addStringProperty("name", s.name)
    f.addStringProperty("color", hex(s.color)); f.addNumberProperty("opacity", alpha(s.color).coerceAtLeast(0.35f))
    f.addNumberProperty("width", s.width)
    val fillC = s.fill ?: s.color
    f.addStringProperty("fill", hex(fillC)); f.addNumberProperty("fillOpacity", if (s.fill != null) alpha(fillC).coerceIn(0.08f, 0.7f) else 0f)
    return f
}

/**
 * The lines and areas of imported custom maps (Google My Maps, issue #669) and of saved drawings,
 * in their own colors. One GeoJSON source, rebuilt when the set changes. The shape being drawn is
 * not in it (see [ensureShapeDraft]).
 */
private fun ensureShapes(style: Style, shapes: List<app.vela.core.model.MapShape>) {
    if (style.getLayer(SHAPES_LINE) == null) {
        if (shapes.isEmpty() && style.getSource(SHAPES_SRC) == null) return
        ensureShapeLayers(style)
    }
    val features = shapes.mapNotNull { s -> shapeFeature(s, shapes.indexOf(s)) }
    (style.getSource(SHAPES_SRC) as? GeoJsonSource)?.setGeoJson(FeatureCollection.fromFeatures(features))
}

/** The shape being drawn and a dot per point of it, on a source of their own: this, not the saved
 *  set, is what a dragged point uploads on every move event. Its index is never read (while
 *  drawing, a tap adds a point). */
private fun ensureShapeDraft(style: Style, draft: app.vela.core.model.MapShape?, dots: List<LatLng>) {
    if (style.getLayer(SHAPES_DRAFT_LINE) == null) {
        if (draft == null && dots.isEmpty() && style.getSource(SHAPES_DRAFT_SRC) == null) return
        ensureShapeLayers(style)
    }
    val dotFeatures = dots.map { Feature.fromGeometry(Point.fromLngLat(it.lng, it.lat)).apply { addBooleanProperty("dot", true); addBooleanProperty("area", false) } }
    (style.getSource(SHAPES_DRAFT_SRC) as? GeoJsonSource)?.setGeoJson(
        FeatureCollection.fromFeatures(listOfNotNull(draft?.let { shapeFeature(it, -1) }) + dotFeatures),
    )
}

/** Street-name spacing along a line (Liberty leaves MapLibre's 250): at 250 most blocks of a town
 *  grid carried no name at street zoom while Google names every street; 140 names each block's street
 *  once or twice without repeating it down the screen (4a, 2026-10-03). */
private const val ROAD_NAME_SPACING_PX = 140.0

private fun roadWidthScale(): Double = app.vela.ui.AppTune.value("roadWidthScale", 1.0).coerceIn(0.0, 3.0)

/** A line's width by zoom: the wider of [base] (dp stops, exponential 1.5) and [realM] meters at
 *  [roadWidthScale], capped at [capDp], less [minus] (dp) at each zoom, all times [scale] (the
 *  route line's thickness setting). Stops every half level. */
private fun realWidthCurve(base: FloatArray, realM: Double, capDp: Double, scale: Double = 1.0, minus: (Double) -> Double = { 0.0 }): Expression {
    val stops = (10..40).map { it / 2.0 }.map { z ->
        Expression.stop(z.toFloat(), ((realWidthDp(base, realM, capDp, z) - minus(z)) * scale).coerceAtLeast(0.0).toFloat())
    }.toTypedArray()
    return Expression.interpolate(Expression.linear(), Expression.zoom(), *stops)
}

/** [realWidthCurve]'s width at zoom [z], in dp. */
private fun realWidthDp(base: FloatArray, realM: Double, capDp: Double, z: Double): Double {
    val m = realM * roadWidthScale()
    return maxOf(RoadWidths.expInterp(base, z, 1.5), if (m > 0) minOf(capDp, RoadWidths.dp(m, z)) else 0.0)
}

/** Street-name spacing by zoom (2026-10-03, issue #655): [base] px up to z16, widening to
 *  [ROAD_NAME_SPACING_CLOSE_PX] by z18. Up close a block fills most of the screen, so 140 px repeated
 *  each name several times along it, and in a dense downtown the extra labels were part of what
 *  took a 50 m-scale pan under 60 fps. */
private fun roadNameSpacingExpr(base: Float): Expression {
    val close = (app.vela.ui.AppTune.local("roadNameSpacingClose") ?: ROAD_NAME_SPACING_CLOSE_PX).toFloat().coerceAtLeast(base)
    // Past z18 the spacing keeps growing (2026-10-04, same issue): the tiles stop at z14, so at z20
    // one tile is 64 screens wide and every road in it repeated its name every 300 px along its
    // whole length, on screen or not. Measured on the 4a over downtown Montreal at z20.5: 23 fps,
    // 46 with street names hidden, while hiding the business icons gained 3.
    val far = (app.vela.ui.AppTune.local("roadNameSpacingMax") ?: ROAD_NAME_SPACING_MAX_PX).toFloat().coerceAtLeast(close)
    return Expression.interpolate(
        Expression.linear(), Expression.zoom(),
        Expression.stop(16f, base), Expression.stop(18f, close),
        Expression.stop(19f, close + (far - close) * 0.2f), Expression.stop(20f, close + (far - close) * 0.55f), Expression.stop(21f, far),
    )
}
private const val ROAD_NAME_SPACING_MAX_PX = 1500.0
/** A low-ranked office or small practice past this rank in its ~400 m cell is not drawn. */
private const val GENERIC_HIDE_RANK = 120.0
/** From here the hidden ones draw as dots again (about the 30 ft scale), and from the second
 *  zoom every generic place in the block budget gets its pin and name. */
private const val GENERIC_REVEAL_ZOOM = 19.5f
private const val GENERIC_ICON_ZOOM = 20.3f
private const val ROAD_NAME_SPACING_CLOSE_PX = 300.0

/** The Google ambient layer's names by zoom x prominence, every step moved out by [sooner] zooms
 *  (Settings > Places > Place names). */
private fun ambientLabelField(sooner: Int): Expression {
    fun from(prom: Double) = Expression.switchCase(
        Expression.gte(Expression.get("prominence"), Expression.literal(prom)),
        Expression.get("name"),
        Expression.literal(""),
    )
    return Expression.step(
        Expression.zoom(),
        // below z15.5: only true landmarks (malls, big-box, the 1000-review anchors)
        from(6.0),
        // z15.5+: established places join
        Expression.stop(15.5f - sooner, from(5.0)),
        // z16.5+ (street level): any real business; 0-review junk stays a bare dot
        Expression.stop(16.5f - sooner, from(3.0)),
        // z17.5+ (single-lot zoom): everything visible gets its name
        Expression.stop(17.5f - sooner, Expression.get("name")),
    )
}

/**
 * Buildings in a drive's far tiles. The footprints draw from zoom 16 (`building` and the
 * `vela-ovl-*` overlay layers), and a layer's minzoom is also checked against each TILE's zoom:
 * on a tilted drive the far part of the view loads at lower detail (tile LOD), so every tile
 * there lost its houses, and they came and went a tile at a time ahead of the car (user drive
 * 2026-12-02). While [navBuildingFloor] is set the layers take tiles from
 * [NAV_BUILDING_TILE_FLOOR] up and stay hidden below camera zoom 16 by their opacity instead,
 * so what the camera shows is unchanged. The basemap's building data is all from zoom 14 tiles
 * either way (overzoomed past 14), so the lower tiles carry the same houses.
 */
@Volatile internal var navBuildingFloor = false
private const val NAV_BUILDING_TILE_FLOOR = 14f
private const val BUILDING_MIN_ZOOM = 16f

/** On a drive the footprints fade over the half zoom under [BUILDING_MIN_ZOOM]: the drive camera
 *  zooms out to [NavFraming.ZOOM_FLOOR] at speed, and a step at 16 dropped every house at once. */
private const val BUILDING_FADE_FROM = 15.5f

/** The footprint overlay gate's verdict fades in and out over this long. */
private const val OVERLAY_FADE_MS = 400L

/** Set by the footprint overlay gate when OSM covers the view: the `vela-ovl-*` layers fade out. */
@Volatile internal var overlayGateHidden = false

private fun buildingOpacity(overlay: Boolean): Expression = when {
    overlay && overlayGateHidden -> Expression.literal(0f)
    navBuildingFloor -> Expression.interpolate(
        Expression.linear(), Expression.zoom(),
        Expression.stop(BUILDING_FADE_FROM, 0f), Expression.stop(BUILDING_MIN_ZOOM, 1f),
    )
    else -> Expression.literal(1f)
}

internal fun applyBuildingFloor(style: StyleLayers) {
    val ids = sequenceOf("building") + style.layers.asSequence().map { it.id }.filter { it.startsWith("vela-ovl-") }
    for (id in ids) {
        val l = style.getLayer(id) as? FillLayer ?: continue
        val overlay = id != "building"
        runCatching {
            l.minZoom = if (navBuildingFloor) NAV_BUILDING_TILE_FLOOR else BUILDING_MIN_ZOOM
            if (overlay) l.fillOpacityTransition = org.maplibre.android.style.layers.TransitionOptions(OVERLAY_FADE_MS, 0)
            l.setProperties(PropertyFactory.fillOpacity(buildingOpacity(overlay)))
        }
    }
}

/** The overlay gate's verdict on [style], faded: the `vela-ovl-*` layers' opacity goes to 0 or back
 *  over [OVERLAY_FADE_MS]. Once faded out they are hidden, so their tiles stop loading. */
private fun fadeOverlay(style: Style, ids: List<String>, hide: Boolean, view: android.view.View, current: () -> Style?) {
    val want = if (hide) Property.NONE else Property.VISIBLE
    if (overlayGateHidden == hide && ids.all { style.getLayer(it)?.visibility?.value == want }) return
    overlayGateHidden = hide
    for (id in ids) {
        val l = style.getLayer(id) as? FillLayer ?: continue
        l.fillOpacityTransition = org.maplibre.android.style.layers.TransitionOptions(OVERLAY_FADE_MS, 0)
        if (!hide) l.setProperties(PropertyFactory.visibility(Property.VISIBLE))
        l.setProperties(PropertyFactory.fillOpacity(buildingOpacity(overlay = true)))
    }
    if (hide) view.postDelayed({
        val now = current()
        if (overlayGateHidden && now != null && now === style) {
            runCatching { ids.forEach { now.getLayer(it)?.setProperties(PropertyFactory.visibility(Property.NONE)) } }
        }
    }, OVERLAY_FADE_MS + 50)
}

/**
 * One-way pieces of the road classes that draw them narrower ([RoadWidths.ONEWAY_WIDTH_M]) go on a
 * twin layer, `<id>` + [ONEWAY_TWIN], so each layer's width depends on the zoom alone. A width
 * that reads both the zoom and the feature's `oneway` is worked out per tile at that tile's own
 * zoom, and a tile drawn at another zoom than the camera's (a far tile at lower detail on a tilted
 * view, a parent tile standing in while its children load) drew its roads up to half as wide,
 * with a step at the tile's edge (user drive 2026-12-02). Dial `onewayTwins` 0 for the old single
 * layer. Where a layer cannot be added (the car's snapshotter) the old expression stays.
 */
private const val ONEWAY_TWIN = "-1w"

private fun onewayTwinsOn() = (app.vela.ui.AppTune.local("onewayTwins") ?: 1.0) > 0.0

private fun onewayTwin(style: StyleLayers, id: String, oneway: Expression, twoWay: Expression, oneWay: Expression, both: Expression) {
    val layer = style.getLayer(id) as? LineLayer ?: return
    var twin = style.getLayer(id + ONEWAY_TWIN) as? LineLayer
    if (twin == null) {
        val base = layer.filter
        val made = LineLayer(id + ONEWAY_TWIN, layer.sourceId).withSourceLayer(layer.sourceLayer)
        made.setFilter(if (base != null) Expression.all(base, oneway) else oneway)
        made.minZoom = layer.minZoom
        made.maxZoom = layer.maxZoom
        if (!style.addLayerAbove(made, id)) {
            layer.setProperties(PropertyFactory.lineWidth(both))
            return
        }
        layer.setFilter(if (base != null) Expression.all(base, Expression.not(oneway)) else Expression.not(oneway))
        twin = made
    }
    layer.setProperties(PropertyFactory.lineWidth(twoWay))
    twin.setProperties(PropertyFactory.lineWidth(oneWay))
}

/** Each twin takes its layer's look (the palettes and road edges paint the layer by its id). */
private fun syncOnewayTwins(style: StyleLayers) {
    for (twin in style.layers) {
        if (twin !is LineLayer || !twin.id.endsWith(ONEWAY_TWIN)) continue
        val from = style.getLayer(twin.id.removeSuffix(ONEWAY_TWIN)) as? LineLayer ?: continue
        runCatching {
            val props = ArrayList<org.maplibre.android.style.layers.PropertyValue<*>>()
            fun <T> copy(p: org.maplibre.android.style.layers.PropertyValue<T>, e: (Expression) -> org.maplibre.android.style.layers.PropertyValue<*>, v: (T) -> org.maplibre.android.style.layers.PropertyValue<*>) {
                val ex = if (p.isExpression) p.expression else null
                val value = if (p.isValue) p.value else null
                when {
                    ex != null -> props += e(ex)
                    value != null -> props += v(value)
                }
            }
            copy(from.lineColor, { PropertyFactory.lineColor(it) }, { PropertyFactory.lineColor(it) })
            copy(from.lineOpacity, { PropertyFactory.lineOpacity(it) }, { PropertyFactory.lineOpacity(it) })
            copy(from.lineBlur, { PropertyFactory.lineBlur(it) }, { PropertyFactory.lineBlur(it) })
            copy(from.lineGapWidth, { PropertyFactory.lineGapWidth(it) }, { PropertyFactory.lineGapWidth(it) })
            copy(from.lineOffset, { PropertyFactory.lineOffset(it) }, { PropertyFactory.lineOffset(it) })
            copy(from.lineDasharray, { PropertyFactory.lineDasharray(it) }, { PropertyFactory.lineDasharray(it) })
            copy(from.lineCap, { PropertyFactory.lineCap(it) }, { PropertyFactory.lineCap(it) })
            copy(from.lineJoin, { PropertyFactory.lineJoin(it) }, { PropertyFactory.lineJoin(it) })
            from.visibility.value?.let { props += PropertyFactory.visibility(it) }
            twin.setProperties(*props.toTypedArray())
            twin.minZoom = from.minZoom
            twin.maxZoom = from.maxZoom
        }
    }
}

/**
 * Road line widths from [RoadWidths], on every palette. Roads, bridges and tunnels of a class share
 * one curve, so a bridge never pinches the road it carries. `roadWidthScale` (calibration dial or
 * `debug.vela.tune`) scales the real widths; 0 leaves the base curves.
 *
 * Minor street names place from z13.5 (Liberty's floor is 15): a symbol layer draws nothing below
 * its own minzoom however wide the line is. Paths keep their higher floor. Our zoom number reads
 * about one lower than Google's for the same extent (512 px tiles).
 */
private fun widenStreets(style: StyleLayers) {
    val scale = roadWidthScale()
    val edges = roadEdgesOn() && !app.vela.ui.MapColors.classic()
    val oneway = Expression.neq(Expression.coalesce(Expression.get("oneway"), Expression.literal(0)), Expression.literal(0))
    runCatching {
        for (cls in RoadWidths.BASE.keys) {
            val twoWayM = RoadWidths.WIDTH_M.getValue(cls) * scale
            val oneWayM = (RoadWidths.ONEWAY_WIDTH_M[cls] ?: RoadWidths.WIDTH_M.getValue(cls)) * scale
            val zs = (10..40).map { it / 2.0 } // z5 .. z20 every half level
            fun fillAt(z: Double, realM: Double) = RoadWidths.fill(cls, z, realM)
            fun casingAt(z: Double, realM: Double) = RoadWidths.casing(cls, z, realM, edges)
            // A one-way piece of a major class is usually one carriageway of a divided road, which
            // OSM draws as two ways: each at the whole road's width made a blob twice the road with
            // the route along one side of it (2026-10-03).
            fun byOneway(two: Double, one: Double): Expression =
                if (Math.abs(two - one) < 0.05) Expression.literal(two.toFloat())
                else Expression.switchCase(oneway, Expression.literal(one.toFloat()), Expression.literal(two.toFloat()))
            fun byZoom(f: (Double) -> Double): Expression =
                Expression.interpolate(Expression.linear(), Expression.zoom(), *zs.map { z -> Expression.stop(z.toFloat(), f(z).toFloat()) }.toTypedArray())
            val split = zs.any { z ->
                Math.abs(fillAt(z, twoWayM) - fillAt(z, oneWayM)) >= 0.05 || Math.abs(casingAt(z, twoWayM) - casingAt(z, oneWayM)) >= 0.05
            }
            val fillStops = zs.map { z -> Expression.stop(z.toFloat(), byOneway(fillAt(z, twoWayM), fillAt(z, oneWayM))) }.toTypedArray()
            val casingStops = zs.map { z -> Expression.stop(z.toFloat(), byOneway(casingAt(z, twoWayM), casingAt(z, oneWayM))) }.toTypedArray()
            val fillW = Expression.interpolate(Expression.linear(), Expression.zoom(), *fillStops)
            val casingW = Expression.interpolate(Expression.linear(), Expression.zoom(), *casingStops)
            val names = if (cls == "minor") listOf("road_minor", "bridge_street", "tunnel_minor", "tunnel_street")
                else listOf("road_$cls", "bridge_$cls", "tunnel_$cls")
            for (n in names) {
                if (split && onewayTwinsOn()) {
                    onewayTwin(style, n, oneway, byZoom { fillAt(it, twoWayM) }, byZoom { fillAt(it, oneWayM) }, fillW)
                    onewayTwin(style, n + "_casing", oneway, byZoom { casingAt(it, twoWayM) }, byZoom { casingAt(it, oneWayM) }, casingW)
                } else {
                    (style.getLayer(n) as? LineLayer)?.setProperties(PropertyFactory.lineWidth(fillW))
                    (style.getLayer(n + "_casing") as? LineLayer)?.setProperties(PropertyFactory.lineWidth(casingW))
                }
            }
        }
        // The names themselves. 15 is a full step past where the streets are legible.
        style.getLayer("highway-name-minor")?.minZoom = 13.5f
        val spacing = (app.vela.ui.AppTune.local("roadNameSpacing") ?: ROAD_NAME_SPACING_PX).toFloat()
        listOf("highway-name-minor", "highway-name-major").forEach { id ->
            (style.getLayer(id) as? SymbolLayer)?.setProperties(PropertyFactory.symbolSpacing(roadNameSpacingExpr(spacing)))
        }
    }
}

/** Road edges (2026-10-03), as Google's NAVIGATION map draws them (sampled on the 4a in a Davis
 *  interchange by day and a Dubai one by night; Google's browse map has none). By day each road
 *  gets a darker shade of its OWN fill, stronger on freeways and their ramps (local fill #abb5c5 /
 *  edge #969fb0, freeway #7c8ba7 / #54638b in Google's); by night every road gets a near-black
 *  edge. The modern palettes used to draw casings in the land color, so roads had no edge and the
 *  two halves of a divided road ran together. Dial `roadEdge` 0 turns it off. */
private val EDGE_MOTORWAY = listOf("road_motorway_casing", "road_motorway_link_casing", "bridge_motorway_casing", "bridge_motorway_link_casing")
private val EDGE_STREET = listOf("road_trunk_primary_casing", "bridge_trunk_primary_casing",
    "road_secondary_tertiary_casing", "bridge_secondary_tertiary_casing",
    "road_minor_casing", "road_link_casing", "bridge_street_casing", "bridge_link_casing")
private val EDGE_SERVICE = listOf("road_service_track_casing", "bridge_service_track_casing")

private fun roadEdgesOn() = app.vela.ui.AppTune.value("roadEdge", 1.0) > 0.0

private fun applyRoadEdges(style: StyleLayers, dark: Boolean) {
    if (!roadEdgesOn()) return
    fun paint(ids: List<String>, color: String) = ids.forEach { style.getLayer(it)?.setProperties(PropertyFactory.lineColor(color)) }
    if (dark) {
        paint(EDGE_MOTORWAY + EDGE_STREET + EDGE_SERVICE, "#07090e")
    } else {
        paint(EDGE_MOTORWAY, "#5e75a0")   // fill #8aa4c0
        paint(EDGE_STREET, "#94a1af")     // fill #aab9c9
        paint(EDGE_SERVICE, "#8593a2")    // fill #9bacbc
    }
}

/** The per-theme colors of Vela's own symbol and dot layers, on every look. */
private fun applyVelaLayerColors(style: StyleLayers, dark: Boolean, amoled: Boolean) {
    // Ambient Google-POI labels match the ICON's category color, Google-style: saturated in light,
    // pastel tints in dark (see PoiIcons.labelColor). Search-result pins stay plain (Google does too).
    (style.getLayer(AMBIENT_LAYER) as? SymbolLayer)?.setProperties(
        PropertyFactory.textColor(PoiIcons.ambientLabelColor(dark || amoled)),
        PropertyFactory.textHaloColor(if (amoled) "#000000" else if (dark) "#11161C" else "#FFFFFF"),
    )
    style.layers.filter { it.id.startsWith("vela-places-") }.forEach { l ->
        (l as? SymbolLayer)?.setProperties(
            PropertyFactory.textColor(PoiIcons.ambientLabelColor(dark || amoled)),
            PropertyFactory.textHaloColor(if (amoled) "#000000" else if (dark) "#11161C" else "#FFFFFF"),
        )
        (l as? CircleLayer)?.setProperties(
            PropertyFactory.circleStrokeColor(if (amoled) "#000000" else if (dark) "#162640" else "#f8f7f7"),
        )
    }
    // Canonical GTFS stop names take the TRANSIT category color per theme - blue in light,
    // its pastel tint in dark, the same grammar every POI label follows. The creation-time
    // colors in ensureLayers were hardcoded for dark (no theme there) and read as gray with
    // a navy halo on the light map (issue #71 follow-up, 2026-07-14).
    listOf(TRANSIT_STOPS_LAYER, OSM_STATIONS_LAYER).forEach { id ->
        (style.getLayer(id) as? SymbolLayer)?.setProperties(
            PropertyFactory.textColor(PoiIcons.labelColorFor("transit", dark || amoled)),
            PropertyFactory.textHaloColor(if (amoled) "#000000" else if (dark) "#11161C" else "#FFFFFF"),
        )
    }
    // Search-result labels stay NEUTRAL ink - Google doesn't category-tint result labels the
    // way it tints ambient POI labels (the red pin is the result signal, not the text color).
    (style.getLayer(MARKERS_LAYER) as? SymbolLayer)?.setProperties(
        PropertyFactory.textColor(if (dark || amoled) "#E8EAED" else "#3C4043"),
        PropertyFactory.textHaloColor(if (amoled) "#000000" else if (dark) "#11161C" else "#FFFFFF"),
    )
    // The mini-dot tier wears a land-colored ring so dots read as crisp beads per theme.
    (style.getLayer(AMBIENT_DOT_LAYER) as? CircleLayer)?.setProperties(
        PropertyFactory.circleStrokeColor(if (dark) "#162640" else "#f8f7f7"),
    )
}

/** A creek's or river's name along its line breaks the line under it: an opaque halo wider than a
 *  stream line at street zoom (`waterway_other`, 1.2 to 2.4 px at z15 to z17), with the letters
 *  close enough for the halos to meet. Liberty's halo is white at 0.7 and 1.5 px and its letters
 *  0.2 em apart, and the line ran through the letters and showed between them. By night the
 *  palette's halo, already opaque, takes the width. */
private const val WATERWAY_LABEL_HALO_PX = 3f
private const val WATERWAY_LABEL_SPACING_EM = 0.08f

private fun applyWaterLabels(style: StyleLayers, dark: Boolean) {
    val l = style.getLayer("waterway_line_label") as? SymbolLayer ?: return
    l.setProperties(PropertyFactory.textHaloWidth(WATERWAY_LABEL_HALO_PX), PropertyFactory.textLetterSpacing(WATERWAY_LABEL_SPACING_EM))
    if (!dark) l.setProperties(PropertyFactory.textHaloColor("#ffffff"))
}

internal fun applyMapTheme(style: StyleLayers, dark: Boolean, amoled: Boolean = false) {
    val basemapSource = basemapSrc(style) ?: return
    // Two compiled color sets, picked in Settings -> Appearance (MapColors): "modern" is the
    // Google-app pixel-sampled palette, "classic" the archived pre-sample look (SPEC 6.2md).
    val classic = app.vela.ui.MapColors.classic()
    val contrast = app.vela.ui.MapColors.contrast()
    when {
        amoled -> applyAmoled(style)
        dark && classic -> applyClassicDark(style)
        dark && contrast -> applyDark(style, CONTRAST_DARK)
        dark -> applyDark(style)
        classic -> applyClassicLight(style)
        else -> applyLight(style) // Contrast by day draws as Modern
    }
    applyWaterLabels(style, dark || amoled)
    widenStreets(style)
    if (!classic && !contrast && !amoled) applyRoadEdges(style, dark)
    // Country and city names in the reader's language (issue #598). Here rather than in the four
    // palette functions: the text does not change with the colors, and a language change recreates
    // the activity, which reloads the style and runs this again.
    applyPlaceLabelLanguage(style)
    PoiIcons.applyToLiberty(style, dark || amoled)
    applyVelaLayerColors(style, dark, amoled)
    // Hide Liberty's dashed clutter that Google doesn't draw: footpaths/sidewalks,
    // park outlines, and the railroad cross-tie hatching (the solid rail line stays). All
    // read as weird stray dashes.
    listOf(
        "road_path_pedestrian", "bridge_path_pedestrian", "bridge_path_pedestrian_casing", "tunnel_path_pedestrian",
        "park_outline",
        "road_major_rail_hatching", "road_transit_rail_hatching",
        "bridge_major_rail_hatching", "bridge_transit_rail_hatching",
        "tunnel_major_rail_hatching", "tunnel_transit_rail_hatching",
    ).forEach { style.getLayer(it)?.setProperties(PropertyFactory.visibility(Property.NONE)) }
    // Path NAMES only for the paths that are drawn (issue #655, 2026-10-04). Liberty names every
    // class=path way, footways and indoor corridors included, while the lines above are hidden and
    // only trails, bridleways and bike paths are drawn back. Downtown Montreal's underground city
    // is thousands of named corridors: at z20.5 on the 4a the map panned at 26 fps, 43 with this
    // one layer hidden. Pedestrian streets keep their names (they are streets).
    (style.getLayer("highway-name-path") as? SymbolLayer)?.setFilter(
        Expression.all(
            Expression.eq(Expression.get("class"), Expression.literal("path")),
            Expression.match(
                Expression.get("subclass"), Expression.literal(false),
                Expression.stop("path", true), Expression.stop("bridleway", true),
                Expression.stop("cycleway", true), Expression.stop("pedestrian", true),
            ),
            Expression.neq(Expression.coalesce(Expression.get("indoor"), Expression.literal(0)), Expression.literal(1)),
        ),
    )
    // Country and state/province borders (discussion #353, 2026-09-09). They were hidden with
    // the clutter above since July, but Google draws both: countries as a thin solid gray
    // line, states and provinces dashed and lighter, from about zoom 4. What Google does NOT
    // draw at these zooms is county and city limits, which on these tiles are admin levels
    // 5 and 6 of the same layer and were the stray-dash mess the hide was really for, so the
    // layer's filter is narrowed to levels 3 and 4 instead of hidden. Colors per theme: the
    // style's own dark gray vanished on the dark map.
    val borderInk = if (dark) "#8C95A3" else "#9AA0A6"
    (style.getLayer("boundary_2") as? LineLayer)?.setProperties(
        PropertyFactory.visibility(Property.VISIBLE),
        PropertyFactory.lineColor(borderInk),
        PropertyFactory.lineOpacity(
            Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(0, 0.5f), Expression.stop(4, 1f)),
        ),
        PropertyFactory.lineWidth(
            Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(3, 0.8f), Expression.stop(6, 1.2f), Expression.stop(12, 2f)),
        ),
    )
    (style.getLayer("boundary_3") as? LineLayer)?.let { l ->
        l.setFilter(
            Expression.all(
                Expression.gte(Expression.get("admin_level"), Expression.literal(3)),
                Expression.lte(Expression.get("admin_level"), Expression.literal(4)),
                Expression.neq(Expression.get("maritime"), Expression.literal(1)),
                Expression.neq(Expression.get("disputed"), Expression.literal(1)),
                Expression.not(Expression.has("claimed_by")),
            ),
        )
        l.minZoom = 4f
        l.setProperties(
            PropertyFactory.visibility(Property.VISIBLE),
            PropertyFactory.lineColor(if (dark) "#6F7887" else "#B4B8BC"),
            PropertyFactory.lineDasharray(arrayOf(3f, 2f)),
            PropertyFactory.lineWidth(
                Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(4, 0.8f), Expression.stop(8, 1.2f), Expression.stop(12, 1.6f)),
            ),
        )
    }
    (style.getLayer("boundary_disputed") as? LineLayer)?.setProperties(
        PropertyFactory.visibility(Property.VISIBLE),
        PropertyFactory.lineColor(borderInk),
    )
    syncOnewayTwins(style)
    applyBuildingFloor(style)
}

/** Known-fragile GPU stacks start in compatibility (TextureView) rendering from the FIRST
 *  launch - no crashes needed to learn. Unisoc-built devices identify themselves in
 *  Build.HARDWARE ("ums*" for the ums512/T618 class, "sp98*" for older Spreadtrum) and pair
 *  budget Mali GPUs with drivers documented to crash GL apps ON ANDROID 14 (libGLES_mali.so
 *  faults; issue #95's tablet is a ums512 on 14). ANDROID-14-SCOPED on purpose: the same ums512
 *  silicon on older Android renders fine through SurfaceView (car head units run this chip on
 *  Android 10 with no crashes), and defaulting THOSE into TextureView would be a pointless perf
 *  downgrade on exactly the weakest GPUs. Pre-14 fragile devices are covered by the two-crash
 *  sentinel instead. This only sets the DEFAULT - an explicit Developer-toggle choice (the
 *  "texture_render" pref) beats it either way. */
/** Whether this process's PREVIOUS life ended in a native crash, per the OS's own exit record
 *  (`ApplicationExitInfo`): the only kind of death the GPU-driver sentinel is for. Android 11+
 *  keeps that record; older devices report true (the old any-death behavior) because the
 *  fragile-driver class the sentinel exists for is Android 14. */
internal fun lastExitWasNativeCrash(context: android.content.Context): Boolean {
    if (android.os.Build.VERSION.SDK_INT < 30) return true
    val am = context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        ?: return true
    val last = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull() }
        .getOrNull() ?: return true
    return last.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE
}

internal fun fragileGpuDefault(): Boolean =
    android.os.Build.VERSION.SDK_INT >= 34 &&
        (
            android.os.Build.HARDWARE.startsWith("ums") ||
                android.os.Build.HARDWARE.startsWith("sp98") ||
                android.os.Build.SOC_MANUFACTURER.contains("unisoc", ignoreCase = true)
            )

/** Google-style 3D building geometry, shared by all four palettes. Extrusions start a zoom level
 *  AFTER the flat footprints (z17 vs 16): at ~500ft Manhattan towers leaned over and BURIED the
 *  roads (user 2026-07-17) - that band now gets flat fills only, roads stay visible. From z17 the
 *  buildings grow in (30% -> full height by z19, Google's grow-as-you-approach), and the vertical
 *  gradient shades extrusion sides darker toward the base so same-colored faces read as discrete
 *  buildings instead of one merged blob (the palettes had shut side shading off entirely).
 *  Starting 3D later is also the cheapest frame win in exactly the dense views that lag: one less
 *  zoom level of the most fragment-expensive layer the map draws. */
private fun applyBuilding3dGeometry(style: StyleLayers) {
    style.getLayer("building-3d")?.setMinZoom(17f)
    style.getLayer("building-3d")?.setProperties(
        PropertyFactory.fillExtrusionVerticalGradient(true),
        PropertyFactory.fillExtrusionHeight(
            Expression.interpolate(
                Expression.linear(), Expression.zoom(),
                Expression.stop(17f, Expression.product(Expression.get("render_height"), Expression.literal(0.3f))),
                Expression.stop(19f, Expression.get("render_height")),
            ),
        ),
        PropertyFactory.fillExtrusionBase(
            Expression.interpolate(
                Expression.linear(), Expression.zoom(),
                Expression.stop(17f, Expression.product(Expression.get("render_min_height"), Expression.literal(0.3f))),
                Expression.stop(19f, Expression.get("render_min_height")),
            ),
        ),
    )
}

internal fun applyLight(style: StyleLayers) {
    // Road-name labels get a wide white halo so they stay readable over the dotted walk
    // line / route line beneath them (dark path does the same; see the symbol pass there),
    // and the BOLD font stack - Google boldens street names on the map (user 2026-07-11).
    listOf("highway-name-path", "highway-name-minor", "highway-name-major").forEach {
        style.getLayer(it)?.setProperties(
            PropertyFactory.textField(roadLabelTextField()), // romanize for a Latin-script UI (issue #184)
            PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
            PropertyFactory.textHaloColor("#ffffff"),
            PropertyFactory.textHaloWidth(1.9f),
        )
    }
    // Google-Maps light palette: clean white road fills on a light-gray land, with
    // every casing faded DOWN the hierarchy until minor-road casing == the land, so
    // streets are crisp white lines with NO outline (the outlines were exactly what
    // made it look un-Google). Soft-yellow motorways, neutralized landuse (no tan
    // residential/commercial blobs), subtle buildings. Tuned live in a MapLibre GL
    // JS harness against Google for reference.
    // PIXEL-SAMPLED from Google Maps (the app) on the P9 in light mode, 2026-07-11:
    // land #f8f7f7, roads ONE blue-gray fill #aab9c9 (streets AND arterials; no casing),
    // driveways/service #9bacbc, motorway #8aa4c0, buildings #e8e9ed (outline #d6d9e6),
    // vegetation #d3f8e1, water #90daee, commercial cream #fdf9ef, trails #7fcdb0.
    val land = "#f8f7f7"
    style.getLayer("background")?.setProperties(PropertyFactory.backgroundColor(land))
    style.getLayer("water")?.setProperties(PropertyFactory.fillColor("#90daee")) // Google Maps light water (verbatim)
    style.getLayer("park")?.setProperties(PropertyFactory.fillColor("#d3f8e1"), PropertyFactory.fillOpacity(1f))
    style.getLayer("landcover_grass")?.setProperties(PropertyFactory.fillColor("#d3f8e1"), PropertyFactory.fillOpacity(1f))
    style.getLayer("landcover_wood")?.setProperties(PropertyFactory.fillColor("#d3f8e1"), PropertyFactory.fillOpacity(1f))
    // Buildings (OSM footprints, already in the Liberty tiles — no key/data needed).
    // The old #e2e3e6 was a hair off the #e8eaed land, so they were ~invisible; give
    // them a touch more gray + a subtle outline so they read like Google's at z15+.
    style.getLayer("building")?.setProperties(
        PropertyFactory.fillColor("#e8e9ed"),
        PropertyFactory.fillOutlineColor("#d6d9e6"),
    )
    // Show footprints from neighborhood zoom (Liberty hid them until ~z16-17, so
    // residential houses only appeared when zoomed way in; Google shows them earlier).
    // The bundled `building` FILL layer is minzoom 13 / maxzoom 14, and MapLibre `maxzoom`
    // is EXCLUSIVE — so `setMinZoom(14f)` alone collapsed its range to empty (14 ≤ z < 14)
    // and the crisp flat footprints NEVER painted (only the faint building-3d extrusion
    // showed → the "sparse residential" look). Re-open the top with setMaxZoom so the flat
    // fill+outline draws from z14 up (overzoomed z14 tiles fill z15+).
    style.getLayer("building")?.setMinZoom(16f) // Google-like: footprints only when zoomed in close (~250ft scale), not at neighborhood zoom
    style.getLayer("building")?.setMaxZoom(24f)
    style.getLayer("building-3d")?.setProperties(
        PropertyFactory.fillExtrusionColor("#e8e9ed"),
        PropertyFactory.fillExtrusionOpacity(1f),
    )
    applyBuilding3dGeometry(style)
    // Neutralize the tan/yellow landuse fills (residential/commercial/school/…) into
    // the land — Google keeps these flat, not colored blobs.
    // pitch/track keep their OWN color (the sports-field accent set beside the vela-pitch
    // twin below) - the neutralize loop covered them and hid the tint (found at a park with
    // ball courts, 2026-07-11).
    val greens = setOf("park", "landcover_grass", "landcover_wood", "landuse_pitch", "landuse_track")
    style.layers.forEach { layer ->
        if (layer is FillLayer && layer.id !in greens &&
            (layer.id.startsWith("landuse") || layer.id.startsWith("landcover"))
        ) {
            layer.setProperties(PropertyFactory.fillColor(land))
        }
    }
    // Liberty fills wetlands with a fern-hatch pattern and pedestrian plazas with a
    // dotted one — Google shows both flat. Clear the pattern so the flat fill shows.
    style.getLayer("vela-wetland")?.setProperties(PropertyFactory.fillColor("#d3f8e1"), PropertyFactory.fillOpacity(1f))
    style.getLayer("vela-plaza")?.setProperties(PropertyFactory.fillColor("#dbe0e8")) // pedestrian/parking surface, sampled
    style.getLayer("vela-commercial")?.setProperties(PropertyFactory.fillColor("#fdf9ef"), PropertyFactory.fillOpacity(1f)) // cream, sampled
    // Sports fields: P9-sampled #a9eac2 (Toomey Field + the tennis center both read it).
    style.getLayer("vela-pitch")?.setProperties(PropertyFactory.fillColor("#a9eac2"), PropertyFactory.fillOpacity(1f))
    listOf("landuse_pitch", "landuse_track").forEach { // Liberty's own pitch layers sit ABOVE the twin and covered it
        style.getLayer(it)?.setProperties(PropertyFactory.fillColor("#a9eac2"), PropertyFactory.fillOpacity(1f))
    }
    // Institutional campuses (schools/universities) wear a warm pale gray distinct from
    // the city land in the Google app (#f0eded, P9-sampled at UC Davis 2026-07-11).
    style.getLayer("landuse_school")?.setProperties(PropertyFactory.fillColor("#f0eded"), PropertyFactory.fillOpacity(1f))
    style.getLayer("vela-trails")?.setProperties(PropertyFactory.lineColor("#7fcdb0")) // sampled
    style.getLayer("vela-bikeroutes")?.setProperties(PropertyFactory.lineColor("#007b8b")) // Google's bike teal (light)
    // Roads: the app uses ONE blue-gray fill for streets and arterials alike, a deeper
    // blue for motorways, a darker tier for driveways, and NO visible casings (they
    // fade into the land, same rule as dark). All sampled.
    listOf("road_motorway", "road_motorway_link", "bridge_motorway", "bridge_motorway_link").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor("#8aa4c0"))
    }
    listOf("road_trunk_primary", "bridge_trunk_primary",
        "road_secondary_tertiary", "bridge_secondary_tertiary",
        "road_minor", "road_link", "bridge_street", "bridge_link").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor("#aab9c9"))
    }
    listOf("road_service_track", "bridge_service_track").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor("#9bacbc"))
    }
    listOf("road_motorway_casing", "road_motorway_link_casing", "bridge_motorway_casing", "bridge_motorway_link_casing",
        "road_trunk_primary_casing", "bridge_trunk_primary_casing",
        "road_secondary_tertiary_casing", "bridge_secondary_tertiary_casing",
        "road_minor_casing", "road_link_casing", "road_service_track_casing",
        "bridge_street_casing", "bridge_link_casing", "bridge_service_track_casing").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor(land))
    }
    // Terrain relief: a soft warm-gray shadow, subtle so hills read as depth, not dirt.
    style.getLayer(HILLSHADE_LAYER)?.setProperties(
        PropertyFactory.hillshadeExaggeration(0.32f),
        PropertyFactory.hillshadeShadowColor(arrayOf("#6b7280")),
        PropertyFactory.hillshadeHighlightColor(arrayOf("#ffffff")),
        PropertyFactory.hillshadeAccentColor("#9aa0a6"),
    )
}

/** Google-Maps-dark-ish palette applied over the OpenMapTiles layers. */
/** The colors one night palette needs; [applyDark] paints Liberty with them. */
internal class DarkPalette(
    val land: String, val water: String, val green: String, val pitch: String,
    val minor: String, val service: String, val major: String, val motorway: String,
    val building: String, val buildingLine: String,
    val other: String, val commercial: String, val plaza: String,
    val label: String, val halo: String, val trails: String, val bike: String,
    val hillShadow: String, val hillHighlight: String, val hillExaggeration: Float,
)

/** Modern dark: every value pixel-sampled from the Google app on a Pixel 9, 2026-07-11 (land
 *  #162640, water #000d2a, vegetation #0d3847, buildings #1c3b69 with a #2e3d6d edge, minor roads
 *  #3d5a77, service roads a darker #2a4056, arterials and motorways #476789). */
internal val MODERN_DARK = DarkPalette(
    land = "#162640", water = "#000d2a", green = "#0d3847", pitch = "#0d4956",
    minor = "#3d5a77", service = "#2a4056", major = "#476789", motorway = "#476789",
    building = "#1c3b69", buildingLine = "#2e3d6d",
    other = "#2a3546", commercial = "#1c2638", plaza = "#2a3546",
    label = "#c3cad6", halo = "#1a2230", trails = "#167055", bike = "#1f8f9c",
    hillShadow = "#0a1018", hillHighlight = "#3a4a68", hillExaggeration = 0.45f,
)

/** Contrast dark (Map colors > Contrast): cool slate land, slate-blue buildings a few steps
 *  lighter, warm tan streets, a light motorway and white labels, so the road network reads at a
 *  glance from a mount. Set against a street-map night style on the Davis fixture at z12.5 and
 *  z15.5 (land #293a4c, buildings #445976, labels near white), with Vela's own greens and water. */
internal val CONTRAST_DARK = DarkPalette(
    land = "#293a4c", water = "#1d2a3a", green = "#22413f", pitch = "#255250",
    minor = "#7e7a60", service = "#5e5f55", major = "#a39d7c", motorway = "#9db1cb",
    building = "#445976", buildingLine = "#5a7094",
    other = "#34465a", commercial = "#2f4256", plaza = "#3a4d62",
    label = "#eef1f5", halo = "#293a4c", trails = "#4a9a70", bike = "#35a7b8",
    hillShadow = "#141c27", hillHighlight = "#5a7094", hillExaggeration = 0.4f,
)

internal fun applyDark(style: StyleLayers, p: DarkPalette = MODERN_DARK) {
    style.getLayer("background")?.setProperties(PropertyFactory.backgroundColor(p.land))
    style.getLayer("water")?.setProperties(PropertyFactory.fillColor(p.water))
    style.getLayer("waterway_river")?.setProperties(PropertyFactory.lineColor(p.water))
    // Vegetation clearly lighter than the land (the Google app's dark is a teal green).
    style.getLayer("park")?.setProperties(PropertyFactory.fillColor(p.green), PropertyFactory.fillOpacity(1f))
    style.getLayer("landcover_grass")?.setProperties(PropertyFactory.fillColor(p.green), PropertyFactory.fillOpacity(0.9f))
    style.getLayer("landcover_wood")?.setProperties(PropertyFactory.fillColor(p.green), PropertyFactory.fillOpacity(0.95f))
    listOf("road_minor", "road_secondary_tertiary", "road_link",
        "bridge_street", "bridge_secondary_tertiary", "bridge_link").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor(p.minor))
    }
    // Alleys, driveways and service roads are a darker tier than residential streets.
    listOf("road_service_track", "bridge_service_track").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor(p.service))
    }
    listOf("road_trunk_primary", "bridge_trunk_primary").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor(p.major))
    }
    listOf("road_motorway", "road_motorway_link", "bridge_motorway", "bridge_motorway_link").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor(p.motorway))
    }
    // Casings blend into the night land so roads are clean (no hard outline), like
    // Google dark; the lighter road fills still read against the dark land.
    listOf("road_motorway_casing", "road_motorway_link_casing", "road_trunk_primary_casing",
        "road_secondary_tertiary_casing", "road_minor_casing", "road_link_casing", "road_service_track_casing",
        "bridge_motorway_casing", "bridge_trunk_primary_casing", "bridge_secondary_tertiary_casing",
        "bridge_street_casing", "bridge_link_casing").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor(p.land))
    }
    // Buildings a touch lighter than the land plus a lit edge, so they read in dark mode
    // instead of melting into the ground (same reasoning as the light path).
    style.getLayer("building")?.setProperties(
        PropertyFactory.fillColor(p.building),
        PropertyFactory.fillOutlineColor(p.buildingLine),
    )
    style.getLayer("building")?.setMinZoom(16f) // Google-like: footprints only when zoomed in close (~250ft scale)
    style.getLayer("building")?.setMaxZoom(24f) // re-open the maxzoom:14 clamp (see light path, which was collapsing the flat fill to empty)
    style.getLayer("building-3d")?.setProperties(
        PropertyFactory.fillExtrusionColor(p.building),
        PropertyFactory.fillExtrusionOpacity(1f),
    )
    applyBuilding3dGeometry(style)
    // Greens we keep as-is; every OTHER landuse/landcover fill (commercial, school,
    // retail, industrial, sand, ...) must go dark too, or it stays a jarring cream
    // patch in dark mode.
    // pitch/track keep their OWN color (the sports-field accent set beside the vela-pitch
    // twin below): the neutralize loop covered them and hid the tint.
    val greens = setOf("park", "landcover_grass", "landcover_wood", "landuse_pitch", "landuse_track")
    style.layers.forEach { layer ->
        when {
            layer is SymbolLayer -> layer.setProperties(
                PropertyFactory.textColor(p.label),
                PropertyFactory.textHaloColor(p.halo),
                // Road names get a WIDER halo than the 1.1 blanket: the dotted walk line and
                // the route line run right under them, and at 1.1 the text drowned in the dots.
                // The halo is the "underlay tint"; Google does the same.
                PropertyFactory.textHaloWidth(if (layer.id.startsWith("highway-name")) 1.9f else 1.1f),
            )
            layer is FillLayer && layer.id !in greens &&
                (layer.id.startsWith("landuse") || layer.id.startsWith("landcover")) ->
                layer.setProperties(PropertyFactory.fillColor(p.other), PropertyFactory.fillOpacity(0.5f))
        }
    }
    // Street names in BOLD (Google boldens them): a dedicated pass AFTER the blanket loop so
    // only the road-name layers get the Bold stack, not every label.
    listOf("highway-name-path", "highway-name-minor", "highway-name-major").forEach {
        style.getLayer(it)?.setProperties(
            PropertyFactory.textField(roadLabelTextField()), // romanize for a Latin-script UI (issue #184)
            PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
        )
    }
    // Drop the wetland fern-hatch + pedestrian-plaza patterns (flat, like Google dark).
    style.getLayer("vela-wetland")?.setProperties(PropertyFactory.fillColor(p.green), PropertyFactory.fillOpacity(0.9f))
    style.getLayer("vela-plaza")?.setProperties(PropertyFactory.fillColor(p.plaza))
    style.getLayer("vela-commercial")?.setProperties(PropertyFactory.fillColor(p.commercial), PropertyFactory.fillOpacity(1f)) // twin exists for light
    style.getLayer("vela-pitch")?.setProperties(PropertyFactory.fillColor(p.pitch), PropertyFactory.fillOpacity(1f)) // sports fields
    listOf("landuse_pitch", "landuse_track").forEach { // Liberty's own pitch layers sit ABOVE the twin and covered it
        style.getLayer(it)?.setProperties(PropertyFactory.fillColor(p.pitch), PropertyFactory.fillOpacity(1f))
    }
    style.getLayer("vela-trails")?.setProperties(PropertyFactory.lineColor(p.trails)) // park foot trails
    style.getLayer("vela-bikeroutes")?.setProperties(PropertyFactory.lineColor(p.bike)) // bike teal, lightened for the dark land
    // Airports: Liberty's aeroway layers carry light-map colors (a pale area, near-white runways)
    // and no pass reached them, so every airport drew as a light block on the dark map.
    style.getLayer("aeroway_fill")?.setProperties(PropertyFactory.fillColor(p.commercial), PropertyFactory.fillOpacity(1f))
    listOf("aeroway_runway", "aeroway_taxiway").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor(p.service))
    }
    // Terrain relief for the night palette: deep shadows and a cool highlight so ridges catch
    // a little moonlight (a touch stronger than light).
    style.getLayer(HILLSHADE_LAYER)?.setProperties(
        PropertyFactory.hillshadeExaggeration(p.hillExaggeration),
        PropertyFactory.hillshadeShadowColor(arrayOf(p.hillShadow)),
        PropertyFactory.hillshadeHighlightColor(arrayOf(p.hillHighlight)),
        PropertyFactory.hillshadeAccentColor(p.hillShadow),
    )
}

/**
 * AMOLED / true-black map palette: layers pure-black #000000 land, water, dark-gray road network,
 * and pure-black halos on top of [applyDark] so every layer applyDark themes that applyAmoled does
 * not touch (boundaries, rail, aeroways, campus fills, untouched labels) inherits the dark styling
 * instead of falling back to Liberty's light defaults.
 * Called from applyMapTheme when ThemeMode.AMOLED is active.
 */
internal fun applyAmoled(style: StyleLayers) {
    applyDark(style)

    val black = "#000000"
    style.getLayer("background")?.setProperties(PropertyFactory.backgroundColor(black))
    style.getLayer("water")?.setProperties(PropertyFactory.fillColor("#04080C"))
    style.getLayer("waterway_river")?.setProperties(PropertyFactory.lineColor("#04080C"))
    style.getLayer("park")?.setProperties(PropertyFactory.fillColor("#050E0A"), PropertyFactory.fillOpacity(1f))
    style.getLayer("landcover_grass")?.setProperties(PropertyFactory.fillColor("#050E0A"), PropertyFactory.fillOpacity(1f))
    style.getLayer("landcover_wood")?.setProperties(PropertyFactory.fillColor("#050E0A"), PropertyFactory.fillOpacity(1f))
    listOf("road_minor", "road_secondary_tertiary", "road_link",
        "bridge_street", "bridge_secondary_tertiary", "bridge_link").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor("#1A1D22"))
    }
    listOf("road_service_track", "bridge_service_track").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor("#111418"))
    }
    listOf("road_trunk_primary", "bridge_trunk_primary").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor("#22262C"))
    }
    listOf("road_motorway", "road_motorway_link", "bridge_motorway", "bridge_motorway_link").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor("#22262C"))
    }
    // Casings are pure black so road edges vanish against the land — maximizes pixel-off area.
    listOf("road_motorway_casing", "road_motorway_link_casing", "road_trunk_primary_casing",
        "road_secondary_tertiary_casing", "road_minor_casing", "road_link_casing", "road_service_track_casing",
        "bridge_motorway_casing", "bridge_trunk_primary_casing", "bridge_secondary_tertiary_casing",
        "bridge_street_casing", "bridge_link_casing").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor(black))
    }
    style.getLayer("building")?.setProperties(
        PropertyFactory.fillColor("#0A0C0F"),
        PropertyFactory.fillOutlineColor("#14171A"),
    )
    style.getLayer("building-3d")?.setProperties(
        PropertyFactory.fillExtrusionColor("#0A0C0F"),
    )
    val greens = setOf("park", "landcover_grass", "landcover_wood", "landuse_pitch", "landuse_track")
    style.layers.forEach { layer ->
        when {
            layer is SymbolLayer -> layer.setProperties(
                PropertyFactory.textColor("#D0D4DC"),
                PropertyFactory.textHaloColor(black),
            )
            layer is FillLayer && layer.id !in greens &&
                (layer.id.startsWith("landuse") || layer.id.startsWith("landcover")) ->
                layer.setProperties(PropertyFactory.fillColor(black), PropertyFactory.fillOpacity(1f))
        }
    }
    style.getLayer("vela-wetland")?.setProperties(PropertyFactory.fillColor(black), PropertyFactory.fillOpacity(1f))
    style.getLayer("vela-plaza")?.setProperties(PropertyFactory.fillColor("#0A0C0F"))
    style.getLayer("vela-commercial")?.setProperties(PropertyFactory.fillColor(black), PropertyFactory.fillOpacity(1f))
    style.getLayer("vela-pitch")?.setProperties(PropertyFactory.fillColor("#050E0A"), PropertyFactory.fillOpacity(1f))
    listOf("landuse_pitch", "landuse_track").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.fillColor("#050E0A"), PropertyFactory.fillOpacity(1f))
    }
    style.getLayer("vela-trails")?.setProperties(PropertyFactory.lineColor("#1A3A28"))
    style.getLayer("vela-bikeroutes")?.setProperties(PropertyFactory.lineColor("#0D2D36"))
    style.getLayer("aeroway_fill")?.setProperties(PropertyFactory.fillColor("#0A0C0F"), PropertyFactory.fillOpacity(1f))
    listOf("aeroway_runway", "aeroway_taxiway").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor("#1A1D22"))
    }
    style.getLayer(HILLSHADE_LAYER)?.setProperties(
        PropertyFactory.hillshadeExaggeration(0.3f),
        PropertyFactory.hillshadeShadowColor(arrayOf(black)),
        PropertyFactory.hillshadeHighlightColor(arrayOf("#1A2030")),
        PropertyFactory.hillshadeAccentColor(black),
    )
}

/**
 * CLASSIC light: the archived pre-pixel-sample palette (commit 071c6c3, kept in
 * SPEC section 6.2) - clean white road fills with faded casings, soft-yellow
 * motorways, true greens, warm-gray land. Selectable in Settings -> Appearance;
 * the twin layers that arrived after the archive (trails/bike/pitch/commercial)
 * get harmonious colors so nothing renders unstyled.
 */
internal fun applyClassicLight(style: StyleLayers) {
    listOf("highway-name-path", "highway-name-minor", "highway-name-major").forEach {
        style.getLayer(it)?.setProperties(
            PropertyFactory.textField(roadLabelTextField()), // romanize for a Latin-script UI (issue #184)
            PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
            PropertyFactory.textHaloColor("#ffffff"),
            PropertyFactory.textHaloWidth(1.9f),
        )
    }
    val land = "#f2f1ee"
    val white = "#ffffff"
    style.getLayer("background")?.setProperties(PropertyFactory.backgroundColor(land))
    style.getLayer("water")?.setProperties(PropertyFactory.fillColor("#90daee"))
    style.getLayer("park")?.setProperties(PropertyFactory.fillColor("#cfeccd"), PropertyFactory.fillOpacity(1f))
    style.getLayer("landcover_grass")?.setProperties(PropertyFactory.fillColor("#d3f8e2"), PropertyFactory.fillOpacity(1f))
    style.getLayer("landcover_wood")?.setProperties(PropertyFactory.fillColor("#c9f2da"), PropertyFactory.fillOpacity(1f))
    style.getLayer("building")?.setProperties(
        PropertyFactory.fillColor("#dde1e7"),
        PropertyFactory.fillOutlineColor("#c4c9d1"),
    )
    style.getLayer("building")?.setMinZoom(16f) // Google-like: footprints only when zoomed in close (~250ft scale), not at neighborhood zoom
    style.getLayer("building")?.setMaxZoom(24f)
    style.getLayer("building-3d")?.setProperties(
        PropertyFactory.fillExtrusionColor("#dde1e7"),
        PropertyFactory.fillExtrusionOpacity(0.9f),
    )
    applyBuilding3dGeometry(style)
    // Classic neutralizes every non-green landuse into the land (no campus/commercial tints).
    val greens = setOf("park", "landcover_grass", "landcover_wood")
    style.layers.forEach { layer ->
        if (layer is FillLayer && layer.id !in greens &&
            (layer.id.startsWith("landuse") || layer.id.startsWith("landcover"))
        ) {
            layer.setProperties(PropertyFactory.fillColor(land))
        }
    }
    style.getLayer("vela-wetland")?.setProperties(PropertyFactory.fillColor("#cdeff0"), PropertyFactory.fillOpacity(1f))
    style.getLayer("vela-plaza")?.setProperties(PropertyFactory.fillColor("#ededed"))
    // Post-archive twins, colored to sit quietly in the classic look: commercial/pitch blend
    // into the land (classic had no tint for them), trails keep green, bike paths keep teal.
    style.getLayer("vela-commercial")?.setProperties(PropertyFactory.fillColor(land), PropertyFactory.fillOpacity(1f))
    style.getLayer("vela-pitch")?.setProperties(PropertyFactory.fillColor("#d3f8e2"), PropertyFactory.fillOpacity(1f))
    listOf("landuse_pitch", "landuse_track").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.fillColor("#d3f8e2"), PropertyFactory.fillOpacity(1f))
    }
    style.getLayer("vela-trails")?.setProperties(PropertyFactory.lineColor("#7fcdb0"))
    style.getLayer("vela-bikeroutes")?.setProperties(PropertyFactory.lineColor("#007b8b"))
    listOf("road_motorway", "road_motorway_link", "bridge_motorway", "bridge_motorway_link").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor("#f9d27a"))
    }
    listOf("road_motorway_casing", "road_motorway_link_casing", "bridge_motorway_casing", "bridge_motorway_link_casing").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor("#f0b85a"))
    }
    listOf("road_trunk_primary", "bridge_trunk_primary").forEach { style.getLayer(it)?.setProperties(PropertyFactory.lineColor(white)) }
    listOf("road_trunk_primary_casing", "bridge_trunk_primary_casing").forEach { style.getLayer(it)?.setProperties(PropertyFactory.lineColor("#dadde2")) }
    listOf("road_secondary_tertiary", "bridge_secondary_tertiary").forEach { style.getLayer(it)?.setProperties(PropertyFactory.lineColor(white)) }
    listOf("road_secondary_tertiary_casing", "bridge_secondary_tertiary_casing").forEach { style.getLayer(it)?.setProperties(PropertyFactory.lineColor("#e4e6ea")) }
    listOf("road_minor", "road_link", "road_service_track", "bridge_street", "bridge_link", "bridge_service_track").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor(white))
    }
    listOf("road_minor_casing", "road_link_casing", "road_service_track_casing", "bridge_street_casing", "bridge_link_casing", "bridge_service_track_casing").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor(land))
    }
    style.getLayer(HILLSHADE_LAYER)?.setProperties(
        PropertyFactory.hillshadeExaggeration(0.32f),
        PropertyFactory.hillshadeShadowColor(arrayOf("#6b7280")),
        PropertyFactory.hillshadeHighlightColor(arrayOf("#ffffff")),
        PropertyFactory.hillshadeAccentColor("#9aa0a6"),
    )
}

/** CLASSIC dark: the archived pre-pixel-sample night palette (see applyClassicLight). */
internal fun applyClassicDark(style: StyleLayers) {
    // Classic dark = a NEUTRAL charcoal-slate identity, deliberately UNLIKE Modern's Google-navy
    // dark (Modern pixel-samples #162640 land / #1c3b69 buildings / blue roads). The two used to
    // differ, but once Modern was re-sampled to Google's blue, classic's old #242f3e blue-gray read
    // the same (user 2026-07-12: "classic looks bluish like modern, houses too"). So classic goes
    // warm-neutral: slate land, GRAY buildings (no blue houses), muted-amber motorways echoing the
    // classic-light yellow, its true greens kept - a clearly separate look from Google's night navy.
    val land = "#2b2f36"     // neutral dark slate, not navy
    style.getLayer("background")?.setProperties(PropertyFactory.backgroundColor(land))
    style.getLayer("water")?.setProperties(PropertyFactory.fillColor("#2f4a63"))       // steel blue, still reads as water
    style.getLayer("waterway_river")?.setProperties(PropertyFactory.lineColor("#2f4a63"))
    style.getLayer("park")?.setProperties(PropertyFactory.fillColor("#2c4a34"), PropertyFactory.fillOpacity(1f))
    style.getLayer("landcover_grass")?.setProperties(PropertyFactory.fillColor("#2c4a34"), PropertyFactory.fillOpacity(0.9f))
    style.getLayer("landcover_wood")?.setProperties(PropertyFactory.fillColor("#274330"), PropertyFactory.fillOpacity(0.95f))
    listOf("road_minor", "road_secondary_tertiary", "road_link", "road_service_track",
        "bridge_street", "bridge_secondary_tertiary", "bridge_link", "bridge_service_track").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor("#565b64"))          // neutral gray, not blue-gray
    }
    listOf("road_trunk_primary", "bridge_trunk_primary").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor("#6a707b"))
    }
    listOf("road_motorway", "road_motorway_link", "bridge_motorway", "bridge_motorway_link").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor("#9c7f4f"))          // muted amber = classic yellow, dark-adjusted
    }
    listOf("road_motorway_casing", "road_motorway_link_casing", "road_trunk_primary_casing",
        "road_secondary_tertiary_casing", "road_minor_casing", "road_link_casing", "road_service_track_casing",
        "bridge_motorway_casing", "bridge_trunk_primary_casing", "bridge_secondary_tertiary_casing",
        "bridge_street_casing", "bridge_link_casing").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor(land))
    }
    style.getLayer("building")?.setProperties(
        PropertyFactory.fillColor("#383d45"),          // warm neutral gray - kills the "blue houses"
        PropertyFactory.fillOutlineColor("#464c56"),
    )
    style.getLayer("building")?.setMinZoom(16f) // Google-like: footprints only when zoomed in close (~250ft scale), not at neighborhood zoom
    style.getLayer("building")?.setMaxZoom(24f)
    style.getLayer("building-3d")?.setProperties(
        PropertyFactory.fillExtrusionColor("#383d45"),
        PropertyFactory.fillExtrusionOpacity(0.9f),
    )
    applyBuilding3dGeometry(style)
    val greens = setOf("park", "landcover_grass", "landcover_wood")
    style.layers.forEach { layer ->
        when {
            layer is SymbolLayer -> layer.setProperties(
                PropertyFactory.textColor("#cdd0d6"),
                PropertyFactory.textHaloColor("#1e2228"),
                PropertyFactory.textHaloWidth(if (layer.id.startsWith("highway-name")) 1.9f else 1.1f),
            )
            layer is FillLayer && layer.id !in greens &&
                (layer.id.startsWith("landuse") || layer.id.startsWith("landcover")) ->
                layer.setProperties(PropertyFactory.fillColor("#31363f"), PropertyFactory.fillOpacity(0.5f))
        }
    }
    // Street names bold, same rule as every other palette pass.
    listOf("highway-name-path", "highway-name-minor", "highway-name-major").forEach {
        style.getLayer(it)?.setProperties(
            PropertyFactory.textField(roadLabelTextField()), // romanize for a Latin-script UI (issue #184)
            PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
        )
    }
    style.getLayer("vela-wetland")?.setProperties(PropertyFactory.fillColor("#26403c"), PropertyFactory.fillOpacity(0.9f))
    style.getLayer("vela-plaza")?.setProperties(PropertyFactory.fillColor("#31363f"))
    // Post-archive twins (see applyClassicLight): blend or keep their semantic color.
    style.getLayer("vela-commercial")?.setProperties(PropertyFactory.fillColor("#31363f"), PropertyFactory.fillOpacity(0.5f))
    style.getLayer("vela-pitch")?.setProperties(PropertyFactory.fillColor("#2c4a34"), PropertyFactory.fillOpacity(1f))
    listOf("landuse_pitch", "landuse_track").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.fillColor("#2c4a34"), PropertyFactory.fillOpacity(1f))
    }
    style.getLayer("vela-trails")?.setProperties(PropertyFactory.lineColor("#167055"))
    style.getLayer("vela-bikeroutes")?.setProperties(PropertyFactory.lineColor("#1f8f9c"))
    style.getLayer("aeroway_fill")?.setProperties(PropertyFactory.fillColor("#31363f"), PropertyFactory.fillOpacity(1f))
    listOf("aeroway_runway", "aeroway_taxiway").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor("#565b64"))
    }
    style.getLayer(HILLSHADE_LAYER)?.setProperties(
        PropertyFactory.hillshadeExaggeration(0.4f),
        PropertyFactory.hillshadeShadowColor(arrayOf("#0b0d10")),
        PropertyFactory.hillshadeHighlightColor(arrayOf("#4a4d55")),
        PropertyFactory.hillshadeAccentColor("#0b0d10"),
    )
}

/**
 * Tweak the MapTiler Streets style: its light variant colors motorways / major
 * roads orange (OSM-classification style). Recolor them white with a light-gray
 * casing (Google-like); dark Streets is already a calm blue-gray, kept consistent.
 * MapTiler layer ids carry spaces ("Major road", "Highway", …).
 */
private fun tuneMapTiler(style: Style, dark: Boolean) {
    val road = if (dark) "#39414e" else "#ffffff"
    val casing = if (dark) "#2a313c" else "#d6d6d4"
    listOf("Highway", "Major road", "Tunnel", "Bridge").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor(road))
    }
    listOf("Highway outline", "Major road outline", "Tunnel outline", "Bridge outline").forEach {
        style.getLayer(it)?.setProperties(PropertyFactory.lineColor(casing))
    }
    // Swap MapTiler's POI icons for our Google-style colored markers (PoiIcons
    // registered the `vela-poi-*` images). MapTiler groups POIs by layer, so a
    // per-layer constant is enough — no class match needed.
    val poiLayers = mapOf(
        "Food" to "food", "Shopping" to "shop", "Healthcare" to "health",
        "Park" to "park", "Transport" to "transit", "Station" to "transit",
        "Education" to "edu", "Culture" to "culture", "Sport" to "sport",
        "Tourism" to "lodging", "Public" to "civic",
    )
    poiLayers.forEach { (layer, group) ->
        style.getLayer(layer)?.setProperties(
            PropertyFactory.iconImage("vela-poi-$group"),
            PropertyFactory.iconSize(0.5f),
        )
    }
}

/** Fraction (0..1) of [polyline]'s length already passed: project [me] onto the
 *  nearest segment, then measure cumulative length to that projection. */
private fun progressAlong(polyline: List<LatLng>, me: LatLng): Float {
    if (polyline.size < 2) return 0f
    val cum = DoubleArray(polyline.size)
    for (i in 1 until polyline.size) cum[i] = cum[i - 1] + polyline[i - 1].distanceTo(polyline[i])
    val total = cum.last()
    if (total <= 0.0) return 0f
    var bestD = Double.MAX_VALUE
    var bestLen = 0.0
    for (i in 1 until polyline.size) {
        val a = polyline[i - 1]
        val b = polyline[i]
        val (proj, t) = projectOnSegment(me, a, b)
        val d = me.distanceTo(proj)
        if (d < bestD) { bestD = d; bestLen = cum[i - 1] + t * a.distanceTo(b) }
    }
    return (bestLen / total).toFloat().coerceIn(0f, 1f)
}

/** Snap [me] onto the nearest point of the nav route for display — the snapped point, that
 *  segment's heading, and the meters-along of the projection — so the puck rides the road
 *  instead of wobbling with raw GPS. Only segments whose along-route range overlaps the window
 *  [[loM]‥[hiM]] are considered, so wherever the route passes near itself (a parallel return
 *  leg, switchback, cloverleaf, a doubled-back street) the global nearest-point can't yank the
 *  puck onto the wrong leg — which reads as the puck "snapping all over / going backwards",
 *  even on a normal road. Pass an infinite window (±∞) for the old global search — the graceful
 *  fallback when nothing in the window is close enough. Returns null (→ show the RAW fix) when
 *  we're not genuinely following the route, so a missed exit / off-road shows reality rather
 *  than gluing the arrow to where it "should" be: either the nearest point is farther than
 *  [maxM] (≈ one road width + GPS error), OR the device heading doesn't match the road's
 *  (you've turned off it). No GPS heading (e.g. stopped) falls back to distance only. A street the
 *  route drives both ways on one line is matched on the pass that runs the car's way (SPEC 4.7). */
internal fun snapToRouteWindowed(
    me: LatLng,
    gpsBearing: Float?,
    polyline: List<LatLng>,
    cum: DoubleArray,
    loM: Double,
    hiM: Double,
    maxM: Double = 22.0,
): Triple<LatLng, Float, Double>? {
    if (polyline.size < 2 || cum.size < polyline.size) return null
    var bestD = Double.MAX_VALUE
    var bestPoint: LatLng? = null
    var bestA = polyline[0]
    var bestB = polyline[1]
    var bestM = 0.0
    for (i in 1 until polyline.size) {
        if (cum[i] < loM || cum[i - 1] > hiM) continue // segment entirely outside the window
        val a = polyline[i - 1]
        val b = polyline[i]
        val (proj, t) = projectOnSegment(me, a, b)
        val d = me.distanceTo(proj)
        if (d < bestD) {
            bestD = d; bestPoint = proj; bestA = a; bestB = b
            bestM = cum[i - 1] + t * a.distanceTo(b)
        }
    }
    val pt = bestPoint ?: return null
    if (bestD > maxM) return null
    val routeBearing = bearingDeg(bestA, bestB)
    // Heading gate: if the device is clearly NOT going the road's way, don't snap — let
    // the real position show (then the off-route reroute kicks in), Google-style.
    if (gpsBearing != null && angleDelta(gpsBearing, routeBearing) > 55f) {
        // A route that drives a street both ways on one line (out to a U-turn and back) has
        // two passes at the same distance. The nearest can be the one against the car, and
        // the gate then freed the arrow for the whole way back. Take the pass that runs the
        // car's way when it is about as near (dial `puckPassByHeading`).
        if (angleDelta(gpsBearing, routeBearing) < PUCK_PASS_AGAINST_DEG ||
            !app.vela.ui.AppTune.on("puckPassByHeading", true)
        ) return null
        val tie = bestD + app.vela.ui.AppTune.value("puckPassTieM", PUCK_PASS_TIE_M).coerceIn(0.0, 30.0)
        var passD = Double.MAX_VALUE
        var pass: Triple<LatLng, Float, Double>? = null
        for (i in 1 until polyline.size) {
            if (cum[i] < loM || cum[i - 1] > hiM) continue
            val a = polyline[i - 1]
            val b = polyline[i]
            val brg = bearingDeg(a, b)
            if (angleDelta(gpsBearing, brg) > 55f) continue
            val (proj, t) = projectOnSegment(me, a, b)
            val d = me.distanceTo(proj)
            if (d <= tie && d <= maxM && d < passD) {
                passD = d
                pass = Triple(proj, brg, cum[i - 1] + t * a.distanceTo(b))
            }
        }
        return pass
    }
    return Triple(pt, routeBearing, bestM)
}

/** [snapToRouteWindowed]: the nearest point runs against the car at least this far off its
 *  course before another pass is looked for, so a car that turned off at a junction (the route's
 *  turn 90 degrees off) still frees the arrow. */
internal const val PUCK_PASS_AGAINST_DEG = 120f

/** [snapToRouteWindowed]: a pass that runs the car's way is taken when it is at most this much
 *  farther than the nearest point against it (dial `puckPassTieM`). Two passes on one line are
 *  the same distance; a divided road's own carriageway is the nearer one anyway. */
internal const val PUCK_PASS_TIE_M = 8.0

/** How far off the route line a fix may sit and still be drawn ON it. Driving: 22 m plus up
 *  to 13 m with speed (a lane offset plus fix lag on a wide road). On foot or by bike: 8 m plus
 *  1.2x the fix's own accuracy, capped at 16 m, so a deliberate shortcut frees the arrow within
 *  a fix or two (user 2026-09-12). */
private fun puckSnapTolerance(drive: Boolean, speedMps: Double, accuracyM: Float?): Double =
    if (drive) 22.0 + speedMps.coerceIn(0.0, 13.0)
    else (8.0 + 1.2 * (accuracyM?.toDouble() ?: 8.0)).coerceIn(8.0, 16.0)

/** A heading miss this far off the line frees the arrow at once: a car rounding a corner on the
 *  route stays within a lane of it, a car that drove past the turn is a lane and more off
 *  within a second (issue #745). */
private const val PUCK_LEAVE_NOW_M = 12.0

/** How far the center of every map button sits from the screen's end: a 56 dp button at 16 dp. */
private val MAP_BUTTON_CENTER_DP = 44.dp
/** MapScreen's zoom buttons: `chromeLift + 144.dp` over the bottom, 81 dp tall, and its
 *  `chromeLift` while results are minimized. Keep these in step with it. */
private val ZOOM_PILL_BOTTOM_DP = 144.dp
private val ZOOM_PILL_HEIGHT_DP = 81.dp
private val RESULTS_BAR_LIFT_DP = 76.dp
/** How far in the browse compass moves to stand beside the zoom buttons: their column (56 dp
 *  around the 44 dp center line) and a gap. */
private val COMPASS_BESIDE_ZOOM_DP = 64.dp

/** Smallest absolute difference between two compass bearings (deg), 0..180. */
private fun angleDelta(a: Float, b: Float): Float = kotlin.math.abs((a - b + 540f) % 360f - 180f)

/** Exponentially ease compass bearing [cur] toward [target] taking the short way around
 *  (so 350°→10° rotates +20°, not −340°). [tau] is the smoothing time-constant (s). */
private fun smoothBearing(cur: Float, target: Float, dt: Float, tau: Float): Float {
    val delta = ((target - cur + 540f) % 360f) - 180f // shortest signed turn, −180..180
    return ((cur + delta * (1f - kotlin.math.exp(-dt / tau))) % 360f + 360f) % 360f
}

/** Motion-model state for the nav puck (Google-style): the displayed position is a
 *  smoothed, **monotonic-forward** progress along the route that the frame ticker glides
 *  toward the latest fix, **dead-reckoned** forward at the known speed between fixes, so the
 *  puck rides forward without the per-fix teleport or the forward/backward jitter of raw
 *  "nearest point". Off-route it falls back to [raw] (honesty — see [snapToRouteWindowed]). */
private class NavPuck {
    var engaged = false           // currently following the route (snapped)
    var progressM = 0.0           // displayed meters along the route (what's drawn)
    var targetM = 0.0             // latest fix's meters along the route (where we're heading)
    var targetAtMs = 0L           // elapsedRealtime() the target was set — for dead reckoning
    var speed = 0.0               // m/s — the KALMAN speed (GPS ⊕ accelerometer), see [kalman]
    val kalman = app.vela.core.location.SpeedKalman() // GPS-fix measurement + accel prediction
    // The puck's POSITION estimate (see AlongRouteFilter). Dead-reckons at the modeled speed each
    // frame and takes each accepted fix as a variance-weighted MEASUREMENT, so along-route GPS
    // noise is averaged down instead of driven straight into the puck — which is what writing the
    // snapped fix into `targetM` and drawing from it used to do.
    val along = app.vela.core.location.AlongRouteFilter()
    var smoothWin = Double.NaN    // the along-route smoothing half-window ACTUALLY in use, eased —
                                  // see the note at its use site: tying it straight to the live
                                  // speed made speed noise into sideways puck movement
    var lastFixLoc: LatLng? = null // identity of the last INGESTED fix — the fix-processing block
                                   // runs in a recomposing scope, and kalman.update / the
                                   // position-filter measurement step are
                                   // NOT idempotent: re-running them on a mere recomposition re-injects
                                   // a stale speed and re-opens the blind reckoning window
    var displayBearing = Float.NaN // smoothed heading actually drawn (NaN = not yet seeded)
    var drawn: LatLng? = null     // last point actually drawn — the camera follows THIS, not the raw fix
    var raw: LatLng? = null       // off-route fallback position
    var rawBearing: Float? = null
    var headingMisses = 0         // consecutive misses where the fix was NEAR the route but heading
                                  // AWAY from it (a wrong turn): disengage after 2, not 3
    var holdReckon = false        // a heading miss froze dead reckoning: the car is not on this line
    var missCount = 0             // consecutive forward-look-ahead misses (GPS spike / off-route);
                                  // HOLD + dead-reckon through a few, then disengage to re-acquire
    var fwdRejects = 0            // consecutive over-maxStep forward steps — a persistent one is
                                  // the new reality (long fix gap at speed), accept it rather than
                                  // deadlock targetM against a stale plausibility cap
    // Heading dials (SPEC 4.7, Position and speed), read every 2 s rather than per frame.
    var headTuneAtMs = 0L
    var headWinMin = HEAD_WIN_MIN_M
    var headLeadS = HEAD_LEAD_S
    var camLeadS = CAM_LEAD_S
    var camChord = Float.NaN      // the heading [camLeadS] further on, the camera's target in a turn
    var camTurning = false        // a turn's error passed CAM_BRG_LATCH_DEG and has not yet settled
    // Stopped: the last fixes' along-route meters and since when, for the settle back onto them.
    val stopFixM = DoubleArray(3)
    var stopFixN = 0
    var stoppedSinceMs = 0L
    var settleToM = Double.NaN    // the arrow glides back to here while the car stays stopped
    val gyro = app.vela.core.location.GyroHeading() // the gyroscope-turned heading (GyroTurn)
    // Corner hold (SPEC 4.7): the route's sharp corners, the line they were found on, the corner the
    // car was seen turning at (not held again), and the bearing held this frame (NaN for none).
    var corners: List<app.vela.core.nav.RouteCorners.Corner> = emptyList()
    var cornersOf: List<LatLng>? = null
    var cornerFreed = Double.NaN
    var holdDeg = Double.NaN
    var holdAtM = Double.NaN // the corner [holdDeg] belongs to, for the trace
    val gyroEnv = DoubleArray(2) // its route envelope this frame (gyroEnvelope)
    // Braking the GPS speeds show (BRAKE_*): the last fix's Doppler speed and when it came, and the
    // deceleration from the fix before it, applied between fixes so the arrow slows with the car.
    var lastFixV = Double.NaN
    var lastFixVAtMs = 0L
    // The last accepted fix's course and speed, and when it was taken (elapsed realtime).
    var fixCourse = Double.NaN
    var fixCourseV = 0.0
    var fixCourseAtMs = 0L
    var gyroCourseOn = true
    var gpsBrake = 0.0
    var speedAtAccept = 0.0       // kalman speed when the last fix was ACCEPTED — sizes the snap
                                  // look-ahead through an outage (the live model decays to ~0
                                  // exactly when the resume fix needs the window big)
    val framer = NavFramer()      // where the camera puts the arrow, and the zoom's pull-back (NavFraming)
}

/** Cumulative along-route distance (m) at each polyline vertex (cum[0] = 0). */
// The polyline currently dotted (walk/bike route) + the zoom its dots were computed at, so a
// zoom change past ~0.2 regenerates them (camera-move listener) and route swaps re-dot.
private var dashDotPoly: List<LatLng> = emptyList()
private var dashDotZoom: Double = -1e9
// The dots as drawn (their points, the meters between them, the route's length) and how many are gray.
private var dashDots: List<Feature> = emptyList()
private var dashDotStepM: Double = 0.0
private var dashDotTotalM: Double = 0.0
private var dashDotsPast: Int = 0

/** Regenerate the walk/bike dot POINTS for the current zoom: one dot every
 *  [ROUTE_DOT_SPACING_PX] screen pixels' worth of meters along the route. */
private fun regenRouteDots(map: org.maplibre.android.maps.MapLibreMap, style: Style, poly: List<LatLng>) {
    val src = style.getSourceAs<GeoJsonSource>(ROUTE_DOT_SRC) ?: return
    dashDotPoly = poly
    dashDotZoom = map.cameraPosition.zoom
    dashDots = emptyList(); dashDotStepM = 0.0; dashDotTotalM = 0.0
    dashDotsPast = -1 // the gray dots sit on the old spacing: placed again on the next pass
    if (poly.size < 2) {
        src.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
        grayPassedDots(style, 0f)
        return
    }
    val mpp = map.projection.getMetersPerPixelAtLatitude(poly.first().lat)
    val spacingM = mpp * ROUTE_DOT_SPACING_PX
    val cum = cumLengths(poly)
    val total = cum.last()
    // Cap the dot count so a cross-town bike route zoomed all the way in can't explode the
    // source; past the cap the spacing grows, which only ever affects far-off-screen dots.
    val count = (total / spacingM).toInt().coerceAtMost(3000)
    val feats = ArrayList<Feature>(count + 1)
    // AUDIT FIX 10 (2026-07-15): one monotonic pass. This used to call pointAtMeters per dot,
    // and pointAtMeters scans the polyline from vertex 0 each time - up to 3000 dots x
    // thousands of vertices = millions of iterations PER REGEN, and a pinch fires ~25
    // back-to-back regens (one per 0.2 zoom step), all on the main thread. `d` only ever
    // grows here, so a segment cursor local to this pass makes it O(vertices + dots).
    // (pointAtMeters itself stays stateless - the nav ticker calls it with arbitrary
    // distances and a shared cursor would corrupt it.)
    var d = 0.0
    var i = 0
    var seg = 1
    while (d <= total && i <= count) {
        while (seg < poly.size - 1 && cum[seg] < d) seg++
        val a = poly[seg - 1]
        val b = poly[seg]
        val segLen = cum[seg] - cum[seg - 1]
        val t = if (segLen <= 0.0) 0.0 else ((d - cum[seg - 1]) / segLen).coerceIn(0.0, 1.0)
        feats.add(
            Feature.fromGeometry(
                Point.fromLngLat(a.lng + (b.lng - a.lng) * t, a.lat + (b.lat - a.lat) * t),
            ),
        )
        d += spacingM
        i += 1
    }
    src.setGeoJson(FeatureCollection.fromFeatures(feats))
    dashDots = feats; dashDotStepM = spacingM; dashDotTotalM = total
}

/** How many of [dots] dots, one every [stepM] meters from the start of a line [totalM] long, are
 *  behind a traveler [fraction] of the way along it. */
internal fun passedDots(fraction: Float, totalM: Double, stepM: Double, dots: Int): Int =
    if (fraction <= 0f || stepM <= 0.0 || dots <= 0) 0
    else kotlin.math.ceil(fraction.coerceAtMost(1f) * totalM / stepM).toInt().coerceIn(0, dots)

/** Draws the dots behind a traveler [fraction] of the way along the route in gray. Uploads only
 *  when another dot has been passed. */
private fun grayPassedDots(style: Style, fraction: Float) {
    val n = passedDots(fraction, dashDotTotalM, dashDotStepM, dashDots.size)
    if (n == dashDotsPast) return
    val src = style.getSourceAs<GeoJsonSource>(ROUTE_DOT_PAST_SRC) ?: return
    dashDotsPast = n
    src.setGeoJson(FeatureCollection.fromFeatures(dashDots.subList(0, n)))
}

private fun cumLengths(poly: List<LatLng>): DoubleArray {
    val cum = DoubleArray(poly.size)
    for (i in 1 until poly.size) cum[i] = cum[i - 1] + poly[i - 1].distanceTo(poly[i])
    return cum
}

/** First vertex index at or beyond [m] along the line — the ahead-suffix starts here. */
private fun indexAtMeters(cum: DoubleArray, m: Double): Int {
    var i = 1
    while (i < cum.size - 1 && cum[i] < m) i++
    return i
}

/** Point + heading at [meters] along the route. */
// Samples in the puck's along-route boxcar average; the half-window itself is speed-scaled at the
// call site (5-14 m). Odd so the current position is one of the samples.
private const val PUCK_SMOOTH_SAMPLES = 7

/** Seconds the puck takes to absorb an along-route position error, spread over its own speed
 *  rather than applied as a jump. Short enough that a real correction is not visibly late, long
 *  enough that one noisy fix is not a lurch. */
private const val PUCK_CORRECT_TIME_S = 0.6
/** Half the heading chord's length at least, so the arrow starts turning where a car's arc does. */
private const val HEAD_WIN_MIN_M = 12.0
/** How far ahead of the puck, in seconds of travel, the heading is taken. */
private const val HEAD_LEAD_S = 0.3
/** How much further on the camera aims, for its own ease's lag in a turn. 0 aims at the arrow. */
private const val CAM_LEAD_S = 0.4
/** Gyroscope mode (GyroTurn): a yaw reading older than this is not used, and the arrow falls back
 *  to the route chord. The camera leads the arrow by the measured rate times CAM_GYRO_LEAD_S (its
 *  own turn easing), at most CAM_GYRO_LEAD_MAX_DEG. */
private const val GYRO_FRESH_MS = 250.0
/** Corner hold (SPEC 4.7): only at this speed or more, the arrow waits this far past the corner,
 *  a fix this far past it counts as through, and a yaw this fast toward the turn releases it. */
private const val CORNER_HOLD_MIN_MPS = 2.0
private const val CORNER_HOLD_SLACK_M = 3.0
private const val CORNER_YAW_DPS = 5.0
private const val CORNER_REF_M = 20.0
/** The route envelope gyroscope mode holds the arrow to ([gyroEnvelope]): from this far behind
 *  the arrow (the car still finishing a turn the arrow has passed) to this far ahead (a car starts
 *  its arc about a turn radius before the corner, and the arrow can trail the car), in seconds of
 *  travel with a floor in meters. Chords GYRO_ENV_STEP_M apart, twice that long. */
private const val GYRO_ENV_BACK_S = 1.0
private const val GYRO_ENV_BACK_MIN_M = 10.0
private const val GYRO_ENV_AHEAD_S = 1.5
private const val GYRO_ENV_AHEAD_MIN_M = 20.0
private const val GYRO_ENV_STEP_M = 4.0
private const val CAM_GYRO_LEAD_S = 0.35
/** A fix's course steers the gyroscope arrow out of a turn (GyroHeading's courseDeg) while it is
 *  this fresh and was taken at this speed or more: slower, a course is noise. */
private const val GYRO_COURSE_FRESH_MS = 1_200L
private const val GYRO_COURSE_MIN_MPS = 3.0
private const val CAM_GYRO_LEAD_MAX_DEG = 25.0
/** GPS braking ([NavPuck.gpsBrake]): two fixes this far apart (s) give a deceleration; one of at
 *  least BRAKE_MIN_MPS2 slows the model between fixes, at most BRAKE_MAX_MPS2, and only under
 *  BRAKE_BELOW_MPS: a stop comes from city speed, and a single low Doppler reading on a freeway
 *  must not hold the arrow back. The `gpsBrake` dial at 0 turns it off. */
private const val BRAKE_MIN_GAP_S = 0.4
private const val BRAKE_MAX_GAP_S = 2.5
private const val BRAKE_MIN_MPS2 = 0.8
private const val BRAKE_MAX_MPS2 = 6.0
private const val BRAKE_BELOW_MPS = 20.0f
/** Stopped means under this speed, model and fix both. */
private const val STOP_SETTLE_MPS = 0.3
/** How long stopped before the arrow may settle back onto the fixes. */
private const val STOP_SETTLE_AFTER_MS = 1_000L
/** How far past the fixes the arrow must be before it settles back. */
// 4 m (was 2.5): with GPS braking the arrow stops about 2 m past the car at a hard stop
// (3.3 m/s2 on the rig), and real GPS put that just over 2.5 often enough that drivers saw a short
// slide back at lights. Sitting 2 to 4 m ahead at a light reads as nothing; moving backwards does.
// Dial `stopSettleMin`.
private const val STOP_SETTLE_MIN_M = 4.0
/** How fast it glides back. */
private const val STOP_SETTLE_RATE_MPS = 2.5
/** A fix whose own Doppler speed passes this is moving, whatever the model says (parked noise reads
 *  under 0.4 m/s). */
private const val PULL_AWAY_MPS = 1.0f

/** Time constant for the smoothing window's WIDTH. Deliberately long: the width is meant to track
 *  the difference between town and motorway, not the difference between two consecutive fixes. */
private const val PUCK_WIN_TAU_S = 2.5f

/** How long the puck may dead-reckon on a stale fix. 3 s (was 2): some chipsets deliver fixes
 *  2.5-3.5 s apart under canopy, and a 2 s cap made the puck glide-stall-lurch at exactly that
 *  cadence. Still bounds a dropped-signal runaway to ~100 m at highway speed. */
private const val DEAD_RECKON_S = 3.0

/** Gyroscope mode's route envelope: the least and greatest direction the route takes from [backM]
 *  behind [atM] to [aheadM] past it, as signed degrees from [refDeg], into [out] (lo, hi). Each is
 *  the bearing of a chord 2 x GYRO_ENV_STEP_M long. Both stay 0 where the route runs straight. */
private fun gyroEnvelope(poly: List<LatLng>, cum: DoubleArray, atM: Double, refDeg: Double, backM: Double, aheadM: Double, out: DoubleArray) {
    var lo = 0.0
    var hi = 0.0
    val start = atM - backM
    val n = ((backM + aheadM) / GYRO_ENV_STEP_M).toInt().coerceIn(1, 64)
    var p0 = pointAtMeters(poly, cum, start - GYRO_ENV_STEP_M).first
    var p1 = pointAtMeters(poly, cum, start).first
    for (k in 1..n + 1) {
        val p2 = pointAtMeters(poly, cum, start + k * GYRO_ENV_STEP_M).first
        if (kotlin.math.abs(p0.lat - p2.lat) + kotlin.math.abs(p0.lng - p2.lng) > 1e-7) {
            val d = app.vela.core.location.GyroHeading.delta(refDeg, bearingDeg(p0, p2).toDouble())
            if (d < lo) lo = d
            if (d > hi) hi = d
        }
        p0 = p1
        p1 = p2
    }
    out[0] = lo
    out[1] = hi
}

private fun pointAtMeters(poly: List<LatLng>, cum: DoubleArray, meters: Double): Pair<LatLng, Float> {
    if (poly.size < 2) return (poly.firstOrNull() ?: LatLng(0.0, 0.0)) to 0f
    val total = cum.last()
    val m = meters.coerceIn(0.0, total)
    // Binary search (cum is monotonic): this runs ~9x per ticker frame now (the puck's smoothing
    // window) - the old linear scan restarted at vertex 0 every call, O(vertices) per frame.
    val idx = java.util.Arrays.binarySearch(cum, m)
    val i = (if (idx >= 0) idx else -idx - 1).coerceIn(1, poly.size - 1)
    val a = poly[i - 1]
    val b = poly[i]
    val segLen = cum[i] - cum[i - 1]
    val t = if (segLen <= 0.0) 0.0 else ((m - cum[i - 1]) / segLen).coerceIn(0.0, 1.0)
    return LatLng(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t) to bearingDeg(a, b)
}

/** Push a single point + heading into the location source (the puck/dot reads `bearing`). */
private fun setMeSource(style: Style, p: LatLng, bearing: Float) {
    style.getSourceAs<GeoJsonSource>(ME_SRC)?.setGeoJson(
        Feature.fromGeometry(Point.fromLngLat(p.lng, p.lat)).apply { addNumberProperty("bearing", bearing) },
    )
}

/** A 64-point geodesic circle polygon of [radiusM] meters around [center] - the accuracy halo's
 *  geometry (drawn in real meters, so it grows and shrinks with the zoom like the world does). */
private fun accuracyCircle(center: LatLng, radiusM: Double): org.maplibre.geojson.Polygon {
    val latR = Math.toRadians(center.lat)
    val dLat = radiusM / 111_320.0
    val dLng = radiusM / (111_320.0 * Math.cos(latR)).coerceAtLeast(1.0)
    val pts = (0..64).map { i ->
        val a = 2.0 * Math.PI * i / 64
        Point.fromLngLat(center.lng + dLng * Math.sin(a), center.lat + dLat * Math.cos(a))
    }
    return org.maplibre.geojson.Polygon.fromLngLats(listOf(pts))
}

/** Compass bearing (deg, 0 = N) from [a] to [b]. */
/** The named road nearest [lat],[lng] from the loaded transportation_name tiles, within ~45 m of
 *  it - point-to-SEGMENT distance, because a mid-block address on a straight road can sit half a
 *  block from the nearest VERTEX. Null when no named road is that close (or tiles aren't loaded). */
private fun nearestStreetName(map: MapLibreMap, lat: Double, lng: Double): String? {
    val src = map.style?.let { st -> basemapSrc(st)?.let { st.getSourceAs<org.maplibre.android.style.sources.VectorSource>(it) } } ?: return null
    val feats = runCatching { src.querySourceFeatures(arrayOf("transportation_name"), null) }.getOrNull() ?: return null
    val mLat = 111_320.0
    val mLng = 111_320.0 * kotlin.math.cos(Math.toRadians(lat))
    fun segDist2(ax: Double, ay: Double, bx: Double, by: Double): Double {
        // meters^2 from the tap to segment a-b (equirectangular-scaled)
        val px = 0.0; val py = 0.0
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 <= 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
        val cx = ax + t * dx; val cy = ay + t * dy
        return cx * cx + cy * cy
    }
    var bestName: String? = null
    var bestD2 = 45.0 * 45.0
    for (f in feats) {
        val name = f.getStringProperty("name")?.takeIf { it.isNotBlank() } ?: continue
        val lines: List<List<Point>> = when (val g = f.geometry()) {
            is org.maplibre.geojson.LineString -> listOf(g.coordinates())
            is org.maplibre.geojson.MultiLineString -> g.coordinates()
            else -> continue
        }
        for (line in lines) {
            for (i in 1 until line.size) {
                val a = line[i - 1]; val b = line[i]
                val d2 = segDist2(
                    (a.longitude() - lng) * mLng, (a.latitude() - lat) * mLat,
                    (b.longitude() - lng) * mLng, (b.latitude() - lat) * mLat,
                )
                if (d2 < bestD2) { bestD2 = d2; bestName = name }
            }
        }
    }
    return bestName
}

/** The names of the roads in the loaded transportation_name tiles with a vertex in a box
 *  [radiusM] each way from [center], for the voice search's sounds-like retry
 *  ([VoiceStreetRetry]). Empty below [STREET_NAMES_MIN_ZOOM]: zoomed out, the loaded tiles hold
 *  the major roads of a whole region and the query materializes all of them on the main thread. */
private fun streetNamesNear(map: MapLibreMap, center: LatLng, radiusM: Double): List<String> {
    if (map.cameraPosition.zoom < STREET_NAMES_MIN_ZOOM) return emptyList()
    val src = map.style?.let { st -> basemapSrc(st)?.let { st.getSourceAs<org.maplibre.android.style.sources.VectorSource>(it) } } ?: return emptyList()
    val feats = runCatching { src.querySourceFeatures(arrayOf("transportation_name"), null) }.getOrNull() ?: return emptyList()
    val dLat = radiusM / 111_320.0
    val dLng = radiusM / (111_320.0 * kotlin.math.cos(Math.toRadians(center.lat))).coerceAtLeast(1.0)
    fun inBox(p: Point) = kotlin.math.abs(p.latitude() - center.lat) <= dLat && kotlin.math.abs(p.longitude() - center.lng) <= dLng
    val out = LinkedHashSet<String>()
    for (f in feats) {
        val name = runCatching { f.getStringProperty("name") }.getOrNull()?.takeIf { it.isNotBlank() } ?: continue
        val latin = runCatching { f.getStringProperty("name:latin") }.getOrNull()?.takeIf { it.isNotBlank() && it != name }
        if (name in out && (latin == null || latin in out)) continue
        val near = when (val g = f.geometry()) {
            is org.maplibre.geojson.LineString -> g.coordinates().any(::inBox)
            is org.maplibre.geojson.MultiLineString -> g.coordinates().any { line -> line.any(::inBox) }
            is Point -> inBox(g)
            else -> false
        }
        if (!near) continue
        out += name
        latin?.let { out += it }
    }
    return out.toList()
}

private fun bearingDeg(a: LatLng, b: LatLng): Float {
    val dLng = Math.toRadians(b.lng - a.lng)
    val la = Math.toRadians(a.lat)
    val lb = Math.toRadians(b.lat)
    val y = Math.sin(dLng) * Math.cos(lb)
    val x = Math.cos(la) * Math.sin(lb) - Math.sin(la) * Math.cos(lb) * Math.cos(dLng)
    return ((Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0).toFloat()
}

/** Closest point on segment a→b to p (equirectangular planar approx — fine over a
 *  nav-step's distances), plus the parametric position t∈[0,1] along the segment. */
private fun projectOnSegment(p: LatLng, a: LatLng, b: LatLng): Pair<LatLng, Double> {
    val k = Math.cos(Math.toRadians((a.lat + b.lat) / 2.0))
    val ax = a.lng * k; val ay = a.lat
    val bx = b.lng * k; val by = b.lat
    val px = p.lng * k; val py = p.lat
    val dx = bx - ax; val dy = by - ay
    val len2 = dx * dx + dy * dy
    val t = if (len2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
    return LatLng(ay + t * dy, (ax + t * dx) / k) to t
}

private val ROUTE_FREEFLOW = android.graphics.Color.parseColor("#1F6FEB")
private val ROUTE_DRIVEN = android.graphics.Color.parseColor("#9AA0A6")
private val TRAFFIC_MODERATE = android.graphics.Color.parseColor("#E8923D") // amber
private val TRAFFIC_HEAVY = android.graphics.Color.parseColor("#D93838")    // red
private val TRAFFIC_SEVERE = android.graphics.Color.parseColor("#A11D1D")   // dark red

/** The traffic stretches of [route] as one line feature each, colored by level, starting no
 *  earlier than the driven fraction [p]. Fractions are of the route's length. */
private fun trafficSpanLines(route: List<LatLng>, spans: List<Triple<Float, Float, Int>>, p: Float): FeatureCollection {
    if (route.size < 2 || spans.isEmpty()) return FeatureCollection.fromFeatures(emptyList<Feature>())
    val cum = DoubleArray(route.size)
    for (i in 1 until route.size) cum[i] = cum[i - 1] + route[i - 1].distanceTo(route[i])
    val total = cum.last()
    if (total <= 0.0) return FeatureCollection.fromFeatures(emptyList<Feature>())
    fun at(m: Double): Point {
        var i = 1
        while (i < cum.size - 1 && cum[i] < m) i++
        val seg = cum[i] - cum[i - 1]
        val f = if (seg <= 0.0) 0.0 else ((m - cum[i - 1]) / seg).coerceIn(0.0, 1.0)
        val a = route[i - 1]; val b = route[i]
        return Point.fromLngLat(a.lng + (b.lng - a.lng) * f, a.lat + (b.lat - a.lat) * f)
    }
    val features = spans.mapNotNull { (s, e, lvl) ->
        val m0 = maxOf(s, p).toDouble() * total; val m1 = e.toDouble() * total
        if (m1 - m0 < 1.0) return@mapNotNull null
        val pts = ArrayList<Point>()
        pts.add(at(m0))
        for (i in route.indices) if (cum[i] > m0 && cum[i] < m1) pts.add(Point.fromLngLat(route[i].lng, route[i].lat))
        pts.add(at(m1))
        val c = trafficLevelColor(lvl)
        Feature.fromGeometry(LineString.fromLngLats(pts)).apply {
            addStringProperty("color", String.format("#%06X", c and 0xFFFFFF))
        }
    }
    return FeatureCollection.fromFeatures(features)
}

private fun trafficLevelColor(level: Int): Int = when {
    level <= 1 -> TRAFFIC_MODERATE
    level == 2 -> TRAFFIC_HEAVY
    else -> TRAFFIC_SEVERE
}

/** The route line's driven part: gray with "Road behind you" on ([app.vela.ui.RouteTrail]), clear
 *  with it off. */
internal fun drivenColor(trailOn: Boolean): Int = if (trailOn) ROUTE_DRIVEN else android.graphics.Color.TRANSPARENT

/**
 * The fraction of the route the line is cut at, the part behind it drawn as driven: [live], the
 * arrow's progress, on a drive in nav mode; [held], the last cut, on a drive drawn free (a pause,
 * or off the route until a new route lands, [freeDrawn]), so the road already driven is not drawn
 * again from the route's start; 0 for a route that is not being driven. A new route resets [held]
 * to 0, since it starts where the car is.
 */
internal fun drivenFraction(navMode: Boolean, freeDrawn: Boolean, live: Float?, held: Float): Float = when {
    navMode -> live ?: held
    freeDrawn -> held
    else -> 0f
}

/** Route line as **solid** color bands over lineProgress (0..1 by length): gray for the
 *  driven part (< [p]); ahead, per-segment live traffic from [spans] (startFrac, endFrac,
 *  level) over a free-flow base — or the overall [routeInt] tint when there are no spans
 *  (walk/bike, or no live data). A `step` expression, so the driven/ahead boundary and
 *  the span edges are HARD — no gradient fade between colors (test-drive feedback). */
private fun routeGradient(
    p: Float,
    routeInt: Int,
    spans: List<Triple<Float, Float, Int>>,
    driven: Int = ROUTE_DRIVEN, // TRANSPARENT when the "road behind you" trail is off
    // Whether the ROUTE carries traffic spans, which a piece of it may not: a piece with no span
    // of its own is free-flowing road, not a route without traffic data. Judged by the piece
    // alone, the 400 m under the car drew in the trip's overall traffic color (amber on a trip
    // running a little slow) wherever no span touched it, beside a blue line ahead.
    routeHasSpans: Boolean = spans.isNotEmpty(),
    // Half the width, as a fraction of the piece, of a ramp at the cut instead of a hard edge
    // (0: hard). MapLibre bakes a line gradient into 256 texels, so a hard cut can only sit on a
    // texel's edge and moved in texel-long jumps (1.6 m on the 400 m cut piece), which read as a
    // staccato edge behind the arrow (user drive 2026-12-02). A ramp a texel wide changes the
    // texel it covers a little every frame, so the edge glides and still looks hard.
    soft: Float = 0f,
): Expression {
    val freeflow = if (!routeHasSpans) routeInt else ROUTE_FREEFLOW
    // Color AT fraction f (half-open: a stop at b colors [b, next)). Driven part is gray
    // STRICTLY BEFORE p (p == 0 preview paints no gray nub), so the cut lands exactly at p.
    fun colorAt(f: Float): Int {
        if (p > 0f && f < p) return driven
        for ((s, e, lvl) in spans) if (f >= s && f < e) return trafficLevelColor(lvl)
        return freeflow
    }
    if (soft > 0f && p > 0f && p < 1f) {
        val lo = (p - soft).coerceAtLeast(0f)
        val hi = (p + soft).coerceAtMost(1f)
        val ahead = colorAt(hi)
        // A clear trail fades from the ahead color made clear, not from black.
        val from = if (android.graphics.Color.alpha(driven) == 0) ahead and 0x00FFFFFF else driven
        val pts = ArrayList<Pair<Float, Int>>()
        pts += 0f to from
        if (lo > 0f) pts += lo to from
        pts += hi to ahead
        // Traffic edges past the ramp stay hard: the two colors a hair apart.
        val eps = 1e-5f
        for (e in spans.flatMap { listOf(it.first, it.second) }.filter { it > hi + 2 * eps && it < 1f }.distinct().sorted()) {
            val a = colorAt(e - eps); val b = colorAt(e)
            if (a != b) { pts += (e - eps) to a; pts += e to b }
        }
        val stops = ArrayList<Expression.Stop>()
        var last = -1f
        for ((f, c) in pts) if (f > last) { stops += Expression.stop(f, Expression.color(c)); last = f }
        return Expression.interpolate(Expression.linear(), Expression.lineProgress(), *stops.toTypedArray())
    }
    // EXACT breakpoints, not 256-sample slop: the driven/ahead cut at p precisely (so the
    // gray/color boundary sits DEAD under the arrow — the old sampling put it up to
    // route-length/256 m off, which read as a soft "gradient" ahead of the arrow), plus every
    // traffic-span edge. A hard `step` at each — no fade. "We either drove it or we didn't."
    val breaks = sortedSetOf<Float>()
    if (p > 0f) breaks.add(p.coerceIn(0.0001f, 0.9999f))
    for ((s, e, _) in spans) {
        if (s in 0.0001f..0.9999f) breaks.add(s)
        if (e in 0.0001f..0.9999f) breaks.add(e)
    }
    val base = colorAt(0f)
    val stops = ArrayList<Expression.Stop>()
    var prev = base
    for (b in breaks) {
        val c = colorAt(b)
        if (c != prev) { stops.add(Expression.stop(b, Expression.color(c))); prev = c }
    }
    // A `step` line-gradient needs ≥1 stop or MapLibre rejects the whole expression
    // ("line-gradient Expected at least 4 arguments, but found only 2") — which happens on EVERY
    // route with no driven-gray and no traffic spans (any directions preview, and early nav before
    // progress > 0): the line then renders unstyled and the error spams each refresh. Seed a single
    // base-color stop so a band-less route is a valid solid line.
    if (stops.isEmpty()) stops.add(Expression.stop(0.9999f, Expression.color(base)))
    return Expression.step(Expression.lineProgress(), Expression.color(base), *stops.toTypedArray())
}

// The loaded GPX track (TrackRide), drawn whole under the route: purple on a white casing, which
// reads in sunlight where the walk/bike dots do not, with a green start pin at its first point (the
// trip's end has the destination pin). Shown while a track is loaded (until the ride is ended or the
// trip is closed), so the ride can be looked over before, during and after.
private const val GPX_TRACK_SRC = "vela-gpx-track-src"
private const val GPX_TRACK_CASING = "vela-gpx-track-casing"
private const val GPX_TRACK_LAYER = "vela-gpx-track"
private const val GPX_START_SRC = "vela-gpx-start-src"
private const val GPX_START_LAYER = "vela-gpx-start"
private var gpxTrackShown: Any? = null

private fun applyGpxTrack(style: Style, context: android.content.Context, track: app.vela.core.data.TrackRide.Track?) {
    var src = style.getSourceAs<GeoJsonSource>(GPX_TRACK_SRC)
    if (src == null) {
        if (track == null) return
        src = GeoJsonSource(GPX_TRACK_SRC)
        style.addSource(src)
        val width = { a: Float, b: Float -> Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(10f, a), Expression.stop(16f, b)) }
        val casing = LineLayer(GPX_TRACK_CASING, GPX_TRACK_SRC).withProperties(
            PropertyFactory.lineColor("#FFFFFF"), PropertyFactory.lineWidth(width(5f, 11f)), PropertyFactory.lineOpacity(0.9f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND))
        val line = LineLayer(GPX_TRACK_LAYER, GPX_TRACK_SRC).withProperties(
            PropertyFactory.lineColor("#7B1FA2"), PropertyFactory.lineWidth(width(3f, 7f)),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND))
        val under = MapLayerOrder.gpxTrack(StyleStack(style))
        style.place(casing, under); style.place(line, under)
        style.addSource(GeoJsonSource(GPX_START_SRC))
        val start = SymbolLayer(GPX_START_LAYER, GPX_START_SRC).withProperties(
            PropertyFactory.iconImage(PoiIcons.ensureStopNumberIcon(style, PoiIcons.START_PIN, context)),
            PropertyFactory.iconSize(0.9f), PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
            PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true))
        // with the trip's other pins: above the route line, below the basemap labels
        style.place(start, MapLayerOrder.besideResults(StyleStack(style)))
        gpxTrackShown = null
    }
    if (gpxTrackShown === track) return
    gpxTrackShown = track
    src.setGeoJson(
        if (track == null) FeatureCollection.fromFeatures(emptyList<Feature>())
        else FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(track.line.map { Point.fromLngLat(it.lng, it.lat) }))),
    )
    style.getSourceAs<GeoJsonSource>(GPX_START_SRC)?.setGeoJson(
        if (track == null) FeatureCollection.fromFeatures(emptyList<Feature>())
        else FeatureCollection.fromFeature(Feature.fromGeometry(track.line.first().let { Point.fromLngLat(it.lng, it.lat) })),
    )
}

private fun applyData(
    map: org.maplibre.android.maps.MapLibreMap,
    style: Style,
    context: android.content.Context,
    dark: Boolean,
    ambientCoversView: Boolean,
    route: List<LatLng>,
    routeColor: String,
    routeDashedIn: Boolean,
    trafficSpans: List<Triple<Float, Float, Int>>,
    alternates: List<Pair<Int, List<LatLng>>>,
    altColor: String,
    markers: List<MapMarker>,
    ambientPois: List<MapMarker>,
    trafficControls: List<app.vela.core.data.TrafficControl>,
    flockCameras: List<app.vela.core.data.AlprCamera>,
    speedCameras: List<app.vela.core.data.SpeedCamera>,
    wazePolice: List<app.vela.core.data.WazePoliceAlert>,
    transitStops: List<app.vela.core.data.transit.Transitous.MapStop>,
    me: LatLng?,
    bearing: Float?,
    meAccuracyM: Float?,
    meStale: Boolean,
    preview: LatLng?,
    routeProgress: Float,
    navMode: Boolean,
    navDriveMode: Boolean,
    driveLive: Boolean,
    parkingSpot: LatLng? = null,
    savedPins: List<SavedPin> = emptyList(),
    poisEnabled: Boolean = true,
    svPose: DoubleArray? = null, // Street View pose [lat, lng, compassYawDeg]; null = viewer closed
) {
    // A GPX track ride (TrackRide): a route that ends at the loaded track is drawn with the solid
    // line, not the walk/bike dots, and the whole track stays drawn under it, after arrival too.
    val gpxTrack = app.vela.core.data.TrackRide.active
    val onGpxTrack = gpxTrack != null && route.size >= 2 &&
        gpxTrack.line.last().distanceTo(route.last()) <= app.vela.core.data.TrackRide.END_M
    val routeDashed = routeDashedIn && !onGpxTrack
    applyGpxTrack(style, context, gpxTrack)
    // Accuracy halo: shown only for a vague fix (see ACCURACY_HALO_MIN_M) and never during nav,
    // where the puck snaps to the road anyway. Identity-gated like everything else here. Not while
    // nothing of the map can be seen (MapHidden), like the dot below: each fix would draw a frame.
    val wantAcc = if (!navMode && me != null && meAccuracyM != null && meAccuracyM > ACCURACY_HALO_MIN_M) meAccuracyM else null
    if (!MapHidden.now && (me !== lastAccuracyLoc || wantAcc != lastAccuracyM)) {
        val fc = if (wantAcc == null || me == null) FeatureCollection.fromFeatures(emptyList<Feature>())
        else FeatureCollection.fromFeature(Feature.fromGeometry(accuracyCircle(me, wantAcc.toDouble())))
        style.getSourceAs<GeoJsonSource>(ACCURACY_SRC)?.setGeoJson(fc)
        lastAccuracyLoc = me
        lastAccuracyM = wantAcc
    }
    // The parking pin (identity-gated like the markers below).
    if (!parkingApplied || parkingSpot != lastAppliedParking) {
        val fc = if (parkingSpot == null) FeatureCollection.fromFeatures(emptyList<Feature>())
        else FeatureCollection.fromFeatures(listOf(Feature.fromGeometry(Point.fromLngLat(parkingSpot.lng, parkingSpot.lat))))
        style.getSourceAs<GeoJsonSource>(PARKING_SRC)?.setGeoJson(fc)
        lastAppliedParking = parkingSpot
        parkingApplied = true
    }
    // The Street View pose cone (identity-gated; a fresh pose array only arrives on a pano hop or
    // roughly per-degree of yaw, so this is a trickle, not per-frame work).
    if (!(svPose contentEquals lastAppliedSvPose)) {
        val fc = if (svPose == null) {
            FeatureCollection.fromFeatures(emptyList<Feature>())
        } else {
            FeatureCollection.fromFeature(
                Feature.fromGeometry(Point.fromLngLat(svPose[1], svPose[0])).apply {
                    addNumberProperty("yaw", svPose[2])
                },
            )
        }
        style.getSourceAs<GeoJsonSource>(SV_SRC)?.setGeoJson(fc)
        lastAppliedSvPose = svPose
    }
    // Saved-place pins (issue #171), identity-gated like the rest. Icon bitmaps are per
    // (icon, color) and added on demand; getImage probes are cheap and a style reload
    // resets lastAppliedSavedPins so they re-add on the fresh style.
    // A custom map marker's own icon (issue #669) replaces the pin once its image has arrived.
    val iconTick = MyMapIcons.tick.intValue
    if (savedPins != lastAppliedSavedPins || iconTick != lastSavedIconTick) {
        lastSavedIconTick = iconTick
        val feats = savedPins.mapIndexed { i, pin ->
            val own = pin.iconUrl?.let { u -> MyMapIcons.get(u)?.let { MyMapIcons.key(u) to it } }
            val imgKey = own?.first ?: "vela-saved-${pin.icon}-${java.lang.Long.toHexString(pin.color)}"
            if (style.getImage(imgKey) == null) style.addImage(imgKey, own?.second ?: PoiIcons.savedPin(context, pin.icon, pin.color))
            Feature.fromGeometry(Point.fromLngLat(pin.lng, pin.lat)).apply {
                addNumberProperty(SAVED_INDEX_PROP, i)
                addStringProperty(SAVED_ICON_PROP, imgKey)
                addStringProperty("name", pin.name)
            }
        }
        style.getSourceAs<GeoJsonSource>(SAVED_SRC)?.setGeoJson(FeatureCollection.fromFeatures(feats))
        lastAppliedSavedPins = savedPins
    }
    // Identity-gate the route geometry upload (same pattern as markers/ambient below): applyData
    // runs on EVERY recomposition — during nav that's each fix/speedo tick — and re-tessellating
    // a thousands-of-vertices linestring that hasn't changed burned frame budget exactly while
    // the 60 fps ticker eased the camera.
    // SAME LINE, NEW OBJECT (user 2026-09-23, "the blue line flickers off for a second"): the
    // two-minute recheck adopts a route with identical geometry when it only upgrades traffic or
    // steps, and this gate compared IDENTITY, so it re-seeded the whole route: cleared and hid the
    // far tail and reset the ahead line to "everything ahead", while the ticker (keyed on the
    // polyline's CONTENT, so not restarted) never repaired it until its next ~300 m slide. Equal
    // geometry now skips the re-seed; only a real swap redraws.
    if (route !== lastAppliedRouteLine && lastAppliedRouteLine?.let { it.size == route.size && it == route } == true) {
        lastAppliedRouteLine = route
    }
    if (route !== lastAppliedRouteLine) {
        val routeFc = if (route.size >= 2) {
            FeatureCollection.fromFeature(
                Feature.fromGeometry(LineString.fromLngLats(route.map { Point.fromLngLat(it.lng, it.lat) })),
            )
        } else {
            FeatureCollection.fromFeatures(emptyList<Feature>())
        }
        style.getSourceAs<GeoJsonSource>(ROUTE_SRC)?.setGeoJson(routeFc)
        // Mid-nav ROUTE SWAP (reroute / faster route): seed the ahead layer with the WHOLE new
        // route immediately — the ticker only repaints it after the puck re-engages and moves a
        // throttle unit, and until then the new geometry showed entirely traversed-gray with the
        // OLD route's blue suffix ghosted on top for a second. Progress on a fresh route ≈ 0, so
        // "everything is ahead" is the correct seed; the ticker takes over from the next engage.
        if (navMode && !routeDashed && route.size >= 2) {
            // The OLD route's far tail is stale geometry now - clear it; the relaunched ticker
            // re-anchors the window on the new route and repopulates the tail (AUDIT FIX 9).
            style.getSourceAs<GeoJsonSource>(ROUTE_TAIL_SRC)?.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
            style.routeSet(ROUTE_TAIL_LAYER, PropertyFactory.visibility(Property.NONE))
            // The old route's pieces in either copy go too; the relaunched ticker starts from
            // copy A of the ahead line, seeded here.
            for (id in arrayOf(ROUTE_TAIL_LAYER_B, ROUTE_AHEAD_LAYER_B, ROUTE_CUT_LAYER, ROUTE_CUT_LAYER_B)) {
                style.routeSet(id, PropertyFactory.visibility(Property.NONE))
            }
            style.getSourceAs<GeoJsonSource>(ROUTE_AHEAD_SRC)?.setGeoJson(routeFc)
            val seedInt = runCatching { android.graphics.Color.parseColor(routeColor) }.getOrDefault(ROUTE_FREEFLOW)
            style.routeSet(ROUTE_AHEAD_LAYER,
                PropertyFactory.visibility(Property.VISIBLE),
                PropertyFactory.lineOpacity(1f),
                PropertyFactory.lineGradient(routeGradient(0f, seedInt, trafficSpans)),
                outline = routeOutlineGradient(0f, dark),
            )
        }
        lastAppliedRouteLine = route
    }
    // Route line, Google-style: the part already DRIVEN grays out behind the vehicle;
    // the part AHEAD shows live traffic PER SEGMENT — a free-flow base with amber/red
    // bands over the congested stretches (from [trafficSpans]) — or, with no live
    // data, a single congestion tint. A line-progress gradient (routeProgress =
    // fraction traveled, 0 when not navigating → nothing grayed).
    val routeInt = runCatching { android.graphics.Color.parseColor(routeColor) }
        .getOrDefault(ROUTE_FREEFLOW)
    // 0 when not navigating (no driven-gray); only floor to a visible sliver once moving.
    val p = if (routeProgress <= 0f) 0f else routeProgress.coerceIn(0.001f, 0.998f)
    // AUDIT FIX 3d (2026-07-15): the visibility flips and the ahead-source clears are mode
    // TRANSITION work, and the browse gradient only depends on (progress, color, spans) - none
    // of it needs to re-run on every recomposition. Transition one-shots key off lastRouteMode;
    // the gradient keys off its own inputs. The nav→browse ahead-clear (lastNavRouteMode) is
    // covered by the transition path (browse entered from mode 2).
    val routeMode = if (routeDashed) 0 else if (!navMode) 1 else 2
    val modeChanged = routeMode != lastRouteMode
    if (routeDashed) {
        if (modeChanged) {
            // Walking / biking: show the dotted line (solid color, no traffic gradient — there
            // isn't any for foot/bike), hide the solid one. Walk/bike shows ONLY the dots: the
            // solid gray alternate lines (and any leftover nav ahead-suffix) read as "the car
            // route is still drawn" next to them (user 2026-07-08); alternates stay pickable
            // from the route list.
            style.routeSet(ROUTE_LAYER, PropertyFactory.visibility(Property.NONE))
            style.getLayer(ROUTE_TRAFFIC_LAYER)?.setProperties(PropertyFactory.visibility(Property.NONE))
            style.getLayer(ROUTE_DASH_LAYER)?.setProperties(PropertyFactory.visibility(Property.VISIBLE))
            style.getLayer(ROUTE_DASH_PAST_LAYER)?.setProperties(PropertyFactory.visibility(Property.VISIBLE))
            style.getLayer(ALT_ROUTE_LAYER)?.setProperties(PropertyFactory.visibility(Property.NONE))
            style.getLayer(ALT_ROUTE_EDGE_LAYER)?.setProperties(PropertyFactory.visibility(Property.NONE))
            style.getSourceAs<GeoJsonSource>(ROUTE_AHEAD_SRC)?.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
            style.getSourceAs<GeoJsonSource>(ROUTE_CUT_SRC)?.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
            style.routeSet(ROUTE_CUT_LAYER, PropertyFactory.visibility(Property.NONE))
            style.routeSet(ROUTE_AHEAD_LAYER, PropertyFactory.visibility(Property.NONE))
            style.getSourceAs<GeoJsonSource>(ROUTE_TAIL_SRC)?.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
            style.routeSet(ROUTE_TAIL_LAYER, PropertyFactory.visibility(Property.NONE))
            hideRouteCopiesB(style)
        }
        // Re-dot when the route swapped or the zoom moved enough to change the on-screen
        // spacing (identity + 0.2-zoom gates keep this cheap).
        if (dashDotPoly !== route || kotlin.math.abs(map.cameraPosition.zoom - dashDotZoom) > 0.2) {
            regenRouteDots(map, style, route)
        }
        // The part already walked or ridden is gray.
        grayPassedDots(style, p)
    } else if (!navMode) {
        if (modeChanged) {
            // Driving, not navigating (preview / route picker): the solid traffic-colored line,
            // no driven-gray. The nav ahead-suffix layer is cleared ONCE on the nav→browse
            // transition so the last drive's remnant doesn't linger under previews.
            hideRouteDots(style)
            if (dashDotPoly.isNotEmpty()) regenRouteDots(map, style, emptyList())
            style.getLayer(ALT_ROUTE_LAYER)?.setProperties(PropertyFactory.visibility(Property.VISIBLE))
            style.getLayer(ALT_ROUTE_EDGE_LAYER)?.setProperties(PropertyFactory.visibility(Property.VISIBLE))
            if (lastRouteMode == 2) {
                style.getSourceAs<GeoJsonSource>(ROUTE_AHEAD_SRC)?.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
                style.getSourceAs<GeoJsonSource>(ROUTE_CUT_SRC)?.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
                style.routeSet(ROUTE_CUT_LAYER, PropertyFactory.visibility(Property.NONE))
                style.routeSet(ROUTE_AHEAD_LAYER, PropertyFactory.visibility(Property.NONE))
                style.getSourceAs<GeoJsonSource>(ROUTE_TAIL_SRC)?.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
                style.routeSet(ROUTE_TAIL_LAYER, PropertyFactory.visibility(Property.NONE))
                hideRouteCopiesB(style)
            }
            lastBrowseGradKey = null // fresh mode = re-apply the gradient below
        }
        // A drive drawn free (paused, or off its route) keeps its driven part behind the cut as the
        // drive draws it: gray with "Road behind you" on, clear with it off. A preview has none.
        val trailOn = app.vela.ui.RouteTrail.on.value
        val gradKey = 31 * (31 * (31 * (31 * p.toRawBits() + routeInt) + trafficSpans.hashCode()) + System.identityHashCode(route)) + trailOn.hashCode()
        if (gradKey != lastBrowseGradKey) {
            lastBrowseGradKey = gradKey
            style.routeSet(ROUTE_LAYER,
                PropertyFactory.visibility(Property.VISIBLE),
                PropertyFactory.lineGradient(routeGradient(p, routeInt, trafficSpans, driven = drivenColor(trailOn))),
                outline = routeOutlineGradient(p, dark),
            )
            style.getSourceAs<GeoJsonSource>(ROUTE_TRAFFIC_SRC)?.setGeoJson(trafficSpanLines(route, trafficSpans, p))
            style.getLayer(ROUTE_TRAFFIC_LAYER)?.setProperties(PropertyFactory.visibility(Property.VISIBLE))
        }
    } else {
        // NAV: the frame ticker owns the route rendering — the driven/ahead GEOMETRY split
        // (ahead suffix on ROUTE_AHEAD_LAYER, traversed gray on ROUTE_LAYER). Writing a
        // gradient from recomposition here would fight it once per fix.
        if (modeChanged) {
            style.getLayer(ROUTE_TRAFFIC_LAYER)?.setProperties(PropertyFactory.visibility(Property.NONE))
            hideRouteDots(style)
            style.routeSet(ROUTE_LAYER, PropertyFactory.visibility(Property.VISIBLE))
        }
    }
    lastRouteMode = routeMode
    lastNavRouteMode = navMode && !routeDashed

    // AUDIT FIX 3a (2026-07-15): with the chooser open this re-uploaded EVERY alternate polyline
    // (up to 4 full routes, re-tessellated on the render thread) on every recomposition - during
    // the exact fit flight the user is watching. Gate like the primary route above.
    if (alternates != lastAppliedAlternates || altColor != lastAppliedAltColor) {
        val altFc = FeatureCollection.fromFeatures(
            alternates.filter { it.second.size >= 2 }.map { (idx, line) ->
                Feature.fromGeometry(
                    LineString.fromLngLats(line.map { Point.fromLngLat(it.lng, it.lat) }),
                ).apply { addNumberProperty(ALT_INDEX_PROP, idx) }
            },
        )
        style.getSourceAs<GeoJsonSource>(ALT_ROUTE_SRC)?.setGeoJson(altFc)
        // "fill|edge": the alternate's own color and its outline.
        style.getLayer(ALT_ROUTE_LAYER)?.setProperties(PropertyFactory.lineColor(altColor.substringBefore('|')))
        if ('|' in altColor) style.getLayer(ALT_ROUTE_EDGE_LAYER)?.setProperties(PropertyFactory.lineColor(altColor.substringAfter('|')))
        lastAppliedAlternates = alternates
        lastAppliedAltColor = altColor
    }

    // Only rebuild + re-set the marker/ambient GeoJSON when the DATA actually changed. applyData runs
    // on every recomposition (a nav mySpeed tick, a mute/theme toggle, etc.), and setGeoJson forces a
    // full symbol-layer re-tessellation — redundant when the pins/POIs are identical. Structural
    // equality on the data classes is enough. The style-reload path resets these holders (the fresh
    // source is empty) so the layers always repopulate. (Big drag-smoothness win on the Pixel 5a.)
    if (markers != lastAppliedMarkers) {
        val markersFc = FeatureCollection.fromFeatures(
            markers.mapIndexedNotNull { i, m ->
                if (!m.drawn) return@mapIndexedNotNull null // framed and tappable by index, drawn elsewhere
                // Results arrive in relevance order, so the index IS the collision rank (lower
                // sort key places first = wins the slot). Rated food places get the rating
                // bubble, everything else the red category pin; bitmaps are generated on demand
                // per style (they're theme-dependent), see PoiIcons.ensureResultIcon.
                val iconKey = PoiIcons.resultIconKey(m.name, m.category, m.rating, m.fuelPrice, m.placeType)
                PoiIcons.ensureResultIcon(context, style, iconKey, dark, PoiIcons.resultBubbleLabel(m.name, m.category, m.rating, m.fuelPrice, m.placeType))
                Feature.fromGeometry(Point.fromLngLat(m.location.lng, m.location.lat)).apply {
                    addStringProperty("name", m.name)
                    addStringProperty("icon", iconKey)
                    addNumberProperty("rank", i)
                    addNumberProperty(MARKER_INDEX_PROP, i)
                }
            },
        )
        style.getSourceAs<GeoJsonSource>(MARKERS_SRC)?.setGeoJson(markersFc)
        lastAppliedMarkers = markers
    }

    // Ambient Google POIs → category-dot features (icon = vela-poi-<group>, label = name, prominence).
    // Deferred while a camera flight is in the air (AUDIT FIX 6, see flightDepth) - the gate
    // stays stale so the first recomposition after landing uploads the full set.
    if (ambientPois != lastAppliedAmbient && flightDepth[0] == 0) {
        fun uploadAmbient() {
            // Every Google place goes up as-is: in Both mode Google's copy wins a twin, so there is
            // nothing to drop here. Hiding the OPEN twins is a separate, debounced pass
            // (hideOpenTwins below) - running the map queries inline made every streamed partial
            // result pay for them on the main thread (up to 119 ms, a dozen times per settle in
            // downtown Davis, 2026-09-16). The index property stays the list index, so a tap
            // still opens the right place.
            val ambientFc = FeatureCollection.fromFeatures(
                ambientPois.mapIndexedNotNull { i, m ->
                    Feature.fromGeometry(Point.fromLngLat(m.location.lng, m.location.lat)).apply {
                        val group = PoiIcons.groupFor(m.name, m.category, m.placeType)
                        addStringProperty("name", m.name)
                        addStringProperty("icon", "vela-poi-$group")
                        m.houseNumber?.let { addStringProperty("hn", it) } // the fuel-lot rule's tie-break
                        addStringProperty("dotColor", PoiIcons.colorFor(group)) // mini-dot tier tint
                        addNumberProperty(AMBIENT_INDEX_PROP, i)
                        // Collision priority must be STABLE across the streamed partial paints: it used
                        // to be the list index, and the pool RE-RANKS as search terms land, so the same
                        // place's priority changed on every upload and the whole layer's placement
                        // reshuffled - icons visibly consolidated and popped into each other on a cold
                        // load (user 2026-07-14). Prominence is a property of the PLACE (identical in
                        // every upload), so priorities hold still while the set grows; the index only
                        // breaks ties between equally prominent places. Lower sort key places first.
                        addNumberProperty("sort", (10.0 - m.prominence) * 1000.0 + i)
                        // Prominence drives data-driven icon/text size on the layer (anchors read bigger).
                        addNumberProperty("prominence", m.prominence)
                    }
                },
            )
            style.getSourceAs<GeoJsonSource>(AMBIENT_SRC)?.setGeoJson(ambientFc)
        }
        uploadAmbient()
        lastAppliedAmbient = ambientPois
        // Both mode, second pass: Google's answer can land while the open places tiles for the
        // new zoom are still loading (a search fly-in, a fast zoom), and then both the drawn and
        // the loaded queries above come back empty, nothing is dropped, and every open pin gets
        // a Google twin (the strip mall test, 2026-09-15). Re-run the same dedupe once the tiles
        // have had two seconds, on the same list; a newer list cancels it. setGeoJson on an
        // identical collection is cheap next to the fan-out that produced it.
        ambientRedo[0]?.let { ambientRedoHandler.removeCallbacks(it) }
        ambientRedo2[0]?.let { ambientRedoHandler.removeCallbacks(it) }
        if (style.sources.any { it.id.startsWith("vela-places-src-") }) {
            val pois = ambientPois
            fun pass() { if (lastAppliedAmbient === pois && style.isFullyLoaded && flightDepth[0] == 0) hideOpenTwins(map, style, pois, ambientClosedNow) { id -> openPlaceClosedCb(id) } }
            // Still moving, or nothing of the map can be seen (MapHidden) or was a moment ago, when
            // nobody would see what it hides: try again later (a newer list cancels this).
            fun stillOrLater(slot: Array<Runnable?>, self: Runnable): Boolean {
                val now = android.os.SystemClock.uptimeMillis()
                val hidden = MapHidden.now && AmbientDials.holdHidden()
                if (hidden) twinHiddenMs[0] = now
                val still = now - maxOf(lastCameraMoveMs[0], twinHiddenMs[0])
                if (still >= TWIN_PASS_STILL_MS) return true
                slot[0] = self
                ambientRedoHandler.postDelayed(self, if (hidden) TWIN_PASS_HIDDEN_POLL_MS else TWIN_PASS_STILL_MS - still)
                return false
            }
            lateinit var early: Runnable
            lateinit var late: Runnable
            early = Runnable { ambientRedo[0] = null; if (stillOrLater(ambientRedo, early)) pass() }
            late = Runnable { ambientRedo2[0] = null; if (stillOrLater(ambientRedo2, late)) pass() }
            ambientRedo[0] = early; ambientRedo2[0] = late
            ambientRedoHandler.postDelayed(early, 400)  // after the streamed partials settle
            ambientRedoHandler.postDelayed(late, 2000)  // open icons that rendered late
        }
    }

    // Google-first: hide the OSM *business* POIs (poi_r1/r7/r20) while EITHER the ambient Google
    // dots are up (the layers would duplicate) OR a search's result set is on the map — during
    // search only the results should read as places (Google declutters the same way). A single
    // selected place (markers.size == 1) keeps the basemap POIs: its neighbors are context, not
    // clutter. Its OWN identity gate (not the ambient one): results can appear/clear while the
    // ambient list stays empty, and the old placement inside the ambient gate would strand the
    // visibility stale. OSM transit + the rest of the basemap always stay.
    // BLEND, don't blanket-hide (user 2026-07-10): the OSM basemap POIs hide only while the
    // viewport truly sits inside the ambient fetch's covered area — pan or zoom past it and the
    // OSM icons return immediately (the ambient dots still draw where they exist, so the covered
    // core keeps Google's data and the outskirts keep OSM's, merging as fresh fetches land).
    // Master POI switch (user 2026-07-15): off hides the OSM fallback business POIs too, so the
    // basemap is genuinely clean; searched results/pins are unaffected.
    // During NAV the basemap POIs stay up but narrow to GAS STATIONS ONLY (user 2026-07-17,
    // refining 2026-07-16's "keep gas stations in nav": everything else is clutter over the
    // route); only the master switch hides them outright. The ambient-dots and many-results
    // suppressors apply to the browse map alone.
    // The open places layer covering the view does NOT hide them any more (2026-09-15): the two
    // sources draw the same businesses (a bank showed twice before), but blanket-hiding also lost
    // every business Overture lacks. osmFillIn drops the doubles by name on camera idle instead.
    // Route preview (chooser open, not navigating): the route is the subject, so the OSM business
    // tiers step aside and the open places layer keeps landmarks only (Google's route overview).
    val previewing = !driveLive && route.size >= 2
    if (previewing != placesPreviewHidden) {
        placesPreviewHidden = previewing
        applyOpenPlacesHidden(style)
    }
    val osmPoiVis = if (!poisEnabled || previewing || osmOneSet || (!driveLive && (ambientCoversView || markers.size > 1))) Property.NONE else Property.VISIBLE
    if (osmPoiVis != lastOsmPoiVis) {
        listOf("poi_r1", "poi_r7", "poi_r20").forEach { id ->
            style.getLayer(id)?.setProperties(PropertyFactory.visibility(osmPoiVis))
        }
        lastOsmPoiVis = osmPoiVis
    }
    // Where the tiers step aside for the open places archive or Google's dots, the unnamed car
    // parks neither draws stay (issue #935). Not while driving, previewing a route or showing
    // several results, as the tiers.
    val osmParkVis = if (poisEnabled && !previewing && !driveLive && markers.size <= 1 && (osmOneSet || ambientCoversView)) Property.VISIBLE else Property.NONE
    if (osmParkVis != lastOsmParkVis) {
        style.getLayer(OSM_PARKING_LAYER)?.setProperties(PropertyFactory.visibility(osmParkVis))
        lastOsmParkVis = osmParkVis
    }
    // Route preview hides the transit icons with the rest (basemap stations and the stop badges).
    // Never touched while navigating: the nav declutter effect owns both layers then.
    if (!driveLive && previewing != lastPreviewTransitHidden) {
        val v = if (previewing) Property.NONE else Property.VISIBLE
        style.getLayer("poi_transit")?.setProperties(PropertyFactory.visibility(v))
        style.getLayer(TRANSIT_STOPS_LAYER)?.setProperties(PropertyFactory.visibility(v))
        style.getLayer(OSM_STATIONS_LAYER)?.setProperties(PropertyFactory.visibility(v))
        lastPreviewTransitHidden = previewing
    }
    val fuelOnly = driveLive && navDriveMode // walking/biking keeps the normal POI mix (Google does)
    if (fuelOnly != lastPoiFuelOnly) {
        applyPoiTierFilters(style, fuelOnly = fuelOnly)
        lastPoiFuelOnly = fuelOnly
    }
    // Stop signs + traffic lights step aside during a search too (results are the subject; the
    // junction furniture reads as clutter behind them) — but UNLIKE the basemap POIs they stay
    // up alongside the ambient dots on the browse map, so this keys on the result set alone.
    val controlsVis = if (markers.size > 1) Property.NONE else Property.VISIBLE
    if (controlsVis != lastControlsVis) {
        listOf(CONTROLS_LAYER, CONTROLS_CLAIM_LAYER).forEach { id ->
            style.getLayer(id)?.setProperties(PropertyFactory.visibility(controlsVis))
        }
        lastControlsVis = controlsVis
    }

    // Traffic controls (lights + stop signs) → icon features. Identity-gated like markers/ambient so a
    // nav speedo tick doesn't re-tessellate them. Empty list clears the source (e.g. zoomed back out).
    if (trafficControls != lastAppliedControls) {
        uploadControls(style, trafficControls)
        lastAppliedControls = trafficControls
    }

    // Declutter when browsing zoomed out: the cameras use iconAllowOverlap(true), so a dense metro
    // draws EVERY icon (no collision culling) - a wall of badges plus the symbol cost. They're a
    // proximity feature, so hide them below z13 while just browsing, but keep the low floor when a
    // route is active so route-overview zoom (z11-12) still shows its cameras (issue #131 dead-band).
    // The browse/route floor applies to the CLUSTERED flock layer (the low-zoom face of that
    // feature; detail layers stay pinned at FLOCK_DETAIL_ZOOM) and to the speed-camera layer.
    style.getLayer(FLOCK_CLUSTER_LAYER)?.setMinZoom(if (route.isEmpty()) 13f else 11f)
    style.getLayer(SPEEDCAM_LAYER)?.setMinZoom(if (route.isEmpty()) 8.0f else 6.0f)
    style.getLayer(WAZE_JAMS_CASING_LAYER)?.setMinZoom(if (route.isEmpty()) 13.0f else 12.0f)
    style.getLayer(WAZE_JAMS_LAYER)?.setMinZoom(if (route.isEmpty()) 13.0f else 12.0f)
    style.getLayer(WAZE_DOTS_LAYER)?.apply {
        setMinZoom(if (route.isEmpty()) 7.0f else 6.0f)
        setMaxZoom(13.0f)
    }
    style.getLayer(WAZE_POLICE_LAYER)?.setMinZoom(13.0f)

    // ALPR/Flock cameras → icon features (identity-gated like the controls). Empty when the layer's
    // off or zoomed out, which clears the source. Two uploads per change, both built from the same
    // 40 m clusters (a Flock corner mounts several single-direction heads): the street-zoom detail
    // set (one counted badge per cluster + one cone per head) and the plain badge per cluster
    // drawn below street zoom. The route "passes N cameras" count stays on raw nodes on purpose;
    // only the DRAWN badges merge.
    if (flockCameras != lastAppliedFlock || trafficControls !== lastFlockControls) {
        // ONE badge per install, at every zoom (user 2026-09-17: a junction with a head on each
        // approach drew four overlapping badges). The heads' facing cones all fan from that one
        // point, so the beams still say which ways it watches, and a small "x4" says how many
        // heads are there. The route "passes N cameras" count still runs on the raw nodes.
        val clusters = app.vela.core.data.MapDeclutter.cluster(flockCameras, FLOCK_CLUSTER_M) { it.loc }
        val lights = trafficControls.filter {
            it.kind == app.vela.core.data.TrafficControl.Kind.SIGNAL || it.kind == app.vela.core.data.TrafficControl.Kind.STOP
        }
        val nudged = clusters.map { c -> lights.any { it.loc.distanceTo(c.centroid) < FLOCK_NUDGE_M } }
        val feats = ArrayList<Feature>(clusters.size * 2)
        for ((ci, c) in clusters.withIndex()) {
            feats += Feature.fromGeometry(Point.fromLngLat(c.centroid.lng, c.centroid.lat)).apply {
                addNumberProperty(FLOCK_COUNT_PROP, c.members.size)
                if (nudged[ci]) addBooleanProperty(FLOCK_NUDGE_PROP, true)
            }
            // One cone per head that carries a direction, all anchored on the badge's point.
            for (cam in c.members) {
                val dir = cam.direction.toFloatOrNull() ?: continue
                feats += Feature.fromGeometry(Point.fromLngLat(c.centroid.lng, c.centroid.lat)).apply {
                    addNumberProperty(FLOCK_DIR_PROP, dir)
                }
            }
        }
        style.getSourceAs<GeoJsonSource>(FLOCK_SRC)?.setGeoJson(FeatureCollection.fromFeatures(feats))
        val clusteredFc = FeatureCollection.fromFeatures(
            clusters.mapIndexed { ci, c ->
                Feature.fromGeometry(Point.fromLngLat(c.centroid.lng, c.centroid.lat)).apply {
                    if (nudged[ci]) addBooleanProperty(FLOCK_NUDGE_PROP, true)
                }
            },
        )
        style.getSourceAs<GeoJsonSource>(FLOCK_CLUSTER_SRC)?.setGeoJson(clusteredFc)
        lastAppliedFlock = flockCameras
        lastFlockControls = trafficControls
    }

    // Fixed radar cameras -> icon features (identity-gated like the rest). Empty clears the source.
    if (speedCameras != lastAppliedSpeedCams) {
        style.getSourceAs<GeoJsonSource>(SPEEDCAM_SRC)?.setGeoJson(
            FeatureCollection.fromFeatures(
                speedCameras.map { Feature.fromGeometry(Point.fromLngLat(it.loc.lng, it.loc.lat)) },
            ),
        )
        lastAppliedSpeedCams = speedCameras
    }

    // Live crowdsourced reports from Waze -> icon features (same-category 45m declutter) + jam lines.
    if (wazePolice != lastAppliedWazePolice) {
        val indexed = wazePolice.mapIndexed { idx, alert -> idx to alert }
        val deduped = indexed
            .groupBy { (_, alert) -> if (alert.isCamera()) "CAM" else alert.category().name }
            .values
            .flatMap { group ->
                app.vela.core.data.MapDeclutter.cluster(group, WAZE_POLICE_CLUSTER_M) { it.second.loc }
                    .map { cluster ->
                        val best = cluster.members.maxWithOrNull(
                            compareBy<Pair<Int, app.vela.core.data.WazePoliceAlert>>(
                                { it.second.nThumbsUp },
                                { it.second.reliability },
                                { it.second.pubMillis },
                            ),
                        ) ?: cluster.members.first()
                        best to cluster.members.size
                    }
            }
        val features = deduped.map { (pair, count) ->
            val (idx, alert) = pair
            Feature.fromGeometry(Point.fromLngLat(alert.loc.lng, alert.loc.lat)).apply {
                addNumberProperty(WAZE_POLICE_INDEX_PROP, idx)
                val baseIcon = when {
                    alert.isCamera() -> SPEEDCAM_IMG
                    alert.isPothole() -> WAZE_POTHOLE_IMG
                    else -> alert.category().iconId
                }
                val icon = if (count > 1) {
                    val key = "$baseIcon#${count.coerceAtMost(9)}"
                    if (style.getImage(key) == null) {
                        style.addImage(key, wazeCountedBadgeBitmap(baseIcon, count))
                    }
                    key
                } else {
                    baseIcon
                }
                val dotIcon = when (alert.category()) {
                    app.vela.core.data.WazeAlertCategory.ROAD_CLOSED -> WAZE_DOT_CLOSURE_IMG
                    app.vela.core.data.WazeAlertCategory.ACCIDENT,
                    app.vela.core.data.WazeAlertCategory.JAM -> WAZE_DOT_RED_IMG
                    app.vela.core.data.WazeAlertCategory.HAZARD,
                    app.vela.core.data.WazeAlertCategory.OTHER -> WAZE_DOT_HAZARD_IMG
                    app.vela.core.data.WazeAlertCategory.POLICE -> WAZE_DOT_POLICE_IMG
                }
                addStringProperty("icon", icon)
                addStringProperty("dotIcon", dotIcon)
                addStringProperty("type", alert.type)
            }
        }
        style.getSourceAs<GeoJsonSource>(WAZE_POLICE_SRC)?.setGeoJson(
            FeatureCollection.fromFeatures(features),
        )
        val jamFeatures = wazePolice.mapNotNull { alert ->
            if (alert.category() != app.vela.core.data.WazeAlertCategory.JAM || alert.line.size < 2) return@mapNotNull null
            val pts = alert.line.map { Point.fromLngLat(it.lng, it.lat) }
            Feature.fromGeometry(LineString.fromLngLats(pts)).apply {
                addNumberProperty("level", alert.reliability.coerceIn(1, 5))
            }
        }
        style.getSourceAs<GeoJsonSource>(WAZE_JAMS_SRC)?.setGeoJson(
            FeatureCollection.fromFeatures(jamFeatures),
        )
        lastAppliedWazePolice = wazePolice
    }

    // Canonical GTFS stops (Transitous). Feature index -> the VM's stop list for the tap handler.
    if (transitStops != lastAppliedTransitStops) {
        val stopsFc = FeatureCollection.fromFeatures(
            transitStops.mapIndexed { i, st ->
                Feature.fromGeometry(Point.fromLngLat(st.lon, st.lat)).apply {
                    addNumberProperty(TRANSIT_STOP_INDEX_PROP, i)
                    addStringProperty("name", st.name)
                    addStringProperty("kind", stopKind(st.modes))
                }
            },
        )
        style.getSourceAs<GeoJsonSource>(TRANSIT_STOPS_SRC)?.setGeoJson(stopsFc)
        lastAppliedTransitStops = transitStops
    }
    // While the canonical layer has coverage here, hide the basemap's own OSM bus icons (class
    // "bus" in poi_transit) so the same stop can't draw twice at slightly different corners;
    // rail/airport stay basemap. Original filter captured once per style load and restored when
    // coverage goes (offline in an uncached area).
    val hideOsmBus = transitStops.isNotEmpty()
    if (hideOsmBus != lastTransitBusHidden) {
        runCatching {
            (style.getLayer("poi_transit") as? SymbolLayer)?.let { poi ->
                if (origPoiTransitFilter == null) origPoiTransitFilter = poi.filter
                val orig = origPoiTransitFilter
                val noBus = Expression.neq(Expression.get("class"), Expression.literal("bus"))
                poi.setFilter(
                    when {
                        hideOsmBus && orig != null -> Expression.all(orig, noBus)
                        hideOsmBus -> noBus
                        else -> orig ?: Expression.literal(true)
                    },
                )
            }
        }
        lastTransitBusHidden = hideOsmBus
    }
    // The basemap's stations step aside where the stop layer has stations of its own, and follow
    // the stop settings (Settings > Map) the way the stop layer does.
    val stationsKey = listOf(
        transitStops.any { stopKind(it.modes) != "bus" },
        app.vela.ui.MapPoiPrefs.showTransit.value,
        app.vela.ui.TransitLayer.stopMetro.value,
        app.vela.ui.TransitLayer.stopTrain.value,
    )
    if (stationsKey != lastOsmStationsKey) {
        runCatching { (style.getLayer(OSM_STATIONS_LAYER) as? SymbolLayer)?.setFilter(osmStationsFilter(stationsKey[0])) }
        lastOsmStationsKey = stationsKey
    }

    // The location source: in browse mode applyData owns it (set it from the fix here);
    // in NAV the per-frame motion-model ticker owns it (smooth glide), so don't fight it —
    // except to CLEAR it when there's no fix.
    // Not while nothing of the map can be seen (MapHidden): the dot moving under a page would draw
    // frames nobody sees. The pass that runs as it closes writes the dot.
    if ((!navMode || me == null) && !MapHidden.now) {
        // AUDIT FIX 3b (2026-07-15): value-gated - a recomposition that didn't move the dot
        // (a sheet drag, a settings flip) re-uploaded the point for nothing. When the browse
        // ticker owns the source it feeds the SAME eased values through here, so an unchanged
        // pair is genuinely a no-op; a nav→browse transition always differs and repaints.
        val meBrg = bearing ?: 0f
        if (me != lastAppliedMe || meBrg != lastAppliedMeBearing) {
            val meFc = if (me != null) {
                FeatureCollection.fromFeature(
                    Feature.fromGeometry(Point.fromLngLat(me.lng, me.lat)).apply {
                        addNumberProperty("bearing", meBrg)
                    },
                )
            } else {
                FeatureCollection.fromFeatures(emptyList<Feature>())
            }
            style.getSourceAs<GeoJsonSource>(ME_SRC)?.setGeoJson(meFc)
            lastAppliedMe = me
            lastAppliedMeBearing = meBrg
        }
    }

    // Two modes, Google-style. NAV: the puck IS the position — a solid blue arrow — so
    // hide the dot and swap the heading layer's icon to the arrow. BROWSE: the blue dot
    // (gray when the fix is stale) + a faint heading cone. The cone/puck both hide while
    // stale (old bearing).
    val showPuck = navMode && me != null && bearing != null && !meStale
    // Key-gated (AUDIT FIX 3b): four JNI property sets per recomposition for values that only
    // change on a mode/staleness flip.
    val meLayerKey = (if (navMode) 1 else 0) or (if (meStale) 2 else 0) or
        (if (showPuck) 4 else 0) or (if (me != null && bearing != null) 8 else 0)
    if (meLayerKey != lastMeLayerKey) {
        lastMeLayerKey = meLayerKey
        style.getLayer(ME_LAYER)?.setProperties(
            PropertyFactory.circleColor(if (meStale) "#9AA0A6" else "#4285F4"),
            PropertyFactory.visibility(if (showPuck) Property.NONE else Property.VISIBLE),
        )
        style.getLayer(ME_ARROW_LAYER)?.setProperties(
            PropertyFactory.iconImage(if (navMode) NAV_PUCK_IMG else ME_ARROW_IMG),
            PropertyFactory.visibility(if (me != null && bearing != null && !meStale && !puckOverlayOwnsArrow) Property.VISIBLE else Property.NONE),
        )
    }

    // AUDIT FIX 3c (2026-07-15): the preview pin only changes when a step is (de)selected -
    // value-gated, with the null-transitions still uploading (previewApplied distinguishes
    // "never applied" from "applied null" so a fresh style repopulates).
    if (!previewApplied || preview != lastAppliedPreview) {
        val previewFc = if (preview != null) {
            FeatureCollection.fromFeature(Feature.fromGeometry(Point.fromLngLat(preview.lng, preview.lat)))
        } else {
            FeatureCollection.fromFeatures(emptyList<Feature>())
        }
        style.getSourceAs<GeoJsonSource>(PREVIEW_SRC)?.setGeoJson(previewFc)
        lastAppliedPreview = preview
        previewApplied = true
    }
}

/** Google-style heading beam: a translucent blue cone whose apex sits at the
 *  location dot (bitmap center) and fans out toward north (0°); rotated by the
 *  device bearing + drawn beneath the dot, it reads like Google's "flashlight"
 *  direction indicator rather than a hard arrow. */
private fun arrowBitmap(): Bitmap {
    val size = 132
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val cx = size / 2f
    val tipY = 8f
    val path = Path().apply {
        moveTo(cx, cx)               // apex at center (under the dot)
        lineTo(cx - 44f, tipY)
        quadTo(cx, tipY - 8f, cx + 44f, tipY)
        close()
    }
    canvas.drawPath(
        path,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            // Issue #289: the beam was hard to see, and the reason was WHERE its opacity sat, not
            // just how much of it there was. A two-stop gradient ran from alpha 150 at the APEX to
            // 0 at the tip - but the apex is underneath the location dot, so the strongest part
            // was hidden and everything actually visible had already faded most of the way out.
            // Three stops instead, holding real opacity across the part that clears the dot and
            // only dying at the very tip, which is how Google's reads (the reporter attached
            // Google's beam as the reference).
            shader = android.graphics.LinearGradient(
                cx, cx, cx, tipY,
                intArrayOf(
                    android.graphics.Color.argb(210, 66, 133, 244),
                    android.graphics.Color.argb(165, 66, 133, 244),
                    android.graphics.Color.argb(0, 66, 133, 244),
                ),
                // 0.30 is roughly where the dot's edge is, so the mid stop is the first thing the
                // eye actually sees; the long run to the tip keeps the soft fade.
                floatArrayOf(0f, 0.30f, 1f),
                android.graphics.Shader.TileMode.CLAMP,
            )
        },
    )
    return bmp
}

/** Navigation puck: a WHITE chevron inside a filled BRIGHT-NAVY circle with a soft drop shadow
 *  and NO white ring (user 2026-07-11: bigger, drop the ring, brighter navy blue). Points up
 *  (north) so `iconRotate(bearing)` aims it down the heading. */
internal fun navPuckBitmap(
    scale: Float = app.vela.ui.PuckStyle.phoneScale(),
    whiteDisc: Boolean = app.vela.ui.PuckStyle.whiteDisc(),
    shape: String = app.vela.ui.PuckStyle.shape.value,
): Bitmap {
    // 202 = +15% per issue #251 (2026-08-10); the earlier chain was 96 -> 112 -> 136 -> 176.
    // [scale] is the Settings "Arrow size" (issue #344): Large 1.25x, Extra large 1.5x.
    val size = (202 * scale).toInt()
    // The duck is ray cast at the bitmap's own size, not drawn in the 176-space below.
    if (shape == app.vela.ui.PuckStyle.SHAPE_DUCK) return SmoothDuck.flat(size)
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    // Drawn in the original 176-space and scaled whole, so the disc/arrow/shadow proportions the
    // user tuned in July stay byte-identical - only the rendered size grows.
    canvas.scale(size / 176f, size / 176f)
    when (shape) {
        app.vela.ui.PuckStyle.SHAPE_CAR -> { drawCarPuck(canvas, app.vela.ui.PuckStyle.carColor.value); return bmp }
        app.vela.ui.PuckStyle.SHAPE_UFO -> { drawUfoPuck(canvas); return bmp }
        app.vela.ui.PuckStyle.SHAPE_SHIP -> { drawShipPuck(canvas); return bmp }
    }
    val cx = 88f
    val cy = 88f
    val r = 65f
    // Soft drop shadow, offset slightly down (blur needs a software canvas - this is one).
    canvas.drawCircle(
        cx, cy + 5f, r,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(70, 0, 0, 0)
            maskFilter = android.graphics.BlurMaskFilter(10f, android.graphics.BlurMaskFilter.Blur.NORMAL)
        },
    )
    // The bright-navy disc - no white ring this time (user call). #1a46e5 = a vivid, deep blue.
    // The "white disc" style (issue #344) inverts it: white disc, blue chevron, plus a hairline
    // gray ring so the disc still has an edge over a light map.
    val blue = android.graphics.Color.parseColor("#1a46e5")
    canvas.drawCircle(
        cx, cy, r,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (whiteDisc) android.graphics.Color.WHITE else blue },
    )
    if (whiteDisc) {
        canvas.drawCircle(
            cx, cy, r - 1f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.parseColor("#B9BDC2")
                style = Paint.Style.STROKE
                strokeWidth = 2f
            },
        )
    }
    // Chevron/arrow, centered, pointing up - scaled up with the bigger disc.
    val arrow = Path().apply {
        moveTo(cx, cy - 32f)          // tip
        lineTo(cx + 27f, cy + 26f)    // bottom-right
        lineTo(cx, cy + 12f)          // notch
        lineTo(cx - 27f, cy + 26f)    // bottom-left
        close()
    }
    canvas.drawPath(
        arrow,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (whiteDisc) blue else android.graphics.Color.WHITE
            style = Paint.Style.FILL
        },
    )
    return bmp
}

/** A top-down car pointing up, centered in the 176-space the arrow uses (discussion #611). */
private fun drawCarPuck(canvas: Canvas, colorName: String) {
    val body = android.graphics.Color.parseColor(
        when (colorName) {
            "blue" -> "#1a46e5"
            "white" -> "#F4F5F7"
            "green" -> "#1E9E5A"
            "yellow" -> "#F2C230"
            else -> "#D93025"
        },
    )
    val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(body, it) }
    val edge = android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], hsv[1], hsv[2] * 0.62f))
    val roof = android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], hsv[1] * 0.85f, (hsv[2] * 1.08f).coerceAtMost(1f)))
    val glass = android.graphics.Color.parseColor("#26303B")
    fun paint(c: Int, stroke: Float = 0f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = c
        if (stroke > 0f) { style = Paint.Style.STROKE; strokeWidth = stroke } else style = Paint.Style.FILL
    }
    val cx = 88f
    val shell = android.graphics.RectF(cx - 29f, 30f, cx + 29f, 146f)
    // Soft shadow, then mirrors, then the body with a darker rim.
    canvas.drawRoundRect(
        android.graphics.RectF(shell.left, shell.top + 6f, shell.right, shell.bottom + 6f), 24f, 24f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(80, 0, 0, 0)
            maskFilter = android.graphics.BlurMaskFilter(10f, android.graphics.BlurMaskFilter.Blur.NORMAL)
        },
    )
    canvas.drawOval(android.graphics.RectF(cx - 38f, 66f, cx - 25f, 76f), paint(body))
    canvas.drawOval(android.graphics.RectF(cx + 25f, 66f, cx + 38f, 76f), paint(body))
    canvas.drawRoundRect(shell, 24f, 24f, paint(body))
    canvas.drawRoundRect(shell, 24f, 24f, paint(edge, 3f))
    // Windshield, roof, rear window.
    canvas.drawPath(Path().apply {
        moveTo(cx - 20f, 60f); lineTo(cx + 20f, 60f); lineTo(cx + 24f, 80f); lineTo(cx - 24f, 80f); close()
    }, paint(glass))
    canvas.drawRoundRect(android.graphics.RectF(cx - 22f, 82f, cx + 22f, 118f), 8f, 8f, paint(roof))
    canvas.drawPath(Path().apply {
        moveTo(cx - 22f, 120f); lineTo(cx + 22f, 120f); lineTo(cx + 18f, 132f); lineTo(cx - 18f, 132f); close()
    }, paint(glass))
    // Headlights and taillights.
    val head = paint(android.graphics.Color.parseColor("#FFF6C8"))
    canvas.drawOval(android.graphics.RectF(cx - 23f, 33f, cx - 11f, 40f), head)
    canvas.drawOval(android.graphics.RectF(cx + 11f, 33f, cx + 23f, 40f), head)
    val tail = paint(android.graphics.Color.parseColor("#B3261E"))
    canvas.drawRoundRect(android.graphics.RectF(cx - 24f, 139f, cx - 12f, 144f), 2f, 2f, tail)
    canvas.drawRoundRect(android.graphics.RectF(cx + 12f, 139f, cx + 24f, 144f), 2f, 2f, tail)
}

private fun fill(c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c; style = Paint.Style.FILL }
private fun line(c: Int, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c; style = Paint.Style.STROKE; strokeWidth = w }
private fun hex(s: String) = android.graphics.Color.parseColor(s)
private fun softShadow(canvas: Canvas, rect: android.graphics.RectF) = canvas.drawOval(
    android.graphics.RectF(rect.left, rect.top + 6f, rect.right, rect.bottom + 6f),
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.argb(80, 0, 0, 0)
        maskFilter = android.graphics.BlurMaskFilter(10f, android.graphics.BlurMaskFilter.Blur.NORMAL)
    },
)

/** A flying saucer seen from above, a yellow light marking the front (discussion #611). */
private fun drawUfoPuck(canvas: Canvas) {
    val cx = 88f; val cy = 90f
    softShadow(canvas, android.graphics.RectF(cx - 56f, cy - 56f, cx + 56f, cy + 56f))
    canvas.drawCircle(cx, cy, 55f, fill(hex("#9AA3AD")))
    canvas.drawCircle(cx, cy, 55f, line(hex("#59616A"), 3f))
    canvas.drawCircle(cx, cy, 41f, fill(hex("#C9CFD6")))
    for (i in 0 until 10) {
        val a = Math.toRadians(i * 36.0 - 90.0)
        val lx = cx + 48f * kotlin.math.cos(a).toFloat(); val ly = cy + 48f * kotlin.math.sin(a).toFloat()
        canvas.drawCircle(lx, ly, 4.5f, fill(if (i == 0) hex("#FFE066") else if (i % 2 == 0) hex("#4FC3F7") else hex("#FF8A80")))
    }
    canvas.drawPath(Path().apply { moveTo(cx, cy - 72f); lineTo(cx + 9f, cy - 57f); lineTo(cx - 9f, cy - 57f); close() }, fill(hex("#FFE066")))
    canvas.drawCircle(cx, cy, 23f, fill(hex("#8FE3FF")))
    canvas.drawCircle(cx, cy + 3f, 11f, fill(hex("#7ED957")))
    canvas.drawCircle(cx - 4.5f, cy + 1f, 2.6f, fill(android.graphics.Color.BLACK))
    canvas.drawCircle(cx + 4.5f, cy + 1f, 2.6f, fill(android.graphics.Color.BLACK))
    canvas.drawOval(android.graphics.RectF(cx - 15f, cy - 17f, cx - 3f, cy - 10f), fill(android.graphics.Color.argb(170, 255, 255, 255)))
    canvas.drawCircle(cx, cy, 23f, line(hex("#3A8FB0"), 2f))
}

/** A cartoon pirate ship from above, bow forward, with a black flag (discussion #611). */
private fun drawShipPuck(canvas: Canvas) {
    val cx = 88f
    val hull = Path().apply {
        moveTo(cx, 22f)
        cubicTo(cx + 28f, 44f, cx + 32f, 90f, cx + 28f, 132f)
        quadTo(cx, 156f, cx - 28f, 132f)
        cubicTo(cx - 32f, 90f, cx - 28f, 44f, cx, 22f)
        close()
    }
    softShadow(canvas, android.graphics.RectF(cx - 32f, 24f, cx + 32f, 152f))
    canvas.drawPath(hull, fill(hex("#8B5A2B")))
    canvas.drawPath(hull, line(hex("#4E3118"), 3f))
    val deck = Path().apply {
        moveTo(cx, 36f)
        cubicTo(cx + 20f, 54f, cx + 23f, 90f, cx + 20f, 126f)
        quadTo(cx, 144f, cx - 20f, 126f)
        cubicTo(cx - 23f, 90f, cx - 20f, 54f, cx, 36f)
        close()
    }
    canvas.drawPath(deck, fill(hex("#C08A55")))
    for (y in listOf(60f, 80f, 100f, 120f)) canvas.drawLine(cx - 20f, y, cx + 20f, y, line(hex("#9C6B3C"), 1.5f))
    // Sails across the beam, fore and aft, then the masts and the flag.
    for (y in listOf(66f, 106f)) {
        canvas.drawRoundRect(android.graphics.RectF(cx - 38f, y - 7f, cx + 38f, y + 7f), 7f, 7f, fill(hex("#F4EAD5")))
        canvas.drawRoundRect(android.graphics.RectF(cx - 38f, y - 7f, cx + 38f, y + 7f), 7f, 7f, line(hex("#B9AC92"), 2f))
        canvas.drawCircle(cx, y, 5f, fill(hex("#4E3118")))
    }
    canvas.drawRect(android.graphics.RectF(cx + 3f, 42f, cx + 21f, 54f), fill(hex("#1B1B1B")))
    canvas.drawCircle(cx + 12f, 47f, 3.2f, fill(android.graphics.Color.WHITE))
    canvas.drawLine(cx + 9f, 51.5f, cx + 15f, 51.5f, line(android.graphics.Color.WHITE, 1.4f))
    canvas.drawLine(cx + 3f, 42f, cx + 3f, 58f, line(hex("#4E3118"), 2.2f))
}

/** A Google-style red map pin with a white center dot, anchored at its bottom tip. */
/** The walk/bike route dot: route-blue fill with a WHITE outline (Google's look — the ring
 *  keeps the chain readable over dark roads and the blue casing alike). Colors are baked in
 *  (not SDF-tinted): an SDF is single-color, and the walk/bike line is always route-blue. */
private fun hideRouteDots(style: Style) {
    for (id in arrayOf(ROUTE_DASH_LAYER, ROUTE_DASH_PAST_LAYER)) style.getLayer(id)?.setProperties(PropertyFactory.visibility(Property.NONE))
}

private fun routeDotBitmap(fill: Int = 0xFF1F6FEB.toInt()): Bitmap {
    val d = 26
    val bmp = Bitmap.createBitmap(d, d, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    val inner = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill }
    canvas.drawCircle(d / 2f, d / 2f, d / 2f - 1f, white)
    canvas.drawCircle(d / 2f, d / 2f, d / 2f - 4f, inner)
    return bmp
}

private fun pinBitmap(): Bitmap {
    val w = 60
    val h = 80
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val cx = w / 2f
    val headR = w * 0.38f
    val headCy = headR + 4f
    val red = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFEA4335.toInt() }
    val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    // Tail: a triangle from the lower edge of the head down to the tip.
    val tail = Path().apply {
        moveTo(cx - headR * 0.72f, headCy + headR * 0.70f)
        lineTo(cx + headR * 0.72f, headCy + headR * 0.70f)
        lineTo(cx, h - 3f)
        close()
    }
    canvas.drawPath(tail, red)
    canvas.drawCircle(cx, headCy, headR, red)
    canvas.drawCircle(cx, headCy, headR * 0.40f, white)
    return bmp
}

/** The parking pin: same silhouette as the search pin, teal head with a bold white "P". */
/** Street View pose marker: the NAV PUCK (white chevron in the navy circle - the same one nav
 *  uses) with a translucent view cone behind it, drawn pointing NORTH (up); the symbol layer
 *  rotates the whole thing by the viewer's live compass yaw (map-aligned), so the chevron and
 *  the cone both aim where you're looking in the pano. */
private fun svConeBitmap(): Bitmap {
    val s = 200
    val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val cx = s / 2f
    val cy = s / 2f
    val cone = Path().apply {
        moveTo(cx, cy)
        lineTo(cx - s * 0.30f, cy - s * 0.48f)
        lineTo(cx + s * 0.30f, cy - s * 0.48f)
        close()
    }
    c.drawPath(
        cone,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.LinearGradient(
                cx, cy, cx, cy - s * 0.48f,
                0xCC1A73E8.toInt(), 0x001A73E8, android.graphics.Shader.TileMode.CLAMP,
            )
        },
    )
    val puck = navPuckBitmap()
    val half = s * 0.30f // puck diameter ~60% of the canvas, centered
    c.drawBitmap(puck, null, RectF(cx - half, cy - half, cx + half, cy + half), Paint(Paint.ANTI_ALIAS_FLAG))
    return bmp
}

private fun parkingBitmap(): Bitmap {
    val w = 60
    val h = 80
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val cx = w / 2f
    val headR = w * 0.38f
    val headCy = headR + 4f
    val teal = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF00897B.toInt() }
    val tail = Path().apply {
        moveTo(cx - headR * 0.72f, headCy + headR * 0.70f)
        lineTo(cx + headR * 0.72f, headCy + headR * 0.70f)
        lineTo(cx, h - 3f)
        close()
    }
    canvas.drawPath(tail, teal)
    canvas.drawCircle(cx, headCy, headR, teal)
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = headR * 1.25f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText("P", cx, headCy - (text.ascent() + text.descent()) / 2f, text)
    return bmp
}

/** The traffic controls layer's features: every drawn light, stop sign, level crossing and hump,
 *  less the light or stop sign the turn bubble shows ([navTurnHiddenControl]). */
private fun uploadControls(style: Style, trafficControls: List<app.vela.core.data.TrafficControl>) {
    // A level crossing or a hump right at a light or a stop sign (a road meeting the tracks at a
    // signal) drew its badge on the light: those get CONTROL_NUDGE_PROP, a screen offset down
    // and to the left (the cameras' nudge goes up and right), user 2026-10-03. Measured from every
    // light and sign, the one in the bubble too, so a badge does not move when the turn changes.
    val posts = trafficControls.filter { it.kind == app.vela.core.data.TrafficControl.Kind.SIGNAL || it.kind == app.vela.core.data.TrafficControl.Kind.STOP }
    val hidden = navTurnHiddenControl
    val controlsFc = FeatureCollection.fromFeatures(
        trafficControls.mapNotNull { ctl ->
            if (ctl.loc == hidden && (ctl.kind == app.vela.core.data.TrafficControl.Kind.SIGNAL || ctl.kind == app.vela.core.data.TrafficControl.Kind.STOP)) return@mapNotNull null
            Feature.fromGeometry(Point.fromLngLat(ctl.loc.lng, ctl.loc.lat)).apply {
                if ((ctl.kind == app.vela.core.data.TrafficControl.Kind.RAIL_CROSSING || ctl.kind == app.vela.core.data.TrafficControl.Kind.SPEED_HUMP) &&
                    posts.any { it.loc.distanceTo(ctl.loc) < FLOCK_NUDGE_M }
                ) addBooleanProperty(CONTROL_NUDGE_PROP, true)
                addStringProperty(
                    "icon",
                    when (ctl.kind) {
                        app.vela.core.data.TrafficControl.Kind.STOP -> STOP_IMG
                        app.vela.core.data.TrafficControl.Kind.SIGNAL -> SIGNAL_IMG
                        app.vela.core.data.TrafficControl.Kind.RAIL_CROSSING -> RAILX_IMG
                        app.vela.core.data.TrafficControl.Kind.SPEED_HUMP -> HUMP_IMG
                    },
                )
            }
        },
    )
    style.getSourceAs<GeoJsonSource>(CONTROLS_SRC)?.setGeoJson(controlsFc)
}

/** A small traffic-light housing (white-rimmed dark rounded rect + red/amber/green dots) for the
 *  map-drawn signal layer. Sized to read as a recognizable stoplight at a ~0.55 icon scale, z16+. */
internal fun trafficLightBitmap(): Bitmap {
    val bmp = Bitmap.createBitmap(LIGHT_ART_W, LIGHT_ART_H, Bitmap.Config.ARGB_8888)
    drawTrafficLight(Canvas(bmp))
    return bmp
}

/** A small red stop-sign octagon (white rim + "STOP") for the map-drawn stop layer. */
internal fun stopSignBitmap(): Bitmap {
    val bmp = Bitmap.createBitmap(STOP_ART, STOP_ART, Bitmap.Config.ARGB_8888)
    drawStopSign(Canvas(bmp))
    return bmp
}

/** Railway level-crossing marker: dark disc (the traffic-light housing color) with a white
 *  crossbuck X - the "tracks cross here" shorthand, deliberately monochrome so it can't be read
 *  as one of the red/amber regulatory signs. Static OSM road aid (2026-08-08). */
private fun railCrossingBitmap(): Bitmap {
    val s = 44
    val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val cx = s / 2f
    c.drawCircle(cx, cx, cx - 1f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }) // rim
    c.drawCircle(cx, cx, cx - 3f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF263238.toInt() })
    val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND; style = Paint.Style.STROKE
    }
    val r = cx * 0.48f
    c.drawLine(cx - r, cx - r, cx + r, cx + r, bar)
    c.drawLine(cx - r, cx + r, cx + r, cx - r, bar)
    return bmp
}

/** Speed-hump marker: white rim, amber warning field, dark bump-on-a-road glyph. Covers OSM
 *  traffic_calming bump/hump/table/cushion - the shapes a driver feels. */
private fun speedHumpBitmap(): Bitmap {
    val s = 44
    val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val cx = s / 2f
    c.drawCircle(cx, cx, cx - 1f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }) // rim
    c.drawCircle(cx, cx, cx - 3f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFB300.toInt() }) // amber
    val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF263238.toInt() }
    // Road line with a filled bump sitting on it.
    c.drawRect(cx - 12f, cx + 5f, cx + 12f, cx + 8f, glyph)
    c.drawArc(android.graphics.RectF(cx - 8f, cx - 5f, cx + 8f, cx + 11f), 180f, 180f, true, glyph)
    return bmp
}

/** ALPR / "Flock" surveillance-camera marker: a maroon rounded badge with a white CCTV-camera glyph,
 *  deliberately distinct from the POI dots and the traffic controls so a plate reader reads as a
 *  "watch out" pin, not a place. */
/** The facing cone for a direction-tagged camera: a translucent purple wedge fanning NORTH from
 *  the bitmap's bottom-center (the badge point); the layer rotates it by the OSM direction tag.
 *  Gradient so it reads as a field of view, not a solid arrow. SIZE MATTERS here: the first cut
 *  (64x56) barely peeked past the 46px badge and read as invisible on device (user 2026-07-21) -
 *  the beam must project several badge-lengths to register as a facing at browse zoom. */
private fun alprConeBitmap(): Bitmap {
    val w = 160; val h = 150
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val cx = w / 2f
    val apexY = h - 2f // the camera sits at the bottom edge (iconAnchor BOTTOM)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = android.graphics.LinearGradient(
            cx, apexY, cx, 0f,
            0x9B7B1FA2.toInt(), 0x057B1FA2, android.graphics.Shader.TileMode.CLAMP,
        )
    }
    val cone = Path().apply {
        moveTo(cx, apexY)
        lineTo(cx - w * 0.44f, 6f)
        // A shallow arc across the far edge reads as a beam, not a triangle.
        quadTo(cx, 26f, cx + w * 0.44f, 6f)
        close()
    }
    c.drawPath(cone, paint)
    // A thin brighter centerline gives the fan a readable axis even over busy imagery.
    val axis = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB37B1FA2.toInt(); strokeWidth = 3f; style = Paint.Style.STROKE
    }
    c.drawLine(cx, apexY, cx, 20f, axis)
    return bmp
}

internal fun alprCameraBitmap(): Bitmap {
    val s = 46
    val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    val maroon = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF7B1FA2.toInt() } // purple: distinct from red controls
    // Rounded-square badge (white rim + purple field).
    c.drawRoundRect(2f, 2f, s - 2f, s - 2f, 11f, 11f, white)
    c.drawRoundRect(4.5f, 4.5f, s - 4.5f, s - 4.5f, 9f, 9f, maroon)
    // A simple CCTV camera in white: body, lens, and a mount arm.
    val body = android.graphics.RectF(12f, 18f, 30f, 27f)
    c.drawRoundRect(body, 2f, 2f, white)
    c.drawCircle(31f, 22.5f, 4.2f, white) // lens housing at the front
    c.drawCircle(31f, 22.5f, 2.0f, maroon) // lens glass
    // Mount: a short arm up to the top rail.
    val arm = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); strokeWidth = 2.4f; style = Paint.Style.STROKE }
    c.drawLine(17f, 18f, 17f, 12f, arm)
    c.drawLine(12f, 12f, 24f, 12f, arm)
    return bmp
}

/** Fixed speed-camera badge: the ALPR badge's rounded square in enforcement AMBER, with a simple
 *  radar-box glyph (camera facing the road head-on) so the two camera layers read apart at a glance. */
internal fun speedCamBitmap(): Bitmap {
    val s = 46
    val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    val amber = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFEF6C00.toInt() }
    c.drawRoundRect(2f, 2f, s - 2f, s - 2f, 11f, 11f, white)
    c.drawRoundRect(4.5f, 4.5f, s - 4.5f, s - 4.5f, 9f, 9f, amber)
    // Head-on speed-camera glyph: a tall housing with a big round lens and a flash slit.
    val body = android.graphics.RectF(15f, 12f, 31f, 32f)
    c.drawRoundRect(body, 3f, 3f, white)
    c.drawCircle(23f, 20f, 4.6f, amber) // lens
    c.drawCircle(23f, 20f, 2.0f, white) // lens glass
    c.drawRect(18f, 26.5f, 28f, 29.5f, amber) // flash slit
    return bmp
}

/** Canonical GTFS stop badge: a small blue circle with a white bus glyph, the same marker
 *  language as the ALPR badge but round + transit-blue so it reads as a stop, not a POI. */
/** The badge a stop wears: "train" when a train calls there, else "metro" when a subway, tram or
 *  light rail does, else "bus". */
/** The stop badges' size by zoom; [sc] scales it for the car screen. A station is drawn larger
 *  than a bus stop, about the size of a place icon (issue #999: at a quarter larger it was still
 *  too small to find), and the same size as the basemap's stations below it. */
private fun transitStopSize(sc: Float): Expression {
    fun bySize(bus: Float, station: Float) = Expression.match(
        Expression.get("kind"), Expression.literal(bus * sc),
        Expression.stop("train", station * sc), Expression.stop("metro", station * sc),
    )
    return Expression.interpolate(
        Expression.linear(), Expression.zoom(),
        Expression.stop(15f, bySize(0.78f, 1.3f)),
        Expression.stop(17f, bySize(1.1f, 1.6f)),
        Expression.stop(19f, bySize(1.4f, 1.8f)),
    )
}

/** The basemap stations' size by zoom, meeting the stop layer's stations at z15. */
private fun osmStationSize(sc: Float): Expression = Expression.interpolate(
    Expression.linear(), Expression.zoom(),
    Expression.stop(13f, 1.1f * sc),
    Expression.stop(15f, 1.3f * sc),
    Expression.stop(17f, 1.6f * sc),
)

/** Which basemap stations are drawn: rail and subway stations (not their entrances or tram stops,
 *  which are as dense as bus stops), by the stop settings; none where [covered] by the stop layer. */
private fun osmStationsFilter(covered: Boolean): Expression {
    val subs = (if (app.vela.ui.TransitLayer.stopMetro.value) listOf("subway", "light_rail", "monorail") else emptyList()) +
        (if (app.vela.ui.TransitLayer.stopTrain.value) listOf("station", "halt") else emptyList())
    if (covered || !app.vela.ui.MapPoiPrefs.showTransit.value || subs.isEmpty()) return Expression.literal(false)
    return Expression.all(
        Expression.eq(Expression.get("class"), Expression.literal("railway")),
        Expression.any(*subs.map { Expression.eq(Expression.get("subclass"), Expression.literal(it)) }.toTypedArray()),
    )
}

/** A basemap station's name from z14, in the label language; the bare badge at z13. A name already
 *  in the reader's script is kept as it is: OSM's English name for a station is often the
 *  encyclopedia title ("Baker Street tube station") where the sign says "Baker Street". */
private fun osmStationTextField(): Expression {
    val label = placeLabelTextField(line = false)
    val name = if (!uiWantsLatinLabels()) label else Expression.switchCase(
        Expression.eq(Expression.get("name"), Expression.get("name:latin")), Expression.get("name"),
        label,
    )
    return Expression.step(Expression.zoom(), Expression.literal(""), Expression.stop(14f, name))
}

internal fun stopKind(modes: List<String>): String {
    val kinds = modes.mapNotNull { app.vela.core.data.transit.Transitous.kindOf(it) }
    return when {
        app.vela.core.data.transit.Transitous.Kind.TRAIN in kinds -> "train"
        app.vela.core.data.transit.Transitous.Kind.METRO in kinds -> "metro"
        else -> "bus"
    }
}

private fun transitStopBitmap(): Bitmap {
    val s = 40
    val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    val blue = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1A73E8.toInt() } // transit blue
    val cx = s / 2f
    c.drawCircle(cx, cx, cx - 1.5f, white) // rim
    c.drawCircle(cx, cx, cx - 3.5f, blue)
    // Bus glyph in white: body, windshield band, wheels.
    val body = android.graphics.RectF(12f, 11f, 28f, 26f)
    c.drawRoundRect(body, 3.5f, 3.5f, white)
    val band = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = blue.color }
    c.drawRect(14f, 15f, 26f, 20.5f, band) // window band
    c.drawCircle(15.5f, 27.5f, 2.2f, white) // wheels
    c.drawCircle(24.5f, 27.5f, 2.2f, white)
    return bmp
}

/** Bounds-fit padding in px: sides, top and bottom, each already including the UI inset. */
internal class FitPadding(val side: Int, val top: Int, val bottom: Int)

/**
 * Padding for a bounds fit that always leaves the map somewhere to draw. The route, transit
 * and cluster fits used a FIXED margin (140 or 160 px) on every side plus the card/sheet
 * insets. In raw pixels that margin is a quarter of a 240 px wide screen per side, so on a
 * 240x320 phone (issue #400) the two side margins alone exceeded the viewport, MapLibre
 * got a negative fit area and never zoomed out, and the route showed as a slice at whatever
 * zoom it settled on. Now the margin is capped at a sixth of the strip that is actually
 * visible between the top card and the bottom sheet, and when those two together leave
 * less than a fifth of the map the insets themselves are trimmed so at least that much
 * of the route is framed instead of nothing.
 */
internal fun fitPadding(map: MapLibreMap, topInsetPx: Int, bottomInsetPx: Int, wanted: Int): FitPadding =
    fitPadding(map.width.toInt(), map.height.toInt(), topInsetPx, bottomInsetPx, wanted)

internal fun fitPadding(mapW: Int, mapH: Int, topInsetPx: Int, bottomInsetPx: Int, wanted: Int): FitPadding {
    val w = mapW.coerceAtLeast(1)
    val h = mapH.coerceAtLeast(1)
    var top = topInsetPx.coerceAtLeast(0)
    var bottom = bottomInsetPx.coerceAtLeast(0)
    val minStrip = h / 5
    val strip = h - top - bottom
    if (strip < minStrip) {
        // Shrink both insets in proportion so the visible strip is a fifth of the map.
        val excess = minStrip - strip
        val total = (top + bottom).coerceAtLeast(1)
        top -= excess * top / total
        bottom -= excess * bottom / total
        if (h - top - bottom < minStrip) bottom = (h - top - minStrip).coerceAtLeast(0)
    }
    val visibleH = (h - top - bottom).coerceAtLeast(1)
    val side = minOf(wanted, w / 6, visibleH / 6).coerceAtLeast(4)
    return FitPadding(side, top + side, bottom + side)
}

/**
 * Padding (left, top, right, bottom) for a bounds fit beside a landscape side panel of [leftColPx]
 * (the route chooser, a place or the results list). The fit's own padding replaces the map's, so
 * the column has to be in it: centered on the whole map, a route's start sat under the panel. The
 * top card is in that column too, so the top inset is left out, and the right edge keeps clear of
 * the map buttons ([buttonsPx]). With no column it is [fitPadding] as before.
 */
internal fun fitPaddingBeside(
    mapW: Int, mapH: Int, leftColPx: Int, topInsetPx: Int, bottomInsetPx: Int, wanted: Int, buttonsPx: Int,
): IntArray {
    val left = leftColPx.coerceAtLeast(0)
    if (left <= 0) {
        val fp = fitPadding(mapW, mapH, topInsetPx, bottomInsetPx, wanted)
        return intArrayOf(fp.side, fp.top, fp.side, fp.bottom)
    }
    val visW = (mapW - left).coerceAtLeast(1)
    val fp = fitPadding(visW, mapH, 0, bottomInsetPx, wanted)
    val right = maxOf(fp.side, buttonsPx).coerceAtMost(visW / 3)
    return intArrayOf(left + fp.side, fp.top, right, fp.bottom)
}

/** The route's dark outline (2026-10-03, Google's: a navy edge round its route line, day and night,
 *  which is what keeps the line legible where it crosses other roads and passes under bridges).
 *  One outline layer sits under the whole route group per piece ([ROUTE_OUTLINE_SUFFIX]), so an
 *  outline never crosses a fill. */
private const val ROUTE_OUTLINE_SUFFIX = "-ol"
private const val ROUTE_OUTLINE_LIGHT = "#0e326a"
private const val ROUTE_OUTLINE_DARK = "#061a45"
/** Each side of the outline, dp. */
private const val ROUTE_OUTLINE_DP = 1.25
private fun routeOutlineWidth(f: Double = routeLineScale()): Expression = realWidthCurve(ROUTE_BASE_STOPS, ROUTE_REAL_M, ROUTE_CAP_DP, scale = f) { z ->
    -2.0 * ROUTE_OUTLINE_DP * ((z - 9.0) / 5.0).coerceIn(0.4, 1.0)
}
/** Transparent before [p] (the driven part), the outline color after it. */
private fun routeOutlineGradient(p: Float, dark: Boolean, soft: Float = 0f): Expression =
    if (p >= 1f) Expression.step(Expression.lineProgress(), Expression.color(android.graphics.Color.TRANSPARENT),
        Expression.stop(0.9999f, Expression.color(android.graphics.Color.TRANSPARENT)))
    else routeGradient(p, android.graphics.Color.parseColor(if (dark) ROUTE_OUTLINE_DARK else ROUTE_OUTLINE_LIGHT), emptyList(),
        android.graphics.Color.TRANSPARENT, soft = soft)

/** Sets [props] on a route piece and keeps its outline in step: visibility and opacity are copied,
 *  the gradient is [outline] (the fill's own gradient is not an outline's). */
private fun Style.routeSet(id: String, vararg props: org.maplibre.android.style.layers.PropertyValue<*>, outline: Expression? = null) {
    getLayer(id)?.setProperties(*props)
    val ol = getLayer(id + ROUTE_OUTLINE_SUFFIX) ?: return
    val copy = props.filter { it.name == "visibility" || it.name == "line-opacity" }.toMutableList()
    if (outline != null) copy += PropertyFactory.lineGradient(outline)
    if (copy.isNotEmpty()) ol.setProperties(*copy.toTypedArray())
}

/** Empties and hides the second copies of the route pieces (see ROUTE_CUT_SRC_B). */
private fun hideRouteCopiesB(style: Style) {
    for ((src, id) in arrayOf(
        ROUTE_CUT_SRC_B to ROUTE_CUT_LAYER_B, ROUTE_AHEAD_SRC_B to ROUTE_AHEAD_LAYER_B, ROUTE_TAIL_SRC_B to ROUTE_TAIL_LAYER_B,
    )) {
        style.getSourceAs<GeoJsonSource>(src)?.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
        style.routeSet(id, PropertyFactory.visibility(Property.NONE))
    }
}

/** The compass as a nav button: the column's black circle, a red needle to north, white to south. */
private fun navCompassBitmap(density: Float): Bitmap {
    val px = (56 * density).toInt()
    val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val c = Canvas(b)
    val r = px / 2f
    c.drawCircle(r, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF101214.toInt() })
    val half = px * 0.11f; val len = px * 0.27f
    fun tri(tipY: Float, col: Int) = c.drawPath(
        android.graphics.Path().apply { moveTo(r, tipY); lineTo(r - half, r); lineTo(r + half, r); close() },
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col },
    )
    tri(r - len, 0xFFEA4335.toInt()); tri(r + len, 0xFFFFFFFF.toInt())
    c.drawCircle(r, r, px * 0.035f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF101214.toInt() })
    return b
}

private const val WAZE_BUBBLE_SIZE = 80

/** Draws Waze's signature white-outlined circular speech bubble with a bottom-left pointer tail and drop shadow. */
private fun wazeSpeechBubbleCanvas(bgColor: Int, size: Int = WAZE_BUBBLE_SIZE, rim: Float = 4.2f): Triple<Bitmap, Canvas, Float> {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val cx = size * 0.52f
    val cy = size * 0.48f
    val r = size * 0.41f
    val tipX = cx - r * 0.94f
    val tipY = cy + r * 0.96f
    val tailPath = android.graphics.Path().apply {
        moveTo(cx - r * 0.28f, cy + r * 0.90f)
        lineTo(tipX, tipY)
        lineTo(cx - r * 0.90f, cy + r * 0.28f)
        close()
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    // Soft shadow under pin + tail
    paint.color = 0x42000000
    c.save()
    c.translate(0f, size * 0.03f)
    c.drawCircle(cx, cy, r, paint)
    c.drawPath(tailPath, paint)
    c.restore()
    // Crisp white border + pointer tail
    paint.color = 0xFFFFFFFF.toInt()
    c.drawCircle(cx, cy, r, paint)
    c.drawPath(tailPath, paint)
    // Vivid inner disc
    val rIn = r - rim
    paint.color = bgColor
    c.drawCircle(cx, cy, rIn, paint)
    return Triple(bmp, c, rIn)
}

/** Compact zoomed-out Waze pin dot (no illustration; optional horizontal bar for road closures). */
private fun wazeDotBitmap(bgColor: Int, withClosureBar: Boolean = false): Bitmap {
    val s = 44
    val (bmp, c, _) = wazeSpeechBubbleCanvas(bgColor, size = s, rim = 3.0f)
    if (withClosureBar) {
        val cx = s * 0.52f
        val cy = s * 0.48f
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        c.drawRoundRect(android.graphics.RectF(cx - 7.5f, cy - 2.0f, cx + 7.5f, cy + 2.0f), 1.5f, 1.5f, p)
    }
    return bmp
}

/** Wraps a Waze category badge with a small dark circular count pill at top-right when clustered. */
private fun wazeCountedBadgeBitmap(iconId: String, count: Int): Bitmap {
    val base = when (iconId) {
        WAZE_ACCIDENT_IMG -> accidentBadgeBitmap()
        WAZE_HAZARD_IMG -> hazardBadgeBitmap()
        WAZE_POTHOLE_IMG -> potholeBadgeBitmap()
        WAZE_CLOSURE_IMG -> closureBadgeBitmap()
        WAZE_JAM_IMG -> jamBadgeBitmap()
        SPEEDCAM_IMG -> speedCamBitmap()
        else -> policeBadgeBitmap()
    }
    val out = base.copy(Bitmap.Config.ARGB_8888, true)
    val c = Canvas(out)
    val label = if (count > 9) "9+" else count.toString()
    val pillCx = out.width - 14f
    val pillCy = 13f
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.color = 0xFFFFFFFF.toInt()
    c.drawCircle(pillCx, pillCy, 12f, p)
    p.color = 0xFF37474F.toInt()
    c.drawCircle(pillCx, pillCy, 10.2f, p)
    p.color = 0xFFFFFFFF.toInt()
    p.textAlign = Paint.Align.CENTER
    p.textSize = 13f
    p.typeface = android.graphics.Typeface.DEFAULT_BOLD
    val y = pillCy - (p.descent() + p.ascent()) * 0.5f
    c.drawText(label, pillCx, y, p)
    return out
}

/** Live Waze police report badge: Waze sky-blue speech-bubble pin with officer in peaked cap and sunglasses. */
internal fun policeBadgeBitmap(): Bitmap {
    val s = WAZE_BUBBLE_SIZE
    val (bmp, c, _) = wazeSpeechBubbleCanvas(0xFF2196F3.toInt(), s)
    val cx = s * 0.52f
    val cy = s * 0.48f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Dark navy uniform shoulders clipped lightly by inner disc contour
    paint.color = 0xFF0D326E.toInt()
    val uniformRect = android.graphics.RectF(cx - 21f, cy + 5f, cx + 21f, cy + 31f)
    c.drawArc(uniformRect, 180f, 180f, true, paint)

    // White collar & dark tie
    paint.color = 0xFFFFFFFF.toInt()
    val collarPath = android.graphics.Path().apply {
        moveTo(cx, cy + 11f)
        lineTo(cx - 4.5f, cy + 23f)
        lineTo(cx + 4.5f, cy + 23f)
        close()
    }
    c.drawPath(collarPath, paint)
    paint.color = 0xFF141414.toInt()
    val tiePath = android.graphics.Path().apply {
        moveTo(cx, cy + 14f)
        lineTo(cx - 2.2f, cy + 23f)
        lineTo(cx + 2.2f, cy + 23f)
        close()
    }
    c.drawPath(tiePath, paint)

    // Head & friendly smile
    paint.color = 0xFFFFDBAC.toInt()
    c.drawOval(android.graphics.RectF(cx - 13.5f, cy - 10.5f, cx + 13.5f, cy + 16.5f), paint)
    paint.color = 0xFFB4643C.toInt()
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 1.6f
    paint.strokeCap = Paint.Cap.ROUND
    c.drawArc(android.graphics.RectF(cx - 5.5f, cy + 6f, cx + 5.5f, cy + 12.5f), 20f, 140f, false, paint)

    // Aviator sunglasses
    paint.style = Paint.Style.FILL
    paint.color = 0xFF19191C.toInt()
    c.drawRoundRect(android.graphics.RectF(cx - 12.5f, cy - 3.5f, cx - 1.2f, cy + 5.5f), 3f, 3f, paint)
    c.drawRoundRect(android.graphics.RectF(cx + 1.2f, cy - 3.5f, cx + 12.5f, cy + 5.5f), 3f, 3f, paint)
    c.drawRect(android.graphics.RectF(cx - 2f, cy - 2.5f, cx + 2f, cy - 0.8f), paint)

    // Peaked police cap + gold shield
    paint.color = 0xFF0D326E.toInt()
    val hatPath = android.graphics.Path().apply {
        moveTo(cx - 18f, cy - 11.5f)
        lineTo(cx - 14f, cy - 21f)
        lineTo(cx, cy - 24.5f)
        lineTo(cx + 14f, cy - 21f)
        lineTo(cx + 18f, cy - 11.5f)
        close()
    }
    c.drawPath(hatPath, paint)
    paint.color = 0xFF081E4B.toInt()
    c.drawRoundRect(android.graphics.RectF(cx - 17f, cy - 13.5f, cx + 17f, cy - 7f), 2f, 2f, paint)
    paint.color = 0xFFFFD700.toInt()
    c.drawOval(android.graphics.RectF(cx - 2.5f, cy - 17.5f, cx + 2.5f, cy - 12.5f), paint)
    paint.color = 0xFF141416.toInt()
    c.drawArc(android.graphics.RectF(cx - 16f, cy - 10.5f, cx + 16f, cy - 0.5f), 0f, 180f, true, paint)

    return bmp
}

/** Accident badge: vivid coral-red speech-bubble pin with collision starburst. */
internal fun accidentBadgeBitmap(): Bitmap {
    val s = WAZE_BUBBLE_SIZE
    val (bmp, c, _) = wazeSpeechBubbleCanvas(0xFFFF5252.toInt(), s)
    val cx = s * 0.52f
    val cy = s * 0.48f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    paint.color = 0xFFFFFFFF.toInt()
    val burstPath = android.graphics.Path().apply {
        val points = 8
        val rOut = 16.5f
        val rInn = 8f
        for (i in 0 until points * 2) {
            val radius = if (i % 2 == 0) rOut else rInn
            val angle = i * Math.PI / points
            val x = (cx + radius * Math.cos(angle)).toFloat()
            val y = (cy + radius * Math.sin(angle)).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
    c.drawPath(burstPath, paint)

    paint.color = 0xFF212121.toInt()
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 2.8f
    c.drawLine(cx - 7f, cy, cx + 7f, cy, paint)
    c.drawLine(cx, cy - 7f, cx, cy + 7f, paint)

    return bmp
}

/** Hazard / Weather badge: golden-yellow Waze speech-bubble pin with dark warning triangle & exclamation. */
internal fun hazardBadgeBitmap(): Bitmap {
    val s = WAZE_BUBBLE_SIZE
    val (bmp, c, _) = wazeSpeechBubbleCanvas(0xFFFFC107.toInt(), s)
    val cx = s * 0.52f
    val cy = s * 0.48f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    val triPath = android.graphics.Path().apply {
        moveTo(cx, cy - 16f)
        lineTo(cx + 17f, cy + 13.5f)
        lineTo(cx - 17f, cy + 13.5f)
        close()
    }
    paint.color = 0xFFFFE082.toInt()
    c.drawPath(triPath, paint)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 3f
    paint.strokeJoin = Paint.Join.ROUND
    paint.color = 0xFF212121.toInt()
    c.drawPath(triPath, paint)

    paint.style = Paint.Style.FILL
    c.drawRoundRect(android.graphics.RectF(cx - 2.2f, cy - 6.5f, cx + 2.2f, cy + 4.5f), 2f, 2f, paint)
    c.drawCircle(cx, cy + 8.8f, 2.2f, paint)

    return bmp
}

/** Pothole badge: golden-yellow Waze speech-bubble pin with warning triangle above a dark road pothole. */
internal fun potholeBadgeBitmap(): Bitmap {
    val s = WAZE_BUBBLE_SIZE
    val (bmp, c, _) = wazeSpeechBubbleCanvas(0xFFFFC107.toInt(), s)
    val cx = s * 0.52f
    val cy = s * 0.48f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Dark oval pothole at base
    paint.color = 0xFF3E2723.toInt()
    c.drawOval(android.graphics.RectF(cx - 13f, cy + 7f, cx + 13f, cy + 16.5f), paint)

    // Warning triangle above the pothole (matches Waze's pothole pin)
    val triPath = android.graphics.Path().apply {
        moveTo(cx, cy - 17f)
        lineTo(cx + 15.5f, cy + 10.5f)
        lineTo(cx - 15.5f, cy + 10.5f)
        close()
    }
    paint.color = 0xFFFFE082.toInt()
    c.drawPath(triPath, paint)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 2.8f
    paint.strokeJoin = Paint.Join.ROUND
    paint.color = 0xFF212121.toInt()
    c.drawPath(triPath, paint)

    paint.style = Paint.Style.FILL
    c.drawRoundRect(android.graphics.RectF(cx - 2f, cy - 8f, cx + 2f, cy + 2f), 2f, 2f, paint)
    c.drawCircle(cx, cy + 6f, 2f, paint)

    return bmp
}

/** Road closure badge: coral-orange Waze speech-bubble pin with white road-closed barricade. */
internal fun closureBadgeBitmap(): Bitmap {
    val s = WAZE_BUBBLE_SIZE
    val (bmp, c, _) = wazeSpeechBubbleCanvas(0xFFF4511E.toInt(), s)
    val cx = s * 0.52f
    val cy = s * 0.48f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    // White barrier legs
    paint.color = 0xFFFFFFFF.toInt()
    paint.strokeWidth = 3.2f
    paint.strokeCap = Paint.Cap.ROUND
    c.drawLine(cx - 11f, cy + 3f, cx - 11f, cy + 14f, paint)
    c.drawLine(cx + 11f, cy + 3f, cx + 11f, cy + 14f, paint)

    // White barrier plank with crimson diagonal stripe
    c.drawRoundRect(android.graphics.RectF(cx - 16f, cy - 7f, cx + 16f, cy + 4f), 2.5f, 2.5f, paint)
    paint.color = 0xFFD84315.toInt()
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 3.2f
    c.drawLine(cx - 9f, cy - 6f, cx - 3f, cy + 3f, paint)
    c.drawLine(cx + 3f, cy - 6f, cx + 9f, cy + 3f, paint)

    return bmp
}

/** Traffic jam badge: coral-red Waze speech-bubble pin with queued cars silhouette. */
internal fun jamBadgeBitmap(): Bitmap {
    val s = WAZE_BUBBLE_SIZE
    val (bmp, c, _) = wazeSpeechBubbleCanvas(0xFFFF5252.toInt(), s)
    val cx = s * 0.52f
    val cy = s * 0.48f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    paint.color = 0xFFFFFFFF.toInt()
    c.drawRoundRect(android.graphics.RectF(cx - 7.5f, cy - 14f, cx + 7.5f, cy - 2f), 3f, 3f, paint)
    c.drawRoundRect(android.graphics.RectF(cx - 10.5f, cy + 1f, cx + 10.5f, cy + 15f), 3f, 3f, paint)

    paint.color = 0xFF212121.toInt()
    c.drawCircle(cx - 4f, cy - 8f, 1.5f, paint)
    c.drawCircle(cx + 4f, cy - 8f, 1.5f, paint)
    c.drawCircle(cx - 6f, cy + 8.5f, 2f, paint)
    c.drawCircle(cx + 6f, cy + 8.5f, 2f, paint)

    return bmp
}
