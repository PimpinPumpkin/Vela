package app.vela.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.util.AreaInsert
import app.vela.core.util.ShapeMeasure
import app.vela.ui.dpadHighlight
import app.vela.ui.dpadFieldEscape
import app.vela.ui.formatArea
import app.vela.ui.formatDistance
import app.vela.ui.icons.Sym
import app.vela.ui.search.SEARCH_BAR_HEIGHT

/** A shape being drawn on the map: taps add its points. [pts] is lat, lng, lat, lng... */
data class DrawState(
    val pts: List<Double> = emptyList(), val closed: Boolean = false, val color: Long = DRAW_COLORS[0],
    /** A saved shape being changed: Save replaces it where it is kept. Null = a new drawing. */
    val editOf: app.vela.core.model.MapShape? = null,
    /** The name typed so far. Kept here because the bar leaves composition whenever another
     *  sheet takes the bottom slot (a place opened from search), and its own state goes with it. */
    val name: String = "",
    /** For each point in [pts], the order it was added in. Undo takes off the newest, which is not
     *  the last in [pts] once an area tap has gone into a side. Out of step with [pts] (a saved
     *  shape opened for changes) reads as list order. */
    val added: List<Int> = emptyList(),
    /** The ruler (issue #910): a line that is only measured. Nothing is saved, and closing the bar
     *  clears it. */
    val measure: Boolean = false,
) {
    private fun addedOrder(): List<Int> = (pts.size / 2).let { n -> if (added.size == n) added else List(n) { it } }

    /** A tapped point. A line takes it at the end, an area where [AreaInsert] puts it so the
     *  outline does not cross itself. */
    fun add(lat: Double, lng: Double): DrawState {
        val order = addedOrder()
        val at = if (closed) AreaInsert.indexFor(pts, lat, lng) else order.size
        return copy(
            pts = pts.subList(0, at * 2) + listOf(lat, lng) + pts.subList(at * 2, pts.size),
            added = order.subList(0, at) + ((order.maxOrNull() ?: -1) + 1) + order.subList(at, order.size),
        )
    }

    fun remove(index: Int): DrawState {
        val order = addedOrder()
        if (index !in order.indices) return this
        return copy(pts = pts.filterIndexed { i, _ -> i / 2 != index }, added = order.filterIndexed { i, _ -> i != index })
    }

    /** Takes off the point added last, wherever it sits in the outline. */
    fun undo(): DrawState {
        val order = addedOrder()
        return if (order.isEmpty()) this else remove(order.indices.maxBy { order[it] })
    }
}

/** The colors offered while drawing (ARGB): red, orange, yellow, green, blue, purple. */
val DRAW_COLORS = listOf(0xFFE53935, 0xFFFB8C00, 0xFFFDD835, 0xFF43A047, 0xFF1E88E5, 0xFF8E24AA)

