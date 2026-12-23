package app.vela.ui.map

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import app.vela.R
import app.vela.core.model.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import kotlin.math.atan2
import kotlin.math.min

/** The open place and its sheet (SPEC 6.3, Edge pin), handed to the edge pin by a child of MapScreen ([MapFloaters]): neither MapScreen nor the map function has room. */
internal object OpenPlaceEdge {
    /** The place whose pin is on the map, null when there is none or something else has the screen. */
    val place = mutableStateOf<LatLng?>(null)
    val sheet = mutableStateOf<SheetEdge?>(null)
}

/** Pure geometry of the edge pin: the visible map area and the clamp onto its edge. */
internal object EdgePinMath {
    /** Top of the visible area below the status bar: the search bar and its chips, which is
     *  also where the layers button starts (`MapScreen`). */
    const val TOP_PORTRAIT_DP = 128f
    const val TOP_LANDSCAPE_DP = 74f

    /** The right column (the 42 dp layers button 14 dp in from the edge) plus a gap. */
    const val RIGHT_DP = 64f

    /** Gap kept from the left edge, the side panel and the bottom of the screen. */
    const val SIDE_GAP_DP = 8f
    const val BOTTOM_GAP_DP = 16f

    /** Above a low sheet: the locate button (56 dp, 74 dp above the sheet's top) plus a gap. */
    const val ABOVE_SHEET_CHROME_DP = 82f

    /** Gap above a sheet with nothing riding on it. */
    const val ABOVE_SHEET_GAP_DP = 8f

    /**
     * The visible part of the map in MapView px, written to [out] as left, top, right, bottom.
     * [mapX]/[mapY] place the MapView in the window; [sheetTop] is the place sheet's top edge in
     * window px (0 = unmeasured); [sideInset] is the landscape side panel's width. Returns false
     * when there is no usable area (the sheet is unmeasured or covers the map).
     */
    fun visibleArea(
        mapW: Float, mapH: Float, mapX: Float, mapY: Float,
        statusTop: Float, density: Float, landscape: Boolean, sideInset: Float,
        sheetTop: Float, chromeAboveSheet: Boolean, out: FloatArray,
    ): Boolean {
        val l = maxOf(0f, sideInset - mapX) + SIDE_GAP_DP * density
        val t = statusTop - mapY + (if (landscape) TOP_LANDSCAPE_DP else TOP_PORTRAIT_DP) * density
        val r = mapW - RIGHT_DP * density
        val b = when {
            // Landscape: the sheet is the left side panel, the whole height is map.
            landscape -> mapH - BOTTOM_GAP_DP * density
            // Not measured yet: treated as covered, so nothing flashes on the first frame.
            sheetTop <= 0f -> return false
            else -> minOf(mapH, sheetTop - mapY) -
                (if (chromeAboveSheet) ABOVE_SHEET_CHROME_DP else ABOVE_SHEET_GAP_DP) * density
        }
        out[0] = l; out[1] = t; out[2] = r; out[3] = b
        return r > l && b > t
    }

    /** The open place's own teardrop: 37 dp from its tip up to the top of the head, 26 dp wide. */
    const val REAL_PIN_HEIGHT_DP = 37f
    const val REAL_PIN_HALF_WIDTH_DP = 13f

    /**
     * True while the place's own teardrop is still drawn somewhere on screen, so the edge pin must
     * not appear beside it (the area above keeps 82 dp clear for
     * the locate button, and a place standing in that strip, or in the right column, or half under
     * the sheet, is outside the AREA yet plainly visible). The tip is at ([px], [py]); the pin
     * counts as drawn while any of its head clears the sheet ([coverBottom], the sheet's top edge
     * in MapView px, or the map's height when no sheet covers it) and it is not above [t] or past
     * the left edge [l] / the map's width [mapW]. The edge pin keeps its own, smaller area to sit in.
     */
    fun realPinDrawn(px: Float, py: Float, l: Float, t: Float, mapW: Float, coverBottom: Float, density: Float): Boolean {
        if (!px.isFinite() || !py.isFinite()) return false
        val half = REAL_PIN_HALF_WIDTH_DP * density
        return px >= l - half && px <= mapW + half && py >= t && py - REAL_PIN_HEIGHT_DP * density < coverBottom
    }

