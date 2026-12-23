package app.vela.ui.place

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay

// Closing the viewer goes to black at once, holds it a moment, and the place page is there on the next frame.
// The viewer itself is removed in one frame, so the black is drawn above it here.
internal const val PHOTO_CLOSE_BLACK_MS = 140
internal const val PHOTO_CLOSE_FADE_MS = 0
/** Opening, the viewer cross-fades in place: no rise, no scale. */
internal const val PHOTO_OPEN_FADE_MS = 70

@Composable
internal fun PhotoViewerOpenFade(content: @Composable () -> Unit) {
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(Unit) { alpha.animateTo(1f, tween(PHOTO_OPEN_FADE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing)) }
    Box(Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value }) { content() }
}

/**
 * The close fade of the full-screen photo viewer ([GalleryOverlay]). Mounted after [PlaceOverlays] in
 * VelaRoot's root Box. It draws nothing while the viewer is open or after the fade; it never takes touches.
 * The open is [PhotoViewerOpenFade].
 */
@Composable
fun PhotoViewerCloseFade() {
    val open = GalleryOverlay.req != null
    val removed = !android.animation.ValueAnimator.areAnimatorsEnabled()
    var wasOpen by remember { mutableStateOf(false) }
    // 0 = idle, 1 = holding black, 2 = fading the black out. Set while composing, so the very frame that
    // removes the viewer already has the black on top (no flash of the sheet).
    var phase by remember { mutableIntStateOf(0) }
    if (open != wasOpen) {
        wasOpen = open
        phase = if (open || removed) 0 else 1
    }
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(phase) {
        when (phase) {
            1 -> {
                alpha.snapTo(1f)
                delay(PHOTO_CLOSE_BLACK_MS.toLong())
                phase = 2
            }
            2 -> {
                alpha.animateTo(0f, tween(PHOTO_CLOSE_FADE_MS, easing = LinearOutSlowInEasing))
                phase = 0
            }
        }
    }
    if (phase == 0) return
    Box(
        Modifier.fillMaxSize()
            .graphicsLayer { this.alpha = if (phase == 1) 1f else alpha.value }
            .background(Color.Black),
    )
}
