package app.vela.ui.timeline

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.SavedPlace
import app.vela.core.model.distanceTo
import app.vela.core.timeline.StoredTrip
import app.vela.core.timeline.StoredVisit
import app.vela.core.timeline.BackupPayload
import app.vela.core.timeline.TimelineBackup
import app.vela.core.timeline.TimelineBackupException
import app.vela.core.timeline.TimelineDb
import app.vela.core.timeline.TimelineGeoJson
import app.vela.core.timeline.TimelineGpx
import app.vela.core.timeline.TimelineMatch
import app.vela.core.timeline.TimelineMatch.VisitCluster
import app.vela.core.timeline.OpenStay
import app.vela.core.timeline.TimelinePoint
import app.vela.core.timeline.StayHint
import app.vela.core.timeline.TimelineTrips
import app.vela.core.timeline.TripGroup
import app.vela.core.timeline.TimelineSegment
import app.vela.service.TimelineState
import app.vela.ui.Timeline
import app.vela.ui.VelaDialog
import app.vela.ui.dpadHighlight
import app.vela.ui.formatDistance
import app.vela.ui.SheetPalette
import app.vela.ui.icons.Sym
import app.vela.ui.theme.isAppInDarkTheme
import app.vela.ui.rememberDpadAutoFocus
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The offline timeline, by day (2026-10-05): where you stayed and how you moved between, from the
 * fixes [app.vela.service.TimelineService] saved on the phone. Rows read [TimelineDb]:
 * a sync rebuilds the day from its CSV with stable ids, the offline matcher names visits from
 * places already on the phone, and renames, time corrections and mode corrections win over
 * detected values. A map above the rows shows the day's visit pins and trip lines colored by
 * mode; tapping a row focuses the map on it and its Edit button opens the edit
 * flow ([TimelineVisitEditDialog], [TimelineTripEditDialog]), where every save writes override
 * columns and removals ask first, then delete the row and its raw points for good. A day exports
 * as GPX or GeoJSON through the share sheet; a visit, a day, a date range, or everything can be deleted
 * ([TimelineDeletes], each behind a confirm), and auto-delete prunes days older than 3, 18 or
 * 36 months, off by default, at most once a day. Day, Trips, Insights, Places and Cities tabs sit under the title (chrome in
 * [TimelineHeader], [TimelineTabRow] and [TimelineRow], laid out like Google Maps; the World map is a button on Places): Insights
 * shows one month of distance and time per travel mode with six-month bars, visit time per
 * bucket with its place count and bar chart (no month totals row, as Google's has none);
 * Places
 * groups visit clusters into category cards, Cities lists them by locality (unknown
 * until downloaded region data names them), and World maps every cluster.
 *
 * [namedPlaces] (Home, Work, starred and list places from the You page) feeds the matcher and
 * the edit-sheet place search until the recents and pack-POI call-site wiring lands.
 * [recents] (recently searched/opened places: RecentPlaceStore plus the viewed/directions
 * entries of PlaceActivityStore, merged by the caller) is the matcher's second tier within
 * 100 m and the edit sheet's second source. Downloaded pack POIs come from the on-device
 * OfflinePoiStore queried per visit (third tier, 80 m); pack categories feed the Places
 * buckets and OfflineAddressStore names the Cities sections. All of it stays on the phone.
 * [onShowPlace] opens a place on the main map: tab rows use it, and so does the lookup button
 * on an unnamed visit (the one explicit tap that may leave the phone: the normal press-and-hold
 * flow with a pin and a reverse geocode). Row taps themselves only focus the day map.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun TimelinePage(
    namedPlaces: List<Pair<String, LatLng>>,
    recents: List<SavedPlace> = emptyList(),
    onShowPlace: (LatLng, String) -> Unit,
    onBack: () -> Unit,
    fromSettings: Boolean = true,
) {
    BackHandler(onBack = onBack)
    // Back is the way to the setting only when the page was opened from there.
    val onOpenSettings = onBack.takeIf { fromSettings }
    val context = LocalContext.current
    val store = remember { Timeline.store(context) }
    val db = remember { TimelineDb(context) }
    DisposableEffect(db) { onDispose { runCatching { db.close() } } }
    // On-device place sources: the page owns these stores
    // directly, so the map call site only passes saved/recents. Queries run on IO below.
    val appCtx = remember(context) { context.applicationContext }
    val poiStore = remember(appCtx) { app.vela.core.data.OfflinePoiStore(appCtx) }
    val addrStore = remember(appCtx) { app.vela.core.data.OfflineAddressStore(appCtx) }
    // Per-visit pack query for the matcher: nearest downloaded POIs within the radius the
    // visit earns from its dwell/accuracy. Null-safe: a closed store just yields no packs.
    val packsNear: (LatLng, Double) -> List<Place> = { at, r ->
        runCatching { poiStore.near(at, r) }.getOrDefault(emptyList())
    }
    val packsNearState = rememberUpdatedState(packsNear)
    var refresh by remember { mutableIntStateOf(0) }
    val days by produceState(emptyList<LocalDate>(), refresh) {
        value = withContext(Dispatchers.IO) {
            runCatching { TimelineAutoDelete.maybePrune(context, store, db) }
            store.days()
        }
    }
    val today = LocalDate.now()
    var day by remember { mutableStateOf(today) }
    val savedRows = remember(namedPlaces) {
        namedPlaces.mapIndexed { i, (name, at) -> SavedPlace("named/$i/$name", name, at.lat, at.lng) }
    }
    val savedCurrent = rememberUpdatedState(savedRows)
    val recentsCurrent = rememberUpdatedState(recents)
    var tab by remember { mutableIntStateOf(0) }
    // Every recorded day clustered into places: synced and named in memory only,
    // so the tabs never fight the day view writes. Counts below feed the matcher tie-break.
    val clusters by produceState<List<VisitCluster>?>(null, days, refresh) {
        value = withContext(Dispatchers.IO) {
            val saved = savedCurrent.value
            val recent = recentsCurrent.value
            val near = packsNearState.value
            val all = days.flatMap { d ->
                val synced = db.syncDay(store, d)
                val pts = store.points(d)
                synced.visits.map { matchCopy(it, pts, saved, recent, near, emptyMap()) }
            }
            TimelineMatch.clusterVisits(all)
        }
    }
    val visitCounts = remember(clusters) { clusters?.let { TimelineMatch.visitCounts(it) }.orEmpty() }
    // Pack categories + city names, resolved on IO so the tabs stay pure reads: pack id to
    // its on-device category (Places buckets), and cluster center to locality (Cities).
    val packCategories by produceState(emptyMap<String, String?>(), clusters) {
        value = withContext(Dispatchers.IO) {
            val map = LinkedHashMap<String, String?>()
            for (c in clusters.orEmpty()) {
                for (p in runCatching { poiStore.near(c.center, TimelineMatch.PACK_RADIUS_M) }.getOrDefault(emptyList())) {
                    map.putIfAbsent(p.id, p.category)
                }
            }
            map
        }
    }
    // Trips tab: stretches of days away from home, grouped from the clustered visits off the
    // main thread; the saved Home place is home when there is one, else the place with the most time.
    val homeName = stringResource(R.string.shortcut_home)
    val homeSpot = remember(namedPlaces, homeName) { namedPlaces.firstOrNull { it.first == homeName }?.second }
    val tripGroups by produceState(emptyList<TripGroup>(), clusters, homeSpot) {
        value = withContext(Dispatchers.Default) {
            val all = clusters.orEmpty().flatMap { it.visits }
            TimelineTrips.group(all, homeSpot ?: TimelineTrips.home(all))
        }
    }
    val packLocalities by produceState(emptyMap<String, String?>(), clusters, tripGroups) {
        value = withContext(Dispatchers.IO) {
            val spots = clusters.orEmpty().map { it.center } + tripGroups.map { it.anchor }
            spots.associate { at -> "${at.lat},${at.lng}" to runCatching { addrStore.localityNear(at) }.getOrNull() }
        }
    }
    val localityOf: (LatLng) -> String? = remember(packLocalities) { { at: LatLng -> packLocalities["${at.lat},${at.lng}"] } }
    val load by produceState<DayLoad?>(null, day, refresh, visitCounts) {
        value = withContext(Dispatchers.IO) {
            val synced = db.syncDay(store, day)
            val pts = store.points(day)
            val saved = savedCurrent.value
            val recent = recentsCurrent.value
            val near = packsNearState.value
            val matched = synced.visits.map { v ->
                val copy = matchCopy(v, pts, saved, recent, near, visitCounts)
                if ((copy.placeRef to copy.label) != (v.placeRef to v.label)) {
                    db.setVisitMatch(v.id, copy.placeRef, copy.label)
                    copy
                } else v
            }
            val paths = synced.trips.associate { t ->
                t.id to pts.filter { it.t in t.startMs..t.endMs }.map { it.location }
            }
            // The stay in progress shows on today's view before the phone leaves it (an open visit
            // "Arrived at ..."), as Google's timeline does; fixes too few for a stored visit make a row of their own.
            var shown = matched
            var openId: String? = null
            if (day == LocalDate.now()) {
                val nowMs = System.currentTimeMillis()
                val hint = runCatching { TimelineState.stay(appCtx) }.getOrNull()?.let { StayHint(it.tMs, it.lat, it.lng) }
                val dayStart = day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                val stay = OpenStay.current(pts, matched, nowMs, hint, dayStart)
                if (stay != null) {
                    openId = stay.visitId
                    if (openId == null) {
                        val synth = StoredVisit(
                            id = OPEN_PREFIX + stay.arrivedMs, day = day.toString(), startMs = stay.arrivedMs, endMs = nowMs,
                            lat = stay.lat, lng = stay.lng, placeRef = null, label = null, labelOverride = null,
                            startOverride = null, endOverride = null, deleted = false,
                        )
                        shown = matched + matchCopy(synth, pts, saved, recent, near, visitCounts)
                        openId = synth.id
                    }
                }
            }
            val addresses = shown.takeLast(40).mapNotNull { v ->
                visitAddress(v, saved, recent, poiStore, addrStore)?.let { v.id to it }
            }.toMap()
            DayLoad(pts, shown, synced.trips, paths, openId, addresses)
        }
    }
    var focusId by remember(day) { mutableStateOf<String?>(null) }
    var focusTick by remember(day) { mutableStateOf(0) } // a repeat tap on the same row moves the map again
    var confirmDay by remember { mutableStateOf(false) }
    var confirmAll by remember { mutableStateOf(false) }
    var confirmVisit by remember { mutableStateOf<StoredVisit?>(null) }
    var confirmTrip by remember { mutableStateOf<StoredTrip?>(null) }
    var showRange by remember { mutableStateOf(false) }
    var showAutoDelete by remember { mutableStateOf(false) }
    var showBackup by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    var backupPass by remember { mutableStateOf("") }
    var backupStatus by remember { mutableStateOf<String?>(null) }
    val passRef = rememberUpdatedState(backupPass)
    var autoMonths by remember { mutableStateOf(TimelineAutoDelete.months(context)) }
    var editingVisit by remember { mutableStateOf<DayRow.Visit?>(null) }
    var editingTrip by remember { mutableStateOf<DayRow.Trip?>(null) }
    val scope = rememberCoroutineScope()
    /** A confirmed remove deletes the row AND its raw points (gone, not hidden), then re-segments. */
    fun deleteVisit(v: StoredVisit) {
        confirmVisit = null
        scope.launch {
            withContext(Dispatchers.IO) { TimelineDeletes.deleteVisit(store, db, v) }
            refresh++
        }
    }
    fun deleteTrip(t: StoredTrip) {
        confirmTrip = null
        scope.launch {
            withContext(Dispatchers.IO) { TimelineDeletes.deleteTrip(store, db, t) }
            refresh++
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true) Timeline.set(context, true)
    }
    // Backup through the system file picker (no new permissions): one JSON file with the day
    // CSVs plus the rows, optionally passphrase-locked (TimelineBackup, platform AES-GCM).
    val exportBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val days = store.days()
                    val dir = File(context.filesDir, "timeline")
                    val csvs = days.associate { it.toString() to File(dir, "$it.csv").readText() }
                    val synced = days.associateWith { db.syncDay(store, it) }
                    val text = TimelineBackup.exportText(
                        synced.values.flatMap { it.visits }, synced.values.flatMap { it.trips }, csvs,
                        passphrase = passRef.value.ifBlank { null },
                    )
                    context.contentResolver.openOutputStream(uri)!!.bufferedWriter().use { it.write(text) }
                }
            }
            backupStatus = result.fold(
                { context.getString(R.string.timeline_backup_saved) },
                { context.getString(R.string.timeline_backup_failed, it.message ?: "?") },
            )
        }
    }
    val importBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: throw TimelineBackupException("This backup file is damaged.")
                    val payload = TimelineBackup.open(text, passRef.value.ifBlank { null })
                    val dir = File(context.filesDir, "timeline").apply { mkdirs() }
                    val localDays = store.days().map { it.toString() }.toSet()
                    var added = 0
                    var kept = 0
                    for ((dayKey, csv) in payload.days) {
                        val d = runCatching { LocalDate.parse(dayKey) }.getOrNull() ?: continue
                        if (dayKey in localDays) {
                            kept++
                            continue
                        }
                        File(dir, "$d.csv").writeText(csv)
                        db.syncDay(store, d)
                        applyBackupDay(db, payload, dayKey, isNew = true)
                        added++
                    }
                    for (dayKey in payload.days.keys.intersect(localDays)) applyBackupDay(db, payload, dayKey, isNew = false)
                    added to kept
                }
            }
            backupStatus = result.fold(
                { (added, kept) -> context.getString(R.string.timeline_backup_restored, added, kept) },
                { context.getString(R.string.timeline_backup_failed, it.message ?: "?") },
            )
            refresh++
        }
    }
    val focus = rememberDpadAutoFocus()
    // The days that hold fixes, plus today and the day on show, newest first: the arrows step through these.
    val stepDays = remember(days, today, day) { (days + today + day).distinct().sortedDescending() }
    val at = stepDays.indexOf(day)
    val rows = remember(load, namedPlaces) { dayRows(load, namedPlaces) }
    val pins = remember(rows, focusId) {
        rows.filterIsInstance<DayRow.Visit>().map { TimelinePin(it.visit.id, LatLng(it.visit.lat, it.visit.lng), it.visit.id == focusId) }
    }
    val lines = remember(rows, load) {
        rows.filterIsInstance<DayRow.Trip>().map { r ->
            TimelineTripLine(r.trip.id, r.trip.effectiveMode(), load?.tripPaths?.get(r.trip.id).orEmpty())
        }
    }
    val hasGeometry = pins.isNotEmpty() || lines.any { it.path.size >= 2 }
    var expandedId by remember(day) { mutableStateOf<String?>(null) }
    var showAbout by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    val dayVisits = rows.filterIsInstance<DayRow.Visit>()
    val menuActions = TimelineMenuActions(
        onAbout = { showAbout = true },
        onSettings = onOpenSettings,
        onRefresh = { refresh++ },
        onExport = if (tab == 0 && rows.isNotEmpty()) ({ showExport = true }) else null,
        onDeleteDay = if (tab == 0 && rows.isNotEmpty()) ({ confirmDay = true }) else null,
        onAutoDelete = { showAutoDelete = true },
        onDeleteRange = if (days.isNotEmpty()) ({ showRange = true }) else null,
        onDeleteAll = if (days.isNotEmpty()) ({ confirmAll = true }) else null,
    )
    // The pencil edits the expanded row, else the day's last stored visit (the stay in progress has no row to edit).
    val fabTarget: DayRow? = rows.firstOrNull { it.id == expandedId && !it.id.contains(OPEN_PREFIX) }
        ?: dayVisits.lastOrNull { !it.visit.id.startsWith(OPEN_PREFIX) }
    val dark = isAppInDarkTheme()
    val bg = if (dark) SheetPalette.Dark else SheetPalette.Light

    Surface(Modifier.fillMaxSize(), color = bg) {
        Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            TimelineHeader(
                onBackup = { backupStatus = null; showBackup = true },
                onClose = onBack, actions = menuActions, closeFocus = focus,
            )
            TimelineTabRow(tab) { tab = it }
            AnimatedVisibility(!Timeline.on.value) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(stringResource(R.string.settings_timeline_hint), style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = {
                            val asks = buildList {
                                add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION)
                                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            permission.launch(asks.toTypedArray())
                        }, modifier = Modifier.dpadHighlight(CircleShape)) { Text(stringResource(R.string.timeline_turn_on)) }
                    }
                }
            }
            val loadedClusters = clusters
            val density = LocalDensity.current.density
            // The opaque background keeps the page underneath from showing through the switch between tabs.
            AnimatedContent(
                targetState = tab,
                modifier = Modifier.weight(1f).fillMaxWidth().background(bg),
                label = "timelineTab",
            ) { t ->
            Column(Modifier.fillMaxSize()) {
            if (t != 0) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (t) {
                        1 -> TripsTab(tripGroups, localityOf = localityOf, onOpenPlace = { at, label -> onShowPlace(at, label) })
                        2 -> InsightsTab(store, db, savedRows, visitCounts, recents = recents, packsNear = packsNear, categories = packCategories, refreshTick = refresh, onSeePlaces = { tab = 3 })
                        // null = still loading: the loading state, never the "no places" note (placesLoading).
                        3 -> if (placesLoading(loadedClusters)) TimelineLoading() else PlacesTab(loadedClusters.orEmpty(), categories = packCategories, onOpenPlace = { at, label -> onShowPlace(at, label) })
                        else -> if (placesLoading(loadedClusters)) TimelineLoading() else CitiesTab(loadedClusters.orEmpty(), categories = packCategories, localityOf = localityOf, onOpenPlace = { at, label -> onShowPlace(at, label) })
                    }
                }
            }
            if (t == 0) {
                // The map pane grows and shrinks with a day that has or lacks geometry; the panel takes the rest, so it glides.
                val ctx = LocalContext.current
                var mapShown by remember { mutableStateOf(hasGeometry) }
                val mapFrac = remember { Animatable(if (hasGeometry) 1f else 0f) }
                LaunchedEffect(hasGeometry) {
                    if (hasGeometry) mapShown = true
                    mapFrac.animateTo(if (hasGeometry) 1f else 0f, tween(220))
                    if (!hasGeometry) mapShown = false
                }
                if (hasGeometry || mapShown) {
                    Box(
                        Modifier.fillMaxWidth().layout { measurable, c ->
                            val h = (c.maxHeight * TIMELINE_MAP_FRACTION * mapFrac.value).toInt()
                            val p = measurable.measure(c.copy(minHeight = h, maxHeight = h))
                            layout(p.width, h) { p.place(0, 0) }
                        },
                    ) {
                        TimelineMap(
                            pins = pins, lines = lines, focusId = focusId, focusTick = focusTick, dayKey = day.toString(),
                            modifier = Modifier.fillMaxSize(),
                        )
                        TimelineMapChip(Timeline.on.value, onOpenSettings, Modifier.align(Alignment.TopEnd).padding(12.dp))
                    }
                } else {
                    Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.CenterEnd) {
                        TimelineMapChip(Timeline.on.value, onOpenSettings)
                    }
                }
                Column(
                    Modifier.fillMaxWidth().weight(1f)
                        .background(bg, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)),
                ) {
                    if (hasGeometry) PanelHandle()
                    DateRow(
                        label = dayLabel(day, today),
                        canEarlier = at + 1 < stepDays.size,
                        canLater = at > 0,
                        onEarlier = { stepDays.getOrNull(at + 1)?.let { day = it } },
                        onLater = { stepDays.getOrNull(at - 1)?.let { day = it } },
                        onPick = { showDatePicker = true },
                    )
                    Column(Modifier.animateContentSize()) {
                        if (rows.isNotEmpty()) {
                            val trips = rows.filterIsInstance<DayRow.Trip>()
                            SummaryRow(
                                visitsText = androidx.compose.ui.res.pluralStringResource(R.plurals.timeline_visit_count, dayVisits.size, dayVisits.size),
                                driveText = if (trips.isEmpty()) null else formatDistance(trips.sumOf { it.trip.distanceM }),
                            )
                        } else HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                        if (load != null && rows.isEmpty()) item {
                            Text(stringResource(R.string.timeline_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp))
                        }
                        items(rows, key = { it.id }) { r ->
                            when (r) {
                                is DayRow.Visit -> {
                                    val synthetic = r.visit.id.startsWith(OPEN_PREFIX)
                                    val spot = LatLng(r.visit.lat, r.visit.lng)
                                    val timeLine = if (r.open) stringResource(R.string.timeline_arrived_at, clock(r.visit.effectiveStartMs()))
                                        else stringResource(R.string.timeline_left_at, clock(r.visit.effectiveEndMs()))
                                    val editLabel = stringResource(R.string.timeline_edit)
                                    val removeLabel = stringResource(R.string.timeline_remove)
                                    val seeLabel = stringResource(R.string.timeline_see_place)
                                    val actions = buildList {
                                        if (!synthetic) {
                                            add(RowAction(editLabel, Sym.Edit) { focusId = r.visit.id; editingVisit = r })
                                            add(RowAction(removeLabel, Sym.Delete) { confirmVisit = r.visit })
                                        }
                                        // The one explicit tap that may leave the phone: the place opens on the main
                                        // map through onShowPlace (pin + reverse geocode), counted in Settings >
                                        // Privacy > Requests to Google like any other lookup.
                                        add(RowAction(seeLabel, Sym.Place) { onShowPlace(spot, r.title ?: TimelineMatch.displayFallback(r.visit.lat, r.visit.lng)) })
                                    }
                                    TimelineRow(
                                        icon = if (r.title.equals(homeName, ignoreCase = true)) Sym.Home else Sym.Place,
                                        fill = VISIT_BLUE, glyph = Color.White, dot = r.title == null,
                                        title = r.title ?: stringResource(R.string.timeline_somewhere),
                                        address = r.address, line = timeLine,
                                        expanded = expandedId == r.id, actions = actions,
                                        onClick = { focusId = r.visit.id; focusTick++; expandedId = if (expandedId == r.id) null else r.id },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                                is DayRow.Trip -> {
                                    val mode = r.trip.effectiveMode()
                                    val actions = listOf(
                                        RowAction(stringResource(R.string.timeline_edit), Sym.Edit) { focusId = r.trip.id; editingTrip = r },
                                        RowAction(stringResource(R.string.timeline_remove), Sym.Delete) { confirmTrip = r.trip },
                                    )
                                    TimelineRow(
                                        icon = modeIcon(mode), fill = bg, glyph = timelineDim(), ring = timelineDim(),
                                        title = stringResource(modeLabel(mode)), address = null,
                                        line = formatDistance(r.trip.distanceM) + " · " + span(r.trip.effectiveEndMs() - r.trip.effectiveStartMs()),
                                        line2 = clock(r.trip.effectiveStartMs()) + " – " + clock(r.trip.effectiveEndMs()),
                                        expanded = expandedId == r.id, actions = actions,
                                        onClick = { focusId = r.trip.id; focusTick++; expandedId = if (expandedId == r.id) null else r.id },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                        }
                        item(key = "fab-space") { Spacer(Modifier.height(88.dp)) }
                    }
                }
            }
            }
            }
        }
        AnimatedVisibility(visible = tab == 0 && fabTarget != null, modifier = Modifier.align(Alignment.BottomEnd)) {
            if (fabTarget != null) Surface(
                onClick = {
                    focusId = fabTarget.id
                    when (fabTarget) {
                        is DayRow.Visit -> editingVisit = fabTarget
                        is DayRow.Trip -> editingTrip = fabTarget
                    }
                },
                shape = CircleShape, color = if (dark) SheetPalette.RowDark else SheetPalette.RowLight, shadowElevation = 6.dp,
                modifier = Modifier.navigationBarsPadding().padding(16.dp).size(56.dp).dpadHighlight(CircleShape),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Sym.Edit, contentDescription = stringResource(R.string.timeline_edit), tint = timelineTeal(), modifier = Modifier.size(24.dp))
                }
            }
        }
        }
    }
    if (showAbout) TimelineAboutDialog(onDismiss = { showAbout = false })
    if (showDatePicker) {
        TimelineDatePicker(day = day, today = today, onPick = { day = it }, onDismiss = { showDatePicker = false })
    }
    // Pack rows for the edit sheet's place search: POIs near the visit being renamed.
    val editPacks by produceState(emptyList<Place>(), editingVisit) {
        value = withContext(Dispatchers.IO) {
            val v = editingVisit?.visit ?: return@withContext emptyList<Place>()
            runCatching { poiStore.near(LatLng(v.lat, v.lng), TimelineMatch.PACK_RADIUS_M * 1.5) }.getOrDefault(emptyList())
        }
    }
    editingVisit?.let { ev ->
        TimelineVisitEditDialog(
            visit = ev.visit,
            currentLabel = ev.title,
            saved = savedRows,
            recents = recents,
            packs = editPacks,
            onSave = { label, pickedRef, startOv, endOv ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        db.setVisitLabel(ev.visit.id, label)
                        if (pickedRef != null) db.setVisitPlaceRef(ev.visit.id, pickedRef)
                        db.setVisitTime(ev.visit.id, startOv, endOv)
                    }
                    editingVisit = null
                    refresh++
                }
            },
            onRemove = { editingVisit = null; confirmVisit = ev.visit },
            onDismiss = { editingVisit = null },
        )
    }
    editingTrip?.let { et ->
        TimelineTripEditDialog(
            trip = et.trip,
            onSave = { mode, startOv, endOv ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        db.setTripMode(et.trip.id, mode)
                        db.setTripTime(et.trip.id, startOv, endOv)
                    }
                    editingTrip = null
                    refresh++
                }
            },
            onRemove = { editingTrip = null; confirmTrip = et.trip },
            onDismiss = { editingTrip = null },
        )
    }
    if (confirmDay) {
        val label = dayLabel(day, today)
        VelaDialog(
            onDismissRequest = { confirmDay = false },
            title = stringResource(R.string.timeline_delete_day),
            confirmText = stringResource(R.string.timeline_delete),
            onConfirm = {
                confirmDay = false
                scope.launch {
                    withContext(Dispatchers.IO) { TimelineDeletes.deleteDay(store, db, day) }
                    refresh++
                }
            },
            dismissText = stringResource(R.string.list_cancel),
            onDismiss = { confirmDay = false },
        ) { Text(label) }
    }
    if (confirmAll) VelaDialog(
        onDismissRequest = { confirmAll = false },
        title = stringResource(R.string.timeline_delete_all),
        confirmText = stringResource(R.string.timeline_delete),
        onConfirm = {
            confirmAll = false
            scope.launch {
                withContext(Dispatchers.IO) { TimelineDeletes.deleteAll(store, db) }
                day = today
                refresh++
            }
        },
        dismissText = stringResource(R.string.list_cancel),
        onDismiss = { confirmAll = false },
    ) { Text(stringResource(R.string.timeline_delete_all_text)) }
    confirmVisit?.let { v ->
        VelaDialog(
            onDismissRequest = { confirmVisit = null },
            title = stringResource(R.string.timeline_delete_visit),
            confirmText = stringResource(R.string.timeline_delete),
            onConfirm = { deleteVisit(v) },
            dismissText = stringResource(R.string.list_cancel),
            onDismiss = { confirmVisit = null },
        ) { Text(stringResource(R.string.timeline_delete_visit_text)) }
    }
    confirmTrip?.let { t ->
        VelaDialog(
            onDismissRequest = { confirmTrip = null },
            title = stringResource(R.string.timeline_delete_trip),
            confirmText = stringResource(R.string.timeline_delete),
            onConfirm = { deleteTrip(t) },
            dismissText = stringResource(R.string.list_cancel),
            onDismiss = { confirmTrip = null },
        ) { Text(stringResource(R.string.timeline_delete_trip_text)) }
    }
    if (showRange) {
        TimelineRangeDialog(
            start = days.minOrNull() ?: day,
            end = day,
            onConfirm = { s, e ->
                showRange = false
                scope.launch {
                    withContext(Dispatchers.IO) { TimelineDeletes.deleteRange(store, db, s, e) }
                    refresh++
                }
            },
            onDismiss = { showRange = false },
        )
    }
    if (showBackup) {
        TimelineBackupDialog(
            pass = backupPass,
            onPass = { backupPass = it },
            status = backupStatus,
            onSave = { exportBackup.launch("vela-timeline-backup.json") },
            onLoad = { importBackup.launch(arrayOf("application/json")) },
            onDismiss = { showBackup = false },
        )
    }
    if (showExport) {
        TimelineExportDialog(
            onGpx = {
                showExport = false
                val dir = File(context.cacheDir, "export").apply { mkdirs() }
                val f = File(dir, "vela-timeline-$day.gpx")
                runCatching {
                    f.writeText(TimelineGpx.of(load?.points.orEmpty(), "Vela timeline $day"))
                    context.startActivity(app.vela.diag.shareFileIntent(context, f, "application/gpx+xml", "Vela timeline $day", "", context.getString(R.string.timeline_export)))
                }
            },
            onGeoJson = {
                showExport = false
                val dir = File(context.cacheDir, "export").apply { mkdirs() }
                val f = File(dir, "vela-timeline-$day.geojson")
                runCatching {
                    f.writeText(TimelineGeoJson.of(load?.points.orEmpty(), load?.visits.orEmpty(), load?.trips.orEmpty(), "Vela timeline $day"))
                    context.startActivity(app.vela.diag.shareFileIntent(context, f, "application/geo+json", "Vela timeline $day", "", context.getString(R.string.timeline_export_geojson)))
                }
            },
            onDismiss = { showExport = false },
        )
    }
    if (showAutoDelete) {
        TimelineAutoDeleteDialog(
            current = autoMonths,
            onPick = { m ->
                TimelineAutoDelete.setMonths(context, m)
                autoMonths = m
                showAutoDelete = false
                scope.launch {
                    withContext(Dispatchers.IO) { TimelineAutoDelete.pruneNow(store, db, LocalDate.now(), m) }
                    refresh++
                }
            },
            onDismiss = { showAutoDelete = false },
        )
    }
}