    /**
     * Where the pin goes for a place projected at ([px], [py]) when the visible area is
     * [l]..[r] x [t]..[b] and the pin reaches [extent] px from its center: on the line from the
     * area's center toward the place, clamped inside the area shrunk by [extent]. Writes x, y and
     * the pointer angle in degrees (screen axes: 0 = right, 90 = down) to [out]. Returns false,
     * leaving [out] alone, when no pin should show: the place is inside the visible area, the
     * projection failed, or the area is too small to hold the pin.
     */
    fun clamp(px: Float, py: Float, l: Float, t: Float, r: Float, b: Float, extent: Float, out: FloatArray): Boolean {
        if (!px.isFinite() || !py.isFinite()) return false
        if (px in l..r && py in t..b) return false
        val il = l + extent
        val itop = t + extent
        val ir = r - extent
        val ib = b - extent
        if (ir <= il || ib <= itop) return false
        val cx = (l + r) / 2f
        val cy = (t + b) / 2f
        val dx = px - cx
        val dy = py - cy
        // Scale the center-to-place vector down until it touches the shrunk rectangle; the
        // smaller of the two axis limits is the side the line leaves through.
        val sx = if (dx > 0f) (ir - cx) / dx else if (dx < 0f) (il - cx) / dx else Float.POSITIVE_INFINITY
        val sy = if (dy > 0f) (ib - cy) / dy else if (dy < 0f) (itop - cy) / dy else Float.POSITIVE_INFINITY
        val s = min(min(sx, sy), 1f)
        out[0] = cx + dx * s
        out[1] = cy + dy * s
        out[2] = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        return true
    }
}

/**
 * The red pin held at the edge of the visible map while the open place is off it: a
 * coral disc in a slate ring, a short pointer aimed at the place, and the place glyph upright in
 * the middle. A plain View inside the MapView so a camera frame only moves it (translation, no
 * layout, no allocation); the pointer turn redraws the small view.
 */
private class EdgePinView(context: Context) : View(context) {
    private val d = context.resources.displayMetrics.density
    val sizePx = (EDGE_PIN_SIZE_DP * d).toInt()
    val extentPx = (EDGE_PIN_RING_R_DP + EDGE_PIN_TAIL_DP) * d
    var dark = true
        set(v) { if (field != v) { field = v; invalidate() } }
    private var angle = -90f
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * d
    }
    // The pointer's hairline: 1 dp wider on each side than the pointer's own rounding stroke, so it
    // shows around the pointer (the light map's white pointer needs it to read at all).
    private val tailEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE
        strokeWidth = 4.5f * d
        strokeJoin = Paint.Join.ROUND
    }
    private val tailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 2.5f * d // rounds the tip
        style = Paint.Style.FILL_AND_STROKE
    }
    private val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = EDGE_PIN_RED }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // The pointer, built pointing RIGHT from the center; onDraw turns the canvas to the place.
    private val tail = Path().apply {
        val r = EDGE_PIN_RING_R_DP * d
        val halfBase = 4.6f * d
        moveTo(r - 3f * d, -halfBase)
        lineTo(r + EDGE_PIN_TAIL_DP * d - 1.6f * d, 0f)
        lineTo(r - 3f * d, halfBase)
        close()
    }

    // The place glyph: a small teardrop pin with a hole, 9 x 12.5 dp, upright.
    private val glyph = Path().apply {
        val hr = 4.4f * d
        val hy = -2.2f * d
        addCircle(0f, hy, hr, Path.Direction.CW)
        val tip = Path().apply {
            moveTo(-hr * 0.83f, hy + hr * 0.55f)
            lineTo(0f, 6.2f * d)
            lineTo(hr * 0.83f, hy + hr * 0.55f)
            close()
        }
        op(tip, Path.Op.UNION)
    }

    init {
        isClickable = true
        isFocusable = false
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    /** Moves the pin's center to ([x], [y]) in MapView px with its pointer at [deg]. */
    fun place(x: Float, y: Float, deg: Float) {
        translationX = x - sizePx / 2f
        translationY = y - sizePx / 2f
        if (kotlin.math.abs(deg - angle) > 0.5f) {
            angle = deg
            invalidate()
        }
        if (visibility != VISIBLE) visibility = VISIBLE
    }

    fun hide() {
        if (visibility != GONE) visibility = GONE
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val ring = if (dark) EDGE_PIN_RING_DARK else EDGE_PIN_RING_LIGHT
        val edge = if (dark) EDGE_PIN_EDGE_DARK else EDGE_PIN_EDGE_LIGHT
        ringPaint.color = ring
        tailPaint.color = ring
        edgePaint.color = edge
        tailEdgePaint.color = edge
        glyphPaint.color = if (dark) EDGE_PIN_GLYPH_DARK else EDGE_PIN_GLYPH_LIGHT
        canvas.save()
        canvas.translate(cx, cy)
        val r = EDGE_PIN_RING_R_DP * d
        // Hairline first, then the pointer over it and the ring over the pointer's root, so ring
        // and pointer read as one slate piece with no seam between them.
        canvas.drawCircle(0f, 0f, r + 0.5f * d, edgePaint)
        canvas.save()
        canvas.rotate(angle)
        canvas.drawPath(tail, tailEdgePaint)
        canvas.drawPath(tail, tailPaint)
        canvas.restore()
        canvas.drawCircle(0f, 0f, r, ringPaint)
        canvas.drawCircle(0f, 0f, EDGE_PIN_RED_R_DP * d, redPaint)
        canvas.drawPath(glyph, glyphPaint)
        canvas.drawCircle(0f, -2.2f * d, 1.7f * d, redPaint)
        canvas.restore()
    }
}

