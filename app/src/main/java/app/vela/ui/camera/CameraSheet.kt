package app.vela.ui.camera

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.ui.PageTransitions
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.place.FLING_COMMIT_DPS
import app.vela.ui.place.sheetDragGestures
import app.vela.ui.rememberDpadAutoFocus
import app.vela.ui.theme.VelaTheme
import app.vela.ui.theme.isAppInAmoled
import kotlinx.coroutines.launch
import kotlin.math.abs

/** The sheet's half stop as a share of the screen, and the strip its full height leaves under the status bar (dp). */
internal const val CAMERA_SHEET_HALF = 0.55f
internal const val CAMERA_SHEET_GAP_DP = 8f

/** The heights the sheet stops at, in dp, lowest first: the picture with its buttons, half the screen where that is clear of both neighbors, and full. */
internal fun cameraSheetStops(screenH: Float, topInset: Float, peek: Float): List<Float> {
    val full = (screenH - topInset - CAMERA_SHEET_GAP_DP).coerceAtLeast(peek + 1f)
    val half = screenH * CAMERA_SHEET_HALF
    val out = arrayListOf(peek)
    if (half >= peek + 48f && half <= full - 48f) out.add(half)
    if (full > peek + 24f) out.add(full)
    return out
}

/** The lowest stop's height: the handle and the title, the 16:9 picture at the sheet's width, the buttons and the bottom inset. */
internal fun cameraSheetPeekDp(widthDp: Float, navBarDp: Float): Float = 133f + (minOf(widthDp, 600f) - 32f) * 9f / 16f + navBarDp

/** OK on the handle: the next stop up, and from the top back down to the lowest. */
internal fun cameraSheetNextStop(stops: List<Float>, now: Float): Float = stops.firstOrNull { it > now + 1f } ?: stops.first()

/**
 * Where a released sheet goes: a flick takes it at least one stop its way, a slow release to the stop nearest where it would coast to.
 * 0 is closed, and a slow drag closes only from a third of the way below the lowest stop. [velocity] is in dp a second, up is positive.
 */
internal fun cameraSheetSettle(stops: List<Float>, now: Float, coast: Float, velocity: Float): Float = when {
    velocity > FLING_COMMIT_DPS -> stops.firstOrNull { it > now && it >= coast } ?: stops.last()
    velocity < -FLING_COMMIT_DPS -> stops.lastOrNull { it < now && it <= maxOf(coast, stops.first()) } ?: 0f
    now < stops.first() * 2f / 3f -> 0f
    else -> stops.minBy { abs(it - coast) }
}

/** The activity a view's context belongs to. */
internal fun Context.activity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return null
}

/**
 * Draws [content] in a view of its own over the whole activity, so it stands above the map's buttons and can be as tall as the screen,
 * while a touch beside it still reaches the map: a ComposeView hands on a touch no composable takes.
 */
@Composable
internal fun OverActivity(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val latest: State<@Composable () -> Unit> = rememberUpdatedState(content)
    DisposableEffect(Unit) {
        val decor = context.activity()?.window?.decorView as? ViewGroup
        val view = ComposeView(context).apply {
            id = View.generateViewId() // saved state goes by the id; a shared one would collide with the app's own ComposeView
            setContent { VelaTheme { latest.value() } }
        }
        decor?.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        onDispose { decor?.removeView(view) }
    }
}

/**
 * A sheet that follows the finger from its [header] and from a scrolling [body] at its end, and settles like the app's other sheets. The
 * body takes the modifier it is given on whatever holds its scrolling part. The height is read only while laying out, so a moving sheet
 * never recomposes what is inside. [stops] gives the heights for a screen's height and width and its top and bottom insets, in dp.
 * [onSettled] gets the height in px the sheet came to rest at, 0 when it closed.
 */
