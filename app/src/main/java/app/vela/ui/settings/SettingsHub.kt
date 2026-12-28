package app.vela.ui.settings

import app.vela.ui.icons.SymOutlined

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.focusRequester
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
 * The list Settings opens on: eight rows ([HubRows]), some of them pages that list other pages
 * ([HubGroups]). The search is behind the icon in the bar; a match opens its page with the row lit up.
 *
 * D-pad: each row is one focus stop; coming back from a page puts the focus on the row it was opened
 * from ([returnTo]), since Compose's own recovery is not reliable when the focused tree unmounts.
 */
@Composable
internal fun SettingsHub(
    state: MapUiState,
    returnTo: SettingsSection?,
    onOpen: (SettingsSection, String?) -> Unit, // the matched row label for a search result, else null
    onBack: () -> Unit,
) {
    val returnFocus = remember { FocusRequester() }
    val searchFocus = remember { FocusRequester() }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    SettingsScaffold(
        title = stringResource(R.string.settings_title),
        onBack = onBack,
        autoFocusBack = returnTo == null,
        hub = true,
        onHubSearch = { searchOpen = !searchOpen; if (!searchOpen) searchQuery = "" },
    ) { topRow ->
        if (searchOpen) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                singleLine = true,
                shape = androidx.compose.foundation.shape.CircleShape,
                colors = settingsFieldColors(),
                placeholder = { Text(stringResource(R.string.settings_search_hint)) },
                leadingIcon = { Icon(SymOutlined.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                // The top control while it shows: Back routes its DOWN here, and UP and DOWN leave the field.
                modifier = topRow.fillMaxWidth().padding(vertical = 4.dp).focusRequester(searchFocus).dpadFieldEscape(),
            )
            LaunchedEffect(Unit) { runCatching { searchFocus.requestFocus() } }
        }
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
            SettingsSection.PRIVACY to stringResource(R.string.settings_location_privacy),
            SettingsSection.PERFORMANCE to stringResource(R.string.settings_performance),
            SettingsSection.DIAGNOSTICS to stringResource(R.string.settings_diagnostics),
            SettingsSection.BACKUP to stringResource(R.string.settings_backup_title),
            SettingsSection.ABOUT to stringResource(R.string.settings_about_terms),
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
                        .dpadClickable { searchQuery = ""; searchOpen = false; onOpen(section, label) }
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
        HubRows.forEachIndexed { i, row ->
            val highlight = row.highlightRes?.let { stringResource(it) }
            HubRow(
                icon = row.icon,
                title = stringResource(row.titleRes),
                subtitle = pageRowSubtitle(row, state),
                modifier = (if (i == 0 && !searchOpen) topRow else Modifier)
                    .then(if (row.section == returnTo && LocalSettingsPageActive.current) Modifier.dpadAutoFocus(returnFocus) else Modifier),
                onClick = { onOpen(row.section, highlight) },
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** A row that opens a page: an icon in a circle, a title and one line on what is there. */
@Composable
internal fun HubRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = hubColors()
    Row(
        modifier
            .fillMaxWidth()
            .dpadHighlight(DpadShape(16.dp))
            .dpadClickable(onClick = onClick)
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(colors.circle), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = colors.ink, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.width(20.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = colors.ink)
            if (subtitle.isNotEmpty()) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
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