/** One day's visible rows plus the fixes behind the export and the per-trip paths for the map. */
private data class DayLoad(
    val points: List<TimelinePoint>,
    val visits: List<StoredVisit>,
    val trips: List<StoredTrip>,
    val tripPaths: Map<String, List<LatLng>>,
    /** The visit still in progress (today only), shown as "Arrived at ...". */
    val openId: String? = null,
    /** Visit id to the address line under its name. */
    val addresses: Map<String, String> = emptyMap(),
)

private sealed interface DayRow {
    val id: String
    val startMs: Long
    data class Visit(val visit: StoredVisit, val title: String?, val open: Boolean = false, val address: String? = null) : DayRow {
        override val id: String get() = visit.id
        override val startMs: Long get() = visit.effectiveStartMs()
    }
    data class Trip(val trip: StoredTrip) : DayRow {
        override val id: String get() = trip.id
        override val startMs: Long get() = trip.effectiveStartMs()
    }
}

/**
 * Names one visit from places already on the phone (same sources as the day view),
 * returning the matched copy. Callers decide whether to write it back: the day view
 * persists it, the tabs loader only clusters it.
 */
private fun matchCopy(
    v: StoredVisit,
    pts: List<TimelinePoint>,
    saved: List<SavedPlace>,
    recents: List<SavedPlace> = emptyList(),
    packsNear: ((LatLng, Double) -> List<Place>)? = null,
    visitCounts: Map<String, Int>,
): StoredVisit {
    val dwell = v.endMs - v.startMs
    val inRange = pts.filter { it.t in v.startMs..v.endMs }
    val acc = inRange.mapNotNull { it.acc.takeIf { a -> !a.isNaN() } }.average()
        .let { if (it.isNaN()) Double.NaN else it }
    val at = LatLng(v.lat, v.lng)
    val packs = packsNear?.invoke(at, TimelineMatch.matchRadius(TimelineMatch.PACK_RADIUS_M, dwell, acc)).orEmpty()
    val m = TimelineMatch.match(at, dwell, acc, saved = saved, recents = recents, packs = packs, visitCounts = visitCounts)
    return v.copy(placeRef = m?.placeRef, label = m?.label)
}

