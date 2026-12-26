package app.vela.ui.settings.sections

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.vela.R
import app.vela.car.CarCheck
import app.vela.car.CarReadiness
import app.vela.car.CarState
import app.vela.car.PlayServices
import app.vela.ui.DpadRingBox
import app.vela.ui.dpadClickable
import app.vela.ui.dpadHighlight // D-pad-only operation (docs/dpad.md)
import app.vela.ui.icons.Sym
import app.vela.ui.settings.GroupDivider
import app.vela.ui.settings.SettingsGroup
import app.vela.ui.settings.SettingsScaffold
import app.vela.ui.settings.ToggleRow
import app.vela.ui.settings.settingsAnchor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Settings > Android Auto (SPEC 10.6). Every phone gets "Car screen", the switches that change only
 * the car screen, then the switch that keeps the phone's map while a car screen is up
 * ([app.vela.ui.CarPhoneMap]). With `CarReadiness.enabled` the readiness check comes first
 * ([ReadinessGroups]), and the page waits for its read.
 */
@Composable
internal fun AndroidAutoSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val readiness = CarReadiness.enabled
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val resumed = lifecycle.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    // Read again each time the page resumes, so installing Android Auto shows on return. With the
    // switch off nothing is read.
    val check by produceState<CarCheck?>(null, resumed) {
        if (readiness && resumed) value = withContext(Dispatchers.IO) { CarReadiness.read(context) }
    }
    SettingsScaffold(stringResource(R.string.settings_android_auto), onBack) { topRow ->
        Spacer(Modifier.height(4.dp))
        if (readiness) {
            val c = check ?: return@SettingsScaffold
            ReadinessGroups(c, topRow)
        }
        // Keys and holders as they were under Settings > Navigation, so the choices and the
        // settings backup carry over. The first switch is the first focus stop with the check off.
        SettingsGroup(title = stringResource(R.string.car_screen_group)) {
            // Lane arrows on the car's turn card (issue #866), on by default; the car's own
            // settings have the same switch.
            ToggleRow(
                label = stringResource(R.string.settings_car_lanes),
                checked = app.vela.ui.CarLanes.on.value,
                onCheckedChange = { app.vela.ui.CarLanes.set(context, it) },
                hint = stringResource(R.string.settings_car_lanes_hint),
                switchModifier = if (readiness) Modifier else topRow,
            )
            // The road ahead bar on the car screen, off by default and apart from the phone's: in
            // the corner beside the car's cards it is narrow.
            GroupDivider()
            ToggleRow(
                label = stringResource(R.string.settings_car_route_bar),
                checked = app.vela.ui.RouteBarPref.carOn.value,
                onCheckedChange = { app.vela.ui.RouteBarPref.setCar(context, it) },
                hint = stringResource(R.string.settings_car_route_bar_hint),
            )
            GroupDivider()
            ToggleRow(
                label = stringResource(R.string.settings_car_day_night),
                checked = app.vela.ui.theme.AppTheme.carDayNightOverride.value,
                onCheckedChange = { app.vela.ui.theme.AppTheme.setCarDayNightOverride(context, it) },
                hint = stringResource(R.string.settings_car_day_night_hint),
            )
            // The car's own speed badge, off by default since the car has a speedometer. Shown
            // while Navigation > Show speed and speed limit is on, which governs the car's badge too.
            if (app.vela.ui.SpeedDisplay.on.value) {
                GroupDivider()
                ToggleRow(
                    label = stringResource(R.string.settings_car_speed),
                    checked = app.vela.ui.CarSpeed.on.value,
                    onCheckedChange = { app.vela.ui.CarSpeed.set(context, it) },
                    hint = stringResource(R.string.settings_car_speed_hint),
                )
            }
        }
        // The phone's map while a car screen is up (CarPhoneMap), off by default.
        SettingsGroup(title = stringResource(R.string.car_phone_group)) {
            ToggleRow(
                label = stringResource(R.string.car_phone_map_setting),
                checked = app.vela.ui.CarPhoneMap.alwaysOn.value,
                onCheckedChange = { app.vela.ui.CarPhoneMap.set(context, it) },
                hint = stringResource(R.string.car_phone_map_setting_hint),
            )
        }
        Spacer(Modifier.height(56.dp))
    }
}

