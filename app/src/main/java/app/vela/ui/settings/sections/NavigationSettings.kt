package app.vela.ui.settings.sections

import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.feedback.Haptics
import app.vela.core.model.TravelMode
import app.vela.ui.map.MapViewModel
import app.vela.ui.settings.GroupDivider
import app.vela.ui.settings.settingsAnchor
import app.vela.ui.settings.Hint
import app.vela.ui.settings.SelectableRow
import app.vela.ui.settings.SettingsGroup
import app.vela.ui.settings.SettingsScaffold
import app.vela.ui.settings.ToggleRow
import app.vela.ui.dpadHighlight
import app.vela.ui.map.NavFraming
import app.vela.ui.dpadRowSibling
import androidx.compose.foundation.shape.RoundedCornerShape as DpadShape

/** Navigation sub-screen: guidance toggles, vibrate chips, cameras, live re-checks. Parking
 *  history moved to Saved places and the demo modes to Diagnostics (2026-09-17). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun NavigationSettingsScreen(vm: MapViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE) }
    SettingsScaffold(stringResource(R.string.settings_navigation), onBack) { topRow ->
        Spacer(Modifier.height(4.dp))
        var keepAwake by remember { mutableStateOf(prefs.getBoolean("keep_screen_on_nav", true)) }
        SettingsGroup {
        ToggleRow(
            label = stringResource(R.string.settings_keep_screen_on),
            checked = keepAwake,
            onCheckedChange = {
                keepAwake = it
                prefs.edit().putBoolean("keep_screen_on_nav", it).apply()
            },
            hint = stringResource(R.string.settings_keep_screen_on_hint),
            // The top focusable control: Back routes its DOWN here, UP from here goes back to Back.
            switchModifier = topRow,
        )
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_lock_screen_nav),
            checked = app.vela.ui.LockScreenNav.on.value,
            onCheckedChange = { app.vela.ui.LockScreenNav.set(context, it) },
            hint = stringResource(R.string.settings_lock_screen_nav_hint),
        )
        // Lighting the screen for a turn shows the route only over the lock screen, so it hides
        // with the switch above.
        if (app.vela.ui.LockScreenNav.on.value) {
            ToggleRow(
                label = stringResource(R.string.settings_wake_for_turns),
                checked = app.vela.ui.LockScreenNav.wake.value,
                onCheckedChange = { app.vela.ui.LockScreenNav.setWake(context, it) },
                hint = stringResource(R.string.settings_wake_for_turns_hint),
            )
        }

        PowerSavingRows(context)

        // Which route chooser Directions opens. The Google-style picker graduated from an
        // experiment to the default on 2026-09-18; the classic panel stays one toggle away.
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_route_picker),
            checked = app.vela.ui.RoutePicker.googleStyle.value,
            onCheckedChange = { app.vela.ui.RoutePicker.set(context, it) },
            hint = stringResource(R.string.settings_route_picker_hint),
        )
        GroupDivider()
        NoTollRouteRow()
        ToggleRow(
            label = stringResource(R.string.settings_toll_transponder),
            checked = app.vela.ui.TollTransponder.on.value,
            onCheckedChange = { app.vela.ui.TollTransponder.set(context, it) },
            hint = stringResource(R.string.settings_toll_transponder_hint),
        )
        // Asks before a drive with tolls starts (issue #909), off by default.
        ToggleRow(
            label = stringResource(R.string.settings_toll_warning),
            checked = app.vela.ui.TollWarning.on.value,
            onCheckedChange = { app.vela.ui.TollWarning.set(context, it) },
            hint = stringResource(R.string.settings_toll_warning_hint),
        )

        // Route bar (issue #228). Off by default: it is extra chrome on the nav screen, and the
        // congestion color already on the route line covers some of the same ground.
        GroupDivider()
        // Arrows on the route at the turns ahead (issue #804), on by default.
        ToggleRow(
            label = stringResource(R.string.settings_turn_arrows),
            checked = app.vela.ui.TurnArrows.on.value,
            onCheckedChange = { app.vela.ui.TurnArrows.set(context, it) },
            hint = stringResource(R.string.settings_turn_arrows_hint),
        )
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_route_bar),
            checked = app.vela.ui.RouteBarPref.on.value,
            onCheckedChange = { vm.setRouteBar(it) },
            hint = stringResource(R.string.settings_route_bar_hint),
        )
        if (app.vela.ui.RouteBarPref.on.value) {
            // Off by default: a bar the driver turned on stays visible (issue #1058).
            GroupDivider()
            ToggleRow(
                label = stringResource(R.string.settings_route_bar_hide_empty),
                checked = app.vela.ui.RouteBarPref.hideEmpty.value,
                onCheckedChange = { vm.setRouteBarHideEmpty(it) },
                hint = stringResource(R.string.settings_route_bar_hide_empty_hint),
            )
        }
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_nav_north_up),
            checked = app.vela.ui.NavNorthUp.on.value,
            onCheckedChange = { app.vela.ui.NavNorthUp.set(context, it) },
            hint = stringResource(R.string.settings_nav_north_up_hint),
        )
        // Zoom to the next turn (issue #781): heading-up only, the camera pulls out until the next
        // maneuver sits under the turn card (NavFraming, SPEC 4.7).
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_zoom_to_turn),
            checked = app.vela.ui.ZoomToTurn.on.value,
            onCheckedChange = { app.vela.ui.ZoomToTurn.set(context, it) },
            hint = stringResource(R.string.settings_zoom_to_turn_hint),
        )
        // The old turn toward a far turn (#1122), off by default: heading-up matches Google.
        if (app.vela.ui.ZoomToTurn.on.value) {
            ToggleRow(
                label = stringResource(R.string.settings_zoom_to_turn_yaw),
                checked = app.vela.ui.ZoomToTurn.turn.value,
                onCheckedChange = { app.vela.ui.ZoomToTurn.setTurn(context, it) },
                hint = stringResource(R.string.settings_zoom_to_turn_yaw_hint),
            )
        }
        // How far out it may go (issue #781): three floors as chips, the pick kept on its own.
        if (app.vela.ui.ZoomToTurn.on.value) {
            androidx.compose.foundation.layout.Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(stringResource(R.string.settings_zoom_to_turn_floor), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                    val floorFocus = remember { List(3) { FocusRequester() } }
                    val picked = app.vela.ui.ZoomToTurn.floor.value.takeIf { it > 0.0 } ?: NavFraming.ZOOM_TURN_MIN
                    listOf(
                        R.string.settings_zoom_to_turn_floor_town,
                        R.string.settings_zoom_to_turn_floor_region,
                        R.string.settings_zoom_to_turn_floor_far,
                    ).forEachIndexed { i, label ->
                        val value = app.vela.ui.ZoomToTurn.FLOORS[i]
                        FilterChip(
                            selected = picked == value,
                            onClick = { app.vela.ui.ZoomToTurn.setFloor(context, value) },
                            label = { Text(stringResource(label)) },
                            shape = CircleShape,
                            modifier = Modifier.dpadHighlight(CircleShape).dpadRowSibling(floorFocus, i),
                        )
                    }
                }
                Hint(stringResource(R.string.settings_zoom_to_turn_floor_hint))
            }
        }
        // Road numbers first (issue #836): a numbered road goes by its number on the pill, the car
        // screen and the directions, instead of a dedication name no sign shows.
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_road_numbers),
            checked = app.vela.ui.RoadNumbers.on.value,
            onCheckedChange = { app.vela.ui.RoadNumbers.set(context, it) },
            hint = stringResource(R.string.settings_road_numbers_hint),
        )
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_route_trail),
            checked = app.vela.ui.RouteTrail.on.value,
            onCheckedChange = { app.vela.ui.RouteTrail.set(context, it) },
            hint = stringResource(R.string.settings_route_trail_hint),
        )

        // Bike routing preference (issue #401): safety over speed, on by default.
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_bike_safe),
            checked = app.vela.ui.BikeSafe.on.value,
            onCheckedChange = { app.vela.ui.BikeSafe.set(context, it) },
            hint = stringResource(R.string.settings_bike_safe_hint),
        )
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_prefer_buttons),
            checked = app.vela.ui.PreferButtons.on.value,
            onCheckedChange = { app.vela.ui.PreferButtons.set(context, it) },
            hint = stringResource(R.string.settings_prefer_buttons_hint),
        )
        GroupDivider()
        MapKeyRows()
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_pip_turn_card),
            checked = app.vela.ui.PipTurnCard.on.value,
            onCheckedChange = { app.vela.ui.PipTurnCard.set(context, it) },
            hint = stringResource(R.string.settings_pip_turn_card_hint),
        )
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_faster_auto),
            checked = app.vela.ui.FasterRouteAuto.accept.value,
            onCheckedChange = { app.vela.ui.FasterRouteAuto.set(context, it) },
            hint = stringResource(R.string.settings_faster_auto_hint),
        )
        // The least saving an unanswered offer is taken for (issue #1029), hidden with the switch.
        if (app.vela.ui.FasterRouteAuto.accept.value) {
            androidx.compose.foundation.layout.Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(stringResource(R.string.settings_faster_auto_min), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                    val minFocus = remember { List(app.vela.ui.FasterRouteAuto.MIN_SAVE_CHOICES.size) { FocusRequester() } }
                    app.vela.ui.FasterRouteAuto.MIN_SAVE_CHOICES.forEachIndexed { i, minutes ->
                        FilterChip(
                            selected = app.vela.ui.FasterRouteAuto.minSave.value == minutes,
                            onClick = { app.vela.ui.FasterRouteAuto.setMinSave(context, minutes) },
                            // The minutes print as the offer card prints its saving.
                            label = {
                                Text(
                                    if (minutes == 0) stringResource(R.string.settings_faster_auto_min_any)
                                    else app.vela.ui.formatDuration(minutes * 60.0)
                                )
                            },
                            shape = CircleShape,
                            modifier = Modifier.dpadHighlight(CircleShape).dpadRowSibling(minFocus, i),
                        )
                    }
                }
            }
            // Under a minimum, smaller savings are left out unless asked for (#1029).
            if (app.vela.ui.FasterRouteAuto.minSave.value > 0) {
                ToggleRow(
                    label = stringResource(R.string.settings_faster_offer_smaller),
                    checked = app.vela.ui.FasterRouteAuto.offerSmaller.value,
                    onCheckedChange = { app.vela.ui.FasterRouteAuto.setOfferSmaller(context, it) },
                    hint = stringResource(R.string.settings_faster_auto_min_hint),
                )
            }
        }
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_pause_in_bar),
            checked = app.vela.ui.PauseInBar.on.value,
            onCheckedChange = { app.vela.ui.PauseInBar.set(context, it) },
            // With Prefer buttons on the bar carries the step-list button as well, so say so.
            hint = stringResource(
                if (app.vela.ui.PreferButtons.on.value) R.string.settings_pause_in_bar_hint_buttons
                else R.string.settings_pause_in_bar_hint
            ),
        )
        }
        Spacer(Modifier.height(12.dp))
        SettingsGroup {
        // The words on the drive's turn card (#1008), on by default. The voice is separate.
        ToggleRow(
            label = stringResource(R.string.settings_turn_instruction_text),
            checked = app.vela.ui.TurnInstructionText.show.value,
            onCheckedChange = { app.vela.ui.TurnInstructionText.set(context, it) },
            hint = stringResource(R.string.settings_turn_instruction_text_hint),
        )
        GroupDivider()
        Text(
            stringResource(R.string.settings_road_label),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp),
        )
        listOf(
            app.vela.ui.RoadLabel.BAR to stringResource(R.string.settings_road_label_bar),
            app.vela.ui.RoadLabel.IN_BAR to stringResource(R.string.settings_road_label_inbar),
            app.vela.ui.RoadLabel.PUCK to stringResource(R.string.settings_road_label_puck),
            app.vela.ui.RoadLabel.OFF to stringResource(R.string.settings_road_label_off),
        ).forEach { (id, label) ->
            SelectableRow(
                label = label,
                selected = app.vela.ui.RoadLabel.mode.value == id,
                onClick = { app.vela.ui.RoadLabel.set(context, id) },
            )
        }
        Hint(stringResource(R.string.settings_road_label_hint))

        // Route line thickness (issue #1125): Normal unless picked; the car screen follows it.
        GroupDivider()
        Text(
            stringResource(R.string.settings_route_line_width),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.settingsAnchor(stringResource(R.string.settings_route_line_width)).padding(start = 20.dp, top = 12.dp, bottom = 4.dp),
        )
        listOf(
            app.vela.ui.RouteLineWidth.NORMAL to stringResource(R.string.settings_route_line_width_normal),
            app.vela.ui.RouteLineWidth.THICK to stringResource(R.string.settings_route_line_width_thick),
            app.vela.ui.RouteLineWidth.EXTRA to stringResource(R.string.settings_route_line_width_extra),
        ).forEach { (id, label) ->
            SelectableRow(
                label = label,
                selected = app.vela.ui.RouteLineWidth.size.value == id,
                onClick = { app.vela.ui.RouteLineWidth.set(context, id) },
            )
        }
        Hint(stringResource(R.string.settings_route_line_width_hint))

        // Arrow size + colors (issue #344): bigger targets for aging eyes, and a white disc so
        // the puck does not blend into the blue route line.
        GroupDivider()
        Text(
            stringResource(R.string.settings_puck_size),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.settingsAnchor(stringResource(R.string.settings_puck_size)).padding(start = 20.dp, top = 12.dp, bottom = 4.dp),
        )
        listOf(
            app.vela.ui.PuckStyle.SIZE_NORMAL to stringResource(R.string.settings_puck_size_normal),
            app.vela.ui.PuckStyle.SIZE_LARGE to stringResource(R.string.settings_puck_size_large),
            app.vela.ui.PuckStyle.SIZE_XL to stringResource(R.string.settings_puck_size_xl),
        ).forEach { (id, label) ->
            SelectableRow(
                label = label,
                selected = app.vela.ui.PuckStyle.size.value == id,
                onClick = { app.vela.ui.PuckStyle.setSize(context, id) },
            )
        }
        if (app.vela.ui.PuckStyle.shape.value == app.vela.ui.PuckStyle.SHAPE_ARROW) {
        GroupDivider()
        Text(
            stringResource(R.string.settings_puck_style),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.settingsAnchor(stringResource(R.string.settings_puck_style)).padding(start = 20.dp, top = 12.dp, bottom = 4.dp),
        )
        listOf(
            app.vela.ui.PuckStyle.STYLE_BLUE to stringResource(R.string.settings_puck_style_blue),
            app.vela.ui.PuckStyle.STYLE_WHITE to stringResource(R.string.settings_puck_style_white),
        ).forEach { (id, label) ->
            SelectableRow(
                label = label,
                selected = app.vela.ui.PuckStyle.style.value == id,
                onClick = { app.vela.ui.PuckStyle.setStyle(context, id) },
            )
        }
        }

        // The nav icon (discussion #611): the arrow above, or a car in one of a few colors.
        GroupDivider()
        Text(
            stringResource(R.string.settings_puck_shape),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(start = 20.dp, top = 12.dp),
        )
        Text(
            stringResource(R.string.settings_puck_shape_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
        )
        app.vela.ui.map.PuckPicker.SHAPES.forEach { (id, labelRes) ->
            SelectableRow(
                label = stringResource(labelRes),
                selected = app.vela.ui.PuckStyle.shape.value == id,
                onClick = { app.vela.ui.PuckStyle.setShape(context, id) },
            )
        }
        // What the drive will show, drawn by the same code.
        val puckKey = app.vela.ui.PuckStyle.key()
        val puckPreview = androidx.compose.runtime.remember(puckKey) {
            // The alternatives preview as the 3D model they drive as; the arrow as it is drawn now.
            val shape = app.vela.ui.PuckStyle.shape.value
            if (shape == app.vela.ui.PuckStyle.SHAPE_ARROW) app.vela.ui.map.navPuckBitmap().asImageBitmap()
            else app.vela.ui.map.puckPreviewBitmap(shape, app.vela.ui.PuckStyle.carColor.value, 202).asImageBitmap()
        }
        androidx.compose.foundation.Image(
            puckPreview, contentDescription = null,
            modifier = Modifier.padding(start = 20.dp, top = 4.dp).size(64.dp),
        )
        if (app.vela.ui.PuckStyle.isCar()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                app.vela.ui.map.PuckPicker.CAR_COLORS.forEach { (id, label) ->
                    FilterChip(
                        selected = app.vela.ui.PuckStyle.carColor.value == id,
                        onClick = { app.vela.ui.PuckStyle.setCarColor(context, id) },
                        label = { Text(stringResource(label)) },
                        shape = CircleShape,
                        modifier = Modifier.dpadHighlight(CircleShape),
                    )
                }
            }
        }

        var trafficLights by remember { mutableStateOf(prefs.getBoolean("nav_traffic_lights", app.vela.ui.map.NAV_TRAFFIC_LIGHTS_DEFAULT)) }
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_nav_tap_places),
            checked = app.vela.ui.MapPoiPrefs.navTapPlaces.value,
            onCheckedChange = { app.vela.ui.MapPoiPrefs.setNavTapPlaces(context, it) },
            hint = stringResource(R.string.settings_nav_tap_places_hint),
        )
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_traffic_lights),
            checked = trafficLights,
            onCheckedChange = {
                trafficLights = it
                prefs.edit().putBoolean("nav_traffic_lights", it).apply()
            },
            hint = stringResource(R.string.settings_traffic_lights_hint),
        )
        // Ask before ending a drive (issue #624), off by default.
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_confirm_end_nav),
            checked = app.vela.ui.NavEndConfirm.on.value,
            onCheckedChange = { app.vela.ui.NavEndConfirm.set(context, it) },
            hint = stringResource(R.string.settings_confirm_end_nav_hint),
        )
        // The speed + limit badge, phone and car (issue #625). On by default; a dash that shows
        // both already makes it clutter. The car-only switches are on the Android Auto page.
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_speed_display),
            checked = app.vela.ui.SpeedDisplay.on.value,
            onCheckedChange = {
                app.vela.ui.SpeedDisplay.set(context, it)
                vm.refreshUpcomingSpeedLimit()
            },
            hint = stringResource(R.string.settings_speed_display_hint),
        )
        if (app.vela.ui.SpeedDisplay.on.value) {
            val upcomingOn = app.vela.ui.SpeedDisplay.upcomingOn.value
            ToggleRow(
                label = stringResource(R.string.settings_speed_upcoming),
                checked = upcomingOn,
                onCheckedChange = {
                    app.vela.ui.SpeedDisplay.setUpcoming(context, it)
                    vm.refreshUpcomingSpeedLimit()
                },
                hint = stringResource(R.string.settings_speed_upcoming_hint),
            )
            if (upcomingOn) {
                val distM = app.vela.ui.SpeedDisplay.upcomingMeters.value
                androidx.compose.foundation.layout.Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(
                        stringResource(R.string.settings_speed_upcoming_distance, app.vela.ui.formatDistance(distM.toDouble())),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    androidx.compose.material3.Slider(
                        value = distM.toFloat(),
                        onValueChange = {
                            val stepped = (kotlin.math.round(it / 50f) * 50f).toInt()
                            if (stepped != app.vela.ui.SpeedDisplay.upcomingMeters.value) {
                                app.vela.ui.SpeedDisplay.setUpcomingMeters(context, stepped)
                                vm.refreshUpcomingSpeedLimit()
                            }
                        },
                        valueRange = 100f..1000f,
                        steps = 17,
                        modifier = Modifier
                            .onKeyEvent { ev ->
                                if (ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight) {
                                    if (ev.type == KeyEventType.KeyDown) {
                                        val cur = app.vela.ui.SpeedDisplay.upcomingMeters.value
                                        val delta = if (ev.key == Key.DirectionRight) 50 else -50
                                        val next = (cur + delta).coerceIn(100, 1000)
                                        if (next != cur) {
                                            app.vela.ui.SpeedDisplay.setUpcomingMeters(context, next)
                                            vm.refreshUpcomingSpeedLimit()
                                        }
                                    }
                                    true
                                } else false
                            }
                            .dpadHighlight(DpadShape(12.dp)),
                    )
                }
            }
        }
        // Over-the-limit voice alert (issue #404): its own opt-in, off by default. Sits with the
        // other spoken extras; the timing is in :core SpeedingAlerts.
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_speeding_alert),
            checked = app.vela.ui.SpeedingAlert.on.value,
            onCheckedChange = { app.vela.ui.SpeedingAlert.set(context, it) },
            hint = stringResource(R.string.settings_speeding_alert_hint),
        )
        // Warning before the posted limit ahead drops sharply (issue #857): off by default, with
        // the size of drop and the voice nested under it. The logic is in :core LimitDrops.
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_limit_drop_alert),
            checked = app.vela.ui.LimitDropAlert.on.value,
            onCheckedChange = { app.vela.ui.LimitDropAlert.set(context, it) },
            hint = stringResource(R.string.settings_limit_drop_alert_hint),
        )
        if (app.vela.ui.LimitDropAlert.on.value) {
            androidx.compose.foundation.layout.Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(stringResource(R.string.settings_limit_drop_min), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                    val dropFocus = remember { List(app.vela.ui.LimitDropAlert.KMH.size) { FocusRequester() } }
                    val values = if (app.vela.ui.Units.imperial.value) app.vela.ui.LimitDropAlert.MPH else app.vela.ui.LimitDropAlert.KMH
                    val unit = if (app.vela.ui.Units.imperial.value) "mph" else "km/h"
                    values.forEachIndexed { i, v ->
                        FilterChip(
                            selected = app.vela.ui.LimitDropAlert.level.intValue == i,
                            onClick = { app.vela.ui.LimitDropAlert.setLevel(context, i) },
                            label = { Text("$v $unit") },
                            shape = CircleShape,
                            modifier = Modifier.dpadHighlight(CircleShape).dpadRowSibling(dropFocus, i),
                        )
                    }
                }
            }
            ToggleRow(
                label = stringResource(R.string.settings_limit_drop_voice),
                checked = app.vela.ui.LimitDropAlert.voice.value,
                onCheckedChange = { app.vela.ui.LimitDropAlert.setVoice(context, it) },
                hint = stringResource(R.string.settings_limit_drop_voice_hint),
            )
        }
        }

        SettingsGroup {
        androidx.compose.foundation.layout.Column(Modifier.padding(horizontal = 16.dp)) {
        Text(stringResource(R.string.settings_vibrate_on_turns), style = MaterialTheme.typography.bodyMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, modifier = Modifier.padding(top = 2.dp))
        // One chip per travel mode (was four stacked switch rows - a lot of vertical space
        // for a setting most people touch once). Selected = that mode vibrates at turns.
        // FlowRow, not a scrollable Row: on a narrow screen / low density the fourth chip
        // rendered partially cut with no hint that the row scrolls (user report, 2026-07-16) -
        // wrapping onto a second line keeps every chip fully visible instead.
        androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // The ROOT swallows bare LEFT/RIGHT (SettingsScaffold), so this horizontal row drives
            // its OWN LEFT/RIGHT via FocusRequesters - requestFocus (not moveFocus) never clears at
            // the ends, and consuming the key stops it reaching the root swallow.
            val chipFocus = remember { List(4) { FocusRequester() } }
            listOf(
                TravelMode.DRIVE to stringResource(R.string.settings_mode_driving),
                TravelMode.WALK to stringResource(R.string.settings_mode_walking),
                TravelMode.BICYCLE to stringResource(R.string.settings_mode_cycling),
                TravelMode.TRANSIT to stringResource(R.string.settings_mode_transit),
            ).forEachIndexed { i, (mode, label) ->
                var on by remember(mode) {
                    val default = if (!prefs.getBoolean(Haptics.KEY, true)) false else Haptics.defaultFor(mode)
                    mutableStateOf(prefs.getBoolean(Haptics.keyFor(mode), default))
                }
                FilterChip(
                    selected = on,
                    onClick = {
                        on = !on
                        prefs.edit().putBoolean(Haptics.keyFor(mode), on).apply()
                    },
                    label = { Text(label) },
                    shape = androidx.compose.foundation.shape.CircleShape,
                    modifier = Modifier
                        .dpadHighlight(androidx.compose.foundation.shape.CircleShape)
                        .focusRequester(chipFocus[i])
                        .onKeyEvent { ev ->
                            if (ev.key == Key.DirectionRight || ev.key == Key.DirectionLeft) {
                                if (ev.type == KeyEventType.KeyDown) {
                                    if (ev.key == Key.DirectionRight && i < chipFocus.lastIndex) chipFocus[i + 1].requestFocus()
                                    if (ev.key == Key.DirectionLeft && i > 0) chipFocus[i - 1].requestFocus()
                                }
                                true
                            } else {
                                false
                            }
                        },
                )
            }
        }
        Hint(stringResource(R.string.settings_vibrate_hint))
        }
        }

        Spacer(Modifier.height(8.dp))
        // What a location link from another app does (discussion #640).
        SettingsGroup(title = stringResource(R.string.settings_link_action)) {
            listOf(
                app.vela.ui.LinkAction.PLACE to R.string.settings_link_action_place,
                app.vela.ui.LinkAction.DIRECTIONS to R.string.settings_link_action_directions,
                app.vela.ui.LinkAction.START to R.string.settings_link_action_start,
            ).forEachIndexed { i, (key, label) ->
                if (i > 0) GroupDivider()
                SelectableRow(
                    label = stringResource(label),
                    selected = app.vela.ui.LinkAction.mode.value == key,
                    onClick = { app.vela.ui.LinkAction.set(context, key) },
                )
            }
        }
        Hint(stringResource(R.string.settings_link_action_hint))
        Spacer(Modifier.height(8.dp))
        CameraSettingsGroup()
        Spacer(Modifier.height(8.dp))
        SettingsGroup(title = stringResource(R.string.settings_road_alerts_group)) {
            ToggleRow(
                label = stringResource(R.string.settings_bridge_openings),
                checked = app.vela.ui.BridgeAlert.on.value,
                onCheckedChange = { app.vela.ui.BridgeAlert.set(context, it) },
                hint = stringResource(R.string.settings_bridge_openings_hint),
            )
        }
        Spacer(Modifier.height(8.dp))
        LiveRechecksGroup(vm)
        Spacer(Modifier.height(8.dp))
        SettingsGroup {
            ToggleRow(
                label = stringResource(R.string.settings_fused_position),
                checked = app.vela.ui.FreeFused.on.value,
                onCheckedChange = { app.vela.ui.FreeFused.set(context, it) },
                hint = stringResource(R.string.settings_fused_position_hint),
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** The drive's power saving screen and its ways in, and the map's frame rate, which works without it. */
@Composable
private fun PowerSavingRows(context: android.content.Context) {
    val saving = app.vela.ui.PowerSaving
    GroupDivider()
    ToggleRow(
        label = stringResource(R.string.settings_power_saving),
        checked = saving.on.value,
        onCheckedChange = { saving.set(context, it) },
        hint = stringResource(R.string.settings_power_saving_hint),
    )
    if (saving.on.value) {
        ToggleRow(
            label = stringResource(R.string.settings_power_saving_button),
            checked = saving.showButton.value,
            onCheckedChange = { saving.setShowButton(context, it) },
            hint = stringResource(R.string.settings_power_saving_button_hint),
        )
        ToggleRow(
            label = stringResource(R.string.settings_power_saving_key),
            checked = saving.powerKey.value,
            onCheckedChange = { saving.setPowerKey(context, it) },
            hint = stringResource(R.string.settings_power_saving_key_hint),
        )
        ChoiceRows(
            R.string.settings_power_saving_idle, R.string.settings_power_saving_idle_hint, saving.idleMs.longValue,
            listOf(
                0L to R.string.settings_power_saving_idle_off, 15_000L to R.string.settings_power_saving_idle_15s,
                30_000L to R.string.settings_power_saving_idle_30s, 60_000L to R.string.settings_power_saving_idle_1m,
                120_000L to R.string.settings_power_saving_idle_2m,
            ),
        ) { saving.setIdleMs(context, it) }
    }
    GroupDivider()
    ChoiceRows(
        R.string.settings_map_frame_rate, R.string.settings_map_frame_rate_hint, saving.frameRate.intValue,
        listOf(0 to R.string.settings_map_frame_rate_off, 1 to R.string.settings_map_frame_rate_nav, 2 to R.string.settings_map_frame_rate_all),
    ) { saving.setFrameRate(context, it) }
}

@Composable
private fun <T> ChoiceRows(title: Int, hint: Int, chosen: T, options: List<Pair<T, Int>>, onChoose: (T) -> Unit) {
    Text(stringResource(title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp))
    options.forEach { (value, label) -> SelectableRow(label = stringResource(label), selected = chosen == value, onClick = { onChoose(value) }) }
    Hint(stringResource(hint))
}
