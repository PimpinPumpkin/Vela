package app.vela.ui.map

import android.content.Context
import android.graphics.Canvas as NCanvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.geojson.Feature
import org.maplibre.geojson.MultiPolygon
import org.maplibre.geojson.Polygon
import kotlinx.coroutines.flow.first
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The scan that opens the 3D drive view (SPEC 4.7c): Settings > Navigation "3D intro animation", on by default (key `nav_scan_intro`).
 */
object ScanIntroPref {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    /** Older phones than Android 9 keep the plain ring. */
    fun plays(): Boolean = on.value && android.os.Build.VERSION.SDK_INT >= 28

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "nav_scan_intro"
}

// Timeline, ms from the switch, 4.5 s in all: the city dims and the engine's buildings fade out
// over SCAN_DIM_MS while the visible buildings are read; one ring leaves the car at
// SCAN_RING_START_MS and reaches the top of the screen at SCAN_RING_END_MS (ease-out, so it slows
// near the edge); each building rises over SCAN_RISE_MS as the ring reaches it; the lit city holds;
// from SCAN_FILL_MS the engine's buildings fade back in under the fading holograms. A tap skips.
internal const val SCAN_TOTAL_MS = 4500L
internal const val SCAN_DIM_MS = 400L
internal const val SCAN_RING_START_MS = 350L
internal const val SCAN_RING_END_MS = 3000L
internal const val SCAN_RING_FADE_MS = 450L
internal const val SCAN_RISE_MS = 900L
internal const val SCAN_FILL_MS = 3800L
internal const val SCAN_FILL_FADE_MS = 700L
/** The engine's buildings fade to [SCAN_GHOST_OPACITY] over this, under the veil. */
private const val SCAN_HIDE_FADE_MS = 200L
/** Not 0: a fill-extrusion at opacity 0 is not rendered, and the building read needs it rendered. */
private const val SCAN_GHOST_OPACITY = 0.004f
/** The rest of the city (past the holograms) comes in as a faint cyan ghost from here, for the hold. */
private const val SCAN_CITY_MS = 2800L
private const val SCAN_CITY_FADE_MS = 600L
private const val SCAN_CITY_NIGHT = "#36D8F2"
private const val SCAN_CITY_DAY = "#12B2D4"
private const val SCAN_CITY_NIGHT_A = 0.26f
private const val SCAN_CITY_DAY_A = 0.32f
/** When the visible buildings are read (a synchronous query, 30 to 100 ms of the UI thread on an Android 9
 *  phone): each read adds what the tiles drawn by then hold, and once more mid-ring on a moving drive
 *  for the buildings ahead. */
private val SCAN_READ_AT_MS = longArrayOf(180L, 580L, 1040L)
private const val SCAN_READ_MOVING_MS = 1520L
/** The ring's ease-out on screen: 1-(1-u)^SCAN_RING_EASE of the way from the car to the top edge. */
internal const val SCAN_RING_EASE = 1.7f
/** How many of the nearest visible buildings rise. */
internal const val SCAN_MAX_BLD = 1000
/** Footprint corners kept per building (collinear ones dropped first). */
internal const val SCAN_MAX_CORNERS = 96

/**
 * The scan intro drawn over the map when the 3D drive view is switched on (SPEC 4.7c): the city
 * dims, one ring of light leaves the car across the ground, each visible building's footprint
 * lights as the ring reaches it and a see-through cyan hologram grows up from it with a bright
 * scan line on the rising top edge, the lit city holds, then the engine's own buildings fade back
 * in exactly where the holograms stand. A tap skips to the end.
 *
 * Everything is drawn on the GROUND in 3D: each frame the map's ground-to-screen homography is
 * fitted from four `fromScreenLocation` points and the camera's vertical axis is recovered from it
 * (pinhole camera, principal point = the camera target on screen), so the ring is a circle in
 * meters on the road and every hologram stands on its real footprint at its real `render_height`,
 * matching the engine's extrusion. The engine's buildings sit at an invisible opacity meanwhile
 * (a constant paint value with a transition; not 0, so they stay queryable), never a filter, a
 * source or a data-driven paint change, which would re-tile.
 *
 * Drawn with plain android.graphics paths, lines and gradients, which Android 9 draws in hardware too.
 *
 * [trigger] is [app.vela.ui.DriveView3d.switchedAt]; [active] is whether the 3D view is on;
 * [carShown] is whether the car (the follow puck overlay) is on screen.
 */