/**
 * The drawing bar (issue #669, the owner's "draw over the map and save it"): while it is up every
 * map tap adds a point, a drag on a point moves it and a tap on one removes it. Line or area, a color, what the shape measures so far, an optional name,
 * then Undo / Cancel / Save. Saved shapes go to the "My drawings" list and are drawn like an
 * imported custom map's.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BoxScope.DrawBar(draw: DrawState, vm: MapViewModel) {
    if (draw.measure) { MeasureBar(draw, vm); return }
    // The field edits this copy, so typing never waits on the view model's state; every change is
    // also handed to the view model, which is what the bar starts from when it comes back.
    var name by remember { mutableStateOf(draw.name) }
    val points = draw.pts.size / 2
    val enough = points >= if (draw.closed) 3 else 2
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
        modifier = drawBarPlace(),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState(), reverseScrolling = true).padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Line and Area on the left, the colors on the right. On a bar too narrow for both (the
            // landscape column of a small screen) the colors wrap to a line of their own.
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(selected = !draw.closed, onClick = { vm.drawSetClosed(false) }, label = { Text(stringResource(R.string.shape_line)) }, shape = CircleShape, modifier = Modifier.dpadHighlight(CircleShape))
                    Spacer(Modifier.width(8.dp))
                    FilterChip(selected = draw.closed, onClick = { vm.drawSetClosed(true) }, label = { Text(stringResource(R.string.shape_area)) }, shape = CircleShape, modifier = Modifier.dpadHighlight(CircleShape))
                }
                Spacer(Modifier.weight(1f))
                Row(Modifier.align(Alignment.CenterVertically), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DRAW_COLORS.forEach { c ->
                        Box(
                            Modifier.size(26.dp).background(Color(c), CircleShape)
                                .border(if (c == draw.color) 3.dp else 1.dp, if (c == draw.color) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                .dpadHighlight(CircleShape).clickable { vm.drawSetColor(c) },
                        )
                    }
                }
            }
            Text(
                when {
                    points == 0 -> stringResource(R.string.draw_hint)
                    draw.closed && points >= 3 -> stringResource(R.string.shape_area_measure, formatArea(ShapeMeasure.areaM2(draw.pts)), formatDistance(ShapeMeasure.lengthM(draw.pts, closed = true)))
                    points >= 2 -> stringResource(R.string.shape_line_measure, formatDistance(ShapeMeasure.lengthM(draw.pts)))
                    else -> stringResource(R.string.draw_hint_more)
                },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (points >= 1) Text(stringResource(R.string.draw_hint_points), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(60); vm.drawSetName(name) }, singleLine = true,
                    placeholder = { Text(stringResource(R.string.draw_name_hint)) },
                    modifier = Modifier.weight(1f).dpadFieldEscape(),
                )
                IconButton(onClick = vm::drawUndo, enabled = points > 0, modifier = Modifier.dpadHighlight(CircleShape)) {
                    Icon(Sym.Undo, contentDescription = stringResource(R.string.draw_undo))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = vm::cancelDrawing, modifier = Modifier.dpadHighlight(CircleShape)) { Text(stringResource(R.string.draw_cancel)) }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { vm.saveDrawing(name) }, enabled = enough, shape = CircleShape, modifier = Modifier.dpadHighlight(CircleShape)) {
                    Text(stringResource(R.string.draw_save))
                }
            }
        }
    }
}

/** Where the drawing and ruler bars sit: across the bottom in portrait, at the foot of the left
 *  column in landscape (`landscapeColumn`, issue #1187), so a short screen keeps the map beside
 *  the bar free to tap. In landscape only the bottom nav bar is padded: the column pads its own
 *  start edge, and a bar on the far side is nowhere near it. The search bar heads the same
 *  column, so there the bar stops [DRAW_BAR_LAND_TOP] under the status bar and scrolls, held at
 *  its foot so Save, Done and Undo stay in view. */
@Composable
private fun BoxScope.drawBarPlace(): Modifier {
    val cfg = LocalConfiguration.current
    val landscape = cfg.screenWidthDp > cfg.screenHeightDp
    if (!landscape) return Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp).fillMaxWidth().coversMap()
    val density = LocalDensity.current
    val bars = WindowInsets.statusBars.getTop(density) + WindowInsets.navigationBars.getBottom(density)
    val maxH = with(density) { (LocalView.current.height - bars).toDp() } - DRAW_BAR_LAND_TOP
    return Modifier
        .align(Alignment.BottomStart)
        .landscapeColumn(true, sidePanelWidth())
        .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
        .padding(12.dp).fillMaxWidth().heightIn(max = maxH.coerceAtLeast(DRAW_BAR_LAND_MIN)).coversMap()
}

/** Landscape: the height the drawing bar keeps clear of besides the system bars: the search
 *  bar's 12 dp margin, its height and a 12 dp gap above it, and its own 12 dp margin below. */
private val DRAW_BAR_LAND_TOP = 12.dp + SEARCH_BAR_HEIGHT + 12.dp + 12.dp
/** Never shorter than this, on a window too short for both. */
private val DRAW_BAR_LAND_MIN = 120.dp

/** The ruler's bar (issue #910): the total so far and the last leg, Undo and Done. Taps on the map
 *  add points and points move and come off as they do while drawing. */
@Composable
private fun BoxScope.MeasureBar(draw: DrawState, vm: MapViewModel) {
    val points = draw.pts.size / 2
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
        modifier = drawBarPlace(),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState(), reverseScrolling = true).padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.measure_distance), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(
                when {
                    points == 0 -> stringResource(R.string.measure_hint)
                    points == 1 -> stringResource(R.string.draw_hint_more)
                    points == 2 -> formatDistance(ShapeMeasure.lengthM(draw.pts))
                    else -> stringResource(
                        R.string.measure_total_leg,
                        formatDistance(ShapeMeasure.lengthM(draw.pts)),
                        formatDistance(ShapeMeasure.lengthM(draw.pts.subList(draw.pts.size - 4, draw.pts.size))),
                    )
                },
                style = if (points >= 2) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyMedium,
                color = if (points >= 2) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (points >= 1) Text(stringResource(R.string.draw_hint_points), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = vm::drawUndo, enabled = points > 0, modifier = Modifier.dpadHighlight(CircleShape)) {
                    Icon(Sym.Undo, contentDescription = stringResource(R.string.draw_undo))
                }
                Spacer(Modifier.weight(1f))
                Button(onClick = vm::cancelDrawing, shape = CircleShape, modifier = Modifier.dpadHighlight(CircleShape)) {
                    Text(stringResource(R.string.nav_done))
                }
            }
        }
    }
}
