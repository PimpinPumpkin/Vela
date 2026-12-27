package app.vela.ui.settings.sections

import app.vela.ui.icons.Sym

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vela.R
import app.vela.offline.OfflineMaps
import app.vela.ui.map.MapViewModel
import app.vela.ui.settings.GroupDivider
import app.vela.ui.settings.Hint
import app.vela.ui.settings.PageIntro
import app.vela.ui.settings.SettingsGroup
import app.vela.ui.settings.SettingsScaffold
import app.vela.ui.settings.SubHead
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.focus.onFocusChanged
import app.vela.ui.settings.SelectableRow
import app.vela.ui.settings.ToggleRow
import app.vela.ui.dpadFieldEscape // D-pad-only operation (docs/dpad.md)
import app.vela.ui.dpadHighlight
import app.vela.ui.dpadClickable
import app.vela.ui.rememberDpadFocusKeeper // focus handoff for swap-in controls (docs/dpad.md)
import app.vela.ui.DpadFocusHandoff
import app.vela.ui.dpadFocusKept
import org.maplibre.android.offline.OfflineRegion

/**
 * Offline sub-screen: map-area tile downloads and the routing-region picker. The old page kept this
 * whole section collapsed by default so its long region list didn't bury the sections below; as its
 * own page that concern is gone, so the body renders directly.
 *
 * [onCloseSettings] closes ALL of Settings back to the map (not just this page) - the download
 * buttons use it so the user sees the on-map progress card.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun OfflineSettingsScreen(vm: MapViewModel, onBack: () -> Unit, onCloseSettings: () -> Unit, onOpenVoice: () -> Unit = {}) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    SettingsScaffold(stringResource(R.string.settings_offline), onBack) { topRow ->
        Spacer(Modifier.height(4.dp))
        PageIntro(stringResource(R.string.settings_offline_hint))
        var regions by remember { mutableStateOf<List<OfflineRegion>>(emptyList()) }
        LaunchedEffect(Unit) { OfflineMaps.list(context) { regions = it } }
        // -1 = not loaded yet; used only to decide the "saved areas predate offline addresses" nudge below.
        var offlineAddrCount by remember { mutableStateOf(-1) }
        LaunchedEffect(Unit) { vm.offlineAddressCount { offlineAddrCount = it } }
        SettingsGroup(title = stringResource(R.string.settings_offline_map_area)) {
        FilledTonalButton(
            // The top focusable control: Back routes its DOWN here, UP from here goes back to Back.
            modifier = topRow.padding(start = 16.dp, top = 4.dp).dpadHighlight(androidx.compose.foundation.shape.CircleShape),
            onClick = {
                // Google's shape (issue #609): back to the map with a frame over it; pan and pinch
                // choose the area, the card under it shows the size and downloads.
                vm.startAreaPick()
                onCloseSettings()
            },
            enabled = vm.hasViewport(),
        ) { Text(stringResource(R.string.settings_offline_download_viewport)) }
        Hint(stringResource(R.string.settings_offline_download_viewport_hint))
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_offline_places_with_downloads),
            checked = app.vela.ui.MapPoiPrefs.placesWithDownloads.value,
            onCheckedChange = { app.vela.ui.MapPoiPrefs.setPlacesWithDownloads(context, it) },
            hint = stringResource(R.string.settings_offline_places_with_downloads_hint),
        )
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_offline_route_strip),
            checked = app.vela.offline.OfflineMaps.routeStrip.value,
            onCheckedChange = { app.vela.offline.OfflineMaps.setRouteStrip(context, it) },
            hint = stringResource(R.string.settings_offline_route_strip_hint),
        )
        GroupDivider()
        // What a rebaked region does on its own (RegionUpdates): on an automatic setting a published
        // patch applies once a day, and a file with no patch downloads whole, on the setting's networks.
        Text(
            stringResource(R.string.settings_region_updates),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp),
        )
        listOf(
            app.vela.ui.RegionUpdates.Mode.OFF to R.string.settings_region_updates_off,
            app.vela.ui.RegionUpdates.Mode.WIFI to R.string.settings_region_updates_wifi,
            app.vela.ui.RegionUpdates.Mode.MOBILE to R.string.settings_region_updates_mobile,
        ).forEach { (m, label) ->
            SelectableRow(
                label = stringResource(label),
                selected = app.vela.ui.RegionUpdates.mode.value == m,
                onClick = { app.vela.ui.RegionUpdates.set(context, m); vm.regionUpdateSettingChanged() },
            )
        }
        // A phone's hotspot reads as metered, so "On Wi-Fi" never ran on one without this.
        if (app.vela.ui.RegionUpdates.mode.value == app.vela.ui.RegionUpdates.Mode.WIFI) {
            ToggleRow(
                label = stringResource(R.string.settings_region_updates_metered_wifi),
                checked = app.vela.ui.RegionUpdates.meteredWifi.value,
                onCheckedChange = { app.vela.ui.RegionUpdates.setMeteredWifi(context, it); vm.regionUpdateSettingChanged() },
                hint = stringResource(R.string.settings_region_updates_metered_wifi_hint),
            )
        }
        // Every region with an update in one go, the rows' Update in turn (issue #801).
        val pending = vm.regionsWithUpdates(state)
        if (pending.isNotEmpty()) {
            FilledTonalButton(
                onClick = { vm.updateAllRegions() },
                enabled = state.routingDownloadingId == null && state.poiPackDownloadingId == null && state.regionUpdatingId == null,
                modifier = Modifier.padding(start = 20.dp, top = 8.dp).dpadHighlight(androidx.compose.foundation.shape.CircleShape),
            ) { Text(stringResource(R.string.settings_update_all_regions, pending.size) + fmtUpdateMb(pending.sumOf { vm.regionUpdateMb(it, state) }).let { if (it.isEmpty()) "" else " · $it" }) }
        }
        app.vela.ui.RegionUpdates.lastResult.value?.let { Hint(it) }
        }
        // Viewed places kept on the phone for offline opens (details, reviews, photos).
        SettingsGroup(title = stringResource(R.string.settings_offline_cached_places)) {
        ToggleRow(
            label = stringResource(R.string.settings_offline_cached_places),
            checked = app.vela.ui.OfflinePlaces.on.value,
            onCheckedChange = { app.vela.ui.OfflinePlaces.set(context, it) },
            hint = stringResource(R.string.settings_offline_cached_places_hint),
        )
        GroupDivider()
        // Sizes are read and the folders cleared off the main thread: up to 400 places and
        // 150 MB of panoramas.
        var placeCacheTick by remember { mutableStateOf(0) }
        CacheRow(
            tick = placeCacheTick,
            dir = remember { java.io.File(context.filesDir, "placecache") },
            size = app.vela.core.data.PlaceCache::dirSizeBytes,
            usedRes = R.string.settings_offline_cached_places_used,
            clearRes = R.string.settings_offline_cached_places_clear,
            clear = app.vela.core.data.PlaceCache::clear,
            onCleared = { placeCacheTick++ },
        )
        // Viewed panoramas kept for offline Street View (one equirect per pano).
        CacheRow(
            tick = placeCacheTick,
            dir = remember { java.io.File(context.filesDir, "svcache") },
            size = app.vela.core.data.StreetViewCache::dirSizeBytes,
            usedRes = R.string.settings_offline_cached_sv_used,
            clearRes = R.string.settings_offline_cached_sv_clear,
            clear = app.vela.core.data.StreetViewCache::clear,
            onCleared = { placeCacheTick++ },
        )
        }
        if (regions.isNotEmpty() && offlineAddrCount == 0) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        stringResource(R.string.settings_offline_addresses_missing),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    FilledTonalButton(
                        onClick = {
                            vm.refreshOfflineDataForSavedAreas()
                            onCloseSettings() // back to the map to watch the per-area progress
                        },
                        modifier = Modifier
                            .dpadHighlight(androidx.compose.material3.ButtonDefaults.filledTonalShape)
                            .padding(top = 8.dp),
                    ) { Text(stringResource(R.string.settings_offline_addresses_update)) }
                }
            }
        }

        // What offline data actually costs on this phone, ABOVE the catalog since 2026-09-16 (issue
        // #518: see what you have and clear the cache before scrolling a world of downloads). (Issue #214: 8 GB arrived unannounced,
        // and 533 MB of "empty" app is mostly the browsing cache with no way to clear it).
        SubHead(stringResource(R.string.settings_storage_title))
        var storageTick by remember { mutableStateOf(0) }
        val storage by produceState<MapViewModel.OfflineStorage?>(null, storageTick, state.routingInstalledIds, state.poiPackInstalledIds) {
            value = vm.offlineStorageBreakdown()
        }
        val storageScope = rememberCoroutineScope()
        SettingsGroup {
            storage?.let { st ->
                StorageRow(stringResource(R.string.settings_storage_maps), st.mapsMb)
                GroupDivider()
                StorageRow(stringResource(R.string.settings_storage_routing), st.routingMb)
                GroupDivider()
                StorageRow(stringResource(R.string.settings_storage_places), st.placesMb)
                GroupDivider()
                // Tappable: the voices and the speech models are managed on the Voice and Search
                // pages, so the row takes you to the bigger of the two (Voice).
                StorageRow(stringResource(R.string.settings_storage_voices), st.voicesMb, onClick = onOpenVoice)
            } ?: Hint(stringResource(R.string.settings_storage_measuring))
            androidx.compose.foundation.layout.Box(Modifier.padding(horizontal = 8.dp)) {
                androidx.compose.material3.TextButton(
                    onClick = { storageScope.launch { vm.clearMapCache(); storageTick++ } },
                    modifier = Modifier.dpadHighlight(androidx.compose.foundation.shape.CircleShape),
                ) { Text(stringResource(R.string.settings_clear_map_cache)) }
            }
            Hint(stringResource(R.string.settings_clear_map_cache_hint))
            GroupDivider()
            // The one button that reaches everything, including what no region row can (issue #601).
            var confirmDeleteAll by remember { mutableStateOf(false) }
            if (confirmDeleteAll) {
                app.vela.ui.VelaDialog(
                    onDismissRequest = { confirmDeleteAll = false },
                    title = stringResource(R.string.settings_delete_offline_all_title),
                    text = { Text(stringResource(R.string.settings_delete_offline_all_body, fmtMb(storage?.let { it.mapsMb + it.routingMb + it.placesMb } ?: 0))) },
                    confirmText = stringResource(R.string.settings_delete_offline_all),
                    onConfirm = { confirmDeleteAll = false; vm.deleteAllOfflineData(); storageScope.launch { kotlinx.coroutines.delay(1500); storageTick++; OfflineMaps.list(context) { regions = it } } },
                    dismissText = stringResource(R.string.settings_cancel),
                    onDismiss = { confirmDeleteAll = false },
                )
            }
            androidx.compose.foundation.layout.Box(Modifier.padding(horizontal = 8.dp)) {
                androidx.compose.material3.TextButton(
                    onClick = { confirmDeleteAll = true },
                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.dpadHighlight(androidx.compose.foundation.shape.CircleShape),
                ) { Text(stringResource(R.string.settings_delete_offline_all)) }
            }
            Hint(stringResource(R.string.settings_delete_offline_all_hint))
            // Internal storage or the SD card (issue #613). Shown only with a card present, or with
            // the card chosen and gone (so the reason downloads look missing is on screen).
            val loc = app.vela.offline.StorageLocation
            val hasCard = remember(state.storageMovePct) { loc.sdDir(context) != null }
            if (hasCard || loc.mode.value == loc.SD) {
                GroupDivider()
                SubHead(stringResource(R.string.settings_storage))
                val moving = state.storageMovePct
                if (moving != null) {
                    Hint(stringResource(R.string.settings_storage_moving, moving))
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { moving / 100f },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                    androidx.compose.foundation.layout.Box(Modifier.padding(horizontal = 8.dp)) {
                        androidx.compose.material3.TextButton(
                            onClick = { vm.cancelStorageMove() },
                            modifier = Modifier.dpadHighlight(androidx.compose.foundation.shape.CircleShape),
                        ) { Text(stringResource(R.string.settings_cancel)) }
                    }
                } else {
                    listOf(loc.INTERNAL to R.string.settings_storage_internal, loc.SD to R.string.settings_storage_sd).forEach { (key, label) ->
                        app.vela.ui.settings.SelectableRow(
                            label = stringResource(label),
                            selected = loc.mode.value == key,
                            onClick = { if (loc.mode.value != key) vm.moveOfflineStorage(key) },
                        )
                    }
                    if (loc.cardMissing(context)) Hint(stringResource(R.string.settings_storage_missing))
                    else Hint(stringResource(R.string.settings_storage_hint))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        // WHAT IS ON THE PHONE, right under the storage figures and the delete button (issue #601):
        // the saved areas and every installed region, one list, so "what do I have" is answered in
        // one place instead of being read out of a 450-row catalog.
        SubHead(stringResource(R.string.settings_downloaded_title))
        LaunchedEffect(Unit) { vm.refreshRoutingRegions() }
        val installedRegions = state.routingRegions.filter { it.id in state.routingInstalledIds }
        val loc = state.myLocation
        val primary = state.routingRegions.filter { r -> loc != null && r.covers(loc.lat, loc.lng) }
            .minByOrNull { (it.n - it.s) * (it.e - it.w) }
        SettingsGroup {
            val cellGroups = state.cellsInstalled.groupBy { it.regionId }.values.sortedBy { it.first().regionName }
            if (regions.isEmpty() && installedRegions.isEmpty() && cellGroups.isEmpty()) {
                Hint(stringResource(R.string.settings_downloaded_none))
            }
            regions.forEachIndexed { ri, r ->
                if (ri > 0) GroupDivider()
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(OfflineMaps.nameOf(r), style = MaterialTheme.typography.bodyMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
                        Text(stringResource(R.string.settings_downloaded_area), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(modifier = Modifier.dpadHighlight(androidx.compose.foundation.shape.CircleShape), onClick = { OfflineMaps.delete(r) { OfflineMaps.packDatabase(context) { OfflineMaps.list(context) { regions = it } } } }) {
                        Icon(Sym.Delete, contentDescription = stringResource(R.string.settings_offline_delete_area))
                    }
                }
            }
            installedRegions.sortedBy { it.name }.forEachIndexed { ri, region ->
                if (ri > 0 || regions.isNotEmpty()) GroupDivider()
                RegionRow(region, state, vm, primary?.id, indent = false)
            }
            // Grid cells: part of a region pulled by the area picker (SPEC 7.6), one row per region
            // with every cell's parts summed; delete takes all of that region's cells.
            cellGroups.forEachIndexed { ri, cells ->
                if (ri > 0 || regions.isNotEmpty() || installedRegions.isNotEmpty()) GroupDivider()
                val first = cells.first()
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(first.regionName.ifBlank { first.regionId }, style = MaterialTheme.typography.bodyMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
                        Text(
                            androidx.compose.ui.res.pluralStringResource(R.plurals.settings_downloaded_cells, cells.size, cells.size, fmtMb(Math.round(cells.sumOf { it.mb }).toInt())),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val newer = state.cellUpdates[first.regionId].orEmpty()
                        if (newer.isNotEmpty()) {
                            Text(
                                androidx.compose.ui.res.pluralStringResource(R.plurals.settings_cells_update_available, newer.size, newer.size),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    if (state.cellUpdates[first.regionId].orEmpty().isNotEmpty()) {
                        FilledTonalButton(
                            onClick = { vm.updateCells(first.regionId) },
                            enabled = state.routingDownloadingId == null && state.poiPackDownloadingId == null && state.regionUpdatingId == null,
                            modifier = Modifier.dpadHighlight(androidx.compose.foundation.shape.CircleShape),
                        ) { Text(stringResource(R.string.settings_update_region)) }
                    }
                    IconButton(modifier = Modifier.dpadHighlight(androidx.compose.foundation.shape.CircleShape), onClick = { vm.deleteCellRegion(first.regionId) }) {
                        Icon(Sym.Delete, contentDescription = stringResource(R.string.settings_offline_delete_cells))
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        SubHead(stringResource(R.string.settings_routing_regions))
        Hint(stringResource(R.string.settings_routing_regions_hint))
        if (state.routingRegions.isEmpty()) {
            Hint(stringResource(R.string.settings_routing_no_regions))
        } else {
            // ONE ALPHABETICAL TREE (user 2026-09-22: the old page led with an "All of <country>"
            // block whose United States entry held three territories, then a flat list of 450 rows
            // with installed and nearby ones pulled to the top). The catalog's hierarchy is in the
            // names: "Bayern (Germany)", "Alberta (Canada)", "Beijing (China)", "Alabama (state)",
            // "Puerto Rico (US)", "Northern California (California)". A parenthetical names the
            // parent; "(state)", "(US)" and a state listed in parts ([US_SPLIT_STATES]) all sit
            // under the United States. A parent is one row that expands to its pieces and
            // downloads them all in one tap; a country with no pieces is a plain row. Everything
            // sorts by name, the region you are in is marked and its parent starts open.
            val nodes = remember(state.routingRegions, state.routingInstalledIds) { regionTree(state.routingRegions, state.routingInstalledIds) }
            var routeFilter by remember { mutableStateOf("") }
            // The field sits low on the page, so the keyboard covered the rows it filters (user
            // 2026-09-22): on focus the page scrolls so the field lands at the TOP of what is left
            // above the keyboard. A rect far taller than the viewport is asked into view, and the
            // scroller aligns its top edge, which is the field.
            val filterReq = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
            val filterScope = rememberCoroutineScope()
            if (state.routingRegions.size > 8) {
                OutlinedTextField(
                    value = routeFilter,
                    onValueChange = { routeFilter = it },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).dpadFieldEscape()
                        .bringIntoViewRequester(filterReq)
                        .onFocusChanged { f ->
                            if (f.isFocused) filterScope.launch {
                                kotlinx.coroutines.delay(350) // the keyboard's own resize first
                                runCatching { filterReq.bringIntoView(androidx.compose.ui.geometry.Rect(0f, 0f, 1f, 6000f)) }
                            }
                        },
                    singleLine = true,
                    shape = androidx.compose.foundation.shape.CircleShape,
                    colors = app.vela.ui.settings.settingsFieldColors(),
                    leadingIcon = { Icon(Sym.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    trailingIcon = {
                        if (routeFilter.isNotEmpty()) {
                            IconButton(modifier = Modifier.dpadHighlight(androidx.compose.foundation.shape.CircleShape), onClick = { routeFilter = "" }) {
                                Icon(Sym.Clear, contentDescription = stringResource(R.string.settings_clear_filter))
                            }
                        }
                    },
                    placeholder = { Text(stringResource(R.string.settings_routing_filter_placeholder, state.routingRegions.size), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                )
            }
            val q = routeFilter.trim()
            val shownNodes = if (q.isBlank()) nodes else nodes.mapNotNull { n ->
                when {
                    n.title.contains(q, ignoreCase = true) -> n
                    n.pieces.size > 1 -> n.pieces.filter { it.name.contains(q, ignoreCase = true) }.takeIf { it.isNotEmpty() }?.let { n.copy(listed = it) }
                    else -> null
                }
            }
            if (shownNodes.isEmpty()) {
                Hint(stringResource(R.string.settings_routing_no_match, q))
            }
            val expanded = remember { mutableStateMapOf<String, Boolean>() }
            // THE CATALOG IS A LAZY LIST (user 2026-09-22, "so laggy when I go to offline maps").
            // The page is a plain scrolling Column, and composing and measuring every catalog row
            // at once cost a 430 ms frame on a Pixel 4a release build (Perfetto: 232 ms of measure,
            // 110 ms of recompose); revealing rows a chunk per frame was no better, because a
            // Column re-measures everything on every chunk. A LazyColumn cannot have unbounded
            // height inside a scroller, so the catalog gets the height of the screen and scrolls
            // inside the page once the page has scrolled to it; only the visible rows exist.
            // Parents and their open pieces are flattened into one keyed item list.
            val rows = remember(shownNodes, expanded.toMap(), q, primary?.id) {
                val out = ArrayList<CatalogRow>()
                for (node in shownNodes) {
                    val open = expanded[node.title] ?: (q.isNotBlank() || node.pieces.any { it.id == primary?.id })
                    out += CatalogRow(node, null, open)
                    if (node.parent && open) node.listed.forEach { out += CatalogRow(node, it, open) }
                }
                out
            }
            val catalogHeight = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp - 160).coerceAtLeast(320).dp
            SettingsGroup {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().height(catalogHeight)) {
                    itemsIndexed(rows, key = { _, r -> r.key }) { ri, row ->
                        if (ri > 0) GroupDivider()
                        val node = row.node
                        when {
                            row.piece != null -> RegionRow(row.piece, state, vm, primary?.id, indent = true)
                            !node.parent -> RegionRow(node.pieces[0], state, vm, primary?.id, indent = false)
                            node.whole != null -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                // The country's own file carries the row; the chevron opens its pieces.
                                IconButton(onClick = { expanded[node.title] = !row.open }, modifier = Modifier.dpadHighlight(androidx.compose.foundation.shape.CircleShape)) {
                                    Icon(if (row.open) Sym.ExpandLess else Sym.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {
                                    RegionRow(node.whole, state, vm, primary?.id, indent = false, subtitleSuffix = stringResource(R.string.settings_region_whole_or_pieces, node.pieces.size))
                                }
                            }
                            else -> ParentRow(node, state, vm, open = row.open, onToggle = { expanded[node.title] = !row.open })
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** One row of the lazy catalog: a node's own row ([piece] null) or one of its open pieces. */
internal data class CatalogRow(val node: RegionNode, val piece: app.vela.offline.RoutingRegion?, val open: Boolean) {
    val key: String get() = piece?.id ?: "node:" + node.title
}