@Composable
internal fun ScanIntro(
    modifier: Modifier,
    trigger: Long,
    active: Boolean,
    map: MapLibreMap?,
    style: Style?,
    puckX: MutableFloatState,
    puckY: MutableFloatState,
    dark: Boolean,
    carShown: androidx.compose.runtime.State<Boolean>,
) {
    var running by remember { mutableStateOf(false) }
    val clock = remember { mutableFloatStateOf(0f) } // ms since the start
    val skip = remember { booleanArrayOf(false) }
    // The last switch a run started for: a switch that lands before the style is ready starts
    // when it arrives (a drive that opens with the view armed), and a style reload after a run
    // never replays it.
    var startedFor by remember { mutableLongStateOf(0L) }
    val activeNow = rememberUpdatedState(active)
    val darkNow = rememberUpdatedState(dark)
    val density = LocalDensity.current.density
    val scene = remember { ScanScene() }
    // The viewport size, tracked even while idle so the building read can use it.
    val vp = remember { FloatArray(2) }
    LaunchedEffect(trigger, active, style) {
        if (trigger == 0L || trigger == startedFor || !active || !ScanIntroPref.plays() || map == null || style == null) return@LaunchedEffect
        // A drive that opens with the view armed switches it on in the route preview, before the car
        // is drawn: the scan would run unseen behind the preview with no ground point. Wait
        // for the car, so it plays when the drive starts.
        if (!carShown.value) androidx.compose.runtime.snapshotFlow { carShown.value }.first { it }
        startedFor = trigger
        skip[0] = false
        withFrameNanos { } // the 3D view's own effects have written their values by now
        val holo = HoloPaint(style, darkNow.value)
        scene.reset(darkNow.value, density, holo.shown)
        val t0 = System.nanoTime()
        var filled = false
        var ghosted = false
        var reads = 0
        var readMoving = false
        clock.floatValue = 0f
        running = true
        holo.start()
        try {
            while (true) {
                val now = withFrameNanos { it }
                val ms = (now - t0) / 1_000_000L
                if (skip[0] || ms >= SCAN_TOTAL_MS || !activeNow.value) break
                // The ground point under the car, then the visible buildings: read until some come
                // back, and once more mid-ring when driving (the view has moved on by then).
                if (reads < SCAN_READ_AT_MS.size && ms >= SCAN_READ_AT_MS[reads]) {
                    if (!scene.hasOrigin) scene.setOrigin(map, puckX.floatValue, puckY.floatValue)
                    if (scene.geoOn && scene.hasOrigin) scene.read(map, vp[0], vp[1])
                    reads++
                }
                if (!readMoving && ms >= SCAN_READ_MOVING_MS && scene.geoOn && scene.movedM(map) > 12.0) {
                    scene.read(map, vp[0], vp[1])
                    readMoving = true
                }
                if (!ghosted && ms >= SCAN_CITY_MS) { holo.ghost(); ghosted = true }
                if (!filled && ms >= SCAN_FILL_MS) { holo.fill(SCAN_FILL_FADE_MS); filled = true }
                clock.floatValue = ms.toFloat()
            }
        } finally {
            running = false
            holo.end(on = activeNow.value)
        }
    }
    Box(modifier.onSizeChanged { vp[0] = it.width.toFloat(); vp[1] = it.height.toFloat() }) {
        if (!running || map == null) return@Box
        // The clock is read in the draw block below, not here: a tick then only invalidates the
        // Canvas' draw, with no recomposition of this subtree and no new draw lambda per frame.
        // A tap anywhere skips to the end; the gesture is the scan's, the map never sees it.
        Box(Modifier.matchParentSize().pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false).consume()
                skip[0] = true
                do {
                    val e = awaitPointerEvent()
                    e.changes.forEach { it.consume() }
                } while (e.changes.any { it.pressed })
            }
        }) {
            Canvas(Modifier.matchParentSize()) {
                val ms = clock.floatValue
                // A failure in the drawing must never take the app down: it stops drawing (logged once).
                drawIntoCanvas { c ->
                    if (!scene.failed) runCatching { scene.draw(c.nativeCanvas, size.width, size.height, puckX.floatValue, puckY.floatValue, ms, map) }
                        .onFailure { scene.failed = true; android.util.Log.w("VelaScan", "draw failed", it) }
                }
            }
        }
    }
}

/** The building paint the scan borrows: the 3D view's opacity and color are read back after the
 *  switch wrote them and put back exactly, so the end state is the plain 3D view. Constant
 *  values with transitions only (GPU, no re-tiling): hidden (and tinted, unseen) at the start, a
 *  cyan ghost of the whole city for the hold, the real buildings back across the fill. */
private class HoloPaint(style: Style, private val dark: Boolean) {
    private val b3d = runCatching { style.getLayer("building-3d") as? FillExtrusionLayer }.getOrNull()
    private val opacity: PropertyValue<Float>? = b3d?.let { runCatching { it.fillExtrusionOpacity }.getOrNull() }
    private val rawColor: PropertyValue<String>? = b3d?.let { runCatching { it.fillExtrusionColor }.getOrNull() }
    private val color: PropertyValue<String>? = rawColor?.takeUnless { isScanCyan(it) }
        ?: PropertyFactory.fillExtrusionColor(if (dark) "#26344A" else "#E6E2DC")
    private val opacityT: TransitionOptions? = b3d?.let { runCatching { it.fillExtrusionOpacityTransition }.getOrNull() }
    private val colorT: TransitionOptions? = b3d?.let { runCatching { it.fillExtrusionColorTransition }.getOrNull() }
    /** The engine's buildings are on screen (not over satellite pictures): the holograms stand in for them. */
    val shown = runCatching {
        b3d != null && b3d.visibility.value == "visible" && opacity?.isValue == true && (opacity.value ?: 0f) > 0f
    }.getOrDefault(false)
    private val tint = shown && rawColor?.isValue == true
    private val tintColor = if (dark) SCAN_CITY_NIGHT else SCAN_CITY_DAY
    private var tinted = false