/**
 * The readiness check, only with `CarReadiness.enabled`. Sandboxed Play and no Play get a note
 * first. A stock phone gets King Installer first, with what Vela reads itself ([CarReadiness.read]:
 * Android Auto installed, the install recorded as Play's) shown as done or not done, then Unknown
 * sources, which only Android Auto can see, and the update hold as steps described. Every phone
 * then gets the Android Auto replacements, the suggested one first, each with its own line.
 */
@Composable
private fun ReadinessGroups(c: CarCheck, topRow: Modifier) {
    val context = LocalContext.current.applicationContext
    // The first focus stop takes topRow: the note where there is one, else King Installer,
    // which leads on a stock phone. The replacements come after it there, first elsewhere.
    val note = when (c.state) {
        CarState.SANDBOXED -> R.string.car_check_sandboxed_title to R.string.car_check_sandboxed_body
        CarState.NO_PLAY -> R.string.car_check_no_play_title to R.string.car_check_no_play_body
        else -> null
    }
    if (note != null) {
        SettingsGroup {
            CheckRow(Sym.Warning, false, stringResource(note.first), stringResource(note.second), topRow)
        }
    }
    val stock = c.play == PlayServices.SYSTEM
    if (stock) {
        SettingsGroup(title = stringResource(R.string.car_check_listing_title)) {
            CheckRow(
                Sym.Info, false, stringResource(R.string.car_check_king_title), stringResource(R.string.car_check_king_body),
                if (note == null) topRow else Modifier,
            )
            GroupDivider()
            if (c.autoInstalled) {
                CheckRow(Sym.CheckCircle, true, stringResource(R.string.car_check_auto_yes), null)
            } else {
                CheckRow(Sym.RadioButtonUnchecked, false, stringResource(R.string.car_check_auto_no), stringResource(R.string.car_check_auto_no_body))
            }
            GroupDivider()
            CheckRow(
                if (c.recordedAsPlay) Sym.CheckCircle else Sym.RadioButtonUnchecked,
                c.recordedAsPlay,
                stringResource(if (c.recordedAsPlay) R.string.car_check_record_yes else R.string.car_check_record_no),
                stringResource(if (c.recordedAsPlay) R.string.car_check_record_yes_body else R.string.car_check_record_body),
            )
            DpadRingBox(ButtonDefaults.filledTonalShape, Modifier.padding(start = 56.dp, bottom = 8.dp)) {
                FilledTonalButton(
                    onClick = { openLink(context, app.vela.core.config.VelaLinks.androidAutoGuide()) },
                ) { Text(stringResource(R.string.car_check_guide)) }
            }
        }
        SettingsGroup(title = stringResource(R.string.car_check_manual)) {
            CheckRow(Sym.Info, false, stringResource(R.string.car_check_unknown_title), stringResource(R.string.car_check_unknown_body))
            GroupDivider()
            CheckRow(Sym.Info, false, stringResource(R.string.car_check_updates_title), stringResource(R.string.car_check_updates_body))
        }
    }
    SettingsGroup(title = stringResource(R.string.car_alt_title)) {
        val shared = stringResource(R.string.car_alt_body)
        CarReadiness.apps().forEachIndexed { i, app ->
            if (i > 0) GroupDivider()
            val line = app.note ?: CarReadiness.noteRes(app.url)?.let { stringResource(it) } ?: shared
            val body = if (i == 0) stringResource(R.string.car_alt_suggested, line) else line
            ReplacementRow(app.name, body, app.url, if (i == 0 && note == null && !stock) topRow else Modifier)
        }
    }
}

private fun openLink(context: android.content.Context, url: String) {
    runCatching {
        context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/** One Android Auto replacement from the remote list (`CarApp`): its name and its line ([body]).
 *  The row opens [url], the app's page. */
@Composable
private fun ReplacementRow(name: String, body: String, url: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    Row(
        modifier
            .fillMaxWidth()
            .settingsAnchor(name)
            .dpadHighlight(RoundedCornerShape(16.dp))
            .dpadClickable { openLink(context, url) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(Sym.DirectionsCar, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Icon(Sym.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One item: an icon ([done] tints it the accent), a title and an optional line under it. Each
 *  is a focus stop, so a keypad moves through the page item by item and each scrolls into view. */
@Composable
private fun CheckRow(icon: ImageVector, done: Boolean, title: String, body: String?, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .settingsAnchor(title)
            .dpadHighlight(RoundedCornerShape(16.dp))
            .focusable()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (body != null) {
                Text(
                    body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}
