package app.vela.ui.settings.sections

import app.vela.ui.icons.Sym

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vela.R
import app.vela.ui.DpadRingBox // D-pad-only operation (docs/dpad.md)
import app.vela.ui.map.MapViewModel
import app.vela.ui.settings.GroupDivider
import app.vela.ui.settings.Hint
import app.vela.ui.settings.PageIntro
import app.vela.ui.settings.SettingsGroup
import app.vela.ui.settings.SettingsScaffold
import app.vela.ui.settings.ToggleRow
import app.vela.ui.settings.settingsAnchor
import app.vela.ui.dpadHighlight
import app.vela.ui.dpadFieldEscape
import app.vela.ui.dpadRowSibling
import app.vela.ui.VelaMenu
import app.vela.ui.item
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Diagnostics sub-screen: breadcrumb sharing, compatibility rendering, demo modes, experiments,
 * trip recording + the recorded-trip list, crash reports. [onCloseSettings] closes all of Settings back to the map
 * (trip replay plays on the map).
 */
@Composable
internal fun DiagnosticsSettingsScreen(vm: MapViewModel, onBack: () -> Unit, onCloseSettings: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE) }
    SettingsScaffold(stringResource(R.string.settings_diagnostics), onBack) { topRow ->
        Spacer(Modifier.height(4.dp))
        LaunchedEffect(Unit) { vm.refreshDiagnostics() }
        PageIntro(stringResource(R.string.settings_diagnostics_hint))
        var showDiagConsent by remember { mutableStateOf(false) }
        SettingsGroup {
        ToggleRow(
            label = stringResource(R.string.settings_share_diagnostics),
            checked = state.diagnosticsEnabled,
            onCheckedChange = { on -> if (on) showDiagConsent = true else vm.setDiagnostics(false) },
            // The top focusable control: Back routes its DOWN here, UP from here goes back to Back.
            switchModifier = topRow,
        )
        GroupDivider()
        // Issue #507: the export with the searches, destinations, links and place names gone
        // and coordinates at ~10 km, for a report the user means to post publicly. Always shown
        // (it also widens the trim on trip shares, which do not need diagnostics on).
        var redact by remember { mutableStateOf(prefs.getBoolean(app.vela.diag.DiagExporter.REDACT_PREF, false)) }
        ToggleRow(
            label = stringResource(R.string.settings_diag_redact),
            checked = redact,
            onCheckedChange = { on ->
                redact = on
                prefs.edit().putBoolean(app.vela.diag.DiagExporter.REDACT_PREF, on).apply()
            },
            hint = stringResource(R.string.settings_diag_redact_trips_hint),
        )
        if (state.diagnosticsEnabled) {
            GroupDivider()
            Spacer(Modifier.height(6.dp))
            DpadRingBox(androidx.compose.material3.ButtonDefaults.filledTonalShape, Modifier.padding(horizontal = 16.dp)) {
                FilledTonalButton(onClick = {
                    val intent = vm.diagShareIntent()
                    if (intent != null) runCatching { context.startActivity(intent) }
                    else android.widget.Toast.makeText(
                        context,
                        context.getString(R.string.settings_diag_nothing),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }) { Text(stringResource(R.string.settings_diag_export)) }
            }
        }
        }

        // Compatibility rendering moved to Settings > Performance (2026-09-22).
        Spacer(Modifier.height(4.dp))
        SettingsGroup {
        // Building-overlay debug badge + fps readout on the map (the runOvlGate probe tooling).
        ToggleRow(
            label = stringResource(R.string.settings_building_debug),
            checked = app.vela.ui.BuildingDebug.on.value,
            onCheckedChange = { app.vela.ui.BuildingDebug.set(context, it) },
            hint = stringResource(R.string.settings_building_debug_hint),
        )
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_gyro_turn),
            checked = app.vela.ui.GyroTurn.on.value,
            onCheckedChange = { app.vela.ui.GyroTurn.set(context, it) },
            hint = stringResource(R.string.settings_gyro_turn_hint),
        )
        GroupDivider()
        // Nav smoothness trace (issue #251): records the numbers behind the nav camera during a
        // REAL drive so a "map swims / puck jitters" report is diagnosable. Carries no position
        // data by design, so the export is safe to attach to a public issue.
        ToggleRow(
            label = stringResource(R.string.settings_nav_trace),
            checked = app.vela.diag.NavTrace.enabled.value,
            onCheckedChange = { app.vela.diag.NavTrace.set(context, it) },
            hint = stringResource(R.string.settings_nav_trace_hint),
        )
        if (app.vela.diag.NavTrace.enabled.value) {
            Spacer(Modifier.height(6.dp))
            DpadRingBox(androidx.compose.material3.ButtonDefaults.filledTonalShape, Modifier.padding(horizontal = 16.dp)) {
                FilledTonalButton(onClick = {
                    val intent = app.vela.diag.NavTrace.shareIntent(context)
                    if (intent != null) runCatching { context.startActivity(intent) }
                    else android.widget.Toast.makeText(
                        context,
                        context.getString(R.string.settings_nav_trace_empty),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }) { Text(stringResource(R.string.settings_nav_trace_export)) }
            }
            Spacer(Modifier.height(4.dp))
        }
        }

        // Demo modes (moved here 2026-09-17): test tools, kept apart from the settings people use
        // every day. The Google-style route picker used to sit beside them as an experiment; it is
        // the default now and lives in Settings > Navigation.
        Spacer(Modifier.height(4.dp))
        DemoModesGroup(vm)

        // Trip recording - more invasive than diagnostics (it's your exact routes),
        // so it's a separate opt-in. Records nav GPS traces for replay testing.
        LaunchedEffect(Unit) { vm.refreshTripRecording() }
        var showTripConsent by remember { mutableStateOf(false) }
        var shareTrip by remember { mutableStateOf<app.vela.replay.TripMeta?>(null) }
        // Reading the list opens every trip file (for the row's distance and duration), so it
        // never runs in composition or on the main thread.
        val scope = rememberCoroutineScope()
        var trips by remember { mutableStateOf<List<app.vela.replay.TripMeta>>(emptyList()) }
        var tripsLoaded by remember { mutableStateOf(false) }
        val reloadTrips: () -> Unit = {
            scope.launch {
                trips = withContext(Dispatchers.IO) { vm.recordedTrips() }
                tripsLoaded = true
            }
        }
        // Multi-select for export. Off until asked for: the common case is one trip, and a
        // checkbox on every row all the time would be clutter for it.
        var selecting by remember { mutableStateOf(false) }
        var batchDelete by remember { mutableStateOf<Set<String>?>(null) }
        var selected by remember { mutableStateOf(setOf<String>()) }
        var renaming by remember { mutableStateOf<app.vela.replay.TripMeta?>(null) }
        var batchShare by remember { mutableStateOf<List<app.vela.replay.TripMeta>?>(null) }
        var menuFor by remember { mutableStateOf<String?>(null) }
        // Re-read on entry so a trip recorded since the app launched shows up without
        // a restart (the list was otherwise only refreshed after a delete).
        // Keyed on the location test too: a test that stops by itself joins the list.
        LaunchedEffect(state.locationTestOn) { reloadTrips() }
        Spacer(Modifier.height(4.dp))
        SettingsGroup {
        ToggleRow(
            label = stringResource(R.string.settings_save_trips),
            checked = state.tripRecordingEnabled,
            onCheckedChange = { on -> if (on) showTripConsent = true else vm.setTripRecording(false) },
            hint = stringResource(R.string.settings_save_trips_hint),
        )
        ToggleRow(
            label = stringResource(R.string.settings_trip_auto_clear),
            checked = state.tripAutoClear,
            onCheckedChange = { on -> vm.setTripAutoClear(on); if (on) reloadTrips() },
            hint = stringResource(R.string.settings_trip_auto_clear_hint),
        )
        // Naming on save only makes sense while trips are being recorded, so it hides with that
        // switch rather than sitting there inert.
        if (state.tripRecordingEnabled) {
            ToggleRow(
                label = stringResource(R.string.settings_name_trips),
                checked = state.nameTripsOnSave,
                onCheckedChange = { vm.setNameTripsOnSave(it) },
                hint = stringResource(R.string.settings_name_trips_hint),
            )
        }
        GroupDivider()
        LocationTestRow(
            on = state.locationTestOn,
            endsAt = state.locationTestEndsAt,
            onStart = { vm.startLocationTest(it) },
            onStop = { vm.stopLocationTest() },
        )
        if (trips.isNotEmpty()) {
            GroupDivider()
            Hint(stringResource(R.string.settings_recorded_trips_hint))
            // Selection bar. Sharing several drives at once is the point of the mode, so the
            // Share action carries the count and does nothing at zero rather than opening an
            // empty chooser.
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!selecting) {
                    TextButton(
                        modifier = Modifier.dpadHighlight(),
                        onClick = { selecting = true; selected = emptySet() },
                    ) { Text(stringResource(R.string.settings_trip_select)) }
                } else {
                    TextButton(
                        modifier = Modifier.dpadHighlight(),
                        onClick = {
                            selected = if (selected.size == trips.size) emptySet() else trips.map { it.id }.toSet()
                        },
                    ) { Text(stringResource(R.string.settings_trip_select_all)) }
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        modifier = Modifier.dpadHighlight(),
                        enabled = selected.isNotEmpty(),
                        // One trim distance for the whole set, chosen in a dialog that says what
                        // comes off before the zip is built.
                        onClick = { batchShare = trips.filter { it.id in selected } },
                    ) { Text(stringResource(R.string.settings_trip_share_selected, selected.size)) }
                    TextButton(
                        modifier = Modifier.dpadHighlight(),
                        enabled = selected.isNotEmpty(),
                        // A drive cannot be recorded twice: ask first.
                        onClick = { batchDelete = selected },
                    ) { Text(stringResource(R.string.settings_trip_delete_selected, selected.size), color = if (selected.isNotEmpty()) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified) }
                    TextButton(
                        modifier = Modifier.dpadHighlight(),
                        onClick = { selecting = false; selected = emptySet() },
                    ) { Text(stringResource(R.string.settings_trip_select_done)) }
                }
            }
            trips.forEachIndexed { ti, t ->
                if (ti > 0) GroupDivider()
                val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
                Row(
                    Modifier
                        .fillMaxWidth()
                        // A long press on a trip selects it, entering the selection mode when it
                        // is off. In the mode a tap on the row toggles it, as its checkbox does.
                        // dpad-ok: the Select button above and the row's checkbox are the key path.
                        .pointerInput(t.id, selecting) {
                            detectTapGestures(
                                onLongPress = {
                                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                    if (!selecting) { selecting = true; selected = setOf(t.id) }
                                    else selected = if (t.id in selected) selected - t.id else selected + t.id
                                },
                                onTap = { if (selecting) selected = if (t.id in selected) selected - t.id else selected + t.id },
                            )
                        }
                        .padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Two single lines: when (the thing people scan by) on top, then the figures
                    // and the name. The name goes last so a long street address is what gets cut.
                    Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                        Text(
                            if (t.startedAt > 0L) tripWhen(context, t.startedAt) else t.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            tripFigures(t),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    // NB an early `return@forEachIndexed` here crashes the Compose compiler
                    // ("No mapping for symbol" during IR lowering) - a composable lambda cannot
                    // return early past later composable calls. Keep this as if/else.
                    if (selecting) {
                        // In selection mode the row IS the checkbox - tapping it toggles, which is
                        // how every list of this shape behaves.
                        Checkbox(
                            modifier = Modifier.dpadHighlight(CircleShape),
                            checked = t.id in selected,
                            onCheckedChange = { on ->
                                selected = if (on) selected + t.id else selected - t.id
                            },
                        )
                    } else {
                    // D-pad: Replay/Share/More sit side by side inside the L/R-swallowing
                    // Column, so the group drives its own LEFT/RIGHT (issue #24 pattern).
                    val tripFocus = remember(t.id) { List(3) { FocusRequester() } }
                    IconButton(
                        modifier = Modifier.dpadHighlight(CircleShape).dpadRowSibling(tripFocus, 0),
                        onClick = { vm.replayTrip(t); onCloseSettings() },
                    ) {
                        Icon(Sym.PlayArrow, contentDescription = stringResource(R.string.settings_trip_replay))
                    }
                    // Share the trace off-device - works on release builds, so a drive can be
                    // handed over for replay/debug without a dev build. Opens the trim dialog
                    // rather than sharing outright: a raw trip starts and ends at its owner's
                    // front door, and that decision should be made deliberately every time.
                    IconButton(
                        modifier = Modifier.dpadHighlight(CircleShape).dpadRowSibling(tripFocus, 1),
                        onClick = { shareTrip = t },
                    ) {
                        Icon(Sym.Share, contentDescription = stringResource(R.string.settings_trip_share))
                    }
                    Box {
                        IconButton(
                            modifier = Modifier.dpadHighlight(CircleShape).dpadRowSibling(tripFocus, 2),
                            onClick = { menuFor = t.id },
                        ) {
                            Icon(Sym.MoreVert, contentDescription = stringResource(R.string.settings_trip_more))
                        }
                        VelaMenu(expanded = menuFor == t.id, onDismissRequest = { menuFor = null }) {
                            item(stringResource(R.string.settings_trip_rename), Sym.Edit) {
                                menuFor = null
                                renaming = t
                            }
                            item(stringResource(R.string.settings_trip_delete), Sym.Delete) {
                                menuFor = null
                                vm.deleteTrip(t.id)
                                reloadTrips()
                            }
                        }
                    }
                    }
                }
            }
        } else if (state.tripRecordingEnabled && tripsLoaded) {
            Hint(stringResource(R.string.settings_no_trips_hint))
        }
        }
        renaming?.let { target ->
            // Seeded with the current name and remembered per trip, so opening the dialog on a
            // different row does not carry the previous row's text across.
            var draft by remember(target.id) { mutableStateOf(target.label) }
            app.vela.ui.VelaDialog(
                onDismissRequest = { renaming = null },
                title = stringResource(R.string.settings_trip_rename_title),
                confirmText = stringResource(R.string.settings_trip_rename),
                onConfirm = {
                    val name = draft.trim()
                    if (name.isNotEmpty()) {
                        val ok = vm.renameTrip(target.id, name)
                        // A rewrite can fail (missing file, unwritable) and the list would just
                        // redraw the old name, which reads as the button doing nothing.
                        if (!ok) android.widget.Toast.makeText(
                            context,
                            context.getString(R.string.settings_trip_rename_failed),
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                        reloadTrips()
                    }
                    renaming = null
                },
                dismissText = stringResource(android.R.string.cancel),
                onDismiss = { renaming = null },
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.settings_trip_rename_hint)) },
                    modifier = Modifier.fillMaxWidth().dpadHighlight().dpadFieldEscape(),
                )
            }
        }

        shareTrip?.let { meta -> TripShareDialog(meta, vm, context) { shareTrip = null } }
        batchShare?.let { metas -> TripBatchShareDialog(metas, vm, context, scope) { batchShare = null } }
        batchDelete?.let { ids ->
            app.vela.ui.VelaDialog(
                onDismissRequest = { batchDelete = null },
                title = stringResource(R.string.settings_trip_delete_selected, ids.size),
                confirmText = stringResource(R.string.parking_history_delete),
                dismissText = stringResource(android.R.string.cancel),
                onConfirm = {
                    ids.forEach { vm.deleteTrip(it) }
                    batchDelete = null; selected = emptySet(); selecting = false
                    reloadTrips()
                },
                onDismiss = { batchDelete = null },
            ) { Text(stringResource(R.string.settings_trip_delete_selected_body)) }
        }
        if (showTripConsent) {
            app.vela.ui.VelaDialog(
                onDismissRequest = { showTripConsent = false },
                title = stringResource(R.string.settings_trip_consent_title),
                confirmText = stringResource(R.string.settings_turn_on),
                onConfirm = { vm.setTripRecording(true); showTripConsent = false },
                dismissText = stringResource(R.string.settings_cancel),
                onDismiss = { showTripConsent = false },
                text = { Text(stringResource(R.string.settings_trip_consent_body)) },
            )
        }
        var crashReports by remember { mutableStateOf(app.vela.diag.CrashCatcher.pending(context)) }
        if (crashReports.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Hint(stringResource(R.string.settings_crash_hint))
            // Settings swallows bare LEFT/RIGHT (a no-target horizontal move would CLEAR focus),
            // so a Row of buttons needs explicit sibling wiring or only the first is ever
            // reachable - the same trap the update buttons had (issue #79, @SILB).
            val crashFocus = remember { List(2) { FocusRequester() } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                DpadRingBox(androidx.compose.material3.ButtonDefaults.filledTonalShape) {
                    FilledTonalButton(
                        modifier = Modifier.dpadRowSibling(crashFocus, 0),
                        onClick = {
                            app.vela.diag.CrashCatcher.shareIntent(context)?.let { runCatching { context.startActivity(it) } }
                        },
                    ) { Text(stringResource(R.string.settings_crash_export)) }
                }
                Spacer(Modifier.width(8.dp))
                DpadRingBox(androidx.compose.material3.ButtonDefaults.textShape) {
                    TextButton(
                        modifier = Modifier.dpadRowSibling(crashFocus, 1),
                        onClick = {
                            app.vela.diag.CrashCatcher.clear(context); crashReports = emptyList()
                        },
                    ) { Text(stringResource(R.string.settings_crash_discard)) }
                }
            }
            if (!state.diagnosticsEnabled) {
                // We caught this crash either way, but with diagnostics off there were no
                // breadcrumbs leading up to it. Offer to turn them on here, in context, instead
                // of asking everyone up front during onboarding. Routes through the same consent
                // dialog the toggle uses.
                Spacer(Modifier.height(4.dp))
                Hint(stringResource(R.string.settings_crash_diag_offer))
                DpadRingBox(androidx.compose.material3.ButtonDefaults.textShape) {
                    TextButton(onClick = { showDiagConsent = true }) {
                        Text(stringResource(R.string.settings_crash_enable_diag))
                    }
                }
            }
        }
        if (showDiagConsent) {
            app.vela.ui.VelaDialog(
                onDismissRequest = { showDiagConsent = false },
                title = stringResource(R.string.settings_diag_consent_title),
                confirmText = stringResource(R.string.settings_turn_on),
                onConfirm = { vm.setDiagnostics(true); showDiagConsent = false },
                dismissText = stringResource(R.string.settings_cancel),
                onDismiss = { showDiagConsent = false },
                text = { Text(stringResource(R.string.settings_diag_consent_body)) },
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

/**
 * The trim-before-you-share dialog for one recorded trip.
 *
 * A trip CSV is raw GPS whose first and last fixes are, almost always, exactly the places its
 * owner would least like published. This is the deliberate moment to decide that: the dialog opens
 * on a trim, the untrimmed trace is the "0 m" choice that has to be picked, and the summary says
 * what is actually being removed *before* anything leaves the device, including the first
 * surviving coordinate, which is the one thing worth eyeballing yourself.
 */
@Composable
private fun TripShareDialog(
    meta: app.vela.replay.TripMeta,
    vm: MapViewModel,
    context: android.content.Context,
    onClose: () -> Unit,
) {
    // "Redact places in exports" starts the dialog on the widest trim.
    var radius by remember { mutableStateOf(app.vela.core.replay.TripScrub.defaultRadius(vm.redactExports())) }
    val whole = radius == app.vela.core.replay.TripScrub.NO_TRIM_M
    // The scrub reads and rewrites the whole CSV, so it runs off the main thread and re-runs
    // when the radius changes, instead of inside composition. The last distance's report is
    // dropped first, so Share never sends a trim other than the one picked.
    var report by remember(meta.id) { mutableStateOf<app.vela.core.replay.TripScrub.Report?>(null) }
    var scrubbed by remember(meta.id) { mutableStateOf(false) }
    LaunchedEffect(meta.id, radius) {
        scrubbed = false
        report = null
        if (whole) return@LaunchedEffect
        report = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { vm.scrubTripForSharing(meta, radius) }
        scrubbed = true
    }
    app.vela.ui.VelaDialog(
        onDismissRequest = onClose,
        title = stringResource(R.string.settings_trip_share_title),
        confirmText = stringResource(R.string.settings_trip_share),
        onConfirm = confirm@{
            // 0 m is the full trace, with every line the trip recorded (vm.exportTripIntent).
            val intent = if (whole) vm.exportTripIntent(meta) else {
                if (!scrubbed) return@confirm // still trimming; the summary is not up yet
                report?.let { vm.shareScrubbedTripIntent(it, meta.startedAt) }
            }
            if (intent != null) runCatching { context.startActivity(intent) }
            else android.widget.Toast.makeText(
                context, context.getString(R.string.settings_trip_read_error), android.widget.Toast.LENGTH_SHORT,
            ).show()
            onClose()
        },
        dismissText = stringResource(R.string.settings_cancel),
        onDismiss = onClose,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.settings_trip_share_explain),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.settings_trip_share_radius),
                style = MaterialTheme.typography.labelLarge,
            )
            TrimRadiusPicker(radius) { radius = it }
            Spacer(Modifier.height(8.dp))
            val shown = report
            if (whole) {
                Text(
                    stringResource(R.string.settings_trip_share_whole),
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else if (!scrubbed) {
                // The summary arrives a moment after the dialog opens.
            } else if (shown == null) {
                Text(
                    stringResource(R.string.settings_trip_scrub_short),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                Text(
                    stringResource(
                        R.string.settings_trip_share_summary,
                        shown.fixesRemoved, shown.fixesAfter,
                        shown.trimmedStartM.toInt(), shown.trimmedEndM.toInt(),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(6.dp))
                Hint(stringResource(R.string.settings_trip_share_also))
                shown.firstRemaining?.let { p ->
                    Spacer(Modifier.height(6.dp))
                    Hint(
                        stringResource(
                            R.string.settings_trip_share_first,
                            String.format(java.util.Locale.US, "%.5f", p.lat),
                            String.format(java.util.Locale.US, "%.5f", p.lng),
                        ),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            // Saving keeps the full trace on this phone, in a folder the user picks through the
            // system's own save dialog: nothing leaves the phone, so nothing is trimmed. It is how
            // a trip gets onto a computer over USB without going through another app.
            val saveScope = rememberCoroutineScope()
            val saver = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/csv"),
            ) { uri ->
                if (uri == null) return@rememberLauncherForActivityResult
                saveScope.launch {
                    val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { vm.saveTripTo(meta, uri) }
                    android.widget.Toast.makeText(
                        context,
                        context.getString(if (ok) R.string.settings_trip_saved else R.string.settings_trip_read_error),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                    onClose()
                }
            }
            DpadRingBox(androidx.compose.material3.ButtonDefaults.textShape) {
                TextButton(onClick = { runCatching { saver.launch(vm.tripFullFileName(meta)) } }) {
                    Text(stringResource(R.string.settings_trip_save_phone))
                }
            }
        }
    }
}

/**
 * The trim-distance choice both share dialogs offer: 0 m (the full trace) and then
 * [app.vela.core.replay.TripScrub.RADIUS_OPTIONS_M]. The picked one is the filled pill. Each choice
 * is one pill whose fill follows the pick, so a choice made with OK keeps the focus (a control that
 * replaced itself dropped it on the first choice). Pills wrap to a second line before they are cut.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun TrimRadiusPicker(radius: Double, onPick: (Double) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth()) {
        for (m in listOf(app.vela.core.replay.TripScrub.NO_TRIM_M) + app.vela.core.replay.TripScrub.RADIUS_OPTIONS_M) {
            val picked = m == radius
            androidx.compose.material3.Surface(
                selected = picked,
                onClick = { onPick(m) },
                shape = CircleShape,
                color = if (picked) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent,
                modifier = Modifier.dpadHighlight(CircleShape),
            ) {
                Text(
                    stringResource(R.string.settings_trip_share_radius_m, m.toInt()),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (picked) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }
    }
}

/** "Sep 7, 7:42 PM": when a drive started, short enough for one list line. The year shows only
 *  when it is not this year, and the clock is the one chosen in Settings. */
private fun tripWhen(context: android.content.Context, epochMs: Long): String {
    val zone = java.time.ZoneId.systemDefault()
    val thisYear = java.time.Instant.ofEpochMilli(epochMs).atZone(zone).year == java.time.LocalDate.now(zone).year
    return app.vela.ui.formatDateTime(context, epochMs, withYear = !thisYear)
}

/** "12.3 mi · 24 min · Trip name": the row's second line. Figures a trip does not have (an old or
 *  very short recording) are left out rather than shown as zero. */
private fun tripFigures(t: app.vela.replay.TripMeta): String = listOfNotNull(
    t.distanceM.takeIf { it >= 1.0 }?.let { app.vela.ui.formatDistance(it) },
    t.durationMs.takeIf { it > 0L }?.let { app.vela.ui.formatDuration(it / 1000.0) },
    t.label.takeIf { t.startedAt > 0L },
).joinToString(" · ")

/**
 * The trim-before-you-share dialog for SEVERAL trips, sent as one zip.
 *
 * One trim distance applies to every trip in the set, and the summary adds up what comes off
 * across all of them before anything is built. At a trim, a trip too short to keep anything is left
 * out and counted as such; it is never sent raw. At 0 m every trip goes whole, as
 * [MapViewModel.shareFullTripsZipIntent] builds it. [scope] belongs to the Settings page, so the
 * zip is still built and handed to the share sheet after this dialog has closed.
 */
@Composable
private fun TripBatchShareDialog(
    metas: List<app.vela.replay.TripMeta>,
    vm: MapViewModel,
    context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    onClose: () -> Unit,
) {
    var radius by remember { mutableStateOf(app.vela.core.replay.TripScrub.defaultRadius(vm.redactExports())) }
    val whole = radius == app.vela.core.replay.TripScrub.NO_TRIM_M
    var reports by remember { mutableStateOf<List<app.vela.core.replay.TripScrub.Report?>?>(null) }
    LaunchedEffect(radius) {
        reports = null
        if (whole) return@LaunchedEffect
        reports = withContext(Dispatchers.IO) { vm.scrubTripsForSharing(metas, radius) }
    }
    val summary = reports?.let { app.vela.core.replay.TripShareBatch.summarize(it) }
    app.vela.ui.VelaDialog(
        onDismissRequest = onClose,
        title = stringResource(R.string.settings_trip_batch_title),
        confirmText = stringResource(R.string.settings_trip_batch_confirm),
        onConfirm = confirm@{
            if (whole) {
                onClose()
                scope.launch {
                    val intent = withContext(Dispatchers.IO) { vm.shareFullTripsZipIntent(metas) }
                    if (intent != null) runCatching { context.startActivity(intent) }
                    else android.widget.Toast.makeText(
                        context, context.getString(R.string.settings_trip_read_error), android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
                return@confirm
            }
            val r = reports ?: return@confirm // still trimming; the summary is not up yet
            if (summary == null || summary.kept == 0) {
                android.widget.Toast.makeText(
                    context, context.getString(R.string.settings_trip_batch_none), android.widget.Toast.LENGTH_SHORT,
                ).show()
                return@confirm
            }
            onClose()
            scope.launch {
                val intent = withContext(Dispatchers.IO) { vm.shareTripsZipIntent(metas, r) }
                if (intent != null) runCatching { context.startActivity(intent) }
                else android.widget.Toast.makeText(
                    context, context.getString(R.string.settings_trip_read_error), android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        },
        dismissText = stringResource(R.string.settings_cancel),
        onDismiss = onClose,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.settings_trip_batch_explain),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.settings_trip_share_radius),
                style = MaterialTheme.typography.labelLarge,
            )
            TrimRadiusPicker(radius) { radius = it }
            Spacer(Modifier.height(8.dp))
            if (whole) {
                Text(
                    stringResource(R.string.settings_trip_share_whole),
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else if (summary == null) {
                // The summary arrives a moment after the dialog opens.
            } else if (summary.kept == 0) {
                Text(
                    stringResource(R.string.settings_trip_batch_none),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                Text(
                    stringResource(
                        R.string.settings_trip_batch_summary,
                        summary.kept, summary.picked, summary.fixesRemoved, summary.fixesKept,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (summary.leftOut > 0) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(R.string.settings_trip_batch_left_out, summary.leftOut),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Hint(stringResource(R.string.settings_trip_share_also))
            }
            Spacer(Modifier.height(8.dp))
            // As in one trip's dialog: saving keeps the full traces on this phone, untrimmed.
            val saver = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.CreateDocument(app.vela.core.replay.TripShareBatch.MIME),
            ) { uri ->
                if (uri == null) return@rememberLauncherForActivityResult
                onClose()
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { vm.saveTripsTo(metas, uri) }
                    android.widget.Toast.makeText(
                        context,
                        context.getString(if (ok) R.string.settings_trip_batch_saved else R.string.settings_trip_read_error),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            DpadRingBox(androidx.compose.material3.ButtonDefaults.textShape) {
                TextButton(onClick = { runCatching { saver.launch(vm.tripsFullFileName()) } }) {
                    Text(stringResource(R.string.settings_trip_save_phone))
                }
            }
        }
    }
}

/** How long a location test can run, in minutes: a room, a short walk, a long one. */
private val LOCATION_TEST_MINUTES = listOf(1, 5, 15)

/**
 * Diagnostics > "Record a location test". A chip per length starts a test, which records into a
 * new trip and stops by itself. While it runs the row counts down and offers Stop.
 */
@Composable
private fun LocationTestRow(on: Boolean, endsAt: Long, onStart: (Int) -> Unit, onStop: () -> Unit) {
    val label = stringResource(R.string.settings_location_test)
    Column(Modifier.fillMaxWidth().settingsAnchor(label).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Text(
            stringResource(R.string.settings_location_test_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
        Spacer(Modifier.height(8.dp))
        // Starting or stopping by key swaps the chips and Stop under the focus: it moves to
        // whichever is drawn now, Stop or the first chip (docs/dpad.md, Traps).
        val dpadMode = app.vela.ui.rememberDpadMode()
        val swapFocus = remember { FocusRequester() }
        var refocus by remember { mutableStateOf(false) }
        LaunchedEffect(on) {
            if (!refocus) return@LaunchedEffect
            refocus = false
            repeat(20) {
                if (runCatching { swapFocus.requestFocus() }.isSuccess) return@LaunchedEffect
                kotlinx.coroutines.delay(50)
            }
        }
        if (on) {
            val leftMs by produceState(endsAt - System.currentTimeMillis(), endsAt) {
                while (true) {
                    value = endsAt - System.currentTimeMillis()
                    kotlinx.coroutines.delay(1_000)
                }
            }
            val s = (leftMs.coerceAtLeast(0L) + 999) / 1000
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.settings_location_test_left, "%d:%02d".format(s / 60, s % 60)),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(
                    onClick = { refocus = dpadMode; onStop() },
                    shape = CircleShape,
                    modifier = Modifier.focusRequester(swapFocus).dpadHighlight(CircleShape),
                ) { Text(stringResource(R.string.settings_location_test_stop)) }
            }
        } else {
            val focus = remember { List(LOCATION_TEST_MINUTES.size) { FocusRequester() } }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                LOCATION_TEST_MINUTES.forEachIndexed { i, m ->
                    FilterChip(
                        selected = false,
                        onClick = { refocus = dpadMode; onStart(m) },
                        label = { Text(pluralStringResource(R.plurals.settings_location_test_minutes, m, m)) },
                        shape = CircleShape,
                        modifier = Modifier.then(if (i == 0) Modifier.focusRequester(swapFocus) else Modifier)
                            .dpadHighlight(CircleShape).dpadRowSibling(focus, i),
                    )
                }
            }
        }
    }
}
