package app.vela.ui.place

import android.content.Context
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.data.PlaceActivity
import app.vela.core.data.PlaceActivityStore
import app.vela.core.data.RecentQuery
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.timeline.PlaceVisits
import app.vela.core.timeline.StoredVisit
import app.vela.core.timeline.TimelineDb
import app.vela.ui.SheetPalette
import app.vela.ui.Timeline
import app.vela.ui.VelaDialog
import app.vela.ui.VelaMenu
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined
import app.vela.ui.item
import app.vela.ui.map.MapViewModel
import app.vela.ui.rememberDpadAutoFocus
import app.vela.ui.theme.isAppInDarkTheme
import app.vela.ui.timeline.TimelineAutoDelete
import app.vela.ui.timeline.TimelineMap
import app.vela.ui.timeline.TimelinePin
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/*
 * "Your visits and history": the last row of a place's Overview, and the page it opens. All of it is on this phone: the
 * Timeline's visits ([PlaceVisits.forPlace]), what was done with the place ([PlaceActivityStore]) and the searches for it.
 */

/** The page's request holder, like [GalleryOverlay]: the row sets it, [YourVisitsHost] (mounted in VelaRoot) draws it. */
object YourVisitsOverlay {
    var req by mutableStateOf<Place?>(null)
        private set
    fun show(place: Place) { req = place }
    fun dismiss() { req = null }
}

/** The row, last on the Overview. Not on a dropped pin or a parked car, which have no history of their own. */
@Composable
internal fun YourVisitsRow(place: Place, ink: Color, dim: Color) {
    if (place.name.isBlank() || place.id.startsWith("pin:") || place.id.startsWith("parking:")) return
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth().padding(top = 18.dp).clip(shape).background(dim.copy(alpha = 0.08f)).dpadHighlight(shape)
            .clickable { YourVisitsOverlay.show(place) }.padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Sym.History, contentDescription = null, tint = dim, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(
            stringResource(R.string.place_visits_row), style = MaterialTheme.typography.bodyMedium, color = ink,
            modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Icon(Sym.ChevronRight, contentDescription = null, tint = dim, modifier = Modifier.size(20.dp))
    }
}

/** What the sheet's own buttons did with a place (called, shared), told to the view model. */
object PlaceActivityLog {
    @Volatile var record: ((Place, String) -> Unit)? = null
}

/** The page's way in and out, over the map and the sheet. [onOpenSettings] opens Settings where the Timeline is. */
@Composable
fun YourVisitsHost(vm: MapViewModel, onOpenSettings: () -> Unit) {
    val open = YourVisitsOverlay.req
    val last = remember { arrayOfNulls<Place>(1) }
    if (open != null) last[0] = open
    val shown = remember { MutableTransitionState(false) }
    shown.targetState = open != null
    val ms = if (app.vela.ui.PageTransitions.enabled.value) 200 else 0
    AnimatedVisibility(
        shown, enter = fadeIn(tween(ms)) + slideInVertically(tween(ms)) { it / 12 }, exit = fadeOut(tween(ms)) + slideOutVertically(tween(ms)) { it / 12 },
    ) {
        last[0]?.let { place ->
            // Read anew after Delete.
            var turn by remember(place) { mutableStateOf(0) }
            val history by produceState<Pair<List<PlaceActivity>, List<RecentQuery>>?>(null, place, turn) {
                value = withContext(Dispatchers.IO) { vm.placeHistory(place) }
            }
            YourVisitsPage(
                place = place, acts = history?.first.orEmpty(), queries = history?.second.orEmpty(),
                onClose = { YourVisitsOverlay.dismiss() }, onOpenSettings = onOpenSettings,
                onDeleteHistory = { vm.deletePlaceHistory(history?.first.orEmpty(), history?.second.orEmpty()); turn++ },
            )
        }
    }
}

/**
 * The Timeline's visits that belong to [place], every day synced like the Insights tab does; runs on IO and stops when the
 * page closes. Filtering happens here so the page never holds the whole history.
 */