    fun start() = runCatching {
        if (!shown) return@runCatching
        b3d?.fillExtrusionOpacityTransition = TransitionOptions(SCAN_HIDE_FADE_MS, 0)
        b3d?.setProperties(PropertyFactory.fillExtrusionOpacity(SCAN_GHOST_OPACITY))
        if (tint) {
            b3d?.fillExtrusionColorTransition = TransitionOptions(0, 0)
            b3d?.setProperties(PropertyFactory.fillExtrusionColor(tintColor))
            tinted = true
        }
    }

    /** The whole city as a faint cyan ghost behind the holograms, for the hold. */
    fun ghost() = runCatching {
        if (!tint) return@runCatching
        b3d?.fillExtrusionOpacityTransition = TransitionOptions(SCAN_CITY_FADE_MS, 0)
        b3d?.setProperties(PropertyFactory.fillExtrusionOpacity(if (dark) SCAN_CITY_NIGHT_A else SCAN_CITY_DAY_A))
    }

    /** The engine's buildings back to their own color and opacity over [fadeMs], under the fading holograms. */
    fun fill(fadeMs: Long) = runCatching {
        if (!shown) return@runCatching
        b3d?.fillExtrusionOpacityTransition = TransitionOptions(fadeMs, 0)
        if (tint) b3d?.fillExtrusionColorTransition = TransitionOptions(fadeMs, 0)
        b3d?.setProperties(opacity!!)
        if (tint) b3d?.setProperties(color!!)
    }

    /** The exact values back. A skip lands here before the fill: the values snap (transition 0).
     *  Turned off mid-scan, the 3D view's own effect owns the opacity and puts its own color back; the
     *  color is restored only while it is still the scan's tint, so neither overwrites the other. */
    fun end(on: Boolean) = runCatching {
        if (shown && on && b3d?.fillExtrusionOpacity?.value != opacity!!.value) {
            b3d?.fillExtrusionOpacityTransition = TransitionOptions(0, 0)
            b3d?.setProperties(opacity)
        }
        if ((on && tinted || isScanCyan(b3d?.fillExtrusionColor)) && color != null) {
            b3d?.fillExtrusionColorTransition = TransitionOptions(0, 0)
            b3d?.setProperties(color)
        }
        tinted = false
        // The transitions back to what they were, after the values are set (a set reads the
        // transition in force at the time of the set).
        opacityT?.let { b3d?.fillExtrusionOpacityTransition = it }
        colorT?.let { b3d?.fillExtrusionColorTransition = it }
    }
}

internal fun isScanCyan(pv: PropertyValue<String>?): Boolean {
    if (pv == null) return false
    val ci = runCatching { pv.colorInt }.getOrNull()
    if (ci != null) {
        val rgb = ci and 0xFFFFFF
        if (rgb == 0x36D8F2 || rgb == 0x12B2D4) return true
    }
    return isScanCyan(pv.value)
}

internal fun isScanCyan(colorValue: String?): Boolean {
    val s = colorValue?.replace("\\s".toRegex(), "")?.lowercase() ?: return false
    return s == SCAN_CITY_NIGHT.lowercase() || s == SCAN_CITY_DAY.lowercase() ||
        s.startsWith("rgba(54,216,242") || s.startsWith("rgba(18,178,212") ||
        s.startsWith("rgb(54,216,242") || s.startsWith("rgb(18,178,212")
}

/** One visible building's hologram: its footprint in local meters, base and top heights, the nearest
 *  corner's distance from where the ring left, and when its rise started (ms, -1 = not yet). */
internal class HoloBld(val n: Int, val xs: DoubleArray, val ys: DoubleArray, val base: Float, val top: Float, val dist: Double) {
    var startMs = -1f
    val gp = FloatArray(2 * n)
    val tp = FloatArray(2 * n)
    val key = run {
        var k = n.toLong()
        for (i in 0 until n) k = k * 31 + (xs[i] * 2).toLong() * 7 + (ys[i] * 2).toLong()
        k
    }
}

/** The colors of one theme. Day keeps the map readable through a light veil and draws every bright
 *  line over a dark halo, so the cyan reads on the pale city. */
internal class ScanLook(dark: Boolean) {
    val veil = if (dark) 0xFF030B18.toInt() else 0xFF06223A.toInt()
    val veilA = if (dark) 0.50f else 0.30f
    val band = if (dark) 0xFF3FE3F5.toInt() else 0xFF00B6DA.toInt()
    val bandPeak = if (dark) 0.34f else 0.46f
    val core = if (dark) 0xFFEFFFFF.toInt() else 0xFFFFFFFF.toInt()
    val halo = 0xFF04253B.toInt()
    val haloA = if (dark) 0f else 0.42f
    val grid = if (dark) 0xFF63ECF8.toInt() else 0xFF0090B8.toInt()
    val gridA = if (dark) 0.42f else 0.50f
    val volTop = if (dark) 0xFF40E2F6.toInt() else 0xFF0AA9CF.toInt()
    val volTopA = if (dark) 0.42f else 0.46f
    val volBaseA = if (dark) 0.14f else 0.18f
    val edge = if (dark) 0xFF84F3FF.toInt() else 0xFF00CBEF.toInt()
    val edgeA = if (dark) 0.85f else 0.95f
    val stripeA = if (dark) 0.30f else 0.34f
}

