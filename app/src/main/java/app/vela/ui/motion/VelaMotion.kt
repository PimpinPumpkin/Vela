package app.vela.ui.motion

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer

/**
 * Every time, curve and threshold of the sheets, pages, menus and dialogs, by role (SPEC 10.1). They take their numbers from
 * here and from nowhere else. "Google" = the value Google Maps uses for the same movement, "recorded" = fitted to a screen recording of
 * it, "Android" = the platform's own. Everything runs on Compose's clock, which follows the system's animator scale, so
 * "Remove animations" makes all of it instant.
 */
internal object VelaMotion {
    // ---- Curves (Google) ----

    /** 1 - (1 - t)^5: every sheet and card. */
    val QUINTIC: Easing = Easing { t -> 1f - (1f - t).let { it * it * it * it * it } }
    /** Coming in. */
    val STANDARD_IN: Easing = CubicBezierEasing(0f, 0f, 0.2f, 1f)
    /** Leaving. */
    val STANDARD_OUT: Easing = CubicBezierEasing(0.4f, 0f, 1f, 1f)
    /** A whole page moving. */
    val PAGE_EASING: Easing = CubicBezierEasing(0.25f, 0f, 0f, 1f)

    // ---- Sheets (Google, checked against recorded drags) ----

    /** After the finger lifts, always, whatever the distance. */
    const val SETTLE_MS = 500
    /** Moved by a tap or by the app. */
    const val STEP_MS = 150
    /** Over this speed (dp/s) the sheet goes to the stop nearest to where [COAST_S] seconds at that speed would take it. */
    const val THROW_DPS = 400f
    const val COAST_S = 0.3f
    /** A slower release goes to the nearest stop, or to the next one once this share of the way there is done. */
    const val COMMIT = 0.2f
    /** The results list's own share (recorded: back at 24 %, on at 29 %). */
    const val LIST_COMMIT = 0.27f
    /** A sheet dropping because the map under it was dragged (Vela: at [STEP_MS] the unasked drop read as a blink). */
    val MAP_DROP: FiniteAnimationSpec<Float> = spring(Spring.DampingRatioNoBouncy, 140f)
    /** The screen over a sheet darkens over the last fifth of the way from its middle stop to full, to 31 of 255 black. */
    const val DIM_FROM = 0.8f
    const val DIM = 31f / 255f

    /** A sheet that opens comes up from the edge in [STEP_MS] on [QUINTIC]; closed, it falls off it (recorded). */
    const val SHEET_FALL_MS = 180
    val SHEET_FALL_EASING: Easing = CubicBezierEasing(0.05f, 0.85f, 0.95f, 1f)

    /** A place over a full-height results list (read): it rises in [STACK_MS]; the list behind shrinks to [STACK_SCALE] from
     *  its top, sinks [STACK_DROP_DP] and pales by [STACK_COVER]. Closed, the place drops in [LIST_DROP_MS], even (recorded). */
    const val STACK_MS = STEP_MS
    const val STACK_SCALE = 0.95f
    const val STACK_DROP_DP = 15f
    const val STACK_COVER = 0.7f
    const val LIST_DROP_MS = 120

    /** The bars and cards of a drive and the step list, in on [STANDARD_IN], out on [STANDARD_OUT] (Google). */
    const val BAR_MS = 250

    // ---- Full pages ----

    /** The page over the map comes down [PAGE_SHIFT_DP] into place and goes on down when it leaves (Google). */
    const val PAGE_FORWARD_MS = 500
    const val PAGE_FADE_MS = 250
    const val PAGE_SHIFT_DP = 33

    /** A page beside a page (Android, the shared axis): the incoming slides in 30 dp and fades in when the old one has faded out. */
    const val SHARED_AXIS_MS = 300
    const val SHARED_AXIS_OUT_MS = 90
    const val SHARED_AXIS_DP = 30
    val SHARED_AXIS_EASING: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    // ---- Content, menus, dialogs ----

    /** Content that takes the place of a loading block (Google). */
    const val CONTENT_IN_MS = 150

    /** A dialog grows from [DIALOG_SCALE] on [QUINTIC] (Android). */
    const val DIALOG_IN_MS = 220
    const val DIALOG_SCALE = 0.9f

    /** A menu opens from the corner at its button, from [MENU_SCALE] and [MENU_ALPHA], both ways on [STANDARD_IN] (Google). */
    const val MENU_IN_MS = 100
    const val MENU_OUT_MS = 75
    const val MENU_SCALE = 0.75f
    const val MENU_ALPHA = 0.1f

    /** Small things that change in place (Google). */
    const val SMALL_MS = 100

    /** The gray blocks of a loading place, from the brighter tone to the darker, even, and back (recorded). */
    const val SKELETON_MS = 370

    // ---- Transitions for AnimatedContent and NavHost ----

    fun pageEnter(density: Float): EnterTransition =
        slideInVertically(tween(PAGE_FORWARD_MS, easing = PAGE_EASING)) { -(PAGE_SHIFT_DP * density).toInt() } + fadeIn(tween(PAGE_FADE_MS, easing = STANDARD_IN))

    fun pageExit(density: Float): ExitTransition =
        slideOutVertically(tween(PAGE_FADE_MS, easing = PAGE_EASING)) { (PAGE_SHIFT_DP * density).toInt() } + fadeOut(tween(PAGE_FADE_MS, easing = STANDARD_IN))

    /** [sign] 1 = the incoming page comes from the right, -1 = from the left. Needs something opaque behind both. */
    fun sharedAxisIn(sign: Int, density: Float): EnterTransition =
        slideInHorizontally(tween(SHARED_AXIS_MS, easing = SHARED_AXIS_EASING)) { (SHARED_AXIS_DP * sign * density).toInt() } +
            fadeIn(tween(SHARED_AXIS_MS - SHARED_AXIS_OUT_MS, SHARED_AXIS_OUT_MS, STANDARD_IN))

    fun sharedAxisOut(): ExitTransition = fadeOut(tween(SHARED_AXIS_OUT_MS, easing = STANDARD_OUT))
}

/** Grows and fades a dialog or menu surface in when it is composed, read in the draw only. [origin] is the corner it grows from. */
@Composable
internal fun rememberGrowIn(ms: Int, easing: Easing): Animatable<Float, AnimationVector1D> {
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) { p.animateTo(1f, tween(ms, easing = easing)) }
    return p
}

internal fun Modifier.growLayer(p: Animatable<Float, AnimationVector1D>, fromScale: Float, fromAlpha: Float = 0f, origin: () -> TransformOrigin = { TransformOrigin.Center }): Modifier =
    graphicsLayer {
        val s = fromScale + (1f - fromScale) * p.value
        scaleX = s
        scaleY = s
        alpha = fromAlpha + (1f - fromAlpha) * p.value
        transformOrigin = origin()
    }
