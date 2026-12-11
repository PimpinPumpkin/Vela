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
import app.vela.ui.icons.Sym
import app.vela.ui.map.MapViewModel
import app.vela.update.KeepUpdating
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Decides once per process whether the "Keep Vela updating" notice or the "The update didn't
 * install" message shows ([KeepUpdating.prompt], SPEC 15, Keep Vela updating). The hand-off record
 * is read and cleared at once; the not-installed message arms then, the notice
 * [KeepUpdating.CHECK_DELAY_MS] after the map opens. A drive or driving mode that starts while
 * either is up takes it down for this launch. Draws nothing. Lives outside `MapScreen`, which has
 * no room for another call.
 */
@Composable
internal fun KeepUpdatingCheck(vm: MapViewModel) {
    val context = LocalContext.current.applicationContext
    LaunchedEffect(Unit) {
        if (checked) return@LaunchedEffect
        checked = true
        val launch = withContext(Dispatchers.IO) { KeepUpdating.read(context) }
        val force = KeepUpdating.forced()
        val switchOn = KeepUpdating.switchOn()
        if (launch.failed) android.util.Log.i("VelaUpdate", "the last update handed to the installer is not what runs (applicable=${launch.applicable})")
        fun driving() = app.vela.ui.theme.AppTheme.navigating.value || DrivingMode.on.value
        fun busy(): Boolean {
            val s = vm.state.value
            return s.navigating || s.replaying || s.directionsOpen || s.selected != null || s.results.isNotEmpty() ||
                driving() || app.vela.car.CarBridge.live
        }
        var kind = KeepUpdating.prompt(force, launch.applicable, switchOn, launch.failed, due = false, otherPrompt = true, busy = true)
        // A launch into a drive drops the message: the record is gone either way.
        if (kind == KeepUpdating.Prompt.NOT_INSTALLED && driving()) return@LaunchedEffect
        if (kind != KeepUpdating.Prompt.NOT_INSTALLED) {
            delay(KeepUpdating.CHECK_DELAY_MS)
            val due = KeepUpdating.noticeDue(launch.done, launch.lastShownMs, System.currentTimeMillis())
            kind = KeepUpdating.prompt(force, launch.applicable, switchOn, failed = false, due, Onboarding.promptThisLaunch, busy(), KeepUpdating.noticeOn())
        }
        if (kind == null) return@LaunchedEffect
        // Either one says what the notice says, so the notice waits a week from here.
        KeepUpdating.markShown(context)
        Onboarding.promptThisLaunch = true
        Onboarding.keepUpdatingArmed = true
        Onboarding.keepUpdatingPrompt.value = kind
        snapshotFlow {
            Onboarding.keepUpdatingPrompt.value == null ||
                driving()
        }.first { it }
        Onboarding.keepUpdatingPrompt.value = null
    }
}

/** Set once this process has decided; the check never runs twice in one launch. Main thread only. */
private var checked = false

/**
 * The notice ([KeepUpdating.Prompt.NOTICE]): "Show me how" opens the guide, and it and "Don't remind
 * me" end it for good. Closed any other way, it comes back in a week. The not-installed message
 * ([KeepUpdating.Prompt.NOT_INSTALLED]) offers the guide or Close and changes nothing stored.
 */
@Composable
internal fun KeepUpdatingPrompt(kind: KeepUpdating.Prompt) {
    val context = LocalContext.current
    val close = { Onboarding.keepUpdatingPrompt.value = null }
    val notice = kind == KeepUpdating.Prompt.NOTICE
    VelaDialog(
        onDismissRequest = close,
        title = stringResource(if (notice) R.string.keep_updating_title else R.string.update_not_installed_title),
        confirmText = stringResource(R.string.keep_updating_show_me),
        onConfirm = {
            if (notice) KeepUpdating.markDone(context)
            close()
            KeepUpdating.openGuide(context)
        },
        dismissText = stringResource(if (notice) R.string.keep_updating_never else R.string.place_close),
        onDismiss = {
            if (notice) KeepUpdating.markDone(context)
            close()
        },
        dismissLowEmphasis = true,
        icon = {
            Icon(
                if (notice) Sym.CloudDownload else Sym.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        text = { Text(stringResource(if (notice) R.string.keep_updating_body else R.string.update_not_installed_body)) },
    )
}
