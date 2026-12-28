package app.vela.ui.camera

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.data.camera.CameraAgency
import app.vela.core.data.camera.CameraBrowseModel
import app.vela.core.data.camera.CameraBrowseSort
import app.vela.core.data.camera.CameraCategories
import app.vela.core.data.camera.CameraCategoryChip
import app.vela.core.data.camera.CameraDistance
import app.vela.core.data.camera.CameraPlace
import app.vela.core.data.camera.CameraPlaceIndex
import app.vela.core.data.camera.CameraSearch
import app.vela.core.data.camera.TrafficCamera
import app.vela.core.data.camera.TrafficCameraDataset
import app.vela.core.model.LatLng
import app.vela.ui.SheetPalette
import app.vela.ui.TrafficCamerasLayer
import app.vela.ui.dpadFieldEscape
import app.vela.ui.dpadHighlight
import app.vela.ui.formatDistance
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined
import app.vela.ui.map.CameraChipIcons
import app.vela.ui.map.TrafficCamerasShown
import app.vela.ui.map.mapButtonColor
import app.vela.ui.map.mapButtonInk
import app.vela.ui.map.mapButtonRing
import app.vela.ui.map.mapButtonShape
import app.vela.ui.theme.isAppInDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.util.Locale

/** Whether the browse list is open, and the places it lists (SPEC 4.9c). */
internal object CameraBrowse {
    val open = mutableStateOf(false)

    /** The kind of view the map's pins are narrowed to while the list is open; null shows every pin. */
    val pinCategory = mutableStateOf<String?>(null)

    @Volatile private var index: CameraPlaceIndex? = null

    fun openSheet() {
        TrafficCamerasShown.opened.value = null
        open.value = true
    }

    /** The places that ship with the app, read once, without the cameras that do not play in this country; null when they do not read. */
    suspend fun index(context: Context): CameraPlaceIndex? = withContext(Dispatchers.IO) {
        val all = index ?: runCatching { context.applicationContext.assets.open("cameras/camera_places.bin").use { CameraPlaceIndex.parse(it) } }.getOrNull()?.also { index = it }
        all?.offered { CameraHome.plays(context, it) }
    }

    /** The camera list, once the layer has read it. */
    suspend fun awaitList(): TrafficCameraDataset = snapshotFlow { TrafficCamerasShown.all.value }.filterNotNull().first()
}

private const val CITY_LEVEL = 't'
private const val CAMERA_ZOOM = 15.0

/** A search waits for the typing to pause this long before it goes through the list. */
private const val SEARCH_DEBOUNCE_MS = 150L

/** The browse list and the camera wall, over the map while the layer is on. [here] is the user's position, [goTo] moves the map to a place at a zoom, above a sheet of a height in px. */
@Composable
internal fun CameraBrowseHost(here: () -> LatLng?, center: () -> LatLng?, goTo: (Double, Double, Double, Float) -> Unit) {
    CameraMonitorHost()
    if (CameraBrowse.open.value) OverActivity { CameraBrowseSheet(here, center, goTo) { CameraBrowse.open.value = false } }
}

/** The round button that opens the browse list, over the parking button. A [BoxScope] child of the map's corner, there while the layer is on. */
@Composable
internal fun BoxScope.CameraListButton(darkTheme: Boolean, bottom: Dp) {
    if (!TrafficCamerasLayer.on.value || TrafficCamerasShown.opened.value != null || CameraBrowse.open.value) return
    Surface(
        shape = mapButtonShape,
        color = mapButtonColor(darkTheme),
        contentColor = mapButtonInk(darkTheme, accent = null),
        border = mapButtonRing(darkTheme),
        shadowElevation = 6.dp,
        modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 20.dp, bottom = bottom).dpadHighlight(mapButtonShape),
    ) {
        IconButton(onClick = CameraBrowse::openSheet, modifier = Modifier.size(48.dp)) {
            Icon(CameraChipIcons.Street, contentDescription = stringResource(R.string.camera_browse_title), modifier = Modifier.size(28.dp))
        }
    }
}

