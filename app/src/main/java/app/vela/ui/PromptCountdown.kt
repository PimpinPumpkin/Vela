package app.vela.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.ui.icons.Sym

/**
 * The clock of a prompt that goes away by itself (the faster-route offer, the heads-up card, the
 * tap-to-stop offer). The time left is drawn on the button whose action happens at zero, as Google
 * Maps draws it: a faint shade that runs across that pill from its start edge
 * ([TimedPromptButton]). That can be the dismiss as well as the action.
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

/**
 * A button on a prompt that goes away by itself, drawn as Google Maps draws the buttons of its
 * timed prompts: a pill [HEIGHT_DP] tall with its label on up to two lines. [primary] is the
 * action, the app's filled pill in `primary`. Otherwise it is the quiet pill, [ink] at
 * [QUIET_ALPHA] over [card]. With a [countdown] a shade ([timerShade]) runs across the pill from its
 * start edge, and the prompt acts when it reaches the far edge. Only the button whose action
 * happens at zero carries it. [ink] is the card's on-color, and [card] its color. With an [icon]
 * the pill shows the icon, and [label] is only what TalkBack reads.
 */
@Composable
fun TimedPromptButton(
    label: String,
    onClick: () -> Unit,
    countdown: PromptCountdown?,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    ink: Color = LocalContentColor.current,
    card: Color = MaterialTheme.colorScheme.surface,
    icon: ImageVector? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val bg = if (primary) scheme.primary else ink.copy(alpha = QUIET_ALPHA).compositeOver(card)
    val fg = if (primary) scheme.onPrimary else ink
    val shade = remember(bg, fg) { timerShade(bg, fg) }
    val spoken = if (countdown == null) {
        label
    } else {
        val seconds by remember(countdown) { derivedStateOf { PromptCountdown.secondsLeft(countdown.shown.longValue) } }
        pluralStringResource(R.plurals.countdown_action, seconds, label, seconds)
    }
    Box(
        modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            // The focus ring and the press ripple wrap the pill's drawing, so the shade never
            // paints over them. Key-driven, the ring is the only focus mark: no gray focus layer.
            .dpadHighlight(CircleShape)
            .dpadClickable(onClick = onClick)
            .drawBehind {
                drawRect(bg)
                // Under the label, so the label stays crisp.
                val w = size.width * (1f - (countdown?.fractionLeft() ?: 1f))
                if (w > 0f) {
                    val x = if (layoutDirection == LayoutDirection.Rtl) size.width - w else 0f
                    drawRect(shade, topLeft = Offset(x, 0f), size = Size(w, size.height))
                }
            }
            .clearAndSetSemantics {
                contentDescription = spoken
                role = Role.Button
            }
            .defaultMinSize(minWidth = (if (icon != null) ICON_W_DP else MIN_W_DP).dp, minHeight = HEIGHT_DP.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(24.dp))
        } else {
            Text(
                label,
                style = MaterialTheme.typography.titleSmall,
                color = fg,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * The dismiss of a prompt: the quiet pill with an X, [ICON_W_DP] wide, so the action beside it
 * gets the rest of the row. [label] is what TalkBack reads ("Dismiss", "Got it").
 */
@Composable
fun TimedCloseButton(
    label: String,
    onClick: () -> Unit,
    countdown: PromptCountdown?,
    modifier: Modifier = Modifier,
    ink: Color = LocalContentColor.current,
    card: Color = MaterialTheme.colorScheme.surface,
) = TimedPromptButton(label, onClick, countdown, modifier, primary = false, ink = ink, card = card, icon = Sym.Close)

/** Google Maps' prompt button height. */
private const val HEIGHT_DP = 56
private const val MIN_W_DP = 96
/** The X pill's width: wider than tall, so the time-left shade reads as a sweep. */
private const val ICON_W_DP = 80
/** The quiet pill: the card's on-color at this alpha over the card, a step off the card itself. */
private const val QUIET_ALPHA = 0.10f

/**
 * The color of the time-left shade on a pill of [pill] color with a label in [label]. Black or
 * white, whichever moves the pill away from its label, so the label only gains contrast, at the
 * least alpha from [SHADE_MIN_ALPHA] that sets it [SHADE_CONTRAST] off the pill. A pill too close to
 * black or white for that (the quiet pill on a white card) takes the label's own color instead, as
 * far as the label keeps [LABEL_CONTRAST].
 */
internal fun timerShade(pill: Color, label: Color): Color {
    val base = pill.copy(alpha = 1f)
    val ink = label.compositeOver(base)
    val away = if (ink.luminance() > base.luminance()) Color.Black else Color.White
    fun mix(c: Color, a: Float) = c.copy(alpha = a).compositeOver(base)
    var a = SHADE_MIN_ALPHA
    while (a <= SHADE_MAX_ALPHA + 1e-4f) {
        val c = mix(away, a)
        if (contrast(c, base) >= SHADE_CONTRAST) return c
        a += 0.01f
    }
    var best = mix(ink, SHADE_MIN_ALPHA)
    a = SHADE_MIN_ALPHA
    while (a <= SHADE_MAX_ALPHA + 1e-4f) {
        val c = mix(ink, a)
        if (contrast(ink, c) < LABEL_CONTRAST) break
        best = c
        if (contrast(c, base) >= SHADE_CONTRAST) break
        a += 0.01f
    }
    val awayMost = mix(away, SHADE_MAX_ALPHA)
    return if (contrast(awayMost, base) > contrast(best, base)) awayMost else best
}

/** WCAG contrast ratio of two opaque colors. */
internal fun contrast(a: Color, b: Color): Float {
    val la = a.luminance()
    val lb = b.luminance()
    return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
}

/** Google Maps' prompt timer is its on-neutral color at 16%; the shade is never fainter. */
private const val SHADE_MIN_ALPHA = 0.16f
private const val SHADE_MAX_ALPHA = 0.6f
/** The shaded part against the rest of the pill. */
private const val SHADE_CONTRAST = 1.6f
private const val LABEL_CONTRAST = 4.5f
