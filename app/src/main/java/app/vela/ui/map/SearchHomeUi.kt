package app.vela.ui.map

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.data.RecentPlace
import app.vela.core.data.RecentQuery
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.PlaceList
import app.vela.core.model.SavedPlace
import app.vela.core.model.ShortcutKind
import app.vela.core.model.distanceTo
import app.vela.core.util.PlaceNames
import app.vela.ui.SheetPalette
import app.vela.ui.VelaDialog
import app.vela.ui.VelaMenu
import app.vela.ui.VelaMenuScope
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined
import app.vela.ui.item
import app.vela.ui.rememberDpadMode
import app.vela.ui.themedStatusColor
import app.vela.ui.theme.isAppInDarkTheme
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The search page with nothing typed: Home, Work and Transit in one row, then Recent. Every size is in dp.
 */
internal object SearchHome {
    /** Home, Work and Transit. */
    val ShortcutRowH = 65.dp
    val ShortcutRowTop = 5.dp
    /** Each cell is one fixed width and the row scrolls sideways, so the third cell is cut at a narrow screen's edge.
     *  "Set location" must fit between the gap and the end inset. */
    val ShortcutCellW = 152.5.dp
    val ShortcutCircle = 32.dp
    val ShortcutGap = 14.dp
    val ShortcutStart = 14.dp
    val ShortcutEnd = 13.5.dp
    val ShortcutDividerH = 41.dp
    val ShortcutTitleSp = 16.3.sp
    /** The band under the shortcuts, pure black on the dark page. */
    val BandH = 8.dp
    /** "Recent" and its info button. */
    val HeaderH = 54.dp
    val HeaderStart = 20.dp
    val RecentCircle = 32.dp
    val RecentStart = 24.dp
    /** From the circle to the text, which starts 80 dp in. */
    val RecentGap = 24.dp
    val TextStart = RecentStart + RecentCircle + RecentGap
    /** A two-line row is 70 dp; the circle and the X are centered on its first two lines. */
    val TwoLineCenterY = 35.dp
    val OneLineMinH = 56.dp
    val GlyphSize = 20.dp

    val TitleSp = 16.8.sp
    val TitleLineSp = 26.sp
    val SubSp = 14.5.sp
    val SubLineSp = 22.sp

    fun ink(dark: Boolean): Color = if (dark) Color(0xFFF1F3F4) else SheetPalette.ink(false)
    fun dim(dark: Boolean): Color = if (dark) Color(0xFF9AA0A6) else SheetPalette.dim(false)

    fun band(dark: Boolean): Color = if (dark) Color(0xFF000000) else SheetPalette.RowLight
    fun shortcutCircle(dark: Boolean): Color = if (dark) Color(0xFF394B4F) else Color(0xFFDCE8EB)
    fun shortcutGlyph(dark: Boolean): Color = if (dark) Color(0xFFE6ECEC) else Color(0xFF1F3B41)
    fun recentCircle(dark: Boolean): Color = if (dark) Color(0xFF3C4043) else SheetPalette.RowLight
    fun recentGlyph(dark: Boolean): Color = if (dark) Color(0xFFE8EAED) else Color(0xFF5F6368)
    fun line(dark: Boolean): Color = if (dark) Color(0xFF3C4043) else Color(0xFFDADCE0)
    fun closedRed(dark: Boolean): Color = if (dark) Color(0xFFF28B82) else Color(0xFFB3261E)
}

// ---------------------------------------------------------------------------------------------
// Pure helpers (unit tested in SearchHomeUiTest)
// ---------------------------------------------------------------------------------------------

/** What the cache knew about a recent place the last time it was opened. */
internal data class RecentInfo(val statusText: String?, val openNow: Boolean?, val category: String?)

/** One row's status line in two parts: the colored head ("Closed") and the quiet tail. */
internal data class RecentStatus(val head: String, val tail: String?, val kind: Kind) {
    enum class Kind { OPEN, CLOSED, OTHER }
}