/**
 * The address under a visit's name, from places already on the phone only: the saved or recent
 * place it matched, else the downloaded pack POI it matched, else the offline address data near it.
 */
private fun visitAddress(
    v: StoredVisit,
    saved: List<SavedPlace>,
    recents: List<SavedPlace>,
    poiStore: app.vela.core.data.OfflinePoiStore,
    addrStore: app.vela.core.data.OfflineAddressStore,
): String? {
    val ref = v.placeRef
    if (ref != null) {
        (saved + recents).firstOrNull { it.id == ref }?.address?.takeIf { it.isNotBlank() }?.let { return it }
        runCatching { poiStore.near(LatLng(v.lat, v.lng), 150.0) }.getOrDefault(emptyList())
            .firstOrNull { it.id == ref }?.address?.takeIf { it.isNotBlank() }?.let { return it }
    }
    return runCatching { addrStore.reverseGeocode(LatLng(v.lat, v.lng)) }.getOrNull()?.takeIf { it.isNotBlank() }
}

/**
 * Visits and trips oldest first. A visit shows the rename, else the detected offline name, else a
 * saved place within [NAME_RADIUS_M] as before, else a null title the rows resolve to Somewhere.
 */private fun dayRows(load: DayLoad?, namedPlaces: List<Pair<String, LatLng>>): List<DayRow> {
    if (load == null) return emptyList()
    val visits = load.visits.map { v ->
        val title = v.effectiveLabel()
            ?: namedPlaces.filter { it.second.distanceTo(LatLng(v.lat, v.lng)) <= NAME_RADIUS_M }
                .minByOrNull { it.second.distanceTo(LatLng(v.lat, v.lng)) }?.first
        DayRow.Visit(v, title, open = v.id == load.openId, address = load.addresses[v.id])
    }
    return (visits + load.trips.map { DayRow.Trip(it) }).sortedBy { it.startMs }
}