/**
 * The return-to-place pin: while [place] is set and projects outside the visible map (below the
 * search bar and chips, left of the right-hand buttons, above the place sheet), the red pin sits
 * on that area's edge on the line toward the place, pointer aimed at it. Follows every camera
 * frame; a tap calls [onTap] with the place. [place] null (no open place, navigation, a route, a
 * picker) hides it.
 */
@Composable
internal fun EdgePinOverlay(
    map: MapLibreMap?,
    mapView: MapView,
    place: LatLng?,
    dark: Boolean,
    sideInsetPx: Int,
    flying: () -> Boolean,
    onTap: (LatLng) -> Unit,
) {
    val density = LocalDensity.current
    val statusTop = WindowInsets.statusBars.getTop(density)
    val config = LocalConfiguration.current
    val landscape = config.screenWidthDp > config.screenHeightDp
    val tap = rememberUpdatedState(onTap)
    val pin = remember(mapView) { Tracker(EdgePinView(mapView.context)) }
    DisposableEffect(mapView) {
        val v = pin.view
        mapView.addView(v, FrameLayout.LayoutParams(v.sizePx, v.sizePx))
        v.setOnClickListener { pin.place?.let { tap.value(it) } }
        val relayout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> pin.update() }
        mapView.addOnLayoutChangeListener(relayout)
        onDispose {
            mapView.removeOnLayoutChangeListener(relayout)
            mapView.removeView(v)
        }
    }
    DisposableEffect(map) {
        val m = map ?: return@DisposableEffect onDispose {}
        pin.map = m
        val moved = MapLibreMap.OnCameraMoveListener { pin.update() }
        val idle = MapLibreMap.OnCameraIdleListener { pin.update() }
        m.addOnCameraMoveListener(moved)
        m.addOnCameraIdleListener(idle)
        pin.update()
        onDispose {
            m.removeOnCameraMoveListener(moved)
            m.removeOnCameraIdleListener(idle)
            pin.map = null
        }
    }
    // The sheet's drag moves the area without a camera move.
    LaunchedEffect(pin) {
        snapshotFlow { OpenPlaceEdge.sheet.value?.let { it.top.value to it.below55.value } }.collect { pin.update() }
    }
    // Plain fields, read by the per-frame update; written after every composition.
    SideEffect {
        pin.view.dark = dark
        pin.view.contentDescription = place?.let { mapView.context.getString(R.string.edge_pin_back) }
        pin.place = place
        pin.statusTop = statusTop.toFloat()
        pin.landscape = landscape
        pin.sideInset = sideInsetPx.toFloat()
        pin.flying = flying
        pin.update()
    }
}

