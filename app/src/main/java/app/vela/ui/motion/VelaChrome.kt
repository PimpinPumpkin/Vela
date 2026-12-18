package app.vela.ui.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import app.vela.ui.place.SheetMotion
import kotlinx.coroutines.withContext

/**
 * Map chrome that stays COMPOSED while hidden (a companion of [ChromeVisible] in VelaMotion.kt, which unmounts after its exit).
 * [content] is always in the composition, so showing it again composes nothing from scratch: it fades and scales with
 * chromeAppear / chromeDisappear on the fixed motion scale (instant under "remove animations"), the progress read only in the
 * layer block and in one derived flag. Hidden (progress 0) it is measured but not placed and reports a 0 by 0 size, so it
 * takes no room, no touches, no D-pad focus and no accessibility node. One child. [afterSheet] uses the 300 ms return of
 * chrome that comes back when a sheet closes.
 */
@Composable
internal fun ChromeKept(
    visible: Boolean,
    modifier: Modifier = Modifier,
    afterSheet: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val progress = remember { Animatable(if (visible) 1f else 0f) }
    val placed by remember { derivedStateOf { progress.value > 0f } }
    LaunchedEffect(visible) {
        val target = if (visible) 1f else 0f
        if (progress.targetValue == target && !progress.isRunning) return@LaunchedEffect
        withContext(SheetMotion.Fixed) {
            val ms = VelaMotion.effectiveMs(
                if (!visible) VelaMotion.CHROME_OUT_MS else if (afterSheet) VelaMotion.CHROME_AFTER_SHEET_IN_MS else VelaMotion.CHROME_IN_MS,
                VelaMotion.animationsRemoved(context),
            )
            if (ms == 0) progress.snapTo(target)
            else progress.animateTo(target, tween(ms, easing = if (visible) VelaMotion.STANDARD_IN else VelaMotion.STANDARD_OUT))
        }
    }
    Layout(
        content = content,
        modifier = modifier.graphicsLayer {
            val p = progress.value
            val s = VelaMotion.CHROME_SCALE + (1f - VelaMotion.CHROME_SCALE) * p
            scaleX = s
            scaleY = s
            alpha = p
        },
    ) { measurables, constraints ->
        val ps = measurables.map { it.measure(constraints) }
        if (!placed) {
            layout(0, 0) { }
        } else {
            layout(ps.maxOfOrNull { it.width } ?: 0, ps.maxOfOrNull { it.height } ?: 0) { ps.forEach { it.place(0, 0) } }
        }
    }
}
