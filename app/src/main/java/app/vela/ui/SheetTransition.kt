package app.vela.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import app.vela.ui.motion.VelaMotion

internal val LocalSheetActive = androidx.compose.runtime.compositionLocalOf { true }

/**
 * Retains the outgoing snapshot until it has slid away, including after model data is cleared. The rise and the fall are the
 * motion kit's sheetRise and sheetFall (SPEC 10.1); the switch is [PageTransitions].
 */
@Composable
internal fun <T> SheetTransition(
    targetState: T,
    contentKey: (T) -> Any?,
    animateContent: (T) -> Boolean,
    onBack: (() -> Unit)? = null,
    animateChange: (T, T) -> Boolean = { _, _ -> true },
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
            val enter = if (animate && to?.let { animateContent(it.content) } == true) {
                VelaMotion.sheetRise
            } else EnterTransition.None
            val exit = if (animate && from?.let { !it.gesture.committed && animateContent(it.content) } == true) {
                VelaMotion.sheetFall
            } else ExitTransition.None
            (enter togetherWith exit).using(sizeTransform = null)
        },
        label = "sheet",
    ) { shownKey ->
        // The current key draws this composition's state; one on its way out, its last snapshot.
        val frame = if (shownKey == key) SheetFrame(targetState, gesture) else held[shownKey] ?: SheetFrame(targetState, gesture)
        DisposableEffect(shownKey) { onDispose { held.left(shownKey, latestKey) } }
        val snapshot = frame.content
        val snapshotGesture = frame.gesture
        val current = shownKey == key && !snapshotGesture.committed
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
            androidx.compose.runtime.CompositionLocalProvider(LocalSheetActive provides current) {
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
                if (enabled) gesture.fraction.animateTo(1f, tween(VelaMotion.SHEET_FALL_MS, easing = VelaMotion.SHEET_FALL_EASING))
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
                gesture.resetJob = scope.launch { gesture.fraction.animateTo(0f, tween(VelaMotion.SHEET_FALL_MS, easing = VelaMotion.SHEET_RISE_EASING)) }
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