@Composable
internal fun CameraSheetBase(
    dark: Boolean,
    stops: (Float, Float, Float, Float) -> List<Float>,
    onSettled: (Float) -> Unit,
    onClosed: () -> Unit,
    onBack: (close: () -> Unit) -> Unit = { it() },
    maxWidthDp: Float = 600f,
    header: @Composable (close: () -> Unit) -> Unit,
    body: @Composable ColumnScope.(Modifier) -> Unit,
) {
    val density = LocalDensity.current
    val settledNow by rememberUpdatedState(onSettled)
    val closedNow by rememberUpdatedState(onClosed)
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        val top = with(density) { WindowInsets.statusBars.getTop(density).toDp().value }
        val bottom = with(density) { WindowInsets.navigationBars.getBottom(density).toDp().value }
        val heights = remember(maxHeight.value, maxWidth.value, top, bottom) { stops(maxHeight.value, maxWidth.value, top, bottom) }
        val scope = rememberCoroutineScope()
        val h = remember { Animatable(0f) }
        val decay = remember { exponentialDecay<Float>(frictionMultiplier = 1.6f) }
        val px = density.density
        val handleFocus = rememberDpadAutoFocus() // D-pad: the sheet opens on its handle, and OK steps the height

        suspend fun move(to: Float, velocity: Float = 0f) {
            if (!PageTransitions.enabled.value) h.snapTo(to)
            else if (velocity != 0f) h.animateTo(to, spring(Spring.DampingRatioNoBouncy, 350f), velocity)
            else h.animateTo(to, tween(240))
            settledNow(to * px)
            if (to == 0f) closedNow()
        }
        val close: () -> Unit = { scope.launch { move(0f) } }
        LaunchedEffect(heights) { move(if (h.value < 1f) heights.first() else heights.minBy { abs(it - h.value) }) }
        fun dragBy(dyPx: Float) { scope.launch { h.snapTo((h.value - dyPx / px).coerceIn(0f, heights.last())) } }
        fun settle(vPx: Float) {
            val v = -vPx / px
            scope.launch { move(cameraSheetSettle(heights, h.value, decay.calculateTargetValue(h.value, v), v), v) }
        }
        val joined = remember(heights) {
            object : NestedScrollConnection {
                private var dragging = false
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    // Upward the sheet grows before its content scrolls.
                    if (available.y >= 0f || h.value >= heights.last() - 0.5f) return Offset.Zero
                    dragging = true
                    dragBy(available.y)
                    return Offset(0f, available.y)
                }

                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    // Downward it takes what the content, at its top, left over.
                    if (available.y <= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
                    dragging = true
                    dragBy(available.y)
                    return Offset(0f, available.y)
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (!dragging) return Velocity.Zero
                    dragging = false
                    settle(available.y)
                    return available
                }
            }
        }
        BackHandler { onBack(close) }
        Surface(
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            color = SheetPalette.bg(dark, isAppInAmoled()),
            contentColor = SheetPalette.ink(dark),
            shadowElevation = 4.dp,
            modifier = Modifier.widthIn(max = maxWidthDp.dp).fillMaxWidth().layout { m, c ->
                val tall = (h.value * px).toInt().coerceIn(0, c.maxHeight)
                val p = m.measure(c.copy(minHeight = tall, maxHeight = tall))
                layout(p.width, tall) { p.place(0, 0) }
            },
        ) {
            Column(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxWidth().pointerInput(heights) { sheetDragGestures(dragBy = { dragBy(it) }, settle = { settle(it) }) }) {
                    Box(
                        Modifier.fillMaxWidth().focusRequester(handleFocus).dpadHighlight(RoundedCornerShape(3.dp))
                            .clickable { scope.launch { move(cameraSheetNextStop(heights, h.value)) } }.heightIn(min = 20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(width = 36.dp, height = 4.dp).background(SheetPalette.dim(dark).copy(alpha = 0.4f), RoundedCornerShape(2.dp)))
                    }
                    header(close)
                }
                body(Modifier.weight(1f).fillMaxWidth().nestedScroll(joined))
            }
        }
    }
}

/** One camera's sheet: its name and a close button over a scrolling body. */
@Composable
internal fun CameraSheetFrame(dark: Boolean, title: String, subtitle: String, onSettled: (Float) -> Unit, onClosed: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    CameraSheetBase(
        dark, { h, w, top, bottom -> cameraSheetStops(h, top, cameraSheetPeekDp(w, bottom)) }, onSettled, onClosed,
        header = { close ->
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 18.sp, lineHeight = 22.sp, maxLines = 2)
                    Text(subtitle, fontSize = 13.sp, lineHeight = 17.sp, color = SheetPalette.dim(dark), maxLines = 1)
                }
                Box(
                    Modifier.size(32.dp).clip(CircleShape).background(SheetPalette.row(dark)).dpadHighlight(CircleShape).clickable { close() },
                    contentAlignment = Alignment.Center,
                ) { Icon(Sym.Close, contentDescription = stringResource(R.string.place_close), modifier = Modifier.size(18.dp)) }
            }
        },
    ) { scrolling ->
        Column(scrolling.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp), content = body)
    }
}
