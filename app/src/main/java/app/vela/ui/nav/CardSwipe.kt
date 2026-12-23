package app.vela.ui.nav

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * The turn card under the finger. It follows a sideways drag, and past [SWIPE_PX] the step changes the moment the finger lifts, so the
 * map sets off at once: the new card comes in beside the leaving one, which is drawn from its last picture. The slide used to run
 * first, so the map waited for it and a second swipe during it was lost. A short drag, and one with no step that way, springs back.
 */
internal class CardSwipe(val modifier: Modifier, private val slides: () -> Boolean) {
    /** A swiped card is on its way in. */
    val sliding: Boolean get() = slides()
}

/** [stepKey] is the shown step: the leaving card goes when a swipe has changed it. */
@Composable
internal fun rememberCardSwipe(stepKey: Int, hasPrev: Boolean, hasNext: Boolean, onNext: () -> Unit, onPrev: () -> Unit): CardSwipe {
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val pictures = arrayOf(rememberGraphicsLayer(), rememberGraphicsLayer())
    val live = remember { intArrayOf(0) } // the picture the live card draws into; the other holds the leaving card
    var ahead by remember { mutableFloatStateOf(0f) } // px the live card stands ahead of the leaving one, 0 with no slide running
    val width = remember { intArrayOf(0) } // the card and the gap to the next one
    val swiped = remember { intArrayOf(0) } // a released swipe that waits for its card: 1 next, -1 previous
    val seen = remember { intArrayOf(stepKey) }
    SideEffect {
        if (seen[0] == stepKey) return@SideEffect
        seen[0] = stepKey
        val dir = swiped[0]
        swiped[0] = 0
        if (dir == 0) return@SideEffect // the drive moved on by itself
        live[0] = 1 - live[0]
        ahead = (dir * width[0]).toFloat()
        scope.launch {
            offset.animateTo(-ahead, tween(SLIDE_MS))
            offset.snapTo(0f)
            ahead = 0f
        }
    }
    // The gesture detector is built once, so it reads the latest of these.
    val next by rememberUpdatedState(onNext)
    val prev by rememberUpdatedState(onPrev)
    val canNext by rememberUpdatedState(hasNext)
    val canPrev by rememberUpdatedState(hasPrev)
    val modifier = Modifier
        .graphicsLayer { translationX = offset.value + ahead }
        .drawWithContent {
            val picture = pictures[live[0]]
            picture.record { this@drawWithContent.drawContent() }
            drawLayer(picture)
            if (ahead != 0f) translate(left = -ahead) { drawLayer(pictures[1 - live[0]]) }
        }
        .pointerInput(Unit) {
            detectHorizontalDragGestures(
                onDragStart = { // a swipe during the slide starts from the card it brought
                    width[0] = size.width + GAP_DP.dp.roundToPx()
                    swiped[0] = 0
                    scope.launch { offset.snapTo(0f); ahead = 0f }
                },
                onHorizontalDrag = { change, dx ->
                    change.consume()
                    scope.launch { offset.snapTo(offset.value + dx) }
                },
                onDragEnd = {
                    when (swipeStep(offset.value, canPrev, canNext)) {
                        1 -> { swiped[0] = 1; next() }
                        -1 -> { swiped[0] = -1; prev() }
                        else -> scope.launch { offset.animateTo(0f) }
                    }
                },
                onDragCancel = { scope.launch { offset.animateTo(0f) } },
            )
        }
        // LEFT and RIGHT on a D-pad walk the same steps (docs/dpad.md). The press itself is taken too, or the focus would move away.
        .onKeyEvent { ev ->
            if (ev.key != Key.DirectionLeft && ev.key != Key.DirectionRight) return@onKeyEvent false
            if (ev.type == KeyEventType.KeyUp) { if (ev.key == Key.DirectionRight) { if (canNext) next() } else if (canPrev) prev() }
            true
        }
    return CardSwipe(modifier) { ahead != 0f }
}

/** Where a drag of [px] leads: 1 the next step, -1 the one before, 0 back to where it was. */
internal fun swipeStep(px: Float, hasPrev: Boolean, hasNext: Boolean): Int = when {
    px <= -SWIPE_PX && hasNext -> 1
    px >= SWIPE_PX && hasPrev -> -1
    else -> 0
}

internal const val SWIPE_PX = 110f
private const val SLIDE_MS = 250
private const val GAP_DP = 16

/** Fades the card's content in when [key] becomes another maneuver, never for the distance counting down. A swiped card slides in as it is. */
@Composable
internal fun Modifier.fadeOnChange(key: Any, skip: () -> Boolean): Modifier {
    val fade = remember { Animatable(1f) }
    val last = remember { arrayOf(key) }
    LaunchedEffect(key) {
        if (last[0] == key) return@LaunchedEffect
        last[0] = key
        if (skip()) { fade.snapTo(1f); return@LaunchedEffect }
        fade.snapTo(0f)
        fade.animateTo(1f, tween(FADE_MS))
    }
    return graphicsLayer { alpha = fade.value }
}
private const val FADE_MS = 200

/** [content] of [value] grows in and shrinks away under the card in place of appearing at once. While it leaves it keeps its last value. */
@Composable
internal fun <T : Any> GrowIn(value: T?, content: @Composable (T) -> Unit) {
    val held = remember { arrayOfNulls<Any>(1) }
    if (value != null) held[0] = value
    AnimatedVisibility(visible = value != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        @Suppress("UNCHECKED_CAST")
        (held[0] as T?)?.let { content(it) }
    }
}

/** The arrival step's two lines: the place's name over its street, or the street alone when the place has no name of its own. Null when
 *  neither is known. */
internal fun destinationLines(name: String?, address: String?): Pair<String, String?>? {
    val n = name?.trim().orEmpty()
    val whole = address?.trim().orEmpty()
    val street = whole.substringBefore(", ").trim()
    fun same(a: String, b: String) = app.vela.core.util.RoadNameShort.shorten(a).equals(app.vela.core.util.RoadNameShort.shorten(b), ignoreCase = true)
    return when {
        n.isEmpty() && street.isEmpty() -> null
        n.isEmpty() || same(n, street) || same(n, whole) -> street.ifEmpty { n } to null
        else -> n to street.takeIf { it.isNotEmpty() }
    }
}