private suspend fun loadVisits(context: Context, place: Place): List<StoredVisit> {
    val app = context.applicationContext
    val store = Timeline.store(app)
    val db = TimelineDb(app)
    return try {
        val today = LocalDate.now()
        val all = ArrayList<StoredVisit>()
        for (d in store.days()) {
            currentCoroutineContext().ensureActive()
            val known = if (d < today.minusDays(1)) runCatching { db.day(d).visits }.getOrDefault(emptyList()) else emptyList()
            all += known.ifEmpty { runCatching { db.syncDay(store, d).visits }.getOrDefault(emptyList()) }
        }
        PlaceVisits.forPlace(all, listOf(place.placeId, place.id), place.location.lat, place.location.lng)
    } finally {
        runCatching { db.close() }
    }
}

private data class HistoryRow(val icon: ImageVector, val text: String, val at: Long)

@Composable
private fun YourVisitsPage(
    place: Place,
    acts: List<PlaceActivity>,
    queries: List<RecentQuery>,
    onClose: () -> Unit,
    onOpenSettings: () -> Unit,
    onDeleteHistory: () -> Unit,
) {
    app.vela.ui.map.CoversWholeMap() // the map draws nothing under it
    BackHandler(onBack = onClose)
    val focus = rememberDpadAutoFocus()
    val context = LocalContext.current
    val dark = isAppInDarkTheme()
    val ink = if (dark) SheetPalette.InkDark else SheetPalette.InkLight
    val dim = if (dark) SheetPalette.DimDark else SheetPalette.DimLight
    val accent = MaterialTheme.colorScheme.primary
    val bg = if (dark) SheetPalette.Dark else SheetPalette.Light
    val line = if (dark) Color(0xFF444746) else Color(0xFFC4C7C5)
    val visits by produceState<List<StoredVisit>?>(null, place) {
        value = withContext(Dispatchers.IO) { runCatching { loadVisits(context, place) }.getOrDefault(emptyList()) }
    }
    val mine = visits.orEmpty()
    val kindText = historyKinds()
    val searched = stringResource(R.string.place_visits_kind_searched, "%s")
    val history = remember(acts, queries, kindText, searched) {
        (acts.map { HistoryRow(kindIcon(it.kind), kindText[it.kind] ?: kindText.getValue(PlaceActivityStore.KIND_VIEWED), it.at) } +
            queries.map { HistoryRow(Sym.Search, searched.replace("%s", it.query), it.at) })
            .sortedByDescending { it.at }.distinctBy { it.at to it.text }.take(HISTORY_MAX)
    }
    var confirm by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    // Tapping a visit centers the map above on it (a repeat tap moves it again after a pan).
    var visitTick by remember(place.id) { mutableStateOf(0) }
    var visitAt by remember(place.id) { mutableStateOf<LatLng?>(null) }
    val timelineOn = Timeline.on.value
    val autoMonths = remember(timelineOn) { TimelineAutoDelete.months(context) }
    val autoText = if (autoMonths == 0) stringResource(R.string.timeline_auto_delete_off) else pluralStringResource(R.plurals.timeline_month_count, autoMonths, autoMonths)
    val now = remember(place) { System.currentTimeMillis() }

    Surface(
        Modifier.fillMaxSize(),
        color = bg, contentColor = ink,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val mapHeight = maxHeight * 0.36f
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.place_visits_row),
                        style = MaterialTheme.typography.headlineSmall, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Box {
                        HeaderCircle(Sym.MoreVert, stringResource(R.string.place_visits_more), ink, dark) { menu = true }
                        VelaMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            item(stringResource(R.string.place_visits_timeline_settings), Sym.Timeline) { menu = false; onOpenSettings() }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.focusRequester(focus)) { HeaderCircle(Sym.Close, stringResource(R.string.place_close), ink, dark, onClick = onClose) }
                }
                Box(Modifier.fillMaxWidth().height(mapHeight)) {
                    TimelineMap(
                        pins = remember(place) { listOf(TimelinePin(place.id, place.location, false)) },
                        lines = emptyList(), focusId = null, focusTick = visitTick,
                        focusPoints = visitAt?.let(::listOf),
                        dayKey = place.id, modifier = Modifier.fillMaxSize(),
                    )
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f).background(bg)) {
                    item(key = "head") {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(place.name, style = MaterialTheme.typography.titleLarge, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            place.address?.takeIf { it.isNotBlank() }?.let {
                                Text(it, style = MaterialTheme.typography.bodyLarge, color = ink, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                    item(key = "timeline") {
                        val shape = RoundedCornerShape(12.dp)
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(shape).border(BorderStroke(1.dp, line), shape)
                                .dpadHighlight(shape).clickable(onClick = onOpenSettings).padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(if (timelineOn) SymOutlined.CheckCircle else Sym.RadioButtonUnchecked, contentDescription = null, tint = if (timelineOn) accent else dim, modifier = Modifier.size(28.dp))
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(if (timelineOn) R.string.place_visits_timeline_on else R.string.place_visits_timeline_off), style = MaterialTheme.typography.titleMedium, color = ink)
                                if (timelineOn) Text(stringResource(R.string.place_visits_auto_delete, autoText), style = MaterialTheme.typography.bodyMedium, color = dim)
                            }
                            Icon(Sym.ChevronRight, contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
                        }
                    }
                    item(key = "visits-title") {
                        Text(
                            stringResource(R.string.place_visits_heading), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium), color = ink,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 8.dp),
                        )
                    }
                    if (mine.isEmpty()) {
                        item(key = "visits-none") {
                            Column(Modifier.padding(horizontal = 16.dp)) {
                                if (visits != null) {
                                    Text(stringResource(R.string.place_visits_none), style = MaterialTheme.typography.bodyLarge, color = dim, modifier = Modifier.padding(vertical = 8.dp))
                                    Text(
                                        buildAnnotatedString {
                                            append(stringResource(R.string.place_visits_saved_when))
                                            append(" ")
                                            withStyle(SpanStyle(color = accent)) { append(stringResource(R.string.place_visits_learn_more)) }
                                        },
                                        style = MaterialTheme.typography.bodyLarge, color = dim,
                                        modifier = Modifier.padding(top = 12.dp).dpadHighlight(RoundedCornerShape(4.dp)).clickable(onClick = onOpenSettings),
                                    )
                                }
                            }
                        }
                    } else {
                        items(mine, key = { "v:" + it.id }) { v ->
                            VisitRow(context, v, now, ink, dim, onClick = { visitAt = LatLng(v.lat, v.lng); visitTick++ })
                        }
                    }
                    item(key = "history-title") {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 36.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(stringResource(R.string.place_visits_history), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium), color = ink)
                            Box(
                                Modifier.padding(start = 8.dp).size(32.dp).clip(CircleShape).dpadHighlight(CircleShape).clickable { info = !info },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(SymOutlined.Info, contentDescription = stringResource(R.string.place_visits_history_info_label), tint = ink, modifier = Modifier.size(24.dp))
                            }
                            Spacer(Modifier.weight(1f))
                            val canDelete = history.isNotEmpty()
                            Box(
                                Modifier.clip(CircleShape).border(BorderStroke(1.dp, line), CircleShape).dpadHighlight(CircleShape)
                                    .clickable(enabled = canDelete) { confirm = true }.padding(horizontal = 24.dp, vertical = 10.dp),
                            ) {
                                Text(
                                    stringResource(R.string.place_visits_delete),
                                    style = MaterialTheme.typography.titleMedium, color = if (canDelete) accent else dim.copy(alpha = 0.5f),
                                )
                            }
                        }
                    }
                    if (info) item(key = "history-info") {
                        Text(stringResource(R.string.place_visits_history_info), style = MaterialTheme.typography.bodyMedium, color = dim, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                    }
                    if (history.isEmpty()) {
                        item(key = "history-none") {
                            Text(stringResource(R.string.place_visits_history_none), style = MaterialTheme.typography.bodyLarge, color = dim, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                        }
                    } else {
                        items(history, key = { h -> "h:" + h.at + ":" + h.text }) { h ->
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(h.icon, contentDescription = null, tint = dim, modifier = Modifier.size(24.dp))
                                Spacer(Modifier.width(16.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(h.text, style = MaterialTheme.typography.bodyLarge, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(historyWhen(context, h.at, now), style = MaterialTheme.typography.bodyMedium, color = dim)
                                }
                            }
                        }
                    }
                    item(key = "footer") {
                        Text(
                            stringResource(R.string.place_visits_footer), style = MaterialTheme.typography.bodyLarge, color = dim,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 20.dp).navigationBarsPadding(),
                        )
                    }
                }
            }
        }
    }
    if (confirm) {
        VelaDialog(
            onDismissRequest = { confirm = false },
            title = stringResource(R.string.place_visits_delete_title),
            confirmText = stringResource(R.string.place_visits_delete),
            onConfirm = { confirm = false; onDeleteHistory() },
            dismissText = stringResource(R.string.list_cancel),
            onDismiss = { confirm = false },
            text = { Text(stringResource(R.string.place_visits_delete_body)) },
        )
    }
}

