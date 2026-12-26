package app.vela.ui.nav

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vela.R
import app.vela.core.data.naming.NamedLine
import app.vela.core.data.naming.RoadNameTiles
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.nav.CardSteps
import app.vela.core.nav.RouteProjection
import app.vela.ui.LockScreenNav
import app.vela.ui.formatArrivalClock
import app.vela.ui.formatDistance
import app.vela.ui.formatDuration
import app.vela.ui.icons.Sym
import app.vela.ui.map.MapViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.flow.first

/**
 * The power saving view of a drive ([LockScreenNav.saving]): black, with the next turn at the top,
 * a line drawing of the route around the car in the middle, and the time left, the distance left
 * and the arrival time at the bottom. The drawing has the roads around in dark gray, the route
 * in light gray and the traffic lights on it ahead. Nothing is colored and almost nothing is lit,
 * so an OLED screen spends next to nothing on it. The map under it draws nothing while it is up (MapHidden).
 * The drawing moves a few pixels every minute so no edge stays lit in one place. A tap brings back
 * the whole drive ([LockScreenNav.userActive]).
 */
@Composable
fun PowerSavingView(vm: MapViewModel) {
    if (!LockScreenNav.saving.value) return
    val state by vm.state.collectAsStateWithLifecycle()
    if (!state.navigating) return
    val mans = state.activeRoute?.maneuvers
    val step = state.nav.stepIndex
    val off = CardSteps.offLine(state.nav)
    val m = if (off != null) null else mans?.getOrNull(step)?.let { DriveNames.step(it, state.roadNameLatin) }
    val next = mans?.let { it.getOrNull(CardSteps.next(it, step)) }
    val white = Color.White
    val soft = Color(0xFFBDC1C6)
    val card = Color(0xFF161616)
    // Burn-in shift: a step of a few dp each minute, round a small square.
    val shift = remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(SHIFT_MS); shift.intValue = (shift.intValue + 1) % SHIFTS.size } }
    val (dx, dy) = SHIFTS[shift.intValue]
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            // dpad-ok: a key press ends the view in MainActivity.dispatchKeyEvent.
            .pointerInput(Unit) { detectTapGestures { LockScreenNav.saving.value = false } },
    ) {
        RouteSketch(state.activeRoute?.polyline, state.activeRoute?.maneuvers, state.nav.stepIndex, state.nav.traveledM,
            Modifier.fillMaxSize().offset(dx.dp, dy.dp), northUp = app.vela.ui.NavNorthUp.on.value)
        Column(
            Modifier.fillMaxSize().systemBarsPadding().padding(12.dp).offset(dx.dp, dy.dp),
            verticalArrangement = Arrangement.Top,
        ) {
            Column(Modifier.weight(1f)) {
                Row(
                    Modifier.fillMaxWidth().background(card, RoundedCornerShape(20.dp)).padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val glyph = when {
                        off == CardSteps.OffLine.NO_SIGNAL -> Sym.PublicOff
                        off != null -> Sym.Refresh
                        m == null -> null
                        isRoundabout(m.type) -> rememberRoundaboutGlyph(m.roundabout)
                        else -> maneuverIcon(m.type)
                    }
                    if (glyph != null) Icon(glyph, contentDescription = null, tint = white, modifier = Modifier.size(56.dp))
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(
                            when (off) {
                                CardSteps.OffLine.NO_SIGNAL -> stringResource(R.string.nav_no_signal)
                                CardSteps.OffLine.REROUTING -> stringResource(R.string.nav_rerouting)
                                null -> formatDistance(state.nav.distanceToNextManeuver)
                            },
                            color = white, fontSize = 30.sp, fontWeight = FontWeight.Bold,
                        )
                        val back = state.nav.backToRoute
                        val line = when {
                            back != null -> stringResource(backToRouteRes(back.side), formatDistance(back.meters))
                            off != null -> ""
                            else -> app.vela.core.util.RoadNameShort.inText(DriveNames.text(state.maneuverText, state.roadNameLatin), m?.road)
                        }
                        if (line.isNotEmpty()) Text(line, color = soft, fontSize = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (m != null && next != null && mans != null && isCompoundNext(CardSteps.gapM(mans, step))) {
                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier.background(card, RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.nav_compound_then), color = soft, fontSize = 18.sp)
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            if (isRoundabout(next.type)) rememberRoundaboutGlyph(next.roundabout) else maneuverIcon(next.type),
                            contentDescription = null, tint = soft, modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }
            if (app.vela.ui.SpeedDisplay.on.value && state.mySpeed != null) {
                SaverSpeed(state.mySpeed, state.speedLimitKmh ?: state.speedLimitOverlayKmh)
                Spacer(Modifier.height(10.dp))
            }
            Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(formatDuration(state.nav.remainingDuration), color = white, fontSize = 28.sp)
                Text(
                    formatDistance(state.nav.remainingDistance) + " · " + formatArrivalClock(state.nav.remainingDuration),
                    color = soft, fontSize = 18.sp,
                )
            }
        }
    }
}

