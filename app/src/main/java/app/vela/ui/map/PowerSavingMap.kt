package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import app.vela.core.model.LatLng
import app.vela.core.nav.RouteProjection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory

/**
 * The map under the power saving screen ([app.vela.ui.PowerSaving]): black, every road filled at its real width in one gray, the route,
 * the next turn's bubble and arrow, and the car. Everything else is hidden. It is a style of its own (the style key carries it), so
 * leaving the screen loads the normal one again.
 */
internal object PowerSavingMap {
    /** The style that is loaded, or being built, is the power saving one: the images and colors registered with it are drawn for it. */
    @Volatile var style = false

    const val ROUTE = "#DBDBDB"
    private const val ROAD = "#303030"
    /** The road already driven, while "Road behind you" is on. */
    val DRIVEN: Int = 0xFF707070.toInt()
    const val ROUTE_EDGE = "#525252"
    const val ARROW_EDGE = "#808080"
    const val BUBBLE = 0xFF474747.toInt()
    const val BUBBLE_EDGE = 0xFFFFFFFF.toInt()

    // Measured on Google's screen, on a 720 px wide phone at 1.75 px a dp. They are the same at every zoom and speed.
    /** The route stripe, and its gray edge on each side, dp. */
    const val ROUTE_DP = 14.0
    const val ROUTE_EDGE_DP = 1.7
    /** The turn arrow on the route is as wide as the stripe, edge and all, with a narrower white in it; its head's icon size. */
    const val ARROW_WHITE_DP = 11.5
    const val ARROW_HEAD = 2.2
    /** The arrow's length on the ground before and after the corner, meters: the same at every distance, as Google's. The head
     *  reaches about 5 m past the asked length, so on the screen these measure about 16 m before the corner and 20 after it. */
    const val ARROW_BEFORE_M = 16.0
    const val ARROW_AFTER_M = 15.0
    /** The tilt the drive asks for away from a turn, degrees. */
    const val TILT = 55.0
    /** Google's car and its disc are this much of their size while the camera looks down at a turn. */
    const val CAR_AT_TURN = 0.905f

    /** The size of the car and its disc at [tilt] degrees, both ways alike: full from [TILT], [CAR_AT_TURN] at the turn's tilt. */
    fun carScale(tilt: Float): Float =
        1f - (1f - CAR_AT_TURN) * ((TILT - tilt) / (TILT - NavFraming.TURN_TILT)).toFloat().coerceIn(0f, 1f)

    /** The widest name the bubble writes, dp, and the room it leaves to the screen's edge. */
    const val BUBBLE_MAX_DP = 180f
    const val BUBBLE_GAP_DP = 4f
    /** The part of the map the bubble stays in, of its height: under the turn card and over the car and the figures. */
    const val BUBBLE_TOP = 0.22f
    const val BUBBLE_BOTTOM = 0.76f
    /** A name this short is written whole ("Russell Blvd"), even where the bubble then meets the screen's edge. */
    private const val WHOLE_NAME = 12
    /** Camera top padding as a fraction of the height, in portrait: the arrow sits 78 percent down, lower than on the map. */
    const val PAD = 0.554

    /** Between two steps of the drive's loop: the map draws no more often. */
    const val TICK_MS = 60L
    /** The same while the car stands: nothing moves, so nothing is drawn. */
    const val STOPPED_TICK_MS = 1000L

    /** The base map's road fills, and the twin layers their one-way pieces are drawn on ([ONEWAY_TWIN]). */
    val ROADS = Regex("^(road|bridge|tunnel)_(motorway|motorway_link|service_track|link|minor|street|secondary_tertiary|trunk_primary)($ONEWAY_TWIN)?$")

    /** What stays besides [ROADS]: the route pieces with their outlines, the car, the turn's bubble and arrow, the main streets' names,
     *  and the posted limits' layers, which are read and not seen. */
    fun keeps(id: String): Boolean = id == "background" || id == "highway-name-major" || id == "vela-me" || id == "vela-me-arrow" ||
        id in ROUTE_IDS || id.removeSuffix("-ol") in ROUTE_IDS || id == MapLayerOrder.NAV_TURN || id == MapLayerOrder.NAV_TURN_CARD ||
        id.startsWith("vela-turn-arrows") || id.startsWith("vela-ms-") || ROADS.matches(id)

    private val ROUTE_IDS = MapLayerOrder.ROUTE_PIECES.toSet()

    /** Widths on the ground, meters. */
    fun roadWidthM(kind: String, oneway: Boolean = false, alley: Boolean = false): Double {
        val k = if (kind == "street") "minor" else kind
        return when (k) {
            "minor" -> 11.5
            "service_track" -> if (alley) 5.0 else 2.7
            "secondary_tertiary" -> if (oneway) RoadWidths.ONEWAY_WIDTH_M.getValue(k) else 14.5
            else -> (if (oneway) RoadWidths.ONEWAY_WIDTH_M[k] else null) ?: RoadWidths.WIDTH_M.getValue(k)
        }
    }

