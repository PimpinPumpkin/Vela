package app.vela.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.snap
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics

internal val LocalSheetActive = androidx.compose.runtime.compositionLocalOf { true }

/** True in the kept page ([KeptPage]) once it has gone down: it is not placed, and what reports where it is on screen stops. */
internal val LocalSheetKept = compositionLocalOf { false }

/** How often the kept page has come back: a key for what a page made anew would do again. */
internal val LocalSheetVisit = compositionLocalOf { 0 }

/** The one page of a [SheetTransition] that stays composed under what follows it, so that coming back to it builds nothing. */
internal class KeptPage<T>(
    /** Whether a state shows that page. */
    val isPage: (T) -> Boolean,
    /** Whether the page, as it was last shown, stays composed while [now] is shown. */
    val stays: (page: T, now: T) -> Boolean,
    /** A page to compose before it was ever shown, a moment after [now] asks for it; null for none. */
    val ahead: (now: T) -> T? = { null },
    /** How long a page that no longer stays is still held: taking it down is work too. */
    val lingerMs: (now: T) -> Long = { 0L },
)

/** How long the sheet shown over it has to have asked before a page is composed ahead. */
private const val KEPT_AHEAD_MS = 1_500L

/** Retains the outgoing snapshot until it has slid away, including after model data is cleared. */
@Composable
internal fun <T> SheetTransition(
    targetState: T,
    contentKey: (T) -> Any?,
    animateContent: (T) -> Boolean,
    onBack: (() -> Unit)? = null,
    animateChange: (T, T) -> Boolean = { _, _ -> true },
    kept: KeptPage<T>? = null,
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
    val host = remember { KeptHost<T>() }
    // Whether the change to this key is an animated one, as the transitionSpec below sees it.
    val changes = remember(key) { host.before?.let { animateChange(it, targetState) } == true }
    host.before = targetState
    val onPage = kept?.isPage?.invoke(targetState) == true
    if (onPage) host.frame = SheetFrame(targetState, gesture)
    // One box, so that the kept page's zIndex orders it against these sheets and nothing outside.
    Box(Modifier.fillMaxSize()) {
        if (kept != null) KeptSheet(kept, host, targetState, onPage, enabled && changes, animateContent, content)
        AnimatedContent(
            targetState = key,
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.BottomCenter,
            transitionSpec = {
                val from = held[initialState]
                val to = held[this.targetState]
                val animate = enabled && from != null && to != null && animateChange(from.content, to.content)
                val enter = if (animate && to?.let { animateContent(it.content) } == true) {
                    slideInVertically(tween(250)) { it }
                } else EnterTransition.None
                val exit = if (animate && from?.let { !it.gesture.committed && animateContent(it.content) } == true) {
                    slideOutVertically(tween(200)) { it }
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
            // The kept page is drawn by KeptSheet alone, so that it is never composed twice.
            if (kept?.isPage?.invoke(snapshot) != true) Box(Modifier.fillMaxWidth().graphicsLayer {
                translationY = size.height * snapshotGesture.fraction.value
            }.then(if (current) Modifier else ClosingSheet), contentAlignment = Alignment.BottomCenter) {
                androidx.compose.runtime.CompositionLocalProvider(LocalSheetActive provides current) {
                    content(snapshot)
                }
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
                if (enabled) gesture.fraction.animateTo(1f, tween(160))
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
                gesture.resetJob = scope.launch { gesture.fraction.animateTo(0f, tween(180)) }
            },
        )
    }
}

/** The kept page, outside [AnimatedContent], which takes down what has left: it slides as the other sheets do, and once down stays composed where [KeptPage.stays]. */
@Composable
private fun <T> KeptSheet(
    rules: KeptPage<T>,
    host: KeptHost<T>,
    now: T,
    shown: Boolean,
    slides: Boolean,
    animateContent: (T) -> Boolean,
    content: @Composable BoxScope.(T) -> Unit,
) {
    val latest by rememberUpdatedState(now)
    val wantsAhead = host.frame == null && rules.ahead(now) != null
    LaunchedEffect(wantsAhead) {
        if (!wantsAhead) return@LaunchedEffect
        delay(KEPT_AHEAD_MS)
        val page = rules.ahead(latest)
        if (page != null && host.frame == null) host.frame = SheetFrame(page, SheetBackProgress())
    }
    val frame = host.frame ?: return
    val slide = slides && !frame.gesture.committed && animateContent(if (shown) now else frame.content)
    val visible = remember { MutableTransitionState(shown && !slide) }
    visible.targetState = shown
    val down = rememberTransition(visible, label = "kept sheet").animateFloat(
        transitionSpec = { if (slide) tween(if (targetState) 250 else 200) else snap() },
        label = "down",
    ) { if (it) 0f else 1f }
    val away = !visible.currentState && !visible.targetState
    if (away) host.wasAway = true else if (shown && host.wasAway) { host.wasAway = false; host.visits++ }
    if (away && !rules.stays(frame.content, now)) {
        val linger = rules.lingerMs(now)
        LaunchedEffect(linger) { delay(linger); host.frame = null; host.wasAway = false }
    }
    val current = shown && !frame.gesture.committed
    Box(
        Modifier.fillMaxSize()
            // Over the sheet that leaves when it is the one shown, under the one that covers it otherwise.
            .zIndex(if (shown) 1f else 0f)
            // Once down it is measured and not placed: not drawn, touched, focused or read out.
            .layout { measurable, constraints ->
                val page = measurable.measure(constraints)
                layout(page.width, page.height) { if (!away) page.place(0, 0) }
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(Modifier.fillMaxWidth().graphicsLayer {
            translationY = size.height * (down.value + frame.gesture.fraction.value)
        }.then(if (current) Modifier else ClosingSheet), contentAlignment = Alignment.BottomCenter) {
            androidx.compose.runtime.CompositionLocalProvider(
                LocalSheetActive provides current,
                LocalSheetKept provides away,
                LocalSheetVisit provides host.visits,
            ) {
                content(frame.content)
            }
        }
    }
}

/** A closing sheet is only a visual preview; it must not accept a second close or tap. */
private val ClosingSheet = Modifier
    .clearAndSetSemantics { }
    .pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }

private class KeptHost<T> {
    var frame by mutableStateOf<SheetFrame<T>?>(null)
    var before: T? = null
    var wasAway = false
    var visits = 0
}

private class SheetBackProgress {
    val fraction = Animatable(0f)
    var committed by mutableStateOf(false)
    var resetJob: Job? = null
}

private class SheetFrame<T>(val content: T, val gesture: SheetBackProgress)
