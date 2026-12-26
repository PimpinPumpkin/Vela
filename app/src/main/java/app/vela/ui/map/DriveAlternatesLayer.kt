package app.vela.ui.map

import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.nav.LiveAlternates
import app.vela.ui.AppVisibility
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlin.math.abs

/** The other routes of the drive under way, mirrored from the session by the nav controller, with
 *  the line being driven. A holder and not parameters: MapScreen is at its size limit. */
internal object DriveAlternates {
    class Shown(val driven: List<LatLng>, val others: List<LiveAlternates.Other>, val onFoot: Boolean)

    val shown = mutableStateOf<Shown?>(null)

    /** Take the one at this index. Set by the view model. */
    @Volatile var take: ((Int) -> Unit)? = null
}

/** The lines of a drive's other routes for the map's alternates layer. */
@Composable
internal fun driveAlternateLines(): List<Pair<Int, List<LatLng>>> {
    val shown = DriveAlternates.shown.value
    return androidx.compose.runtime.remember(shown) { shown?.others.orEmpty().mapIndexed { i, o -> i to o.route.polyline } }
}

/**
 * The bubbles of the other routes during a drive, "3 min slower" or "2 min faster", each on its own
 * line a short way past the split (SPEC 4.6, Other routes), and on foot their dotted lines, which
 * the drive's line layer does not draw. The follow camera never rests, so they are placed on a clock
 * of their own: every [LOOK_MS], [LOOK_MOVING_MS] while the camera turns or travels. The map is
 * written only when something changes. A tap is the map's own (`handleTap`).
 */
@Composable
@androidx.annotation.DoNotInline // the map's own function is over the size Android compiles: R8 would put this into it
internal fun DriveAlternatesEffect(map: MapLibreMap?, style: Style?, driving: Boolean, car: LatLng?, dark: Boolean, obstacles: (MapLibreMap, Float) -> List<PxBox>) {
    val context = LocalContext.current
    val shown = DriveAlternates.shown.value.takeIf { driving && !app.vela.ui.PipMode.active.value && it != null && it.others.isNotEmpty() }
    val carNow by rememberUpdatedState(car)
    val taken by rememberUpdatedState(obstacles)
    LaunchedEffect(map, style, shown, dark) {
        val m = map ?: return@LaunchedEffect
        val st = style ?: return@LaunchedEffect
        runCatching { walkLines(st, shown?.takeIf { it.onFoot }) }
        if (shown == null) {
            runCatching { RouteBubblesLayer.clear(st, SEATS) }
            return@LaunchedEffect
        }
        val d = context.resources.displayMetrics.density
        // Where each may stand: geometry of two fixed lines, worked out once.
        val places = withContext(Dispatchers.Default) {
            val labeled = ArrayList<List<LatLng>>()
            shown.others.map { o ->
                val line = o.route.polyline
                val fork = LiveAlternates.forkOf(shown.driven, line)
                val at = LiveAlternates.bubblePoints(shown.driven, line, fork, labeled)
                labeled += line
                at to (fork?.let { LiveAlternates.side(shown.driven, line, it) } ?: 0)
            }
        }
        val bubbles = shown.others.mapIndexed { i, o -> RouteBubble(i, places[i].first.firstOrNull() ?: o.route.polyline.first(), otherText(context, o.moreS), selected = false) }
        val faces = bubbles.map { RouteBubblesLayer.Face(it, d) }
        val states = Array(bubbles.size) { DriveBubbleState(shown = false, goneAtMs = Long.MIN_VALUE / 2) }
        val fits = arrayOfNulls<BubbleFit>(bubbles.size)
        var last: CameraPosition? = null
        var lastMs = 0L
        var first = true
        while (true) {
            AppVisibility.foreground.first { it }
            val cam = m.cameraPosition
            val nowMs = android.os.SystemClock.uptimeMillis()
            val settled = last?.let { cameraSettled(it.zoom, cam.zoom, it.bearing, cam.bearing, nowMs - lastMs) } ?: true
            val moving = last?.let { moved(it, cam) } ?: true
            last = cam
            lastMs = nowMs
            if (m.width > 0f && m.height > 0f) runCatching {
                val visible = PxBox(EDGE_DP * d, TOP_DP * d, m.width - EDGE_DP * d, m.height - BOTTOM_DP * d)
                val boxes = taken(m, d).toMutableList()
                boxes += PxBox(0f, m.height - SPEED_TOP_DP * d, SPEED_RIGHT_DP * d, m.height.toFloat())
                boxes += PxBox(m.width - BUTTONS_DP * d, m.height - BUTTONS_TOP_DP * d, m.width.toFloat(), m.height.toFloat())
                fun px(p: LatLng): Px = m.projection.toScreenLocation(org.maplibre.android.geometry.LatLng(p.lat, p.lng)).let { Px(it.x, it.y) }
                carNow?.let(::px)?.let { boxes += PxBox(it.x - CAR_DP * d, it.y - CAR_DP * d, it.x + CAR_DP * d, it.y + CAR_DP * d) }
                var changed = first
                for (i in bubbles.indices) {
                    val (points, side) = places[i]
                    if (points.isEmpty()) continue
                    // Above the split, over the side it leaves by.
                    val corner = if (side < 0) TailCorner.BOTTOM_LEFT else TailCorner.BOTTOM_RIGHT
                    val fit = seatDriveBubble(points.map(::px), corner, faces[i].w.toFloat(), faces[i].h.toFloat(), visible, boxes, GAP_DP * d, fits[i])
                    val was = states[i]
                    val next = was.next(fit != null && (was.shown || settled), fit != null && fit != fits[i], nowMs)
                    if (next.shown != was.shown || next.shown && fit != fits[i]) changed = true
                    states[i] = next
                    if (next.shown && fit != null) {
                        fits[i] = fit
                        boxes += fit.corner.box(px(points[fit.at]), faces[i].w.toFloat(), faces[i].h.toFloat())
                    } else if (fit != null && !was.shown) fits[i] = fit
                }
                if (changed) {
                    first = false
                    RouteBubblesLayer.draw(
                        st, bubbles.indices.filter { states[it].shown && fits[it] != null }
                            .map { i -> RouteBubblesLayer.Placed(bubbles[i], faces[i], places[i].first[fits[i]!!.at], fits[i]!!.corner) },
                        dark, SEATS,
                    )
                }
            }
            delay(if (moving) LOOK_MOVING_MS else LOOK_MS)
        }
    }
}

