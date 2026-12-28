package app.vela.ui.map

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** What the locate button shows. [Away]: the location dot, a tap goes to you. [Centered]: a compass, a tap turns the map the way
 *  the phone faces. [Heading]: the same compass on a teal button, a tap goes back to north up. */
internal enum class LocateMode { Away, Centered, Heading }

/** [following] is the map's follow (it sits on you), [heading] the heading follow. */
internal fun locateMode(following: Boolean, heading: Boolean): LocateMode = when {
    !following -> LocateMode.Away
    heading -> LocateMode.Heading
    else -> LocateMode.Centered
}

/** The locate button on the browse map: the parking button's size, 16 dp from the edge and over a sheet. */
internal val LOCATE_BUTTON_DP = 48.dp

internal object LocateLook {
    const val GLYPH_DP = 20f
    const val RING_STROKE_DP = 2f
    const val HOLE_R_DP = 1.35f
    /** The compass needle in the 20 dp glyph box: a parallelogram on the diagonal. */
    val NEEDLE_DP: List<Pair<Float, Float>> = listOf(14.2f to 5.5f, 7.5f to 7.5f, 5.80f to 14.50f, 12.50f to 12.50f)
    const val AWAY_DISC_DP = 32f
    const val AWAY_RING_DP = 14f
    const val AWAY_DOT_DP = 10f

    const val FACE_HEADING_DARK = 0xFF014F5A.toInt()
    const val FACE_HEADING_LIGHT = 0xFFA9DDE9.toInt()
    const val INK_HEADING_DARK = 0xFFD2F6FF.toInt()
    const val INK_HEADING_LIGHT = 0xFF002025.toInt()
    const val DISC_AWAY_DARK = 0xFF3C4658.toInt()
    const val DISC_AWAY_LIGHT = 0xFFE3EBFE.toInt()
    const val DOT_BLUE = 0xFF0D53FF.toInt()
    const val DOT_RING_DARK = 0xFFE3E3E3.toInt()
    const val DOT_RING_LIGHT = 0xFFFFFFFF.toInt()
}

/** The button's face: the other map buttons' own, teal (or the wallpaper's primary color) while the map follows the heading. */
@Composable
internal fun locateFace(dark: Boolean, following: Boolean): Color = when {
    locateMode(following, HeadingFollow.on.value) != LocateMode.Heading -> mapButtonColor(dark)
    app.vela.ui.theme.wallpaperColorsInUse() -> MaterialTheme.colorScheme.primary
    else -> Color(if (dark) LocateLook.FACE_HEADING_DARK else LocateLook.FACE_HEADING_LIGHT)
}

/** The glyph for the button's [LocateMode] on [face]; [ink] is the other map buttons' glyph color. */
@Composable
internal fun LocateGlyphs(dark: Boolean, following: Boolean, face: Color, ink: Color, description: String) {
    val wallpaper = app.vela.ui.theme.wallpaperColorsInUse()
    val headingInk = if (wallpaper) MaterialTheme.colorScheme.onPrimary else Color(if (dark) LocateLook.INK_HEADING_DARK else LocateLook.INK_HEADING_LIGHT)
    Crossfade(
        locateMode(following, HeadingFollow.on.value), Modifier.semantics { contentDescription = description },
        animationSpec = tween(150), label = "locateGlyph",
    ) { m ->
        Canvas(Modifier.size(LocateLook.AWAY_DISC_DP.dp)) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val r = LocateLook.GLYPH_DP / 2f * density
            val hole = LocateLook.HOLE_R_DP * density
            when (m) {
                // Blue, as the dot it sends you back to is. With wallpaper colors the button's own ink.
                LocateMode.Away -> {
                    if (!wallpaper) drawCircle(Color(if (dark) LocateLook.DISC_AWAY_DARK else LocateLook.DISC_AWAY_LIGHT), LocateLook.AWAY_DISC_DP / 2f * density, c)
                    drawCircle(if (wallpaper) ink else Color(if (dark) LocateLook.DOT_RING_DARK else LocateLook.DOT_RING_LIGHT), LocateLook.AWAY_RING_DP / 2f * density, c)
                    drawCircle(if (wallpaper) face else Color(LocateLook.DOT_BLUE), LocateLook.AWAY_DOT_DP / 2f * density, c)
                }
                LocateMode.Centered -> {
                    val stroke = LocateLook.RING_STROKE_DP * density
                    drawCircle(ink, r - stroke / 2f, c, style = Stroke(stroke))
                    drawNeedle(c, ink)
                    drawCircle(face, hole, c)
                }
                LocateMode.Heading -> {
                    drawCircle(headingInk, r, c)
                    drawNeedle(c, face)
                    drawCircle(headingInk, hole, c)
                }
            }
        }
    }
}

private fun DrawScope.drawNeedle(center: Offset, color: Color) {
    val k = density
    val half = LocateLook.GLYPH_DP / 2f
    val p = Path()
    LocateLook.NEEDLE_DP.forEachIndexed { i, (x, y) ->
        val o = Offset(center.x + (x - half) * k, center.y + (y - half) * k)
        if (i == 0) p.moveTo(o.x, o.y) else p.lineTo(o.x, o.y)
    }
    p.close()
    drawPath(p, color)
}
