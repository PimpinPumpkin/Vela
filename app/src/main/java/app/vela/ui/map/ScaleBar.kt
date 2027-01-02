package app.vela.ui.map

import android.graphics.RenderNode
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** The browse camera's zoom, told by the map on every move: [ScaleBar] shows itself when it changes, never for a pan (whose latitude changes the scale too). */
internal object ScaleBarZoom {
    val value = mutableDoubleStateOf(Double.NaN)

    fun note(zoom: Double) {
        if (value.doubleValue.isNaN() || kotlin.math.abs(zoom - value.doubleValue) > 0.005) value.doubleValue = zoom
    }
}

/** The bar's sizes, in dp, and times, in ms. */
internal object ScaleBarLook {
    const val MAX_W = 96f
    /** The line's middle in this box, and the box: labels of a 1.3 font still fit. */
    const val LINE_Y = 22f
    const val BOX_H = 46f
    /** Room at both ends for the line's round ends and the halo. */
    const val SLOP = 2f
    const val NOTCH = 10f
    const val STROKE = 1.5f
    const val HALO_STROKE = 3f
    const val TEXT_HALO = 1.5f
    const val TEXT_ABOVE = 5f
    const val TEXT_BELOW = 2f
    const val STAY_MS = 1500L
    const val FADE_MS = 1000
    /** From the screen's right edge to the line's end (beside the locate button), and from the navigation bar to its middle. */
    const val END = 80f
    const val BOTTOM = 38f
}

/**
 * The map's scale bar: one line ending at the right, feet or miles over it and meters or kilometers under it, each with a notch where
 * its round distance starts. It comes with a zoom, stays 1.5 s after it and fades out in 1 s.
 *
 * The box keeps ONE size and the bar changes only in the draw: it follows a pinch 16 times a second, and
 * laying out a new width and a new text each time cost the main thread 7 ms plus a second full redraw of the
 * window, inside the zoom's own 8.3 ms frames. [metersPerPixel] is read in the draw; composition runs only when a
 * round distance changes, a few times in a zoom. The bar follows while it is shown ([OwnNode]).
 */
@Composable
fun ScaleBar(
    metersPerPixel: () -> Double,
    dark: Boolean,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val fade = remember { Animatable(0f) }
    val shown by remember { derivedStateOf { fade.value > 0f } }
    LaunchedEffect(fade) {
        var last = Double.NaN
        snapshotFlow { ScaleBarZoom.value.doubleValue }.collectLatest { zoom ->
            val zoomed = !last.isNaN()
            last = zoom
            if (!zoomed) return@collectLatest // where the map opens
            fade.snapTo(1f)
            delay(ScaleBarLook.STAY_MS)
            fade.animateTo(0f, tween(ScaleBarLook.FADE_MS))
        }
    }
    // MapLibre's meters per pixel count its own pixels, one per dp: on a density 1.75 screen the bar came out 1.75 times too short.
    val pick by remember(metersPerPixel) {
        derivedStateOf { metersPerPixel().takeIf { it > 0.0 && it.isFinite() }?.let { niceScale(it * ScaleBarLook.MAX_W) } }
    }
    val (over, under) = pick ?: return
    val ink = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textAlign = android.graphics.Paint.Align.RIGHT } }
    val box = modifier.size((ScaleBarLook.MAX_W + 2 * ScaleBarLook.SLOP).dp, ScaleBarLook.BOX_H.dp)
        .graphicsLayer { alpha = fade.value }
        .semantics { if (shown) text = AnnotatedString("${over.second}, ${under.second}") }
    val draw: DrawScope.() -> Unit = {
        val d = density.density
        val sp = with(density) { 11.sp.toPx() }
        val y = ScaleBarLook.LINE_Y * d
        val end = size.width - ScaleBarLook.SLOP * d
        fun start(meters: Double) = end - (meters * d / metersPerPixel()).toFloat()
        val notch = ScaleBarLook.NOTCH * d
        val bar = Path().apply {
            moveTo(start(maxOf(over.first, under.first)), y); lineTo(end, y)
            moveTo(start(over.first), y); lineTo(start(over.first), y - notch)
            moveTo(start(under.first), y); lineTo(start(under.first), y + notch)
        }
        fun stroke(dp: Float) = Stroke(dp * d, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val halo = if (dark) Color(0xFF282A2D) else Color.White
        val line = if (dark) Color(0xFFE8EAED) else Color(0xFF3C4043)
        drawPath(bar, halo, style = stroke(ScaleBarLook.HALO_STROKE))
        drawPath(bar, line, style = stroke(ScaleBarLook.STROKE))
        fun label(s: String, baseline: Float) {
            ink.textSize = sp
            ink.color = halo.toArgb(); ink.style = android.graphics.Paint.Style.STROKE; ink.strokeWidth = kotlin.math.round(ScaleBarLook.TEXT_HALO * d)
            drawContext.canvas.nativeCanvas.drawText(s, end, baseline, ink)
            ink.color = line.toArgb(); ink.style = android.graphics.Paint.Style.FILL
            drawContext.canvas.nativeCanvas.drawText(s, end, baseline, ink)
        }
        label(over.second, y - ScaleBarLook.TEXT_ABOVE * d)
        label(under.second, y + sp + ScaleBarLook.TEXT_BELOW * d)
    }
    if (Build.VERSION.SDK_INT >= 29) OwnNode(box, { if (shown) metersPerPixel() else null }, draw) else Canvas(box, draw)
}

