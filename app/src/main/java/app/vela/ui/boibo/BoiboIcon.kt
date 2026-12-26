package app.vela.ui.boibo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The navigator's face: a self-drawn badge (theme-color disc, white nurse cross,
 * red-sugar accent dot). Deliberately NOT official character artwork - the safe
 * composition is name + theme color + our own mark (character bible, 規約結論).
 */
@Composable
fun BoiboNavigatorIcon(size: Dp = 48.dp, color: Color = BoiboCharacters.nurseRobo.color, modifier: Modifier = Modifier) {
    Box(modifier.size(size)) {
        Canvas(Modifier.fillMaxSize()) {
            val r = this.size.minDimension / 2f
            val c = Offset(this.size.width / 2f, this.size.height / 2f)
            // Disc with a soft top-light gradient in the character color.
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(color.copy(alpha = 0.75f), color, color.copy(alpha = 0.85f)),
                    start = Offset(c.x - r, c.y - r),
                    end = Offset(c.x + r, c.y + r),
                ),
                radius = r,
                center = c,
            )
            // White ring, like a nurse cap band.
            drawCircle(
                color = Color.White.copy(alpha = 0.9f),
                radius = r * 0.92f,
                center = c,
                style = Stroke(width = r * 0.07f),
            )
            // Nurse cross.
            val arm = r * 0.62f
            val thick = r * 0.34f
            val corner = CornerRadius(thick * 0.35f, thick * 0.35f)
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(c.x - thick / 2f, c.y - arm / 2f),
                size = Size(thick, arm),
                cornerRadius = corner,
            )
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(c.x - arm / 2f, c.y - thick / 2f),
                size = Size(arm, thick),
                cornerRadius = corner,
            )
            // 赤砂糖 accent dot, lower right.
            drawCircle(
                color = Color(0xFFD94F4F),
                radius = r * 0.16f,
                center = Offset(c.x + r * 0.58f, c.y + r * 0.58f),
            )
            drawCircle(
                color = Color.White,
                radius = r * 0.16f,
                center = Offset(c.x + r * 0.58f, c.y + r * 0.58f),
                style = Stroke(width = r * 0.05f),
            )
        }
    }
}
