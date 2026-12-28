package app.vela.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.ui.dpadAutoFocus
import app.vela.ui.icons.SymOutlined
import app.vela.ui.map.MapUiState
import app.vela.ui.settings.sections.CameraSettingsGroup

/** One row of the hub or of a group page. [highlightRes] is the label of a row on the opened page to scroll to and light up. */
internal class PageRow(
    val icon: ImageVector,
    val titleRes: Int,
    val subtitleRes: Int?,
    val section: SettingsSection,
    val highlightRes: Int? = null,
)

/** The hub, top to bottom. "Your vehicles" is a second way to the Navigation page, at its map marker. */
internal val HubRows: List<PageRow> = listOf(
    PageRow(SymOutlined.Map, R.string.settings_app_display, R.string.settings_hub_app_display_sub, SettingsSection.APP_DISPLAY),
    PageRow(SymOutlined.Navigation, R.string.settings_navigation, R.string.settings_hub_nav_group_sub, SettingsSection.NAV_GROUP),
    PageRow(SymOutlined.DirectionsCar, R.string.settings_your_vehicles, R.string.settings_hub_vehicles_sub, SettingsSection.NAVIGATION, R.string.settings_puck_shape),
    PageRow(SymOutlined.Place, R.string.settings_location_privacy, R.string.settings_hub_privacy_sub, SettingsSection.PRIVACY),
    PageRow(SymOutlined.CloudOff, R.string.settings_offline, R.string.settings_hub_offline_sub, SettingsSection.OFFLINE),
    PageRow(SymOutlined.Notifications, R.string.settings_notifications, R.string.settings_hub_notifications_sub, SettingsSection.NOTIFICATIONS),
    PageRow(SymOutlined.Shield, R.string.settings_about_terms, R.string.settings_hub_about_sub, SettingsSection.ABOUT),
    PageRow(SymOutlined.Settings, R.string.settings_vela, R.string.settings_hub_vela_sub, SettingsSection.VELA),
)

/** The pages that list other pages, and what each lists. [groupParent] and the tests read the same map. */
internal val HubGroups: Map<SettingsSection, List<PageRow>> = mapOf(
    SettingsSection.APP_DISPLAY to listOf(
        PageRow(SymOutlined.Palette, R.string.settings_appearance, R.string.settings_hub_appearance_sub, SettingsSection.APPEARANCE),
        PageRow(SymOutlined.Map, R.string.settings_map, R.string.settings_hub_map_sub, SettingsSection.MAP),
        PageRow(SymOutlined.Storefront, R.string.settings_places, R.string.settings_hub_places_sub, SettingsSection.PLACES),
    ),
    SettingsSection.NAV_GROUP to listOf(
        PageRow(SymOutlined.Navigation, R.string.settings_navigation, R.string.settings_hub_navigation_sub, SettingsSection.NAVIGATION),
        PageRow(SymOutlined.VolumeUp, R.string.settings_voice, R.string.settings_hub_voice_sub, SettingsSection.VOICE),
        PageRow(SymOutlined.DirectionsCar, R.string.settings_android_auto, R.string.settings_hub_android_auto_sub, SettingsSection.ANDROID_AUTO),
    ),
    SettingsSection.VELA to listOf(
        PageRow(SymOutlined.Mic, R.string.settings_search, R.string.settings_hub_search_sub, SettingsSection.SEARCH),
        PageRow(SymOutlined.Star, R.string.settings_saved_places, R.string.settings_hub_saved_sub, SettingsSection.SAVED_PLACES),
        PageRow(SymOutlined.SwapVert, R.string.settings_backup_title, R.string.settings_hub_backup_sub, SettingsSection.BACKUP),
        PageRow(SymOutlined.Speed, R.string.settings_performance, R.string.settings_hub_performance_sub, SettingsSection.PERFORMANCE),
        PageRow(SymOutlined.BugReport, R.string.settings_diagnostics, R.string.settings_hub_diagnostics_sub, SettingsSection.DIAGNOSTICS),
    ),
)

/** The second line of [row]; a voice being downloaded shows its progress there instead. */
@Composable
internal fun pageRowSubtitle(row: PageRow, state: MapUiState): String = when {
    state.voiceDownloadingId != null && (row.section == SettingsSection.VOICE || row.section == SettingsSection.NAV_GROUP) ->
        if (state.voiceInstalling) stringResource(R.string.settings_voice_search_installing)
        else stringResource(R.string.settings_voice_search_downloading, ((state.voiceDownloadPct ?: 0f) * 100).toInt())
    else -> row.subtitleRes?.let { stringResource(it) }.orEmpty()
}

/** A page that lists other pages. [returnTo] is the page the user just came back from: its row gets the focus. */
@Composable
internal fun GroupSettingsScreen(
    group: SettingsSection, titleRes: Int, state: MapUiState, returnTo: SettingsSection?,
    onOpen: (SettingsSection, String?) -> Unit, onBack: () -> Unit,
) {
    val rows = HubGroups[group].orEmpty()
    val returnFocus = remember { FocusRequester() }
    val back = rows.indexOfFirst { it.section == returnTo }
    SettingsScaffold(stringResource(titleRes), onBack, autoFocusBack = back < 0) { topRow ->
        rows.forEachIndexed { i, row ->
            HubRow(
                icon = row.icon,
                title = stringResource(row.titleRes),
                subtitle = pageRowSubtitle(row, state),
                modifier = (if (i == 0) topRow else Modifier)
                    .then(if (i == back && LocalSettingsPageActive.current) Modifier.dpadAutoFocus(returnFocus) else Modifier),
                onClick = { onOpen(row.section, null) },
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** What Vela says and shows about cameras in a drive: the switches of Navigation > Cameras, which stay there too. */
@Composable
internal fun NotificationsSettingsScreen(onBack: () -> Unit) {
    SettingsScaffold(stringResource(R.string.settings_notifications), onBack) {
        PageIntro(stringResource(R.string.settings_notifications_intro))
        CameraSettingsGroup()
        Spacer(Modifier.height(24.dp))
    }
}