@Composable
private fun HeaderCircle(icon: ImageVector, description: String, ink: Color, dark: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp).clip(CircleShape).background(if (dark) SheetPalette.RowDark else SheetPalette.RowLight).dpadHighlight(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = description, tint = ink, modifier = Modifier.size(24.dp)) }
}

@Composable
private fun VisitRow(context: Context, v: StoredVisit, now: Long, ink: Color, dim: Color, onClick: () -> Unit) {
    val start = v.effectiveStartMs()
    val end = v.effectiveEndMs()
    val minutes = PlaceVisits.minutes(v)
    val length = when {
        minutes < 60 -> stringResource(R.string.place_visits_minutes, minutes.toInt())
        minutes % 60 == 0L -> stringResource(R.string.place_visits_hours, (minutes / 60).toInt())
        else -> stringResource(R.string.place_visits_hours_minutes, (minutes / 60).toInt(), (minutes % 60).toInt())
    }
    val range = DateUtils.formatDateRange(context, start, end.coerceAtLeast(start), DateUtils.FORMAT_SHOW_TIME)
    Column(Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(
            DateUtils.getRelativeTimeSpanString(start, now, DateUtils.DAY_IN_MILLIS, DateUtils.FORMAT_ABBREV_ALL).toString(),
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = ink,
        )
        Text("$range  ·  $length", style = MaterialTheme.typography.bodyMedium, color = dim)
    }
}

