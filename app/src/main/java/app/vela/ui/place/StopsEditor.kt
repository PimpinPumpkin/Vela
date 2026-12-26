package app.vela.ui.place

import app.vela.ui.icons.Sym

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.vela.R
import app.vela.core.model.Place
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.map.coversMap
import app.vela.ui.rememberDpadMode
import app.vela.ui.theme.isAppInDarkTheme

// One row per entry, fixed height so the drag maths is simple integer swaps.
private val ROW_HEIGHT = 56.dp

/**
 * The dedicated stops editor (Google-style): origin at the top, each intermediate stop as a
 * draggable row (grab the handle, drag past a neighbor's midpoint to swap), the destination
 * pinned at the bottom, and Add stop / Done under the list. Edits are LOCAL until Done — one
 * reroute per visit, not one per micro-change; back / X discards. Under D-pad (no drag) each
 * row shows up/down arrows instead (docs/dpad.md: everything must stay key-operable).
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
    val dark = isAppInDarkTheme()
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    val dpadMode = rememberDpadMode()
    var order by remember(stops) { mutableStateOf(stops) }
    // Index of the row being dragged (-1 = none) and its finger offset within the gesture.
    var dragIdx by remember { mutableStateOf(-1) }
    var dragDy by remember { mutableStateOf(0f) }
    val rowHeightPx = with(LocalDensity.current) { ROW_HEIGHT.toPx() }

    fun swap(a: Int, b: Int) {
        val list = order.toMutableList()
        val t = list[a]; list[a] = list[b]; list[b] = t
        order = list
    }

    Card(
        modifier.coversMap().fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
        colors = CardDefaults.cardColors(containerColor = SheetPalette.bg(dark), contentColor = ink),
    ) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.stops_editor_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = ink,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(Sym.Close, contentDescription = stringResource(R.string.mapscreen_cancel), tint = dim)
                }
            }
            // Origin — fixed (the trip starts where it starts; edit it from the panel's From row).
            Row(Modifier.fillMaxWidth().height(ROW_HEIGHT), verticalAlignment = Alignment.CenterVertically) {
                // Same glyph grammar as the panel: PIN = where you start (LOCATION-BLUE when it's
                // your current position — the non-verbal "this is you"), checkered FLAG = finish.
                Icon(
                    Sym.Place,
                    contentDescription = null,
                    tint = if (originIsMe) MaterialTheme.colorScheme.primary else dim,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(14.dp))
                Text(originName, style = MaterialTheme.typography.bodyLarge, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            order.forEachIndexed { i, p ->
                key(p.id) {
                    // The row must read its CURRENT index inside the drag callbacks — the gesture
                    // outlives recompositions while swaps shuffle the list underneath it.
                    val idx by rememberUpdatedState(i)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(ROW_HEIGHT)
                            // One modifier chain for every row, dragged or not. Swapping the
                            // chain when the drag started cut the handle's gesture off after its
                            // first move: the row lifted and froze, and nothing could be reordered.
                            .zIndex(if (i == dragIdx) 1f else 0f)
                            .graphicsLayer { translationY = if (idx == dragIdx) dragDy else 0f }
                            .background(
                                if (i == dragIdx) SheetPalette.row(dark) else androidx.compose.ui.graphics.Color.Transparent,
                                RoundedCornerShape(8.dp),
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Sym.DragHandle,
                            contentDescription = stringResource(R.string.stops_drag_reorder),
                            tint = dim,
                            modifier = Modifier
                                .size(24.dp)
                                .pointerInput(Unit) {
                                    detectDragGestures(
                                        onDragStart = { dragIdx = idx; dragDy = 0f },
                                        onDrag = { change, delta ->
                                            change.consume()
                                            dragDy += delta.y
                                            // Past a neighbor's midpoint → swap and carry the
                                            // remainder, so a long drag walks multiple rows.
                                            while (dragDy > rowHeightPx / 2 && dragIdx < order.lastIndex) {
                                                swap(dragIdx, dragIdx + 1); dragIdx += 1; dragDy -= rowHeightPx
                                            }
                                            while (dragDy < -rowHeightPx / 2 && dragIdx > 0) {
                                                swap(dragIdx, dragIdx - 1); dragIdx -= 1; dragDy += rowHeightPx
                                            }
                                        },
                                        onDragEnd = { dragIdx = -1; dragDy = 0f },
                                        onDragCancel = { dragIdx = -1; dragDy = 0f },
                                    )
                                },
                        )
                        Spacer(Modifier.width(10.dp))
                        Box(
                            Modifier.size(22.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "${i + 1}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimary,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(
                            p.name,
                            style = MaterialTheme.typography.bodyLarge,
                            color = ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        // D-pad fallback: a drag handle has no key equivalent, so key-driven UIs
                        // get explicit up/down (hidden under touch to keep the rows clean).
                        if (dpadMode && order.size > 1) {
                            if (i > 0) IconButton(onClick = { swap(i, i - 1) }, modifier = Modifier.size(36.dp).dpadHighlight(RoundedCornerShape(6.dp))) {
                                Icon(Sym.KeyboardArrowUp, contentDescription = stringResource(R.string.place_move_stop_up), tint = dim, modifier = Modifier.size(20.dp))
                            }
                            if (i < order.lastIndex) IconButton(onClick = { swap(i, i + 1) }, modifier = Modifier.size(36.dp).dpadHighlight(RoundedCornerShape(6.dp))) {
                                Icon(Sym.KeyboardArrowDown, contentDescription = stringResource(R.string.place_move_stop_down), tint = dim, modifier = Modifier.size(20.dp))
                            }
                        }
                        IconButton(
                            onClick = { order = order.filterIndexed { j, _ -> j != i } },
                            modifier = Modifier.size(36.dp).dpadHighlight(RoundedCornerShape(6.dp)),
                        ) {
                            Icon(Sym.Close, contentDescription = stringResource(R.string.place_remove_stop), tint = dim, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
            // Destination — pinned last.
            Row(Modifier.fillMaxWidth().height(ROW_HEIGHT), verticalAlignment = Alignment.CenterVertically) {
                Icon(Sym.SportsScore, contentDescription = null, tint = ink, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(14.dp))
                Text(
                    destinationName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .dpadHighlight(RoundedCornerShape(8.dp))
                    .clickable { onApply(order); onAddStop() } // keeps a reorder or removal made first
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Sym.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(14.dp))
                Text(stringResource(R.string.place_add_stop), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(onClick = { onApply(order) }) {
                    Text(stringResource(R.string.nav_done))
                }
            }
        }
    }
}

/** One point of a trip in [TripEditorSheet]: a place, or null for "your location". */
data class TripPoint(val place: Place?)

