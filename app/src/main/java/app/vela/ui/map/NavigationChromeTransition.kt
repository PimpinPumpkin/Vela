package app.vela.ui.map

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import app.vela.ui.HeldSnapshots
import app.vela.ui.PageTransitions
import app.vela.ui.motion.VelaMotion

/** Animate chrome only; MapView and the guidance session remain live across mode changes. */
@Composable
internal fun NavigationChromeTransition(state: MapUiState, content: @Composable BoxScope.(MapUiState) -> Unit) {
    val motion = PageTransitions.enabled.value
    val navigating = state.navigating
    val latestNavigating by rememberUpdatedState(navigating)
    // The animation is keyed by the mode alone; the chrome on its way out draws the last state of
    // its own mode (HeldSnapshots says why).
    val held = remember { HeldSnapshots<Boolean, MapUiState>() }
    held.put(navigating, state)
    AnimatedContent(
        targetState = navigating,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
            val enter = if (motion) fadeIn(tween(VelaMotion.BAR_MS, easing = VelaMotion.STANDARD_IN)) + slideInVertically(tween(VelaMotion.BAR_MS, easing = VelaMotion.STANDARD_IN)) { -it / 12 } else EnterTransition.None
            val exit = if (motion) fadeOut(tween(VelaMotion.BAR_MS, easing = VelaMotion.STANDARD_OUT)) + slideOutVertically(tween(VelaMotion.BAR_MS, easing = VelaMotion.STANDARD_OUT)) { -it / 12 } else ExitTransition.None
            (enter togetherWith exit).using(sizeTransform = null)
        },
        label = "navigation chrome",
    ) { shownMode ->
        val snapshot = if (shownMode == navigating) state else held[shownMode] ?: state
        DisposableEffect(shownMode) { onDispose { held.left(shownMode, latestNavigating) } }
        val interaction = if (shownMode == navigating) Modifier else Modifier
            .clearAndSetSemantics { }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        Box(Modifier.fillMaxSize().then(interaction)) { content(snapshot) }
    }
}