internal object RecentLine {
    /** A kept status is the line of the moment it was fetched. Past this it can read wrong ("Closed" at lunch). */
    const val STATUS_FRESH_MS = 3L * 60 * 60 * 1000
    /** The same spot (and name) as the open place's own record. */
    const val SAME_SPOT_M = 60.0

    private val SEPARATOR = Regex("\\s*[·⋅]\\s*")
    private val AIRPORT = Regex("airport|aeroport|aéroport|aeropuerto|flughafen|aeroporto|luchthaven|lotnisko|flygplats|lufthavn|lentoasema|havaalan|havalimani", RegexOption.IGNORE_CASE)

    fun parse(statusText: String?, openNow: Boolean?): RecentStatus? {
        val text = statusText?.trim().orEmpty()
        if (text.isEmpty()) return null
        val parts = text.split(SEPARATOR, limit = 2)
        val head = parts[0].trim()
        if (head.isEmpty()) return null
        val tail = parts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
        val lower = head.lowercase()
        val textSaysClosed = lower.startsWith("closed") || lower.startsWith("opens") || lower.startsWith("opening") ||
            lower.startsWith("temporarily") || lower.startsWith("permanently")
        val kind = when {
            openNow == false || textSaysClosed -> RecentStatus.Kind.CLOSED
            openNow == true || lower.startsWith("open") -> RecentStatus.Kind.OPEN
            else -> RecentStatus.Kind.OTHER
        }
        return RecentStatus(head, tail, kind)
    }

    fun isAirport(name: String, category: String?): Boolean =
        AIRPORT.containsMatchIn(name) || (category != null && AIRPORT.containsMatchIn(category))

    /** One cached record's identity, so the match is testable without the cache files. */
    data class Cached(val id: String, val name: String, val lat: Double, val lng: Double, val savedAtMs: Long, val info: RecentInfo)

    /** The newest FRESH record for each recent place: the same id, else the same normalized name within [SAME_SPOT_M]. */
    fun match(recents: List<SavedPlace>, cached: List<Cached>, nowMs: Long): Map<String, RecentInfo> {
        val fresh = cached.filter { nowMs - it.savedAtMs in 0..STATUS_FRESH_MS }
        if (fresh.isEmpty()) return emptyMap()
        val out = HashMap<String, RecentInfo>()
        for (r in recents) {
            val byId = fresh.filter { it.id == r.id }
            val hit = byId.maxByOrNull { it.savedAtMs } ?: run {
                val norm = PlaceNames.normalized(r.name)
                if (norm.isEmpty()) null
                else fresh.filter {
                    PlaceNames.normalized(it.name) == norm && LatLng(it.lat, it.lng).distanceTo(LatLng(r.lat, r.lng)) <= SAME_SPOT_M
                }.maxByOrNull { it.savedAtMs }
            }
            if (hit != null) out[r.id] = hit.info
        }
        return out
    }

    /** Reads the place cache's JSON files written in the last [STATUS_FRESH_MS] (by file time, so the older ones
     *  are never opened) and matches them to [recents]. Runs on IO; any bad file is skipped. */
    fun load(dir: File, recents: List<SavedPlace>, nowMs: Long = System.currentTimeMillis()): Map<String, RecentInfo> {
        if (recents.isEmpty() || !dir.isDirectory) return emptyMap()
        val files = dir.listFiles { f -> f.extension == "json" && nowMs - f.lastModified() <= STATUS_FRESH_MS } ?: return emptyMap()
        val cached = files.mapNotNull { f ->
            runCatching {
                val root = org.json.JSONObject(f.readText())
                val p = root.getJSONObject("place")
                val loc = p.getJSONObject("location")
                Cached(
                    id = p.optString("id"),
                    name = p.optString("name"),
                    lat = loc.getDouble("lat"),
                    lng = loc.getDouble("lng"),
                    savedAtMs = root.optLong("savedAtMs", 0L),
                    info = RecentInfo(
                        statusText = p.optString("statusText", "").takeIf { it.isNotBlank() },
                        openNow = if (p.has("openNow") && !p.isNull("openNow")) p.getBoolean("openNow") else null,
                        category = p.optString("category", "").takeIf { it.isNotBlank() },
                    ),
                )
            }.getOrNull()
        }
        return match(recents, cached, nowMs)
    }
}