/** The trip editor's remove rule: a row goes only while the trip keeps a start and a destination. */
internal object TripRows {
    fun canRemove(count: Int): Boolean = count > 2

    fun <T> removeAt(rows: List<T>, index: Int): List<T> =
        if (!canRemove(rows.size) || index !in rows.indices) rows else rows.filterIndexed { j, _ -> j != index }
}

/**
 * The trip editor as Google Maps lays it out (issue #516, the Google-style chooser experiment):
 * EVERY row - start, stops and destination - has a drag handle and a remove button, so the start
 * can be moved down the list or dropped and the destination moved up, not just the stops between
 * them. The first row wears the start ring, the last the destination flag, the ones between are
 * numbered; the remove buttons are left out once only two points are left. Edits stay local until
 * Done.
 */
@Composable
fun TripEditorSheet(
    points: List<TripPoint>,
    meLabel: String,
    onApply: (List<TripPoint>) -> Unit,
    onAddStop: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = isAppInDarkTheme()
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    val dpadMode = rememberDpadMode()
    // Rows need stable keys even when the same place appears twice or two are "you".
    data class Row0(val key: Int, val point: TripPoint)
    var order by remember(points) { mutableStateOf(points.mapIndexed { i, p -> Row0(i, p) }) }
    val doneFocus = remember { FocusRequester() }
    var dragIdx by remember { mutableStateOf(-1) }
    var dragDy by remember { mutableStateOf(0f) }
    val rowHeightPx = with(LocalDensity.current) { ROW_HEIGHT.toPx() }
    fun swap(a: Int, b: Int) {
        val list = order.toMutableList()
        val t = list[a]; list[a] = list[b]; list[b] = t
        order = list
    }
    Card(
        modifier.coversMap().fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
        colors = CardDefaults.cardColors(containerColor = SheetPalette.bg(dark), contentColor = ink),
    ) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.stops_editor_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = ink,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(Sym.Close, contentDescription = stringResource(R.string.mapscreen_cancel), tint = dim)
                }
            }
            order.forEachIndexed { i, row ->
                key(row.key) {
                    val idx by rememberUpdatedState(i)
                    val first = i == 0
                    val last = i == order.lastIndex
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(ROW_HEIGHT)
                            // One modifier chain for every row, drag or not: swapping the chain
                            // when the drag starts cut the gesture off after its first move.
                            .zIndex(if (i == dragIdx) 1f else 0f)
                            .graphicsLayer { translationY = if (idx == dragIdx) dragDy else 0f }
                            .background(
                                if (i == dragIdx) SheetPalette.row(dark) else androidx.compose.ui.graphics.Color.Transparent,
                                RoundedCornerShape(8.dp),
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Glyph by POSITION, not by what the point is: the top row is the start,
                        // the bottom row the destination, whatever was dragged there.
                        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                            when {
                                first -> Box(
                                    Modifier.size(12.dp).clip(CircleShape)
                                        .background(if (row.point.place == null) MaterialTheme.colorScheme.primary else dim),
                                )
                                last -> Icon(Sym.Place, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFFEA4335), modifier = Modifier.size(20.dp))
                                else -> Box(
                                    Modifier.size(20.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("$i", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(
                            row.point.place?.name ?: meLabel,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (last) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (row.point.place == null) MaterialTheme.colorScheme.primary else ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (dpadMode) {
                            if (i > 0) IconButton(onClick = { swap(i, i - 1) }, modifier = Modifier.size(36.dp).dpadHighlight(RoundedCornerShape(6.dp))) {
                                Icon(Sym.KeyboardArrowUp, contentDescription = stringResource(R.string.place_move_stop_up), tint = dim, modifier = Modifier.size(20.dp))
                            }
                            if (i < order.lastIndex) IconButton(onClick = { swap(i, i + 1) }, modifier = Modifier.size(36.dp).dpadHighlight(RoundedCornerShape(6.dp))) {
                                Icon(Sym.KeyboardArrowDown, contentDescription = stringResource(R.string.place_move_stop_down), tint = dim, modifier = Modifier.size(20.dp))
                            }
                        }
                        Icon(
                            Sym.DragHandle,
                            contentDescription = stringResource(R.string.stops_drag_reorder),
                            tint = dim,
                            modifier = Modifier
                                .size(40.dp)
                                .padding(8.dp)
                                .pointerInput(Unit) {
                                    detectDragGestures(
                                        onDragStart = { dragIdx = idx; dragDy = 0f },
                                        onDrag = { change, delta ->
                                            change.consume()
                                            dragDy += delta.y
                                            while (dragDy > rowHeightPx / 2 && dragIdx < order.lastIndex) {
                                                swap(dragIdx, dragIdx + 1); dragIdx += 1; dragDy -= rowHeightPx
                                            }
                                            while (dragDy < -rowHeightPx / 2 && dragIdx > 0) {
                                                swap(dragIdx, dragIdx - 1); dragIdx -= 1; dragDy += rowHeightPx
                                            }
                                        },
                                        onDragEnd = { dragIdx = -1; dragDy = 0f },
                                        onDragCancel = { dragIdx = -1; dragDy = 0f },
                                    )
                                },
                        )
                        // A trip keeps two points. With only the start and the destination left
                        // the button is left out, its space kept, rather than shown gray: a gray X
                        // that does nothing reads as broken.
                        if (TripRows.canRemove(order.size)) {
                            IconButton(
                                onClick = { order = TripRows.removeAt(order, i) },
                                modifier = Modifier.size(36.dp).dpadHighlight(RoundedCornerShape(6.dp)),
                            ) {
                                Icon(Sym.Close, contentDescription = stringResource(R.string.place_remove_stop), tint = dim, modifier = Modifier.size(18.dp))
                            }
                        } else {
                            Spacer(Modifier.width(36.dp))
                        }
                    }
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .dpadHighlight(RoundedCornerShape(8.dp))
                    .clickable { onApply(order.map { it.point }); onAddStop() }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Sym.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(14.dp))
                Text(stringResource(R.string.place_add_stop), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
            }
            // Round trip (issue #929): the first row again as the destination, so the trip ends
            // where it starts. Not when it already does, nor at the stop limit, where the old
            // destination could not become a stop.
            val startPoint = order.first().point
            if (order.last().point != startPoint && order.size - 1 <= app.vela.core.nav.SavedRoutes.MAX_STOPS) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .dpadHighlight(RoundedCornerShape(8.dp))
                        .clickable {
                            order = order + Row0(order.maxOf { it.key } + 1, startPoint)
                            // The row goes now the trip ends at its start: keys move on to Done.
                            if (dpadMode) runCatching { doneFocus.requestFocus() }
                        }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Sym.UTurnLeft, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(14.dp))
                    Text(stringResource(R.string.trip_back_to_start), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(onClick = { onApply(order.map { it.point }) }, modifier = Modifier.focusRequester(doneFocus).dpadHighlight(androidx.compose.material3.ButtonDefaults.shape)) {
                    Text(stringResource(R.string.nav_done))
                }
            }
        }
    }
}