/**
 * The drawing: the veil, the ring on the ground with a scan grid inside its band, and the
 * holograms in true 3D, all projected through [GroundCam] each frame (so they stay on the ground
 * while the camera moves).
 */
internal class ScanScene {
    private val cam = GroundCam()
    private var look = ScanLook(true)
    private var dp = 3f
    var geoOn = true
        private set
    var failed = false
    var hasOrigin = false
        private set
    private var blds: List<HoloBld> = emptyList()
    private val seen = HashSet<Long>()
    private var ringR = 0.0
    private var camLat = Double.NaN
    private var camLng = Double.NaN
    // Scratch, reused every frame (no allocation per frame beyond the per-building gradients).
    private val ringPts = Array(RING_RADII.size) { FloatArray(2 * RING_ANGLES + 2) }
    private val strip = Path()
    private val line = Path()
    private val hull = Path()
    private val g2 = DoubleArray(2)
    private var lines = FloatArray(4096)
    private var nLines = 0
    private val stripePts = FloatArray(2 * SCAN_MAX_CORNERS)
    private val hairStripe = Path()
    private val ringOk = BooleanArray(8)
    private val hullOrder = IntArray(4 * SCAN_MAX_CORNERS)
    private val hullIdx = IntArray(4 * SCAN_MAX_CORNERS + 2)
    private val hx = FloatArray(4 * SCAN_MAX_CORNERS)
    private val hy = FloatArray(4 * SCAN_MAX_CORNERS)
    private val fill = Paint().apply { style = Paint.Style.FILL; isAntiAlias = false }
    private val fillAa = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    fun reset(dark: Boolean, dp: Float, geo: Boolean) {
        look = ScanLook(dark)
        this.dp = dp
        geoOn = geo
        failed = false
        hasOrigin = false
        blds = emptyList()
        seen.clear()
        ringR = 0.0
    }

    /** The ring leaves from the ground under the car (the camera target if the car is not drawn). */
    fun setOrigin(map: MapLibreMap, px: Float, py: Float) {
        val ll = runCatching {
            if (!px.isNaN() && !py.isNaN()) map.projection.fromScreenLocation(PointF(px, py))
            else map.cameraPosition.target
        }.getOrNull() ?: return
        cam.setOrigin(ll.latitude, ll.longitude)
        val t = runCatching { map.cameraPosition.target }.getOrNull()
        camLat = t?.latitude ?: Double.NaN; camLng = t?.longitude ?: Double.NaN
        hasOrigin = true
    }

    /** How far the camera target has moved since the origin was set, meters. */
    fun movedM(map: MapLibreMap): Double {
        val t = runCatching { map.cameraPosition.target }.getOrNull() ?: return 0.0
        if (camLat.isNaN()) return 0.0
        return hypot((t.latitude - camLat) * 111320.0, (t.longitude - camLng) * 111320.0 * cos(Math.toRadians(t.latitude)))
    }

    /** Read the engine's rendered buildings on screen and add the nearest new ones. The basemap
     *  merges every building with the same height into ONE MultiPolygon per tile (a suburb tile
     *  holds a feature of about a thousand houses), so each polygon is its own building, and the
     *  off-screen ones (the rest of the tile) are dropped. */
    fun read(map: MapLibreMap, w: Float, hh: Float) {
        if (!hasOrigin || w < 2f || hh < 2f) return
        val feats = runCatching { map.queryRenderedFeatures(RectF(0f, 0f, w, hh), "building-3d") }.getOrNull().orEmpty()
        if (feats.isEmpty()) return
        val out = ArrayList<HoloBld>(blds)
        var scanned = 0
        val probe = FloatArray(2)
        if (!cam.ok) cam.update(map, w, hh, 1f, false)
        for (f in feats) {
            val polys = runCatching {
                when (val g = f.geometry()) {
                    is Polygon -> listOf(g.coordinates())
                    is MultiPolygon -> g.coordinates()
                    else -> emptyList()
                }
            }.getOrNull() ?: continue
            for (poly in polys) {
                val ring = poly.firstOrNull() ?: continue
                if (ring.size < 4) continue
                // On screen (with a margin) by the first corner, through the last frame's camera.
                if (cam.ok) {
                    val p0 = ring[0]
                    if (!cam.project(cam.localX(p0.longitude()), cam.localY(p0.latitude()), 0.0, probe, 0)) continue
                    if (probe[0] < -0.1f * w || probe[0] > 1.1f * w || probe[1] < -0.1f * hh || probe[1] > 1.1f * hh) continue
                }
                if (++scanned > 20000) break // on screen only: a tile's feature holds the whole tile
                val b = toBld(ring.map { it.longitude() }, ring.map { it.latitude() }, f) ?: continue
                if (seen.add(b.key)) out.add(b)
            }
        }
        // The nearest, drawn far to near so the near ones sit on top.
        blds = out.sortedBy { it.dist }.take(SCAN_MAX_BLD).sortedByDescending { it.dist }
    }

