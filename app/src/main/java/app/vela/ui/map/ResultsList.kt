package app.vela.ui.map

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.Place
import app.vela.ui.QuickCategories
import app.vela.ui.SheetPalette
import app.vela.ui.StatusText
import app.vela.ui.dpadHighlight
import app.vela.ui.formatDistance
import app.vela.ui.formatDuration
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined
import app.vela.ui.item
import app.vela.ui.place.PlaceLook
import app.vela.ui.place.PlaceType
import app.vela.ui.place.atWidth
import app.vela.ui.place.sheetDragGestures
import app.vela.ui.rememberDpadMode
import app.vela.ui.search.SheetTitleRow
import app.vela.ui.theme.isAppInDarkTheme
import java.util.Locale
import kotlinx.coroutines.launch

/** The list of a search or of an open list, as a bottom sheet (a side panel in landscape). */
@Composable
private fun SearchResults(
    results: List<Place>,
    collapsed: Boolean,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onPick: (Place) -> Unit,
    onMinimize: () -> Unit,
    onExpand: () -> Unit,
    onClose: () -> Unit,
    listName: String? = null, // set when the results ARE an open list: the sheet's title
    query: String = "", // the search text, the title of every other list
    epoch: Int = 0, // the search's number: the list's scroll is kept within one
    loading: Boolean = false, // a search with no rows yet: a spinner in a lower sheet
    offline: Boolean = false, // the rows come from the phone: plain rows, no photos and no web
    minimizeTick: Int = 0, // bumped when the user grabs the map - glide down, THEN flip collapsed
    onShownChange: (Set<String>?) -> Unit = {}, // filtered-surviving ids (null = no filter active)
    moreAvailable: Boolean = false, // a "More results" row at the end of the list (next pages of the same search)
    loadingMore: Boolean = false,
    moreBranches: Boolean = false, // the row reads "Show other locations" (a name search that landed on one place)
    mapLayers: MapLayers? = null, // an open custom map's layers, to show and hide (issue #669)
    bulk: ListBulk? = null, // an open list: its places can be selected, then removed or moved
    openNowStart: Boolean = false, // the "Open now on by default" setting asked this search with Open now (#1027)
    onMore: () -> Unit = {},
    onActionDirections: (Place) -> Unit = {},
    onActionCall: (Place) -> Unit = {},
    onActionShare: (Place) -> Unit = {},
    onActionMenu: (Place) -> Unit = {},
    onActionDepartures: (Place) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // A BOTTOM sheet, sharing the place sheet's detent grammar:
    // MINIMIZED (title and chips, = the VM's resultsCollapsed so back agrees)
    // ↔ PEEK (three quarters of the screen) ↔ EXPANDED (to the status bar).
    // Drag the handle (or the list at its top) DOWN to shrink a detent, UP to grow
    // one; tap the handle to step up. The X exits the search entirely (results + query),
    // same as backing all the way out.
    // The places picked in an open list (long press a card, or the header's select button); null
    // while not selecting. Forgotten when another list or a search takes the sheet.
    var picked by remember(listName, bulk != null) { mutableStateOf<Set<String>?>(null) }
    // The filters live in ResultFilters: a new search clears them, coming back from a place keeps them.
    ResultFilters.keepFor(listName ?: query, openNowStart)
    val screenH = LocalConfiguration.current.screenHeightDp
    // The list height is a hand-driven Animatable, the place sheet's physics: drags move it 1:1
    // with the finger, releases ride the throw's own decay to the nearest size (0 = the minimized
    // bar, peek, expanded), and the detent just stops the coast. Minimizing animates the list to
    // ZERO first and only then flips the collapsed state, so the bar swap happens invisibly.
    val resultsLandscape = LocalConfiguration.current.screenWidthDp > screenH
    // The chips are the list's first row and the list runs under the navigation bar, so it is drawn that much taller than
    // these heights: 0 is the low sheet, title and chips. Landscape has one height, the side panel under the search bar.
    val resDensity = LocalDensity.current
    val statusDp = with(resDensity) { WindowInsets.statusBars.getTop(resDensity).toDp().value }
    val navDp = with(resDensity) { WindowInsets.navigationBars.getBottom(resDensity).toDp().value }
    val expL = (screenH - (if (resultsLandscape) RESULTS_LAND_TOP_DP else statusDp + 8f) - RESULTS_CHROME_DP - navDp).coerceAtLeast(120f)
    val peekL = if (resultsLandscape) expL else (screenH * (1f - RESULTS_SHEET_TOP) - RESULTS_CHROME_DP - navDp).coerceIn(120f, expL)
    val underL = RESULTS_CHROME_DP - RESULTS_HEADER_DP + navDp
    // A search still loading stands lower than the first detent.
    val chipLabel = remember(query) { QuickCategories.all().firstOrNull { it.query == query.trim() }?.label }
    val openL = if (loading && !resultsLandscape) {
        (screenH * (1f - if (chipLabel != null) RESULTS_LOADING_TOP else RESULTS_LOADING_TOP_TYPED) - RESULTS_CHROME_DP - navDp).coerceIn(60f, peekL)
    } else peekL
    val listH = remember { Animatable(if (collapsed) 0f else if (expanded) expL else openL) }
    val resultsSettleSpec = remember { spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 350f) }
    // Dropping to the bar GLIDES on a soft spring - at the settle stiffness the pan-triggered
    // drop read as an abrupt blink. Growing keeps the quicker settle so taps
    // feel responsive.
    val resultsGlideSpec = remember { spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 140f) }
    val resultsDecay = remember { exponentialDecay<Float>(frictionMultiplier = 1.6f) }
    // expL/peekL in the keys via screenH: rotation kept the other orientation's height (same
    // stale-geometry trap the place sheet had), so re-snap on a geometry change.
    val wasLoading = remember { booleanArrayOf(loading) }
    LaunchedEffect(collapsed, expanded, screenH, loading) {
        val landed = wasLoading[0] && !loading // the rows are in: straight to the first detent
        wasLoading[0] = loading
        val target = if (collapsed) 0f else if (expanded) expL else openL
        if (listH.targetValue != target) listH.animateTo(target, if (landed) tween(if (app.vela.ui.PageTransitions.enabled.value) 50 else 0) else if (target == 0f) resultsGlideSpec else resultsSettleSpec)
    }
    // Map grabbed: glide the OPEN list down to zero and only then flip collapsed - the same
    // order the drag path uses. Flipping first unmounts the list mid-drop (the visible "pop").
    // seenTick consumes the mount-time value so a REMOUNT (returning from a place sheet) can't
    // replay a stale pan as a fresh minimize (same guard as the place sheet).
    var seenTick by remember { mutableStateOf(minimizeTick) }
    LaunchedEffect(minimizeTick) {
        if (minimizeTick == seenTick || collapsed) return@LaunchedEffect
        seenTick = minimizeTick
        listH.animateTo(0f, resultsGlideSpec)
        onMinimize()
    }
    // The list's scroll survives a visit to a place (this sheet leaves the screen while the place is up).
    val scrollKey = remember(listName, query, epoch) { (listName ?: query) to epoch }
    val listState = remember(scrollKey) { ResultsScroll.restore(scrollKey).let { (i, o) -> LazyListState(i, o) } }
    LaunchedEffect(scrollKey) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }.collect { (i, o) -> ResultsScroll.save(scrollKey, i, o) }
    }
    val minimize = rememberUpdatedState(onMinimize)
    val expand = rememberUpdatedState(onExpand)
    val isCollapsed = rememberUpdatedState(collapsed)
    val isExpanded = rememberUpdatedState(expanded)
    val setExpanded = rememberUpdatedState(onExpandedChange)
    val density = LocalDensity.current
    val sheetScope = rememberCoroutineScope()
    fun dragListBy(dyPx: Float) {
        val dyDp = with(density) { dyPx.toDp().value }
        sheetScope.launch { listH.snapTo((listH.value - dyDp).coerceIn(0f, expL)) }
    }
    fun settleList(velocityPxPerSec: Float) {
        val vDp = with(density) { velocityPxPerSec.toDp().value }
        val naturalEnd = resultsDecay.calculateTargetValue(listH.value, -vDp)
        // Flick = commit at least one detent in the flick's direction (the place sheet's
        // grammar; the pure projection made short flicks feel dead).
        val detents = listOf(0f, peekL, expL)
        val target = when {
            vDp < -app.vela.ui.place.FLING_COMMIT_DPS -> {
                val up = detents.filter { it > listH.value + 1f }
                maxOf(up.minOrNull() ?: expL, up.minByOrNull { kotlin.math.abs(it - naturalEnd) } ?: expL)
            }
            vDp > app.vela.ui.place.FLING_COMMIT_DPS -> {
                val down = detents.filter { it < listH.value - 1f }
                minOf(down.maxOrNull() ?: 0f, down.minByOrNull { kotlin.math.abs(it - naturalEnd) } ?: 0f)
            }
            else -> detents.minByOrNull { kotlin.math.abs(it - naturalEnd) } ?: peekL
        }
        sheetScope.launch {
            // States first for peek/expanded so everything keyed on them stays honest; the
            // MINIMIZED flip waits until the list has ridden down to zero (see above).
            if (target != 0f) {
                if (isCollapsed.value) expand.value()
                setExpanded.value(target == expL)
            }
            val towardTarget = (naturalEnd - listH.value) * (target - listH.value) > 0f
            if (towardTarget && kotlin.math.abs(naturalEnd - listH.value) >= kotlin.math.abs(target - listH.value)) {
                try {
                    listH.updateBounds(lowerBound = minOf(listH.value, target), upperBound = maxOf(listH.value, target))
                    listH.animateDecay(-vDp, resultsDecay)
                } finally {
                    listH.updateBounds(lowerBound = null, upperBound = null)
                }
                if (kotlin.math.abs(listH.value - target) > 0.5f) listH.animateTo(target, resultsSettleSpec)
            } else {
                listH.animateTo(target, resultsSettleSpec, initialVelocity = -vDp)
            }
            if (target == 0f && !isCollapsed.value) minimize.value()
        }
    }
    val dismissConn = remember(listState, expL) {
        object : NestedScrollConnection {
            private var draggingSheet = false
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val atTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
                if (available.y > 0f && atTop && listH.value > 0f) {
                    draggingSheet = true
                    dragListBy(available.y)
                    return available
                }
                if (available.y < 0f && listH.value < expL) {
                    draggingSheet = true
                    dragListBy(available.y)
                    return available
                }
                return Offset.Zero
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                if (draggingSheet) {
                    draggingSheet = false
                    settleList(available.y)
                    return available
                }
                return Velocity.Zero
            }
        }
    }
    val filters = ResultFilters
    val nowForHours = remember(filters.choice.openOnly, results) { java.time.LocalDateTime.now() }
    val soonMin = app.vela.ui.OpenNowDefault.soonMinutes()
    // Names that occur more than once (a chain's branches): those cards keep their address.
    val repeatedNames = remember(results) { results.groupingBy { it.name.trim().lowercase() }.eachCount().filterValues { it > 1 }.keys }
    val shown = filters.apply(results, nowForHours, soonMin)
    // A custom map's markers are not business listings: no hours, rating or price to filter by.
    val listings = !results.any { it.pinColor != null || it.pinIconUrl != null || it.mapLayer != null }
    // Tell the map which pins survived (sort doesn't change membership, so it isn't a key).
    LaunchedEffect(filters.choice, soonMin, results) { onShownChange(if (!filters.filtering) null else shown.mapTo(HashSet()) { it.id }) }
    // The panels stand over the whole screen (ResultFilterHost, in VelaRoot) and go with the list.
    androidx.compose.runtime.SideEffect { filters.results = results }
    DisposableEffect(Unit) { onDispose { filters.panel = null } }
    // Same fixed sheet gray as the place sheet, not the wallpaper-tinted Material card.
    val dark = isAppInDarkTheme()
    Box(modifier) {
    Card(
        // statusBarsPadding caps the sheet's growth below the status bar, so the handle pill
        // never slides under the clock / camera cutout when expanded.
        Modifier.statusBarsPadding().padding(top = 8.dp).coversMap().fillMaxWidth(),
        shape = RoundedCornerShape(topStart = if (resultsLandscape) 20.dp else 28.dp, topEnd = if (resultsLandscape) 20.dp else 28.dp),
        colors = CardDefaults.cardColors(containerColor = SheetPalette.bg(dark), contentColor = SheetPalette.ink(dark)),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
    ) {
        // The rows run under the navigation bar; only its side insets are kept clear.
        Column(Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))) {
            // Handle, the place sheet's exact grammar for a bottom sheet: TAP steps one
            // detent UP (minimized→peek, peek↔expanded). Drag UP grows a detent, drag
            // DOWN shrinks one (expanded→peek→minimized). No hide button; the minimized
            // bar IS the collapsed state.
            Column(
                Modifier
                    .fillMaxWidth()
                    .pointerInput(collapsed, expanded) {
                        detectTapGestures(onTap = {
                            if (collapsed) onExpand() else onExpandedChange(!expanded)
                        })
                    }
                    .pointerInput(Unit) {
                        // Same physics as the place sheet (the shared sheetDragGestures grammar).
                        sheetDragGestures(
                            dragBy = { dy ->
                                if (isCollapsed.value && dy < 0f) expand.value() // list mounts at 0 and grows with the finger
                                dragListBy(dy)
                            },
                            settle = { settleList(it) },
                        )
                    },
            ) {
                // The handle pill is a real focus stop under D-pad: OK steps the sheet up a
                // detent (the tap grammar), BACK steps it down as always - the tap/drag gestures
                // on the Column above have no key path of their own (docs/dpad.md).
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .dpadHighlight(RoundedCornerShape(6.dp))
                        .onKeyEvent { ev ->
                            if ((ev.key == Key.DirectionCenter || ev.key == Key.Enter) && ev.type == KeyEventType.KeyUp) {
                                if (collapsed) onExpand() else onExpandedChange(!expanded)
                                true
                            } else {
                                false
                            }
                        }
                        .focusable(),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(width = 40.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(if (dark) Color(0xFF5E5E5E) else Color(0xFFC7C7C7)))
                }
                val pickedNow = picked
                if (bulk != null && pickedNow != null) BulkBar(
                    selection = pickedNow,
                    all = shown.map { it.id }.toSet(),
                    bulk = bulk,
                    ink = SheetPalette.ink(dark),
                    onChange = { picked = it },
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 8.dp),
                ) else {
                    val title = if (loading) "" else listName ?: resultSheetTitle(query, chipLabel?.let { stringResource(it) })
                    SheetTitleRow(title, stringResource(R.string.mapscreen_close_results), dark, extra = {
                        // The key path to selecting (a long press on a card is the touch one).
                        if (bulk != null && shown.isNotEmpty()) {
                            app.vela.ui.place.HeaderCircleButton(
                                SymOutlined.CheckCircle, stringResource(R.string.bulk_select), tint = SheetPalette.ink(dark), bg = SheetPalette.dim(dark),
                            ) { picked = emptySet() }
                            Spacer(Modifier.width(8.dp))
                        }
                    }, onClose = onClose)
                }
            }
            // The low sheet keeps its chips and first row in view under touch. Not while keys drive the screen: focus would walk
            // into the hidden rows.
            val dpad = rememberDpadMode()
            if (!collapsed || !dpad) {
            val headerLine = PlaceLook.line(dark)
            LazyColumn(
                Modifier
                    .nestedScroll(dismissConn)
                    // The low sheet does not scroll: a drag on its chips moves the sheet, as on the handle.
                    .pointerInput(expL) {
                        sheetDragGestures(
                            dragBy = { dy ->
                                if (isCollapsed.value && dy < 0f) expand.value()
                                dragListBy(dy)
                            },
                            settle = { settleList(it) },
                        )
                    }
                    // Rows scrolled under the title: a line under it, none at the top.
                    .drawWithContent { drawContent(); if (listState.canScrollBackward) drawRect(headerLine, size = androidx.compose.ui.geometry.Size(size.width, 1.dp.toPx())) }
                    .layout { measurable, constraints ->
                        // Layout-phase read: animation frames re-layout the list, never recompose it.
                        val maxHPx = (listH.value + underL).dp.roundToPx().coerceAtLeast(0)
                        val pl = measurable.measure(constraints.copy(maxHeight = minOf(constraints.maxHeight, maxHPx)))
                        layout(pl.width, pl.height) { pl.place(0, 0) }
                    },
                state = listState,
                contentPadding = PaddingValues(bottom = navDp.dp),
                userScrollEnabled = !collapsed,
            ) {
                if (loading) item(key = "loading") {
                    Box(Modifier.fillParentMaxSize()) {
                        CircularProgressIndicator(Modifier.align(Alignment.TopCenter).padding(top = 44.dp), color = TealButtons.primary(dark))
                    }
                } else item(key = "chips") {
                    ResultFilterChips(results, listings, mapLayers, Modifier.height((RESULTS_CHROME_DP - RESULTS_HEADER_DP).dp))
                    if (offline) OfflineResultsLine(dark)
                }
                items(shown) { place ->
                    ResultPlaceCard(
                        place = place,
                        dark = dark,
                        showAddress = place.name.trim().lowercase() in repeatedNames,
                        offline = offline,
                        selected = picked?.contains(place.id),
                        onLongPress = if (bulk == null) null else { { picked = (picked ?: emptySet()) + place.id } },
                        onPick = {
                            val now = picked
                            if (now == null) onPick(place) else picked = if (place.id in now) now - place.id else now + place.id
                        },
                        onActionDirections = { onActionDirections(place) },
                        onActionCall = { onActionCall(place) },
                        onActionShare = { onActionShare(place) },
                        onActionMenu = { onActionMenu(place) },
                        onActionDepartures = { onActionDepartures(place) },
                    )
                    // A band in the color behind the sheet between cards.
                    Spacer(
                        Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .background(if (dark) Color.Black else Color(0xFFF1F3F4)),
                    )
                }
                // Next pages of the same search, on demand (the first fetch is three pages).
                if (moreAvailable) item {
                    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                        if (loadingMore) CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                        else TextButton(
                            onClick = onMore,
                            modifier = Modifier.dpadHighlight(CircleShape),
                        ) { Text(stringResource(if (moreBranches) R.string.mapscreen_other_locations else R.string.mapscreen_more_results)) }
                    }
                }
        }
            }
        }
    }
    }
}