/** "3 min slower", "2 min faster", or that it takes about the same. Whole minutes, cut and not
 *  rounded, so a steady minute and a half does not flicker between one and two. */
internal fun otherMinutes(moreS: Double): Int = (abs(moreS) / 60.0).toInt()

private fun otherText(context: android.content.Context, moreS: Double): String = when (val min = otherMinutes(moreS)) {
    0 -> context.getString(R.string.exp_chooser_alts_same)
    else -> context.getString(if (moreS < 0) R.string.route_other_faster else R.string.route_other_slower, min)
}

private fun moved(a: CameraPosition, b: CameraPosition): Boolean {
    val ta = a.target
    val tb = b.target
    val far = if (ta == null || tb == null) 0.0 else ta.distanceTo(tb)
    return far > 2.0 || abs(b.zoom - a.zoom) > 0.02 || abs(b.tilt - a.tilt) > 0.02 || abs((b.bearing - a.bearing + 540.0) % 360.0 - 180.0) > 0.5
}

/** A walk's other ways as gray dots under its own blue ones. */
private fun walkLines(style: Style, shown: DriveAlternates.Shown?) {
    if (style.getSource(WALK_SRC) == null) {
        if (shown == null) return
        style.addSource(GeoJsonSource(WALK_SRC))
        style.place(
            LineLayer(WALK_LAYER, WALK_SRC).withProperties(
                PropertyFactory.lineColor("#80868B"),
                PropertyFactory.lineWidth(7f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineDasharray(arrayOf(0f, 2f)),
            ),
            MapLayerOrder.alternates(StyleStack(style)),
        )
    }
    style.getSourceAs<GeoJsonSource>(WALK_SRC)?.setGeoJson(
        FeatureCollection.fromFeatures(
            shown?.others.orEmpty().mapIndexed { i, o ->
                Feature.fromGeometry(LineString.fromLngLats(o.route.polyline.map { Point.fromLngLat(it.lng, it.lat) })).apply { addNumberProperty(ALT_INDEX_PROP, i) }
            },
        ),
    )
}

/** Whether a tap in [box] is on another route of the drive under way, which it then takes. */
internal fun tapDriveAlternate(map: MapLibreMap, box: RectF): Boolean {
    if (DriveAlternates.shown.value?.others.isNullOrEmpty()) return false
    val layers = listOf(RouteBubblesLayer.LAYER, MapLayerOrder.ALT_ROUTE, WALK_LAYER).filter { map.style?.getLayer(it) != null }
    val hit = map.queryRenderedFeatures(box, *layers.toTypedArray()).firstOrNull { it.hasProperty(ALT_INDEX_PROP) } ?: return false
    DriveAlternates.take?.invoke(hit.getNumberProperty(ALT_INDEX_PROP).toInt())
    return true
}

private const val WALK_SRC = "vela-walk-alternates-src"
private const val WALK_LAYER = MapLayerOrder.WALK_ALTERNATES
private const val SEATS = "drive"

private const val LOOK_MS = 1_000L
private const val LOOK_MOVING_MS = 250L

/** What the drive screen covers, in dp: the turn card and its strip, the bottom bar, the speed box
 *  low on the left and the buttons on the right. */
private const val TOP_DP = 196f
private const val BOTTOM_DP = 104f
private const val EDGE_DP = 20f
private const val SPEED_TOP_DP = 184f
private const val SPEED_RIGHT_DP = 114f
private const val BUTTONS_DP = 88f
private const val BUTTONS_TOP_DP = 488f

/** Half the arrow with its halo, and the space kept to anything else. */
private const val CAR_DP = 40f
private const val GAP_DP = 6f