/** Id prefix of the stay in progress that has no stored visit yet (nothing to edit or remove). */
private const val OPEN_PREFIX = "open:"

/** A saved place this close to a visit names it. */
private const val NAME_RADIUS_M = 120.0

/** Reference timeline blue for named visits, measured #4187E9 on the Home row. */
private val VISIT_BLUE = Color(0xFF4187E9)

@Composable
private fun dayLabel(day: LocalDate, today: LocalDate): String = when (day) {
    today -> stringResource(R.string.you_today)
    today.minusDays(1) -> stringResource(R.string.you_yesterday)
    else -> java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d, yyyy").format(day)
}

private fun clock(ms: Long): String {
    val t = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime()
    val fmt = if (app.vela.ui.Clock24.on.value) java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        else java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT)
    return t.format(fmt)
}

private fun span(ms: Long): String {
    val m = (ms / 60_000L).coerceAtLeast(1)
    return if (m < 60) "$m min" else if (m % 60 == 0L) "${m / 60} hr" else "${m / 60} hr ${m % 60} min"
}

private fun modeIcon(m: TimelineSegment.Mode) = when (m) {
    TimelineSegment.Mode.WALKING -> Sym.DirectionsWalk
    TimelineSegment.Mode.CYCLING -> Sym.DirectionsBike
    TimelineSegment.Mode.DRIVING -> Sym.DirectionsCar
    TimelineSegment.Mode.TRANSIT -> Sym.DirectionsBus
    TimelineSegment.Mode.MOVING -> Sym.Timeline
}

