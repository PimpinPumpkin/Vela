package app.vela.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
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
import kotlin.math.cos
import kotlin.math.sin

/**
 * The clock of a prompt that goes away by itself (the faster-route offer, the heads-up card, the
 * tap-to-stop offer). The time left is drawn on the control whose action happens at zero: a ring
 * around the X ([CountdownCloseButton]) when zero dismisses, a fill across the pill
 * ([CountdownPillButton]) when zero takes the pill's action, as Android Auto draws a timed button.
 * There is no number to read at speed.
 *
 * - It runs on frame time and calls `onTimeout` at zero. It ignores the system's animator duration
 *   scale: an `Animatable` tween runs for its duration times that scale, so with "Remove
 *   animations" on a timed card went at once.
 * - `held` stops it (focus on the card) and it carries on from there. A new `restartKey` or
 *   duration starts it again from full; a recomposition does not.
 * - `elapsedMs` starts it part-run, for a prompt whose time is kept elsewhere (the wait at a stop,
 *   timed by the drive): the control shows the time that is really left when it first draws.
 * - The controls draw it in the draw phase, so the countdown never recomposes the card. Only the
 *   TalkBack labels, in whole seconds, recompose the control that carries it.
 * - With "Remove animations" on it steps once a second instead of moving smoothly.
 */
@Stable
class PromptCountdown internal constructor(val totalMs: Long, startLeftMs: Long = totalMs) {
    /** What the controls draw, in ms; written by the clock, read in the draw phase. */
    internal val shown = mutableLongStateOf(startLeftMs)

    /** The exact time left, for a clock that resumes after a hold. Not state: nothing draws it. */
    internal var leftMs = startLeftMs

    /** The share of the time left, 1 down to 0. Read it in a draw block. */
    fun fractionLeft(): Float = (shown.longValue.toFloat() / totalMs).coerceIn(0f, 1f)

    companion object {
        /** The time shown: as it is, or up to the whole second when the countdown steps. */
        fun shownMs(leftMs: Long, stepped: Boolean): Long =
            if (!stepped || leftMs <= 0L) leftMs.coerceAtLeast(0L) else (leftMs + 999L) / 1000L * 1000L

        /** The seconds a label reads, rounded up so it never says 0 before the prompt goes. */
        fun secondsLeft(shownMs: Long): Int = ((shownMs.coerceAtLeast(0L) + 999L) / 1000L).toInt()

        /** The time a clock of [totalMs] starts with after [elapsedMs] have run elsewhere: at least
         *  1 ms, so a clock that starts out of time still calls its timeout on its first frame. */
        fun startLeftMs(totalMs: Long, elapsedMs: Long): Long = (totalMs - elapsedMs.coerceAtLeast(0L)).coerceIn(1L, totalMs.coerceAtLeast(1L))
    }
}

/** The clock for one prompt: counts [durationMs] down, from [elapsedMs] already run, and calls
 *  [onTimeout] at zero. */