/** A catalog entry: one region, or a parent with its pieces ("Germany" over the Laender). [whole]
 *  is the country's own single file when the catalog has both ("Australia" beside its states). */
internal data class RegionNode(
    val title: String,
    val pieces: List<app.vela.offline.RoutingRegion>,
    val whole: app.vela.offline.RoutingRegion? = null,
    /** The pieces the filter left to LIST; the summary and Download all still speak for [pieces]. */
    val listed: List<app.vela.offline.RoutingRegion> = pieces,
) {
    /** A parent stays a parent when the filter leaves it one piece ("Pennsylvania" under United States). */
    val parent: Boolean get() = whole != null || pieces.size > 1 || (pieces.size == 1 && pieces[0].name != title)
}

/** US states the catalog lists in parts ("Northern California (California)", "North Texas
 *  (Texas)"): their parts sit under the United States with the other states. A state missing here
 *  shows as a parent of its own beside the countries. */
internal val US_SPLIT_STATES = setOf("california", "texas")

/** The catalog as parents and leaves, by the names' trailing parentheticals, sorted by title.
 *  [installed]: region ids on the phone. A state the catalog lists in parts keeps its whole-state
 *  row only where that file is installed, so it can still be updated and deleted there; everyone
 *  else is offered the parts alone. */
