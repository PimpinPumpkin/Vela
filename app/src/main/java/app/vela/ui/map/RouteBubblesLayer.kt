package app.vela.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.graphics.PathParser
import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TollNote
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
import app.vela.ui.formatDistance
import app.vela.ui.formatDuration
import app.vela.ui.place.rememberRouteListExtras
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import kotlin.math.ceil

/** A route's travel time on the map while the picker is open: [index] is the route's place in the
 *  list, [at] a point on it where it runs apart from the others, [selected] draws it filled in the
 *  route color. Tapping one picks that route. */
data class RouteBubble(
    val index: Int,
    val at: LatLng,
    val label: String,
    val selected: Boolean,
    /** A second line under the time: the distance and how much longer while the list is open, else
     *  the toll note of a drive. */
    val sub: String? = null,
    /** The route the picker marked with the leaf (SPEC 4.9a). */
    val leaf: Boolean = false,
    /** A walk: a walking person stands before the time. */
    val walk: Boolean = false,
    /** Another route of the drive under way: Google's dark blue bubble, whose two lines ([label],
     *  [sub]) are written alike. */
    val drive: Boolean = false,
)

/** The picker's bubbles: each route's time, on the part of it that runs apart from the others. */
@Composable
internal fun rememberRouteBubbles(routes: List<Route>, active: Route?, mode: TravelMode, detailed: Boolean): List<RouteBubble> {
    val fuel = rememberRouteListExtras(routes, mode).fuel?.index
    val tolls = stringResource(R.string.route_may_have_tolls)
    val noTolls = stringResource(R.string.route_no_tolls)
    return remember(routes, active, mode, detailed, fuel, tolls) {
        val picked = routes.indexOf(active).coerceAtLeast(0)
        val points = RouteBubblePoints.of(routes.map { it.polyline }, picked)
        val fastest = routes.minOfOrNull { it.durationInTrafficSeconds ?: it.durationSeconds } ?: 0.0
        routes.mapIndexedNotNull { i, r ->
            val eta = r.durationInTrafficSeconds ?: r.durationSeconds
            RouteBubble(
                index = i,
                at = points[i] ?: return@mapIndexedNotNull null,
                label = formatDuration(eta),
                selected = i == picked,
                // With the list open the bubble says what the row says: the distance, and for a
                // slower route how much longer it is.
                sub = if (detailed) formatDistance(r.distanceMeters) + if (eta - fastest >= 60) "  +" + formatDuration(eta - fastest) else ""
                else if (mode != TravelMode.DRIVE) null
                else when (r.tolls) {
                    TollNote.MAY_HAVE_TOLLS -> tolls
                    TollNote.NO_TOLLS -> noTolls
                    null -> null
                },
                leaf = i == fuel,
                walk = mode == TravelMode.WALK,
            )
        }
    }
}

/** The part of the map the bubbles may use, in px from each edge: the cards over it. */
internal data class BubbleInsets(val left: Int, val top: Int, val right: Int, val bottom: Int)

/**
 * Draws the picker's [bubbles] on [style] (SPEC 4.8, Time bubbles). Each is one drawn image whose
 * tail hangs from the corner [fitRouteBubbles] chose, so it lies beside its line. They are placed
 * again when the camera comes to rest, never per frame.
 */
@Composable
internal fun RouteBubblesEffect(
    map: MapLibreMap?, style: Style?, bubbles: List<RouteBubble>,
    picked: List<LatLng>, others: List<Pair<Int, List<LatLng>>>, dark: Boolean, insets: BubbleInsets,
) {
    val context = LocalContext.current
    val place = rememberUpdatedState {
        val st = style
        // No picker open on a fresh style: add nothing, so the plain map is unchanged.
        if (st != null) runCatching {
            if (bubbles.isEmpty()) RouteBubblesLayer.clear(st, RouteBubblesLayer.PICKER)
            else RouteBubblesLayer.apply(context, map, st, bubbles, picked, others, dark, insets)
        }
        Unit
    }
    LaunchedEffect(map, style, bubbles, picked, others, dark, insets) { place.value() }
    DisposableEffect(map, bubbles.isEmpty()) {
        val m = map
        if (m == null || bubbles.isEmpty()) return@DisposableEffect onDispose { }
        val atRest = MapLibreMap.OnCameraIdleListener { place.value() }
        m.addOnCameraIdleListener(atRest)
        onDispose { runCatching { m.removeOnCameraIdleListener(atRest) } }
    }
}

internal object RouteBubblesLayer {
    const val SRC = "vela-route-bubble-src"
    const val LAYER = "vela-route-bubbles"
    private const val CORNER_PROP = "corner"
    private const val IMAGE_PROP = "img"
    private const val SIZE_PROP = "size"