    private fun toBld(lngs: List<Double>, lats: List<Double>, f: Feature): HoloBld? {
        var n = lngs.size
        if (n >= 2 && lngs[0] == lngs[n - 1] && lats[0] == lats[n - 1]) n--
        if (n < 3) return null
        // Local meters, near-collinear corners dropped, then thinned to SCAN_MAX_CORNERS.
        val px = ArrayList<Double>(n); val py = ArrayList<Double>(n)
        for (i in 0 until n) { px.add(cam.localX(lngs[i])); py.add(cam.localY(lats[i])) }
        var i = 0
        while (px.size > 3 && i < px.size) {
            val m = px.size
            val a = (i + m - 1) % m; val c = (i + 1) % m
            val cr = (px[i] - px[a]) * (py[c] - py[a]) - (py[i] - py[a]) * (px[c] - px[a])
            val len = hypot(px[c] - px[a], py[c] - py[a])
            if (len > 0 && abs(cr) / len < 0.1) { px.removeAt(i); py.removeAt(i) } else i++
        }
        val stride = (px.size + SCAN_MAX_CORNERS - 1) / SCAN_MAX_CORNERS
        val m = (px.size + stride - 1) / stride
        if (m < 3) return null
        val xs = DoubleArray(m) { px[it * stride] }
        val ys = DoubleArray(m) { py[it * stride] }
        var d = Double.MAX_VALUE
        var span = 0.0
        for (k in 0 until m) {
            d = min(d, hypot(xs[k], ys[k]))
            span = max(span, hypot(xs[k] - xs[0], ys[k] - ys[0]))
        }
        if (span < 3.0) return null
        val ps = runCatching { f.properties() }.getOrNull()
        fun num(k: String): Double? = runCatching { ps?.get(k)?.asDouble }.getOrNull()
        val top = (num("render_height") ?: num("height") ?: 10.0).coerceAtLeast(1.0)
        val base = (num("render_min_height") ?: 0.0).coerceIn(0.0, top - 1.0)
        return HoloBld(m, xs, ys, base.toFloat(), top.toFloat(), d)
    }

    fun draw(c: NCanvas, w: Float, hgt: Float, px: Float, py: Float, ms: Float, map: MapLibreMap) {
        val lk = look
        // The veil: in over the dim, out across the fill.
        val env = min(smooth(0f, SCAN_DIM_MS.toFloat(), ms), 1f - smooth(SCAN_FILL_MS.toFloat(), SCAN_TOTAL_MS.toFloat(), ms))
        val veilA = lk.veilA * env
        if (veilA > 0.003f) { fill.shader = null; fill.color = withA(lk.veil, veilA); c.drawRect(0f, 0f, w, hgt, fill) }
        val cx = if (px.isNaN()) w / 2f else px
        val cy = if (py.isNaN()) hgt * 0.75f else py
        // A short burst of light at the car as the ring leaves.
        val burst = 1f - smooth(SCAN_RING_START_MS - 80f, SCAN_RING_START_MS + 380f, ms)
        if (ms > 40f && burst > 0.01f) {
            val r = (26f + 40f * (1f - burst)) * dp
            fillAa.shader = RadialGradient(cx, cy, r, intArrayOf(withA(lk.core, 0.75f * burst), withA(lk.band, 0.35f * burst), withA(lk.band, 0f)), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, r, fillAa)
            fillAa.shader = null
        }
        if (!hasOrigin || !cam.update(map, w, hgt, 1f, false)) return
        // The ring's radius in meters: its forward point eases from the car to just past the top of
        // the screen, so it crosses the screen steadily while the ground distance grows (perspective).
        val u = ((ms - SCAN_RING_START_MS) / (SCAN_RING_END_MS - SCAN_RING_START_MS)).coerceIn(0f, 1f)
        if (u > 0f) {
            val e = 1f - (1f - u).pow(SCAN_RING_EASE)
            val ys = cy + (-0.08f * hgt - cy) * e
            val r = if (cam.unproject(cx.toDouble(), ys.toDouble(), g2)) hypot(g2[0], g2[1]) else ringR
            ringR = max(ringR, r).coerceAtMost(min(cam.behindM * 0.85, 4000.0))
        }
        val ringA = 1f - smooth(SCAN_RING_END_MS.toFloat(), (SCAN_RING_END_MS + SCAN_RING_FADE_MS).toFloat(), ms)
        if (u > 0f && ringA > 0.01f && ringR > 1.0) drawRing(c, ms, ringA, lk)
        if (geoOn) drawHolograms(c, w, hgt, ms, lk)
    }

