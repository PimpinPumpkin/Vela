package app.vela.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.ui.icons.Sym

/**
 * The clock of a prompt that goes away by itself (the faster-route offer, the heads-up card, the
 * tap-to-stop offer). The time left is drawn on the control whose action happens at zero: a fill
 * that drains out of the X pill ([CountdownCloseButton]) when zero dismisses, a fill that runs
 * across the action pill ([CountdownPillButton]) when zero takes its action, as Android Auto draws
 * a timed button.
 * There is no number to read at speed.
 *
 * - It runs on frame time and calls `onTimeout` at zero. It ignores the system's animator duration
 *   scale: an `Animatable` tween runs for its duration times that scale, so with "Remove
 *   animations" on a timed card went at once.
 * - `held` stops it (focus on the card) and it carries on from there. A new `restartKey` or
 *   duration starts it again from full; a recomposition does not.
 * - The controls draw it in the draw phase, so the countdown never recomposes the card. Only the
 *   TalkBack labels, in whole seconds, recompose the control that carries it.
 * - With "Remove animations" on it steps once a second instead of moving smoothly.
 */
@Stable
class PromptCountdown internal constructor(val totalMs: Long) {
    /** What the controls draw, in ms; written by the clock, read in the draw phase. */
    internal val shown = mutableLongStateOf(totalMs)

    /** The exact time left, for a clock that resumes after a hold. Not state: nothing draws it. */
    internal var leftMs = totalMs

    /** The share of the time left, 1 down to 0. Read it in a draw block. */
    fun fractionLeft(): Float = (shown.longValue.toFloat() / totalMs).coerceIn(0f, 1f)

    companion object {
        /** The time shown: as it is, or up to the whole second when the countdown steps. */
        fun shownMs(leftMs: Long, stepped: Boolean): Long =
            if (!stepped || leftMs <= 0L) leftMs.coerceAtLeast(0L) else (leftMs + 999L) / 1000L * 1000L

        /** The seconds a label reads, rounded up so it never says 0 before the prompt goes. */
        fun secondsLeft(shownMs: Long): Int = ((shownMs.coerceAtLeast(0L) + 999L) / 1000L).toInt()
    }
}

/** The clock for one prompt: counts [durationMs] down and calls [onTimeout] at zero. */
@Composable
fun rememberPromptCountdown(
    durationMs: Long,
    onTimeout: () -> Unit,
    restartKey: Any? = null,
    held: Boolean = false,
): PromptCountdown {
    val clock = remember(restartKey, durationMs) { PromptCountdown(durationMs.coerceAtLeast(1L)) }
    val timeout by rememberUpdatedState(onTimeout)
    LaunchedEffect(clock, held) {
        if (held || clock.leftMs <= 0L) return@LaunchedEffect
        val stepped = !android.animation.ValueAnimator.areAnimatorsEnabled()
        val from = clock.leftMs
        val start = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val left = (from - (now - start) / 1_000_000L).coerceAtLeast(0L)
            clock.leftMs = left
            val shown = PromptCountdown.shownMs(left, stepped)
            if (shown != clock.shown.longValue) clock.shown.longValue = shown
            if (left == 0L) break
        }
        timeout()
    }
    return clock
}

/** A card that only closes itself: the X pill carries its own clock. */
@Composable
fun CountdownCloseButton(
    durationMs: Long,
    onClose: () -> Unit,
    onTimeout: () -> Unit,
    modifier: Modifier = Modifier,
    restartKey: Any? = null,
    held: Boolean = false,
    tint: Color = LocalContentColor.current,
    container: Color = MaterialTheme.colorScheme.surface,
) = CountdownCloseButton(
    rememberPromptCountdown(durationMs, onTimeout, restartKey, held),
    onClose,
    modifier,
    tint,
    container,
)

/**
 * The X of a timed prompt, in a pill outlined in [tint] at [OUTLINE_ALPHA]. With a [countdown] the
 * pill starts filled with [tint] at [FILL_ALPHA] and the fill drains from the far edge back to the
 * start edge as the time runs out; the prompt goes when it is empty. The X is drawn in [tint] on
 * what has drained and in [container], the card's own color, on the fill, so it reads on both.
 * With none it is the X in its outlined pill, for a prompt whose clock is on another control.
 * [tint] is the card's on-color.
 */
