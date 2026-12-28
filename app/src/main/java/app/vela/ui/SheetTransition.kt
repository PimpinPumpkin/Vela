package app.vela.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.graphicsLayer
import app.vela.ui.motion.VelaMotion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics

internal val LocalSheetActive = androidx.compose.runtime.compositionLocalOf { true }

/** How far this sheet is from standing: 0 at rest, 1 gone, running while it comes or goes. Read it in the draw only. */
internal val LocalSheetUnder = androidx.compose.runtime.staticCompositionLocalOf<() -> Float> { { 0f } }

/** Retains the outgoing snapshot until it has slid away, including after model data is cleared. */
@Composable
internal fun <T> SheetTransition(
    targetState: T,
    contentKey: (T) -> Any?,
    animateContent: (T) -> Boolean,
    onBack: (() -> Unit)? = null,
    animateChange: (T, T) -> Boolean = { _, _ -> true },
    // A pair of sheets with a movement of its own; null keeps the slide. The flag: a Back gesture has
    // already carried the first one off.
    transform: ((T, T, Boolean) -> ContentTransform?)? = null,
    content: @Composable BoxScope.(T) -> Unit,
) {
    val enabled = PageTransitions.enabled.value
    val key = contentKey(targetState)
    val gesture = remember(key) { SheetBackProgress() }
    val scope = rememberCoroutineScope()
    val latestBack by rememberUpdatedState(onBack)
    val latestKey by rememberUpdatedState(key)
    // The animation is keyed by the content key alone; each key's last snapshot and gesture are
    // held here (HeldSnapshots says why).
    val held = remember { HeldSnapshots<Any?, SheetFrame<T>>() }
    held.put(key, SheetFrame(targetState, gesture))
    AnimatedContent(
        targetState = key,
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.BottomCenter,
        transitionSpec = {
            val from = held[initialState]
            val to = held[this.targetState]
            val animate = enabled && from != null && to != null && animateChange(from.content, to.content)
            val own = if (animate) transform?.invoke(from!!.content, to!!.content, from.gesture.committed) else null
            val enter = if (animate && to?.let { animateContent(it.content) } == true) {
                slideInVertically(tween(VelaMotion.STEP_MS, easing = VelaMotion.QUINTIC)) { it }
            } else EnterTransition.None
            val exit = if (animate && from?.let { !it.gesture.committed && animateContent(it.content) } == true) {
                slideOutVertically(tween(VelaMotion.SHEET_FALL_MS, easing = VelaMotion.SHEET_FALL_EASING)) { it }
            } else ExitTransition.None
            (own ?: (enter togetherWith exit)).using(sizeTransform = null)
        },
        label = "sheet",
    ) { shownKey ->
        // The current key draws this composition's state; one on its way out, its last snapshot.
        val frame = if (shownKey == key) SheetFrame(targetState, gesture) else held[shownKey] ?: SheetFrame(targetState, gesture)
        DisposableEffect(shownKey) { onDispose { held.left(shownKey, latestKey) } }
        val snapshot = frame.content
        val snapshotGesture = frame.gesture
        val current = shownKey == key && !snapshotGesture.committed
        val under = transition.animateFloat(
            transitionSpec = { tween(VelaMotion.STACK_MS, easing = VelaMotion.QUINTIC) },
            label = "sheetUnder",
        ) { if (it == EnterExitState.Visible) 0f else 1f }
        // A closing sheet is only a visual preview; it must not accept a second close or tap.
        val interaction = if (current) Modifier else Modifier
            .clearAndSetSemantics { }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        Box(Modifier.fillMaxWidth().graphicsLayer {
            translationY = size.height * snapshotGesture.fraction.value
        }.then(interaction), contentAlignment = Alignment.BottomCenter) {
            val gone = remember(under) { { under.value } }
            androidx.compose.runtime.CompositionLocalProvider(LocalSheetActive provides current, LocalSheetUnder provides gone) {
                content(snapshot)
            }
        }
    }
    // After the content so this owns back ahead of the sheet's ordinary BackHandler.
    PredictiveBackHandler(enabled = onBack != null && !gesture.committed) { events ->
        gesture.resetJob?.cancel()
        consumeSheetBack(
            progress = events.map { it.progress },
            update = { if (enabled) gesture.fraction.snapTo(it) },
            commit = {
                if (enabled) gesture.fraction.animateTo(1f, tween(VelaMotion.STEP_MS, easing = VelaMotion.QUINTIC))
                // An external navigation event may have replaced the sheet during the gesture.
                val close = latestBack
                if (latestKey == key && close != null) {
                    gesture.committed = true
                    close()
                } else {
                    gesture.fraction.snapTo(0f)
                }
            },
            cancel = {
                gesture.resetJob = scope.launch { gesture.fraction.animateTo(0f, tween(VelaMotion.STEP_MS, easing = VelaMotion.QUINTIC)) }
            },
        )
    }
}

private class SheetBackProgress {
    val fraction = Animatable(0f)
    var committed by mutableStateOf(false)
    var resetJob: Job? = null
}

private class SheetFrame<T>(val content: T, val gesture: SheetBackProgress)
