package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import app.vela.core.model.LatLng

/**
 * How the map follows a walk. A drive's camera goes by speed and by the next turn, which on foot left it close, turning with every jog of
 * the sidewalk. A walk keeps one distance from start to end, looks along the way instead of along the line under the feet, and shows
 * the walker as a dot, since there is no vehicle to draw.
 */
internal object WalkView {
    /** Heading up, and from above with north up. */
    const val ZOOM = 16.8
    const val ZOOM_NORTH = 14.6
    /** The dot's height on the screen, from the top; [ABOVE_BAR] of the height over a bottom bar that reaches higher. */
    const val DOT_Y = 0.777
    private const val ABOVE_BAR = 0.05
    private const val PAD_NORTH = 0.05

    /** The camera looks from this far behind the walker to this far ahead: a sidewalk's jog at a crossing, 3 to 5 m to the side, then
     *  turns the map by a few degrees and not by 90 and back. */
    const val LOOK_BACK_M = 10.0
    const val LOOK_AHEAD_M = 20.0
    /** The camera's own ease, s: at walking pace nothing needs a quick one. */
    const val EASE_S = 1.2f

    fun zoom(northUp: Boolean): Double = if (northUp) ZOOM_NORTH else ZOOM

    /** The camera's top padding, a share of the map's height, that stands the dot at [DOT_Y]. [barTopPx] is the bottom bar's top, 0 or less
     *  while it is not measured. */
    fun pad(barTopPx: Double, heightPx: Double, northUp: Boolean): Double {
        if (northUp) return PAD_NORTH
        val y = if (barTopPx > 0.0 && barTopPx <= heightPx) minOf(DOT_Y, barTopPx / heightPx - ABOVE_BAR) else DOT_Y
        return (2.0 * y - 1.0).coerceAtLeast(0.0)
    }

    /** Degrees from [back] to [ahead], [otherwise] when they are one point. */
    fun look(back: LatLng, ahead: LatLng, otherwise: Double): Double {
        val x = (ahead.lng - back.lng) * Math.cos(Math.toRadians(back.lat))
        val y = ahead.lat - back.lat
        return if (Math.hypot(x, y) < 1e-6) otherwise else (Math.toDegrees(Math.atan2(x, y)) + 360.0) % 360.0
    }

    val DISC = Color(0xCF1459E4)
    val DOT = Color(0xFFD5DDFC)
    val BEAM = Color(0x4D5B8DEF)
    const val DOT_R_DP = 14.6f
    const val DISC_R_DP = 31.6f
    private const val BREATH_DP = 5f
    const val BREATH_MS = 1250
    const val BEAM_R_DP = 51.6f
    const val BEAM_HALF_DEG = 24.0

    /** The disc's radius at [phase] 0..1 of a breath: quick through the small end, slow over the large one. */
    fun discDp(phase: Float): Float = DISC_R_DP + BREATH_DP * kotlin.math.sin(Math.PI * phase).toFloat()

    /** The dot as a picture, for the moments the map draws it itself (a panned camera). */
    fun bitmap(density: Float): Bitmap {
        val r = DISC_R_DP * density
        val size = (2 * r).toInt() + 2
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG)
        c.drawCircle(size / 2f, size / 2f, r, ink.apply { color = 0xCF1459E4.toInt() })
        c.drawCircle(size / 2f, size / 2f, DOT_R_DP * density, ink.apply { color = 0xFFD5DDFC.toInt() })
        return bmp
    }
}

/** The walker over a following camera: a dot on a disc that breathes, both flat on the ground ([squash]). With north up a soft beam shows
 *  which way the way goes ([turn], against the camera); heading up that is always straight ahead. Drawn in the draw phase alone. */
@Composable
internal fun WalkDot(x: State<Float>, y: State<Float>, squash: State<Float>, turn: State<Float>, northUp: Boolean) {
    val breath by rememberInfiniteTransition(label = "walkDot").animateFloat(
        0f, 1f, infiniteRepeatable(tween(WalkView.BREATH_MS, easing = LinearEasing), RepeatMode.Restart), label = "walkDotBreath",
    )
    Canvas(Modifier.fillMaxSize()) {
        val c = Offset(x.value, y.value)
        fun onGround(color: Color, rDp: Float) {
            val r = rDp.dp.toPx()
            drawOval(color, Offset(c.x - r, c.y - r * squash.value), Size(2 * r, 2 * r * squash.value))
        }
        if (northUp) {
            val len = WalkView.BEAM_R_DP.dp.toPx()
            val side = len * kotlin.math.tan(Math.toRadians(WalkView.BEAM_HALF_DEG)).toFloat()
            val beam = Path().apply { moveTo(c.x, c.y); lineTo(c.x - side, c.y - len); lineTo(c.x + side, c.y - len); close() }
            rotate(turn.value, c) { drawPath(beam, WalkView.BEAM) }
        }
        onGround(WalkView.DISC, WalkView.discDp(breath))
        onGround(WalkView.DOT, WalkView.DOT_R_DP)
    }
}