/**
 * The speed, and the posted limit beside it when the map data has one: as the drive's speed box
 * shows them ([app.vela.ui.SpeedDisplay]), but on black. The speed turns red over the limit.
 */
@Composable
private fun SaverSpeed(speedMps: Float?, limitKmh: Double?) {
    val (value, unit) = app.vela.ui.formatSpeed((speedMps ?: 0f).let { if (it < 0.4f) 0f else it })
    val limit = limitKmh?.let { app.vela.ui.formatSpeedLimit(it).first }
    val over = limit != null && value > limit + if (app.vela.ui.Units.imperial.value) 3 else 5
    val soft = Color(0xFFBDC1C6)
    Row(
        Modifier.background(Color(0xFF161616), RoundedCornerShape(14.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (limit != null) {
            if (app.vela.core.nav.RegionRules.rectangleSpeedSign(app.vela.ui.Units.region, app.vela.ui.Units.imperial.value)) {
                Column(
                    Modifier.border(1.5.dp, soft, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("SPEED", color = soft, fontSize = 7.sp, lineHeight = 8.sp, fontWeight = FontWeight.SemiBold)
                    Text("LIMIT", color = soft, fontSize = 7.sp, lineHeight = 8.sp, fontWeight = FontWeight.SemiBold)
                    Text("$limit", color = Color.White, fontSize = 19.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                Box(Modifier.size(40.dp).border(3.dp, Color(0xFFB3261E), androidx.compose.foundation.shape.CircleShape), contentAlignment = Alignment.Center) {
                    Text("$limit", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.width(10.dp))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("$value", color = if (over) Color(0xFFE8514A) else Color.White, fontSize = 24.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
            Text(unit, color = soft, fontSize = 11.sp, lineHeight = 12.sp)
        }
    }
}

/**
 * The route around the car, heading up, the car a white arrow two thirds of the way down. The
 * roads and the route are built once as paths in meters round [Scene.origin] and only turned and
 * moved each frame. Between fixes the car glides at the speed of the last fixes ([Glide]), about
 * 30 frames a second while it moves and none while it stands.
 */
@Composable
private fun RouteSketch(poly: List<LatLng>?, maneuvers: List<Maneuver>?, step: Int, traveledM: Double, modifier: Modifier, northUp: Boolean) {
    val cum = remember(poly) { poly?.takeIf { it.size >= 2 }?.let { RouteProjection.cumulative(it) } }
    if (poly == null || cum == null) return
    val glide = remember(poly) { Glide() }
    val frame = remember { mutableLongStateOf(0L) }
    val fixes = remember { mutableIntStateOf(0) }
    LaunchedEffect(poly, traveledM) { glide.fix(traveledM, System.nanoTime()); fixes.intValue++ }
    LaunchedEffect(poly) {
        while (true) {
            if (glide.still) { val seen = fixes.intValue; androidx.compose.runtime.snapshotFlow { fixes.intValue }.first { it != seen } }
            delay(FRAME_MS)
            withFrameNanos { t -> if (glide.advance(t)) frame.longValue = t }
        }
    }
    // The scene is rebuilt every SCENE_STEP_M of progress: the route near the car, the roads of
    // the map tiles round it (read off the main thread) and the lights ahead.
    val bucket = (traveledM / SCENE_STEP_M).toInt()
    val scene = remember { mutableStateOf<Scene?>(null) }
    LaunchedEffect(poly, bucket) {
        val car = RouteProjection.pointAt(poly, cum, traveledM)
        val box = RouteSketchMath.box(car, ROADS_M)
        val roads = withContext(Dispatchers.Default) {
            runCatching { RoadNameTiles.roadsAlong(box, maxTiles = 12) }.getOrNull()
        }
        val named = withContext(Dispatchers.Default) {
            runCatching { RoadNameTiles.linesAlong(box) }.getOrNull()
        }
        val labels = named?.let {
            withContext(Dispatchers.Default) {
                RouteSketchMath.sideLabels(poly, cum, it, traveledM - SketchSpan.BEHIND_M, traveledM + ROUTE_AHEAD_M)
            }
        }.orEmpty()
        val lights = maneuvers?.let { RouteSketchMath.lightsAhead(poly, cum, it, step, traveledM) }.orEmpty()
        val stops = maneuvers?.let { RouteSketchMath.stopsAhead(poly, cum, it, step, traveledM) }.orEmpty()
        scene.value = Scene.build(car, poly, cum, traveledM, roads.orEmpty(), lights, stops, labels)
    }
    val measurer = rememberTextMeasurer()
    val paths = remember { List(4) { Path() } }
    val labelStyle = TextStyle(color = LABEL, fontSize = 13.sp)
    Canvas(modifier) {
        @Suppress("UNUSED_VARIABLE") val tick = frame.longValue // redraw on each glide frame
        val sc = scene.value ?: return@Canvas
        val at = glide.shown.coerceIn(0.0, cum.last())
        val (cx, cy) = RouteSketchMath.local(sc.origin, RouteProjection.pointAt(poly, cum, at))
        val roadHeading = RouteSketchMath.headingDeg(poly, cum, at) ?: return@Canvas
        // North up (the drive's own north-up setting) draws flat with north at the top; otherwise
        // the drawing is heading up and tilted, seen from behind and above the car like the drive's
        // camera ([Tilt]).
        val heading = if (northUp) 0.0 else roadHeading
        val carX = size.width / 2f
        val tilt = if (northUp) null else Tilt(carX, size.height * CAR_AT_TILTED)
        val carY = tilt?.carY ?: (size.height * CAR_AT)
        val pxPerM = tilt?.pxPerM ?: ((size.height * CAR_AT) / SketchSpan.AHEAD_M.toFloat())
        fun w(dpWidth: Float) = Stroke(width = dpWidth.dp.toPx() / pxPerM, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val native = drawContext.canvas.nativeCanvas
        native.save()
        tilt?.let { native.concat(it.matrix(size.width)) }
        withTransform({
            translate(carX, carY)
            rotate(-heading.toFloat(), pivot = Offset.Zero)
            scale(pxPerM, pxPerM, pivot = Offset.Zero)
            translate(-cx.toFloat(), cy.toFloat())
        }) {
            // Everything more than CLIP_BEHIND_M behind the car is cut off first: in the tilted view
            // a point behind the eye would come out flipped, as a stray line across the screen.
            val hr = Math.toRadians(heading)
            val fx = kotlin.math.sin(hr).toFloat(); val fy = -kotlin.math.cos(hr).toFloat()
            val keep = if (tilt != null) CLIP_BEHIND_M else Float.MAX_VALUE
            val carPx = cx.toFloat(); val carPy = -cy.toFloat()
            fun fill(path: Path, lines: List<FloatArray>): Path {
                path.rewind()
                for (l in lines) RouteSketchMath.clipBehind(l, carPx, carPy, fx, fy, keep, path::moveTo, path::lineTo)
                return path
            }
            drawPath(fill(paths[0], sc.minor), ROAD, style = w(3f))
            drawPath(fill(paths[1], sc.major), ROAD, style = w(5f))
            // The route split at the car: what is driven in the roads' gray, what is ahead light.
            val (driven, ahead) = RouteSketchMath.splitAt(sc.route, sc.routeAlong, at.toFloat())
            drawPath(fill(paths[2], listOf(driven)), ROAD, style = w(6f))
            val route = fill(paths[3], listOf(ahead))
            drawPath(route, ROUTE_OUTLINE, style = w(14f))
            drawPath(route, ROUTE, style = w(10f))
        }
        native.restore()
        // Names, lights and signs stand upright, wherever the drawing has turned and tilted them to.
        val rad = Math.toRadians(heading)
        val c = kotlin.math.cos(rad); val s = kotlin.math.sin(rad)
        fun screen(p: Pair<Double, Double>): Offset {
            val x = p.first - cx; val y = p.second - cy
            val fx = ((x * c - y * s) * pxPerM).toFloat(); val fy = -((x * s + y * c) * pxPerM).toFloat()
            return tilt?.project(fx, fy) ?: Offset(carX + fx, carY + fy)
        }
        fun scaleAt(p: Offset): Float = tilt?.scaleAt(p.y) ?: 1f
        // Side road names, upright beside where each road meets the route, from just behind the
        // car to the top edge; one that would overlap a name already drawn is left out.
        val placed = ArrayList<androidx.compose.ui.geometry.Rect>()
        for (l in sc.labels) {
            if (l.alongM < at - LABEL_BEHIND_M) continue
            val p = screen(l.anchor)
            if (p.y < 0f || p.y > size.height) continue
            val text = measurer.measure(l.name, labelStyle)
            val w = text.size.width.toFloat(); val h = text.size.height.toFloat()
            // Beside the junction, on the side road's side of the route.
            val left = if (p.x < screen(l.junction).x) (p.x - w - 6.dp.toPx()) else (p.x + 6.dp.toPx())
            val box = androidx.compose.ui.geometry.Rect(left, p.y - h / 2, left + w, p.y + h / 2)
            if (box.left < 0f || box.right > size.width) continue
            if (placed.any { it.inflate(4.dp.toPx()).overlaps(box) }) continue
            placed += box
            drawText(text, topLeft = box.topLeft)
        }
        for (l in sc.stops) {
            val p = screen(l)
            if (p.y < carY && p.y > 0f) stopSign(p, scaleAt(p))
        }
        for (l in sc.lights) {
            val p = screen(l)
            if (p.y < carY && p.y > 0f) trafficLight(p, scaleAt(p))
        }
        drawCar(Offset(carX, carY), (roadHeading - heading).toFloat(), if (tilt != null) Tilt.FLATTEN else 1f)
    }
}

/** The car's arrow at [at], turned [turnDeg] from straight up (north up) and squashed to
 *  [flatten] of its height when the drawing is tilted, as if it lay on the road. */
private fun DrawScope.drawCar(at: Offset, turnDeg: Float, flatten: Float) {
    val r = 15.dp.toPx()
    withTransform({
        scale(1f, flatten, pivot = at)
        rotate(turnDeg, pivot = at)
    }) {
        drawPath(
            Path().apply {
                moveTo(at.x, at.y - r)
                lineTo(at.x + r * 0.75f, at.y + r * 0.8f)
                lineTo(at.x, at.y + r * 0.35f)
                lineTo(at.x - r * 0.75f, at.y + r * 0.8f)
                close()
            },
            Color.White,
        )
    }
}

/** A small stop sign standing at [at]: a dark red octagon with a light edge, [k] times its near size. */
private fun DrawScope.stopSign(at: Offset, k: Float) {
    val r = 9.dp.toPx() * k
    val path = Path().apply {
        for (i in 0 until 8) {
            val a = Math.toRadians(22.5 + 45.0 * i)
            val x = at.x + (r * kotlin.math.cos(a)).toFloat(); val y = at.y + (r * kotlin.math.sin(a)).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
    drawPath(path, Color(0xFF8E1B16))
    drawPath(path, Color(0xFFBDC1C6), style = Stroke(1.2.dp.toPx() * k))
    drawRect(Color(0xFFBDC1C6), Offset(at.x - r * 0.5f, at.y - r * 0.12f), androidx.compose.ui.geometry.Size(r, r * 0.24f))
}

/** A small upright traffic light: a dark body with a light edge and three lamps, [k] times its near size. */
private fun DrawScope.trafficLight(at: Offset, k: Float) {
    val w = 9.dp.toPx() * k; val h = 21.dp.toPx() * k; val r = 2.2.dp.toPx() * k
    val tl = Offset(at.x - w / 2, at.y - h / 2)
    val size = androidx.compose.ui.geometry.Size(w, h)
    val corner = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx())
    drawRoundRect(Color(0xFF202124), tl, size, corner)
    drawRoundRect(Color(0xFFBDC1C6), tl, size, corner, style = Stroke(1.2.dp.toPx() * k))
    for (i in 0..2) drawCircle(Color(0xFFBDC1C6), r, Offset(at.x, tl.y + h * (i + 1) / 4f))
}

/** What the sketch draws, in meters east (x) and south (y, so it draws as it reads) of [origin]. */
private class Scene(
    val origin: LatLng, val route: FloatArray, val routeAlong: FloatArray, val major: List<FloatArray>, val minor: List<FloatArray>,
    val lights: List<Pair<Double, Double>>, val stops: List<Pair<Double, Double>>, val labels: List<PlacedLabel>,
) {
    class PlacedLabel(val name: String, val alongM: Double, val anchor: Pair<Double, Double>, val junction: Pair<Double, Double>)

    companion object {
        fun build(
            origin: LatLng, poly: List<LatLng>, cum: DoubleArray, atM: Double,
            roads: List<RoadNameTiles.RoadLine>, lights: List<LatLng>, stops: List<LatLng>, labels: List<RouteSketchMath.SideLabel>,
        ): Scene {
            // Each line as x, y pairs in meters, y down, as the canvas draws them.
            fun path(lines: List<List<LatLng>>): List<FloatArray> = lines.map { line ->
                FloatArray(line.size * 2).also { a ->
                    line.forEachIndexed { i, p ->
                        val (x, y) = RouteSketchMath.local(origin, p)
                        a[2 * i] = x.toFloat(); a[2 * i + 1] = -y.toFloat()
                    }
                }
            }
            val from = (atM - SketchSpan.BEHIND_M - SCENE_STEP_M).coerceIn(0.0, cum.last())
            val near = RouteSketchMath.stretch(poly, cum, from, atM + ROUTE_AHEAD_M)
            // Meters along the route of each point of [near]: its ends, and the route's own vertices between.
            val along = FloatArray(near.size).also { a ->
                a[0] = from.toFloat()
                var k = 1
                for (i in poly.indices) if (cum[i] > from && cum[i] < (atM + ROUTE_AHEAD_M).coerceAtMost(cum.last())) a[k++] = cum[i].toFloat()
                a[near.size - 1] = (atM + ROUTE_AHEAD_M).coerceIn(from, cum.last()).toFloat()
            }
            val kept = roads.filter { it.service !in HIDDEN_SERVICE && it.points.size >= 2 }
            return Scene(
                origin,
                path(listOf(near)).first(), along,
                path(kept.filter { it.cls in MAJOR }.map { it.points }),
                path(kept.filter { it.cls !in MAJOR }.map { it.points }),
                lights.map { RouteSketchMath.local(origin, it) },
                stops.map { RouteSketchMath.local(origin, it) },
                labels.map { PlacedLabel(it.name, it.alongM, RouteSketchMath.local(origin, it.anchor), RouteSketchMath.local(origin, it.junction)) },
            )
        }
    }
}

/**
 * The car's progress along the route between fixes: it moves on at the speed of the last fixes
 * and eases onto each new one, so the drawing glides instead of jumping once a second. A jump of
 * more than [SNAP_M] (a new route, a reroute) is taken at once.
 */
internal class Glide {
    var shown = Double.NaN; private set
    private var lastM = Double.NaN
    private var lastT = 0L
    private var speed = 0.0
    private var drawnT = 0L

    /** Nothing to move: no speed, and the drawing is on the last fix. */
    val still: Boolean get() = shown.isNaN() || (speed < 0.3 && kotlin.math.abs(shown - lastM) < 0.5)

    fun fix(m: Double, tNanos: Long) {
        if (!lastM.isNaN() && tNanos > lastT) {
            val dt = (tNanos - lastT) / 1e9
            val v = ((m - lastM) / dt).coerceIn(0.0, MAX_MPS)
            speed = if (dt > 3.0 || kotlin.math.abs(m - lastM) > SNAP_M) 0.0 else speed * 0.5 + v * 0.5
        }
        if (shown.isNaN() || kotlin.math.abs(m - shown) > SNAP_M) shown = m
        lastM = m
        lastT = tNanos
    }

    /** Moves [shown] to frame time [tNanos]; true when it moved enough to draw. */
    fun advance(tNanos: Long): Boolean {
        if (shown.isNaN() || lastT == 0L) return false
        val since = ((tNanos - lastT) / 1e9).coerceIn(0.0, MAX_AHEAD_S)
        val target = lastM + speed * since
        val dt = if (drawnT == 0L) 0.033 else ((tNanos - drawnT) / 1e9).coerceIn(0.0, 0.25)
        drawnT = tNanos
        // On at the car's speed, then a share of what is left to the target: at a steady speed the
        // drawing is on the car, and a fix that lands ahead or behind is eased in.
        val moved = if (since < MAX_AHEAD_S) shown + speed * dt else shown
        val next = moved + (target - moved) * (dt / EASE_S).coerceAtMost(1.0)
        if (kotlin.math.abs(next - shown) < 0.05) return false
        shown = next
        return true
    }

    companion object {
        const val SNAP_M = 150.0
        const val MAX_MPS = 70.0
        /** No fix for this long: the car is not moved further on a guess. */
        const val MAX_AHEAD_S = 1.5
        const val EASE_S = 0.35
    }
}

/**
 * The tilted view: the flat heading-up drawing laid on the ground and seen from behind and above
 * the car, [DEG] from straight down, as the drive's camera sees the map. [project] takes a point of
 * the flat drawing, in pixels right of and below the car, to the screen; [matrix] is the same as
 * a canvas transform (a plane seen in perspective is a homography, so four points fix it). The
 * horizon sits a little above the top edge, and the top edge is [TOP_M] ahead of the car.
 */
internal class Tilt(val carX: Float, val carY: Float) {
    private val rad = Math.toRadians(DEG)
    private val cosT = cos(rad).toFloat()
    private val sinT = sin(rad).toFloat()
    /** The eye's distance, in pixels: the horizon at [HORIZON] times the car's height above it. */
    private val eye = (carY * kotlin.math.tan(rad) * HORIZON).toFloat()
    /** Pixels per meter at the car. */
    val pxPerM: Float = (carY * eye / (TOP_M * (eye * cosT - carY * sinT))).toFloat()

    fun project(fx: Float, fy: Float): Offset {
        val z = -fy
        val depth = (eye + z * sinT).coerceAtLeast(eye * 0.02f)
        val k = eye / depth
        return Offset(carX + fx * k, carY - z * cosT * k)
    }

    /** How much smaller a thing standing at screen height [y] is than at the car. */
    fun scaleAt(y: Float): Float {
        // From y back to the distance ahead z: carY - y = z cos * eye / (eye + z sin).
        val up = carY - y
        val z = up * eye / (eye * cosT - up * sinT).coerceAtLeast(1e-3f)
        return (eye / (eye + z * sinT)).coerceIn(0.45f, 1f)
    }

    fun matrix(width: Float): android.graphics.Matrix {
        val h = carY
        val src = floatArrayOf(carX - width, carY, carX + width, carY, carX + width, carY - h, carX - width, carY - h)
        val dst = FloatArray(8)
        for (i in 0 until 4) {
            val p = project(src[2 * i] - carX, src[2 * i + 1] - carY)
            dst[2 * i] = p.x; dst[2 * i + 1] = p.y
        }
        return android.graphics.Matrix().apply { setPolyToPoly(src, 0, dst, 0, 4) }
    }

    companion object {
        const val DEG = 50.0
        const val HORIZON = 1.35
        const val TOP_M = 900.0
        /** The car's arrow, lying on the road, is drawn this much of its height. */
        const val FLATTEN = 0.7f
    }
}

/** How much of the route the sketch shows, in meters from the car. */
internal object SketchSpan {
    const val AHEAD_M = 700.0
    const val BEHIND_M = 250.0
}

/** The sketch's geometry, without Compose, so it can be tested. */
internal object RouteSketchMath {
    /** [p] in meters east and north of [origin]: flat over a few kilometers. */
    fun local(origin: LatLng, p: LatLng): Pair<Double, Double> {
        val x = (p.lng - origin.lng) * METERS_PER_DEGREE * cos(Math.toRadians(origin.lat))
        val y = (p.lat - origin.lat) * METERS_PER_DEGREE
        return x to y
    }

    /** The route's heading at [atM], degrees clockwise from north, from [HEADING_M] behind to
     *  [HEADING_M] ahead so a vertex at the car does not spin the drawing. Null on a point. */
    fun headingDeg(poly: List<LatLng>, cum: DoubleArray, atM: Double): Double? {
        val total = cum.last()
        val a = RouteProjection.pointAt(poly, cum, (atM - HEADING_M).coerceAtLeast(0.0))
        val b = RouteProjection.pointAt(poly, cum, (atM + HEADING_M).coerceAtMost(total))
        val (x, y) = local(a, b)
        if (x == 0.0 && y == 0.0) return null
        return Math.toDegrees(atan2(x, y))
    }

    /** The route from [fromM] to [toM] (clamped to its ends) as points. */
    fun stretch(poly: List<LatLng>, cum: DoubleArray, fromM: Double, toM: Double): List<LatLng> {
        val total = cum.last()
        val from = fromM.coerceIn(0.0, total); val to = toM.coerceIn(from, total)
        val out = ArrayList<LatLng>()
        out += RouteProjection.pointAt(poly, cum, from)
        for (i in poly.indices) if (cum[i] > from && cum[i] < to) out += poly[i]
        out += RouteProjection.pointAt(poly, cum, to)
        return out
    }

    /** A square [halfM] each way round [c], as a closed line: the map tiles it crosses are the
     *  tiles round the car. */
    fun box(c: LatLng, halfM: Double): List<LatLng> {
        val dLat = halfM / METERS_PER_DEGREE
        val dLng = halfM / (METERS_PER_DEGREE * cos(Math.toRadians(c.lat)).coerceAtLeast(0.2))
        return listOf(
            LatLng(c.lat - dLat, c.lng - dLng), LatLng(c.lat - dLat, c.lng + dLng), LatLng(c.lat + dLat, c.lng + dLng),
            LatLng(c.lat + dLat, c.lng - dLng), LatLng(c.lat - dLat, c.lng - dLng),
        )
    }

    /**
     * The traffic lights on the route from the car to [LIGHTS_AHEAD_M] ahead, as points on it:
     * each maneuver's [Maneuver.lightsBeforeM] counted back from where it sits on the line, and
     * [Maneuver.lightAtTurn] at it. The maneuver at [step] sits at the car's progress plus its
     * distance; the ones after it are found on the line after the one before.
     */
    fun lightsAhead(poly: List<LatLng>, cum: DoubleArray, maneuvers: List<Maneuver>, step: Int, traveledM: Double): List<LatLng> =
        marksAhead(poly, cum, maneuvers, step, traveledM, { it.lightsBeforeM }, { it.lightAtTurn })

    /** The stop signs the route stops at ahead, as [lightsAhead] finds the lights
     *  ([Maneuver.stopsBeforeM], [Maneuver.stopAtTurn]). */
    fun stopsAhead(poly: List<LatLng>, cum: DoubleArray, maneuvers: List<Maneuver>, step: Int, traveledM: Double): List<LatLng> =
        marksAhead(poly, cum, maneuvers, step, traveledM, { it.stopsBeforeM }, { it.stopAtTurn })

    private fun marksAhead(
        poly: List<LatLng>, cum: DoubleArray, maneuvers: List<Maneuver>, step: Int, traveledM: Double,
        before: (Maneuver) -> List<Double>, atTurn: (Maneuver) -> Boolean,
    ): List<LatLng> {
        val out = ArrayList<LatLng>()
        val end = traveledM + LIGHTS_AHEAD_M
        var prev = traveledM
        for (k in step.coerceAtLeast(0) until maneuvers.size) {
            val m = maneuvers[k]
            val at = RouteProjection.alongMeters(poly, cum, m.location, maxOffRouteM = 60.0, anchorM = prev) ?: break
            if (at < prev - 1.0) break
            for (b in before(m)) { val l = at - b; if (l in traveledM..end) out += RouteProjection.pointAt(poly, cum, l) }
            if (atTurn(m) && at in traveledM..end) out += RouteProjection.pointAt(poly, cum, at)
            if (at > end) break
            prev = at
        }
        return out
    }

    /** A side road's name, where it meets the route ([alongM] along it), to be drawn at [anchor]:
     *  a point on the side road [LABEL_OUT_M] from the junction. */
    class SideLabel(val name: String, val alongM: Double, val anchor: LatLng, val junction: LatLng)

    /**
     * The named roads that meet the route between [fromM] and [toM], one label per name (the
     * nearest junction to [fromM]). A line on the route for more than [ALONG_OWN_M] is the route's
     * own road and gets none; nor does a name the route's own lines carry.
     */
    fun sideLabels(poly: List<LatLng>, cum: DoubleArray, lines: List<NamedLine>, fromM: Double, toM: Double): List<SideLabel> {
        val stretch = stretch(poly, cum, fromM, toM)
        if (stretch.size < 2) return emptyList()
        val sCum = RouteProjection.cumulative(stretch)
        val base = fromM.coerceAtLeast(0.0)
        fun along(p: LatLng): Double? = RouteProjection.alongMeters(stretch, sCum, p, maxOffRouteM = JOIN_M)
        val own = HashSet<String>()
        val found = HashMap<String, SideLabel>()
        for (raw in lines) {
            if (raw.name.isBlank() || raw.link || raw.points.size < 2 || raw.cls in NOT_CAR) continue
            // Sampled every SAMPLE_M: a straight road in the tiles has points only at its ends.
            val line = raw.copy(points = sample(raw.points, SAMPLE_M))
            val near = line.points.map { along(it) }
            // On the route for more than ALONG_OWN_M: the route's own road, not a side road.
            val on = near.filterNotNull()
            if (on.size >= 2 && on.max() - on.min() > ALONG_OWN_M) { own += line.name; continue }
            val i = near.indexOfFirst { it != null }
            if (i < 0) continue
            val junction = line.points[i]
            // The point of the side road LABEL_OUT_M from the junction, away from the route.
            val away = line.points.withIndex().filter { near[it.index] == null }
                .minByOrNull { kotlin.math.abs(it.value.meters(junction) - LABEL_OUT_M) }?.value ?: continue
            val anchor = toward(junction, away, LABEL_OUT_M)
            val at = base + near[i]!!
            val prev = found[line.name]
            if (prev == null || at < prev.alongM) found[line.name] = SideLabel(line.name, at, anchor, junction)
        }
        return found.values.filter { it.name !in own }.sortedBy { it.alongM }.take(MAX_LABELS)
    }

    /** [points] with a point at least every [stepM] meters. */
    fun sample(points: List<LatLng>, stepM: Double): List<LatLng> {
        val out = ArrayList<LatLng>()
        for ((a, b) in points.zipWithNext()) {
            val n = (a.meters(b) / stepM).toInt().coerceAtLeast(1)
            for (i in 0 until n) out += LatLng(a.lat + (b.lat - a.lat) * i / n, a.lng + (b.lng - a.lng) * i / n)
        }
        out += points.last()
        return out
    }

    private fun LatLng.meters(o: LatLng): Double { val (x, y) = local(this, o); return kotlin.math.hypot(x, y) }

    /** The point [m] meters from [a] toward [b] (or [b] when it is nearer). */
    private fun toward(a: LatLng, b: LatLng, m: Double): LatLng {
        val d = a.meters(b)
        if (d <= m || d == 0.0) return b
        val f = m / d
        return LatLng(a.lat + (b.lat - a.lat) * f, a.lng + (b.lng - a.lng) * f)
    }

    /**
     * Sends the part of the line [xy] (x, y pairs, y down) that lies no more than [keepM] behind the car at
     * ([carX], [carY]) facing ([fx], [fy]) to [moveTo] and [lineTo], cut exactly where it crosses that limit.
     */
    fun clipBehind(
        xy: FloatArray, carX: Float, carY: Float, fx: Float, fy: Float, keepM: Float,
        moveTo: (Float, Float) -> Unit, lineTo: (Float, Float) -> Unit,
    ) {
        val n = xy.size / 2
        if (n < 2) return
        fun z(i: Int) = (xy[2 * i] - carX) * fx + (xy[2 * i + 1] - carY) * fy + keepM
        var open = false
        var zPrev = z(0)
        if (zPrev >= 0f) { moveTo(xy[0], xy[1]); open = true }
        for (i in 1 until n) {
            val zi = z(i)
            val inPrev = zPrev >= 0f; val inNow = zi >= 0f
            if (inPrev != inNow) {
                val t = zPrev / (zPrev - zi)
                val x = xy[2 * i - 2] + (xy[2 * i] - xy[2 * i - 2]) * t
                val y = xy[2 * i - 1] + (xy[2 * i + 1] - xy[2 * i - 1]) * t
                if (inNow) { moveTo(x, y); open = true } else { lineTo(x, y); open = false }
            }
            if (inNow && open) lineTo(xy[2 * i], xy[2 * i + 1])
            zPrev = zi
        }
    }

    /** The line [xy] (x, y pairs) whose points sit [along] meters along the route, cut at [atM]: the part before
     *  and the part after, both holding the point at [atM]. */
    fun splitAt(xy: FloatArray, along: FloatArray, atM: Float): Pair<FloatArray, FloatArray> {
        val n = along.size
        if (n < 2) return FloatArray(0) to xy
        if (atM <= along[0]) return FloatArray(0) to xy
        if (atM >= along[n - 1]) return xy to FloatArray(0)
        var k = 1
        while (k < n - 1 && along[k] <= atM) k++
        // atM lies between points k-1 and k.
        val span = along[k] - along[k - 1]
        val t = if (span <= 0f) 0f else (atM - along[k - 1]) / span
        val x = xy[2 * k - 2] + (xy[2 * k] - xy[2 * k - 2]) * t
        val y = xy[2 * k - 1] + (xy[2 * k + 1] - xy[2 * k - 1]) * t
        val before = FloatArray(2 * k + 2).also { System.arraycopy(xy, 0, it, 0, 2 * k); it[2 * k] = x; it[2 * k + 1] = y }
        val after = FloatArray(2 * (n - k) + 2).also { it[0] = x; it[1] = y; System.arraycopy(xy, 2 * k, it, 2, 2 * (n - k)) }
        return before to after
    }

    /** Paths, rail and the like: not drawn, so not named either. */
    private val NOT_CAR = setOf("path", "rail", "transit", "ferry", "aerialway", "bridleway", "cycleway", "pier")
    private const val JOIN_M = 25.0
    private const val ALONG_OWN_M = 60.0
    private const val SAMPLE_M = 20.0
    private const val LABEL_OUT_M = 45.0
    private const val MAX_LABELS = 16
    private const val HEADING_M = 25.0
    private const val METERS_PER_DEGREE = 111_320.0
}

/** Where the car sits, as a share of the height from the top: flat, and tilted. */
private const val CAR_AT = 0.68f
private const val CAR_AT_TILTED = 0.74f
private const val SHIFT_MS = 60_000L
private val SHIFTS = listOf(0 to 0, 3 to 0, 3 to 3, 0 to 3, -3 to 3, -3 to 0, -3 to -3, 0 to -3, 3 to -3)
/** About 30 frames a second while the car moves. */
private const val FRAME_MS = 28L
/** The scene is rebuilt after this much progress. */
private const val SCENE_STEP_M = 300.0
/** The route drawn ahead of the car, past the top edge so a bend comes in from above. */
private const val ROUTE_AHEAD_M = 1_400.0
/** The roads read round the car: a little past the corners of the screen in any direction. */
private const val ROADS_M = 1_100.0
/** Traffic lights looked for this far ahead. */
private const val LIGHTS_AHEAD_M = 1_200.0
/** In the tilted view, lines are cut off this far behind the car: well past the bottom edge (about 60 m) and
 *  well short of the eye (about 315 m behind, [Tilt.HORIZON] - 1 times [Tilt.TOP_M]). */
private const val CLIP_BEHIND_M = 150f
/** A side road's name stays this long on screen after the car passes it. */
private const val LABEL_BEHIND_M = 60.0
private val LABEL = Color(0xFF9AA0A6)
private val ROAD = Color(0xFF3C4043)
private val ROUTE = Color(0xFFB0B4B8)
private val ROUTE_OUTLINE = Color(0xFF5F6368)
private val MAJOR = setOf("motorway", "trunk", "primary", "secondary", "tertiary")
private val HIDDEN_SERVICE = setOf("parking_aisle", "driveway", "drive-through")
