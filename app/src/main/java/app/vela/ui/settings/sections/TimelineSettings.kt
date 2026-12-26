package app.vela.ui.settings.sections

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.vela.R
import app.vela.core.timeline.RecorderStatus
import app.vela.core.timeline.SetupStep
import app.vela.core.model.LatLng
import app.vela.core.timeline.TimelineDb
import app.vela.core.timeline.TimelineSetup
import app.vela.service.TimelineMotion
import app.vela.ui.Timeline
import app.vela.ui.VelaDialog
import app.vela.ui.dpadHighlight
import app.vela.ui.map.MapUiState
import app.vela.ui.settings.GroupDivider
import app.vela.ui.settings.SettingsGroup
import app.vela.ui.settings.ToggleRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Settings > Privacy: the timeline's switch, what its recorder still needs, how it is doing, and the button that deletes all of it (SPEC 5.12). */
@Composable
internal fun TimelineSettings(onOpen: () -> Unit) {
    val context = LocalContext.current
    // Turning it on asks for precise location first, and for notifications on Android 13 and later.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true) Timeline.set(context, true)
    }
    SettingsGroup {
        ToggleRow(
            label = stringResource(R.string.settings_timeline),
            checked = Timeline.on.value,
            onCheckedChange = { on ->
                if (on && !TimelineMotion.has(context, Manifest.permission.ACCESS_FINE_LOCATION)) {
                    val wanted = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                    ask.launch((if (Build.VERSION.SDK_INT >= 33) wanted + Manifest.permission.POST_NOTIFICATIONS else wanted).toTypedArray())
                } else {
                    Timeline.set(context, on)
                }
            },
            hint = stringResource(R.string.settings_timeline_hint),
        )
        if (Timeline.on.value) { GroupDivider(); SetupRows() }
        DeleteRow(onOpen)
    }
}

/** The timeline's page with what it names places by: Home, Work, the saved places and lists, and the places opened lately. */
@Composable
internal fun TimelineScreen(state: MapUiState, onShowPlace: (LatLng) -> Unit, onBack: () -> Unit) {
    val home = stringResource(R.string.shortcut_home)
    val work = stringResource(R.string.shortcut_work)
    val named = remember(state.home, state.work, state.saved, state.lists) {
        listOfNotNull(state.home?.let { home to it.location }, state.work?.let { work to it.location }) +
            state.saved.map { it.name to it.location } + state.lists.flatMap { l -> l.places.map { it.name to it.location } }
    }
    val recents = remember(state.recentPlaces) { state.recentPlaces.map { it.place }.distinctBy { it.id } }
    app.vela.ui.timeline.TimelinePage(namedPlaces = named, recents = recents, onShowPlace = { at, _ -> onShowPlace(at) }, onBack = onBack)
}

