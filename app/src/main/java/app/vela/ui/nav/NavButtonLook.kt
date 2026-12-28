package app.vela.ui.nav

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.vela.ui.MapButtonShape
import app.vela.ui.theme.isMapDark
import app.vela.ui.theme.wallpaperColorsInUse

/** What everything that floats over the drive map wears: the buttons, the Re-center pill, the voice slide-out and the speed box. */
internal object NavButtonLook {
    const val SIZE_DP = 56
    /** The glyph's box. A symbol's ink fills about two thirds of it, so the glyph reads at 23 dp on the 56 dp button. */
    val GLYPH = 34.dp
    val INK_LIGHT = Color(0xFF3C4043)
    val INK_DARK = Color(0xFFE8EAED)

    /** A one pixel rim and a soft glow on all sides, white by night and gray by day: a drop shadow does not show on a black
     *  map, and a black button without an edge melts into it. Strengths from the edge out, one per [GLOW_STEP]. */
    val GLOW_DARK = floatArrayOf(0.37f, 0.12f, 0.10f, 0.075f, 0.06f, 0.04f, 0.03f, 0.02f)
    val GLOW_LIGHT = floatArrayOf(0.9f, 0.38f, 0.25f, 0.14f, 0.08f, 0.03f, 0.01f)
    val GLOW_INK_LIGHT = Color(0xFFAAAAAA)
    const val GLOW_STEP = 1f / 1.75f

    /** The gap between two buttons of the drive's column. A landscape screen is too low for the wide one. */
    fun gap(landscape: Boolean): Dp = if (landscape) 10.dp else 19.7.dp
    /** The column's distance from the screen's right edge. */
    fun edge(landscape: Boolean): Dp = if (landscape) 16.dp else 20.dp

    fun column(landscape: Boolean): Arrangement.HorizontalOrVertical = Arrangement.spacedBy(gap(landscape))
}

/** Fill and glyph of a drive button: black with a light glyph on a dark map, white with a dark one on a light map, whatever
 *  the app's own theme is; the theme's colors with wallpaper colors on (Settings > Appearance). */
@Composable
internal fun navButtonFill(): Color =
    if (wallpaperColorsInUse()) MaterialTheme.colorScheme.primaryContainer else if (isMapDark()) Color.Black else Color.White

@Composable
internal fun navButtonInk(): Color =
    if (wallpaperColorsInUse()) MaterialTheme.colorScheme.onPrimaryContainer
    else if (isMapDark()) NavButtonLook.INK_DARK else NavButtonLook.INK_LIGHT

/** The glow round a button in the shape of Settings > Appearance > Map buttons. */
@Composable
internal fun Modifier.navButtonGlow(): Modifier =
    navGlow(isMapDark(), if (MapButtonShape.mode.value == MapButtonShape.SQUARE) MapButtonShape.SQUARE_CORNER else (NavButtonLook.SIZE_DP / 2).dp)

internal fun Modifier.navGlow(dark: Boolean, corner: Dp): Modifier = drawBehind {
    val px = density * NavButtonLook.GLOW_STEP
    (if (dark) NavButtonLook.GLOW_DARK else NavButtonLook.GLOW_LIGHT).forEachIndexed { i, a ->
        val out = (i + 0.5f) * px
        drawRoundRect(
            if (dark) Color.White else NavButtonLook.GLOW_INK_LIGHT, Offset(-out, -out), Size(size.width + 2 * out, size.height + 2 * out),
            CornerRadius(corner.toPx() + out), alpha = a, style = Stroke(px),
        )
    }
}
