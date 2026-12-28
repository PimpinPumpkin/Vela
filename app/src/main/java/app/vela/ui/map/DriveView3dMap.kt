package app.vela.ui.map

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.nav.RouteProjection
import app.vela.ui.DriveView3d
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.Style

/**
 * What the drive ticker reads each frame for the 3D drive view (SPEC 4.7c): whether it is drawn, and the maneuver in hand, its
 * distance along the drawn route worked out once per step.
 */
internal object Drive3dState {
    /** The maneuver in hand, written by `NavController`; null outside a drive. */
    val maneuver = mutableStateOf<Maneuver?>(null)

    /** Where the maneuver before it is. */
    @Volatile var previous: LatLng? = null

    /** The view is drawn: [drawn] for the ticker, [shown] for the screen. */
    @JvmField @Volatile var drawn = false
    val shown = mutableStateOf(false)
    /** Meters along the drawn route, NaN when the maneuver is not on it. */
    @JvmField @Volatile var atM = Double.NaN
    @JvmField @Volatile var kind = DriveCamera3d.Kind.NONE
    /** The posted limit of the road under the car (the view model writes it), and whether that road lets the view pull back. */
    @JvmField @Volatile var limitKmh: Double? = null
    private val openRoad = OpenRoad()
    /** How much of the 3D camera's aim is in, eased by the ticker, so the view neither jumps in nor out. */
    @JvmField var share = 0.0

    /** The maneuver of the lane close-up, along the route, and the heading of its approach (`LaneCloseup3d`); NaN without one. */
    @JvmField @Volatile var laneAtM = Double.NaN
    @JvmField @Volatile var laneHeading = 0.0
    private var lanes = 0.0
    private val leaning = DriveLean()
    /** How far the camera trails the car, a share of the map's height ([DriveLean]). */
    var lean = 0.0
        private set

    /** One frame of the ticker, [dtS] long. [on]: the view has the camera, at its own zoom. */
    fun step(dtS: Double, nowMs: Long, speed: Double, progressM: Double, on: Boolean) {
        if (!on && lanes == 0.0 && lean == 0.0) return
        val want = if (on) DriveCamera3d.laneShare(speed, laneAtM - progressM) else 0.0
        lanes += (want - lanes) * (1 - Math.exp(-dtS / if (want > lanes) 0.9 else 1.3))
        if (want == 0.0 && lanes < 0.002) lanes = 0.0
        lean = leaning.step(dtS, nowMs, speed, atM - progressM, atM, on)
    }

    fun zoom(speed: Double, progressM: Double): Double =
        DriveCamera3d.laneZoom(DriveCamera3d.zoom(speed, atM - progressM, kind, openRoad.update(speed, limitKmh)), speed, lanes)

    fun tilt(speed: Double, progressM: Double): Double = DriveCamera3d.tilt(DriveCamera3d.nearShare(speed, atM - progressM, kind) * (1 - lanes))

    /** The camera's [heading], turned to the approach of the lane close-up until the car is at the junction. */
    fun heading(heading: Double, progressM: Double): Double =
        if (lanes == 0.0 || !(laneAtM - progressM > 6.0)) heading else (heading + ((laneHeading - heading + 540.0) % 360.0 - 180.0) * lanes + 360.0) % 360.0
}

/** Draws the 3D drive view on [style] while [on], and puts the map back after it. A child of its own: VelaMapView carries one call. */
@Composable
internal fun DriveView3dMap(style: Style?, sourceId: () -> String?, on: Boolean, dark: Boolean, recolor: Boolean, route: List<LatLng>, progressM: () -> Double, following: () -> Boolean) {
    val next = Drive3dState.maneuver.value
    LaunchedEffect(on) { Drive3dState.drawn = on; Drive3dState.shown.value = on }
    LaunchedEffect(on, next, route, style) {
        Drive3dState.atM = Double.NaN
        Drive3dState.kind = DriveCamera3d.kindOf(next)
        if (!on || next == null || route.size < 2) return@LaunchedEffect
        val previous = Drive3dState.previous
        val lanes = withContext(Dispatchers.Default) {
            val cum = RouteProjection.cumulative(route)
            val at = RouteProjection.alongMeters(route, cum, next.location, 120.0) ?: return@withContext null
            Drive3dState.atM = at
            LaneCloseup3d.approachOf(next, at, previous?.let { p -> RouteProjection.alongMeters(route, cum, p, 120.0)?.takeIf { it < at } }, route, cum)
        }
        if (lanes != null && style != null) LaneCloseup3d.run(style, lanes, progressM)
    }
    LaunchedEffect(on, style, dark, recolor) {
        val st = style ?: return@LaunchedEffect
        runCatching { if (on) DriveLook3d.apply(st, dark, recolor) else DriveLook3d.clear(st) }.onFailure { android.util.Log.w("VelaDrive3d", "look: ${it.message}") }
    }
    LaunchedEffect(on, style, dark, route) {
        // A switch of the map's look ends a style at once, before this effect restarts with the new one, and any call on the old one throws.
        val st = style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        if (!on || route.size < 2) { if (st.getSource(Overpasses3d.SRC) != null) Overpasses3d.remove(st); return@LaunchedEffect }
        runCatching { Overpasses3d.ensure(st, dark) }.onFailure { return@LaunchedEffect }
        val cum = withContext(Dispatchers.Default) { RouteProjection.cumulative(route) }
        var builtAt = Double.NEGATIVE_INFINITY
        var at = emptyList<Double>()
        var near = emptyList<Double>()
        while (true) {
            val p = progressM()
            // Only with the camera on the car: elsewhere the tiles around the route are not the ones loaded.
            if (Math.abs(p - builtAt) > Overpasses3d.REBUILD_M && following() && st.isFullyLoaded) runCatching {
                val decks = sourceId()?.let { Overpasses3d.query(st, it, route, cum, p - Overpasses3d.BEHIND_M, p + Overpasses3d.AHEAD_M) }
                if (decks != null) { Overpasses3d.draw(st, decks); at = decks.map { it.atM }; builtAt = p }
            }
            val under = Overpasses3d.under(at, p)
            if (under != near) { near = under; runCatching { Overpasses3d.seeThrough(st, near) } }
            delay(250)
        }
    }
}

private const val RING_MS = 1500

/** The ring that runs out from the car once when the 3D drive view comes on. [x] and [y] are read while drawing, so no frame recomposes. */
@Composable
internal fun Drive3dRing(on: Boolean, carShown: State<Boolean>, x: () -> Float, y: () -> Float, modifier: Modifier) {
    val t = remember { Animatable(1f) }
    val at = DriveView3d.switchedAt.longValue
    LaunchedEffect(at, on) {
        if (at == 0L || !on || android.os.SystemClock.uptimeMillis() - at > RING_MS) return@LaunchedEffect
        t.snapTo(0f)
        t.animateTo(1f, tween(RING_MS, easing = FastOutSlowInEasing))
    }
    val playing by remember { derivedStateOf { t.value < 1f } }
    if (!playing || !carShown.value) return
    Canvas(modifier) {
        val v = t.value
        val c = Offset(x(), y())
        val r = (0.08f + 0.92f * v) * size.minDimension * 0.62f
        val cyan = Color(0xFF6FE7F5)
        drawCircle(cyan, radius = r, center = c, alpha = 0.16f * (1f - v))
        drawCircle(cyan, radius = r, center = c, alpha = 0.9f * (1f - v), style = Stroke(width = (6f + 22f * (1f - v)) * density))
    }
}
