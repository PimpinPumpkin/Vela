package app.vela.ui.place

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.StopDeparture
import app.vela.core.model.TransitStep
import app.vela.core.model.TransitStopTime
import app.vela.ui.Clock24
import app.vela.ui.HideExternalLinks
import app.vela.ui.LocalSheetActive
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.map.LinePageShown
import app.vela.ui.rememberDpadAutoFocus
import app.vela.ui.theme.isAppInDarkTheme

// The page rests under 55% of the screen, the run's line framed above it, and goes up to the status bar as the list is
// pulled; the header stays.
private const val SHEET_FULL = 0.948f
private val RAIL_X = 29.7.dp
private val BAR = 18.3.dp
private val TEXT_X = 60.dp
private val SIDE = 20.dp
private val TAB_BLUE = Color(0xFF33B5E5)

/** What a row says about its call. */
internal enum class CallStatus { SCHEDULED, ON_TIME, LATE, EARLY, DEPARTED, DEPARTED_LATE, DEPARTED_EARLY, CANCELED }

internal fun callStatus(s: TransitStopTime, past: Boolean): CallStatus {
    val live = s.realtime || s.scheduledText != null && s.scheduledText != s.timeText
    val delay = s.delayMin ?: 0
    return when {
        s.canceled -> CallStatus.CANCELED
        !live -> CallStatus.SCHEDULED
        delay > 0 -> if (past) CallStatus.DEPARTED_LATE else CallStatus.LATE
        delay < 0 -> if (past) CallStatus.DEPARTED_EARLY else CallStatus.EARLY
        else -> if (past) CallStatus.DEPARTED else CallStatus.ON_TIME
    }
}

private val BRACKET_INSIDE = Regex("""\(([^)]+)\)(?=\s+\S)""")
private val PLATFORM_WORD = Regex("""^\p{L}{3,}\s""")

/** "Vancouver (Tsawwassen) Ferry Terminal" reads "Tsawwassen"; a bracket that ends the name ("8th & K Station (NB)") stays. */
internal fun shortStopName(name: String): String = BRACKET_INSIDE.find(name)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() } ?: name

/** A reply's own "Platform 2" or "Gleis 5" stands as it is; a feed's bare "2" or "Pos. 3" goes behind "Platform". */
internal fun platformNamesItself(p: String): Boolean = PLATFORM_WORD.containsMatchIn(p)

/**
 * A line's page: one run off the departure board, as a sheet over the lower part of the map, with the run's line drawn
 * above it (`LinePageEffect`). [MapViewModel.openRouteDetail] gives the ride's board, in-between and alight stops with
 * their times and the stops the run already passed (folded behind "Show previous stops"); tapping a stop opens that
 * stop's own board (via [onStopTap]). [tabs] are the board line's next runs, the one shown marked by [selectedTripId] and
 * [selectedEpochSec]; a tab or a swipe across the list asks for that run. [locate] is the map's locate button, which
 * rides on the page while it rests.
 */
