package app.vela.ui.settings.sections

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.ui.AccidentBadge
import app.vela.ui.ClosureBadge
import app.vela.ui.HazardBadge
import app.vela.ui.JamBadge
import app.vela.ui.PoliceBadge
import app.vela.ui.VelaDialog
import app.vela.ui.WazeAlertsPrefs
import app.vela.ui.dpadFieldEscape
import app.vela.ui.dpadHighlight
import app.vela.ui.map.MapViewModel
import app.vela.ui.settings.GroupDivider
import app.vela.ui.settings.Hint
import app.vela.ui.settings.PageIntro
import app.vela.ui.settings.SettingsGroup
import app.vela.ui.settings.SettingsScaffold
import app.vela.ui.settings.ToggleRow
import app.vela.ui.settings.settingsFieldColors
import kotlinx.coroutines.launch

/**
 * Dedicated Waze crowd alerts settings hub:
 * - Master switch for live crowdsourced alerts
 * - Optional Waze account sign-in (`InsightsServingExternal/getInsightsTile`)
 * - Individual category filters (police, accidents, hazards, closures, jams)
 * - Navigation audio announcements
 */
@Composable
internal fun WazeAlertsSettingsScreen(
    vm: MapViewModel,
    onBack: () -> Unit,
    onOpenAlertDistances: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showSignIn by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { WazeAlertsPrefs.syncStatusFromClient() }

    SettingsScaffold(stringResource(R.string.settings_waze_alerts_title), onBack) { topRow ->
        Spacer(Modifier.height(4.dp))
        PageIntro(stringResource(R.string.settings_waze_alerts_master_hint))

        // Master switch
        SettingsGroup {
            ToggleRow(
                label = stringResource(R.string.settings_waze_alerts_master),
                checked = WazeAlertsPrefs.masterOn.value,
                onCheckedChange = { WazeAlertsPrefs.setMaster(context, it) },
                hint = stringResource(R.string.settings_waze_alerts_subtitle),
                switchModifier = topRow,
            )
        }

        if (WazeAlertsPrefs.masterOn.value) {
            Spacer(Modifier.height(8.dp))
            SettingsGroup(title = stringResource(R.string.settings_waze_account_group)) {
                val signedIn = WazeAlertsPrefs.wazeSignedIn.value
                val isGuest = WazeAlertsPrefs.wazeIsGuest.value
                val user = WazeAlertsPrefs.wazeUsername.value
                val err = WazeAlertsPrefs.wazeLastError.value
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(
                        text = when {
                            signedIn && user.isNotBlank() ->
                                stringResource(R.string.settings_waze_account_signed_in, user)
                            isGuest ->
                                stringResource(R.string.settings_waze_account_guest_active)
                            else ->
                                stringResource(R.string.settings_waze_account_signed_out)
                        },
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    if (!err.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    if (signedIn) {
                        FilledTonalButton(
                            modifier = Modifier.dpadHighlight(ButtonDefaults.filledTonalShape),
                            onClick = { vm.signOutWaze() },
                        ) { Text(stringResource(R.string.settings_waze_sign_out)) }
                    } else {
                        FilledTonalButton(
                            modifier = Modifier.dpadHighlight(ButtonDefaults.filledTonalShape),
                            onClick = { showSignIn = true },
                        ) { Text(stringResource(R.string.settings_waze_sign_in)) }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            SettingsGroup(title = stringResource(R.string.settings_waze_categories_group)) {
                ToggleRow(
                    label = stringResource(R.string.settings_waze_police),
                    checked = WazeAlertsPrefs.policeOn.value,
                    onCheckedChange = { WazeAlertsPrefs.setPolice(context, it) },
                    hint = stringResource(R.string.settings_waze_police_hint),
                    leading = { PoliceBadge() },
                )
                if (WazeAlertsPrefs.policeOn.value) {
                    GroupDivider()
                    ToggleRow(
                        label = stringResource(R.string.settings_waze_evade_police),
                        checked = WazeAlertsPrefs.evadePoliceOn.value,
                        onCheckedChange = { WazeAlertsPrefs.setEvadePolice(context, it) },
                        hint = stringResource(R.string.settings_waze_evade_police_hint),
                    )
                }
                GroupDivider()
                ToggleRow(
                    label = stringResource(R.string.settings_waze_accidents),
                    checked = WazeAlertsPrefs.accidentsOn.value,
                    onCheckedChange = { WazeAlertsPrefs.setAccidents(context, it) },
                    hint = stringResource(R.string.settings_waze_accidents_hint),
                    leading = { AccidentBadge() },
                )
                GroupDivider()
                ToggleRow(
                    label = stringResource(R.string.settings_waze_hazards),
                    checked = WazeAlertsPrefs.hazardsOn.value,
                    onCheckedChange = { WazeAlertsPrefs.setHazards(context, it) },
                    hint = stringResource(R.string.settings_waze_hazards_hint),
                    leading = { HazardBadge() },
                )
                GroupDivider()
                ToggleRow(
                    label = stringResource(R.string.settings_waze_closures),
                    checked = WazeAlertsPrefs.closuresOn.value,
                    onCheckedChange = { WazeAlertsPrefs.setClosures(context, it) },
                    hint = stringResource(R.string.settings_waze_closures_hint),
                    leading = { ClosureBadge() },
                )
                GroupDivider()
                ToggleRow(
                    label = stringResource(R.string.settings_waze_jams),
                    checked = WazeAlertsPrefs.jamsOn.value,
                    onCheckedChange = { WazeAlertsPrefs.setJams(context, it) },
                    hint = stringResource(R.string.settings_waze_jams_hint),
                    leading = { JamBadge() },
                )
            }

            Spacer(Modifier.height(8.dp))
            SettingsGroup(title = stringResource(R.string.settings_waze_voice_group)) {
                if (WazeAlertsPrefs.policeOn.value) {
                    ToggleRow(
                        label = stringResource(R.string.settings_waze_police_warn),
                        checked = WazeAlertsPrefs.policeWarnOn.value,
                        onCheckedChange = { WazeAlertsPrefs.setPoliceWarn(context, it) },
                        hint = stringResource(R.string.settings_waze_police_warn_hint),
                    )
                }
                if (WazeAlertsPrefs.accidentsOn.value) {
                    if (WazeAlertsPrefs.policeOn.value) GroupDivider()
                    ToggleRow(
                        label = stringResource(R.string.settings_waze_warn_accidents),
                        checked = WazeAlertsPrefs.accidentsWarnOn.value,
                        onCheckedChange = { WazeAlertsPrefs.setAccidentsWarn(context, it) },
                        hint = stringResource(R.string.settings_waze_warn_accidents_hint),
                    )
                }
                if (WazeAlertsPrefs.hazardsOn.value) {
                    if (WazeAlertsPrefs.policeOn.value || WazeAlertsPrefs.accidentsOn.value) GroupDivider()
                    ToggleRow(
                        label = stringResource(R.string.settings_waze_warn_hazards),
                        checked = WazeAlertsPrefs.hazardsWarnOn.value,
                        onCheckedChange = { WazeAlertsPrefs.setHazardsWarn(context, it) },
                        hint = stringResource(R.string.settings_waze_warn_hazards_hint),
                    )
                }
                if (WazeAlertsPrefs.closuresOn.value) {
                    if (WazeAlertsPrefs.policeOn.value || WazeAlertsPrefs.accidentsOn.value || WazeAlertsPrefs.hazardsOn.value) GroupDivider()
                    ToggleRow(
                        label = stringResource(R.string.settings_waze_warn_closures),
                        checked = WazeAlertsPrefs.closuresWarnOn.value,
                        onCheckedChange = { WazeAlertsPrefs.setClosuresWarn(context, it) },
                        hint = stringResource(R.string.settings_waze_warn_closures_hint),
                    )
                }
                if (WazeAlertsPrefs.jamsOn.value) {
                    if (WazeAlertsPrefs.policeOn.value || WazeAlertsPrefs.accidentsOn.value || WazeAlertsPrefs.hazardsOn.value || WazeAlertsPrefs.closuresOn.value) GroupDivider()
                    ToggleRow(
                        label = stringResource(R.string.settings_waze_warn_jams),
                        checked = WazeAlertsPrefs.jamsWarnOn.value,
                        onCheckedChange = { WazeAlertsPrefs.setJamsWarn(context, it) },
                        hint = stringResource(R.string.settings_waze_warn_jams_hint),
                    )
                }
            }

            if (onOpenAlertDistances != null) {
                Spacer(Modifier.height(8.dp))
                SettingsGroup(title = stringResource(R.string.settings_alert_distance_title)) {
                    AlertDistanceNavigationRow(onOpen = onOpenAlertDistances)
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }

    if (showSignIn) {
        WazeEmailSignInDialog(vm = vm, onDismiss = { showSignIn = false })
    }
}

/** Two-step email + inbox code verification dialog for linking an existing Waze account. */
@Composable
internal fun WazeEmailSignInDialog(
    vm: MapViewModel,
    onDismiss: () -> Unit,
) {
    var email by remember { mutableStateOf("") }
    var pinCode by remember { mutableStateOf("") }
    var verificationToken by remember { mutableStateOf<String?>(null) }
    var pinDigits by remember { mutableStateOf(6) }
    var busy by remember { mutableStateOf(false) }
    var dialogError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val awaitingCode = verificationToken != null

    VelaDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = stringResource(R.string.settings_waze_sign_in_title),
        confirmText = when {
            busy && !awaitingCode -> stringResource(R.string.settings_waze_sending_code)
            busy -> stringResource(R.string.settings_waze_signing_in)
            awaitingCode -> stringResource(R.string.settings_waze_verify_code)
            else -> stringResource(R.string.settings_waze_send_code)
        },
        onConfirm = {
            if (!busy) {
                busy = true
                dialogError = null
                scope.launch {
                    if (!awaitingCode) {
                        val ch = vm.requestWazeEmailCode(email)
                        busy = false
                        if (ch.ok) {
                            verificationToken = ch.verificationToken
                            pinDigits = ch.pinDigits
                            pinCode = ""
                        } else {
                            dialogError = ch.error ?: "Could not send verification email"
                        }
                    } else {
                        val res = vm.completeWazeEmailSignIn(verificationToken!!, pinCode)
                        busy = false
                        if (res.ok) {
                            onDismiss()
                        } else {
                            dialogError = res.error ?: "Verification failed"
                        }
                    }
                }
            }
        },
        dismissText = if (awaitingCode) {
            stringResource(R.string.settings_waze_change_email)
        } else {
            stringResource(android.R.string.cancel)
        },
        onDismiss = {
            if (!busy) {
                if (awaitingCode) {
                    verificationToken = null
                    pinCode = ""
                    dialogError = null
                } else {
                    onDismiss()
                }
            }
        },
    ) {
        Column(Modifier.fillMaxWidth()) {
            Hint(
                if (awaitingCode) {
                    stringResource(R.string.settings_waze_enter_code_hint, pinDigits, email.trim())
                } else {
                    stringResource(R.string.settings_waze_sign_in_hint)
                },
            )
            Spacer(Modifier.height(8.dp))
            if (!awaitingCode) {
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text(stringResource(R.string.settings_waze_email)) },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    shape = CircleShape,
                    colors = settingsFieldColors(),
                    modifier = Modifier.fillMaxWidth().dpadFieldEscape(),
                )
            } else {
                OutlinedTextField(
                    value = pinCode,
                    onValueChange = { pinCode = it },
                    label = { Text(stringResource(R.string.settings_waze_code)) },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = CircleShape,
                    colors = settingsFieldColors(),
                    modifier = Modifier.fillMaxWidth().dpadFieldEscape(),
                )
            }
            if (!dialogError.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = dialogError!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
