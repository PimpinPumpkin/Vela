package app.vela.ui.place

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import android.provider.Settings
import androidx.compose.ui.MotionDurationScale
import app.vela.core.safety.RelativeBand
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * The holographic barrier tape behind the place sheet's safety row, drawn only for the row's worst state ([shows]). One
 * diagonal translucent yellow band across the card with a soft glow on its long edges, very faint scanlines, and the
 * repeating small monospace line "CAUTION · AREA ALERT ·" along it. Decorative: it is drawn behind the content in the draw
 * phase, carries no semantics, and the row's spoken label is unchanged. The numbers below are the only source of the drawing
 * and of the contrast test, so the title's worst-case backdrop is computed from the same alphas that are painted.
 */
internal object SafetyTape {
    /** The band's angle in degrees, rising to the right (the owner's mockup, P2). */
    const val ANGLE_DEG = 4f

    /** The band is 20 dp thick; its glow reaches 7 dp beyond each long edge; scanlines every 3 dp. */
    const val BAND_DP = 20f
    const val GLOW_DP = 7f
    const val SCAN_STEP_DP = 3f

    /** The tape text is 8 sp monospace bold; one unit repeats along the band. */
    const val TEXT_SP = 8f

    /** The one-time shimmer sweep along the band when the row first appears; skipped when the system removes animations. */
    const val SHIMMER_MS = 800

    /**
     * Alphas and colors of one theme. [fill] is the band, [edge] a 1 dp line on each long edge, [glow] the soft light outside
     * them, [scan] the scanlines, [text] the tape text, [shimmer] the sweep. [titleMuch] is the title on a "N times the national
     * average" row and [titleHigh] on an absolute "High crime" row, each at least 4.5:1 on every backdrop in [worstCaseBackdrops].
     */
    class Look(
        val fill: Float, val edge: Float, val glow: Float, val scan: Float, val scanColor: Int,
        val text: Float, val textColor: Int, val shimmer: Float, val shimmerColor: Int,
        val titleMuch: Int, val titleHigh: Int,
    )

    private val YELLOW = 0xFFFFD400.toInt()

    /** Light: the band 18% with a 22% edge; the two titles are a step deeper than the plain row's so they hold 4.5:1 on the band. */
    val LIGHT = Look(
        fill = 0.18f, edge = 0.22f, glow = 0.12f, scan = 0.04f, scanColor = 0xFF966E00.toInt(),
        text = 0.14f, textColor = 0xFF8C6400.toInt(), shimmer = 0.35f, shimmerColor = 0xFFFFFFFF.toInt(),
        titleMuch = 0xFF9A3B00.toInt(), titleHigh = 0xFFA8201A.toInt(),
    )

    /** Dark and AMOLED (the card is the same #1A2122): about a third of the light alphas, so a lit band reads without glare and the pastel titles keep their contrast. */
    val DARK = Look(
        fill = 0.06f, edge = 0.07f, glow = 0.05f, scan = 0.02f, scanColor = YELLOW,
        text = 0.05f, textColor = YELLOW, shimmer = 0.03f, shimmerColor = YELLOW,
        titleMuch = 0xFFFF8A3D.toInt(), titleHigh = 0xFFF2B8B5.toInt(),
    )

    fun look(dark: Boolean): Look = if (dark) DARK else LIGHT

    /**
     * THE RULE, in one place: the tape shows only on the row's worst state. A comparison row ([neutral], a relative title)
     * shows it for [RelativeBand.MUCH_HIGHER] alone, the "N times the national average" rows, which start at ratio
     * [RelativeBand.HIGHER_BELOW] (2.5); an absolute row shows it for [ShownLevel.HIGH] alone. Never on Lower, About, Higher,
     * Moderate or Low, and never on a row with no level (a comparison row with no band).
     */
    fun shows(level: ShownLevel, neutral: Boolean, band: RelativeBand?): Boolean =
        if (neutral) band == RelativeBand.MUCH_HIGHER else level == ShownLevel.HIGH

    /** The title color on a tape row: the comparison orange for a [neutral] row, the red for an absolute High. */
    fun titleArgb(neutral: Boolean, dark: Boolean): Int = look(dark).let { if (neutral) it.titleMuch else it.titleHigh }