    /** The width on the ground the road layer [id] draws, meters: of its two-way pieces and of its one-way ones. A one-way twin holds
     *  only one-way pieces, and the layer it was split from ([split]) only the others. Null for a layer that is no road fill. */
    fun layerWidthsM(id: String, split: Boolean, alley: Boolean = false): Pair<Double, Double>? {
        val m = ROADS.matchEntire(id) ?: return null
        val kind = m.groupValues[2]
        val two = roadWidthM(kind, alley = alley)
        val one = roadWidthM(kind, oneway = true, alley = alley)
        return when {
            m.groupValues[3].isNotEmpty() -> one to one
            split -> two to two
            else -> two to one
        }
    }

    /** [name] as the bubble writes it in [room] px: whole, or a long one cut short with an ellipsis, as Google's does. */
    fun fitName(name: String, room: Float, width: (String) -> Float): String {
        if (width(name) <= room || name.length <= WHOLE_NAME) return name
        var n = name.length - 1
        while (n > WHOLE_NAME - 1 && width(name.take(n).trimEnd() + "\u2026") > room) n--
        return name.take(n).trimEnd() + "\u2026"
    }

    /** The point of [line] nearest [at], [at] itself where the line is away from it. */
    fun onLine(line: List<LatLng>, at: LatLng): LatLng {
        if (line.size < 2) return at
        val cum = RouteProjection.cumulative(line)
        val m = RouteProjection.alongMeters(line, cum, at, ON_LINE_M) ?: return at
        return RouteProjection.pointAt(line, cum, m)
    }
    private const val ON_LINE_M = 25.0

    /** [meters] on the ground in dp at [zoom] and [latDeg]. */
    fun groundDp(meters: Double, zoom: Double, latDeg: Double): Double =
        meters * Math.pow(2.0, zoom) / (78271.517 * Math.cos(Math.toRadians(latDeg.coerceIn(-80.0, 80.0))))

    /** Turns the loaded [style] into the power saving one. A width doubles with each zoom level, so two stops carry it. */
    fun apply(style: Style, latDeg: Double) {
        // Colors by zoom and for a drive (another painter of the Vela look) know their style by this ground layer, and repaint a
        // drive after this has run: navy land and blue streets. Without the layer they leave the black map alone.
        style.removeLayer("vela-far-ground")
        style.getLayer("background")?.setProperties(PropertyFactory.backgroundColor("#000000"))
        val oneway = Expression.neq(Expression.coalesce(Expression.get("oneway"), Expression.literal(0)), Expression.literal(0))
        for (l in style.layers) {
            val split = style.getLayer(l.id + ONEWAY_TWIN) != null
            val (two, one) = layerWidthsM(l.id, split) ?: continue
            val service = ROADS.matchEntire(l.id)?.groupValues?.get(2) == "service_track"
            fun widthAt(zoom: Double): Expression {
                fun dp(meters: Double) = Expression.literal(groundDp(meters, zoom, latDeg).toFloat())
                return when {
                    service -> Expression.match(Expression.get("service"), dp(two), Expression.stop("alley", dp(layerWidthsM(l.id, split, alley = true)!!.first)))
                    one == two -> dp(two)
                    else -> Expression.switchCase(oneway, dp(one), dp(two))
                }
            }
            runCatching {
                l.setProperties(
                    PropertyFactory.lineColor(ROAD),
                    PropertyFactory.lineWidth(
                        Expression.interpolate(Expression.exponential(2f), Expression.zoom(), Expression.stop(10f, widthAt(10.0)), Expression.stop(20f, widthAt(20.0))),
                    ),
                    PropertyFactory.lineOpacity(1f),
                    PropertyFactory.lineGapWidth(0f),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                )
            }
        }
        hideRest(style)
    }

    /** Hides what the screen does not draw. It never shows a layer: the route pieces and the car keep their own rules. */
    fun hideRest(style: Style) {
        for (l in style.layers) {
            if (!keeps(l.id) && l.visibility.value != Property.NONE) l.setProperties(PropertyFactory.visibility(Property.NONE))
        }
    }

    /** The car: a light arrow on a near-black disc, whatever icon is chosen for the normal view. */
    fun puck(scale: Float = app.vela.ui.PuckStyle.scale() * android.content.res.Resources.getSystem().displayMetrics.density / 1.75f): Bitmap {
        val size = (202 * scale).toInt()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.scale(size / 176f, size / 176f)
        canvas.drawCircle(88f, 88f, 64f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(204, 23, 23, 23) })
        val arrow = Path().apply { moveTo(88f, 46.5f); lineTo(115.6f, 117f); lineTo(88f, 105.2f); lineTo(60.4f, 117f); close() }
        canvas.drawPath(
            arrow,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE3E3E3.toInt(); style = Paint.Style.FILL_AND_STROKE; strokeWidth = 2.8f; strokeJoin = Paint.Join.ROUND },
        )
        return bmp
    }
}

/** Keeps the black map black: other effects keyed on the same style load run after it and can show a layer again, so the first passes
 *  come quickly. */
@Composable
internal fun PowerSavingMapEffect(on: Boolean, style: Style?) {
    LaunchedEffect(on, style) {
        if (!on || style == null) return@LaunchedEffect
        var pass = 0
        while (true) {
            runCatching { if (PowerSavingMap.style) PowerSavingMap.hideRest(style) }
            kotlinx.coroutines.delay(if (pass++ < 4) 250L else 2_000L)
        }
    }
}
