package app.vela.ui.motion

import android.content.Context
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ripple
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import app.vela.ui.place.SheetMotion
import app.vela.ui.place.SheetTiming
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Every duration and easing the app's transitions use, by family (SPEC 10.1): sheets, full-screen pages, the switch between
 * sibling pages, dialogs, menus, map chrome and content swapped in place. A transition takes its numbers from here and from
 * nowhere else; this file replaced the per-surface `tween(250)` and `tween(200)` of `SheetTransition` and `PageTransitions`.
 * "Measured" = read off a recording of Google Maps; "unmeasured" = Material 3 standard motion where no measurement exists
 * yet. The place-sheet numbers are referenced from [SheetTiming], never copied.
 *
 * Motion ignores the system animator scale (the same rule as [SheetMotion.Fixed]) and is instant when the system "remove
 * animations" setting is on (animator duration scale 0): [animationsRemoved], [effectiveMs]. [VelaPage], [ChromeVisible] and
 * [rememberSheetSlide] run on that rule; the AnimatedVisibility / AnimatedContent / NavHost transitions below follow the
 * system scale (Compose reads it from the window), which is 0 under "remove animations" and so instant as well.
 */
internal object VelaMotion {
    // ---- Sheets (measured) ----

    /** sheetRise: a sheet rises from the bottom edge in 300 ms (a recording of Google Maps' place sheet enter; [SheetTiming.ENTER_MS]). */
    const val SHEET_RISE_MS = SheetTiming.ENTER_MS
    val SHEET_RISE_EASING: Easing get() = SheetTiming.ENTER_EASING

    /** sheetFall: a sheet slides off the bottom edge in 180 ms (a 90 fps recording of Google's place close; [SheetTiming.CLOSE_MS]). */
    const val SHEET_FALL_MS = SheetTiming.CLOSE_MS
    val SHEET_FALL_EASING: Easing get() = SheetTiming.CLOSE_EASING

    // ---- Full-screen pages ----

    /** pageForward: a page opened from a row or button rises like a full-height sheet: 8 percent of the screen height plus a fade from 0, with the sheet's enter timing (derived from sheetRise, unmeasured for pages). */
    const val PAGE_FORWARD_MS = SHEET_RISE_MS
    /** pageBack: the page falls 8 percent of the screen height and fades out with the sheet's close timing (derived from sheetFall, unmeasured for pages). */
    const val PAGE_BACK_MS = SHEET_FALL_MS
    /** Travel of a page's rise and fall, as a fraction of the screen height (unmeasured; a short travel reads as a rise, not a slide of the whole screen). */
    const val PAGE_TRAVEL = 0.08f

    /** sharedAxisX: incoming slides in 30 dp while fading in; Material 3 shared axis, unmeasured. */
    const val SHARED_AXIS_MS = 300
    const val SHARED_AXIS_OUT_MS = 90
    const val SHARED_AXIS_DP = 30
    /** The incoming fade starts when the outgoing one ends (Material 3), so the two never both show half transparent. */
    const val SHARED_AXIS_IN_FADE_DELAY_MS = SHARED_AXIS_OUT_MS

    // ---- Content and chrome (all unmeasured, Material 3 standard motion) ----

    /** fadeThrough: content swapped in place: 90 ms out, then 210 ms in (Material 3 fade through; scale 0.92 to 1 on the incoming). */
    const val FADE_THROUGH_OUT_MS = 90
    const val FADE_THROUGH_IN_MS = 210
    const val FADE_THROUGH_SCALE = 0.92f

    /** dialog: scale 0.92 to 1 plus fade, 150 ms in and 75 ms out (Material 3 dialog, unmeasured). */
    const val DIALOG_IN_MS = 150
    const val DIALOG_OUT_MS = 75
    const val DIALOG_SCALE = 0.92f

    /** menu: scale 0.9 to 1 from the anchor corner plus fade, 100 ms in (Google's popup enter) and 75 ms out (Google's popup exit). */
    const val MENU_IN_MS = 100
    const val MENU_OUT_MS = 75
    const val MENU_SCALE = 0.9f

    /** chromeAppear / chromeDisappear: map buttons, chips and small cards fade and scale 0.9 to 1, 150 ms in and 100 ms out (unmeasured). */
    const val CHROME_IN_MS = 150
    const val CHROME_OUT_MS = 100
    const val CHROME_SCALE = 0.9f

    /** chromeAfterSheet: map buttons returning after a sheet closes fade in over 300 ms. A rough observation of Google Maps (roughly 300 to 500 ms in the inventory recordings), not a measurement. */
    const val CHROME_AFTER_SHEET_IN_MS = 300

