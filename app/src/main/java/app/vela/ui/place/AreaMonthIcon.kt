package app.vela.ui.place

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.vela.core.area.MonthIconSpec
import app.vela.core.area.Precip

/** Google's month icon as a vector: a sun behind a rounded cloud with rain drops or snow flakes under it. Drawn on a 24 unit grid. */
@Composable
internal fun AreaMonthIcon(spec: MonthIconSpec, dark: Boolean, size: Dp = 20.dp, modifier: Modifier = Modifier) {
    val cloud = if (dark) Color(0xFFE8EAED) else Color(0xFFB8BDC4)
    val sun = if (dark) Color(0xFFFDD663) else Color(0xFFF9AB00)
    val drop = if (dark) Color(0xFF4FC3F7) else Color(0xFF1A73E8)
    val flake = if (dark) Color(0xFF8AB4F8) else Color(0xFF4A78C2)
    Canvas(modifier.size(size)) {
        val u = this.size.minDimension / 24f
        fun p(x: Float, y: Float) = Offset(x * u, y * u)
        val low = spec.precip != Precip.NONE
        val dy = if (low) -2.5f else 0f // lift the cloud to leave room for the precipitation
        if (spec.sun) {
            val c = if (spec.cloud) p(16.5f, 7f + dy / 2) else p(12f, 12f)
            val r = (if (spec.cloud) 3.3f else 5f) * u
            drawCircle(sun, r, c)
            val sw = 1.2f * u
            for (i in 0 until 8) {
                val a = Math.toRadians(i * 45.0)
                val (cx, sy) = kotlin.math.cos(a).toFloat() to kotlin.math.sin(a).toFloat()
                drawLine(sun, Offset(c.x + cx * (r + 1.2f * u), c.y + sy * (r + 1.2f * u)),
                    Offset(c.x + cx * (r + 2.6f * u), c.y + sy * (r + 2.6f * u)), sw, StrokeCap.Round)
            }
        }
        if (spec.cloud) {
            val big = !spec.sun
            val s = if (big) 1.12f else 1f
            fun q(x: Float, y: Float) = p(12f + (x - 12f) * s, 12f + dy + (y - 12f) * s)
            drawCircle(cloud, 4.2f * u * s, q(8.5f, 13.6f))
            drawCircle(cloud, 5f * u * s, q(13.2f, 11.6f))
            drawCircle(cloud, 3.4f * u * s, q(17.4f, 14.4f))
            drawRoundRect(cloud, q(5.2f, 13f), Size(14.6f * u * s, 4.6f * u * s), CornerRadius(2.3f * u * s))
        }
        when (spec.precip) {
            Precip.RAIN -> listOf(8f, 12f, 16f).take(spec.strength.coerceAtLeast(1)).forEach { x ->
                drawLine(drop, p(x + 0.8f, 18.6f), p(x - 0.4f, 22.2f), 1.5f * u, StrokeCap.Round)
            }
            Precip.SNOW -> {
                val pts = when (spec.strength) {
                    1 -> listOf(12f to 20.5f)
                    2 -> listOf(9f to 20.5f, 15f to 20.5f)
                    else -> listOf(8f to 19.2f, 12f to 19.2f, 16f to 19.2f, 10f to 22.4f, 14f to 22.4f, 18f to 22.4f)
                }
                pts.forEach { (x, y) -> flake(flake, p(x, y), if (spec.strength == 3) 0.9f * u else 1.3f * u) }
            }
            Precip.NONE -> Unit
        }
    }
}

private fun DrawScope.flake(color: Color, c: Offset, r: Float) {
    for (i in 0 until 3) {
        val a = Math.toRadians(i * 60.0 + 90.0)
        val v = Offset(kotlin.math.cos(a).toFloat() * r, kotlin.math.sin(a).toFloat() * r)
        drawLine(color, c - v, c + v, r * 0.38f + 0.4f, StrokeCap.Round)
    }
}
