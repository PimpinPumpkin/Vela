package app.vela.ui.place

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.vela.ui.motion.VelaMotion
import kotlin.math.abs

/**
 * Where a released sheet settles among [stops] (dp, any order), the one rule for every sheet. [from] is where the drag began
 * (NaN = unknown: the height now), [at] the height now, [vDp] the speed in dp/s (+ = finger down, the sheet shrinks).
 *
 * Faster than [VelaMotion.THROW_DPS]: the stop nearest to where [VelaMotion.COAST_S] at that speed would take it. Slower: the nearest stop; when that is the one
 * the drag began at, its neighbor once more than [commit] of the way there is done ([VelaMotion.COMMIT]; the results list has its own).
 */
internal fun sheetSettleTarget(stops: List<Float>, from: Float, at: Float, vDp: Float, commit: Float = VelaMotion.COMMIT): Float {
    val sorted = stops.sorted()
    fun nearest(h: Float) = sorted.minBy { abs(it - h) }
    if (abs(vDp) > VelaMotion.THROW_DPS) return nearest(at - vDp * VelaMotion.COAST_S)
    val start = nearest(if (from.isNaN()) at else from)
    val near = nearest(at)
    if (near != start) return near
    val next = (if (at > start) sorted.firstOrNull { it > start } else sorted.lastOrNull { it < start }) ?: return start
    return if (abs(at - start) > commit * abs(next - start)) next else start
}

/** How dark the screen above a sheet is at height [at], between its middle stop [low] and [full]: nothing until 80 % of the way, then evenly to 12 % black. */
internal fun sheetDim(at: Float, low: Float, full: Float): Float =
    if (full <= low) 0f
    else (((at - low) / (full - low) - VelaMotion.DIM_FROM) / (1f - VelaMotion.DIM_FROM)).coerceIn(0f, 1f) * VelaMotion.DIM

/** Darkens everything over this sheet's top edge by [dim], up to behind its round corners. Read in the draw only. */
internal fun Modifier.dimAbove(dim: () -> Float): Modifier = drawBehind {
    val a = dim()
    if (a > 0f) drawRect(Color.Black, Offset(0f, -4000.dp.toPx()), Size(size.width, 4028.dp.toPx()), alpha = a)
}

/** The one ride of a sheet: [VelaMotion.QUINTIC], [VelaMotion.SETTLE_MS] after a finger, [VelaMotion.STEP_MS] when a tap or the app moves it. */
internal suspend fun Animatable<Float, AnimationVector1D>.ride(target: Float, ms: Int = VelaMotion.SETTLE_MS) {
    animateTo(target, tween(ms, easing = VelaMotion.QUINTIC))
}