@Composable
fun CountdownCloseButton(
    countdown: PromptCountdown?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    container: Color = MaterialTheme.colorScheme.surface,
) {
    val label = if (countdown == null) {
        stringResource(R.string.mapscreen_dismiss)
    } else {
        val seconds by remember(countdown) { derivedStateOf { PromptCountdown.secondsLeft(countdown.shown.longValue) } }
        pluralStringResource(R.plurals.countdown_close, seconds, seconds)
    }
    val x = androidx.compose.ui.graphics.vector.rememberVectorPainter(Sym.Close)
    // Solid, so the outline under it does not show through.
    val fill = tint.copy(alpha = FILL_ALPHA).compositeOver(container)
    Box(
        modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            // The focus ring and the press ripple wrap the pill's drawing, as on the action pill.
            .dpadHighlight(CircleShape)
            .dpadClickable(onClick = onClose)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
            }
            .size(PILL_W_DP.dp, ButtonDefaults.MinHeight)
            .drawWithCache {
                val icon = Size(ICON_DP.dp.toPx(), ICON_DP.dp.toPx())
                val at = Offset((size.width - icon.width) / 2f, (size.height - icon.height) / 2f)
                val onCard = androidx.compose.ui.graphics.ColorFilter.tint(tint)
                val onFill = androidx.compose.ui.graphics.ColorFilter.tint(container)
                val line = OUTLINE_DP.dp.toPx()
                val outline = tint.copy(alpha = OUTLINE_ALPHA)
                onDrawBehind {
                    // The outline goes under the fill, so a full pill has no darker rim.
                    drawRoundRect(
                        outline,
                        topLeft = Offset(line / 2f, line / 2f),
                        size = Size(size.width - line, size.height - line),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(line),
                    )
                    translate(at.x, at.y) { with(x) { draw(icon, colorFilter = onCard) } }
                    val w = size.width * (countdown?.fractionLeft() ?: 0f)
                    if (w > 0f) {
                        // Anchored at the start edge, so it drains toward it.
                        val left = if (layoutDirection == LayoutDirection.Rtl) size.width - w else 0f
                        clipRect(left, 0f, left + w, size.height) {
                            drawRect(fill)
                            translate(at.x, at.y) { with(x) { draw(icon, colorFilter = onFill) } }
                        }
                    }
                }
            },
    )
}

/**
 * The app's filled primary pill for the action a timed prompt takes at zero. With a [countdown]
 * the pill starts as `primaryContainer` inside a `primary` outline, and a `primary` fill runs
 * across it from its start edge as the time runs out; the action happens when the fill reaches
 * the far edge, as Android Auto draws a timed button. The label is drawn twice, in each part's own
 * on-color, so it reads on both. Without a countdown it is the plain filled pill. Built by hand
 * rather than as a Material `Button`, whose 48 dp touch box would put the fill outside the 40 dp
 * pill.
 */
@Composable
fun CountdownPillButton(
    label: String,
    onClick: () -> Unit,
    countdown: PromptCountdown?,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val fill = scheme.primary
    val fillInk = scheme.onPrimary
    val base = if (countdown == null) fill else scheme.primaryContainer
    val baseInk = if (countdown == null) fillInk else scheme.onPrimaryContainer
    val style = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    val spoken = if (countdown == null) {
        label
    } else {
        val seconds by remember(countdown) { derivedStateOf { PromptCountdown.secondsLeft(countdown.shown.longValue) } }
        pluralStringResource(R.plurals.countdown_action, seconds, label, seconds)
    }
    // The pill's own drawing: the time left, then the fill over it with the label again in the
    // fill's on-color. The outline keeps the pill's edge where it is `primaryContainer` on a card of
    // the same tone (`secondaryContainer`, 1.06:1 in Vela's light scheme).
    val pill = Modifier
        .then(if (countdown == null) Modifier else Modifier.border(PILL_OUTLINE_DP.dp, fill, CircleShape))
        .drawWithCache {
            val label2 = if (countdown == null) null else measurer.measure(label, style.copy(color = fillInk), maxLines = 1)
            onDrawWithContent {
                drawRect(base)
                drawContent()
                if (countdown != null && label2 != null) {
                    val w = size.width * (1f - countdown.fractionLeft())
                    if (w > 0f) {
                        val x = if (layoutDirection == LayoutDirection.Rtl) size.width - w else 0f
                        clipRect(x, 0f, x + w, size.height) {
                            drawRect(fill)
                            drawText(
                                label2,
                                topLeft = Offset((size.width - label2.size.width) / 2f, (size.height - label2.size.height) / 2f),
                            )
                        }
                    }
                }
            }
        }
    CompositionLocalProvider(LocalContentColor provides baseInk) {
        Box(
            modifier
                .minimumInteractiveComponentSize()
                .clip(CircleShape)
                // The focus ring and the press ripple wrap the pill's drawing, so the fill never
                // paints over them.
                .dpadHighlight(CircleShape)
                // Key-driven, the ring is the only focus mark: no gray focus layer under it. The
                // semantics below still name it a button.
                .dpadClickable(onClick = onClick)
                .then(pill)
                .clearAndSetSemantics {
                    contentDescription = spoken
                    role = Role.Button
                }
                .defaultMinSize(minWidth = ButtonDefaults.MinWidth, minHeight = ButtonDefaults.MinHeight)
                .padding(ButtonDefaults.ContentPadding),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, style = style, color = baseInk, maxLines = 1)
        }
    }
}

private const val PILL_W_DP = 64
private const val ICON_DP = 20
private const val OUTLINE_DP = 1.5f
/** The outline is the card's on-color at this alpha: 3.2:1 or more against each card it sits on. */
private const val OUTLINE_ALPHA = 0.6f
/** The fill: 3.6:1 or more against each card, and the X on it in the card's color the same. */
private const val FILL_ALPHA = 0.65f
private const val PILL_OUTLINE_DP = 1.5f
