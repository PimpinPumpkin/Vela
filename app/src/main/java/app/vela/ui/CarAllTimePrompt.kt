package app.vela.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.vela.R
import app.vela.ui.icons.Sym

/**
 * The ask for location all the time, opened from the car notification
 * ([app.vela.service.NavigationService], SPEC 10.6). A car that connects while the phone is locked
 * gets no location from Android 11 on unless Vela may use it all the time.
 */
object CarAllTime {
    /** The car notification's intent action. */
    const val ACTION = "app.vela.action.CAR_LOCATION_ALL_TIME"

    /** Set when that notification was tapped; the dialog shows while it is true. */
    val asked = mutableStateOf(false)

    /** In `vela_onboarding`: Vela has asked before, so no reason to show means Android stopped
     *  asking (after two refusals) rather than never having asked. */
    internal const val ASKED_KEY = "car_all_time_asked"
}

/** The dialog for [CarAllTime]. Lives outside `MapScreen`, which has no room for another call. */
@Composable
internal fun CarAllTimePrompt() {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        // A grant restarts the car card, so it drops the ask and the service reads location again.
        if (ok) app.vela.service.NavigationService.holdForCar(context)
        else Toast.makeText(context, R.string.car_all_time_denied, Toast.LENGTH_LONG).show()
    }
    if (!CarAllTime.asked.value) return
    VelaDialog(
        onDismissRequest = { CarAllTime.asked.value = false },
        title = stringResource(R.string.car_all_time_title),
        confirmText = stringResource(R.string.car_all_time_continue),
        onConfirm = {
            CarAllTime.asked.value = false
            val prefs = context.getSharedPreferences("vela_onboarding", android.content.Context.MODE_PRIVATE)
            val activity = context.findActivity()
            val stopped = prefs.getBoolean(CarAllTime.ASKED_KEY, false) && activity != null &&
                !activity.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            if (stopped) {
                // Android answers a request it stopped showing at once, with no page; Vela's app
                // settings are the way left.
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            } else {
                prefs.edit().putBoolean(CarAllTime.ASKED_KEY, true).apply()
                launcher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        },
        dismissText = stringResource(R.string.root_not_now),
        onDismiss = { CarAllTime.asked.value = false },
        dismissLowEmphasis = true,
        icon = { Icon(Sym.DirectionsCar, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        text = { Text(stringResource(R.string.car_all_time_body)) },
    )
}

private tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}