    /** Material 3 standard decelerate for things entering and standard accelerate for things leaving (unmeasured families only). */
    val STANDARD_IN: Easing = CubicBezierEasing(0f, 0f, 0f, 1f)
    val STANDARD_OUT: Easing = CubicBezierEasing(0.3f, 0f, 1f, 1f)

    /** One row of the table: a family with its enter and exit duration, for the unit test and the SPEC table. */
    data class Family(val name: String, val enterMs: Int, val exitMs: Int)

    val families: List<Family> = listOf(
        Family("sheet", SHEET_RISE_MS, SHEET_FALL_MS),
        Family("page", PAGE_FORWARD_MS, PAGE_BACK_MS),
        Family("sharedAxisX", SHARED_AXIS_MS, SHARED_AXIS_OUT_MS),
        Family("fadeThrough", FADE_THROUGH_IN_MS, FADE_THROUGH_OUT_MS),
        Family("dialog", DIALOG_IN_MS, DIALOG_OUT_MS),
        Family("menu", MENU_IN_MS, MENU_OUT_MS),
        Family("chrome", CHROME_IN_MS, CHROME_OUT_MS),
        Family("chromeAfterSheet", CHROME_AFTER_SHEET_IN_MS, CHROME_OUT_MS),
    )

    /** The duration to play: 0 (a cut) when the system "remove animations" setting is on, else [ms]. */
    fun effectiveMs(ms: Int, removed: Boolean): Int = if (removed) 0 else ms

    /** True when the system animator duration scale is 0 (Developer options "remove animations" / Settings accessibility). */
    fun animationsRemoved(context: Context): Boolean =
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    // ---- Transitions for AnimatedVisibility / AnimatedContent ----

    val fadeThroughIn: EnterTransition = fadeIn(tween(FADE_THROUGH_IN_MS, FADE_THROUGH_OUT_MS, STANDARD_IN)) +
        scaleIn(tween(FADE_THROUGH_IN_MS, FADE_THROUGH_OUT_MS, STANDARD_IN), FADE_THROUGH_SCALE)
    val fadeThroughOut: ExitTransition = fadeOut(tween(FADE_THROUGH_OUT_MS, 0, STANDARD_OUT))

    val dialogIn: EnterTransition = fadeIn(tween(DIALOG_IN_MS, 0, STANDARD_IN)) + scaleIn(tween(DIALOG_IN_MS, 0, STANDARD_IN), DIALOG_SCALE)
    val dialogOut: ExitTransition = fadeOut(tween(DIALOG_OUT_MS, 0, STANDARD_OUT)) + scaleOut(tween(DIALOG_OUT_MS, 0, STANDARD_OUT), DIALOG_SCALE)

    /** Menu transitions grow from the corner that touches the anchor ([origin], e.g. TransformOrigin(1f, 0f) for a top-right anchor). */
    fun menuIn(origin: TransformOrigin = TransformOrigin(0f, 0f)): EnterTransition =
        fadeIn(tween(MENU_IN_MS, 0, STANDARD_IN)) + scaleIn(tween(MENU_IN_MS, 0, STANDARD_IN), MENU_SCALE, origin)
    fun menuOut(origin: TransformOrigin = TransformOrigin(0f, 0f)): ExitTransition =
        fadeOut(tween(MENU_OUT_MS, 0, STANDARD_OUT)) + scaleOut(tween(MENU_OUT_MS, 0, STANDARD_OUT), MENU_SCALE, origin)

    val chromeAppear: EnterTransition = fadeIn(tween(CHROME_IN_MS, 0, STANDARD_IN)) + scaleIn(tween(CHROME_IN_MS, 0, STANDARD_IN), CHROME_SCALE)
    val chromeDisappear: ExitTransition = fadeOut(tween(CHROME_OUT_MS, 0, STANDARD_OUT)) + scaleOut(tween(CHROME_OUT_MS, 0, STANDARD_OUT), CHROME_SCALE)
    val chromeAppearAfterSheet: EnterTransition = fadeIn(tween(CHROME_AFTER_SHEET_IN_MS, 0, STANDARD_IN)) + scaleIn(tween(CHROME_AFTER_SHEET_IN_MS, 0, STANDARD_IN), CHROME_SCALE)

    // ---- Small named blocks for in-place changes (unmeasured, Material 3 standard motion) ----

    /** iconSwap: a glyph swapped in place (mic to clear, play to pause) crossfades over the chrome's 150 ms in tier. Use with `Crossfade(animationSpec = VelaMotion.iconSwap)`. */
    val iconSwap: FiniteAnimationSpec<Float> = tween(CHROME_IN_MS, 0, STANDARD_IN)