// ---------------------------------------------------------------------------------------------
// Shortcuts row
// ---------------------------------------------------------------------------------------------

/**
 * Home, Work and Transit: one sideways-scrolling row of cells, each a filled circle with its glyph, a title and a
 * one-line subtitle, thin dividers between them. A set Home or Work opens its place and keeps the
 * change / remove menu on a long press (and on a small menu button while keys are driving the UI); an unset one
 * arms the assign flow. Transit leaves the search page for the nearest stations ([onTransit]).
 */
@Composable
internal fun SearchShortcutsRow(
    home: SavedPlace?,
    work: SavedPlace?,
    showTransit: Boolean,
    onPick: (ShortcutKind) -> Unit,
    onAssign: (ShortcutKind) -> Unit,
    onClear: (ShortcutKind) -> Unit,
    onTransit: () -> Unit,
) {
    val dark = isAppInDarkTheme()
    val line = SearchHome.line(dark)
    Row(
        Modifier.fillMaxWidth().padding(top = SearchHome.ShortcutRowTop).height(SearchHome.ShortcutRowH).horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlaceShortcutCell(ShortcutKind.HOME, home, onPick, onAssign, onClear)
        CellDivider(line)
        PlaceShortcutCell(ShortcutKind.WORK, work, onPick, onAssign, onClear)
        if (showTransit) {
            CellDivider(line)
            ShortcutCell(
                glyph = SymOutlined.Train,
                title = stringResource(R.string.search_shortcut_transit),
                subtitle = stringResource(R.string.search_shortcut_near_you),
                onClick = onTransit,
            )
        }
    }
}

@Composable
private fun CellDivider(color: Color) {
    Box(Modifier.width(1.dp).height(SearchHome.ShortcutDividerH).background(color))
}

/** The travel time a Home or Work cell may show now, or null (its address shows). Asked once as the page opens; leaving the page ends it. */
@Composable
private fun homeEtaShownResult(kind: ShortcutKind, place: SavedPlace?): HomeEtaResult? {
    val at = place?.location
    LaunchedEffect(kind, at) { if (at != null) HomeEtaHub.refresh(kind, at) { android.os.SystemClock.elapsedRealtime() } }
    val results by HomeEtaHub.results.collectAsState()
    if (at == null || !HomeTimes.on.value) return null
    return homeEtaShown(results[kind], at, HomeEtaHub.here(), android.os.SystemClock.elapsedRealtime())
}