@Composable
fun RouteDetailSheet(
    step: TransitStep?,
    title: String?,
    loading: Boolean,
    onClose: () -> Unit,
    onStopTap: (TransitStopTime) -> Unit,
    tabs: List<StopDeparture> = emptyList(),
    selectedTripId: String? = null,
    selectedEpochSec: Long? = null,
    onTabTap: (StopDeparture) -> Unit = {},
    locate: @Composable (Modifier) -> Unit = {},
) {
    BackHandler(enabled = LocalSheetActive.current, onBack = onClose)
    // D-pad: focus on the close button when the page opens, so a D-pad-only user can scroll at once.
    val closeFocus = rememberDpadAutoFocus()
    val context = LocalContext.current
    val dark = isAppInDarkTheme()
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    val bg = SheetPalette.bg(dark)
    val rule = TripLook.rule(dark)
    val lineColor = parseHexColor(step?.line?.colorHex) ?: MaterialTheme.colorScheme.primary
    val prior = step?.priorStops ?: emptyList()
    // Board/alight are often absent from intermediateStops: stitch them on the ends and de-dupe by name.
    val stops = remember(step) {
        val mid = step?.intermediateStops ?: emptyList()
        buildList {
            step?.boardStop?.let { add(it) }
            addAll(mid)
            step?.alightStop?.let { a -> if (mid.none { it.name == a.name } && step.boardStop?.name != a.name) add(a) }
        }
    }
    var showPrior by remember { mutableStateOf(false) }
    var pulled by remember { mutableStateOf(false) }
    // A landscape screen has no room for a map over the page: it takes the whole height there.
    val landscape = LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    val full = pulled || landscape
    val height by animateFloatAsState(if (full) SHEET_FULL else LinePageShown.SHEET_REST, label = "linePage")
    // Pulled all the way up it covers the map, which then draws nothing under it.
    app.vela.ui.map.CoversWholeMap(on = height >= SHEET_FULL && LocalSheetActive.current)
    // A pull up raises the page before the list moves; a pull down on a list at its top lowers it.
    val raise = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (pulled || available.y >= 0f) return Offset.Zero
                pulled = true
                return available
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!pulled || available.y <= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
                pulled = false
                return available
            }
        }
    }
    // The clear area above takes no touches, so the map stays usable there.
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        if (!full) locate(Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = maxHeight * height + 16.dp))
        Card(
            Modifier.fillMaxWidth().fillMaxHeight(height),
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            colors = CardDefaults.cardColors(containerColor = bg),
        ) {
            Column(Modifier.fillMaxSize().navigationBarsPadding()) {
                Column(Modifier.fillMaxWidth().pointerInput(Unit) { detectVerticalDragGestures { _, dy -> if (dy < -1f) pulled = true else if (dy > 1f) pulled = false } }) {
                    // The handle: a pull, a tap or OK on it raises and lowers the page.
                    Box(
                        Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).clickable { pulled = !pulled }.padding(top = 8.dp, bottom = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) { Box(Modifier.size(32.dp, 4.dp).clip(CircleShape).background(dim.copy(alpha = 0.5f))) }
                    // Mode, line badge and headsign on one line, the close button at its end.
                    Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = SIDE, top = 6.dp).height(32.dp), verticalAlignment = Alignment.CenterVertically) {
                        step?.line?.let { line ->
                            Icon(transitModeIcon(line.mode), contentDescription = null, tint = TripLook.rowInk(dark), modifier = Modifier.size(20.dp))
                            if (line.name.isNotBlank()) {
                                val (fill, text) = linePillColors(line.colorHex, line.textColorHex, dark)
                                Box(
                                    Modifier.padding(start = 6.dp).height(24.dp).widthIn(min = 26.dp, max = 140.dp)
                                        .clip(RoundedCornerShape(4.dp)).background(fill).padding(horizontal = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) { Text(line.name, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = text, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            }
                        }
                        Text(
                            step?.headsign?.takeIf { it.isNotBlank() } ?: step?.alightStop?.name?.takeIf { it.isNotBlank() }
                                ?: title ?: step?.line?.name.orEmpty(),
                            style = TripType.barTitle, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(start = 4.5.dp, end = 8.dp),
                        )
                        // A tab switch fetches behind the old timeline.
                        if (loading && step != null) CircularProgressIndicator(Modifier.padding(end = 8.dp).size(18.dp), strokeWidth = 2.dp)
                        Box(
                            Modifier.size(32.dp).clip(CircleShape).background(TripLook.chip(dark)).focusRequester(closeFocus)
                                .dpadHighlight(CircleShape).clickable(onClick = onClose),
                            contentAlignment = Alignment.Center,
                        ) { Icon(Sym.Close, contentDescription = stringResource(R.string.place_close), tint = ink, modifier = Modifier.size(20.dp)) }
                    }
                    step?.boardStop?.name?.takeIf { it.isNotBlank() }?.let { name ->
                        Text(
                            stringResource(R.string.route_detail_from, shortStopName(name)),
                            style = TripType.body, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = SIDE, end = SIDE, top = 9.dp),
                        )
                    }
                    Spacer(Modifier.height(15.dp))
                    // The next runs as tabs; the one shown has the blue bar.
                    if (tabs.size >= 2) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 4.dp)) {
                        tabs.forEach { dep ->
                            val selected = dep.tripId == selectedTripId && dep.epochSec == selectedEpochSec
                            Box(Modifier.width(100.dp).height(48.dp).dpadHighlight(RoundedCornerShape(6.dp)).clickable { onTabTap(dep) }, contentAlignment = Alignment.Center) {
                                Text(dep.clockText.orEmpty(), style = TripType.button, color = ink, maxLines = 1)
                                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.3.dp).background(if (selected) TAB_BLUE else Color.Transparent))
                            }
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(rule))
                }
                if (stops.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        if (loading || step == null) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        else Text(stringResource(R.string.route_detail_unavailable), style = TripType.body, color = dim)
                    }
                } else {
                    val shown = if (showPrior) prior + stops else stops
                    val boardAt = shown.size - stops.size
                    // A swipe across the list goes to the next or the previous run, as a tap on its tab.
                    val swipe = Modifier.pointerInput(tabs, selectedTripId, selectedEpochSec) {
                        var across = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { across = 0f },
                            onDragEnd = {
                                val at = tabs.indexOfFirst { it.tripId == selectedTripId && it.epochSec == selectedEpochSec }
                                if (at >= 0 && kotlin.math.abs(across) > 64.dp.toPx()) tabs.getOrNull(if (across < 0f) at + 1 else at - 1)?.let(onTabTap)
                            },
                        ) { _, dx -> across += dx }
                    }
                    LazyColumn(Modifier.weight(1f).nestedScroll(raise).then(swipe)) {
                        if (prior.isNotEmpty()) item {
                            Row(
                                Modifier.fillMaxWidth().height(49.dp).dpadHighlight(RoundedCornerShape(8.dp)).clickable { showPrior = !showPrior },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.width(TEXT_X - 4.dp).padding(start = 12.dp)) {
                                    Icon(if (showPrior) Sym.ExpandLess else Sym.ExpandMore, contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
                                }
                                Text(
                                    stringResource(if (showPrior) R.string.route_detail_hide_previous else R.string.route_detail_show_previous),
                                    style = TripType.line, color = ink, modifier = Modifier.padding(start = 4.dp),
                                )
                            }
                        } else item { Spacer(Modifier.height(14.dp)) }
                        itemsIndexed(shown) { i, stop ->
                            LineStopRow(
                                stop, lineColor, lineColor.copy(alpha = 0.5f).compositeOver(bg), dark,
                                past = i < boardAt, board = i == boardAt, first = i == 0 && (prior.isEmpty() || showPrior), last = i == shown.lastIndex,
                                modeNode = if (i == boardAt && prior.isEmpty()) step?.line?.mode else null,
                                onClick = { onStopTap(stop) },
                            )
                        }
                        step?.agency?.takeIf { it.isNotBlank() }?.let { agency ->
                            item {
                                Box(Modifier.fillMaxWidth().height(53.dp), contentAlignment = Alignment.Center) {
                                    val site = step.agencyUrl?.takeIf { !HideExternalLinks.on.value }
                                    Text(
                                        agency, style = TripType.button, color = TripLook.accent(dark), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = SIDE).then(
                                            if (site == null) Modifier else Modifier.dpadHighlight(RoundedCornerShape(6.dp)).clickable {
                                                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(site))) }
                                            },
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One stop: the rail with its node, the name over the status line, the time at the right. The stops the run has passed are
 *  gray on a half strength rail. [first] has no rail above, [modeNode] is the vehicle's sign at the start of a run. */
@Composable
private fun LineStopRow(
    stop: TransitStopTime, line: Color, passed: Color, dark: Boolean,
    past: Boolean, board: Boolean, first: Boolean, last: Boolean, modeNode: app.vela.core.model.TransitMode?, onClick: () -> Unit,
) {
    val use24 = Clock24.on.value
    val big = board || last
    val nodeY = if (big) 42.dp else 38.dp
    val gray = TripLook.fine(dark)
    val ink = if (past) gray else if (big) TripLook.title(dark) else TripLook.rowInk(dark)
    val rule = TripLook.rule(dark)
    val word = when (callStatus(stop, past)) {
        CallStatus.SCHEDULED -> stringResource(R.string.place_transit_scheduled)
        CallStatus.ON_TIME -> stringResource(R.string.transit_go_on_time)
        CallStatus.LATE -> stringResource(R.string.transit_min_late, stop.delayMin ?: 0)
        CallStatus.EARLY -> stringResource(R.string.transit_min_early, -(stop.delayMin ?: 0))
        CallStatus.DEPARTED -> stringResource(R.string.route_detail_departed)
        CallStatus.DEPARTED_LATE -> stringResource(R.string.route_detail_departed_late)
        CallStatus.DEPARTED_EARLY -> stringResource(R.string.route_detail_departed_early)
        CallStatus.CANCELED -> stringResource(R.string.place_transit_cancelled)
    }
    val wordColor = when (callStatus(stop, past)) {
        CallStatus.LATE, CallStatus.CANCELED -> SheetPalette.TrafficRed
        CallStatus.ON_TIME, CallStatus.EARLY -> SheetPalette.statusGreen(dark)
        else -> gray
    }
    val timetable = stop.scheduledText?.takeIf { it != stop.timeText }?.let { tripClock(it, use24) }
    val platform = stop.platform?.let { if (platformNamesItself(it)) it else stringResource(R.string.route_detail_platform, it) }
    Box(
        Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(10.dp)).clickable(onClick = onClick).drawBehind {
            val x = RAIL_X.toPx()
            val y = nodeY.toPx()
            val bar = BAR.toPx()
            val above = if (past || board) passed else line
            val below = if (past) passed else line
            if (!first) drawLine(above, Offset(x, 0f), Offset(x, y), strokeWidth = bar)
            if (!last) drawLine(below, Offset(x, y), Offset(x, size.height), strokeWidth = bar)
            // Round ends: where the run starts and ends, and where the part still to come begins.
            if (first || board) drawCircle(below, bar / 2f, Offset(x, y)) else if (last) drawCircle(above, bar / 2f, Offset(x, y))
            if (modeNode == null) drawCircle(
                if (big || past) Color.White else Color.White.copy(alpha = 0.7f),
                (if (big && !past) 12.5.dp else 8.dp).toPx() / 2f, Offset(x, y),
            )
        },
    ) {
        if (modeNode != null) Box(
            Modifier.offset(x = RAIL_X - 12.dp, y = nodeY - 12.dp).size(24.dp).clip(CircleShape).background(Color(0xFF303030)),
            contentAlignment = Alignment.Center,
        ) { Icon(transitModeIcon(modeNode), contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp)) }
        Row(Modifier.fillMaxWidth().padding(start = TEXT_X, end = SIDE), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(top = 20.dp, bottom = 22.dp)) {
                Text(stop.name, style = if (big) TripType.stop else TripType.line, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = wordColor)) { append(word) }
                        if (timetable != null) {
                            append(" · ")
                            withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(timetable) }
                        }
                        if (platform != null) append(" · $platform") // a long line wraps under itself
                    },
                    style = TripType.body, color = gray,
                )
            }
            tripClock(stop.timeText, use24)?.let { time ->
                val struck = if (stop.canceled) TextDecoration.LineThrough else null
                if (big && !past) {
                    val (face, meridiem) = splitClockText(time)
                    Column(Modifier.padding(start = 12.dp), horizontalAlignment = Alignment.End) {
                        Text(face, style = MaterialTheme.typography.headlineSmall, color = ink, textDecoration = struck)
                        if (meridiem != null) Text(meridiem, style = TripType.fine, color = gray)
                    }
                } else {
                    Text(time, style = TripType.line, color = ink, textDecoration = struck, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
        // Inset from the rail and from the right edge; the last one runs from the page's margin, over the operator.
        Box(Modifier.align(Alignment.BottomCenter).padding(start = if (last) SIDE else TEXT_X, end = SIDE).fillMaxWidth().height(1.dp).background(rule))
    }
}