/** The place a new search's list opens at, shares of the screen's height above it: its first detent, and while it loads (a
 *  chip's search stands lower than a typed one). */
internal const val RESULTS_SHEET_TOP = 0.2486f
private const val RESULTS_LOADING_TOP = 0.6272f
private const val RESULTS_LOADING_TOP_TYPED = 0.4963f

/** The sheet's own rows in dp: handle and title, and with the chips under them (all that is left of the low sheet). */
private const val RESULTS_HEADER_DP = 60f
internal const val RESULTS_CHROME_DP = 108f

/** The search bar over the side panel in landscape, dp. */
private const val RESULTS_LAND_TOP_DP = 76f

/** Photos in a card's strip. */
private const val RESULT_PHOTOS = 6

private val TRANSIT_KIND = Regex("""\b(transit|bus|train|subway|metro|tram|light rail|railway|ferry) (stop|station|terminal)\b""", RegexOption.IGNORE_CASE)

/**
 * One result: name, rating and kind, hours and distance, then its photos in a strip that scrolls sideways, a quoted review and
 * the buttons, which act on this place without opening it. [selected] is null outside a selection in an open list.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ResultPlaceCard(
    place: Place,
    dark: Boolean,
    showAddress: Boolean,
    offline: Boolean,
    selected: Boolean?,
    onLongPress: (() -> Unit)?,
    onPick: () -> Unit,
    onActionDirections: () -> Unit,
    onActionCall: () -> Unit,
    onActionShare: () -> Unit,
    onActionMenu: () -> Unit,
    onActionDepartures: () -> Unit,
) {
    // The search reply's one photo until the place's first photo page is here, then the page alone: it opens with the same
    // cover under another link. Both follow the photo settings, and the page also Low data (ResultPhotos).
    val photosOk = !offline && app.vela.ui.LoadPhotos.on.value && !app.vela.ui.PhotosOnTap.on.value && !app.vela.ui.GoogleFree.on.value
    LaunchedEffect(place.featureId, photosOk) { if (photosOk) ResultPhotos.want(place.featureId) }
    val more = place.featureId?.let { ResultPhotos.urls[it] }
    val gallery = remember(place.id, place.photoUrls, more, photosOk) {
        if (photosOk) (more?.takeIf { it.isNotEmpty() } ?: place.photoUrls).distinctBy { it.substringBefore('=') }.take(RESULT_PHOTOS) else emptyList()
    }
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    val line = PlaceType.body.copy(fontSize = 14.5.sp, lineHeight = 20.sp)
    Column(
        Modifier
            .fillMaxWidth()
            .then(if (selected == true) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)) else Modifier)
            .dpadHighlight(RoundedCornerShape(6.dp))
            .combinedClickable(onClick = { onPick() }, onLongClick = onLongPress),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CardLead(place, selected, offline, dim)
                    Text(place.name, style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.5.sp, lineHeight = 24.sp, fontWeight = FontWeight.Normal), color = ink)
                }
                CardFacts(place, dark, line, showAddress || gallery.isEmpty())
            }
            if (offline) {
                if (!place.phone.isNullOrBlank()) OfflineButton(Sym.Call, stringResource(R.string.place_call), dark, onActionCall)
                if (!app.vela.core.search.UnlocatedPlaces.has(place)) OfflineButton(Sym.Directions, stringResource(R.string.place_directions), dark, onActionDirections)
            }
        }
        if (gallery.isNotEmpty()) Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 7.7.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            gallery.forEach { url ->
                coil.compose.AsyncImage(
                    model = url.atWidth(400), contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.size(width = 142.dp, height = 134.dp).clip(RoundedCornerShape(16.dp)).background(dim.copy(alpha = 0.2f)),
                )
            }
        }
        if (offline) { Spacer(Modifier.height(12.dp)); return@Column }
        val quote = place.featuredReview?.trim()?.trim('"', '\u201c', '\u201d')?.takeIf { it.isNotBlank() }
        if (quote != null) Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 10.3.dp), verticalAlignment = Alignment.CenterVertically) {
            ReviewerGlyph(dark)
            Spacer(Modifier.width(8.dp))
            Text("\"$quote\"", style = line.copy(lineHeight = 17.7.sp), color = dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        // Service checks ("Dine-in", "Takeout") where no review is quoted.
        val checks = remember(place.id, place.about) { app.vela.ui.place.attributeHighlights(place.about).distinct().take(3) }
        if (checks.isNotEmpty() && quote == null) Text(
            checks.joinToString("  ·  ") { "\u2713 $it" }, style = line, color = dim,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp),
        )
        CardButtons(place, if (quote == null) 20.dp else 17.7.dp, onActionDirections, onActionCall, onActionShare, onActionMenu, onActionDepartures)
    }
}

/** What stands before a card's name: the check of a selection, a custom map's own marker, the cloud of a row from the phone. */
@Composable
private fun CardLead(place: Place, selected: Boolean?, offline: Boolean, dim: Color) {
    if (selected != null) Icon(
        if (selected) Sym.CheckCircle else SymOutlined.RadioButtonUnchecked, contentDescription = null,
        tint = if (selected) MaterialTheme.colorScheme.primary else dim, modifier = Modifier.padding(end = 10.dp).size(22.dp),
    )
    when {
        place.pinIconUrl != null -> coil.compose.AsyncImage(model = place.pinIconUrl, contentDescription = null, modifier = Modifier.padding(end = 10.dp).size(26.dp))
        place.pinColor != null -> Box(Modifier.padding(end = 10.dp).size(14.dp).background(Color(place.pinColor!!), CircleShape))
        place.id.startsWith(MapViewModel.ROUTE_ROW_ID) -> Icon(Sym.Directions, contentDescription = null, tint = dim, modifier = Modifier.padding(end = 10.dp).size(22.dp))
        offline -> Icon(Sym.CloudOff, contentDescription = null, tint = dim, modifier = Modifier.padding(end = 8.dp).size(20.dp))
    }
}