@Composable
fun rememberPromptCountdown(
    durationMs: Long,
    onTimeout: () -> Unit,
    restartKey: Any? = null,
    held: Boolean = false,
    elapsedMs: Long = 0L,
): PromptCountdown {
    val clock = remember(restartKey, durationMs) {
        val total = durationMs.coerceAtLeast(1L)
        PromptCountdown(total, PromptCountdown.startLeftMs(total, elapsedMs))
    }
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

/** A card that only closes itself: the X carries its own clock. */
@Composable
fun CountdownCloseButton(
    durationMs: Long,
    onClose: () -> Unit,
    onTimeout: () -> Unit,
    modifier: Modifier = Modifier,
    restartKey: Any? = null,
    held: Boolean = false,
    tint: Color = LocalContentColor.current,
) = CountdownCloseButton(
    rememberPromptCountdown(durationMs, onTimeout, restartKey, held),
    onClose,
    modifier,
    tint,
)

/**
 * The X of a timed prompt, inside a thin circle. With a [countdown] a thick ring over the circle
 * drains clockwise from twelve o'clock as the time runs out, as Google Maps draws it, and the thin
 * circle is what has drained; with none it is the X in its circle, for a prompt whose clock is on
 * another control. [tint] is the X and the circle: the on-color of the card it sits on. The ring
 * is a sweep from `primary` at its moving end to `primary` at [TAIL_ALPHA] at the other.
 */
@Composable
fun CountdownCloseButton(
    countdown: PromptCountdown?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    val head = MaterialTheme.colorScheme.primary
    IconButton(onClick = onClose, modifier = modifier.dpadHighlight(CircleShape)) {
        Box(
            Modifier
                .size(RING_DP.dp)
                .drawWithCache {
                    val stroke = STROKE_DP.dp.toPx()
                    val inset = stroke / 2f
                    val arcSize = Size(size.width - stroke, size.height - stroke)
                    val radius = (size.minDimension - stroke) / 2f
                    val brush = Brush.sweepGradient(listOf(head, head.copy(alpha = TAIL_ALPHA)), size.center)
                    val circle = tint.copy(alpha = CIRCLE_ALPHA)
                    val circleStyle = Stroke(CIRCLE_DP.dp.toPx())
                    // A square end with a round cap drawn on the moving end only: a round cap
                    // reaches back past the sweep's seam and took the faint color there, and a
                    // drawn cap on the faint end doubles its alpha where it overlaps the arc.
                    val arcStyle = Stroke(stroke, cap = StrokeCap.Butt)
                    onDrawBehind {
                        val f = countdown?.fractionLeft() ?: 0f
                        // The thin circle only where the ring has drained, so the two never mix.
                        if (f < 1f) drawArc(circle, -90f, 360f * (1f - f), false, Offset(inset, inset), arcSize, style = circleStyle)
                        if (f > 0f) {
                            // Turned so the arc starts at its moving end and the gradient moves
                            // with it; it runs clockwise from there back to twelve o'clock.
                            val start = -90f + 360f * (1f - f)
                            rotate(start) {
                                drawArc(brush, 0f, 360f * f, false, Offset(inset, inset), arcSize, style = arcStyle)
                            }
                            val a = Math.toRadians(start.toDouble())
                            val c = size.center
                            drawCircle(head, stroke / 2f, Offset(c.x + radius * cos(a).toFloat(), c.y + radius * sin(a).toFloat()))
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val label = if (countdown == null) {
                stringResource(R.string.mapscreen_dismiss)
            } else {
                val seconds by remember(countdown) { derivedStateOf { PromptCountdown.secondsLeft(countdown.shown.longValue) } }
                pluralStringResource(R.plurals.countdown_close, seconds, seconds)
            }
            Icon(Sym.Close, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * The app's filled primary pill for the action a timed prompt takes at zero. With a [countdown]
 * the pill starts as `primaryContainer` inside a `primary` outline, and a `primary` fill runs
 * across it from its start edge as the time runs out; the action happens when the fill reaches
 * the far edge, as Android Auto draws a timed button. The label is drawn twice, in each part's own
 * on-color, so it reads on both. Without a countdown it is the plain filled pill. Built by hand
 * rather than as a Material `Button`, whose 48 dp touch box would put the fill outside the 40 dp
 * pill. A pill on a surface that is not the theme's (the turn card's own green or teal) passes
 * [colors] taken from that surface ([PillColors.onCard]).
 */
@Composable
fun CountdownPillButton(
    label: String,
    onClick: () -> Unit,
    countdown: PromptCountdown?,
    modifier: Modifier = Modifier,
    colors: PillColors? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val fill = colors?.fill ?: scheme.primary
    val fillInk = colors?.fillInk ?: scheme.onPrimary
    val base = if (countdown == null) fill else colors?.base ?: scheme.primaryContainer
    val baseInk = if (countdown == null) fillInk else colors?.baseInk ?: scheme.onPrimaryContainer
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

private const val RING_DP = 36
private const val STROKE_DP = 3
private const val CIRCLE_DP = 1.5f
/** The circle is the card's on-color at this alpha: 3.1:1 or more against each card it sits on. */
private const val CIRCLE_ALPHA = 0.5f
/** The ring's faint end: 2:1 or more against each card. */
private const val TAIL_ALPHA = 0.6f
private const val PILL_OUTLINE_DP = 1.5f

/**
 * A [CountdownPillButton]'s colors: [fill] runs across the pill as the time runs out, over [base];
 * each part draws the label in its own ink. The outline is [fill].
 */
data class PillColors(val fill: Color, val fillInk: Color, val base: Color, val baseInk: Color) {
    companion object {
        /** On a card whose text is [ink] (the turn card's white on Vela's green or teal, or the
         *  wallpaper container's on-color): the unfilled part the card's color moved 25 percent
         *  away from the ink, with the ink as its text (10:1 on Vela's green); the fill the ink,
         *  with the card's color as its text (7:1). Both halves keep about the card's own contrast,
         *  and the pill never matches the card. */
        fun onCard(card: Color, ink: Color = Color.White): PillColors =
            PillColors(
                fill = ink,
                fillInk = card,
                base = lerp(card, if (ink.luminance() > 0.5f) Color.Black else Color.White, CARD_BASE_DARKEN),
                baseInk = ink,
            )

        private const val CARD_BASE_DARKEN = 0.25f
    }
}
