package app.vela.ui.map

import android.graphics.Canvas as NCanvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import app.vela.ui.AppVisibility
import app.vela.ui.CyberGeo
import app.vela.ui.FocusStylePref
import app.vela.ui.LiveVehicles
import app.vela.ui.PipMode
import app.vela.ui.VehicleFocus
import app.vela.ui.VehicleShapes
import org.maplibre.android.maps.MapLibreMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The drawn-on-the-ground half of the Cyber focus style (SPEC 8, Moving vehicles), an overlay over the map: [GroundCam] fits the ground homography from the live map every frame, so a
 * ring is a circle in meters on the road, the grid lies on the street plane and a pillar stands
 * on its stop at a real height, all in true perspective when the map is tilted. Plain
 * android.graphics paths, lines and linear gradients only, which Android 9 draws in hardware too.
 *
 * It composes and runs a frame loop ONLY while a vehicle is picked, the Cyber style is chosen and
 * the app is on screen and not in picture-in-picture; otherwise it is an empty function and costs
 * nothing. Touches pass through (no pointer input).
 */
@Composable
internal fun CyberFocusOverlay(modifier: Modifier, map: MapLibreMap?) {
    val sel by LiveVehicles.selection.collectAsState()
    val cyber by FocusStylePref.cyber
    val foreground by AppVisibility.foreground.collectAsState()
    val pip by PipMode.active
    val s = sel
    if (map == null || s == null || !cyber || !foreground || pip) return
    CyberFocusLayer(modifier, map, s)
}

@Composable
private fun CyberFocusLayer(modifier: Modifier, map: MapLibreMap, sel: LiveVehicles.SelectedVehicle) {
    val density = LocalDensity.current.density
    val clock = remember(sel.id) { mutableFloatStateOf(0f) } // ms since the lock-on
    val scene = remember { CyberScene() }
    val focus = VehicleFocus.state.collectAsState()
    LaunchedEffect(sel.id) {
        scene.begin()
        val t0 = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            clock.floatValue = (now - t0) / 1_000_000f
        }
    }
    Box(modifier) {
        // The clock is read in the draw block: a tick invalidates the drawing only, no recomposition.
        Canvas(Modifier.matchParentSize()) {
            val ms = clock.floatValue
            drawIntoCanvas { c ->
                if (!scene.failed) {
                    runCatching { scene.draw(c.nativeCanvas, size.width, size.height, ms, map, density, focus.value?.takeIf { it.vid == sel.id }, sel) }
                        .onFailure { scene.failed = true; android.util.Log.w("VelaCyber", "draw failed", it) }
                }
            }
        }
    }
}