    private const val BODY_DP = 28f
    private const val SUB_ROOM_DP = 14f
    private const val RADIUS_DP = 7f
    private const val TAIL_DP = 7f
    private const val PAD_DP = 10f
    private const val TEXT_DP = 16f
    private const val SUB_DP = 11f
    private const val LEAF_DP = 17f
    private const val LEAF_ROOM_DP = 20f
    private const val WALK_DP = 17f
    private const val WALK_ROOM_DP = 16f

    /** Free space kept to the edges and cards, and between two bubbles. */
    private const val MARGIN_DP = 12f
    private const val GAP_DP = 6f

    private const val IMAGES_KEPT = 24

    /** At most this many points of a line are looked at. */
    private const val LINE_POINTS = 120

    /** Material Symbols' leaf and walking person, 24 units wide. */
    private const val LEAF = "M17 8C8 10 5.9 16.17 3.82 21.34l1.89.66.95-2.3c.48.17.98.3 1.34.3C19 20 22 3 22 3c-1 2-8 2.25-13 3.25S2 11.5 2 13.5s1.75 3.75 1.75 3.75C7 8 17 8 17 8z"
    private const val WALKER = "M13.5 5.5c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zM9.8 8.9L7 23h2.1l1.8-8 2.1 2v6h2v-7.5l-2.1-2 .6-3C14.8 12 16.8 13 19 13v-2c-1.9 0-3.5-1-4.3-2.4l-1-1.6c-.4-.6-1-1-1.7-1-.3 0-.5.1-.8.1L6 8.3V13h2V9.6l1.8-.7"

    /** The images on [imagesOn], so a style swap starts again and old ones are let go. */
    private var imagesOn: Style? = null
    private val images = LinkedHashSet<String>()

    /** A bubble with its place; [size] makes up for the map drawing far symbols smaller. */
    class Placed(val bubble: RouteBubble, val face: Face, val at: LatLng, val corner: TailCorner, val size: Float = 1f)

    fun apply(
        context: Context, map: MapLibreMap?, style: Style, bubbles: List<RouteBubble>,
        picked: List<LatLng>, others: List<Pair<Int, List<LatLng>>>, dark: Boolean, insets: BubbleInsets,
    ) {
        val d = context.resources.displayMetrics.density
        val drawn = bubbles.map { it to Face(it, d) }
        val placed = place(map, drawn, picked, others, insets, d)
        draw(style, drawn.mapIndexed { i, (b, face) -> Placed(b, face, placed[i].first, placed[i].second) }, dark, PICKER)
    }

    /** Who drew what is on the layer: the picker or the drive. Each clears only its own. */
    const val PICKER = "picker"
    private var drawnBy: String? = null

    fun clear(style: Style, by: String) {
        if (drawnBy == by && style.getSource(SRC) != null) draw(style, emptyList(), false, by)
    }

    fun draw(style: Style, placed: List<Placed>, dark: Boolean, by: String) {
        drawnBy = by
        if (imagesOn !== style) { imagesOn = style; images.clear() }
        val used = LinkedHashSet<String>()
        val features = placed.map { p ->
            val b = p.bubble
            val at = p.at
            val corner = p.corner
            val id = "vela-rb-" + listOf(b.label, b.sub, b.selected, b.leaf, b.walk, b.drive, dark, corner.ordinal).hashCode()
            used += id
            if (id !in images || style.getImage(id) == null) style.addImage(id, p.face.draw(corner, dark))
            Feature.fromGeometry(Point.fromLngLat(at.lng, at.lat)).apply {
                addStringProperty(IMAGE_PROP, id)
                addStringProperty(CORNER_PROP, corner.name)
                if (p.size != 1f) addNumberProperty(SIZE_PROP, p.size)
                addNumberProperty("order", if (b.selected) 1 else 0)
                addNumberProperty(ALT_INDEX_PROP, b.index)
            }
        }
        if (style.getSource(SRC) == null) {
            style.addSource(GeoJsonSource(SRC))
            style.addLayer(layer()) // on top: a bubble never hides under a place icon
        }
        style.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(FeatureCollection.fromFeatures(features))
        images += used
        // Old ones go late: the map may still be drawing the last set.
        val old = images.filter { it !in used }
        old.take((images.size - IMAGES_KEPT).coerceAtLeast(0)).forEach { images -= it; runCatching { style.removeImage(it) } }
    }

