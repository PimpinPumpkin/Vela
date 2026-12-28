package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.vela.R
import app.vela.core.model.Place
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.map.coversMap
import app.vela.ui.rememberDpadMode
import app.vela.ui.theme.isAppInDarkTheme

// One row per entry, fixed height so the drag maths is simple integer swaps.
private val ROW_HEIGHT = 48.dp

/** A row as the card draws it: [key] keeps a row itself while the list is reordered, [me] is "your location". */
private class EditorRow(val key: Any, val name: String, val me: Boolean)

/** The letter of the stop in row [i], 0 being the start: A, B and so on. */
internal fun stopLetter(i: Int): String = ('A' + (i - 1).coerceIn(0, 25)).toString()

/**
 * The stops editor of a running drive: start and destination stay where they are, the stops between them are dragged or
 * removed. Edits are LOCAL until Done: one reroute per visit, not one per micro-change; back discards.
 */
@Composable
fun StopsEditorSheet(
    originName: String,
    originIsMe: Boolean = true,
    destinationName: String,
    stops: List<Place>,
    onApply: (List<Place>) -> Unit,
    onAddStop: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var order by remember(stops) { mutableStateOf(stops.withIndex().toList()) }
    EditorCard(
        rows = listOf(EditorRow("start", originName, originIsMe)) + order.map { EditorRow(it.index, it.value.name, false) } + EditorRow("end", destinationName, false),
        fixedEnds = true, total = null,
        onSwap = { a, b -> order = order.swapped(a - 1, b - 1) },
        onRemove = { i -> order = order.filterIndexed { j, _ -> j != i - 1 } },
        onAddStop = { onApply(order.map { it.value }); onAddStop() }, // keeps a reorder or removal made first
        onBackToStart = null,
        onDone = { onApply(order.map { it.value }) }, onDismiss = onDismiss, modifier = modifier,
    )
}

private fun <T> List<T>.swapped(a: Int, b: Int): List<T> = toMutableList().also { val t = it[a]; it[a] = it[b]; it[b] = t }

/** One point of a trip in [TripEditorSheet]: a place, or null for "your location". */
data class TripPoint(val place: Place?)

/** The trip editor's remove rule: a row goes only while the trip keeps a start and a destination. */
internal object TripRows {
    fun canRemove(count: Int): Boolean = count > 2

    fun <T> removeAt(rows: List<T>, index: Int): List<T> =
        if (!canRemove(rows.size) || index !in rows.indices) rows else rows.filterIndexed { j, _ -> j != index }
}

/**
 * The trip editor (issue #516): EVERY row, the start, the stops and the destination, has a drag handle and a remove button, so
 * the start can be moved down the list and the destination up. The glyph goes by position: the dot, A, B and so on, the pin.
 * Edits stay local until Done. [total] is the trip's seconds and meters, shown while nothing has been changed.
 */
@Composable
fun TripEditorSheet(
    points: List<TripPoint>,
    meLabel: String,
    onApply: (List<TripPoint>) -> Unit,
    onAddStop: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    total: Pair<Double, Double>? = null,
) {
    // Rows need keys of their own even when the same place appears twice or two are "you".
    val opened = remember(points) { points.withIndex().toList() }
    var order by remember(points) { mutableStateOf(opened) }
    // Round trip (issue #929): the first row again as the destination, so the trip ends where it starts. Not when it already
    // does, nor at the stop limit, where the old destination could not become a stop.
    val start = order.first().value
    val canReturn = order.last().value != start && order.size - 1 <= app.vela.core.nav.SavedRoutes.MAX_STOPS
    EditorCard(
        rows = order.map { EditorRow(it.index, it.value.place?.name ?: meLabel, it.value.place == null) },
        fixedEnds = false, total = total.takeIf { order == opened },
        onSwap = { a, b -> order = order.swapped(a, b) },
        onRemove = { i -> order = TripRows.removeAt(order, i) },
        onAddStop = { onApply(order.map { it.value }); onAddStop() },
        onBackToStart = if (canReturn) ({ order = order + IndexedValue(order.maxOf { it.index } + 1, start) }) else null,
        onDone = { onApply(order.map { it.value }) }, onDismiss = onDismiss, modifier = modifier,
    )
}