internal fun regionTree(all: List<app.vela.offline.RoutingRegion>, installed: Set<String> = emptySet()): List<RegionNode> {
    val paren = Regex("""\s*\(([^()]+)\)\s*$""")
    fun parentOf(r: app.vela.offline.RoutingRegion) = paren.find(r.name)?.groupValues?.get(1)?.trim()
    val inParts = all.mapNotNull { parentOf(it)?.lowercase() }.filter { it in US_SPLIT_STATES }.toSet()
    val byParent = LinkedHashMap<String, MutableList<app.vela.offline.RoutingRegion>>()
    val leaves = ArrayList<app.vela.offline.RoutingRegion>()
    for (r in all) {
        val p = parentOf(r)
        if (p.equals("state", true) && r.id !in installed && pieceName(r).lowercase() in inParts) continue
        val parent = when {
            p == null -> null
            p.equals("state", true) || p.equals("US", true) || p.lowercase() in US_SPLIT_STATES -> "United States"
            else -> p
        }
        if (parent == null) leaves += r else byParent.getOrPut(parent) { ArrayList() } += r
    }
    val nodes = ArrayList<RegionNode>()
    val absorbed = HashSet<String>()
    for ((parent, rs) in byParent) {
        if (rs.size >= 2) {
            // A leaf named exactly like the parent is the country's own whole file: one row, not two.
            val whole = leaves.firstOrNull { it.name.equals(parent, ignoreCase = true) }
            if (whole != null) absorbed += whole.id
            nodes += RegionNode(parent, rs.sortedBy { it.name }, whole)
        } else leaves += rs
    }
    leaves.filter { it.id !in absorbed }.forEach { nodes += RegionNode(it.name, listOf(it)) }
    return nodes.sortedBy { it.title.lowercase() }
}

