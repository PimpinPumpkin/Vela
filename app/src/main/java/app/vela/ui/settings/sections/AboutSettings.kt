package app.vela.ui.settings.sections

import app.vela.ui.icons.Sym

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vela.BuildConfig
import app.vela.R
import app.vela.ui.DpadRingBox // D-pad-only operation (docs/dpad.md)
import app.vela.ui.Onboarding
import app.vela.ui.map.MapViewModel
import app.vela.ui.settings.GroupDivider
import app.vela.ui.settings.Hint
import app.vela.ui.settings.PageIntro
import app.vela.ui.settings.SelectableRow
import app.vela.ui.settings.SettingsGroup
import app.vela.ui.settings.SettingsScaffold
import app.vela.ui.settings.ToggleRow
import app.vela.ui.settings.settingsAnchor
import app.vela.ui.dpadHighlight
import app.vela.ui.dpadRowSibling

/** About sub-screen: the project blurb, support/donate, version + the in-app updater. */
@Composable
internal fun AboutSettingsScreen(vm: MapViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE) }
    SettingsScaffold(stringResource(R.string.settings_about), onBack) { topRow ->
        Spacer(Modifier.height(4.dp))
        PageIntro(stringResource(R.string.settings_about_hint))
        Spacer(Modifier.height(8.dp))
        SettingsGroup(title = stringResource(R.string.settings_support)) {
        androidx.compose.foundation.layout.Column(Modifier.padding(horizontal = 16.dp)) {
        Hint(stringResource(R.string.settings_support_hint))
        Spacer(Modifier.height(4.dp))
        FilledTonalButton(
            // The top focusable control: Back routes its DOWN here, UP from here goes back to Back.
            modifier = topRow.dpadHighlight(androidx.compose.foundation.shape.CircleShape),
            onClick = {
Onboarding.openDonate(context)
            },
        ) {
            Icon(Sym.Favorite, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
            Text(stringResource(R.string.settings_support_button))
        }
        }
        }

        Spacer(Modifier.height(8.dp))
        // The project itself (issue #739): people go back and forth between the app and GitHub.
        SettingsGroup(title = stringResource(R.string.settings_project)) {
        androidx.compose.foundation.layout.Column(Modifier.padding(horizontal = 16.dp)) {
        Hint(stringResource(R.string.settings_project_hint))
        Spacer(Modifier.height(4.dp))
        // Two doors, each its own link, so either host can move without the other going dark.
        val projFocus = remember { List(2) { FocusRequester() } }
        fun open(url: String) = runCatching {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        }
        Row {
            DpadRingBox(androidx.compose.material3.ButtonDefaults.filledTonalShape) {
                FilledTonalButton(
                    modifier = Modifier.dpadRowSibling(projFocus, 0),
                    onClick = { open(app.vela.core.config.VelaLinks.site()) },
                ) { Text(stringResource(R.string.settings_project_site_button)) }
            }
            Spacer(Modifier.width(8.dp))
            DpadRingBox(androidx.compose.material3.ButtonDefaults.filledTonalShape) {
                FilledTonalButton(
                    modifier = Modifier.dpadRowSibling(projFocus, 1),
                    onClick = { open(app.vela.core.config.VelaLinks.repo()) },
                ) { Text(stringResource(R.string.settings_project_github_button)) }
            }
        }
        }
        }

        Spacer(Modifier.height(8.dp))
        // Where the map comes from (issue #302): the ODbL credit belongs in About as well as on
        // the map, and people asked where the streets come from when they differ from Google.
        SettingsGroup(title = stringResource(R.string.settings_map_data)) {
        androidx.compose.foundation.layout.Column(Modifier.padding(horizontal = 16.dp)) {
        Hint(stringResource(R.string.settings_map_data_hint))
        // The 3D buses and trains (SPEC 8, Moving vehicles): their license asks for the author, the license and what was changed.
        Spacer(Modifier.height(4.dp))
        Hint(stringResource(R.string.settings_vehicle_models_credit))
        Spacer(Modifier.height(4.dp))
        FilledTonalButton(
            modifier = Modifier.dpadHighlight(androidx.compose.foundation.shape.CircleShape),
            onClick = {
                runCatching {
                    context.startActivity(
                        android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://www.openstreetmap.org/copyright")),
                    )
                }
            },
        ) {
            Text(stringResource(R.string.settings_map_data_button))
        }
        Spacer(Modifier.height(4.dp))
        FilledTonalButton(
            modifier = Modifier.dpadHighlight(androidx.compose.foundation.shape.CircleShape),
            onClick = {
                runCatching {
                    context.startActivity(
                        android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://cdla.dev/permissive-2-0/")),
                    )
                }
            },
        ) {
            Text(stringResource(R.string.settings_map_data_overture_button))
        }
        // UK fuel prices (SPEC 5.8): the Open Government Licence asks for its attribution line.
        Spacer(Modifier.height(4.dp))
        Hint(stringResource(R.string.settings_map_data_fuel_gb))
        Spacer(Modifier.height(4.dp))
        FilledTonalButton(
            modifier = Modifier.dpadHighlight(androidx.compose.foundation.shape.CircleShape),
            onClick = {
                runCatching {
                    context.startActivity(
                        android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://www.nationalarchives.gov.uk/doc/open-government-licence/version/3/")),
                    )
                }
            },
        ) {
            Text(stringResource(R.string.settings_map_data_ogl_button))
        }
        }
        }

        Spacer(Modifier.height(8.dp))
        SettingsGroup(title = stringResource(R.string.settings_version)) {
        // Tap to copy - bug reports need the exact version, and typing it from the screen
        // is error-prone (issue #58's one keeper suggestion).
        val versionLine = stringResource(R.string.settings_version_line, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        val versionCopied = stringResource(R.string.settings_version_copied)
        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        Text(
            versionLine,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier
                .dpadHighlight()
                .clickable {
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(versionLine))
                    android.widget.Toast.makeText(context, versionCopied, android.widget.Toast.LENGTH_SHORT).show()
                }
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
        GroupDivider()
        // Who Android says installed this build. Android Auto only lists a navigation app whose
        // install source is Play, which King Installer and AAEnabler set on purpose, and a
        // self-update quietly resets; this row says whether that setup is still in place, so it
        // can be checked BEFORE an update and after one (user 2026-09-22, ahead of a GrapheneOS
        // install).
        val installer = remember { app.vela.update.InstallSource.installingPackage(context) }
        // Who STARTED the install is its own record, and the one newer Android Auto reads; shown
        // when it differs, so a setup that set only one of the two can be seen for what it is.
        val initiator = remember { app.vela.update.InstallSource.initiatingPackage(context) }
        val installerLine = when {
            app.vela.update.InstallSource.setForCar(context) -> stringResource(R.string.settings_installer_play, installer ?: initiator ?: "")
            installer.isNullOrBlank() -> stringResource(R.string.settings_installer_none)
            else -> stringResource(R.string.settings_installer_other, installer)
        } + if (!initiator.isNullOrBlank() && initiator != installer) " " + stringResource(R.string.settings_installer_started_by, initiator) else ""
        Text(
            installerLine,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        GroupDivider()
        // The release notes of this build, on demand (they also show once after an update).
        Text(
            stringResource(R.string.settings_whatsnew),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier
                .dpadHighlight()
                .clickable { app.vela.ui.WhatsNew.show(context, force = true) }
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
        Hint(stringResource(R.string.settings_whatsnew_hint))
        ToggleRow(
            label = stringResource(R.string.whatsnew_show_after_updates),
            checked = app.vela.ui.WhatsNew.enabled.value,
            onCheckedChange = { app.vela.ui.WhatsNew.setEnabled(context, it) },
        )
        GroupDivider()
        // Self-updater: a launch check (throttled to ~daily) plus a manual check here.
        // The system installer does the install either way.
        var selfUpdate by remember { mutableStateOf(prefs.getBoolean("self_update_check", true)) }
        ToggleRow(
            label = stringResource(R.string.settings_update_auto),
            checked = selfUpdate,
            onCheckedChange = { selfUpdate = it; prefs.edit().putBoolean("self_update_check", it).apply() },
            hint = stringResource(R.string.settings_update_auto_hint),
        )
        GroupDivider()
        // Update channel: stable (weekly), nightly (daily prereleases), canary (the rolling
        // development build, replaced on every push to the canary branch). Seeded from the old
        // nightly boolean so existing nightly users stay on nightly.
        var channel by remember { mutableStateOf(app.vela.update.SelfUpdater.channel(prefs)) }
        Text(
            stringResource(R.string.settings_update_channel),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
        listOf(
            app.vela.update.SelfUpdater.CHANNEL_STABLE to stringResource(R.string.settings_update_channel_stable),
            app.vela.update.SelfUpdater.CHANNEL_NIGHTLY to stringResource(R.string.settings_update_channel_nightly),
            app.vela.update.SelfUpdater.CHANNEL_CANARY to stringResource(R.string.settings_update_channel_canary),
        ).forEach { (id, label) ->
            SelectableRow(
                label = label,
                selected = channel == id,
                onClick = { channel = id; prefs.edit().putString("update_channel", id).apply() },
            )
        }
        Hint(stringResource(R.string.settings_update_channel_hint))
        GroupDivider()
        // A clear gap between the hint paragraph and the button (they read as one clump otherwise).
        Spacer(Modifier.height(14.dp))
        var updateStatus by remember { mutableStateOf<String?>(null) }
        val checkingText = stringResource(R.string.settings_update_checking)
        val noneText = stringResource(R.string.settings_update_none)
        // Found update: a full inline offer, right here. The map card said "go back to the
        // map to install" from Settings, which was a pointless round trip - same state, same
        // download call as the card, so the two surfaces stay in sync (start it here, the
        // card shows the same progress, and vice versa).
        state.updateInfo?.let { u ->
            Text(
                stringResource(R.string.update_available_title, u.versionName),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            state.updateDownloadPct?.let { pct ->
                Text(stringResource(R.string.update_downloading, pct), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp))
                Spacer(Modifier.height(6.dp))
                // 16 dp like every row in this group: the bar used to run past them (user 2026-09-18).
                app.vela.ui.VelaProgressBar(pct / 100f, Modifier.padding(horizontal = 16.dp))
                TextButton(
                    onClick = { vm.cancelUpdateDownload() },
                    modifier = Modifier.padding(horizontal = 8.dp).dpadHighlight(androidx.compose.foundation.shape.CircleShape),
                ) { Text(stringResource(R.string.settings_cancel)) }
                Spacer(Modifier.height(8.dp))
            } ?: run {
                val updFocus = remember { List(2) { FocusRequester() } }
                Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    // D-pad (issue #65): these were plain Material buttons with no visible focus ring,
                    // so a keypad user couldn't SEE the update button highlighted. dpadHighlight gives
                    // them the fork's focus ring, like the map UpdateCard already has. The ring shape
                    // MUST match each button's OWN shape - CircleShape drew a circle over a pill (tester
                    // report), so pass the matching ButtonDefaults shape per button type.
                    DpadRingBox(androidx.compose.material3.ButtonDefaults.shape) {
                        Button(modifier = Modifier.dpadRowSibling(updFocus, 0), onClick = { vm.downloadUpdate() }) { Text(stringResource(R.string.update_install)) }
                    }
                    Spacer(Modifier.width(8.dp))
                    DpadRingBox(androidx.compose.material3.ButtonDefaults.textShape) {
                        TextButton(modifier = Modifier.dpadRowSibling(updFocus, 1), onClick = { vm.dismissUpdate(); updateStatus = null }) { Text(stringResource(R.string.update_later)) }
                    }
                }
            }
        } ?: DpadRingBox(androidx.compose.material3.ButtonDefaults.filledTonalShape, Modifier.padding(horizontal = 16.dp)) {
            FilledTonalButton(
                onClick = {
                    updateStatus = checkingText
                    vm.checkForUpdateNow { found -> updateStatus = if (found) null else noneText }
                },
            ) { Text(stringResource(R.string.settings_update_check_now)) }
        }
        updateStatus?.let { Hint(it) }
        Spacer(Modifier.height(10.dp))
        GroupDivider()
        KeepUpdatingRow()
        }
        // Breathing room under the last control so the button doesn't sit right on the
        // gesture bar at the end of the scroll.
        Spacer(Modifier.height(56.dp))
    }
}

/**
 * "Keep Vela updating" (SPEC 15, Keep Vela updating): the row opens the guide, and the button opens
 * Developer options, where Android keeps the switch that lets apps from unregistered developers
 * install and update. No intent opens that switch. While Developer options is off the button opens
 * the device info page instead and says to tap Build number. Shown on every phone; on one that
 * will not check ([app.vela.update.KeepUpdating.neverChecks]) it is grayed, says there is nothing
 * to do, and has no button.
 */
@Composable
private fun KeepUpdatingRow() {
    val context = LocalContext.current
    val label = stringResource(R.string.keep_updating_title)
    val buildNumber = stringResource(R.string.settings_keep_updating_build_number)
    // Package manager calls, so off the main thread. Null until read: the row shows its title only.
    // The adb dial keepUpdatingShow shows it as on a phone that checks.
    val checks by androidx.compose.runtime.produceState<Boolean?>(null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            app.vela.update.KeepUpdating.forced() != 0 || !app.vela.update.KeepUpdating.readNeverChecks(context)
        }
    }
    if (checks == false) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            modifier = Modifier
                .fillMaxWidth()
                .settingsAnchor(label)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
        Hint(stringResource(R.string.settings_keep_updating_not_needed))
        Spacer(Modifier.height(10.dp))
        return
    }
    var devOn by remember { mutableStateOf(app.vela.update.KeepUpdating.developerOptionsOn(context)) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) devOn = app.vela.update.KeepUpdating.developerOptionsOn(context)
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    Text(
        label,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .fillMaxWidth()
            .settingsAnchor(label)
            .dpadHighlight()
            .clickable { app.vela.update.KeepUpdating.openGuide(context) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
    )
    if (checks == null) return
    Hint(stringResource(R.string.settings_keep_updating_hint))
    if (!devOn) Hint(buildNumber)
    Spacer(Modifier.height(4.dp))
    DpadRingBox(androidx.compose.material3.ButtonDefaults.filledTonalShape, Modifier.padding(horizontal = 16.dp)) {
        FilledTonalButton(
            onClick = {
                if (!app.vela.update.KeepUpdating.openDeveloperOptions(context)) {
                    android.widget.Toast.makeText(context, buildNumber, android.widget.Toast.LENGTH_LONG).show()
                }
            },
        ) {
            Text(stringResource(if (devOn) R.string.settings_keep_updating_dev_options else R.string.settings_keep_updating_dev_off))
        }
    }
    Spacer(Modifier.height(10.dp))
}