@Composable
private fun PlaceShortcutCell(
    kind: ShortcutKind,
    place: SavedPlace?,
    onPick: (ShortcutKind) -> Unit,
    onAssign: (ShortcutKind) -> Unit,
    onClear: (ShortcutKind) -> Unit,
) {
    val label = stringResource(if (kind == ShortcutKind.HOME) R.string.shortcut_home else R.string.shortcut_work)
    var menu by remember { mutableStateOf(false) }
    val eta = homeEtaShownResult(kind, place)
    ShortcutCell(
        glyph = if (kind == ShortcutKind.HOME) Sym.Home else SymOutlined.Work,
        title = label,
        subtitle = homeEtaSubtitle(place != null, place?.address, place?.name, stringResource(R.string.search_shortcut_set_location), eta?.seconds),
        subtitleColor = homeEtaColor(eta?.grade, isAppInDarkTheme()),
        onClick = { if (place != null) onPick(kind) else onAssign(kind) },
        onLongClick = if (place != null) ({ menu = true }) else null,
        menuButtonCd = if (place != null) stringResource(R.string.mapscreen_edit_shortcut, label) else null,
        onMenuButton = { menu = true },
        menu = {
            VelaMenu(expanded = menu, onDismissRequest = { menu = false }) {
                item(stringResource(R.string.mapscreen_menu_change)) { menu = false; onAssign(kind) }
                item(stringResource(R.string.mapscreen_menu_remove)) { menu = false; onClear(kind) }
            }
        },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShortcutCell(
    glyph: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    /** The traffic color of a travel time; null is the address's gray. */
    subtitleColor: Color? = null,
    onLongClick: (() -> Unit)? = null,
    /** Set only on a placed Home / Work: the key-driven way to the menu a long press opens. */
    menuButtonCd: String? = null,
    onMenuButton: () -> Unit = {},
    menu: @Composable () -> Unit = {},
) {
    val dark = isAppInDarkTheme()
    val keys = rememberDpadMode()
    Box(Modifier.width(SearchHome.ShortcutCellW).height(SearchHome.ShortcutRowH)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(SearchHome.ShortcutRowH)
                .dpadHighlight(RoundedCornerShape(8.dp))
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(start = SearchHome.ShortcutStart, end = if (menuButtonCd != null && keys) 2.dp else SearchHome.ShortcutEnd),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(SearchHome.ShortcutCircle).clip(CircleShape).background(SearchHome.shortcutCircle(dark)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(glyph, contentDescription = null, tint = SearchHome.shortcutGlyph(dark), modifier = Modifier.size(SearchHome.GlyphSize))
            }
            Spacer(Modifier.width(SearchHome.ShortcutGap))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = SearchHome.ShortcutTitleSp, lineHeight = 24.sp),
                    color = SearchHome.ink(dark),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = SearchHome.SubSp, lineHeight = SearchHome.SubLineSp),
                    color = subtitleColor ?: SearchHome.dim(dark),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (menuButtonCd != null && keys) {
                IconButton(onClick = onMenuButton, modifier = Modifier.size(28.dp).dpadHighlight(CircleShape)) {
                    Icon(Sym.MoreVert, contentDescription = menuButtonCd, tint = SheetPalette.ink(dark), modifier = Modifier.size(18.dp))
                }
            }
        }
        menu()
    }
}

/** The thick band between the shortcuts and what follows. */
@Composable
internal fun SearchHomeBand() {
    Box(Modifier.fillMaxWidth().height(SearchHome.BandH).background(SearchHome.band(isAppInDarkTheme())))
}

// ---------------------------------------------------------------------------------------------
// Recent
// ---------------------------------------------------------------------------------------------

/**
 * "Recent" with an info button, then one list of recent places and recent searches, newest first. A place shows a
 * pin (a plane for an airport), a search a clock, each in a filled circle, then the name, the address and, when a
 * copy of the place was kept in the last hours, its status line ("Closed · Opens 9:30 AM"). The X removes the row, as
 * a swipe toward the start does. A swipe toward the end opens the lists for a place. The menu (save to a list, put it
 * in the search box, remove) is on a long press, and on a small button while keys are driving the UI.
 */