@Composable
private fun CameraBrowseSheet(here: () -> LatLng?, center: () -> LatLng?, goTo: (Double, Double, Double, Float) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val dark = isAppInDarkTheme()
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    // 0 the pinned cameras, 1 live video only, 2 everything
    var tab by remember { mutableIntStateOf(2) }
    val path = remember { mutableStateListOf<String>() }
    var query by remember { mutableStateOf("") }
    var liveOnlyChip by remember { mutableStateOf(false) }
    var sort by remember { mutableStateOf(CameraBrowseSort.COUNT) }
    var settled by remember { mutableFloatStateOf(0f) }
    val index by produceState<CameraPlaceIndex?>(null) { CameraBrowse.awaitList(); value = CameraBrowse.index(ctx) }
    var chip by remember { mutableStateOf(CameraCategoryChip.ALL) }
    // A chip is shown when the list holds a camera of its kind.
    val counts by produceState<Map<String, Int>>(emptyMap()) {
        val ds = CameraBrowse.awaitList()
        value = withContext(Dispatchers.Default) { CameraCategories.counts(ds) }
    }
    // Distances run from the user's position when there is one, else from the middle of the map when the list opened; its first line says which.
    val origin = remember {
        here()?.let { Origin(it.lat, it.lng, true) } ?: center()?.let { Origin(it.lat, it.lng, false) } ?: Origin(0.0, 0.0, false)
    }
    LaunchedEffect(tab, chip) { CameraBrowse.pinCategory.value = if (tab == 0) null else chip.key }
    DisposableEffect(Unit) { onDispose { CameraBrowse.pinCategory.value = null } }
    val liveOnly = tab == 1 || liveOnlyChip
    val place = index?.place(path.lastOrNull().orEmpty())

    fun openCamera(cam: TrafficCamera) {
        onClose()
        TrafficCamerasShown.opened.value = cam
        goTo(cam.lat, cam.lng, CAMERA_ZOOM, 0f)
    }
    fun flyTo(p: CameraPlace, sheet: Float) = goTo(p.lat, p.lng, p.zoom.toDouble(), sheet)
    fun up(close: () -> Unit) { if (path.isNotEmpty()) { path.removeAt(path.size - 1); query = "" } else close() }

    CameraSheetBase(
        dark,
        stops = { h, _, top, _ -> listOf(h * CAMERA_SHEET_HALF, h - top - CAMERA_SHEET_GAP_DP) },
        onSettled = { settled = it },
        onClosed = onClose,
        onBack = { up(it) },
        maxWidthDp = 720f,
        header = { close ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { up(close) }, modifier = Modifier.dpadHighlight(RoundedCornerShape(24.dp))) {
                    if (path.isEmpty()) Icon(Sym.Close, contentDescription = stringResource(R.string.place_close), tint = ink)
                    else Icon(Sym.ArrowBack, contentDescription = stringResource(R.string.camera_browse_back), tint = ink)
                }
                Text(
                    place?.name ?: stringResource(R.string.camera_browse_title),
                    fontSize = 20.sp, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
            }
            // ONE row: All, Live video, the categories that hold a camera, Pinned. One selection; the row keeps it in view.
            val chips = buildList<BrowseChip> {
                fun pick(t: Int, c: CameraCategoryChip) { tab = t; chip = c; path.clear(); query = "" }
                add(BrowseChip(R.string.camera_browse_cat_all, null, tab == 2 && chip == CameraCategoryChip.ALL) { pick(2, CameraCategoryChip.ALL) })
                add(BrowseChip(R.string.camera_browse_tab_live, CameraChipIcons.Live, tab == 1) { pick(1, CameraCategoryChip.ALL) })
                for (c in CameraCategoryChip.entries) {
                    if (c.key == null || (counts[c.key] ?: 0) == 0) continue
                    add(BrowseChip(chipLabel(c), chipIcon(c), tab == 2 && chip == c) { pick(2, c) })
                }
                add(BrowseChip(R.string.camera_browse_tab_pinned, SymOutlined.PushPin, tab == 0) { pick(0, CameraCategoryChip.ALL) })
            }
            val rowState = rememberLazyListState()
            val selected = chips.indexOfFirst { it.selected }
            LaunchedEffect(selected) { if (selected >= 0) rowState.animateScrollToItem(selected) }
            LazyRow(state = rowState, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(chips, key = { _, c -> c.label }) { _, c -> TabChip(c) }
            }
        },
    ) { scrolling ->
        Column(scrolling.imePadding()) {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                label = { Text(stringResource(R.string.camera_browse_search)) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).dpadFieldEscape(),
            )
            if (tab == 0) {
                PinnedList(ink, dim, query, onMonitor = onClose) { openCamera(it) }
            } else if (chip.worldwide) {
                // The search stays inside the chip's category.
                if (query.isBlank()) DistanceList(chip, origin, ink, dim, { openCamera(it) }) { ds -> CameraCategories.nearest(ds, chip.key.orEmpty(), origin.lat, origin.lng, CameraHome.filter(ctx, ds)) }
                else DistanceList(chip.key.orEmpty() + query.trim(), origin, ink, dim, { openCamera(it) }, SEARCH_DEBOUNCE_MS) { ds -> CameraSearch.search(ds, query, origin.lat, origin.lng, category = chip.key, offered = CameraHome.filter(ctx, ds)) }
            } else {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (tab == 2) {
                        FilterChip(
                            selected = liveOnlyChip, onClick = { liveOnlyChip = !liveOnlyChip },
                            label = { Text(stringResource(R.string.camera_browse_live_only)) },
                        )
                    }
                    FilterChip(
                        selected = sort == CameraBrowseSort.LIVE_FIRST,
                        onClick = { sort = if (sort == CameraBrowseSort.LIVE_FIRST) CameraBrowseSort.COUNT else CameraBrowseSort.LIVE_FIRST },
                        label = { Text(stringResource(R.string.camera_browse_sort_live)) },
                    )
                    if (path.isEmpty()) {
                        AssistChip(
                            onClick = {
                                scope.launch {
                                    val cam = surprise(index)
                                    if (cam != null) openCamera(cam)
                                }
                            },
                            label = { Text(stringResource(R.string.camera_browse_surprise)) },
                        )
                    }
                }
                val idx = index
                if (query.isNotBlank()) {
                    // A search covers the whole list (name, source, country, category), nearest first; not just this level's places.
                    DistanceList(query.trim(), origin, ink, dim, { openCamera(it) }, SEARCH_DEBOUNCE_MS) { ds -> CameraSearch.search(ds, query, origin.lat, origin.lng, category = if (chip == CameraCategoryChip.TRAFFIC) "traffic" else null, offered = CameraHome.filter(ctx, ds)) }
                } else if (idx == null) {
                    Text(stringResource(R.string.camera_browse_loading), color = dim, modifier = Modifier.padding(20.dp))
                } else if (place != null && place.level == CITY_LEVEL) {
                    CityCameras(place, liveOnly, query, ink, dim, onShowOnMap = { flyTo(place, 0f); onClose() }, onOpen = { openCamera(it) })
                } else {
                    PlaceList(
                        idx, place, liveOnly, query, sort, ink, dim,
                        onShowOnMap = { if (place != null) { flyTo(place, 0f); onClose() } },
                        onPick = { p ->
                            if (p.level == CITY_LEVEL) flyTo(p, settled)
                            path.add(p.id); query = ""
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun TabChip(c: BrowseChip) {
    FilterChip(
        selected = c.selected, onClick = c.onClick,
        // The icon sits in the label so it takes the label's ink, selected or not; 18 dp and a 6 dp gap.
        label = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (c.icon != null) { Icon(c.icon, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }
                Text(stringResource(c.label))
            }
        },
        modifier = Modifier.dpadHighlight(RoundedCornerShape(8.dp)),
    )
}

/** One chip of the browse row: its label, its glyph (null for All), whether it is the selection and what it does. */
private class BrowseChip(val label: Int, val icon: ImageVector?, val selected: Boolean, val onClick: () -> Unit)

/** The glyph a category chip shares with its map pin. */
private fun chipIcon(c: CameraCategoryChip): ImageVector? = when (c) {
    CameraCategoryChip.ALL -> null
    CameraCategoryChip.TRAFFIC -> CameraChipIcons.Street
    CameraCategoryChip.CITY -> CameraChipIcons.City
    CameraCategoryChip.BEACH -> CameraChipIcons.Wave
    CameraCategoryChip.AIRPORT -> CameraChipIcons.Plane
    CameraCategoryChip.RAIL -> CameraChipIcons.Train
    CameraCategoryChip.OTHER -> CameraChipIcons.Lens
}

/** Where a worldwide list measures from: [fromUser] is true for the user's own position, false for the map center. */
private class Origin(val lat: Double, val lng: Double, val fromUser: Boolean)

private fun chipLabel(c: CameraCategoryChip): Int = when (c) {
    CameraCategoryChip.ALL -> R.string.camera_browse_cat_all
    CameraCategoryChip.TRAFFIC -> R.string.camera_browse_cat_traffic
    CameraCategoryChip.CITY -> R.string.camera_browse_cat_city
    CameraCategoryChip.BEACH -> R.string.camera_browse_cat_beach
    CameraCategoryChip.AIRPORT -> R.string.camera_browse_cat_airport
    CameraCategoryChip.RAIL -> R.string.camera_browse_cat_rail
    CameraCategoryChip.OTHER -> R.string.camera_browse_cat_other
}

/** A list of cameras nearest the [origin] first (a category, or a search), rebuilt off the main thread when [key] changes after [debounceMs]. */
@Composable
private fun DistanceList(
    key: Any,
    origin: Origin,
    ink: Color,
    dim: Color,
    onOpen: (TrafficCamera) -> Unit,
    debounceMs: Long = 0L,
    load: (TrafficCameraDataset) -> List<CameraDistance>,
) {
    val rows by produceState<List<CameraDistance>?>(null, key) {
        value = null
        if (debounceMs > 0) delay(debounceMs)
        val ds = CameraBrowse.awaitList()
        value = withContext(Dispatchers.Default) { load(ds) }
    }
    val all = rows
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "origin") {
            Text(
                stringResource(if (origin.fromUser) R.string.camera_browse_near_you else R.string.camera_browse_near_map),
                fontSize = 13.sp, color = dim, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp),
            )
        }
        if (all == null) {
            item(key = "loading") { Text(stringResource(R.string.camera_browse_loading), color = dim, modifier = Modifier.animateItem().padding(20.dp)) }
        } else {
            if (all.isEmpty()) item(key = "empty") { Text(stringResource(R.string.camera_browse_empty), color = dim, modifier = Modifier.animateItem().padding(20.dp)) }
            items(all, key = { it.camera.index }) { r -> DistanceRow(r, ink, dim, Modifier.animateItem()) { onOpen(r.camera) } }
        }
    }
}