/** The per-frame state of [EdgePinOverlay], all preallocated: a camera frame allocates nothing. */
private class Tracker(val view: EdgePinView) {
    var map: MapLibreMap? = null
    var place: LatLng? = null
    var statusTop = 0f
    var landscape = false
    var sideInset = 0f
    var flying: () -> Boolean = { false }
    private val coords = DoubleArray(2)
    private val screen = DoubleArray(2)
    private val loc = IntArray(2)
    private val area = FloatArray(4)
    private val at = FloatArray(3)

    fun update() {
        val m = map
        val p = place
        // Not during a programmatic flight (opening a place far away, the pin's own tap): the
        // place crosses the edge on the way in and the pin would flash; camera idle re-checks.
        if (m == null || p == null || view.parent == null || flying()) { view.hide(); return }
        val mv = view.parent as View
        if (mv.width == 0 || mv.height == 0) { view.hide(); return }
        mv.getLocationInWindow(loc)
        val d = mv.resources.displayMetrics.density
        val edge = OpenPlaceEdge.sheet.value?.takeIf { it.shown.value }
        val sheetTop = edge?.top?.value?.toFloat() ?: 0f
        val ok = EdgePinMath.visibleArea(
            mv.width.toFloat(), mv.height.toFloat(), loc[0].toFloat(), loc[1].toFloat(),
            statusTop, d, landscape, sideInset,
            sheetTop, edge?.below55?.value == true, area,
        )
        if (!ok) { view.hide(); return }
        coords[0] = p.lat
        coords[1] = p.lng
        try {
            m.projection.toScreenLocations(coords, screen)
        } catch (e: RuntimeException) {
            view.hide()
            return
        }
        // The place's own pin still shows (in the strip kept clear for the buttons, beside the right column, or with its
        // head above the sheet): one marker only.
        val coverBottom = if (landscape) mv.height.toFloat() else minOf(mv.height.toFloat(), sheetTop - loc[1])
        if (EdgePinMath.realPinDrawn(screen[0].toFloat(), screen[1].toFloat(), area[0], area[1], mv.width.toFloat(), coverBottom, d)) {
            view.hide()
            return
        }
        if (EdgePinMath.clamp(screen[0].toFloat(), screen[1].toFloat(), area[0], area[1], area[2], area[3], view.extentPx, at)) {
            view.place(at[0], at[1], at[2])
        } else {
            view.hide()
        }
    }
}

// On the dark map: a coral disc in a slate ring with a dark hairline, a slate pointer, a near-black pin glyph.
private const val EDGE_PIN_RING_R_DP = 19.5f
private const val EDGE_PIN_RED_R_DP = 16f
private const val EDGE_PIN_TAIL_DP = 10.5f
private const val EDGE_PIN_SIZE_DP = 64f
private const val EDGE_PIN_RED = 0xFFE35142.toInt()
private const val EDGE_PIN_RING_DARK = 0xFF5A6372.toInt()
private const val EDGE_PIN_EDGE_DARK = 0xFF172736.toInt()
private const val EDGE_PIN_GLYPH_DARK = 0xFF1A181D.toInt()
// On the light map: a white ring with a gray hairline and a deep red glyph.
private const val EDGE_PIN_RING_LIGHT = 0xFFFFFFFF.toInt()
private const val EDGE_PIN_EDGE_LIGHT = 0xFF9AA0A6.toInt()
private const val EDGE_PIN_GLYPH_LIGHT = 0xFFA50E0E.toInt()

/** A tap on the pin goes back to the place at this zoom at least. */
internal const val EDGE_PIN_BACK_ZOOM = 15.0