/** The Cyber overlay's drawing; every buffer is reused, a frame allocates the camera position and a few gradients. */
internal class CyberScene {
    var failed = false
    private val cam = app.vela.ui.map.GroundCam()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val gridPaint = Paint().apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT; isAntiAlias = false }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
    private val path = Path()
    private val pt = FloatArray(4)
    private val ring = FloatArray(2 * (RING_N + 1))
    private val ring2 = FloatArray(2 * (RING_N + 1))
    private val s4 = DoubleArray(4)
    private val pil = FloatArray(6)
    private val rects = Array(MAX_PILLARS) { RectF() }

    // Grid: rungs every step along the route, rails across the corridor, built when the focus state moves.
    private var gridLive: Any? = null
    private var gridStep = 0.0
    private var gN = 0
    private var gR = 0
    private var gLat = DoubleArray(0)
    private var gLng = DoubleArray(0)
    private var gp = FloatArray(0)
    private var gOk = BooleanArray(0)
    private var segs = FloatArray(0)

    // Chip text, rebuilt only when a stop or its whole second changes.
    private val chipStop = arrayOfNulls<Any>(MAX_PILLARS)
    private val chipSec = LongArray(MAX_PILLARS) { Long.MIN_VALUE }
    private val chipTxt = Array(MAX_PILLARS) { "" }
    private val chipX = FloatArray(MAX_PILLARS)
    private val chipY = FloatArray(MAX_PILLARS)
    private val chipOn = BooleanArray(MAX_PILLARS)
    private var lockLine: String? = null
    private var lockText = "LOCK"

    fun begin() { failed = false; gridLive = null; for (i in chipStop.indices) { chipStop[i] = null; chipSec[i] = Long.MIN_VALUE } }

    private fun cyan(a: Float): Int = ((a.coerceIn(0f, 1f) * 255f).toInt() shl 24) or CYAN_RGB

    fun draw(
        c: NCanvas, w: Float, h: Float, ms: Float, map: MapLibreMap, dp: Float,
        st: VehicleFocus.FocusState?, sel: LiveVehicles.SelectedVehicle,
    ) {
        val vLat = VehicleFocus.lat
        val vLng = VehicleFocus.lng
        if (vLat.isNaN() || vLng.isNaN()) return
        cam.setOrigin(vLat, vLng) // the vehicle is the local origin: its own point is (0, 0)
        if (!cam.update(map, w, h, 1f, false)) return
        val cp = map.cameraPosition
        val mppDp = VehicleShapes.metersPerPixel(cp.zoom, vLat)
        val kind = VehicleShapes.kindOf(sel.rail, null)
        val dims = VehicleShapes.dimsFor(kind)
        val scale = VehicleShapes.legibilityScale(dims.totalM, mppDp)

        drawGrid(c, st, mppDp, dp)
        drawPillars(c, st, mppDp, cp.tilt, ms, dp)
        drawRings(c, ms, mppDp, dp)
        drawSweep(c, ms, dims, scale, mppDp, dp)
        drawBrackets(c, ms, dims, scale, mppDp, dp, sel)
        drawChips(c, dp)
    }

    // ---- Brackets and the lock label ----
    private fun drawBrackets(c: NCanvas, ms: Float, dims: VehicleShapes.Dims, scale: Double, mppDp: Double, dp: Float, sel: LiveVehicles.SelectedVehicle) {
        if (!cam.project(0.0, 0.0, 1.0, pt, 0)) return
        val vx = pt[0]
        val vy = pt[1]
        val lenDp = (dims.totalM * scale / mppDp).toFloat()
        val breathe = 1f + 0.03f * sin(ms / 260f)
        val half = ((0.55f * lenDp + 10f).coerceIn(24f, 72f)) * dp * CyberGeo.lockScale(ms) * breathe
        val arm = half * 0.4f
        val a = CyberGeo.lockAlpha(ms)
        stroke.color = cyan(a)
        stroke.strokeWidth = 2.2f * dp
        path.rewind()
        for (sx in -1..1 step 2) for (sy in -1..1 step 2) {
            path.moveTo(vx + sx * half, vy + sy * (half - arm))
            path.lineTo(vx + sx * half, vy + sy * half)
            path.lineTo(vx + sx * (half - arm), vy + sy * half)
        }
        c.drawPath(path, stroke)
        if (lockLine != sel.line) { lockLine = sel.line; lockText = if (sel.line.isBlank()) "LOCK" else "LOCK · " + sel.line }
        val n = CyberGeo.labelChars(ms, lockText.length)
        if (n > 0) {
            text.textSize = 11f * dp
            text.textAlign = Paint.Align.LEFT
            val x = vx - half
            val y = vy - half - 6f * dp
            text.style = Paint.Style.STROKE; text.strokeWidth = 3f * dp; text.color = 0xE0020611.toInt()
            c.drawText(lockText, 0, n, x, y, text)
            text.style = Paint.Style.FILL; text.color = cyan(a)
            c.drawText(lockText, 0, n, x, y, text)
        }
    }

    // ---- Scan rings (once, in true ground perspective) ----
    private fun drawRings(c: NCanvas, ms: Float, mppDp: Double, dp: Float) {
        if (ms >= CyberGeo.RING_MS + CyberGeo.RING_LATE_MS) return
        val full = (150.0 * mppDp).coerceIn(40.0, 600.0)
        ringAt(c, ms, 0f, full, 2.4f * dp, 0.9f, dp, true)
        ringAt(c, ms, CyberGeo.RING_LATE_MS, full * 0.7, 1.4f * dp, 0.55f, dp, false)
    }

    private fun ringAt(c: NCanvas, ms: Float, delay: Float, fullM: Double, width: Float, peak: Float, dp: Float, disc: Boolean) {
        val a = CyberGeo.ringAlpha(ms, delay)
        if (a <= 0f) return
        val r = fullM * CyberGeo.ringFrac(ms, delay)
        if (!groundCircle(0.0, 0.0, r, ring, RING_N)) return
        loadPath(ring, RING_N)
        if (disc) { fill.shader = null; fill.color = cyan(a * 0.10f); c.drawPath(path, fill) }
        stroke.color = cyan(a * peak)
        stroke.strokeWidth = width
        c.drawPath(path, stroke)
    }

    private fun groundCircle(x: Double, y: Double, r: Double, out: FloatArray, n: Int): Boolean = CyberGround.circle(cam, x, y, r, out, n)

    private fun loadPath(a: FloatArray, n: Int) {
        path.rewind()
        path.moveTo(a[0], a[1])
        for (i in 1..n) path.lineTo(a[2 * i], a[2 * i + 1])
        path.close()
    }

    // ---- Scan line across the vehicle ----
    private fun drawSweep(c: NCanvas, ms: Float, dims: VehicleShapes.Dims, scale: Double, mppDp: Double, dp: Float) {
        val len = dims.totalM * scale
        val halfW = max(dims.widthM * scale * 0.75, 4.0 * mppDp)
        val pos = CyberGeo.sweepPos(ms) * len
        stroke.strokeWidth = 1.8f * dp
        for (k in 0..2) {
            val p = pos - k * 0.07 * len
            if (abs(p) > len / 2) continue
            if (!CyberGround.crossLine(cam, VehicleFocus.headingDeg, p, halfW, 1.6, pt)) return
            stroke.color = cyan(SWEEP_A[k])
            c.drawLine(pt[0], pt[1], pt[2], pt[3], stroke)
        }
    }

    // ---- Ground grid inside the corridor ----
    private fun drawGrid(c: NCanvas, st: VehicleFocus.FocusState?, mppDp: Double, dp: Float) {
        val live = st?.live ?: return
        val step = CyberGeo.gridStepM(mppDp)
        if (step <= 0.0) return
        if (gridLive !== live || gridStep != step) { rebuildGrid(st.route, live.distM, step); gridLive = live; gridStep = step }
        if (gN < 2) return
        for (r in 0 until gR) for (k in 0 until gN) {
            val i = r * gN + k
            gOk[i] = cam.project(cam.localX(gLng[i]), cam.localY(gLat[i]), 0.0, gp, 2 * i)
        }
        gridPaint.strokeWidth = max(1f, 0.8f * dp)
        for (band in 0 until BANDS) {
            val k0 = band * (gN - 1) / BANDS
            val k1 = (band + 1) * (gN - 1) / BANDS
            val a = GRID_A * (1f - 0.8f * (band + 0.5f) / BANDS)
            // Inner rails and the rungs, then the corridor's two edges brighter.
            var n = 0
            for (r in 1 until gR - 1) for (k in k0 until k1) n = seg(n, r * gN + k, r * gN + k + 1)
            for (k in k0..(if (band == BANDS - 1) gN - 1 else k1 - 1)) n = seg(n, k, (gR - 1) * gN + k)
            gridPaint.color = cyan(a)
            if (n > 0) c.drawLines(segs, 0, n, gridPaint)
            n = 0
            for (r in intArrayOf(0, gR - 1)) for (k in k0 until k1) n = seg(n, r * gN + k, r * gN + k + 1)
            gridPaint.color = cyan(a * 2f)
            if (n > 0) c.drawLines(segs, 0, n, gridPaint)
        }
    }

    /** Adds the segment between grid points [a] and [b] to [segs] when both are on screen; returns the new float count. */
    private fun seg(n: Int, a: Int, b: Int): Int {
        if (!gOk[a] || !gOk[b]) return n
        segs[n] = gp[2 * a]; segs[n + 1] = gp[2 * a + 1]; segs[n + 2] = gp[2 * b]; segs[n + 3] = gp[2 * b + 1]
        return n + 4
    }

    private fun rebuildGrid(route: VehicleFocus.Route, distM: Double, step: Double) {
        val first = max(0.0, floor((distM - 60.0) / step) * step)
        val n = min(MAX_RUNGS, ((route.totalM - first) / step).toInt() + 1)
        if (n < 2) { gN = 0; return }
        val offs = CyberGeo.railOffsets(step)
        val rails = offs.size
        if (gLat.size < n * rails) {
            gLat = DoubleArray(n * rails); gLng = DoubleArray(n * rails); gp = FloatArray(2 * n * rails); gOk = BooleanArray(n * rails)
            segs = FloatArray(4 * (rails * n + n + 8))
        }
        gN = n; gR = rails
        for (k in 0 until n) {
            VehicleShapes.sample(route.pts, route.cumM, route.totalM, first + k * step, s4)
            val cosLat = max(0.01, cos(Math.toRadians(s4[0])))
            val nx = -s4[3]; val ny = s4[2] // left normal (east, north)
            for (r in 0 until rails) {
                val off = offs[r]
                gLat[r * n + k] = s4[0] + ny * off / DEG_M
                gLng[r * n + k] = s4[1] + nx * off / (DEG_M * cosLat)
            }
        }
    }

    // ---- Stop pillars ----
    private fun drawPillars(c: NCanvas, st: VehicleFocus.FocusState?, mppDp: Double, tiltDeg: Double, ms: Float, dp: Float) {
        for (i in 0 until MAX_PILLARS) chipOn[i] = false
        val stops = st?.live?.nextStops ?: return
        val grow = CyberGeo.pillarGrow(tiltDeg)
        val radius = max(7.0, 10.0 * mppDp)
        val height = min(350.0, max(40.0, 110.0 * mppDp)) * grow
        val nowS = System.currentTimeMillis() / 1000
        for (i in 0 until min(MAX_PILLARS, stops.size)) {
            val s = stops[i]
            val x = cam.localX(s.lng)
            val y = cam.localY(s.lat)
            if (hypot(x, y) > 6000.0) continue
            if (!CyberGround.pillar(cam, x, y, radius, height, ring, RING_N, pil)) continue
            val cx = pil[CyberGround.CX]; val by = pil[CyberGround.BY]
            val topX = pil[CyberGround.TX]; val topY = pil[CyberGround.TY]
            val rpx = pil[CyberGround.RPX]
            if (height > 1.0 && abs(topY - by) > 2f) {
                path.rewind()
                path.moveTo(cx - rpx, by); path.lineTo(cx + rpx, by)
                path.lineTo(topX + rpx * 0.7f, topY); path.lineTo(topX - rpx * 0.7f, topY)
                path.close()
                fill.shader = LinearGradient(cx, by, topX, topY, cyan(0.55f), cyan(0f), Shader.TileMode.CLAMP)
                c.drawPath(path, fill)
                fill.shader = null
                stroke.color = cyan(0.7f); stroke.strokeWidth = 1.4f * dp
                c.drawLine(cx, by, topX, topY, stroke)
            }
            // The ground ring (a glowing ring alone when the map is flat), a disc under it, and a pulse leaving it.
            loadPath(ring, RING_N)
            fill.color = cyan(0.14f); c.drawPath(path, fill)
            stroke.color = cyan(0.95f); stroke.strokeWidth = 2.2f * dp
            c.drawPath(path, stroke)
            val ph = ((ms + i * 330f) % 1500f) / 1500f
            if (groundCircle(x, y, radius * (1.0 + 1.1 * ph), ring2, RING_N)) {
                loadPath(ring2, RING_N)
                stroke.color = cyan((1f - ph) * 0.6f); stroke.strokeWidth = 1.4f * dp
                c.drawPath(path, stroke)
            }
            val t = s.timeS ?: continue
            val sec = t - nowS
            if (chipStop[i] !== s || chipSec[i] != sec) { chipStop[i] = s; chipSec[i] = sec; chipTxt[i] = CyberGeo.chipText(s.name, sec) }
            chipX[i] = topX
            chipY[i] = topY - 6f * dp
            chipOn[i] = true
        }
    }

    // ---- Countdown chips (drawn last, nearest stop first, never on top of each other) ----
    private fun drawChips(c: NCanvas, dp: Float) {
        text.textSize = 11.5f * dp
        text.textAlign = Paint.Align.CENTER
        text.style = Paint.Style.FILL
        val pad = 6f * dp
        val hgt = 18f * dp
        for (i in 0 until MAX_PILLARS) {
            if (!chipOn[i]) { rects[i].setEmpty(); continue }
            val w = text.measureText(chipTxt[i]) + 2 * pad
            var top = chipY[i] - hgt
            val r = rects[i]
            r.set(chipX[i] - w / 2, top, chipX[i] + w / 2, top + hgt)
            for (j in 0 until i) if (!rects[j].isEmpty && RectF.intersects(rects[j], r)) { r.offsetTo(r.left, rects[j].top - hgt - 2f * dp) }
            fill.shader = null
            fill.color = 0xC0020611.toInt()
            c.drawRoundRect(r, 4f * dp, 4f * dp, fill)
            stroke.color = cyan(if (i == 0) 1f else 0.7f); stroke.strokeWidth = 1.2f * dp
            c.drawRoundRect(r, 4f * dp, 4f * dp, stroke)
            text.color = if (i == 0) 0xFFE8FFFF.toInt() else 0xFFA8F4FF.toInt()
            c.drawText(chipTxt[i], r.centerX(), r.bottom - 5f * dp, text)
        }
    }

    private companion object {
        const val CYAN_RGB = 0x00E5FF
        const val RING_N = 40
        const val MAX_PILLARS = 3
        const val MAX_RUNGS = 40
        const val BANDS = 4
        const val GRID_A = 0.16f
        val SWEEP_A = floatArrayOf(0.95f, 0.45f, 0.2f)
        const val DEG_M = 6_371_000.0 * PI / 180.0
    }
}