/** "Today, 6:44 AM" style line for a history entry, in the phone's own date and time format. */
private fun historyWhen(context: Context, at: Long, now: Long): String {
    val day = DateUtils.getRelativeTimeSpanString(at, now, DateUtils.DAY_IN_MILLIS, DateUtils.FORMAT_ABBREV_ALL)
    val time = DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_TIME)
    return "$day, $time"
}

@Composable
private fun historyKinds(): Map<String, String> = mapOf(
    PlaceActivityStore.KIND_VIEWED to stringResource(R.string.place_visits_kind_viewed),
    PlaceActivityStore.KIND_DIRECTIONS to stringResource(R.string.place_visits_kind_directions),
    PlaceActivityStore.KIND_CALLED to stringResource(R.string.place_visits_kind_called),
    PlaceActivityStore.KIND_SHARED to stringResource(R.string.place_visits_kind_shared),
    PlaceActivityStore.KIND_SAVED to stringResource(R.string.place_visits_kind_saved),
)

private fun kindIcon(kind: String): ImageVector = when (kind) {
    PlaceActivityStore.KIND_DIRECTIONS -> Sym.Directions
    PlaceActivityStore.KIND_CALLED -> Sym.Call
    PlaceActivityStore.KIND_SHARED -> Sym.Share
    PlaceActivityStore.KIND_SAVED -> Sym.Bookmark
    else -> Sym.Place
}

private const val HISTORY_MAX = 40
