package app.vela.ui.place

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.ui.dpadHighlight

/**
 * The sections of the open tab (the menu's), so their chips can stay under the tab row while the page
 * scrolls. The tab fills [chips] and marks each section's first row with [sectionAnchor]; the page draws
 * [PinnedSectionChips]. A new one per tab, so a tab without sections shows nothing.
 */
@Stable
internal class SectionPin {
    var chips by mutableStateOf<List<String>>(emptyList())
    private val tops = mutableStateMapOf<Int, Float>()

    /** The pinned row is on screen: the tab's own row then hides, so the two never show together. */
    var pinnedShown by mutableStateOf(false)

    /** A chip that opens something instead of scrolling: true when the tap was handled. */
    var hook: ((Int) -> Boolean)? = null

    fun report(index: Int, y: Float) {
        val old = tops[index]
        if (old == null || kotlin.math.abs(old - y) > 0.5f) tops[index] = y
    }

    fun top(index: Int): Float? = tops[index]

    /** The chip of the section now under a row that ends at [line]; the first one before any is reached. */
    fun selected(line: Float): Int = sectionAt(List(chips.size) { tops[it] }, line).coerceAtLeast(0)
}

/** The last section whose top (null = not laid out) has reached [line], or -1. */
internal fun sectionAt(tops: List<Float?>, line: Float): Int = tops.indexOfLast { it != null && it <= line + 2f }

internal val LocalSectionPin = staticCompositionLocalOf<SectionPin?> { null }

/** Marks the top of the section behind chip [index]. */
internal fun Modifier.sectionAnchor(pin: SectionPin?, index: Int): Modifier =
    if (pin == null) this else onGloballyPositioned { pin.report(index, it.positionInWindow().y) }

/** The pinned chip row. A tap scrolls the page [onScroll] pixels, so the section starts right under the row. */
@Composable
internal fun PinnedSectionChips(pin: SectionPin, modifier: Modifier, onScroll: (Float) -> Unit) {
    val dark = app.vela.ui.theme.isAppInDarkTheme()
    var line by remember { mutableStateOf(0f) }
    val selected by remember(pin) { derivedStateOf { pin.selected(line) } }
    val scroll = rememberScrollState()
    val lefts = remember(pin) { mutableStateListOf<Int>() }
    DisposableEffect(pin) {
        pin.pinnedShown = true
        onDispose { pin.pinnedShown = false }
    }
    LaunchedEffect(selected) { lefts.getOrNull(selected)?.let { scroll.animateScrollTo((it - 24).coerceAtLeast(0)) } }
    Row(
        modifier.fillMaxWidth().onGloballyPositioned { line = it.positionInWindow().y + it.size.height }
            .sectionBand(dark).horizontalScroll(scroll).padding(SECTION_ROW_PAD),
    ) {
        pin.chips.forEachIndexed { i, label ->
            SectionChip(
                label, i == selected, dark,
                Modifier.onGloballyPositioned {
                    val x = it.positionInParent().x.toInt()
                    while (lefts.size <= i) lefts.add(0)
                    if (lefts[i] != x) lefts[i] = x
                },
            ) { if (pin.hook?.invoke(i) != true) pin.top(i)?.let { onScroll(it - line) } }
        }
    }
}

/** Chips composed with the row, and added each frame after that: a long menu has 80 sections, too many for one frame of the tab's slide. */
private const val CHIPS_FIRST = 8
private const val CHIPS_STEP = 4

/** One chip of a section row: 32 dp high; only the chosen one has a fill, the others are gray text. */
@Composable
internal fun SectionChip(label: String, on: Boolean, dark: Boolean, modifier: Modifier = Modifier, onTap: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier.height(32.dp).clip(shape).background(if (on) chipFill(if (dark) Color.White else Color.Black, true) else Color.Transparent).dpadHighlight(shape)
            .clickable(onClick = onTap).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, style = MaterialTheme.typography.labelLarge,
            color = if (on) (if (dark) Color(0xFFE3E3E3) else Color(0xFF1F1F1F)) else if (dark) Color(0xFFABABAB) else Color(0xFF5E5E5E), maxLines = 1,
        )
    }
}

/** The band of a section row: a line of its own under the chips. */
private fun Modifier.sectionBand(dark: Boolean): Modifier = drawBehind {
    val h = 1.dp.roundToPx().toFloat()
    drawRect(if (dark) Color(0xFF5F6368) else Color(0xFFDADCE0), topLeft = Offset(0f, size.height - h), size = Size(size.width, h))
}
private val SECTION_ROW_PAD = PaddingValues(start = 20.dp, end = 20.dp, top = 7.dp, bottom = 9.dp)

/** A tab's own section chips in its content. It fills the pinned copy's [SectionPin.chips] and hides (draw phase) while that one shows. */
@Composable
internal fun SectionChipRow(labels: List<String>, selected: Int, dark: Boolean, pin: SectionPin?, modifier: Modifier = Modifier, onTap: (Int) -> Unit) {
    var shown by remember(labels.size) { mutableIntStateOf(CHIPS_FIRST) }
    LaunchedEffect(labels.size) {
        while (shown < labels.size) {
            withFrameNanos { }
            shown += CHIPS_STEP
        }
    }
    val now = labels.take(shown)
    SideEffect { if (pin != null && pin.chips != now) pin.chips = now }
    Row(modifier.fillMaxWidth().drawWithContent { if (pin?.pinnedShown != true) drawContent() }.sectionBand(dark).horizontalScroll(rememberScrollState()).padding(SECTION_ROW_PAD)) {
        now.forEachIndexed { i, label -> SectionChip(label, i == selected, dark) { onTap(i) } }
    }
}

/** The fill of a chip in the sheet's own ink, stronger when picked. */
internal fun chipFill(ink: Color, selected: Boolean): Color = ink.copy(alpha = if (selected) 0.18f else 0.08f)
