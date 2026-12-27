package app.vela.ui.place

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.phototext.PhotoNotice
import app.vela.ui.VelaMenu
import app.vela.ui.dpadHighlight
import app.vela.ui.item

/** What a press of Translate is missing, in words. */
@Composable
internal fun photoNoticeText(notice: PhotoNotice): String = when {
    notice.packId == null -> stringResource(R.string.offline_photo_covers, coverNames(notice.covers).joinToString(", "))
    OfflinePhotoAddon.manifest.pack(notice.packId!!)?.isReader == true -> stringResource(R.string.offline_photo_needs_reader)
    else -> stringResource(R.string.offline_photo_needs_pack, OfflinePhotoAddon.manifest.pack(notice.packId!!)?.label.orEmpty())
}

/**
 * What the last press is missing ([OfflinePhotoTranslate.notice]), for 8 seconds. "Get" closes the viewer and opens
 * Settings > Offline maps at the row of the pack.
 */
@Composable
internal fun OfflineAddonPrompt(onDismissViewer: () -> Unit, modifier: Modifier = Modifier) {
    val notice = OfflinePhotoTranslate.notice.value
    val context = LocalContext.current
    LaunchedEffect(notice) {
        if (notice != null) {
            kotlinx.coroutines.delay(8_000)
            if (OfflinePhotoTranslate.notice.value == notice) OfflinePhotoTranslate.notice.value = null
        }
    }
    if (notice == null) return
    Row(
        modifier.widthIn(max = 420.dp).padding(horizontal = 16.dp)
            .background(Color(0xE6202124), RoundedCornerShape(12.dp)).padding(start = 16.dp, end = if (notice.packId == null) 16.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            photoNoticeText(notice),
            color = Color.White, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f).padding(vertical = 12.dp),
        )
        if (notice.packId != null) {
            TextButton(
                onClick = {
                    OfflinePhotoTranslate.notice.value = null
                    onDismissViewer()
                    openOfflinePhotoSettings(context, notice.packId)
                },
                modifier = Modifier.dpadHighlight(CircleShape),
            ) {
                Text(
                    stringResource(R.string.offline_photo_get),
                    color = Color(0xFF8AB4F8),
                )
            }
        }
    }
}

/** Opens Settings > Offline maps with the row of pack [packId] glowing (the text reader's row for the reader; the group's heading when unknown). */
internal fun openOfflinePhotoSettings(context: Context, packId: String?) {
    val pack = packId?.let { OfflinePhotoAddon.manifest.pack(it) }
    val label = when {
        pack == null -> context.getString(R.string.settings_offline_photo_title)
        pack.isReader -> context.getString(R.string.settings_offline_photo_reader)
        else -> pack.label
    }
    app.vela.ui.settings.SettingsOpener.open?.invoke(app.vela.ui.settings.SettingsSection.OFFLINE, label)
}

/** The name of a source language in the app's language ("Lithuanian"), from its pack code. */
internal fun photoLanguageName(code: String): String =
    java.util.Locale.forLanguageTag(code).getDisplayLanguage(java.util.Locale.getDefault()).ifBlank { code }
        .replaceFirstChar { it.titlecase(java.util.Locale.getDefault()) }

/**
 * The language chip under an on-phone translation: the source language the reader's text was translated from. A tap lists the
 * installed packs of the photo's [script] (the current one ticked) and "Get more languages"; a pick calls [onPick] with the pack's
 * source code. The name crossfades when another language is picked.
 */
@Composable
internal fun OfflineLanguageChip(
    visible: Boolean,
    langCode: String,
    script: app.vela.core.phototext.OfflineScript,
    onPick: (String) -> Unit,
    onGetMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var open by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.animation.AnimatedVisibility(visible, modifier) {
        Box {
            Row(
                Modifier.dpadHighlight(RoundedCornerShape(50)).clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.6f)).clickable(role = Role.Button) { open = true }
                    .padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)
                    .semantics { contentDescription = context.getString(R.string.offline_photo_lang_chip_desc, photoLanguageName(langCode)) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.animation.Crossfade(langCode, label = "photoLang") { c ->
                    Text(photoLanguageName(c), color = Color.White, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp))
                }
                androidx.compose.material3.Icon(
                    app.vela.ui.icons.Sym.Language, contentDescription = null, tint = Color.White,
                    modifier = Modifier.padding(start = 5.dp).size(14.dp),
                )
            }
            val packs = androidx.compose.runtime.remember(open) {
                if (open) OfflinePhotoAddon.installedTranslators(context).filter { script.id in it.scripts && it.to == "en" } else emptyList()
            }
            VelaMenu(expanded = open, onDismissRequest = { open = false }) {
                for (p in packs) {
                    item(photoLanguageName(p.from), if (p.from == langCode) app.vela.ui.icons.Sym.Check else null) {
                        open = false
                        if (p.from != langCode) onPick(p.from)
                    }
                }
                item(stringResource(R.string.offline_photo_more_languages)) { open = false; onGetMore() }
            }
        }
    }
}

/** The catalog's names for the "covers" sentence: with many packs, "Lithuanian" rather than "Lithuanian to English" each. */
internal fun coverNames(names: List<String>): List<String> =
    if (names.size > 3 && names.all { it.endsWith(" to English") }) names.map { it.removeSuffix(" to English") } else names