@Composable
private fun CardFacts(place: Place, dark: Boolean, line: TextStyle, address: Boolean) {
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    // "4.5 star (606) . $10-20 . Cafe": the count and the rest dim; a place with no rating starts at the price or kind.
    val rating = place.rating
    val rest = listOfNotNull(place.priceText, place.category).joinToString(" · ")
    if (rating != null || rest.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
        if (rating != null) {
            Text(String.format(Locale.US, "%.1f", rating), style = line, color = ink)
            Icon(Sym.Star, contentDescription = null, tint = Color(0xFFFFBB29), modifier = Modifier.size(18.3.dp))
        }
        val after = listOfNotNull(place.reviewCount?.takeIf { rating != null }?.let { "($it)" }, rest.takeIf { it.isNotEmpty() }).joinToString(" · ")
        if (after.isNotEmpty()) Text(after, style = line, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    // Gas stations: the live price on its own line, with a pump.
    place.fuelPrice?.let { fp ->
        Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Sym.LocalGasStation, contentDescription = null, tint = ink, modifier = Modifier.size(16.dp))
            Text(fp, style = line, color = dim, modifier = Modifier.padding(start = 5.dp))
        }
    }
    // "Open . Closes 9 PM . 0.4 mi . +3 min": the distance and the detour close the line, or stand alone.
    val where = listOfNotNull(
        place.distanceMeters?.let { formatDistance(it) },
        place.detourSeconds?.let { if (it < 30) stringResource(R.string.place_on_the_way) else "+" + formatDuration(it.toDouble()) },
    )
    val status = app.vela.ui.DemoClock.status(place)
    val words = status?.first ?: place.statusText
    if (place.permanentlyClosed) {
        Text(stringResource(R.string.mapscreen_permanently_closed), style = line, fontWeight = FontWeight.Medium, color = SheetPalette.TrafficRed)
    } else if (words != null) {
        app.vela.ui.StatusText((listOf(words) + where).joinToString(" · "), openNow = status?.second ?: place.openNow, style = line.copy(color = dim), dim = dim)
    } else if (where.isNotEmpty()) Text(where.joinToString(" · "), style = line, color = dim)
    // The street, where it tells namesakes apart: a card without photos, a chain's branches, and every gas station.
    val fuel = place.fuelPrice != null
    resultStreetLine(place.address, fuel, hasPhotoStrip = !address)?.let {
        Text(if (place.rating == null) place.address!! else it, style = line, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
    }
    // The owner's own note on a saved place.
    place.savedNote?.let { note ->
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.Top) {
            Icon(Sym.FormatQuote, contentDescription = null, tint = dim, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(note, style = line, fontStyle = FontStyle.Italic, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun CardButtons(
    place: Place, top: androidx.compose.ui.unit.Dp,
    onDirections: () -> Unit, onCall: () -> Unit, onShare: () -> Unit, onMenu: () -> Unit, onDepartures: () -> Unit,
) = Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = top, bottom = 16.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    val ctx = LocalContext.current
    // A stop leads with its departures: the place opens on its board.
    if (place.category?.let { TRANSIT_KIND.containsMatchIn(it) } == true) ResultButton(Sym.Schedule, stringResource(R.string.place_departures), onClick = onDepartures)
    // A business that hides its address has no point to give directions to.
    if (!app.vela.core.search.UnlocatedPlaces.has(place)) ResultButton(Sym.Directions, stringResource(R.string.place_directions), onClick = onDirections)
    // Menu opens the sheet on its Menu tab, only when menu photos exist.
    if (app.vela.ui.place.hasMenuPhotos(place)) ResultButton(Sym.MenuBook, stringResource(R.string.place_tab_menu), onClick = onMenu)
    if (!place.phone.isNullOrBlank()) ResultButton(Sym.Call, stringResource(R.string.place_call), onClick = onCall)
    place.website?.takeIf { it.isNotBlank() && !app.vela.ui.HideExternalLinks.on.value }?.let { site ->
        ResultButton(Sym.Language, stringResource(R.string.place_website)) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(site))) } }
    }
    ResultButton(Sym.Share, stringResource(R.string.place_share), onClick = onShare)
}

