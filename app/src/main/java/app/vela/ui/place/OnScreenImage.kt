package app.vela.ui.place

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import coil.compose.AsyncImage

/**
 * An [AsyncImage] that asks for its picture only once it is on screen or within [ON_SCREEN_MARGIN_DP]
 * of it. The place sheet's body sits in a plain `verticalScroll` column, so sections below the fold
 * (review avatars, review photos, photo grids, menu tiles, update thumbnails) used to compose at
 * open and request every picture from Google even when nobody scrolled to them. The slot keeps its
 * exact size and background, starts loading half a screen before it scrolls into view, and stays
 * loaded once seen. `imagesOnScreen` 0 loads every composed picture immediately.
 */
@Composable
internal fun OnScreenAsyncImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    onError: ((coil.compose.AsyncImagePainter.State.Error) -> Unit)? = null,
) {
    var seen by remember(model) { mutableStateOf(!onScreenGateOn() || OnScreenRule.wasSeen(model)) }
    if (seen) {
        AsyncImage(
            model = model,
            contentDescription = contentDescription,
            contentScale = contentScale,
            onError = onError,
            modifier = modifier,
        )
        return
    }
    val cfg = LocalConfiguration.current
    val density = LocalDensity.current
    val winW = with(density) { cfg.screenWidthDp.toFloat() * this.density }
    val winH = with(density) { cfg.screenHeightDp.toFloat() * this.density }
    val margin = with(density) { ON_SCREEN_MARGIN_DP * this.density }
    Box(
        modifier.onGloballyPositioned { c ->
            if (seen || !c.isAttached) return@onGloballyPositioned
            val p = c.positionInWindow()
            val w = c.size.width
            val h = c.size.height
            if (OnScreenRule.near(p.x, p.y, w.toFloat(), h.toFloat(), winW, winH, margin)) {
                OnScreenRule.markSeen(model)
                seen = true
            }
        },
    )
}

/** Pure rule behind [OnScreenAsyncImage], unit-tested without Compose. */
internal object OnScreenRule {
    private val seenModels = object : LinkedHashMap<Any, Unit>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, Unit>?) = size > SEEN_MAX
    }

    fun wasSeen(model: Any?): Boolean = model != null && synchronized(seenModels) { seenModels.containsKey(model) }

    fun markSeen(model: Any?) {
        // URLs only: a request object would hold its Context alive in this process-wide map.
        if (model is String) synchronized(seenModels) { seenModels[model] = Unit }
    }

    /** Whether a box at ([x], [y]) of [w] x [h] px intersects the [winW] x [winH] window grown by [margin]. */
    fun near(x: Float, y: Float, w: Float, h: Float, winW: Float, winH: Float, margin: Float): Boolean =
        x + w > -margin && x < winW + margin && y + h > -margin && y < winH + margin
}

private const val SEEN_MAX = 600
private const val ON_SCREEN_MARGIN_DP = 320f

private fun onScreenGateOn(): Boolean = app.vela.ui.AppTune.on("imagesOnScreen", false)