    private fun layer() = SymbolLayer(LAYER, SRC).withProperties(
        PropertyFactory.iconImage(Expression.get(IMAGE_PROP)),
        PropertyFactory.iconSize(Expression.coalesce(Expression.get(SIZE_PROP), Expression.literal(1f))),
        PropertyFactory.iconAnchor(
            Expression.match(
                Expression.get(CORNER_PROP), Expression.literal(Property.ICON_ANCHOR_BOTTOM_RIGHT),
                Expression.stop(TailCorner.BOTTOM_LEFT.name, Property.ICON_ANCHOR_BOTTOM_LEFT),
                Expression.stop(TailCorner.TOP_RIGHT.name, Property.ICON_ANCHOR_TOP_RIGHT),
                Expression.stop(TailCorner.TOP_LEFT.name, Property.ICON_ANCHOR_TOP_LEFT),
            ),
        ),
        PropertyFactory.iconAllowOverlap(true),
        PropertyFactory.iconIgnorePlacement(false),
        PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
        PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
        PropertyFactory.symbolSortKey(Expression.get("order")), // the picked route's draws over the rest
    )

    /** Where each bubble stands and its tail's corner. With the map or a line missing it stays on
     *  its own point; the next call, a moment later, has them. */
    private fun place(
        map: MapLibreMap?, drawn: List<Pair<RouteBubble, Face>>, picked: List<LatLng>, others: List<Pair<Int, List<LatLng>>>, insets: BubbleInsets, d: Float,
    ): List<Pair<LatLng, TailCorner>> {
        val asked = drawn.map { (b, _) ->
            // Beside the line on the side away from the middle of the bubbles; the picked one over it.
            val left = b.at.lng > drawn.sumOf { it.first.at.lng } / drawn.size
            b.at to when {
                b.selected -> if (left) TailCorner.BOTTOM_RIGHT else TailCorner.BOTTOM_LEFT
                left -> TailCorner.TOP_LEFT
                else -> TailCorner.TOP_RIGHT
            }
        }
        if (map == null || map.width <= 0f || map.height <= 0f) return asked
        val m = MARGIN_DP * d
        val visible = PxBox(insets.left + m, insets.top + m, map.width - insets.right - m, map.height - insets.bottom - m)
        if (visible.right <= visible.left || visible.bottom <= visible.top) return asked
        val projection = map.projection
        fun px(p: LatLng): Px = projection.toScreenLocation(org.maplibre.android.geometry.LatLng(p.lat, p.lng)).let { Px(it.x, it.y) }
        val lines = drawn.map { (b, _) ->
            val line = if (b.selected) picked else others.firstOrNull { it.first == b.index }?.second.orEmpty()
            if (line.size < 2) return asked
            val stride = ((line.size + LINE_POINTS - 1) / LINE_POINTS).coerceAtLeast(1)
            line.filterIndexed { k, _ -> k % stride == 0 || k == line.lastIndex }
        }
        val asks = drawn.mapIndexed { i, (b, face) ->
            val near = lines[i].indices.minByOrNull { b.at.distanceTo(lines[i][it]) } ?: 0
            BubbleAsk(lines[i].map(::px), near, asked[i].second, face.w.toFloat(), face.h.toFloat())
        }
        // The trip's two ends stay in sight: the start's dot, and the pin above the end.
        val blocked = listOfNotNull(
            picked.firstOrNull()?.let(::px)?.let { PxBox(it.x - 20 * d, it.y - 20 * d, it.x + 20 * d, it.y + 20 * d) },
            picked.lastOrNull()?.let(::px)?.let { PxBox(it.x - 22 * d, it.y - 52 * d, it.x + 22 * d, it.y + 16 * d) },
        )
        return fitRouteBubbles(asks, visible, blocked, drawn.indexOfFirst { it.first.selected }, GAP_DP * d)
            .mapIndexed { i, f -> lines[i][f.at] to f.corner }
    }