/** The small head in front of a quoted review. */
@Composable
private fun ReviewerGlyph(dark: Boolean) {
    val disc = if (dark) Color(0xFF1E2E31) else Color(0xFFD5E3E5)
    val ink = if (dark) Color(0xFF41818D) else Color(0xFF4C8E97)
    Box(
        Modifier.size(18.dp).clip(CircleShape).drawBehind {
            val w = size.width
            drawRect(disc)
            drawCircle(ink, radius = w * 0.225f, center = Offset(w * 0.49f, w * 0.37f))
            drawOval(ink, topLeft = Offset(w * 0.08f, w * 0.63f), size = androidx.compose.ui.geometry.Size(w * 0.84f, w * 0.76f))
        },
    )
}

/** A card's button: 40 dp tall in the tonal pair, or the filled one ([primary]). */
@Composable
private fun ResultButton(icon: ImageVector, label: String, primary: Boolean = false, onClick: () -> Unit) {
    val dark = isAppInDarkTheme()
    val ink = if (primary) TealButtons.onPrimary(dark) else TealButtons.onTonal(dark)
    Row(
        Modifier.height(40.dp).clip(CircleShape).background(if (primary) TealButtons.primary(dark) else TealButtons.tonal(dark))
            .dpadHighlight(CircleShape).clickable(onClick = onClick).padding(start = 12.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, style = PlaceType.body.copy(fontSize = 14.7.sp), color = ink, maxLines = 1)
    }
}