@Composable
internal fun SearchRecentList(
    recents: List<RecentQuery>,
    recentPlaces: List<RecentPlace>,
    lists: List<PlaceList>,
    onPickPlace: (SavedPlace) -> Unit,
    onPickQuery: (String) -> Unit,
    onRemovePlace: (String) -> Unit,
    onRemoveQuery: (String) -> Unit,
    onFill: (String) -> Unit,
    onAddToList: (Place, String) -> Unit,
    onRemoveFromList: (Place, String) -> Unit,
    onCreateListWith: (Place, String) -> Unit,
    onClearRecents: () -> Unit,
    onOpenSettings: () -> Unit,
    /** The page's own color, painted under a row while it is swiped. */
    background: Color,
) {
    val dark = isAppInDarkTheme()
    val ctx = LocalContext.current
    var info by remember { mutableStateOf(false) }
    var saveTarget by remember { mutableStateOf<Place?>(null) }
    val infos by produceState(emptyMap<String, RecentInfo>(), recentPlaces) {
        val places = recentPlaces.map { it.place }
        val dir = File(ctx.filesDir, "placecache")
        value = withContext(Dispatchers.IO) { RecentLine.load(dir, places) }
    }
    val merged: List<Any> = remember(recents, recentPlaces) {
        (recentPlaces + recents).sortedByDescending { entry ->
            when (entry) {
                is RecentPlace -> entry.at
                is RecentQuery -> entry.at
                else -> 0L
            }
        }
    }
    Row(Modifier.fillMaxWidth().height(SearchHome.HeaderH), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.mapscreen_section_recent),
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp),
            fontWeight = FontWeight.Medium,
            color = SheetPalette.ink(dark),
            modifier = Modifier.padding(start = SearchHome.HeaderStart).weight(1f),
        )
        IconButton(onClick = { info = true }, modifier = Modifier.size(48.dp).offset(y = (-3).dp).dpadHighlight(CircleShape)) {
            Icon(
                SymOutlined.Info,
                contentDescription = stringResource(R.string.search_recent_info_cd),
                tint = SearchHome.dim(dark),
                modifier = Modifier.size(SearchHome.GlyphSize),
            )
        }
    }
    // The page opens with the rows that fit the screen. The rest are composed once its fade is over: the whole list in
    // one frame takes about 50 ms on a slow phone and holds the fade back that long.
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(SEARCH_REST_DELAY_MS); settled = true }
    merged.firstRows(settled).forEach { entry ->
        when (entry) {
            is RecentPlace -> {
                val sp = entry.place
                val p = sp.toPlace()
                val cached = infos[sp.id]
                key("p:" + sp.id) { SwipeActionRow(
                    onDelete = { onRemovePlace(sp.id) }, deleteLabel = stringResource(R.string.recent_remove),
                    onEdit = { saveTarget = p }, editLabel = stringResource(R.string.place_save_to_list), editIcon = SymOutlined.BookmarkBorder,
                    background = background,
                ) { RecentRow(
                    glyph = if (RecentLine.isAirport(sp.name, cached?.category)) Sym.Flight else SymOutlined.Place,
                    title = sp.name,
                    subtitle = sp.address,
                    status = cached?.let { RecentLine.parse(it.statusText, it.openNow) },
                    onClick = { onPickPlace(sp) },
                    onRemove = { onRemovePlace(sp.id) },
                ) { close ->
                    item(stringResource(R.string.place_save_to_list)) { close(); saveTarget = p }
                    item(stringResource(R.string.search_fill_cd)) { close(); onFill(sp.name) }
                    item(stringResource(R.string.mapscreen_remove_from_history)) { close(); onRemovePlace(sp.id) }
                } } }
            }
            is RecentQuery -> key("q:" + entry.query) { SwipeActionRow(
                onDelete = { onRemoveQuery(entry.query) }, deleteLabel = stringResource(R.string.recent_remove), background = background,
            ) { RecentRow(
                glyph = SymOutlined.Schedule,
                title = entry.query,
                subtitle = null,
                status = null,
                onClick = { onPickQuery(entry.query) },
                onRemove = { onRemoveQuery(entry.query) },
            ) { close ->
                item(stringResource(R.string.search_fill_cd)) { close(); onFill(entry.query) }
                item(stringResource(R.string.mapscreen_remove_from_history)) { close(); onRemoveQuery(entry.query) }
            } } }
        }
    }
    saveTarget?.let { place ->
        val containing = lists.filter { l -> l.places.any { it.matches(place.id, place.featureId) } }.mapTo(HashSet()) { it.id }
        app.vela.ui.place.SaveToListSheet(
            lists = lists,
            containingIds = containing,
            onToggle = { id, add -> if (add) onAddToList(place, id) else onRemoveFromList(place, id) },
            onCreateWith = { name -> onCreateListWith(place, name) },
            onDismiss = { saveTarget = null },
        )
    }
    if (info) {
        VelaDialog(
            onDismissRequest = { info = false },
            title = stringResource(R.string.search_recent_info_title),
            confirmText = stringResource(R.string.mapscreen_clear_recents),
            onConfirm = { info = false; onClearRecents() },
            dismissText = stringResource(R.string.search_recent_info_close),
            onDismiss = { info = false },
        ) {
            Column {
                Text(stringResource(R.string.search_recent_info_body))
                TextButton(
                    onClick = { info = false; onOpenSettings() },
                    modifier = Modifier.padding(top = 8.dp).dpadHighlight(CircleShape),
                ) { Text(stringResource(R.string.search_recent_info_settings)) }
            }
        }
    }
}

