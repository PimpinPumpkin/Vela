package app.vela.ui.nav

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.data.RecentQuery
import app.vela.core.model.Place
import app.vela.ui.QuickCategories
import app.vela.ui.SheetPalette
import app.vela.ui.dpadFieldEscape
import app.vela.ui.dpadHighlight
import app.vela.ui.dpadModeAutoFocus
import app.vela.ui.formatArrivalClock
import app.vela.ui.formatDistance
import app.vela.ui.formatDuration
import app.vela.ui.icons.Sym
import app.vela.ui.map.MapUiState
import app.vela.ui.map.NavChromeEdges
import app.vela.ui.map.StopFinder
import app.vela.ui.map.StopFinderControl
import app.vela.ui.map.StopFinderEdge
import app.vela.ui.map.coversMap
import app.vela.ui.place.PanelDrag
import app.vela.ui.place.rememberPanelDrag
import app.vela.ui.theme.isAppInAmoled
import app.vela.ui.theme.isAppInDarkTheme

// Leave room above the query for the car arrow at NavFraming.MIN_PUCK_FRAC.
private const val SHEET_MAX_FRACTION = 0.42f
private const val QUERY_MAX_FRACTION = 0.34f
private val ROW_SHAPE = RoundedCornerShape(10.dp)
private fun Modifier.stopRow(onClick: () -> Unit) = clip(ROW_SHAPE).dpadHighlight(ROW_SHAPE).clickable(onClick = onClick)

/** Search, compare and choose a stop without leaving the drive (SPEC 4.11). */
@Composable
internal fun StopFinderSheet(state: MapUiState, finder: StopFinderControl, modifier: Modifier = Modifier) {
    val f = state.stopFinder ?: return
    val dark = isAppInDarkTheme()
    val cfg = LocalConfiguration.current
    val landscape = cfg.screenWidthDp > cfg.screenHeightDp
    val card = with(LocalDensity.current) { NavChromeEdges.bannerBottomPx.toDp() }
    val systemBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val maxHeight = if (landscape) (cfg.screenHeightDp.dp - card - 8.dp - systemBar).coerceAtLeast(160.dp)
    else (cfg.screenHeightDp * if (f.query.isBlank()) QUERY_MAX_FRACTION else SHEET_MAX_FRACTION).dp.coerceAtLeast(240.dp)
    // Held here, so the list comes back where it was after a look at one place.
    val list = key(f.query) { rememberLazyListState() }
    // Lower only the rows. The query bar, pins and detached camera survive a look at a pin.
    val rows = maxHeight.value - 74f
    val height = remember(list, rows) { Animatable(if (f.folded) 0f else rows) }
    val panel = rememberPanelDrag(height, rows, rows, list)
    val lastPicked = remember(f.query) { mutableStateOf<String?>(null) }
    f.pickedId?.let { SideEffect { lastPicked.value = it } }
    DisposableEffect(Unit) { onDispose { StopFinderEdge.topPx.intValue = 0 } }
    Surface(
        color = SheetPalette.bg(dark, isAppInAmoled()),
        contentColor = SheetPalette.ink(dark),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        shadowElevation = 6.dp,
        modifier = modifier
            .imePadding()
            .coversMap() // docs/dpad.md, map keys
            .fillMaxWidth()
            .onGloballyPositioned {
                val at = it.boundsInWindow()
                StopFinderEdge.topPx.intValue = at.top.toInt()
                StopFinderEdge.rightPx.intValue = at.right.toInt()
            },
    ) {
        val picked = f.picked
        val drag = if (picked == null && f.query.isNotBlank() && f.places.isNotEmpty()) panel.gestures else Modifier
        Column(Modifier.navigationBarsPadding().heightIn(max = maxHeight).then(drag).padding(top = 10.dp)) {
            when {
                picked != null -> PickedStop(state.nav.remainingDuration, f, picked, finder, dark)
                f.query.isBlank() -> StopQuery(state.recents, f.text, finder, dark, columns = if (landscape) 3 else 4)
                else -> FoundStops(f, finder, list, panel, lastPicked.value, dark)
            }
        }
    }
}