    /** itemPlacement: a lazy list item that moves (neighbors gliding after an insert or removal), for `Modifier.animateItem(placementSpec = ...)`. */
    val itemPlacement: FiniteAnimationSpec<IntOffset> = tween(FADE_THROUGH_IN_MS, 0, STANDARD_IN)

    /** itemFadeIn / itemFadeOut: a lazy list item appearing or leaving, for `animateItem(fadeInSpec = ..., fadeOutSpec = ...)`. */
    val itemFadeIn: FiniteAnimationSpec<Float> = tween(CHROME_IN_MS, 0, STANDARD_IN)
    val itemFadeOut: FiniteAnimationSpec<Float> = tween(CHROME_OUT_MS, 0, STANDARD_OUT)

    /** colorSpec: a fill, tint or text color changing (a chip selected, a button enabled), for `animateColorAsState(animationSpec = ...)`. */
    val colorSpec: FiniteAnimationSpec<Color> = tween(CHROME_IN_MS, 0, STANDARD_IN)

    /** sizeSpec: a container resizing to its content, for `Modifier.animateContentSize(animationSpec = ...)`. */
    val sizeSpec: FiniteAnimationSpec<IntSize> = tween(FADE_THROUGH_IN_MS, 0, STANDARD_IN)

    /**
     * progressSpec: a bar's displayed value moving to a newly reported value (a download percent arriving a few times a
     * second), for `Animatable.animateTo` in [app.vela.ui.VelaProgressBar]. A value below the displayed one (a new download) snaps.
     */
    val progressSpec: FiniteAnimationSpec<Float> = tween(FADE_THROUGH_IN_MS, 0, STANDARD_IN)

    /** inlineEnter / inlineExit: a small inline element that grows in height (a row revealed by a toggle, a banner): expand plus fade in, shrink plus fade out. Use with `AnimatedVisibility`. */
    val inlineEnter: EnterTransition = expandVertically(tween(FADE_THROUGH_IN_MS, 0, STANDARD_IN)) + fadeIn(tween(CHROME_IN_MS, 0, STANDARD_IN))
    val inlineExit: ExitTransition = shrinkVertically(tween(CHROME_OUT_MS, 0, STANDARD_OUT)) + fadeOut(tween(CHROME_OUT_MS, 0, STANDARD_OUT))

    // ---- Sheets and pages for AnimatedContent / NavHost ----

    /** A sheet rising from the bottom edge and falling back off it, for `AnimatedContent` (the sheets of `SheetTransition`). */
    val sheetRise: EnterTransition = slideInVertically(tween(SHEET_RISE_MS, 0, SHEET_RISE_EASING)) { it }
    val sheetFall: ExitTransition = slideOutVertically(tween(SHEET_FALL_MS, 0, SHEET_FALL_EASING)) { it }

    /** pageForward / pageBack as enter and exit transitions, for a NavHost destination that opens from the map and returns to it. */
    val pageIn: EnterTransition = slideInVertically(tween(PAGE_FORWARD_MS, 0, SHEET_RISE_EASING)) { (PAGE_TRAVEL * it).toInt() } +
        fadeIn(tween(PAGE_FORWARD_MS, 0, SHEET_RISE_EASING))
    val pageOut: ExitTransition = slideOutVertically(tween(PAGE_BACK_MS, 0, SHEET_FALL_EASING)) { (PAGE_TRAVEL * it).toInt() } +
        fadeOut(tween(PAGE_BACK_MS, 0, SHEET_FALL_EASING))

    /** The incoming half of sharedAxisX: slides in from the end ([forward]) or the start (back) by 30 dp and fades in after the outgoing page has faded. */
    fun sharedAxisIn(forward: Boolean, density: Float): EnterTransition {
        val sign = if (forward) 1 else -1
        return slideInHorizontally(tween(SHARED_AXIS_MS, 0, SHEET_RISE_EASING)) { (SHARED_AXIS_DP * sign * density).toInt() } +
            fadeIn(tween(SHARED_AXIS_MS - SHARED_AXIS_OUT_MS, SHARED_AXIS_IN_FADE_DELAY_MS, STANDARD_IN))
    }

    /** The incoming page of a step back: the same 30 dp slide from the start, with no fade (the page underneath is already opaque). */
    fun sharedAxisBackIn(density: Float): EnterTransition =
        slideInHorizontally(tween(SHARED_AXIS_MS, 0, SHEET_RISE_EASING)) { (-SHARED_AXIS_DP * density).toInt() }