    /** The ring: a band on the ground whose light rises toward the leading edge, the edge itself a
     *  bright line, and a faint grid inside the band. The band is drawn as nested strips (each a
     *  constant alpha, no anti-aliasing needed under the soft profile), the edge as an AA stroke. */
    private fun drawRing(c: NCanvas, ms: Float, ringA: Float, lk: ScanLook) {
        val r = ringR
        val bandW = (0.24 * r).coerceIn(8.0, 280.0)
        val ok = ringOk
        for (k in RING_RADII.indices) {
            val rr = max(0.5, r - bandW * (1.0 - RING_RADII[k]))
            val pts = ringPts[k]
            var good = true
            for (i in 0..RING_ANGLES) {
                val a = 2.0 * PI * i / RING_ANGLES
                if (!cam.project(rr * cos(a), rr * sin(a), 0.0, pts, 2 * i)) { good = false; break }
            }
            ok[k] = good
        }
        // Strips, inner (faint) to outer (bright).
        fill.shader = null
        for (k in 0 until RING_RADII.size - 1) {
            if (!ok[k] || !ok[k + 1]) continue
            val a = lk.bandPeak * RING_ALPHA[k] * ringA
            if (a < 0.004f) continue
            strip.rewind()
            val o = ringPts[k + 1]; val inn = ringPts[k]
            strip.moveTo(o[0], o[1])
            for (i in 1..RING_ANGLES) strip.lineTo(o[2 * i], o[2 * i + 1])
            strip.close()
            strip.moveTo(inn[0], inn[1])
            for (i in RING_ANGLES - 1 downTo 0) strip.lineTo(inn[2 * i], inn[2 * i + 1])
            strip.close()
            fill.color = withA(lk.band, a)
            c.drawPath(strip, fill)
        }
        // The grid inside the band, fixed to the ground (the ring reveals it as it passes).
        drawGrid(c, r, bandW, ringA, lk)
        // The leading edge: a soft glow, a dark halo by day, then the bright line.
        val edge = ringPts[RING_RADII.size - 1]
        if (!ok[RING_RADII.size - 1]) return
        line.rewind()
        line.moveTo(edge[0], edge[1])
        for (i in 1..RING_ANGLES) line.lineTo(edge[2 * i], edge[2 * i + 1])
        line.close()
        stroke.shader = null
        stroke.color = withA(lk.band, 0.30f * ringA); stroke.strokeWidth = 5f * dp
        c.drawPath(line, stroke)
        if (lk.haloA > 0f) { stroke.color = withA(lk.halo, lk.haloA * ringA); stroke.strokeWidth = 3.4f * dp; c.drawPath(line, stroke) }
        stroke.color = withA(lk.core, 0.96f * ringA); stroke.strokeWidth = 1.7f * dp
        c.drawPath(line, stroke)
    }

    private fun drawGrid(c: NCanvas, r: Double, bandW: Double, ringA: Float, lk: ScanLook) {
        val fade = (1f - smooth(260f, 760f, r.toFloat())) * ringA * smooth(6f, 40f, r.toFloat())
        if (fade < 0.02f) return
        val step = GRID_STEP_M
        // Outer half of the band bright, inner half faint.
        for (half in 0..1) {
            val ro = if (half == 0) r else r - bandW * 0.45
            val ri = if (half == 0) r - bandW * 0.45 else r - bandW * 0.85
            if (ro <= 1.0) continue
            nLines = 0
            gridLines(ro, max(ri, 0.0), step, false)
            gridLines(ro, max(ri, 0.0), step, true)
            if (nLines == 0) continue
            stroke.shader = null
            stroke.color = withA(lk.grid, lk.gridA * fade * (if (half == 0) 1f else 0.4f))
            stroke.strokeWidth = 0f // hairline
            c.drawLines(lines, 0, nLines, stroke)
        }
    }

    /** Grid lines (x = k step, or y = k step when [rows]) clipped to the annulus [ri, ro], projected. */
    private fun gridLines(ro: Double, ri: Double, step: Double, rows: Boolean) {
        var k = kotlin.math.ceil(-ro / step)
        while (k * step <= ro && nLines < 2400) {
            val t = k * step
            val outer = sqrt(max(0.0, ro * ro - t * t))
            if (abs(t) < ri) {
                val inner = sqrt(ri * ri - t * t)
                addGridSeg(t, inner, outer, rows); addGridSeg(t, -outer, -inner, rows)
            } else addGridSeg(t, -outer, outer, rows)
            k += 1.0
        }
    }

    private fun addGridSeg(t: Double, s0: Double, s1: Double, rows: Boolean) {
        if (s1 - s0 < 0.5) return
        ensureLines(nLines + 4)
        val ok = if (rows) cam.project(s0, t, 0.0, lines, nLines) && cam.project(s1, t, 0.0, lines, nLines + 2)
        else cam.project(t, s0, 0.0, lines, nLines) && cam.project(t, s1, 0.0, lines, nLines + 2)
        if (ok) nLines += 4
    }

    private fun ensureLines(n: Int) { if (n > lines.size) lines = lines.copyOf(max(n, lines.size * 2)) }