@Composable
private fun StopSearchBar(dark: Boolean, onClose: () -> Unit, focusClose: Boolean = false, content: @Composable RowScope.() -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = 12.dp).fillMaxWidth().background(SheetPalette.row(dark, isAppInAmoled()), CircleShape),
    ) {
        content()
        val focus = if (focusClose) Modifier.dpadModeAutoFocus() else Modifier
        IconButton(onClick = onClose, modifier = focus.dpadHighlight(CircleShape)) {
            Icon(Sym.Close, contentDescription = stringResource(R.string.place_close), tint = SheetPalette.ink(dark))
        }
    }
}

@Composable
private fun StopQuery(history: List<RecentQuery>, text: String, finder: StopFinderControl, dark: Boolean, columns: Int) {
    val focus = LocalFocusManager.current
    val go: (String) -> Unit = { q -> focus.clearFocus(); finder.search(q) }
    KeyboardUnderSheet()
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val typing by remember(density) { derivedStateOf { ime.getBottom(density) > 0 } }
    StopSearchBar(dark, onClose = { focus.clearFocus(); finder.close() }) {
        Icon(Sym.Search, contentDescription = null, tint = SheetPalette.dim(dark), modifier = Modifier.padding(start = 16.dp).size(20.dp))
        BasicTextField(
            value = text,
            onValueChange = finder::type,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = SheetPalette.ink(dark)),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { if (text.isNotBlank()) go(text) }),
            decorationBox = { inner ->
                if (text.isEmpty()) Text(stringResource(R.string.place_search_along_route), style = MaterialTheme.typography.bodyLarge, color = SheetPalette.dim(dark))
                inner()
            },
            modifier = Modifier.weight(1f).padding(start = 12.dp, top = 14.dp, bottom = 14.dp).dpadFieldEscape(),
        )
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 8.dp).padding(top = 10.dp, bottom = 12.dp)) {
        val tile = RoundedCornerShape(14.dp)
        if (!typing) QuickCategories.forDrive().chunked(columns).forEachIndexed { r, row ->
            Row {
                row.forEachIndexed { i, chip ->
                    val first = if (r == 0 && i == 0) Modifier.dpadModeAutoFocus() else Modifier
                    Column(
                        Modifier.weight(1f).clip(tile).then(first).dpadHighlight(tile)
                            .clickable { go(chip.query) }.padding(vertical = 8.dp, horizontal = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.size(48.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { Icon(chip.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp)) }
                        Text(
                            stringResource(chip.label), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        val recents = remember(history, typing, text) {
            val query = text.trim()
            if (typing) history.asSequence().filter { it.query.contains(query, ignoreCase = true) }.take(3).toList()
            else history.take(6)
        }
        if (recents.isNotEmpty()) {
            if (!typing) Text(
                stringResource(R.string.mapscreen_section_recent), style = MaterialTheme.typography.titleSmall,
                color = SheetPalette.dim(dark), modifier = Modifier.padding(top = 10.dp, start = 8.dp, bottom = 2.dp),
            )
            recents.forEach { r ->
                Row(
                    Modifier.fillMaxWidth().stopRow { go(r.query) }.padding(horizontal = 8.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Sym.History, contentDescription = null, tint = SheetPalette.dim(dark), modifier = Modifier.size(20.dp))
                    Text(r.query, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
    }
}

/** Let imePadding lift the sheet without panning the turn card offscreen. */
@Composable
private fun KeyboardUnderSheet() {
    val window = (LocalView.current.context as? android.app.Activity)?.window ?: return
    DisposableEffect(window) {
        val was = window.attributes.softInputMode
        @Suppress("DEPRECATION") // still what keeps the window from panning, on every API here
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onDispose { window.setSoftInputMode(was) }
    }
}

/** Return focus and scroll position to the last stop the driver opened. */
@Composable
private fun FoundStops(f: StopFinder, finder: StopFinderControl, list: LazyListState, panel: PanelDrag, looked: String?, dark: Boolean) {
    val label = QuickCategories.catalog().firstOrNull { it.query.equals(f.query, ignoreCase = true) }?.let { stringResource(it.label) } ?: f.query
    StopSearchBar(dark, finder::close, focusClose = f.places.isEmpty() && !f.failed) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f).clip(CircleShape).dpadHighlight(CircleShape).clickable(onClick = finder::change).padding(start = 16.dp, top = 14.dp, bottom = 14.dp),
        ) {
            Icon(Sym.Search, contentDescription = stringResource(R.string.place_search_along_route), tint = SheetPalette.dim(dark), modifier = Modifier.size(20.dp))
            Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp))
        }
        if (f.places.isNotEmpty()) IconButton(onClick = panel::toggle, modifier = Modifier.dpadHighlight(CircleShape)) {
            if (panel.bodyVisible) Icon(Sym.KeyboardArrowDown, stringResource(R.string.settings_collapse))
            else Icon(Sym.KeyboardArrowUp, stringResource(R.string.mapscreen_expand_list))
        }
    }
    // Reframe once when the list folds or opens, never on each pixel of a drag.
    LaunchedEffect(panel.bodyVisible) { finder.fold(!panel.bodyVisible) }
    // Reserve the progress bar's height through pricing to keep the rows still.
    Box(Modifier.padding(horizontal = 24.dp, vertical = 6.dp).fillMaxWidth().heightIn(min = 3.dp)) {
        if (f.searching || f.pricing) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    when {
        f.searching -> Note(stringResource(R.string.stop_finder_searching), dark)
        f.failed -> {
            Note(stringResource(R.string.mapvm_search_failed), dark)
            Button(onClick = { finder.search(f.query) }, modifier = Modifier.padding(start = 20.dp, bottom = 16.dp).dpadModeAutoFocus().dpadHighlight(CircleShape)) {
                Text(stringResource(R.string.voice_error_retry))
            }
        }
        f.places.isEmpty() -> Note(stringResource(R.string.mapvm_none_found_along_route, label), dark)
        panel.bodyVisible -> {
            // After pricing reorders rows, keep a list at the top from following the old first item.
            val first = f.places.first().id
            val previous = remember(list) { mutableStateOf(first) }
            SideEffect {
                if (previous.value != first && list.firstVisibleItemIndex == 0) list.requestScrollToItem(0)
                previous.value = first
            }
            // Wait for pricing before focusing the first row.
            val keysOn = looked ?: first.takeIf { !f.pricing }
            LaunchedEffect(list) {
                val at = f.places.indexOfFirst { it.id == looked }
                val seen = list.layoutInfo.visibleItemsInfo
                if (at >= 0 && seen.none { it.index == at }) list.scrollToItem(at)
            }
            LazyColumn(state = list, modifier = panel.body(80f).nestedScroll(panel)) {
                items(f.places, key = { it.id }) { p ->
                    FoundStopRow(f, p, dark, if (p.id == keysOn) Modifier.dpadModeAutoFocus() else Modifier) { finder.pick(p.id) }
                }
            }
        }
    }
}

@Composable
private fun Note(text: String, dark: Boolean) =
    Text(text, style = MaterialTheme.typography.bodyLarge, color = SheetPalette.dim(dark), modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 16.dp))

@Composable
private fun FoundStopRow(f: StopFinder, p: Place, dark: Boolean, focus: Modifier, onPick: () -> Unit) {
    Row(
        focus.fillMaxWidth().padding(horizontal = 8.dp).stopRow(onPick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(p.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            StopFacts(p, dark)
        }
        Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = 12.dp)) {
            AddedTime(f.minutes(p), f.pricing, dark, big = false)
            p.fuelPrice?.let { Text(it.substringBefore('/').trim(), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1) }
        }
    }
}

@Composable
private fun StopFacts(p: Place, dark: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
        p.rating?.let { r ->
            Text(String.format(java.util.Locale.getDefault(), "%.1f", r), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Icon(Sym.Star, contentDescription = null, tint = app.vela.ui.StarGold, modifier = Modifier.padding(start = 2.dp, end = 6.dp).size(15.dp))
        }
        Text(
            listOfNotNull(p.distanceMeters?.let { stringResource(R.string.nav_stop_offer_ahead, formatDistance(it)) }, p.category).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium, color = SheetPalette.dim(dark), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
    val now = app.vela.ui.DemoClock.status(p)
    (now?.first ?: p.statusText)?.let { status ->
        app.vela.ui.StatusText(status, openNow = now?.second ?: p.openNow, style = MaterialTheme.typography.bodyMedium, dim = SheetPalette.dim(dark), modifier = Modifier.padding(top = 1.dp))
    }
}

@Composable
private fun AddedTime(minutes: Int?, waiting: Boolean, dark: Boolean, big: Boolean) {
    if (minutes == null && !waiting) return
    Text(
        minutes?.let { stopMinutesText(androidx.compose.ui.platform.LocalContext.current, it) } ?: "…",
        style = if (big) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = if (minutes == 0) SheetPalette.statusGreen(dark) else if (minutes == null) SheetPalette.dim(dark) else SheetPalette.ink(dark),
        maxLines = 1,
    )
}

internal fun stopMinutesText(context: android.content.Context, minutes: Int): String =
    if (minutes == 0) context.getString(R.string.place_on_the_way) else context.getString(R.string.nav_stop_offer_detour, formatDuration(minutes * 60.0))

@Composable
private fun PickedStop(remainingSeconds: Double, f: StopFinder, p: Place, finder: StopFinderControl, dark: Boolean) {
    val swipePx = with(LocalDensity.current) { 56.dp.toPx() }
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    Column(
        // dpad-ok: the two arrow buttons do what the swipe does.
        Modifier.pointerInput(finder, rtl, swipePx) {
            var moved = 0f
            detectHorizontalDragGestures(
                onDragStart = { moved = 0f },
                onDragEnd = { if (kotlin.math.abs(moved) > swipePx) finder.step(if ((moved < 0) != rtl) 1 else -1) },
            ) { change, dx -> change.consume(); moved += dx }
        }.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 8.dp, bottom = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(p.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            IconButton(onClick = finder::unpick, modifier = Modifier.dpadHighlight(CircleShape)) {
                Icon(Sym.Close, contentDescription = stringResource(R.string.place_close), tint = SheetPalette.dim(dark))
            }
        }
        StopFacts(p, dark)
        val isStop = finder.isStop(p)
        val minutes = if (isStop) null else f.minutes(p)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp, end = 12.dp)) {
            AddedTime(minutes, waiting = !isStop, dark = dark, big = true)
            Text(
                listOfNotNull(
                    minutes?.let { stringResource(R.string.navservice_notif_eta, formatArrivalClock(remainingSeconds + it * 60.0)) },
                    p.fuelPrice,
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyLarge, color = SheetPalette.dim(dark), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = if (isStop) 0.dp else 12.dp),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp, end = 12.dp)) {
            if (f.places.size > 1) {
                IconButton(onClick = { finder.step(-1) }, modifier = Modifier.dpadHighlight(CircleShape)) {
                    Icon(Sym.ChevronRight, contentDescription = stringResource(R.string.stop_finder_previous), tint = SheetPalette.ink(dark), modifier = Modifier.rotate(if (rtl) 0f else 180f))
                }
                Text(
                    stringResource(R.string.stop_finder_position, f.pickedIndex + 1, f.places.size),
                    style = MaterialTheme.typography.bodyMedium, color = SheetPalette.dim(dark), maxLines = 1,
                )
                IconButton(onClick = { finder.step(1) }, modifier = Modifier.dpadHighlight(CircleShape)) {
                    Icon(Sym.ChevronRight, contentDescription = stringResource(R.string.stop_finder_next), tint = SheetPalette.ink(dark), modifier = Modifier.rotate(if (rtl) 180f else 0f))
                }
                Spacer(Modifier.width(8.dp))
            }
            Button(onClick = finder::confirm, modifier = Modifier.weight(1f).heightIn(min = 48.dp).dpadModeAutoFocus().dpadHighlight(CircleShape)) {
                Text(stringResource(if (isStop) R.string.nav_stop_offer_remove else R.string.nav_stop_offer_add), style = MaterialTheme.typography.titleMedium, maxLines = 1)
            }
        }
    }
}
