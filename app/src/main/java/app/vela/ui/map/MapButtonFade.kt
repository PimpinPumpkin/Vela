package app.vela.ui.map

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import app.vela.ui.motion.VelaMotion

/**
 * Map buttons that fade in as they appear and out as they leave, instead of cutting (SPEC 10.1). The layer covers the whole
 * map, so the buttons inside keep their own alignment; it takes no touches. Faded out, [content] leaves the composition.
 * The fade is read in the draw only and runs on Compose's clock, so "Remove animations" makes it instant.
 */
@Composable
internal fun BoxScope.MapButtonFade(visible: Boolean, content: @Composable BoxScope.() -> Unit) {
    val progress = remember { Animatable(if (visible) 1f else 0f) }
    val fading by remember { derivedStateOf { progress.value > 0f } }
    LaunchedEffect(visible) {
        progress.animateTo(
            if (visible) 1f else 0f,
            if (visible) tween(VelaMotion.CHROME_IN_MS, easing = VelaMotion.STANDARD_IN)
            else tween(VelaMotion.CHROME_OUT_MS, easing = LinearEasing),
        )
    }
    if (visible || fading) {
        Box(
            Modifier.matchParentSize().graphicsLayer {
                alpha = progress.value
                // A plain alpha below 1 draws the whole screen offscreen first.
                compositingStrategy = CompositingStrategy.ModulateAlpha
            },
            content = content,
        )
    }
}
