package app.vela.ui.place

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TabPosition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.unit.dp

/*
 * A place page's tabs after Google Maps: the underline runs ahead and catches up, the content slides in from the side of
 * its tab, and each tab keeps its own scroll. Times and curve read off films of Google's app.
 */

/** The underline's edge that leads the move reaches the new tab in about this long (ms), the other one takes [TAB_INDICATOR_TRAIL_MS]. */
private const val TAB_INDICATOR_LEAD_MS = 80
private const val TAB_INDICATOR_TRAIL_MS = 250
private val TAB_EASING = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

/** The content's slide (Material 3 shared axis): it moves this far over [TAB_SLIDE_MS], the leaving content is gone after [TAB_SLIDE_OUT_MS]. */
internal const val TAB_SLIDE_MS = 300
internal const val TAB_SLIDE_OUT_MS = 90
private const val TAB_SLIDE_DP = 30

/** What a tab row and its gap take of the body: a short tab is at least the body less this, so the row can stick. */
private const val TAB_CONTENT_CLEARANCE_DP = 32

/** A second tap on Overview glides to the top in this long (ms). */
internal const val TAB_TOP_SCROLL_MS = 280
internal val TAB_TOP_EASING = CubicBezierEasing(0.3f, 0.15f, 0.8f, 0.65f)

internal enum class TabTapAction { None, Jump, ScrollToTop }

/** Another tab jumps the body so the tab row sticks under the title; a second tap on a scrolled Overview glides to the top. */
internal fun tabTapAction(from: String, to: String, bodyScroll: Int): TabTapAction = when {
    to != from -> TabTapAction.Jump
    to == "Overview" && bodyScroll > 0 -> TabTapAction.ScrollToTop
    else -> TabTapAction.None
}

/** How far the body has scrolled past the tab row: what a tab is given back when it is opened again. */
internal fun tabScrollUnderRow(bodyY: Float, tabRowY: Float): Int = kotlin.math.max(0f, bodyY - tabRowY).toInt()

/** The body scroll a jump lands on: the row stuck (one pixel past it, so the pinned row is the one that shows) plus the tab's own [saved]. */
internal fun tabJumpTarget(rowAbs: Int, saved: Int?): Int = rowAbs + 1 + (saved ?: 0).coerceAtLeast(0)

/** +1 when [to] sits right of [from] in the row, -1 when left, 0 when either is not in it. */
internal fun tabSlideDirection(tabs: List<String>, from: String?, to: String): Int {
    val a = if (from == null) -1 else tabs.indexOf(from)
    val b = tabs.indexOf(to)
    return if (a < 0 || b < 0 || a == b) 0 else if (b > a) 1 else -1
}

internal fun tabSlideTravel(tMs: Float): Float = TAB_EASING.transform((tMs / TAB_SLIDE_MS).coerceIn(0f, 1f))
internal fun tabLeaveAlpha(tMs: Float): Float = 1f - CubicBezierEasing(0.4f, 0f, 1f, 1f).transform((tMs / TAB_SLIDE_OUT_MS).coerceIn(0f, 1f))
internal fun tabArriveAlpha(tMs: Float): Float =
    CubicBezierEasing(0f, 0f, 0.2f, 1f).transform(((tMs - TAB_SLIDE_OUT_MS) / (TAB_SLIDE_MS - TAB_SLIDE_OUT_MS)).coerceIn(0f, 1f))