/** Results from the phone alone say so under the chips. */
@Composable
private fun OfflineResultsLine(dark: Boolean) = Row(
    Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Icon(Sym.CloudOff, contentDescription = null, tint = SheetPalette.dim(dark), modifier = Modifier.size(16.dp))
    Spacer(Modifier.width(6.dp))
    Text(stringResource(R.string.results_offline), style = PlaceType.body, color = SheetPalette.dim(dark), maxLines = 2)
}

@Composable
private fun OfflineButton(icon: ImageVector, label: String, dark: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier.padding(start = 8.dp).size(48.dp).clip(shape).background(TealButtons.tonal(dark)).dpadHighlight(shape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = label, tint = TealButtons.onTonal(dark), modifier = Modifier.size(22.dp)) }
}

/** The results sheet with what the view model gives it. Split out of MapScreen, whose method is at its size limit. */
@Composable
internal fun ResultsSheet(
    state: MapUiState,
    vm: MapViewModel,
    focusManager: androidx.compose.ui.focus.FocusManager,
    context: android.content.Context,
    resultsExpanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onShownChange: (Set<String>?) -> Unit,
    minimizeTick: Int,
    onMenuAsk: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Every new search opens at the first detent. Coming back from a place keeps an expanded list expanded.
    var seen by remember { mutableStateOf(state.resultsEpoch) }
    LaunchedEffect(state.resultsEpoch) { if (seen != state.resultsEpoch) { seen = state.resultsEpoch; onExpandedChange(false) } }
    SearchResults(
        results = state.results,
        onShownChange = onShownChange,
        collapsed = state.resultsCollapsed,
        expanded = resultsExpanded,
        onExpandedChange = onExpandedChange,
        onPick = {
            focusManager.clearFocus()
            onMenuAsk(null)
            vm.selectPlace(it)
        },
        onMinimize = vm::collapseResults,
        onExpand = vm::expandResults,
        onClose = vm::clearSearch,
        listName = state.openListId?.let { id -> state.lists.firstOrNull { it.id == id }?.name },
        query = state.query,
        epoch = state.resultsEpoch,
        loading = state.resultsLoadingShown,
        offline = state.offline,
        minimizeTick = minimizeTick,
        moreAvailable = state.resultsMoreQuery != null && state.resultsMoreQuery == state.query && state.openListId == null && state.pendingImport == null,
        loadingMore = state.resultsLoadingMore,
        moreBranches = state.resultsBranches,
        mapLayers = mapLayersOf(state, vm),
        bulk = listBulkOf(state, vm),
        openNowStart = state.openNowAuto != null && state.openNowAuto == state.query.trim() && state.openListId == null && state.pendingImport == null,
        onMore = vm::loadMoreResults,
        onActionDirections = { p ->
            focusManager.clearFocus()
            vm.directionsTo(p)
        },
        onActionCall = { p ->
            p.phone?.let { ph ->
                val dialable = "tel:" + ph.filter { it.isDigit() || it == '+' }
                runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse(dialable))) }
            }
        },
        onActionShare = { p -> app.vela.ui.place.sharePlace(context, p) },
        onActionMenu = { p ->
            focusManager.clearFocus()
            onMenuAsk(p.id)
            vm.selectPlace(p)
        },
        onActionDepartures = { p ->
            focusManager.clearFocus()
            onMenuAsk(null)
            vm.selectPlace(p)
        },
        modifier = modifier,
    )
}