private fun modeLabel(m: TimelineSegment.Mode) = when (m) {
    TimelineSegment.Mode.WALKING -> R.string.timeline_walking
    TimelineSegment.Mode.CYCLING -> R.string.timeline_cycling
    TimelineSegment.Mode.DRIVING -> R.string.timeline_driving
    TimelineSegment.Mode.TRANSIT -> R.string.timeline_transit
    TimelineSegment.Mode.MOVING -> R.string.timeline_moving
}

/**
 * Applies one backup day's rows after its CSV is in place: fills override columns the local
 * row leaves empty, never adds a row ([db.visit]/[db.trip] missing means hard-deleted, and
 * it stays that way) and never clears a local delete; only days the import just added take
 * the backup's deleted flags. Same rules as [TimelineBackup.mergeVisits]/[mergeTrips].
 */
private fun applyBackupDay(db: TimelineDb, payload: BackupPayload, dayKey: String, isNew: Boolean) {
    for (b in payload.visits.filter { it.day == dayKey }) {
        val cur = db.visit(b.id) ?: continue
        val backupLabel = b.labelOverride
        val backupPlace = b.placeRef
        val backupName = b.label
        val backupStart = b.startOverride
        val backupEnd = b.endOverride
        if (cur.labelOverride == null && backupLabel != null) db.setVisitLabel(b.id, backupLabel)
        if ((cur.placeRef == null || cur.label == null) && (backupPlace != null || backupName != null)) {
            db.setVisitMatch(b.id, backupPlace ?: cur.placeRef, backupName ?: cur.label)
        }
        if (cur.startOverride == null && cur.endOverride == null && (backupStart != null || backupEnd != null)) {
            db.setVisitTime(b.id, backupStart, backupEnd)
        }
        if (isNew && b.deleted && !cur.deleted) db.setVisitDeleted(b.id, true)
    }
    for (b in payload.trips.filter { it.day == dayKey }) {
        val cur = db.trip(b.id) ?: continue
        val backupMode = b.modeOverride
        val backupStart = b.startOverride
        val backupEnd = b.endOverride
        if (cur.modeOverride == null && backupMode != null) {
            runCatching { TimelineSegment.Mode.valueOf(backupMode) }.getOrNull()?.let { db.setTripMode(b.id, it) }
        }
        if (cur.startOverride == null && cur.endOverride == null && (backupStart != null || backupEnd != null)) {
            db.setTripTime(b.id, backupStart, backupEnd)
        }
        if (isNew && b.deleted && !cur.deleted) db.setTripDeleted(b.id, true)
    }
}