@Composable
private fun DistanceRow(r: CameraDistance, ink: Color, dim: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = r.camera
    val detail = stringResource(R.string.camera_browse_away, formatDistance(r.km * 1000.0), remember(c.country) { countryName(c.country) })
    Row(
        modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(c.name.ifBlank { c.source }, fontSize = 16.sp, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(detail, fontSize = 13.sp, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The country's name in the app's language from its two-letter code; the code itself when Java does not know it. */
private fun countryName(cc: String): String =
    if (cc.length != 2) cc else Locale("", cc).getDisplayCountry(Locale.getDefault()).ifBlank { cc }

@Composable
private fun PinnedList(ink: Color, dim: Color, query: String, onMonitor: () -> Unit, onOpen: (TrafficCamera) -> Unit) {
    val pinned = CameraBrowseModel.filterByName(PinnedCameras.list.value, query)
    if (pinned.isEmpty()) {
        Text(stringResource(R.string.camera_browse_no_pinned), color = dim, modifier = Modifier.padding(20.dp))
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { CameraMonitorButton(onMonitor) }
        items(pinned, key = { it.url }) { c -> CameraRow(c, ink, dim, Modifier.animateItem()) { onOpen(c) } }
    }
}

@Composable
private fun PlaceList(
    idx: CameraPlaceIndex,
    place: CameraPlace?,
    liveOnly: Boolean,
    query: String,
    sort: CameraBrowseSort,
    ink: Color,
    dim: Color,
    onShowOnMap: () -> Unit,
    onPick: (CameraPlace) -> Unit,
) {
    val rows = remember(idx, place?.id, liveOnly, query, sort) { CameraBrowseModel.rows(idx, place?.id.orEmpty(), query, liveOnly, sort) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        if (place != null) {
            item(key = "show") { ShowOnMapRow(place.name, ink, onShowOnMap) }
        }
        if (rows.isEmpty()) {
            item(key = "empty") { Text(stringResource(R.string.camera_browse_empty), color = dim, modifier = Modifier.animateItem().padding(20.dp)) }
        }
        items(rows, key = { it.id }) { p -> PlaceRow(p, ink, dim) { onPick(p) } }
    }
}

@Composable
private fun CityCameras(
    city: CameraPlace,
    liveOnly: Boolean,
    query: String,
    ink: Color,
    dim: Color,
    onShowOnMap: () -> Unit,
    onOpen: (TrafficCamera) -> Unit,
) {
    val ctx = LocalContext.current
    val cams by produceState<List<TrafficCamera>?>(null, city.id, liveOnly) {
        value = null
        val ds = CameraBrowse.awaitList()
        value = withContext(Dispatchers.Default) { CameraBrowseModel.cityCameras(ds, city, liveOnly, CameraHome.filter(ctx, ds)) }
    }
    val all = cams
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "show") { ShowOnMapRow(city.name, ink, onShowOnMap) }
        if (all == null) {
            item(key = "loading") { Text(stringResource(R.string.camera_browse_loading), color = dim, modifier = Modifier.animateItem().padding(20.dp)) }
        } else {
            val shown = CameraBrowseModel.filterByName(all, query)
            if (shown.isEmpty()) item(key = "empty") { Text(stringResource(R.string.camera_browse_empty), color = dim, modifier = Modifier.animateItem().padding(20.dp)) }
            items(shown, key = { it.index.toString() + it.url }) { c -> CameraRow(c, ink, dim, Modifier.animateItem()) { onOpen(c) } }
        }
    }
}

@Composable
private fun ShowOnMapRow(name: String, ink: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Sym.Videocam, contentDescription = null, tint = ink, modifier = Modifier.padding(end = 16.dp))
        Text(stringResource(R.string.camera_browse_show_on_map, name), fontSize = 16.sp, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PlaceRow(p: CameraPlace, ink: Color, dim: Color, onClick: () -> Unit) {
    val nf = remember { NumberFormat.getIntegerInstance() }
    Row(
        Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(p.name, fontSize = 16.sp, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(stringResource(R.string.camera_browse_counts, nf.format(p.live), nf.format(p.still)), fontSize = 13.sp, color = dim)
        }
        Icon(Sym.ChevronRight, contentDescription = null, tint = dim)
    }
}

@Composable
private fun CameraRow(c: TrafficCamera, ink: Color, dim: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(c.name.ifBlank { c.source }, fontSize = 16.sp, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val kind = stringResource(
                when (c.motion) {
                    TrafficCamera.Motion.LIVE -> R.string.camera_browse_kind_live
                    TrafficCamera.Motion.CLIP -> R.string.camera_browse_kind_clip
                    TrafficCamera.Motion.PAGE -> R.string.camera_browse_kind_page
                    TrafficCamera.Motion.STILL -> R.string.camera_browse_kind_still
                },
            )
            val regionCc = regionCcFor(c.url)
            Text(if (regionCc != null) regionLine(regionCc) else kind + " \u00b7 " + CameraAgency.name(c.url, c.source), fontSize = 13.sp, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** One random live camera: a random city with a representative camera, decoded from the list. */
private suspend fun surprise(idx: CameraPlaceIndex?): TrafficCamera? {
    val pool = idx?.places?.filter { it.level == CITY_LEVEL && it.live > 0 && it.repCamera >= 0 } ?: return null
    if (pool.isEmpty()) return null
    val ds = CameraBrowse.awaitList()
    val pick = pool.random()
    return if (pick.repCamera < ds.size) ds.camera(pick.repCamera) else null
}