/** The system's "Remove animations": a switch is then a cut. */
@Composable
internal fun animationsOff(): Boolean {
    val context = LocalContext.current
    return remember { android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

/** The underline of the scrolling tab row: the edge toward the new tab leads, the other trails, so the bar stretches and catches up. */
@Composable
internal fun SlidingTabIndicator(positions: List<TabPosition>, selected: Int) {
    val at = positions.getOrNull(selected) ?: return
    val last = remember { intArrayOf(selected, 1) } // the tab before, and which way the move goes
    if (last[0] != selected) { last[1] = if (selected > last[0]) 1 else -1; last[0] = selected }
    val off = animationsOff()
    fun time(leads: Boolean) = tween<androidx.compose.ui.unit.Dp>(if (off) 0 else if (leads) TAB_INDICATOR_LEAD_MS else TAB_INDICATOR_TRAIL_MS, easing = TAB_EASING)
    val left by animateDpAsState(at.left, time(last[1] < 0), label = "tabLeft")
    val right by animateDpAsState(at.right, time(last[1] > 0), label = "tabRight")
    Box(
        Modifier.fillMaxWidth().wrapContentSize(Alignment.BottomStart).offset(x = left).width((right - left).coerceAtLeast(0.dp)).height(3.dp)
            .background(MaterialTheme.colorScheme.primary),
    )
}

/** The drawing of the open tab's content and, during a slide, of the tab that just left (its last frame, not composed again). */
private class TabLayers(private val ctx: GraphicsContext) : RememberObserver {
    var cur: GraphicsLayer = ctx.createGraphicsLayer()
        private set
    var prev: GraphicsLayer? = null
        private set

    fun dropPrev() { prev?.let { ctx.releaseGraphicsLayer(it) }; prev = null }
    fun rotate() { dropPrev(); prev = cur; cur = ctx.createGraphicsLayer() }
    private fun release() { dropPrev(); ctx.releaseGraphicsLayer(cur) }
    override fun onRemembered() {}
    override fun onForgotten() = release()
    override fun onAbandoned() = release()
}

/**
 * The tab content: only the open tab is composed. A switch (a tap, a link, Back) slides the new content in from the side of
 * its tab in the row while the old content, drawn from its last frame, slides out and fades. Movement and alpha are read in
 * the draw phase. [bodyH] is the scrolling body's height: a short tab still fills it below the row, so the row can stick.
 */
@Composable
internal fun TabPager(current: String, tabs: List<String>, bodyH: () -> Int, modifier: Modifier = Modifier, content: @Composable ColumnScope.(String) -> Unit) {
    // The first composition shows its tab as is; every later change slides.
    val shown = remember { arrayOf<String?>(null) }
    val off = animationsOff()
    val gfx = LocalGraphicsContext.current
    val layers = remember { TabLayers(gfx) }
    val dir = remember { mutableIntStateOf(0) }
    val px = LocalDensity.current.density * TAB_SLIDE_DP
    val slide = remember(current) {
        val first = shown[0] == null || off
        dir.intValue = tabSlideDirection(tabs, shown[0], current)
        if (!first) layers.rotate()
        shown[0] = current
        Animatable(if (first) TAB_SLIDE_MS.toFloat() else 0f)
    }
    LaunchedEffect(slide) {
        if (slide.value < TAB_SLIDE_MS) slide.animateTo(TAB_SLIDE_MS.toFloat(), tween(TAB_SLIDE_MS, easing = LinearEasing))
        layers.dropPrev()
    }
    key(current) {
        val clearance = with(LocalDensity.current) { TAB_CONTENT_CLEARANCE_DP.dp.roundToPx() }
        Column(
            modifier.fillMaxWidth().drawWithContent {
                val gone = layers.prev
                val t = slide.value
                if (gone != null && gone.size.width > 0 && t < TAB_SLIDE_OUT_MS) {
                    gone.alpha = tabLeaveAlpha(t)
                    translate(left = -dir.intValue * px * tabSlideTravel(t)) { drawLayer(gone) }
                }
                drawContent()
            }.layout { m, c ->
                val p = m.measure(c.copy(minHeight = (bodyH() - clearance).coerceIn(0, c.maxHeight)))
                layout(p.width, p.height) { p.place(0, 0) }
            }.graphicsLayer {
                val t = slide.value
                alpha = if (t >= TAB_SLIDE_MS) 1f else tabArriveAlpha(t)
                translationX = dir.intValue * px * (1f - tabSlideTravel(t))
            }.drawWithContent {
                layers.cur.record { this@drawWithContent.drawContent() }
                drawLayer(layers.cur)
            },
        ) { content(current) }
    }
}