/**
 * One recent row. Two lines are 70 dp with the circle and the X centered on them; a status line adds a third and the
 * circle stays up with the first two; a bare query is one line, 56 dp. The divider starts at the text.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecentRow(
    glyph: ImageVector,
    title: String,
    subtitle: String?,
    status: RecentStatus?,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    menuItems: @Composable VelaMenuScope.(close: () -> Unit) -> Unit,
) {
    val dark = isAppInDarkTheme()
    val keys = rememberDpadMode()
    var menu by remember { mutableStateOf(false) }
    val oneLine = subtitle == null && status == null
    val centerY = if (oneLine) SearchHome.OneLineMinH / 2 else SearchHome.TwoLineCenterY
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .dpadHighlight(RoundedCornerShape(6.dp))
                .combinedClickable(onClick = onClick, onLongClick = { menu = true }),
            verticalAlignment = Alignment.Top,
        ) {
            Spacer(Modifier.width(SearchHome.RecentStart))
            Box(
                Modifier
                    .padding(top = centerY - SearchHome.RecentCircle / 2)
                    .size(SearchHome.RecentCircle)
                    .clip(CircleShape)
                    .background(SearchHome.recentCircle(dark)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(glyph, contentDescription = null, tint = SearchHome.recentGlyph(dark), modifier = Modifier.size(SearchHome.GlyphSize))
            }
            Spacer(Modifier.width(SearchHome.RecentGap))
            Column(
                Modifier
                    .weight(1f)
                    .heightIn(min = if (oneLine) SearchHome.OneLineMinH else 0.dp)
                    .padding(vertical = if (oneLine) 0.dp else 11.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = SearchHome.TitleSp, lineHeight = SearchHome.TitleLineSp),
                    color = SearchHome.ink(dark),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = SearchHome.SubSp, lineHeight = SearchHome.SubLineSp),
                        color = SearchHome.dim(dark),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (status != null) {
                    val headColor = when (status.kind) {
                        RecentStatus.Kind.CLOSED -> SearchHome.closedRed(dark)
                        RecentStatus.Kind.OPEN -> themedStatusColor(status.head, true)
                        RecentStatus.Kind.OTHER -> SearchHome.dim(dark)
                    }
                    Text(
                        buildAnnotatedString {
                            withStyle(SpanStyle(color = headColor)) { append(status.head) }
                            if (status.tail != null) withStyle(SpanStyle(color = SearchHome.dim(dark))) { append(" · ${status.tail}") }
                        },
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = SearchHome.SubSp, lineHeight = SearchHome.SubLineSp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(Modifier.padding(top = centerY - 24.dp, end = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (keys) {
                        IconButton(onClick = { menu = true }, modifier = Modifier.size(40.dp).dpadHighlight(CircleShape)) {
                            Icon(
                                Sym.MoreVert,
                                contentDescription = stringResource(R.string.mapscreen_suggestion_options),
                                tint = SearchHome.dim(dark),
                            )
                        }
                    }
                    IconButton(onClick = onRemove, modifier = Modifier.size(48.dp).dpadHighlight(CircleShape)) {
                        Icon(
                            Sym.Close,
                            contentDescription = stringResource(R.string.mapscreen_menu_remove),
                            tint = SearchHome.dim(dark),
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }
        }
        VelaMenu(expanded = menu, onDismissRequest = { menu = false }) { this.menuItems { menu = false } }
        // Inset divider: starts at the text, runs to the screen edge.
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .fillMaxWidth()
                .padding(start = SearchHome.TextStart)
                .height(1.dp)
                .background(SearchHome.line(dark)),
        )
    }
}

/** Five ideas while the page has no history to show: a tinted circle and the text it searches for. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SearchExplore(onPick: (String) -> Unit) {
    val dark = isAppInDarkTheme()
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().height(52.dp).padding(start = SearchHome.HeaderStart), contentAlignment = Alignment.CenterStart) {
        Text(stringResource(R.string.search_explore), style = MaterialTheme.typography.titleSmall, color = SearchHome.ink(dark))
    }
    listOf(
        Sym.Restaurant to R.string.search_explore_restaurants, Sym.Hotel to R.string.search_explore_hotels,
        Sym.LocalGasStation to R.string.search_explore_gas, Sym.LocalHospital to R.string.search_explore_doctor,
        Sym.Attractions to R.string.search_explore_activities,
    ).forEach { (glyph, text) ->
        val label = stringResource(text)
        Row(
            Modifier.fillMaxWidth().height(61.dp).dpadHighlight(RoundedCornerShape(6.dp)).combinedClickable(onClick = { onPick(label) })
                .padding(start = SearchHome.RecentStart, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(SearchHome.RecentCircle).clip(CircleShape).background(scheme.secondaryContainer), contentAlignment = Alignment.Center) {
                Icon(glyph, contentDescription = null, tint = scheme.onSecondaryContainer, modifier = Modifier.size(SearchHome.GlyphSize))
            }
            Spacer(Modifier.width(SearchHome.RecentGap))
            Text(label, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp), color = SearchHome.ink(dark), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    SearchHomeBand()
}

/** True once a text typed on this page (not the one it [opened] with) has had no suggestion for [NOTHING_SUGGESTED_MS]. */
@Composable
internal fun nothingSuggested(query: String, opened: String): Boolean {
    val q = query.trim()
    var quiet by remember(q) { mutableStateOf(false) }
    LaunchedEffect(q) { delay(NOTHING_SUGGESTED_MS); quiet = true }
    return quiet && q.isNotEmpty() && q != opened
}