/** A piece's own name under its parent: "Bayern (Germany)" reads "Bayern" in the tree. */
private fun pieceName(r: app.vela.offline.RoutingRegion): String = r.name.replace(Regex("""\s*\([^()]+\)\s*$"""), "")

@Composable
private fun ParentRow(
    node: RegionNode,
    state: app.vela.ui.map.MapUiState,
    vm: MapViewModel,
    open: Boolean,
    onToggle: () -> Unit,
) {
    val pieces = node.pieces
    val missing = pieces.filter { it.id !in state.routingInstalledIds }
    val batchActive = state.regionQueueTotal > 0 && pieces.any { it.id == state.routingDownloadingId }
    // A shared parent pack counts once for the whole group, not once per piece.
    val sharedPacks = pieces.mapNotNull { p -> vm.autoPackFor(p)?.takeIf { it.id != p.id } }.distinctBy { it.id }
    val totalMb = pieces.sumOf { p -> regionInstalledMb(p, vm.autoPackFor(p)?.takeIf { it.id == p.id }, state.regionExtrasMb[p.id] ?: 0) } +
        sharedPacks.sumOf { packInstalledMb(it) }
    Row(
        Modifier.fillMaxWidth()
            .dpadHighlight(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
            .dpadClickable(onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.Icon(
            if (open) Sym.ExpandLess else Sym.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 8.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(node.title, style = MaterialTheme.typography.bodyMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
            Text(
                when {
                    batchActive -> stringResource(R.string.settings_region_group_downloading, state.regionQueueTotal - state.regionQueueLeft, state.regionQueueTotal)
                    missing.isEmpty() -> stringResource(R.string.settings_region_group_installed, pieces.size)
                    missing.size < pieces.size -> stringResource(R.string.settings_region_group_partial, pieces.size - missing.size, pieces.size, fmtMb(totalMb))
                    else -> stringResource(R.string.settings_region_group_size, pieces.size, fmtMb(totalMb))
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when {
            batchActive -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                androidx.compose.material3.TextButton(
                    onClick = { vm.cancelRegionDownload() },
                    modifier = Modifier.dpadHighlight(androidx.compose.foundation.shape.CircleShape),
                ) { Text(stringResource(R.string.settings_cancel)) }
            }
            missing.isNotEmpty() -> FilledTonalButton(
                onClick = { vm.downloadRoutingGraphs(pieces) },
                enabled = state.routingDownloadingId == null,
                modifier = Modifier.dpadHighlight(androidx.compose.foundation.shape.CircleShape),
            ) { Text(stringResource(R.string.settings_region_group_download)) }
        }
    }
}

/** One region with its download / progress / update / delete control. */
@Composable
private fun RegionRow(
    region: app.vela.offline.RoutingRegion,
    state: app.vela.ui.map.MapUiState,
    vm: MapViewModel,
    primaryId: String?,
    indent: Boolean,
    subtitleSuffix: String? = null,
) {
    val installed = region.id in state.routingInstalledIds
    val downloading = state.routingDownloadingId == region.id
    // The region's own place pack, or its parent's for a piece of a split country or state.
    val pack = vm.packFor(region)
    val packDownloading = pack != null && state.poiPackDownloadingId == pack.id
    val updating = state.regionUpdatingId == region.id && !downloading && !packDownloading
    val packInstalled = pack != null && pack.id in state.poiPackInstalledIds
    // What a download of this region brings, for the size shown before it is installed.
    val packRegion = vm.autoPackFor(region)
    var asking by remember { mutableStateOf(false) }
    if (asking) app.vela.ui.VelaDialog(
        onDismissRequest = { asking = false },
        title = stringResource(R.string.settings_region_confirm_title, region.name),
        confirmText = stringResource(R.string.settings_download),
        onConfirm = { asking = false; vm.downloadRoutingGraph(region) },
        dismissText = stringResource(R.string.settings_cancel),
        onDismiss = { asking = false },
    ) { Text(stringResource(R.string.settings_region_confirm_body, region.name, fmtMb(regionInstalledMb(region, packRegion, state.regionExtrasMb[region.id] ?: 0)))) }
    // A newer bake of the pack, the places, the map or the routing file: one Update.
    // (A fresher pack is updated in place: a row-level delta when the manifest has one.)
    val updateAvailable = (installed && packInstalled && pack != null &&
        pack.rev > (state.poiPackInstalledRevs[pack.id] ?: 0)) ||
        state.regionUpdates.containsKey(region.id)
    val here = region.id == primaryId
    val regionDates by vm.regionDates.collectAsStateWithLifecycle()
    Row(
        Modifier.fillMaxWidth().padding(start = if (indent) 40.dp else if (subtitleSuffix != null) 0.dp else 16.dp, end = 16.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(if (indent) pieceName(region) else region.name, style = MaterialTheme.typography.bodyMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
            Text(
                (if (subtitleSuffix != null) "$subtitleSuffix · " else "") + when {
                    downloading -> stringResource(R.string.settings_routing_downloading, state.routingDownloadPct)
                    (packDownloading || updating) && state.updateStage == 1 -> stringResource(R.string.settings_routing_applying)
                    (packDownloading || updating) && state.updateStage == 2 -> stringResource(R.string.settings_routing_full, if (packDownloading) state.poiPackDownloadPct else state.regionFilePct)
                    packDownloading -> stringResource(R.string.settings_routing_places_downloading, state.poiPackDownloadPct)
                    updating -> stringResource(R.string.settings_routing_updating, state.regionFilePct)
                    updateAvailable -> stringResource(R.string.settings_routing_update_available) +
                        updateSize(vm.regionUpdateMb(region, state)) + updatedOn(regionDates[region.id] ?: 0)
                    installed && packInstalled -> stringResource(R.string.settings_routing_installed_places) + updatedOn(regionDates[region.id] ?: 0)
                    installed -> stringResource(R.string.settings_routing_installed) + updatedOn(regionDates[region.id] ?: 0)
                    here -> stringResource(R.string.settings_routing_size_installed_here, fmtMb(regionInstalledMb(region, packRegion, state.regionExtrasMb[region.id] ?: 0)))
                    else -> stringResource(R.string.settings_routing_size_installed, fmtMb(regionInstalledMb(region, packRegion, state.regionExtrasMb[region.id] ?: 0)))
                },
                style = MaterialTheme.typography.bodySmall,
                color = if ((here && !installed && !downloading) || updateAvailable) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // A piece of a split country or state shares its parent's pack: say whose, and how big,
            // before "Get places" (Germany's is 1.9 GB and does not come with a piece by itself).
            if (installed && !packInstalled && pack != null && app.vela.offline.RegionPacks.isShared(region, pack)) {
                Text(
                    stringResource(R.string.settings_places_shared_pack, pack.name.substringBefore(" (").trim(), fmtMb(packInstalledMb(pack))),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // D-pad: same swap-in control as the voice rows (Download -> spinner ->
        // Get places/Delete) - the keeper re-places focus on the new variant so
        // the highlight doesn't teleport to the top of the page (user report).
        val keeper = rememberDpadFocusKeeper()
        when {
            downloading || packDownloading || updating -> Row(verticalAlignment = Alignment.CenterVertically) {
                DpadFocusHandoff(keeper)
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                androidx.compose.material3.TextButton(
                    onClick = { vm.cancelRegionDownload() },
                    modifier = Modifier.dpadFocusKept(keeper).dpadHighlight(androidx.compose.foundation.shape.CircleShape),
                ) { Text(stringResource(R.string.settings_cancel)) }
            }
            updateAvailable -> Row(verticalAlignment = Alignment.CenterVertically) {
                DpadFocusHandoff(keeper)
                FilledTonalButton(
                    onClick = { vm.updateRegion(region) },
                    enabled = state.routingDownloadingId == null && state.poiPackDownloadingId == null && state.regionUpdatingId == null,
                    modifier = Modifier.dpadFocusKept(keeper),
                ) { Text(stringResource(R.string.settings_update_region)) }
                IconButton(onClick = { vm.deleteRoutingGraph(region.id) }) {
                    Icon(Sym.Delete, contentDescription = stringResource(R.string.settings_routing_remove))
                }
            }
            // Installed before place packs existed (or its pack was skipped): offer just
            // the pack, so offline search covers the region without a graph re-download.
            installed && !packInstalled && pack != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                DpadFocusHandoff(keeper)
                FilledTonalButton(
                    onClick = { vm.downloadPoiPackFor(region) },
                    enabled = state.routingDownloadingId == null && state.poiPackDownloadingId == null,
                    modifier = Modifier.dpadFocusKept(keeper),
                ) { Text(stringResource(R.string.settings_get_places)) }
                IconButton(onClick = { vm.deleteRoutingGraph(region.id) }) {
                    Icon(Sym.Delete, contentDescription = stringResource(R.string.settings_routing_remove))
                }
            }
            installed -> {
                DpadFocusHandoff(keeper)
                IconButton(onClick = { vm.deleteRoutingGraph(region.id) }, modifier = Modifier.dpadFocusKept(keeper)) {
                    Icon(Sym.Delete, contentDescription = stringResource(R.string.settings_routing_remove))
                }
            }
            else -> {
                DpadFocusHandoff(keeper)
                FilledTonalButton(
                    // A state is hundreds of megabytes: ask first, with the size.
                    onClick = { asking = true },
                    enabled = state.routingDownloadingId == null,
                    modifier = Modifier.dpadFocusKept(keeper),
                ) { Text(stringResource(R.string.settings_download)) }
            }
        }
        LaunchedEffect(downloading, packDownloading, updateAvailable, installed, packInstalled) { keeper.retarget() }
    }
}

/** One "label ..... size" line in the storage group. */
@Composable
private fun StorageRow(label: String, mb: Int, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.dpadHighlight(androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).dpadClickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(fmtMb(mb), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onClick != null) {
            androidx.compose.material3.Icon(
                Sym.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The size a region really lands at: manifest installedMb when the bake published it, else the
 *  download size for an obf (it installs as-is) and ~2.35x the zip for a pack (the state pack measured
 *  143 -> 335 MB). The obf, its place pack and [extraMb] (the places archive and offline map the
 *  same download pulls, MapUiState.regionExtrasMb) install together, so the shown number is their SUM. */
internal fun regionInstalledMb(graph: app.vela.offline.RoutingRegion, pack: app.vela.offline.RoutingRegion?, extraMb: Int = 0): Int {
    val g = if (graph.installedMb > 0) graph.installedMb else graph.sizeMb
    return g + (pack?.let(::packInstalledMb) ?: 0) + extraMb
}

/** A place pack's size once unpacked (the manifest's zip size times the usual ratio when the
 *  manifest does not say). */
internal fun packInstalledMb(pack: app.vela.offline.RoutingRegion): Int =
    if (pack.installedMb > 0) pack.installedMb else (pack.sizeMb * 2.35).toInt()

/**
 * One kept-for-offline folder: how much it holds, and its Clear button. The two sit side by side
 * when they fit. When they do not (a long label, a large font) the button drops to its own line:
 * in one Row the label took the width and the size text wrapped a syllable to a line, ten lines
 * tall (issue #698, in German).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CacheRow(
    tick: Int,
    dir: java.io.File,
    size: (java.io.File) -> Long,
    usedRes: Int,
    clearRes: Int,
    clear: (java.io.File) -> Unit,
    onCleared: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val bytes by produceState(-1L, tick, dir) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { size(dir) }
    }
    val sizeText = when {
        bytes < 0 -> "…"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> fmtMb((bytes / 1048576).toInt())
    }
    androidx.compose.foundation.layout.FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
    ) {
        Text(
            stringResource(usedRes, sizeText),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterVertically).padding(end = 12.dp),
        )
        FilledTonalButton(
            onClick = {
                scope.launch {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { clear(dir) }
                    onCleared()
                }
            },
            modifier = Modifier.align(Alignment.CenterVertically).dpadHighlight(androidx.compose.foundation.shape.CircleShape),
        ) { Text(stringResource(clearRes)) }
    }
}

internal fun fmtMb(mb: Int): String =
    if (mb >= 1024) String.format(java.util.Locale.getDefault(), "%.1f GB", mb / 1024f) else "$mb MB"

/** "4 MB", what an Update downloads, so a patch reads as small next to the region's own size;
 *  empty when the size is unknown. */
internal fun fmtUpdateMb(mb: Double): String = when {
    mb <= 0.0 -> ""
    mb < 1.0 -> String.format(java.util.Locale.getDefault(), "%.1f MB", maxOf(mb, 0.1))
    else -> fmtMb(kotlin.math.ceil(mb).toInt())
}

private fun updateSize(mb: Double): String = fmtUpdateMb(mb).let { if (it.isEmpty()) "" else " ($it)" }

/** " · updated Sep 30, 2026" from a region's newest bake date, yyyymmdd
 *  ([app.vela.offline.RegionBakeDate]), or nothing for a value that is not a date. */
@Composable
private fun updatedOn(rev: Int): String {
    if (rev < 20000101 || rev > 29991231) return ""
    val date = runCatching {
        java.time.LocalDate.of(rev / 10000, rev / 100 % 100, rev % 100)
            .format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM))
    }.getOrNull() ?: return ""
    return " · " + stringResource(R.string.settings_region_updated_on, date)
}