    /** The holograms: each building rises from its footprint when the ring reaches it. A volume is the convex hull of base
     *  and current top, filled with a light that grows toward the top; the edges are one batch of lines, with the bright scan line on
     *  each rising top. */
    private fun drawHolograms(c: NCanvas, w: Float, hgt: Float, ms: Float, lk: ScanLook) {
        val set = blds
        if (set.isEmpty()) return
        val overlayA = 1f - smooth(SCAN_FILL_MS.toFloat(), (SCAN_FILL_MS + 500).toFloat(), ms)
        val edgeFade = 1f - smooth(SCAN_FILL_MS + 120f, SCAN_TOTAL_MS.toFloat(), ms)
        if (edgeFade < 0.004f) return
        nLines = 0
        hairStripe.rewind()
        var stripeAny = false
        val stripeOff = (ms * 0.004f) % STRIPE_M
        for (b in set) {
            if (b.startMs < 0f && ms >= SCAN_RING_START_MS && (ringR >= b.dist - 2.0 || ms >= SCAN_RING_END_MS)) b.startMs = ms
            if (b.startMs < 0f) continue
            val p = ((ms - b.startMs) / SCAN_RISE_MS).coerceIn(0f, 1f)
            val zTop = b.base + (b.top - b.base) * riseEase(p).toDouble()
            // The footprint flares as the ring passes, then settles.
            val flare = 1f - smooth(b.startMs, b.startMs + 500f, ms)
            val footA = smooth(b.startMs - 20f, b.startMs + 90f, ms)
            if (!project(b, b.base.toDouble(), b.gp) || !project(b, zTop, b.tp)) continue
            var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (i in 0 until b.n) {
                minX = min(minX, min(b.gp[2 * i], b.tp[2 * i])); maxX = max(maxX, max(b.gp[2 * i], b.tp[2 * i]))
                minY = min(minY, min(b.gp[2 * i + 1], b.tp[2 * i + 1])); maxY = max(maxY, max(b.gp[2 * i + 1], b.tp[2 * i + 1]))
            }
            if (maxX < -40f || minX > w + 40f || maxY < -40f || minY > hgt + 40f) continue
            val up = zTop - b.base > 0.3
            if (up && overlayA > 0.004f && buildHull(b)) {
                val yb = maxOfY(b.gp); val yt = minOfY(b.tp)
                fillAa.shader = LinearGradient(0f, yt, 0f, max(yb, yt + 1f), withA(lk.volTop, lk.volTopA * overlayA), withA(lk.volTop, lk.volBaseA * overlayA), Shader.TileMode.CLAMP)
                c.drawPath(hull, fillAa)
                fillAa.shader = null
            }
            if (footA > 0.01f) {
                if (flare > 0.02f) {
                    polyPath(b.gp, b.n)
                    stroke.shader = null
                    stroke.color = withA(lk.core, 0.9f * flare * footA * edgeFade); stroke.strokeWidth = 2.2f * dp
                    c.drawPath(line, stroke)
                }
                addPoly(b.gp, b.n)
            }
            // Corners, the roof outline once risen, and light stripes drifting up the walls.
            if (up) {
                for (i in 0 until b.n) addSeg(b.gp[2 * i], b.gp[2 * i + 1], b.tp[2 * i], b.tp[2 * i + 1])
                if (p >= 1f) addPoly(b.tp, b.n)
                if (maxY - minY > 14f * dp) {
                    var z = b.base + STRIPE_M - stripeOff
                    var k = 0
                    while (z < zTop - 0.8 && k < 6) {
                        if (project(b, z.toDouble(), stripePts)) { appendPoly(hairStripe, stripePts, b.n); stripeAny = true }
                        z += STRIPE_M; k++
                    }
                }
            }
            if (p in 0.0001f..0.9999f) scanLine(c, b, zTop, 1f - smooth(0.85f, 1f, p), lk)
        }
        stroke.shader = null
        if (stripeAny) { stroke.strokeWidth = 0f; stroke.color = withA(lk.edge, lk.stripeA * edgeFade); c.drawPath(hairStripe, stroke) }
        if (nLines == 0) return
        // The edges in one call: a dark halo first by day, then the cyan line.
        if (lk.haloA > 0f) {
            stroke.color = withA(lk.halo, lk.haloA * 0.8f * edgeFade); stroke.strokeWidth = 2.6f * dp
            c.drawLines(lines, 0, nLines, stroke)
        }
        stroke.color = withA(lk.edge, lk.edgeA * edgeFade); stroke.strokeWidth = 1.1f * dp
        c.drawLines(lines, 0, nLines, stroke)
    }

    /** The footprint projected at height [z] into [out]; false if a corner is behind the eye. */
    private fun project(b: HoloBld, z: Double, out: FloatArray): Boolean {
        for (i in 0 until b.n) if (!cam.project(b.xs[i], b.ys[i], z, out, 2 * i)) return false
        return true
    }

    private fun appendPoly(path: Path, p: FloatArray, n: Int) {
        path.moveTo(p[0], p[1])
        for (i in 1 until n) path.lineTo(p[2 * i], p[2 * i + 1])
        path.close()
    }