private const val NOTHING_SUGGESTED_MS = 600L

/** The one row for a text nothing is suggested for: it runs the search, as the keyboard's key does. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SearchForRow(query: String, onSearch: () -> Unit) {
    val dark = isAppInDarkTheme()
    Column {
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 57.dp).dpadHighlight(RoundedCornerShape(6.dp)).combinedClickable(onClick = onSearch)
                .padding(start = SearchHome.RecentStart, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(SearchHome.RecentCircle).clip(CircleShape).background(SearchHome.recentCircle(dark)), contentAlignment = Alignment.Center) {
                Icon(Sym.Search, contentDescription = null, tint = SearchHome.recentGlyph(dark), modifier = Modifier.size(SearchHome.GlyphSize))
            }
            Spacer(Modifier.width(SearchHome.RecentGap))
            Text(
                stringResource(R.string.search_for_query, "\u201c$query\u201d"), style = MaterialTheme.typography.bodyLarge.copy(fontSize = SearchHome.TitleSp, lineHeight = 24.sp),
                color = SearchHome.ink(dark), maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        SearchHomeBand()
    }
}

/** Rows composed in the page's first frame (what fits the screen under Home/Work), and when the rest follow. */
internal const val SEARCH_FIRST_ROWS = 7
internal const val SEARCH_REST_DELAY_MS = 900L

internal fun <T> List<T>.firstRows(settled: Boolean): List<T> = if (settled || size <= SEARCH_FIRST_ROWS) this else take(SEARCH_FIRST_ROWS)