/** The search page for a search without a result: what to try next, by voice or on the web. */
@Composable
internal fun NoResultPage(query: String, onMic: (() -> Unit)?) {
    val dark = isAppInDarkTheme()
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 17.dp)) {
            Text(stringResource(R.string.no_results_title), style = PlaceType.title.copy(fontSize = 16.sp), color = PlaceLook.title(dark))
            Text(stringResource(R.string.no_results_body), style = PlaceType.body, color = SearchHome.ink(dark), modifier = Modifier.padding(top = 7.dp))
            Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (onMic != null) ResultButton(Sym.Mic, stringResource(R.string.no_results_speak), primary = true, onClick = onMic)
                if (!app.vela.ui.HideExternalLinks.on.value && !app.vela.ui.GoogleFree.on.value) ResultButton(Sym.OpenInNew, stringResource(R.string.no_results_web)) {
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(query)))) }
                }
            }
        }
        SearchHomeBand()
    }
}

/** The chip under the search bar. */
@Composable
internal fun UnderBarChip(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val dark = isAppInDarkTheme()
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (dark) Color(0xFF393939) else Color.White,
        contentColor = SheetPalette.ink(dark),
        shadowElevation = 3.dp,
        modifier = modifier.height(32.dp).dpadHighlight(CircleShape),
    ) { Box(Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) { Text(label, style = PlaceType.button, maxLines = 1) } }
}