    private fun over(bg: Int, fg: Int, a: Float): Int {
        fun ch(shift: Int): Int = (((bg shr shift) and 0xFF) * (1 - a) + ((fg shr shift) and 0xFF) * a).roundToInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /**
     * The opaque colors the title can sit on, each a stack of what is painted at one spot of the band: band + scanline + tape text
     * (+ the shimmer), band + edge line + scanline (+ the shimmer), and the glow with an edge line. The edge lines lie on the band's
     * border, where the tape text never reaches, so those two are not stacked.
     */
    fun worstCaseBackdrops(dark: Boolean): List<Int> {
        val l = look(dark)
        val card = infoCardFill(dark).toArgb()
        val band = over(card, YELLOW, l.fill)
        val textSpot = over(over(band, l.scanColor, l.scan), l.textColor, l.text)
        val edgeSpot = over(over(band, YELLOW, l.edge), l.scanColor, l.scan)
        val glowSpot = over(over(card, YELLOW, l.glow), YELLOW, l.edge)
        return listOf(textSpot, over(textSpot, l.shimmerColor, l.shimmer), edgeSpot, over(edgeSpot, l.shimmerColor, l.shimmer), glowSpot)
    }
}

/**
 * Draws the tape behind the content (put it right after the card's background, inside its clip). Everything is drawn in the
 * draw phase: the sweep progress is read inside the draw lambda, so the shimmer invalidates the draw only and never recomposes.
 * With the system "remove animations" setting on, the sweep starts finished and nothing moves.
 */
@Composable
internal fun Modifier.safetyTape(dark: Boolean, text: String): Modifier {
    val look = SafetyTape.look(dark)
    val context = LocalContext.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val unit = remember(text, density.density, density.fontScale) {
        measurer.measure(
            "$text  ",
            TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = SafetyTape.TEXT_SP.sp, letterSpacing = 0.8.sp),
            softWrap = false, maxLines = 1,
        )
    }
    val animationsOff = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)
    val sweep = remember { Animatable(if (animationsOff) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (sweep.value < 1f) {
            val fixedScale = object : MotionDurationScale { override val scaleFactor: Float get() = 1f }
            withContext(fixedScale) { sweep.animateTo(1f, tween(SafetyTape.SHIMMER_MS, easing = LinearOutSlowInEasing)) }
        }
    }
    return this.drawBehind { drawTape(look, unit, sweep.value) }
}

private fun DrawScope.drawTape(look: SafetyTape.Look, unit: TextLayoutResult, sweep: Float) {
    val d = density
    val bandH = SafetyTape.BAND_DP * d
    val glowH = SafetyTape.GLOW_DP * d
    val hairline = maxOf(1f, d)
    val cosA = cos(Math.toRadians(SafetyTape.ANGLE_DEG.toDouble())).toFloat()
    val margin = 24f * d
    val len = size.width / cosA + 2 * margin
    val x0 = -margin
    val top = size.height / 2f - bandH / 2f
    val yellow = Color(0xFFFFD400)
    // Counter-clockwise about the card's left edge midpoint: the band rises to the right.
    rotate(-SafetyTape.ANGLE_DEG, Offset(0f, size.height / 2f)) {
        val total = bandH + 2 * glowH
        val g = glowH / total
        drawRect(
            Brush.verticalGradient(
                0f to yellow.copy(alpha = 0f), g to yellow.copy(alpha = look.glow),
                g to yellow.copy(alpha = look.fill), 1f - g to yellow.copy(alpha = look.fill),
                1f - g to yellow.copy(alpha = look.glow), 1f to yellow.copy(alpha = 0f),
                startY = top - glowH, endY = top - glowH + total,
            ),
            topLeft = Offset(x0, top - glowH), size = Size(len, total),
        )
        val scan = Color(look.scanColor).copy(alpha = look.scan)
        var y = top + SafetyTape.SCAN_STEP_DP * d / 2f
        while (y < top + bandH) {
            drawRect(scan, Offset(x0, y), Size(len, maxOf(1f, d * 0.5f)))
            y += SafetyTape.SCAN_STEP_DP * d
        }
        val textColor = Color(look.textColor).copy(alpha = look.text)
        val ty = size.height / 2f - unit.size.height / 2f
        var tx = x0
        while (tx < x0 + len) {
            drawText(unit, color = textColor, topLeft = Offset(tx, ty))
            tx += unit.size.width
        }
        val edge = yellow.copy(alpha = look.edge)
        drawRect(edge, Offset(x0, top), Size(len, hairline))
        drawRect(edge, Offset(x0, top + bandH - hairline), Size(len, hairline))
        if (sweep > 0f && sweep < 1f) {
            val sw = 72f * d
            val cx = x0 - sw + (len + 2 * sw) * sweep
            val shimmer = Color(look.shimmerColor)
            drawRect(
                Brush.horizontalGradient(
                    listOf(shimmer.copy(alpha = 0f), shimmer.copy(alpha = look.shimmer), shimmer.copy(alpha = 0f)),
                    startX = cx - sw, endX = cx + sw,
                ),
                topLeft = Offset(cx - sw, top), size = Size(2 * sw, bandH),
            )
        }
    }
}