    private fun scanLine(c: NCanvas, b: HoloBld, z: Double, a: Float, lk: ScanLook) {
        if (a < 0.01f) return
        val pts = b.tp
        for (i in 0 until b.n) if (!cam.project(b.xs[i], b.ys[i], z, pts, 2 * i)) return
        polyPath(pts, b.n)
        stroke.shader = null
        stroke.color = withA(lk.band, 0.45f * a); stroke.strokeWidth = 6f * dp
        c.drawPath(line, stroke)
        if (lk.haloA > 0f) { stroke.color = withA(lk.halo, lk.haloA * a); stroke.strokeWidth = 3.6f * dp; c.drawPath(line, stroke) }
        stroke.color = withA(lk.core, a); stroke.strokeWidth = 2.0f * dp
        c.drawPath(line, stroke)
    }

    private fun addSeg(x0: Float, y0: Float, x1: Float, y1: Float) {
        ensureLines(nLines + 4)
        lines[nLines] = x0; lines[nLines + 1] = y0; lines[nLines + 2] = x1; lines[nLines + 3] = y1
        nLines += 4
    }

    private fun addPoly(p: FloatArray, n: Int) {
        for (i in 0 until n) {
            val j = (i + 1) % n
            addSeg(p[2 * i], p[2 * i + 1], p[2 * j], p[2 * j + 1])
        }
    }

    private fun polyPath(p: FloatArray, n: Int) {
        line.rewind()
        line.moveTo(p[0], p[1])
        for (i in 1 until n) line.lineTo(p[2 * i], p[2 * i + 1])
        line.close()
    }

    private fun maxOfY(p: FloatArray): Float {
        var m = -Float.MAX_VALUE
        var i = 1
        while (i < p.size) { m = max(m, p[i]); i += 2 }
        return m
    }

    private fun minOfY(p: FloatArray): Float {
        var m = Float.MAX_VALUE
        var i = 1
        while (i < p.size) { m = min(m, p[i]); i += 2 }
        return m
    }

    /** The convex hull of the base and top corners into [hull] (monotone chain). */
    private fun buildHull(b: HoloBld): Boolean {
        val m = 2 * b.n
        for (i in 0 until b.n) {
            hx[i] = b.gp[2 * i]; hy[i] = b.gp[2 * i + 1]
            hx[b.n + i] = b.tp[2 * i]; hy[b.n + i] = b.tp[2 * i + 1]
        }
        val k = hullChain(hx, hy, m, hullOrder, hullIdx)
        if (k < 3) return false
        hull.rewind()
        hull.moveTo(hx[hullIdx[0]], hy[hullIdx[0]])
        for (i in 1 until k) hull.lineTo(hx[hullIdx[i]], hy[hullIdx[i]])
        hull.close()
        return true
    }

    private companion object {
        const val RING_ANGLES = 120
        /** The band's strip edges (0 = inner edge of the band, 1 = the leading edge) and the light of
         *  each strip, rising toward the edge. */
        val RING_RADII = doubleArrayOf(0.0, 0.34, 0.54, 0.69, 0.81, 0.90, 0.96, 1.0)
        val RING_ALPHA = floatArrayOf(0.035f, 0.11f, 0.22f, 0.36f, 0.52f, 0.70f, 0.90f)
        const val GRID_STEP_M = 14.0
        /** Height between the light stripes up a hologram's walls, meters. */
        const val STRIPE_M = 4.5f
    }
}

internal fun withA(color: Int, a: Float): Int = ((a.coerceIn(0f, 1f) * 255f).toInt() shl 24) or (color and 0xFFFFFF)

internal fun smooth(e0: Float, e1: Float, x: Float): Float {
    val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** The rise: a slow start, a strong middle and a soft landing, so a building climbs rather than pops up. */
internal fun riseEase(p: Float): Float {
    val q = -2f * p + 2f
    return if (p < 0.5f) 4f * p * p * p else 1f - q * q * q / 2f
}

/**
 * The convex hull by monotone chain: sorts [order], writes the hull ring into [idx],
 * returns the vertex count (the last point repeats the first, already dropped).
 */
internal fun hullChain(hx: FloatArray, hy: FloatArray, m: Int, order: IntArray, idx: IntArray): Int {
    for (i in 0 until m) {
        var j = i - 1
        while (j >= 0 && (hx[order[j]] > hx[i] || (hx[order[j]] == hx[i] && hy[order[j]] > hy[i]))) { order[j + 1] = order[j]; j-- }
        order[j + 1] = i
    }
    var k = 0
    fun cross(o: Int, a: Int, bb: Int) = (hx[a] - hx[o]) * (hy[bb] - hy[o]) - (hy[a] - hy[o]) * (hx[bb] - hx[o])
    for (o in 0 until m) {
        val i = order[o]
        while (k >= 2 && cross(idx[k - 2], idx[k - 1], i) <= 0f) k--
        idx[k++] = i
    }
    val lower = k + 1
    for (o in m - 2 downTo 0) {
        val i = order[o]
        while (k >= lower && cross(idx[k - 2], idx[k - 1], i) <= 0f) k--
        idx[k++] = i
    }
    return k - 1
}