/** The card both editors draw: back, a glyph and a name on each row, a handle and a remove button, a line between rows with three dots beside it. */
@Composable
private fun EditorCard(
    rows: List<EditorRow>, fixedEnds: Boolean, total: Pair<Double, Double>?,
    onSwap: (Int, Int) -> Unit, onRemove: (Int) -> Unit, onAddStop: () -> Unit, onBackToStart: (() -> Unit)?, onDone: () -> Unit, onDismiss: () -> Unit,
    modifier: Modifier,
) {
    val dark = isAppInDarkTheme()
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    val accent = MaterialTheme.colorScheme.primary
    val rule = dim.copy(alpha = 0.3f)
    val dpadMode = rememberDpadMode()
    val doneFocus = remember { FocusRequester() }
    // Index of the row being dragged (-1 = none) and its finger offset within the gesture.
    var dragIdx by remember { mutableStateOf(-1) }
    var dragDy by remember { mutableStateOf(0f) }
    val rowPx = with(LocalDensity.current) { ROW_HEIGHT.toPx() }
    val movable = if (fixedEnds) 1..rows.lastIndex - 1 else rows.indices
    val movableNow = rememberUpdatedState(movable)
    val swapNow = rememberUpdatedState(onSwap)
    fun Modifier.seam(shown: Boolean) = if (!shown) this else drawBehind {
        val rtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
        fun x(at: Float) = if (rtl) size.width - at else at
        drawLine(rule, Offset(x(80.dp.toPx()), 0f), Offset(x(size.width - 48.dp.toPx()), 0f), 1.dp.toPx())
        for (k in -1..1) drawCircle(dim, 1.dp.toPx(), Offset(x(58.dp.toPx()), k * 6.dp.toPx()))
    }
    Card(
        modifier.coversMap().fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
        colors = CardDefaults.cardColors(containerColor = SheetPalette.bg(dark), contentColor = ink),
    ) {
        Column(Modifier.navigationBarsPadding().padding(top = 8.dp)) {
            rows.forEachIndexed { i, row ->
                key(row.key) {
                    // The drag callbacks outlive recompositions while swaps shuffle the list underneath them: they read the CURRENT index.
                    val idx by rememberUpdatedState(i)
                    Row(
                        // One modifier chain for every row, dragged or not: swapping the chain when the drag starts cut the gesture
                        // off after its first move, and nothing could be reordered.
                        Modifier.fillMaxWidth().height(ROW_HEIGHT).zIndex(if (i == dragIdx) 1f else 0f)
                            .graphicsLayer { translationY = if (idx == dragIdx) dragDy else 0f }
                            .background(if (i == dragIdx) SheetPalette.row(dark) else Color.Transparent)
                            .seam(i > 0 && i != dragIdx),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) {
                            if (i == 0) IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp).dpadHighlight(CircleShape)) {
                                Icon(Sym.ArrowBack, contentDescription = stringResource(R.string.mapscreen_cancel), tint = ink)
                            }
                        }
                        // By POSITION, not by what the point is: the top row is the start, the bottom one the destination.
                        Box(Modifier.width(20.dp), contentAlignment = Alignment.Center) {
                            when (i) {
                                0 -> Box(if (row.me) Modifier.size(12.dp).background(accent, CircleShape) else Modifier.size(12.dp).border(2.dp, ink, CircleShape))
                                rows.lastIndex -> Icon(Sym.Place, contentDescription = null, tint = Color(0xFFEA4335), modifier = Modifier.size(20.dp))
                                else -> Box(Modifier.size(18.dp).border(1.5.dp, ink, CircleShape), contentAlignment = Alignment.Center) {
                                    Text(stopLetter(i), fontSize = 11.sp, lineHeight = 12.sp, fontWeight = FontWeight.Medium, color = ink)
                                }
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(
                            row.name, style = MaterialTheme.typography.bodyLarge, color = if (row.me) accent else ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                        // A drag handle has no key equivalent, so key-driven UIs get explicit up and down.
                        if (dpadMode && i in movable) {
                            if (i > movable.first) IconButton(onClick = { onSwap(i, i - 1) }, modifier = Modifier.size(36.dp).dpadHighlight(RoundedCornerShape(6.dp))) {
                                Icon(Sym.KeyboardArrowUp, contentDescription = stringResource(R.string.place_move_stop_up), tint = dim, modifier = Modifier.size(20.dp))
                            }
                            if (i < movable.last) IconButton(onClick = { onSwap(i, i + 1) }, modifier = Modifier.size(36.dp).dpadHighlight(RoundedCornerShape(6.dp))) {
                                Icon(Sym.KeyboardArrowDown, contentDescription = stringResource(R.string.place_move_stop_down), tint = dim, modifier = Modifier.size(20.dp))
                            }
                        }
                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            if (i in movable && movable.last > movable.first) Icon(
                                Sym.DragHandle, contentDescription = stringResource(R.string.stops_drag_reorder), tint = dim,
                                modifier = Modifier.size(48.dp).pointerInput(Unit) {
                                    detectDragGestures(
                                        onDragStart = { dragIdx = idx; dragDy = 0f },
                                        onDrag = { change, delta ->
                                            change.consume()
                                            dragDy += delta.y
                                            // Past a neighbor's midpoint: swap and carry the remainder, so a long drag walks multiple rows.
                                            while (dragDy > rowPx / 2 && dragIdx < movableNow.value.last) { swapNow.value(dragIdx, dragIdx + 1); dragIdx += 1; dragDy -= rowPx }
                                            while (dragDy < -rowPx / 2 && dragIdx > movableNow.value.first) { swapNow.value(dragIdx, dragIdx - 1); dragIdx -= 1; dragDy += rowPx }
                                        },
                                        onDragEnd = { dragIdx = -1; dragDy = 0f },
                                        onDragCancel = { dragIdx = -1; dragDy = 0f },
                                    )
                                }.padding(12.dp),
                            )
                        }
                        // A trip keeps two points: with only those left the button is left out, its space kept.
                        Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) {
                            if (i in movable && (fixedEnds || TripRows.canRemove(rows.size))) IconButton(onClick = { onRemove(i) }, modifier = Modifier.size(40.dp).dpadHighlight(CircleShape)) {
                                Icon(Sym.Close, contentDescription = stringResource(R.string.place_remove_stop), tint = dim, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
            CardAction(Sym.Add, stringResource(R.string.place_add_stop), accent, Modifier.seam(true), onAddStop)
            onBackToStart?.let { back ->
                CardAction(Sym.UTurnLeft, stringResource(R.string.trip_back_to_start), accent) {
                    back()
                    // The row goes now the trip ends at its start: keys move on to Done.
                    if (dpadMode) runCatching { doneFocus.requestFocus() }
                }
            }
            HorizontalDivider(color = rule)
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                total?.let { (seconds, meters) ->
                    Text(
                        stringResource(R.string.stops_total_trip, app.vela.ui.nav.bidiIsolate(app.vela.ui.formatDuration(seconds)), app.vela.ui.nav.bidiIsolate(app.vela.ui.formatDistance(meters))),
                        style = MaterialTheme.typography.bodyMedium, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                } ?: Spacer(Modifier.weight(1f))
                TextButton(onClick = onDone, modifier = Modifier.focusRequester(doneFocus).dpadHighlight(CircleShape)) { Text(stringResource(R.string.nav_done)) }
            }
        }
    }
}

@Composable
private fun CardAction(icon: ImageVector, label: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().height(ROW_HEIGHT).clip(RoundedCornerShape(8.dp)).dpadHighlight(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick).padding(start = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(20.dp), contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp)) }
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = color)
    }
}
