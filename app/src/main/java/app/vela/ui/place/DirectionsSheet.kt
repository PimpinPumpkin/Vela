package app.vela.ui.place

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** The route picker's heights, lowest first: the title over the action bar, the route's summary, the turn list. */
internal enum class RouteStop { BAR, SUMMARY, FULL }

/** The stop a tap on the handle goes to: the next one up, and from the top back to the summary. */
internal fun routeSheetTap(stop: RouteStop): RouteStop = if (stop == RouteStop.SUMMARY) RouteStop.FULL else RouteStop.SUMMARY

/**
 * Where a released sheet settles among the heights [bar], [summary] and [full] (dp). [from] is where the drag began, [at] the
 * height now, [vDp] the speed in dp/s (down is positive). A throw goes to the stop nearest to where [COAST_S] at that speed
 * would take it. A slow release goes to the nearest stop, or to the neighbor of the one it began at once a fifth of the way
 * there is done.
 */
internal fun routeSheetRelease(bar: Float, summary: Float, full: Float, from: Float, at: Float, vDp: Float): RouteStop {
    val stops = listOf(bar to RouteStop.BAR, summary to RouteStop.SUMMARY, full to RouteStop.FULL)
    fun nearest(h: Float) = stops.minBy { abs(it.first - h) }
    if (abs(vDp) > THROW_DPS) return nearest(at - vDp * COAST_S).second
    val start = nearest(from)
    val near = nearest(at)
    if (near.second != start.second) return near.second
    val next = stops.getOrNull(start.second.ordinal + if (at > start.first) 1 else -1) ?: return start.second
    return if (abs(at - start.first) > COMMIT * abs(next.first - start.first)) next.second else start.second
}

private const val THROW_DPS = 400f
private const val COAST_S = 0.3f
private const val COMMIT = 0.2f

private val EASE_OUT = Easing { t -> 1f - (1f - t).let { it * it * it * it * it } }
private const val SETTLE_MS = 500
private const val STEP_MS = 150

/**
 * How far the route picker's sheet is open, in px from its summary: 0 there, below it to the bar, above it to the turn list.
 * The finger moves it 1:1, a release settles it, and at rest it stands at its stop, whatever that measures. Read [at] in
 * layout or draw, so a drag composes nothing.
 */
@Stable
internal class RouteSheet(private val scope: CoroutineScope, private val density: Float) {
    var stop by mutableStateOf(RouteStop.SUMMARY)
        private set

    /** What lies between the title and the action bar at the summary, px. */
    var low by mutableIntStateOf(0)
    /** The room for the turn list, and its own height once measured, px. */
    var room by mutableIntStateOf(0)
    var content by mutableIntStateOf(Int.MAX_VALUE)

    private var px by mutableFloatStateOf(Float.NaN) // NaN: at rest
    private var from = Float.NaN
    private var job: Job? = null

    val resting: Boolean get() = px.isNaN()

    fun stopPx(s: RouteStop): Float = when (s) {
        RouteStop.BAR -> -low.toFloat()
        RouteStop.SUMMARY -> 0f
        RouteStop.FULL -> minOf(room, content).toFloat()
    }

    fun at(): Float = if (px.isNaN()) stopPx(stop) else px

    fun dragBy(dyPx: Float) {
        job?.cancel()
        val now = at()
        if (from.isNaN()) from = stopPx(stop) // caught on its way: from the stop it was going to
        px = (now - dyPx).coerceIn(stopPx(RouteStop.BAR), stopPx(RouteStop.FULL))
    }

    fun release(velocityPx: Float) {
        val start = if (from.isNaN()) stopPx(stop) else from
        goTo(
            routeSheetRelease(stopPx(RouteStop.BAR) / density, 0f, stopPx(RouteStop.FULL) / density, start / density, at() / density, velocityPx / density),
            SETTLE_MS,
        )
    }

    fun goTo(s: RouteStop, ms: Int = STEP_MS) {
        job?.cancel()
        from = Float.NaN
        val a = at()
        stop = s
        if (a == stopPx(s)) { px = Float.NaN; return }
        px = a
        job = scope.launch {
            // Toward the stop as it measures now: the summary's lines may still change on the way.
            animate(0f, 1f, animationSpec = tween(ms, easing = EASE_OUT)) { p, _ -> px = a + (stopPx(s) - a) * p }
            px = Float.NaN
        }
    }
}

/** The part between the title and the action bar: covered from below on the way to the bar, never measured again for it. */
internal fun Modifier.aboveBar(sheet: RouteSheet): Modifier = clipToBounds().layout { m, c ->
    val pl = m.measure(c)
    val at = sheet.at()
    if (at <= 0f) sheet.low = pl.height
    layout(pl.width, (pl.height + minOf(at, 0f)).roundToInt().coerceIn(0, pl.height)) { pl.place(0, 0) }
}

/** The turn list and what stands over it: laid out once for the open sheet and uncovered as it opens. */
internal fun Modifier.uncovered(sheet: RouteSheet): Modifier = clipToBounds().layout { m, c ->
    val pl = m.measure(c.copy(minHeight = 0, maxHeight = minOf(c.maxHeight, sheet.room).coerceAtLeast(0)))
    layout(pl.width, sheet.at().roundToInt().coerceIn(0, pl.height)) { pl.place(0, 0) }
}

/** The summary while the route is still looked up: the mode tab's time when it is known, and bars where the lines will stand, so the sheet keeps its height. */
@Composable
internal fun RouteWaiting(time: String?, label: String, ink: Color, dim: Color) {
    val breath by rememberInfiniteTransition(label = "route").animateFloat(0.35f, 0.15f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "route")
    @Composable
    fun bar(w: Int, h: Int) = Box(Modifier.size(w.dp, h.dp).graphicsLayer { alpha = breath }.clip(RoundedCornerShape(5.dp)).background(dim))
    Column(Modifier.semantics(mergeDescendants = true) { contentDescription = label }) {
        if (time != null) Text(time, color = ink, fontWeight = FontWeight.Medium, fontSize = 22.sp)
        else { Spacer(Modifier.height(4.dp)); bar(96, 20); Spacer(Modifier.height(5.dp)) }
        Spacer(Modifier.height(6.dp))
        bar(210, 14)
        Spacer(Modifier.height(18.dp))
        bar(150, 16)
        Spacer(Modifier.height(10.dp))
    }
}