/** Export choice for one day: GPX 1.1 (the track only) or GeoJSON (track plus visits and trips). */
@Composable
private fun TimelineExportDialog(
    onGpx: () -> Unit,
    onGeoJson: () -> Unit,
    onDismiss: () -> Unit,
) {
    VelaDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.timeline_export_title),
        confirmText = stringResource(R.string.timeline_export),
        onConfirm = onGpx,
        dismissText = stringResource(R.string.list_cancel),
        onDismiss = onDismiss,
    ) {
        Column {
            OutlinedButton(onClick = onGeoJson, modifier = Modifier.fillMaxWidth().dpadHighlight(CircleShape)) {
                Text(stringResource(R.string.timeline_export_geojson))
            }
        }
    }
}

/** Reference-parity backup screen: save the timeline to a file you keep, restore it from one. */
@Composable
private fun TimelineBackupDialog(
    pass: String,
    onPass: (String) -> Unit,
    status: String?,
    onSave: () -> Unit,
    onLoad: () -> Unit,
    onDismiss: () -> Unit,
) {
    VelaDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.timeline_backup),
        confirmText = stringResource(R.string.timeline_backup_save),
        onConfirm = onSave,
        dismissText = stringResource(R.string.list_cancel),
        onDismiss = onDismiss,
    ) {
        Column {
            Text(stringResource(R.string.timeline_backup_text))
            OutlinedTextField(
                value = pass, onValueChange = onPass,
                label = { Text(stringResource(R.string.timeline_backup_passphrase)) },
                singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            OutlinedButton(onClick = onLoad, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).dpadHighlight(CircleShape)) {
                Text(stringResource(R.string.timeline_backup_load))
            }
            if (status != null) Text(status, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

/** The map pane's share of the day view's height when the day has geometry. */
private const val TIMELINE_MAP_FRACTION = 0.42f