    /** The outgoing half of sharedAxisX: a 90 ms fade. */
    val sharedAxisOut: ExitTransition = fadeOut(tween(SHARED_AXIS_OUT_MS, 0, STANDARD_OUT))

    /**
     * sharedAxisX for AnimatedContent: [forward] slides the incoming from the end (30 dp) and the outgoing fades; back
     * mirrors it. Put an opaque background behind the AnimatedContent so the layer under it never shows through the fades.
     */
    fun <S> sharedAxisX(forward: Boolean, density: Float): AnimatedContentTransitionScope<S>.() -> ContentTransform = {
        sharedAxisIn(forward, density) togetherWith sharedAxisOut
    }

    /** fadeThrough for AnimatedContent. */
    fun <S> fadeThrough(): AnimatedContentTransitionScope<S>.() -> ContentTransform = { fadeThroughIn togetherWith fadeThroughOut }
}

private class PresenceSpec(val enterMs: Int, val enterEasing: Easing, val exitMs: Int, val exitEasing: Easing)

private class Held { var content: (@Composable () -> Unit)? = null }

/**
 * Keeps [content] composed while [visible] and until its exit ends, driving one 0..1 progress with an Animatable on the
 * fixed motion scale. The progress is read only in the layer block (draw phase), so the content never recomposes per frame.
 * The last content lambda given while visible is the one drawn during the exit, so state the caller cleared at the same
 * moment does not blank the page mid-exit. Touches are swallowed during the exit. [onExitFinished] runs when it ends.
 */
@Composable
private fun VelaPresence(
    visible: Boolean,
    spec: PresenceSpec,
    modifier: Modifier,
    onExitFinished: () -> Unit,
    layer: GraphicsLayerScope.(Float) -> Unit,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val progress = remember { Animatable(0f) }
    var mounted by remember { mutableStateOf(visible) }
    var exiting by remember { mutableStateOf(false) }
    val held = remember { Held() }
    // The lambda drawn is a plain value here, not a read of [held] inside the Box lambda: a Box lambda that only captured
    // [held] would be skipped when [content] changes and keep drawing the old content.
    val shown = if (visible) content.also { held.content = it } else held.content
    val finished by rememberUpdatedState(onExitFinished)
    LaunchedEffect(visible) {
        withContext(SheetMotion.Fixed) {
            val removed = VelaMotion.animationsRemoved(context)
            if (visible) {
                mounted = true
                exiting = false
                val ms = VelaMotion.effectiveMs(spec.enterMs, removed)
                if (ms == 0) progress.snapTo(1f) else progress.animateTo(1f, tween(ms, easing = spec.enterEasing))
            } else if (mounted) {
                exiting = true
                val ms = VelaMotion.effectiveMs(spec.exitMs, removed)
                if (ms == 0) progress.snapTo(0f) else progress.animateTo(0f, tween(ms, easing = spec.exitEasing))
                mounted = false
                exiting = false
                finished()
            }
        }
    }
    if (mounted) {
        Box(modifier.graphicsLayer { layer(progress.value) }) {
            shown?.invoke()
            if (exiting) {
                Box(
                    Modifier.matchParentSize().pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent().changes.forEach { it.consume() }
                        }
                    },
                )
            }
        }
    }
}

private val PAGE_SPEC = PresenceSpec(VelaMotion.PAGE_FORWARD_MS, VelaMotion.SHEET_RISE_EASING, VelaMotion.PAGE_BACK_MS, VelaMotion.SHEET_FALL_EASING)
private val CHROME_SPEC = PresenceSpec(VelaMotion.CHROME_IN_MS, VelaMotion.STANDARD_IN, VelaMotion.CHROME_OUT_MS, VelaMotion.STANDARD_OUT)
private val CHROME_AFTER_SHEET_SPEC = PresenceSpec(VelaMotion.CHROME_AFTER_SHEET_IN_MS, VelaMotion.STANDARD_IN, VelaMotion.CHROME_OUT_MS, VelaMotion.STANDARD_OUT)

/**
 * pageForward / pageBack: a full-screen page that rises from the bottom edge (8 percent of the screen height plus a fade)
 * when [visible] turns true and falls when it turns false. The page underneath stays put. [onExitFinished] runs when the fall ends.
 * Use [VelaPageHost] for a page whose own close button clears the caller's state: it runs the exit first.
 */