/** One step at a time with its reason, then a line from the recorder's own log. Read again each time the page comes back, so a grant moves to the next step. */
@Composable
private fun SetupRows() {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        Timeline.ensureRunning(context)
        tick++
        onPauseOrDispose { }
    }
    fun open(action: String, uri: String? = null): Boolean =
        runCatching { context.startActivity(Intent(action).apply { if (uri != null) data = Uri.parse(uri) }) }.isSuccess
    fun details() { open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:" + context.packageName) }
    val play = remember { TimelineMotion.playAvailable(context) }
    val sdk = Build.VERSION.SDK_INT
    val step = remember(tick) {
        TimelineSetup.nextStep(
            fine = TimelineMotion.has(context, Manifest.permission.ACCESS_FINE_LOCATION),
            activity = sdk < 29 || TimelineMotion.has(context, Manifest.permission.ACTIVITY_RECOGNITION),
            background = sdk < 29 || TimelineMotion.has(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION),
            batteryExempt = (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName),
            play = play,
        )
    }
    // Once denied for good the system shows no dialog: the app's own page is the way on.
    val background = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (!granted) details(); tick++ }
    val activity = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) Timeline.ensureRunning(context, force = true) else details()
        tick++
    }
    val status by produceState<RecorderStatus?>(null, tick) {
        delay(800) // the recorder answers a moment after a grant
        value = withContext(Dispatchers.IO) { RecorderStatus.of(TimelineMotion.health(context).recent(200)) }
    }
    val (text, button, act) = when (step) {
        SetupStep.FINE_LOCATION -> Triple(R.string.timeline_setup_fine, R.string.timeline_setup_fine_button) { details() }
        SetupStep.ACTIVITY_RECOGNITION -> Triple(R.string.timeline_setup_activity, R.string.timeline_setup_activity_button) {
            activity.launch(Manifest.permission.ACTIVITY_RECOGNITION)
        }
        SetupStep.BACKGROUND_LOCATION -> Triple(R.string.timeline_setup_background, R.string.timeline_setup_background_button) {
            // Android 11 and later have no dialog for this level.
            if (Build.VERSION.SDK_INT >= 30) details() else background.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        }
        SetupStep.BATTERY_EXEMPTION -> Triple(R.string.timeline_setup_battery, R.string.timeline_setup_battery_button) {
            if (!open(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:" + context.packageName)) open(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        }
        SetupStep.DONE -> Triple(R.string.timeline_setup_done, null) { }
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val dim = MaterialTheme.colorScheme.onSurfaceVariant
        val small = MaterialTheme.typography.bodySmall
        Text(stringResource(text), style = small, color = dim)
        if (button != null) FilledTonalButton(onClick = act, modifier = Modifier.dpadHighlight(ButtonDefaults.filledTonalShape)) { Text(stringResource(button)) }
        if (Build.MANUFACTURER.equals("samsung", ignoreCase = true)) Text(stringResource(R.string.timeline_setup_samsung), style = small, color = dim)
        if (!play) Text(stringResource(R.string.timeline_status_no_play), style = small, color = dim)
        status?.let { s ->
            val never = stringResource(R.string.timeline_status_never)
            fun ago(t: Long?) = if (t == null) never else DateUtils.getRelativeTimeSpanString(t, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
            Text(stringResource(R.string.timeline_status, ago(s.armedMs), ago(s.lastRecordingMs), ago(s.lastStayMs)), style = small, color = dim)
            s.problem?.let { Text(stringResource(R.string.timeline_status_problem, it.text), style = small, color = MaterialTheme.colorScheme.error) }
        }
    }
}

/** Open and delete, shown while any day is saved, also with the timeline off. */
@Composable
private fun DeleteRow(onOpen: () -> Unit) {
    val context = LocalContext.current
    var asking by remember { mutableStateOf(false) }
    var gone by remember { mutableIntStateOf(0) }
    val days by produceState(0, gone, Timeline.on.value) { value = withContext(Dispatchers.IO) { Timeline.store(context).days().size } }
    if (days == 0) return
    GroupDivider()
    TextButton(onClick = onOpen, modifier = Modifier.padding(horizontal = 8.dp).dpadHighlight()) { Text(stringResource(R.string.timeline_open)) }
    TextButton(onClick = { asking = true }, modifier = Modifier.padding(horizontal = 8.dp).dpadHighlight()) { Text(stringResource(R.string.timeline_delete_all)) }
    if (asking) VelaDialog(
        onDismissRequest = { asking = false },
        title = stringResource(R.string.timeline_delete_all),
        confirmText = stringResource(R.string.timeline_delete),
        onConfirm = { Timeline.store(context).deleteAll(); TimelineDb(context).use { it.deleteAll() }; TimelineMotion.clearStay(context); TimelineMotion.health(context).clear(); asking = false; gone++ },
        dismissText = stringResource(R.string.place_close),
        onDismiss = { asking = false },
    ) { Text(stringResource(R.string.timeline_delete_all_text)) }
}
