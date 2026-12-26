package app.vela.ui.map

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import app.vela.ui.PageTransitions
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The search page's open and close motion. Every fade is linear and follows the system animation scale.
 *  - Open: the bar changes at once, the page color covers the map in [SEARCH_COVER_MS], then the list fades in over
 *    [SEARCH_LIST_IN_MS]. The keyboard follows (`SearchBar`).
 *  - Close: the list goes in [SEARCH_LIST_OUT_MS], then the empty page fades back to the map over [SEARCH_BACK_MS].
 *
 * Both values are read in the draw phase only (`drawBehind`, `graphicsLayer`), so a frame of the fade recomposes
 * nothing. The list's rows compose in the frame after the page and take about 50 ms on a slow phone ([listReady]
 * marks the frame after it). A fade must not skip ahead over that frame, so [ramp] counts at most one 60 Hz frame
 * per frame.
 */
internal class SearchPageFade(open: Boolean) {
    /** The page background's opacity over the map. */
    val bg = Animatable(if (open) 1f else 0f)
    /** The entry list's opacity (recents, Home and Work, saved). */
    val content = Animatable(if (open) 1f else 0f)
    /** The entry list has composed its rows; the list fade waits for it (a timeout covers a list that stays mounted). */
    val listReady = mutableStateOf(open)
    /**
     * True while the entry list is still visible. Derived from [content], so it flips once (not per frame) and is
     * already true in the frame the page closes: the list stays mounted and fades out.
     */
    val leaving: State<Boolean> = derivedStateOf { content.value > 0f }
}

@Composable
internal fun rememberSearchPageFade(open: Boolean): SearchPageFade {
    val fade = remember { SearchPageFade(open) }
    LaunchedEffect(open) {
        if (!PageTransitions.enabled.value) {
            val to = if (open) 1f else 0f
            fade.bg.snapTo(to); fade.content.snapTo(to); fade.listReady.value = open
        } else if (open) {
            fade.bg.ramp(1f, SEARCH_COVER_MS, creditFirstFrame = true)
            withTimeoutOrNull(SEARCH_LIST_WAIT_MS) { snapshotFlow { fade.listReady.value }.first { it } }
            fade.content.ramp(1f, SEARCH_LIST_IN_MS, creditFirstFrame = true)
        } else {
            fade.listReady.value = false
            fade.content.ramp(0f, SEARCH_LIST_OUT_MS)
            fade.bg.ramp(0f, SEARCH_BACK_MS)
        }
    }
    return fade
}

/**
 * A linear fade by frame time that follows the system animation scale like a Compose tween, except that a long
 * frame (the page composing) advances it by one 60 Hz frame at most, so the fade pauses there instead of jumping.
 * [creditFirstFrame]: an opening fade paints its first step in the first frame it sees. The effect starts after the
 * frame that composed the page, so that frame is already one late.
 */
private suspend fun Animatable<Float, *>.ramp(to: Float, ms: Int, creditFirstFrame: Boolean = false) {
    val from = value
    val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    if (from == to || ms <= 0 || scale <= 0f) { snapTo(to); return }
    val total = ms * 1_000_000L
    var last = withFrameNanos { it }
    var done = if (creditFirstFrame) searchRampFirstStepNs(scale) else 0L
    if (done > 0L) snapTo(from + (to - from) * (done.toFloat() / total).coerceAtMost(1f))
    while (done < total) {
        val now = withFrameNanos { it }
        done += searchRampStepNs(now - last, scale)
        last = now
        snapTo(from + (to - from) * (done.toFloat() / total).coerceAtMost(1f))
    }
}

/** The progress one frame adds to a ramp: its real gap, at most one 60 Hz frame, divided by the system animation scale. */
internal fun searchRampStepNs(gapNs: Long, scale: Float): Long = (minOf(gapNs, SEARCH_STEP_MAX_NS) / scale).toLong()

/** What an opening fade has already covered when its first frame paints: one 60 Hz frame, on the same scale as every step. */
internal fun searchRampFirstStepNs(scale: Float): Long = searchRampStepNs(SEARCH_STEP_MAX_NS, scale)

/** Frames the entry rows wait after the page itself, so the heavy rows frame lands inside the cover fade, not before it. */
internal const val SEARCH_ROWS_DELAY_FRAMES = 2

private const val SEARCH_COVER_MS = 95
private const val SEARCH_LIST_IN_MS = 145
private const val SEARCH_LIST_OUT_MS = 25
private const val SEARCH_BACK_MS = 110
private const val SEARCH_LIST_WAIT_MS = 600L
private const val SEARCH_STEP_MAX_NS = 17_000_000L
