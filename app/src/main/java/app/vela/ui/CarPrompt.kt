package app.vela.ui

import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.vela.R
import app.vela.car.CarReadiness
import app.vela.car.CarState
import app.vela.ui.icons.Sym
import app.vela.ui.map.MapViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Decides once per launch, [CarReadiness.CARD_DELAY_MS] after the map opens, whether the one-time
 * Android Auto card shows ([CarReadiness.card], SPEC 10.6). Draws nothing. A drive or driving mode
 * that starts while the card is up takes it down for this launch without marking it answered.
 * With the feature off ([CarReadiness.enabled]) it does nothing at all: no wait, no package reads.
 * Lives outside `MapScreen`, which has no room for another call.
 */
@Composable
internal fun CarPromptCheck(vm: MapViewModel) {
    if (!CarReadiness.enabled) return
    val context = LocalContext.current.applicationContext
    LaunchedEffect(Unit) {
        if (!Onboarding.carPromptDue()) return@LaunchedEffect
        delay(CarReadiness.CARD_DELAY_MS)
        if (!Onboarding.carPromptDue()) return@LaunchedEffect
        val check = withContext(Dispatchers.IO) { CarReadiness.read(context) }
        val s = vm.state.value
        val busy = s.navigating || s.replaying || s.directionsOpen || s.selected != null || s.results.isNotEmpty() ||
            app.vela.ui.theme.AppTheme.navigating.value || DrivingMode.on.value || app.vela.car.CarBridge.live
        val kind = CarReadiness.card(
            check,
            switchOn = CarReadiness.enabled,
            done = Onboarding.carPromptDone,
            otherPrompt = Onboarding.promptThisLaunch,
            busy = busy,
        ) ?: return@LaunchedEffect
        Onboarding.armCarPrompt(kind)
        snapshotFlow {
            Onboarding.carPrompt.value == null ||
                app.vela.ui.theme.AppTheme.navigating.value || DrivingMode.on.value
        }.first { it }
        Onboarding.carPrompt.value = null
    }
}

/** The one-time Android Auto card, the same shape as the donate prompt. [kind] picks the text. */
@Composable
internal fun CarPrompt(kind: CarState, onOpen: () -> Unit, onDismiss: () -> Unit) {
    VelaDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.car_prompt_title),
        confirmText = stringResource(R.string.car_prompt_open),
        onConfirm = onOpen,
        dismissText = stringResource(R.string.root_not_now),
        onDismiss = onDismiss,
        dismissLowEmphasis = true,
        icon = { Icon(Sym.DirectionsCar, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        text = {
            // The first two Android Auto replacements by name; a list of one gets the one-app text.
            val names = CarReadiness.cardNames(CarReadiness.apps())
            val two = names.size >= 2
            Text(
                stringResource(
                    when (kind) {
                        CarState.SANDBOXED -> if (two) R.string.car_prompt_body_sandboxed else R.string.car_prompt_body_sandboxed_one
                        CarState.NO_PLAY -> if (two) R.string.car_prompt_body_no_play else R.string.car_prompt_body_no_play_one
                        else -> if (two) R.string.car_prompt_body_not_recorded else R.string.car_prompt_body_not_recorded_one
                    },
                    *names.toTypedArray(),
                ),
            )
        },
    )
}
