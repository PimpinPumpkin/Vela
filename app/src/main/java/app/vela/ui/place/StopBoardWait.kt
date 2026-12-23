package app.vela.ui.place

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** A departure board that is still being fetched: gray shapes in the places of its first lines, each a badge with a destination and the next time under it. [label] is what a screen reader says. */
@Composable
internal fun StopBoardWait(dim: Color, label: String) {
    val breath by rememberInfiniteTransition(label = "board").animateFloat(0.3f, 0.12f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "board")
    @Composable
    fun bar(w: Int, h: Int, corner: Int = 5) = Box(Modifier.size(w.dp, h.dp).graphicsLayer { alpha = breath }.clip(RoundedCornerShape(corner.dp)).background(dim))
    Column(Modifier.padding(top = 6.dp).semantics(mergeDescendants = true) { contentDescription = label }) {
        for (w in listOf(170, 130, 190)) {
            Column(Modifier.padding(vertical = 10.dp, horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { bar(44, 22, 6); bar(w, 18) }
                bar(110, 15)
            }
        }
    }
}
