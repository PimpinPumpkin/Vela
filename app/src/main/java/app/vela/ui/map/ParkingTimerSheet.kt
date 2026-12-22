package app.vela.ui.map

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.app.NotificationManagerCompat
import app.vela.R
import app.vela.core.data.ParkingNote
import app.vela.core.model.ParkingTimer
import app.vela.parking.ParkingAlarm
import app.vela.parking.ParkingTimers
import app.vela.parking.SignParser
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.formatDuration
import app.vela.ui.icons.Sym
import app.vela.ui.theme.isAppInDarkTheme
import kotlinx.coroutines.delay
import java.util.Date

/** The times to pick from, in minutes. */
private val CHOICES = listOf(30, 60, 120, 240)

/** The clock the timer is read against, moved every ten seconds while something shows it. */
@Composable
private fun rememberNowMs(key: Any?): Long {
    val now by produceState(System.currentTimeMillis(), key) {
        while (true) { value = System.currentTimeMillis(); delay(10_000) }
    }
    return now
}

/** "42 min", or null once the time is up. */
@Composable
internal fun timeLeft(timer: ParkingTimer): String? = timer.minutesLeft(rememberNowMs(timer))?.let { formatDuration(it * 60.0) }

/** The time left beside the parking button while a timer runs. A tap opens the sheet. */
@Composable
internal fun BoxScope.ParkingTimerPill(timers: ParkingTimers, chromeLift: Dp, onClick: () -> Unit) {
    val timer = timers.current.value ?: return
    val left = timeLeft(timer)
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = if (left == null) scheme.errorContainer else scheme.secondaryContainer,
        contentColor = if (left == null) scheme.onErrorContainer else scheme.onSecondaryContainer,
        shadowElevation = 4.dp,
        // Left of the 48 dp parking button, on its center line.
        modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 76.dp, bottom = chromeLift + 98.dp)
            .dpadHighlight(CircleShape).clickable(onClick = onClick),
    ) {
        Text(
            left ?: stringResource(R.string.parking_timer_over), style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

/** The timer of the saved spot: pick a time while none runs; else the time left, a note, more time and the end. */
@Composable
internal fun ParkingTimerSheet(timers: ParkingTimers, onDismiss: () -> Unit) {
    val dark = isAppInDarkTheme()
    val timer = timers.current.value
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(24.dp), color = SheetPalette.bg(dark), contentColor = SheetPalette.ink(dark), modifier = Modifier.fillMaxWidth()) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.parking_timer_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss, modifier = Modifier.dpadHighlight(CircleShape)) {
                        Icon(Sym.Close, contentDescription = stringResource(R.string.place_close))
                    }
                }
                if (timer == null) Pick(timers, onDismiss) else Running(timers, timer, onDismiss)
                AlarmNotes(timer != null, SheetPalette.dim(dark))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Pick(timers: ParkingTimers, onDismiss: () -> Unit) {
    var picked by remember { mutableIntStateOf(60) }
    var typed by remember { mutableStateOf("") }
    val first = app.vela.ui.rememberDpadAutoFocus()
    val minutes = typed.toIntOrNull()?.takeIf { it in 1..ParkingTimer.MAX_MIN } ?: picked
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onDismiss() }
    val context = LocalContext.current
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CHOICES.forEachIndexed { i, m ->
            FilterChip(
                selected = typed.isEmpty() && picked == m, onClick = { picked = m; typed = "" }, label = { Text(formatDuration(m * 60.0)) },
                modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).dpadHighlight(RoundedCornerShape(8.dp)),
            )
        }
    }
    OutlinedTextField(
        value = typed, onValueChange = { typed = it.filter(Char::isDigit).take(4) }, singleLine = true,
        label = { Text(stringResource(R.string.parking_timer_minutes)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
    )
    Button(
        onClick = {
            timers.start(minutes)
            // Without the permission the alarm would come and show nothing. The sheet closes on the answer.
            if (Build.VERSION.SDK_INT >= 33 && !NotificationManagerCompat.from(context).areNotificationsEnabled()) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            else onDismiss()
        },
        modifier = Modifier.fillMaxWidth().dpadHighlight(CircleShape),
    ) { Text(stringResource(R.string.parking_timer_start) + " \u00B7 " + formatDuration(minutes * 60.0)) }
}

@Composable
private fun Running(timers: ParkingTimers, timer: ParkingTimer, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val left = timeLeft(timer)
    val first = app.vela.ui.rememberDpadAutoFocus()
    var note by remember { mutableStateOf(timer.note) }
    Column {
        Text(
            left?.let { stringResource(R.string.parking_timer_left, it) } ?: stringResource(R.string.parking_timer_over),
            style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
            color = if (left == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        Text(stringResource(R.string.parking_timer_until, DateFormat.getTimeFormat(context).format(Date(timer.endsAtMs))), style = MaterialTheme.typography.bodyMedium)
    }
    val where = ParkingNote.parse(note)
    val parts = listOfNotNull(
        where.level?.let { stringResource(R.string.parking_timer_level, it) },
        where.zone?.let { stringResource(R.string.parking_timer_zone, it) },
        where.stall?.let { stringResource(R.string.parking_timer_stall, it) },
    )
    if (parts.isNotEmpty()) Text(parts.joinToString("  \u00B7  "), style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(
        value = note, onValueChange = { note = it; timers.note(it) },
        label = { Text(stringResource(R.string.parking_timer_note)) }, modifier = Modifier.fillMaxWidth(),
    )
    SignPart(timers) { line -> note = if (note.isBlank()) line else "$note, $line"; timers.note(note) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { timers.end(); onDismiss() }, modifier = Modifier.weight(1f).dpadHighlight(CircleShape)) {
            Text(stringResource(R.string.parking_timer_end), color = MaterialTheme.colorScheme.error)
        }
        Button(onClick = { timers.extend(15) }, modifier = Modifier.weight(1f).focusRequester(first).dpadHighlight(CircleShape)) {
            Text(stringResource(R.string.parking_timer_add))
        }
    }
}

/** The photo of a sign: the button, what it says, its limit to take over, and its lines to put into the note. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SignPart(timers: ParkingTimers, onLine: (String) -> Unit) {
    val context = LocalContext.current
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken -> if (taken) timers.readSign() }
    val sign = timers.sign.value
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(
            onClick = {
                runCatching { camera.launch(timers.photoUri()) }
                    .onFailure { Toast.makeText(context, R.string.parking_sign_no_camera, Toast.LENGTH_SHORT).show() }
            },
            enabled = sign?.reading != true, modifier = Modifier.dpadHighlight(CircleShape),
        ) { Text(stringResource(R.string.parking_sign_photo)) }
        if (sign?.reading == true) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(stringResource(R.string.parking_sign_reading), style = MaterialTheme.typography.bodySmall)
        }
    }
    if (sign == null || sign.reading) return
    val text = sign.text
    if (text == null) {
        Text(stringResource(R.string.parking_sign_failed), style = MaterialTheme.typography.bodySmall)
        return
    }
    val says = remember(text) { SignParser.parse(text) }
    val locale = context.resources.configuration.locales[0]
    val days = remember(text, locale) {
        says.days.map { java.time.DayOfWeek.of(SignParser.WEEK.indexOf(it) + 1).getDisplayName(java.time.format.TextStyle.SHORT, locale) }
    }
    val facts = listOfNotNull(
        if (says.noParking) stringResource(R.string.parking_sign_no_parking) else null,
        if (says.permit) stringResource(R.string.parking_sign_permit) else null,
        if (says.pay) stringResource(R.string.parking_sign_pay) else null,
        says.windows.joinToString(", ").ifEmpty { null },
        days.joinToString(" ").ifEmpty { null },
    )
    if (facts.isNotEmpty()) Text(facts.joinToString("  \u00B7  "), style = MaterialTheme.typography.titleSmall)
    says.limitMin?.let { m ->
        Button(onClick = { timers.limit(m) }, modifier = Modifier.dpadHighlight(CircleShape)) {
            Text(stringResource(R.string.parking_sign_use_limit, formatDuration(m * 60.0)))
        }
    }
    val lines = remember(text) { text.lines().map(String::trim).filter { it.length in 2..24 }.distinct().take(6) }
    if (lines.isNotEmpty()) {
        Text(stringResource(R.string.parking_sign_add), style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (line in lines) AssistChip(onClick = { onLine(line) }, label = { Text(line) }, modifier = Modifier.dpadHighlight(RoundedCornerShape(8.dp)))
        }
    }
}

/** What would make the alarm late or silent, said before it matters. Looked at again when the app
 *  comes back from the phone's settings. */
@Composable
private fun AlarmNotes(running: Boolean, dim: Color) {
    val context = LocalContext.current
    val back by app.vela.ui.AppVisibility.foreground.collectAsState()
    val silent = remember(back, running) { running && !NotificationManagerCompat.from(context).areNotificationsEnabled() }
    val late = remember(back) { !ParkingAlarm.exact(context) }
    if (silent) Text(stringResource(R.string.parking_timer_silent), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    if (late && Build.VERSION.SDK_INT >= 31) Text(
        stringResource(R.string.parking_timer_late), style = MaterialTheme.typography.bodySmall, color = dim,
        modifier = Modifier.dpadHighlight(RoundedCornerShape(8.dp)).clickable {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + context.packageName)))
            }
        }.padding(vertical = 4.dp),
    )
}