    /** One bubble's words, measured once for its size and drawn for the corner it gets. */
    internal class Face(private val b: RouteBubble, private val d: Float, driveFont: Typeface? = null) {
        private val bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        private val time = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = if (b.drive) driveFont ?: Typeface.DEFAULT else bold
            textSize = (if (b.drive) DRIVE_TEXT_DP else TEXT_DP) * d
            if (b.drive) fontVariationSettings = "'wght' 500"
        }
        private val second = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textSize = SUB_DP * d }
        private val before = if (b.walk) WALK_ROOM_DP * d else 0f
        private val first = before + time.measureText(b.label) + if (b.leaf) LEAF_ROOM_DP * d else 0f
        private val tail = (if (b.drive) DRIVE_TAIL_DP else TAIL_DP) * d
        private val pad = (if (!b.drive) PAD_DP else if (b.sub == null) DRIVE_PAD_DP else DRIVE_PAD_TWO_DP) * d
        private val body = if (b.drive) (DRIVE_BODY_DP + if (b.sub != null) DRIVE_LINE_DP else 0f) * d
        else (BODY_DP + if (b.sub != null) SUB_ROOM_DP else 0f) * d
        val w = ceil(tail + maxOf(first, b.sub?.let((if (b.drive) time else second)::measureText) ?: 0f) + 2 * pad).toInt()
        val h = ceil(tail + body).toInt()

        fun draw(corner: TailCorner, dark: Boolean): Bitmap {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val o = if (b.drive) DRIVE_EDGE_DP * d / 2f else d / 2f
            val r = (if (!b.drive) RADIUS_DP else if (b.sub == null) DRIVE_RADIUS_ONE_DP else DRIVE_RADIUS_DP) * d
            // Drawn with the tail at the bottom right, then mirrored to its corner; the words are not.
            val shape = Path().apply { addRoundRect(RectF(o, o, w - tail - o, h - tail - o), r, r, Path.Direction.CW) }
            shape.op(
                Path().apply {
                    moveTo(w - o, h - o)
                    lineTo(w - tail - 15 * d, h - tail - 2 * d)
                    lineTo(w - tail - 2 * d, h - tail - 14 * d)
                    close()
                },
                Path.Op.UNION,
            )
            shape.transform(Matrix().apply { setScale(if (corner.left) -1f else 1f, if (corner.top) -1f else 1f, w / 2f, h / 2f) })
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (b.drive) (if (dark) DRIVE_DARK else DRIVE_LIGHT) else if (b.selected) PICKED else WHITE
            }
            c.drawPath(shape, fill)
            if (b.drive || !b.selected && !dark) c.drawPath(
                shape,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeJoin = Paint.Join.ROUND
                    strokeWidth = if (b.drive) DRIVE_EDGE_DP * d else d
                    color = if (!b.drive) EDGE else if (dark) DRIVE_DARK_EDGE else DRIVE_LIGHT_EDGE
                },
            )
            val ink = if (b.drive) (if (dark) WHITE else DRIVE_LIGHT_INK) else if (b.selected) WHITE else INK
            time.color = ink
            second.color = if (b.selected) PICKED_SUB else SUB
            val x = (if (corner.left) tail else 0f) + pad
            val top = if (corner.top) tail else 0f
            val timeY = top + if (b.sub == null) body / 2f else if (b.drive) (body - DRIVE_LINE_DP * d) / 2f else body * 0.36f
            fun figure(path: String, size: Float, at: Float, tint: Int) {
                val k = size * d / 24f
                val p = PathParser.createPathFromPathData(path) ?: return
                p.transform(Matrix().apply { setScale(k, k); postTranslate(at, timeY - size * d / 2f) })
                c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint })
            }
            if (b.walk) figure(WALKER, WALK_DP, x - 5.5f * WALK_DP * d / 24f, ink)
            c.drawText(b.label, x + before, timeY - (time.ascent() + time.descent()) / 2f, time)
            if (b.leaf) figure(LEAF, LEAF_DP, x + before + time.measureText(b.label) + 3f * d, if (b.selected) WHITE else LEAF_GREEN)
            b.sub?.let {
                if (b.drive) c.drawText(it, x, timeY + DRIVE_LINE_DP * d - (time.ascent() + time.descent()) / 2f, time)
                else c.drawText(it, x, top + body * 0.74f - (second.ascent() + second.descent()) / 2f, second)
            }
            return bmp
        }
    }

    private const val PICKED = 0xFF1A73E8.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val EDGE = 0xFFDADCE0.toInt()
    private const val INK = 0xFF202124.toInt()
    private const val PICKED_SUB = 0xFFD3E3FD.toInt()
    private const val SUB = 0xFF5F6368.toInt()
    private const val LEAF_GREEN = 0xFF188038.toInt()

    /** Google Maps 26.44's bubble of another route in a drive. */
    private const val DRIVE_TEXT_DP = 14.5f
    private const val DRIVE_BODY_DP = 38.5f
    private const val DRIVE_LINE_DP = 18f
    private const val DRIVE_PAD_DP = 11.2f
    private const val DRIVE_PAD_TWO_DP = 12.4f
    private const val DRIVE_TAIL_DP = 6.5f
    private const val DRIVE_RADIUS_DP = 13f
    private const val DRIVE_RADIUS_ONE_DP = 15f
    private const val DRIVE_EDGE_DP = 2.85f
    private const val DRIVE_DARK = 0xFF375C99.toInt()
    private const val DRIVE_DARK_EDGE = 0xFFACD8F7.toInt()
    private const val DRIVE_LIGHT = 0xFFC7D9FF.toInt()
    private const val DRIVE_LIGHT_EDGE = WHITE
    private const val DRIVE_LIGHT_INK = 0xFF070068.toInt()
}
