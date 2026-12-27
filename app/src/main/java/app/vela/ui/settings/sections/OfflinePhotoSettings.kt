package app.vela.ui.settings.sections

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vela.R
import app.vela.core.phototext.OfflineAddonPack
import app.vela.core.phototext.OfflineCountryLanguages
import app.vela.core.phototext.OfflinePackOrder
import app.vela.core.phototext.OfflinePhotoPolicy
import app.vela.ui.DpadFocusHandoff
import app.vela.ui.dpadClickable
import app.vela.ui.dpadFocusKept
import app.vela.ui.dpadHighlight
import app.vela.ui.map.MapViewModel
import app.vela.ui.place.OfflinePhotoAddon
import app.vela.ui.rememberDpadFocusKeeper
import app.vela.ui.settings.GroupDivider
import app.vela.ui.settings.LocalSettingsHighlight
import app.vela.ui.settings.Hint
import app.vela.ui.settings.SettingsGroup
import app.vela.ui.settings.SubHead
import app.vela.ui.settings.settingsAnchor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.shape.RoundedCornerShape as DpadShape

/**
 * Settings > Offline maps, after the downloads: the offline photo translation add-on. One row per pack from the
 * catalog (the reader first, then the language pairs: installed first, then the phone's region languages, then A to Z,
 * six shown and the rest under "More languages"), each Download / progress with Cancel / Remove, laid out like the
 * engine rows above it (one full-width focus stop per control, docs/dpad.md). A translator cannot be fetched before the
 * reader: a pack without the reader would never run.
 */
@Composable
internal fun OfflinePhotoGroup(vm: MapViewModel) {
    val context = LocalContext.current
    val st by OfflinePhotoAddon.state.collectAsStateWithLifecycle()
    // Installed-ness hashes nothing, but it does stat files: off the main thread.
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { OfflinePhotoAddon.refresh(context.applicationContext) } }
    Spacer(Modifier.height(8.dp))
    SubHead(stringResource(R.string.settings_offline_photo_title))
    Hint(stringResource(R.string.settings_offline_photo_hint))
    val manifest = OfflinePhotoAddon.manifest
    val readerIn = manifest.reader?.id in st.installed
    // The reader first; then installed languages, the phone's region languages and the rest A to Z, six rows and an expander.
    // The languages into English; before them, for an app in another language, the pack from English into it.
    val into = OfflinePhotoPolicy.targetOf(java.util.Locale.getDefault().toLanguageTag())
    val ordered = remember(st.installed, into) {
        val out = manifest.translators.filter { it.from == "en" && it.to == into }
        val rest = manifest.translators.filter { it !in out && (it.to == "en" || it.id in st.installed) }
        out + OfflinePackOrder.order(rest, st.installed, OfflineCountryLanguages.of(java.util.Locale.getDefault().country))
    }
    val (first, more) = OfflinePackOrder.split(ordered)
    val target = LocalSettingsHighlight.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    // A download in a hidden row, or a message that sent the user to one, opens the list.
    val open = expanded || more.any { it.id == st.downloadingId || it.label.equals(target, ignoreCase = true) }
    SettingsGroup {
        manifest.reader?.let { pack ->
            Column(Modifier.settingsAnchor(stringResource(R.string.settings_offline_photo_reader))) { PackRow(vm, pack, st, enabled = true) }
        }
        first.forEach { pack ->
            GroupDivider()
            // The row glows when a photo's message sends the user here (its label is the pack's name).
            Column(Modifier.settingsAnchor(pack.label)) { PackRow(vm, pack, st, enabled = readerIn) }
        }
        if (more.isNotEmpty()) {
            GroupDivider()
            Row(
                Modifier.fillMaxWidth().dpadHighlight(DpadShape(6.dp)).dpadClickable { expanded = !expanded }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.settings_offline_photo_more, more.size),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                )
            }
            AnimatedVisibility(open) {
                Column {
                    more.forEach { pack ->
                        GroupDivider()
                        Column(Modifier.settingsAnchor(pack.label)) { PackRow(vm, pack, st, enabled = readerIn) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PackRow(vm: MapViewModel, pack: OfflineAddonPack, st: OfflinePhotoAddon.State, enabled: Boolean) {
    val installed = pack.id in st.installed
    val downloading = st.downloadingId == pack.id
    val title = if (pack.isReader) stringResource(R.string.settings_offline_photo_reader) else pack.label
    // The button says what is downloaded (the gzip size where the catalog has it); the second line says what stays on the phone.
    val mb = ((pack.sizeBytes + (1 shl 19)) shr 20).toInt()
    val downloadMb = ((pack.downloadBytes + (1 shl 19)) shr 20).toInt()
    val meta = if (pack.isReader) stringResource(R.string.settings_offline_photo_reader_langs) + " · " + stringResource(R.string.settings_offline_photo_size, mb)
    else stringResource(R.string.settings_offline_photo_unpacked, mb)
    val keeper = rememberDpadFocusKeeper()
    when {
        downloading -> {
            DpadFocusHandoff(keeper)
            Column(Modifier.fillMaxWidth().dpadFocusKept(keeper).dpadHighlight(DpadShape(6.dp)).focusable().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(
                    when {
                        st.verifying -> stringResource(R.string.settings_voice_search_installing)
                        else -> stringResource(R.string.settings_voice_search_downloading, ((st.pct ?: 0f) * 100).toInt())
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(6.dp))
                app.vela.ui.VelaProgressBar(if (st.pct == null || st.verifying) null else st.pct)
                // No cancel while verifying: the bytes are already down.
                if (!st.verifying) {
                    androidx.compose.material3.TextButton(
                        onClick = { vm.cancelPhotoAddonDownload() },
                        modifier = Modifier.dpadHighlight(androidx.compose.foundation.shape.CircleShape),
                    ) { Text(stringResource(R.string.settings_cancel)) }
                }
            }
        }
        installed -> {
            DpadFocusHandoff(keeper)
            Column(Modifier.fillMaxWidth().dpadFocusKept(keeper).dpadHighlight(DpadShape(6.dp)).focusable().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(
                Modifier.fillMaxWidth().dpadHighlight(DpadShape(6.dp)).dpadClickable { vm.deletePhotoAddon(pack) }
                    .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.settings_voice_search_remove), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
        else -> {
            DpadFocusHandoff(keeper)
            Row(
                Modifier.fillMaxWidth().dpadHighlight(DpadShape(6.dp))
                    .dpadClickable(enabled = enabled && st.downloadingId == null) { vm.downloadPhotoAddon(pack) }
                    .dpadFocusKept(keeper).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    stringResource(R.string.settings_voice_search_download, downloadMb),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    LaunchedEffect(downloading, installed) { keeper.retarget() }
}
