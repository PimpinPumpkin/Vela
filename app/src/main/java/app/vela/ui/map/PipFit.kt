package app.vela.ui.map

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Lines and size for a text of the drive's small window: one line at full size, else up to [maxLines] at full size, else smaller in
 *  steps of 4% down to [least]. What does not fit then ends in dots. */
internal fun pipFit(maxLines: Int, least: Float, fits: (lines: Int, scale: Float) -> Boolean): Pair<Int, Float> {
    if (fits(1, 1f)) return 1 to 1f
    var percent = 100
    val floor = (least * 100).toInt()
    while (percent > floor && !fits(maxLines, percent / 100f)) percent = (percent - 4).coerceAtLeast(floor)
    return maxLines to percent / 100f
}

/**
 * [text] in the small window, sized to the window's width less [taken] (what stands beside it). The width comes from the window and not
 * from a layout pass, so it is right in the first frame and can stand in a row that asks for its smallest height.
 */
@Composable
internal fun PipFitText(text: String, style: TextStyle, taken: Dp, maxLines: Int = 1) {
    val measurer = rememberTextMeasurer()
    val base = LocalTextStyle.current.merge(style)
    val room = with(LocalDensity.current) { (LocalConfiguration.current.screenWidthDp.dp - taken).roundToPx() }.coerceAtLeast(1)
    val (lines, scale) = remember(text, base, room, maxLines) {
        pipFit(maxLines, least = if (maxLines > 1) 0.8f else 0.6f) { lines, scale ->
            val s = base.copy(fontSize = base.fontSize * scale, lineHeight = base.lineHeight * scale)
            if (lines == 1) measurer.measure(text, s, maxLines = 1, softWrap = false).size.width <= room
            else !measurer.measure(text, s, maxLines = lines, constraints = Constraints(maxWidth = room)).hasVisualOverflow
        }
    }
    Text(text, style = base, fontSize = base.fontSize * scale, lineHeight = base.lineHeight * scale, maxLines = lines, softWrap = lines > 1, overflow = TextOverflow.Ellipsis)
}