@Composable
internal fun VelaPage(
    visible: Boolean,
    modifier: Modifier = Modifier.fillMaxSize(),
    onExitFinished: () -> Unit = {},
    content: @Composable () -> Unit,
) = VelaPresence(visible, PAGE_SPEC, modifier, onExitFinished, { p ->
    translationY = (1f - p) * VelaMotion.PAGE_TRAVEL * size.height
    alpha = p
}, content)

/**
 * A page the caller composes with `if (state.x) Page(...)`: it rises when composed and, when its close is asked for (the X,
 * the on-screen back, or the system Back), plays the fall with its state intact and only then calls [onClosed], which clears
 * the caller's state. [content] receives the close action to wire to every way out of the page.
 */
@Composable
internal fun VelaPageHost(
    onClosed: () -> Unit,
    modifier: Modifier = Modifier.fillMaxSize(),
    content: @Composable (close: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(true) }
    val close = remember { { open = false } }
    BackHandler(enabled = open) { close() }
    VelaPage(visible = open, modifier = modifier, onExitFinished = onClosed) { content(close) }
}

/** chromeAppear / chromeDisappear for a map button, chip or small card: fade plus scale 0.9 to 1. [afterSheet] uses the 300 ms in of a button returning after a sheet closes. */
@Composable
internal fun ChromeVisible(
    visible: Boolean,
    modifier: Modifier = Modifier,
    afterSheet: Boolean = false,
    content: @Composable () -> Unit,
) = VelaPresence(visible, if (afterSheet) CHROME_AFTER_SHEET_SPEC else CHROME_SPEC, modifier, {}, { p ->
    val s = VelaMotion.CHROME_SCALE + (1f - VelaMotion.CHROME_SCALE) * p
    scaleX = s
    scaleY = s
    alpha = p
}, content)

/**
 * sheetRise / sheetFall for a panel the host keeps composed while it is open: [offset] is 1 with the panel one height below
 * its rest and 0 at rest. [rememberSheetSlide] rises it whenever `shown` turns true; [close] runs the fall and then [close]'s
 * `done`, which clears the caller's state, so the panel keeps its content for the whole fall. Fixed motion scale, instant
 * under "remove animations". Apply [slide] to the panel; the offset is read in the layer block only.
 */
internal class SheetSlide(
    val offset: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val context: Context,
) {
    private var job: kotlinx.coroutines.Job? = null

    fun close(done: () -> Unit) {
        if (job?.isActive == true) return
        job = scope.launch(SheetMotion.Fixed) {
            val ms = VelaMotion.effectiveMs(VelaMotion.SHEET_FALL_MS, VelaMotion.animationsRemoved(context))
            if (ms == 0) offset.snapTo(1f) else offset.animateTo(1f, tween(ms, easing = VelaMotion.SHEET_FALL_EASING))
            done()
        }
    }

    fun slide(): Modifier = Modifier.graphicsLayer { translationY = offset.value * size.height }
}

@Composable
internal fun rememberSheetSlide(shown: Boolean): SheetSlide {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val offset = remember { Animatable(1f) }
    LaunchedEffect(shown) {
        if (!shown) { offset.snapTo(1f); return@LaunchedEffect }
        withContext(SheetMotion.Fixed) {
            val ms = VelaMotion.effectiveMs(VelaMotion.SHEET_RISE_MS, VelaMotion.animationsRemoved(context))
            offset.snapTo(1f)
            if (ms == 0) offset.snapTo(0f) else offset.animateTo(0f, tween(ms, easing = VelaMotion.SHEET_RISE_EASING))
        }
    }
    return remember(offset) { SheetSlide(offset, scope, context) }
}

/**
 * pressFeedback: the one press look for a custom-gesture button (a surface built on `detectTapGestures` because a
 * `.clickable` would add a second focus target). It draws the Material 3 ripple a `.clickable` surface draws, from the same
 * press events, and fires [onTap] on a tap. Put it after the background and before the padding so the ripple covers the
 * whole surface; pass [shape] when the surface is not rectangular so the ripple is clipped to it. It adds no focus target
 * and no semantics.
 */
internal fun Modifier.pressFeedback(shape: Shape? = null, onTap: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val tap by rememberUpdatedState(onTap)
    this
        .then(if (shape != null) Modifier.clip(shape) else Modifier)
        .indication(source, ripple())
        // dpad-ok: shared tap-ripple modifier for controls whose D-pad key/focus handler is attached by the caller.
        .pointerInput(source) {
            detectTapGestures(
                onPress = { offset ->
                    val press = PressInteraction.Press(offset)
                    source.emit(press)
                    source.emit(if (tryAwaitRelease()) PressInteraction.Release(press) else PressInteraction.Cancel(press))
                },
                onTap = { tap() },
            )
        }
}
