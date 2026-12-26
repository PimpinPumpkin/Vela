package app.vela.ui.settings

import app.vela.ui.icons.SymOutlined

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.ui.map.MapUiState
import app.vela.ui.dpadAutoFocus // D-pad-only operation (docs/dpad.md)
import app.vela.ui.dpadClickable
import app.vela.ui.dpadHighlight
import app.vela.ui.dpadFieldEscape
import androidx.compose.foundation.shape.RoundedCornerShape as DpadShape

/**
 * The Settings hub: one short list of category rows, each opening its own sub-screen. Replaces the
 * old single extremely-long page - on a 240x320 keypad phone reaching Diagnostics is now ~10 DOWN
 * presses instead of ~70. Row order is the fork's deliberate section order (AGENTS.md).
 *
 * D-pad: each row is ONE focus stop (dpadClickable + a ring hugging the row). On first open the
 * scaffold auto-focuses Back (the documented Settings behavior); returning from a sub-screen
 * restores focus to the row you came from ([returnTo]) - Compose's own recovery is
 * nondeterministic when the focused tree unmounts, so the row is re-focused explicitly.
 */
@Composable
internal fun SettingsHub(
    state: MapUiState,
    returnTo: SettingsSection?,
    onOpen: (SettingsSection, String?) -> Unit, // the matched row label for a search result, else null
    onBack: () -> Unit,
) {
    val returnFocus = remember { FocusRequester() }
    SettingsScaffold(
        title = stringResource(R.string.settings_title),
        onBack = onBack,
        autoFocusBack = returnTo == null,
    ) { topRow ->
        Spacer(Modifier.height(4.dp))
        // Settings search, rebuilt for hub-and-spoke: the old single page scrolled to the matched
        // row's measured Y, which died with the long page - a match now OPENS ITS SPOKE instead.
        // The index is static (label resource -> section); matching is a simple contains() on the
        // localized label, same as before.
        var searchQuery by remember { mutableStateOf("") }
        // Filled search pill (no outline - the outlined field read dated, user 2026-07-23). Token
        // colors so Material You / light / dark / AMOLED all theme it; the indicator lines are
        // transparent so it reads as one soft container, like the app's own map search bar.
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            singleLine = true,
            shape = androidx.compose.foundation.shape.CircleShape,
            colors = settingsFieldColors(),
            placeholder = { Text(stringResource(R.string.settings_search_hint)) },
            leadingIcon = { Icon(SymOutlined.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            // The top focusable control: Back routes its DOWN here; UP/DOWN escape the field
            // (dpadFieldEscape) so the rows below stay reachable by key.
            modifier = topRow.fillMaxWidth().padding(vertical = 4.dp).dpadFieldEscape(),
        )
        val sectionTitles = mapOf(
            SettingsSection.APPEARANCE to stringResource(R.string.settings_appearance),
            SettingsSection.MAP to stringResource(R.string.settings_map),
            SettingsSection.PLACES to stringResource(R.string.settings_places),
            SettingsSection.NAVIGATION to stringResource(R.string.settings_navigation),
            SettingsSection.VOICE to stringResource(R.string.settings_voice),
            SettingsSection.ANDROID_AUTO to stringResource(R.string.settings_android_auto),
            SettingsSection.SEARCH to stringResource(R.string.settings_search),
            SettingsSection.OFFLINE to stringResource(R.string.settings_offline),
            SettingsSection.SAVED_PLACES to stringResource(R.string.settings_saved_places),
            SettingsSection.PRIVACY to stringResource(R.string.settings_privacy),
            SettingsSection.PERFORMANCE to stringResource(R.string.settings_performance),
            SettingsSection.DIAGNOSTICS to stringResource(R.string.settings_diagnostics),
            SettingsSection.BACKUP to stringResource(R.string.settings_backup_title),
            SettingsSection.ABOUT to stringResource(R.string.settings_about),
        )
        if (searchQuery.isNotBlank()) {
            val matches = settingsSearchIndex(app.vela.car.CarReadiness.enabled)
                .map { (res, section) -> stringResource(res) to section }
                .filter { it.first.contains(searchQuery.trim(), ignoreCase = true) }
                .take(10)
            if (matches.isEmpty()) {
                Text(
                    stringResource(R.string.settings_search_none),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp),
                )
            }
            matches.forEach { (label, section) ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .clip(DpadShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .dpadHighlight(DpadShape(16.dp))
                        .dpadClickable { searchQuery = ""; onOpen(section, label) }
                        .padding(vertical = 10.dp, horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(label, style = MaterialTheme.typography.titleMedium)
                        Text(
                            sectionTitles[section] ?: "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            return@SettingsScaffold
        }
        @Composable
        fun rowModifier(section: SettingsSection, first: Boolean): Modifier {
            var m: Modifier = Modifier
            if (section == returnTo && LocalSettingsPageActive.current) m = m.dpadAutoFocus(returnFocus)
            return m
        }
        HubRow(
            icon = SymOutlined.Palette,
            title = stringResource(R.string.settings_appearance),
            subtitle = stringResource(R.string.settings_hub_appearance_sub),
            modifier = rowModifier(SettingsSection.APPEARANCE, first = true),
            onClick = { onOpen(SettingsSection.APPEARANCE, null) },
        )
        HubRow(
            icon = SymOutlined.Map,
            title = stringResource(R.string.settings_map),
            subtitle = stringResource(R.string.settings_hub_map_sub),
            modifier = rowModifier(SettingsSection.MAP, first = false),
            onClick = { onOpen(SettingsSection.MAP, null) },
        )
        HubRow(
            icon = SymOutlined.Storefront,
            title = stringResource(R.string.settings_places),
            subtitle = stringResource(R.string.settings_hub_places_sub),
            modifier = rowModifier(SettingsSection.PLACES, first = false),
            onClick = { onOpen(SettingsSection.PLACES, null) },
        )
        HubRow(
            icon = SymOutlined.Navigation,
            title = stringResource(R.string.settings_navigation),
            subtitle = stringResource(R.string.settings_hub_navigation_sub),
            modifier = rowModifier(SettingsSection.NAVIGATION, first = false),
            onClick = { onOpen(SettingsSection.NAVIGATION, null) },
        )
        HubRow(
            icon = SymOutlined.VolumeUp,
            title = stringResource(R.string.settings_voice),
            // A voice download keeps its progress visible from the hub (it used to sit at the top
            // of the Voice section precisely so a collapsed library couldn't hide it).
            subtitle = if (state.voiceDownloadingId != null) {
                if (state.voiceInstalling) stringResource(R.string.settings_voice_search_installing)
                else stringResource(R.string.settings_voice_search_downloading, ((state.voiceDownloadPct ?: 0f) * 100).toInt())
            } else stringResource(R.string.settings_hub_voice_sub),
            modifier = rowModifier(SettingsSection.VOICE, first = false),
            onClick = { onOpen(SettingsSection.VOICE, null) },
        )
        HubRow(
            icon = SymOutlined.DirectionsCar,
            title = stringResource(R.string.settings_android_auto),
            subtitle = stringResource(R.string.settings_hub_android_auto_sub),
            modifier = rowModifier(SettingsSection.ANDROID_AUTO, first = false),
            onClick = { onOpen(SettingsSection.ANDROID_AUTO, null) },
        )
        HubRow(
            icon = SymOutlined.Mic,
            title = stringResource(R.string.settings_search),
            subtitle = stringResource(R.string.settings_hub_search_sub),
            modifier = rowModifier(SettingsSection.SEARCH, first = false),
            onClick = { onOpen(SettingsSection.SEARCH, null) },
        )
        HubRow(
            icon = SymOutlined.Star,
            title = stringResource(R.string.settings_saved_places),
            subtitle = stringResource(R.string.settings_hub_saved_sub),
            modifier = rowModifier(SettingsSection.SAVED_PLACES, first = false),
            onClick = { onOpen(SettingsSection.SAVED_PLACES, null) },
        )
        HubRow(
            icon = SymOutlined.CloudDownload,
            title = stringResource(R.string.settings_offline),
            subtitle = stringResource(R.string.settings_hub_offline_sub),
            modifier = rowModifier(SettingsSection.OFFLINE, first = false),
            onClick = { onOpen(SettingsSection.OFFLINE, null) },
        )
        HubRow(
            icon = SymOutlined.Shield,
            title = stringResource(R.string.settings_privacy),
            subtitle = stringResource(R.string.settings_hub_privacy_sub),
            modifier = rowModifier(SettingsSection.PRIVACY, first = false),
            onClick = { onOpen(SettingsSection.PRIVACY, null) },
        )
        HubRow(
            icon = SymOutlined.Speed,
            title = stringResource(R.string.settings_performance),
            subtitle = stringResource(R.string.settings_hub_performance_sub),
            modifier = rowModifier(SettingsSection.PERFORMANCE, first = false),
            onClick = { onOpen(SettingsSection.PERFORMANCE, null) },
        )
        HubRow(
            icon = SymOutlined.BugReport,
            title = stringResource(R.string.settings_diagnostics),
            subtitle = stringResource(R.string.settings_hub_diagnostics_sub),
            modifier = rowModifier(SettingsSection.DIAGNOSTICS, first = false),
            onClick = { onOpen(SettingsSection.DIAGNOSTICS, null) },
        )
        // Its own row (#972): someone moving to a new phone looks for it here, not under Diagnostics.
        HubRow(
            icon = SymOutlined.SwapVert,
            title = stringResource(R.string.settings_backup_title),
            subtitle = stringResource(R.string.settings_hub_backup_sub),
            modifier = rowModifier(SettingsSection.BACKUP, first = false),
            onClick = { onOpen(SettingsSection.BACKUP, null) },
        )
        HubRow(
            icon = SymOutlined.Info,
            title = stringResource(R.string.settings_about),
            subtitle = stringResource(R.string.settings_hub_about_sub),
            modifier = rowModifier(SettingsSection.ABOUT, first = false),
            onClick = { onOpen(SettingsSection.ABOUT, null) },
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun HubRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            // Filled M3 card per category row, no outline (the bordered boxes read dated - user
            // 2026-07-23). surfaceContainer is a theme token, so Material You tints it and the
            // AMOLED scheme's stepped near-blacks keep the rows visible on true black. The focus
            // ring draws over the same rounded shape when the row is focused.
            .clip(DpadShape(26.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .dpadHighlight(DpadShape(26.dp))
            .dpadClickable(onClick = onClick)
            .padding(vertical = 16.dp, horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Outlined stock-style glyph in the quiet ink (single-ink rule - never the teal primary).
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The search index without the pages that are not offered ([SettingsSection.offered]), nor the
 *  "Include places opening soon" row while the `openSoon` dial hides it. */
internal fun settingsSearchIndex(
    carReadiness: Boolean,
    openSoon: Boolean = app.vela.ui.OpenNowDefault.soonOffered(),
): List<Pair<Int, SettingsSection>> =
    SEARCH_INDEX.filter {
        (carReadiness || it.first !in CAR_READINESS_ROWS) && (openSoon || it.first != R.string.settings_open_soon)
    }

/** Rows of the Android Auto page's readiness check, found only with its switch on
 *  (`CarReadiness.enabled`, SPEC 10.6). The page's settings are found either way. */
private val CAR_READINESS_ROWS = setOf(R.string.car_check_unknown_title)

/**
 * The settings-search index: every user-facing row label, mapped to the spoke that hosts it.
 * A match opens the spoke (the hub-and-spoke replacement for the old measured scroll-to-Y).
 * When a section gains a row, add its label here - the search only knows what's listed.
 */
private val SEARCH_INDEX: List<Pair<Int, SettingsSection>> = listOf(
    // Appearance
    R.string.settings_follow_system to SettingsSection.APPEARANCE,
    R.string.settings_theme_light to SettingsSection.APPEARANCE,
    R.string.settings_theme_dark to SettingsSection.APPEARANCE,
    R.string.settings_map_theme_title to SettingsSection.APPEARANCE,
    R.string.settings_theme_amoled to SettingsSection.APPEARANCE,
    R.string.settings_ui_scale to SettingsSection.APPEARANCE,
    R.string.settings_page_transitions to SettingsSection.APPEARANCE,
    R.string.settings_map_look to SettingsSection.APPEARANCE,
    R.string.settings_map_colors to SettingsSection.APPEARANCE,
    R.string.settings_map_buttons to SettingsSection.APPEARANCE,
    R.string.settings_dynamic_color to SettingsSection.APPEARANCE,
    R.string.settings_app_name_generic to SettingsSection.APPEARANCE,
    R.string.settings_clock to SettingsSection.APPEARANCE,
    R.string.settings_link_action to SettingsSection.NAVIGATION,
    R.string.settings_units to SettingsSection.APPEARANCE,
    R.string.settings_units_imperial to SettingsSection.APPEARANCE,
    R.string.settings_units_metric to SettingsSection.APPEARANCE,
    R.string.settings_language to SettingsSection.APPEARANCE,
    R.string.settings_follow_system_language to SettingsSection.APPEARANCE,
    R.string.settings_directions_language to SettingsSection.APPEARANCE,
    R.string.settings_theme_auto to SettingsSection.APPEARANCE,
    R.string.settings_nav_day_night to SettingsSection.APPEARANCE,
    R.string.settings_font to SettingsSection.APPEARANCE,
    R.string.settings_app_name_title to SettingsSection.APPEARANCE,
    // Map
    R.string.settings_live_traffic to SettingsSection.MAP,
    R.string.settings_transit_layer to SettingsSection.MAP,
    R.string.settings_topography to SettingsSection.MAP,
    R.string.settings_layers_button to SettingsSection.MAP,
    R.string.settings_transit_lines_metro to SettingsSection.MAP,
    R.string.settings_transit_lines_trains to SettingsSection.MAP,
    R.string.settings_parking_button to SettingsSection.MAP,
    R.string.settings_auto_parking to SettingsSection.MAP,
    R.string.settings_auto_parking_bt to SettingsSection.MAP,
    R.string.settings_smooth_zoom to SettingsSection.MAP,
    R.string.settings_two_finger_tilt to SettingsSection.MAP,
    R.string.settings_keep_north_up to SettingsSection.MAP,
    R.string.settings_turn_with_travel to SettingsSection.MAP,
    R.string.settings_start_view to SettingsSection.MAP,
    R.string.settings_start_view_drive to SettingsSection.MAP,
    R.string.settings_house_numbers to SettingsSection.MAP,
    R.string.settings_map_names to SettingsSection.MAP,
    R.string.settings_flock to SettingsSection.NAVIGATION,
    R.string.settings_speed_cams to SettingsSection.NAVIGATION,
    R.string.settings_speed_cam_warn to SettingsSection.NAVIGATION,
    R.string.settings_bridge_openings to SettingsSection.NAVIGATION,
    R.string.settings_flock_route_alert to SettingsSection.NAVIGATION,
    R.string.settings_flock_detour to SettingsSection.NAVIGATION,
    R.string.settings_flock_nav_card to SettingsSection.NAVIGATION,
    R.string.settings_flock_nav_voice to SettingsSection.NAVIGATION,
    R.string.settings_buildings_3d to SettingsSection.MAP,
    R.string.settings_building_overlay to SettingsSection.MAP,
    R.string.settings_map_places to SettingsSection.PLACES,
    R.string.settings_show_pois to SettingsSection.PLACES,
    R.string.settings_places_source_open to SettingsSection.PLACES,
    R.string.settings_places_source_google to SettingsSection.PLACES,
    R.string.settings_places_source_both to SettingsSection.PLACES,
    R.string.settings_places_lookup to SettingsSection.PLACES,
    R.string.settings_pin_lookup to SettingsSection.PLACES,
    R.string.settings_show_civic to SettingsSection.PLACES,
    R.string.settings_show_transit_stops to SettingsSection.PLACES,
    R.string.settings_poi_icon_size to SettingsSection.PLACES,
    R.string.settings_place_names to SettingsSection.PLACES,
    R.string.settings_transit_stops_bus to SettingsSection.PLACES,
    R.string.settings_transit_stops_metro to SettingsSection.PLACES,
    R.string.settings_transit_stops_train to SettingsSection.PLACES,
    R.string.settings_place_pages to SettingsSection.PLACES,
    // Places (place pages)
    R.string.settings_show_reviews to SettingsSection.PLACES,
    R.string.settings_reviews_on_tap to SettingsSection.PLACES,
    R.string.settings_nav_north_up to SettingsSection.NAVIGATION,
    R.string.settings_zoom_to_turn to SettingsSection.NAVIGATION,
    R.string.settings_zoom_to_turn_yaw to SettingsSection.NAVIGATION,
    R.string.settings_fused_position to SettingsSection.NAVIGATION,
    R.string.settings_zoom_to_turn_floor to SettingsSection.NAVIGATION,
    R.string.settings_road_numbers to SettingsSection.NAVIGATION,
    R.string.settings_puck_shape to SettingsSection.NAVIGATION,
    R.string.settings_photos_on_tap to SettingsSection.PLACES,
    R.string.settings_details_retry to SettingsSection.PLACES,
    R.string.settings_route_traffic_on_tap to SettingsSection.PRIVACY,
    R.string.settings_read_all_reviews to SettingsSection.PLACES,
    R.string.settings_load_photos to SettingsSection.PLACES,
    R.string.settings_hide_adult to SettingsSection.PLACES,
    R.string.settings_feed_theme_parks to SettingsSection.PLACES,
    R.string.settings_feed_queue_times to SettingsSection.PLACES,
    R.string.settings_feed_mobidata to SettingsSection.PLACES,
    R.string.settings_feed_hong_kong to SettingsSection.PLACES,
    R.string.settings_feed_singapore to SettingsSection.PLACES,
    R.string.settings_feed_dgeg to SettingsSection.PLACES,
    R.string.source_wanderlog to SettingsSection.PLACES,
    R.string.source_yandex to SettingsSection.PLACES,
    R.string.source_tripadvisor to SettingsSection.PLACES,
    R.string.source_kayak to SettingsSection.PLACES,
    R.string.source_trip to SettingsSection.PLACES,
    R.string.source_komoot to SettingsSection.PLACES,
    R.string.source_fresha to SettingsSection.PLACES,
    R.string.source_naver to SettingsSection.PLACES,
    R.string.source_kakao to SettingsSection.PLACES,
    R.string.source_justeat to SettingsSection.PLACES,
    R.string.source_jalan to SettingsSection.PLACES,
    R.string.source_caloo to SettingsSection.PLACES,
    R.string.source_openrice to SettingsSection.PLACES,
    R.string.source_firmy to SettingsSection.PLACES,
    R.string.source_greatschools to SettingsSection.PLACES,
    R.string.source_cms to SettingsSection.PLACES,
    R.string.source_onthesnow to SettingsSection.PLACES,
    R.string.source_safaribookings to SettingsSection.PLACES,
    R.string.source_masstimes to SettingsSection.PLACES,
    R.string.source_beachsafe to SettingsSection.PLACES,
    R.string.source_commons to SettingsSection.PLACES,
    R.string.source_affluences to SettingsSection.PLACES,
    R.string.source_crunch to SettingsSection.PLACES,
    R.string.source_magicline to SettingsSection.PLACES,
    R.string.source_fitx to SettingsSection.PLACES,
    R.string.source_fuelit to SettingsSection.PLACES,
    R.string.source_fuelfr to SettingsSection.PLACES,
    R.string.source_fuelat to SettingsSection.PLACES,
    R.string.source_fuelhr to SettingsSection.PLACES,
    R.string.source_fuelsi to SettingsSection.PLACES,
    R.string.source_fuelcl to SettingsSection.PLACES,
    R.string.source_fueldk to SettingsSection.PLACES,
    R.string.source_fuelwa to SettingsSection.PLACES,
    R.string.source_fuelmx to SettingsSection.PLACES,
    R.string.source_petrolspy to SettingsSection.PLACES,
    R.string.source_parkwhiz to SettingsSection.PLACES,
    R.string.source_spothero to SettingsSection.PLACES,
    R.string.source_parkparis to SettingsSection.PLACES,
    R.string.source_parkgent to SettingsSection.PLACES,
    R.string.source_parkbasel to SettingsSection.PLACES,
    R.string.source_parkbologna to SettingsSection.PLACES,
    R.string.source_parknantes to SettingsSection.PLACES,
    R.string.source_parkstrasbourg to SettingsSection.PLACES,
    R.string.settings_hide_external_links to SettingsSection.PLACES,
    // Navigation
    R.string.settings_keep_screen_on to SettingsSection.NAVIGATION,
    R.string.settings_lock_screen_nav to SettingsSection.NAVIGATION,
    R.string.settings_wake_for_turns to SettingsSection.NAVIGATION,
    R.string.settings_route_picker to SettingsSection.NAVIGATION,
    R.string.settings_toll_option to SettingsSection.NAVIGATION,
    R.string.settings_toll_warning to SettingsSection.NAVIGATION,
    R.string.settings_turn_arrows to SettingsSection.NAVIGATION,
    R.string.settings_turn_instruction_text to SettingsSection.NAVIGATION,
    R.string.settings_route_bar to SettingsSection.NAVIGATION,
    R.string.settings_route_bar_hide_empty to SettingsSection.NAVIGATION,
    R.string.settings_route_trail to SettingsSection.NAVIGATION,
    R.string.settings_route_line_width to SettingsSection.NAVIGATION,
    R.string.settings_turn_declutter to SettingsSection.PERFORMANCE,
    R.string.settings_category_chips to SettingsSection.MAP,
    R.string.settings_road_label to SettingsSection.NAVIGATION,
    R.string.settings_prefer_buttons to SettingsSection.NAVIGATION,
    R.string.settings_zoom_key_in to SettingsSection.NAVIGATION,
    R.string.settings_zoom_key_out to SettingsSection.NAVIGATION,
    R.string.settings_map_key_pan_up to SettingsSection.NAVIGATION,
    R.string.settings_map_key_pan_down to SettingsSection.NAVIGATION,
    R.string.settings_map_key_pan_left to SettingsSection.NAVIGATION,
    R.string.settings_map_key_pan_right to SettingsSection.NAVIGATION,
    R.string.settings_map_key_rotate_ccw to SettingsSection.NAVIGATION,
    R.string.settings_map_key_rotate_cw to SettingsSection.NAVIGATION,
    R.string.settings_map_key_select to SettingsSection.NAVIGATION,
    R.string.settings_map_keys_keypad to SettingsSection.NAVIGATION,
    R.string.settings_map_keys_crosshair to SettingsSection.NAVIGATION,
    R.string.settings_pip_turn_card to SettingsSection.NAVIGATION,
    R.string.settings_region_updates to SettingsSection.OFFLINE,
    R.string.settings_faster_auto to SettingsSection.NAVIGATION,
    R.string.settings_faster_auto_min to SettingsSection.NAVIGATION,
    R.string.settings_faster_offer_smaller to SettingsSection.NAVIGATION,
    R.string.settings_pause_in_bar to SettingsSection.NAVIGATION,
    R.string.settings_traffic_lights to SettingsSection.NAVIGATION,
    R.string.settings_nav_tap_places to SettingsSection.NAVIGATION,
    R.string.settings_vibrate_on_turns to SettingsSection.NAVIGATION,
    R.string.settings_bike_safe to SettingsSection.NAVIGATION,
    R.string.settings_confirm_end_nav to SettingsSection.NAVIGATION,
    R.string.settings_speed_display to SettingsSection.NAVIGATION,
    R.string.settings_speed_upcoming to SettingsSection.NAVIGATION,
    R.string.settings_speeding_alert to SettingsSection.NAVIGATION,
    R.string.settings_limit_drop_alert to SettingsSection.NAVIGATION,
    R.string.settings_puck_size to SettingsSection.NAVIGATION,
    R.string.settings_puck_style to SettingsSection.NAVIGATION,
    R.string.settings_demo_drive to SettingsSection.DIAGNOSTICS,
    R.string.settings_trip_auto_clear to SettingsSection.DIAGNOSTICS,
    R.string.settings_sim_location to SettingsSection.DIAGNOSTICS,
    R.string.settings_parking_history to SettingsSection.SAVED_PLACES,
    R.string.settings_saved_routes to SettingsSection.SAVED_PLACES,
    R.string.settings_backup_title to SettingsSection.BACKUP,
    // Voice
    R.string.settings_spoken_directions to SettingsSection.VOICE,
    R.string.settings_spoken_road_names to SettingsSection.VOICE,
    R.string.settings_spoken_detail to SettingsSection.VOICE,
    R.string.settings_voice_volume to SettingsSection.VOICE,
    R.string.settings_voice_bluetooth to SettingsSection.VOICE,
    R.string.settings_voice_library to SettingsSection.VOICE,
    R.string.settings_voice_advanced to SettingsSection.VOICE,
    R.string.settings_voice_test to SettingsSection.VOICE,
    // Android Auto
    R.string.settings_android_auto to SettingsSection.ANDROID_AUTO,
    R.string.car_check_unknown_title to SettingsSection.ANDROID_AUTO,
    R.string.car_screen_group to SettingsSection.ANDROID_AUTO,
    R.string.settings_car_lanes to SettingsSection.ANDROID_AUTO,
    R.string.settings_car_route_bar to SettingsSection.ANDROID_AUTO,
    R.string.settings_car_speed to SettingsSection.ANDROID_AUTO,
    R.string.car_phone_map_setting to SettingsSection.ANDROID_AUTO,
    // Search
    R.string.settings_voice_search_toggle to SettingsSection.SEARCH,
    R.string.settings_contacts_search to SettingsSection.SEARCH,
    R.string.settings_quick_chips to SettingsSection.SEARCH,
    R.string.settings_other_locations_auto to SettingsSection.SEARCH,
    R.string.settings_open_now_default to SettingsSection.SEARCH,
    R.string.settings_open_soon to SettingsSection.SEARCH,
    R.string.settings_result_tap_zoom to SettingsSection.SEARCH,
    R.string.whatsnew_show_after_updates to SettingsSection.ABOUT,
    R.string.settings_asr_engines_title to SettingsSection.SEARCH,
    R.string.settings_voice_search_engine_title to SettingsSection.SEARCH,
    // Offline
    R.string.settings_offline to SettingsSection.OFFLINE,
    R.string.settings_offline_places_with_downloads to SettingsSection.OFFLINE,
    R.string.settings_offline_route_strip to SettingsSection.OFFLINE,
    R.string.settings_clear_map_cache to SettingsSection.OFFLINE,
    R.string.settings_delete_offline_all to SettingsSection.OFFLINE,
    R.string.settings_offline_map_area to SettingsSection.OFFLINE,
    R.string.settings_offline_cached_places to SettingsSection.OFFLINE,
    R.string.settings_storage_title to SettingsSection.OFFLINE,
    R.string.settings_downloaded_title to SettingsSection.OFFLINE,
    R.string.settings_routing_regions to SettingsSection.OFFLINE,
    // Saved places
    R.string.settings_export to SettingsSection.SAVED_PLACES,
    R.string.settings_import to SettingsSection.SAVED_PLACES,
    R.string.mapscreen_section_lists to SettingsSection.SAVED_PLACES,
    // Privacy
    R.string.settings_privacy_button to SettingsSection.PRIVACY,
    R.string.settings_google_free to SettingsSection.PRIVACY,
    R.string.settings_google_uses to SettingsSection.PRIVACY,
    R.string.settings_google_free_links to SettingsSection.PRIVACY,
    R.string.settings_maps_links to SettingsSection.PRIVACY,
    R.string.settings_storage to SettingsSection.OFFLINE,
    R.string.settings_live_rechecks to SettingsSection.NAVIGATION,
    R.string.settings_google_session to SettingsSection.PRIVACY,
    R.string.settings_block_google_telemetry to SettingsSection.PRIVACY,
    R.string.settings_google_usage to SettingsSection.PRIVACY,
    R.string.settings_clear_history to SettingsSection.PRIVACY,
    // Diagnostics
    R.string.settings_share_diagnostics to SettingsSection.DIAGNOSTICS,
    R.string.settings_diag_redact to SettingsSection.DIAGNOSTICS,
    R.string.settings_name_trips to SettingsSection.DIAGNOSTICS,
    R.string.settings_texture_render to SettingsSection.PERFORMANCE,
    R.string.settings_speech_preload to SettingsSection.PERFORMANCE,
    R.string.settings_full_place_load to SettingsSection.PERFORMANCE,
    R.string.settings_performance to SettingsSection.PERFORMANCE,
    R.string.settings_save_trips to SettingsSection.DIAGNOSTICS,
    R.string.settings_building_debug to SettingsSection.DIAGNOSTICS,
    R.string.settings_nav_trace to SettingsSection.DIAGNOSTICS,
    R.string.settings_gyro_turn to SettingsSection.DIAGNOSTICS,
    R.string.settings_places_source to SettingsSection.PLACES,
    R.string.settings_cameras_group to SettingsSection.NAVIGATION,
    R.string.voice_capture_examples_title to SettingsSection.SEARCH,
    // About
    R.string.settings_support to SettingsSection.ABOUT,
    R.string.settings_version to SettingsSection.ABOUT,
    R.string.settings_update_auto to SettingsSection.ABOUT,
    R.string.settings_update_channel to SettingsSection.ABOUT,
    R.string.settings_update_check_now to SettingsSection.ABOUT,
    R.string.keep_updating_title to SettingsSection.ABOUT,
)