/**
 * [draw] in a render node of its own, recorded again whenever [follows] changes. A change drawn through Compose marks its whole view as
 * dirty, so every step of the bar redrew all the chrome over the map, 7 to 12 ms of the render thread on a slow phone, and a quarter
 * of these frames came late. A changed node that clips to its bounds marks only itself, and the system redraws only that part.
 */
@RequiresApi(29)
@Composable
private fun OwnNode(modifier: Modifier, follows: () -> Any?, draw: DrawScope.() -> Unit) {
    val view = LocalView.current
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val node = remember { RenderNode("scale bar").apply { setClipToBounds(true) } }
    val scope = remember { CanvasDrawScope() }
    val drawn = remember { arrayOf(Size.Zero) }
    fun record(size: Size) {
        drawn[0] = size
        val pad = 2 // the shadow and the round line ends reach a pixel over the box
        node.setPosition(-pad, -pad, kotlin.math.ceil(size.width).toInt() + pad, kotlin.math.ceil(size.height).toInt() + pad)
        val canvas = node.beginRecording()
        try {
            scope.draw(density, direction, androidx.compose.ui.graphics.Canvas(canvas), size) { translate(pad.toFloat(), pad.toFloat()) { draw() } }
        } finally {
            node.endRecording()
        }
    }
    Spacer(modifier.drawBehind {
        val canvas = drawContext.canvas.nativeCanvas
        // Unobserved: the state read here would bring back the redraw of the whole view.
        Snapshot.withoutReadObservation { if (canvas.isHardwareAccelerated) record(size) else draw() }
        if (canvas.isHardwareAccelerated) canvas.drawRenderNode(node)
    })
    LaunchedEffect(node, draw) {
        snapshotFlow(follows).collect {
            if (it == null || drawn[0] == Size.Zero) return@collect
            record(drawn[0])
            view.parent?.onDescendantInvalidated(view, view) // a frame without re-recording the view, as Compose does for a moved layer
        }
    }
}

/** 1, 2 and 5 times the powers of ten: feet to 2000 and then miles, meters to 500 and then kilometers. */
private val STEPS = doubleArrayOf(1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0)
private const val FEET_PER_METER = 3.28084

/** The largest round distances no wider than [maxMeters]: meters and label, feet or miles first, then meters or kilometers. */
internal fun niceScale(maxMeters: Double): Pair<Pair<Double, String>, Pair<Double, String>> {
    fun largest(max: Double, last: Double = 5000.0) = STEPS.lastOrNull { it <= max && it <= last } ?: STEPS[0]
    val feet = maxMeters * FEET_PER_METER
    val over = if (feet < 5280.0) largest(feet, 2000.0).let { it / FEET_PER_METER to "${it.toInt()} ft" }
    else largest(feet / 5280.0).let { it * 5280.0 / FEET_PER_METER to "${it.toInt()} mi" }
    val under = if (maxMeters < 1000.0) largest(maxMeters, 500.0).let { it to "${it.toInt()} m" }
    else largest(maxMeters / 1000.0).let { it * 1000.0 to "${it.toInt()} km" }
    return over to under
}
