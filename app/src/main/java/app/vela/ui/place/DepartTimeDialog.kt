package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.vela.R
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.rememberDpadAutoFocus
import app.vela.ui.theme.isAppInDarkTheme
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** What the dialog hands back for [tab] (1 leave, 2 arrive, 3 last): 0, "leave now", for a Leave time nobody moved off the clock. */
internal fun timeDialogMode(tab: Int, atNow: Boolean): Int = if (tab == 1 && atNow) 0 else tab

/** Hour 0 to 23 from the wheels: [hour] is the wheel's row, 0 to 11 (12, 1, 2 and so on) with [pm], or 0 to 23 on a 24-hour clock with [pm] null. */
internal fun timeDialogHour(hour: Int, pm: Boolean?): Int = if (pm == true) hour + 12 else hour

/**
 * "Depart at" and "Arrive by" in one dialog (book 5, Depart at and Arrive by): two tabs, wheels for the hour and the minute, the day with an arrow on each
 * side, "Reset to current time". Transit has a third tab for the last connection. [mode] is 0 now, 1 depart at, 2 arrive by, 3 last.
 * Nothing changes before Set, and [onSet] gets all of it at once. Days before today cannot be reached; a tap on the day opens the
 * calendar ([calendar], shown while its flag is set).
 */
@Composable
internal fun DepartTimeDialog(
    mode: Int, date: LocalDate, time: LocalTime, isTransit: Boolean, use24: Boolean,
    onSet: (Int, LocalDate, LocalTime) -> Unit, onDismiss: () -> Unit,
    now: () -> LocalDateTime = { LocalDateTime.now() }, // the clock where the trip starts
    calendar: @Composable (day: LocalDate, onPick: (LocalDate) -> Unit, onClose: () -> Unit) -> Unit,
) {
    val dark = isAppInDarkTheme()
    var tab by remember { mutableIntStateOf(if (mode == 0) 1 else mode) }
    var atNow by remember { mutableStateOf(mode == 0) }
    var day by remember { mutableStateOf(date) }
    var clock by remember { mutableStateOf(time.withSecond(0).withNano(0)) }
    var resets by remember { mutableIntStateOf(0) } // new wheels, standing at the clock
    var pickDay by remember { mutableStateOf(false) }
    val today = remember { now().toLocalDate() }
    val ink = MaterialTheme.colorScheme.onSurface
    val set = rememberDpadAutoFocus()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(28.dp), color = if (dark) SheetPalette.Dark else SheetPalette.Light,
            modifier = Modifier.padding(horizontal = 12.dp).widthIn(max = 336.dp),
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 12.dp, bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row {
                    TimeTab(stringResource(R.string.time_dialog_leave), tab == 1) { tab = 1 }
                    TimeTab(stringResource(R.string.time_dialog_arrive), tab == 2) { tab = 2; atNow = false }
                    if (isTransit) TimeTab(stringResource(R.string.time_dialog_last), tab == 3) { tab = 3 }
                }
                HorizontalDivider()
                Row(Modifier.padding(vertical = 16.dp).alpha(if (tab == 3) 0.38f else 1f), verticalAlignment = Alignment.CenterVertically) {
                    key(resets, use24) {
                        val hours = if (use24) List(24) { "%02d".format(it) } else List(12) { if (it == 0) "12" else "$it" }
                        TimeWheel(stringResource(R.string.time_dialog_hour), hours, if (use24) clock.hour else clock.hour % 12, true) {
                            clock = clock.withHour(timeDialogHour(it, if (use24) null else clock.hour >= 12)); atNow = false
                        }
                        Text(":", style = MaterialTheme.typography.titleLarge, color = ink, modifier = Modifier.padding(horizontal = 6.dp))
                        TimeWheel(stringResource(R.string.time_dialog_minute), List(60) { "%02d".format(it) }, clock.minute, true) { clock = clock.withMinute(it); atNow = false }
                        if (!use24) {
                            Spacer(Modifier.width(16.dp))
                            val halves = remember { java.text.DateFormatSymbols.getInstance(app.vela.ui.AppLocale.calendarLocale()).amPmStrings.toList() }
                            TimeWheel(halves.joinToString(", "), halves, clock.hour / 12, false) { clock = clock.withHour(clock.hour % 12 + 12 * it); atNow = false }
                        }
                    }
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(60.dp), verticalAlignment = Alignment.CenterVertically) {
                    DayArrow(back = true, stringResource(R.string.time_dialog_prev), day > today) { day = day.minusDays(1); atNow = false }
                    Box(
                        Modifier.weight(1f).height(48.dp).dpadHighlight(CircleShape).clickable(role = Role.Button) { pickDay = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (day == today) stringResource(R.string.time_dialog_today) else day.format(java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d", app.vela.ui.AppLocale.calendarLocale())),
                            style = MaterialTheme.typography.bodyLarge, color = ink,
                        )
                    }
                    DayArrow(back = false, stringResource(R.string.time_dialog_next), true) { day = day.plusDays(1); atNow = false }
                }
                HorizontalDivider()
                TextButton(
                    onClick = {
                        val n = now()
                        day = n.toLocalDate(); clock = n.toLocalTime().withSecond(0).withNano(0); atNow = tab != 2; resets++
                    },
                    modifier = Modifier.padding(top = 8.dp).dpadHighlight(CircleShape),
                ) { Text(stringResource(R.string.time_dialog_reset)) }
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onDismiss, modifier = Modifier.dpadHighlight(CircleShape)) { Text(stringResource(R.string.mapscreen_cancel)) }
                    Spacer(Modifier.width(6.dp))
                    Button(
                        onClick = { onSet(timeDialogMode(tab, atNow), day, clock) }, shape = CircleShape,
                        modifier = Modifier.focusRequester(set).dpadHighlight(CircleShape),
                    ) { Text(stringResource(R.string.time_dialog_set)) }
                }
            }
        }
    }
    if (pickDay) calendar(day, { day = it; atNow = false; pickDay = false }) { pickDay = false }
}

@Composable
private fun TimeTab(label: String, on: Boolean, onClick: () -> Unit) {
    val color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.height(48.dp).dpadHighlight(RoundedCornerShape(8.dp)).clickable(role = Role.Tab, onClick = onClick).semantics { selected = on }.padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Text(label, style = MaterialTheme.typography.labelLarge, color = color, maxLines = 1) }
        Box(Modifier.width(40.dp).height(3.dp).background(if (on) color else androidx.compose.ui.graphics.Color.Transparent, RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)))
    }
}

@Composable
private fun DayArrow(back: Boolean, label: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp).dpadHighlight(CircleShape)) {
        Icon(Sym.ChevronRight, contentDescription = label, modifier = Modifier.size(28.dp).rotate(if (back) 180f else 0f))
    }
}

private val WHEEL_ROW = 48.dp

/** One wheel: three rows, the middle one between two rules. It comes to rest on a row, a tap on a row brings it to the middle, and
 *  [wrap] makes it endless. */
@Composable
private fun TimeWheel(name: String, labels: List<String>, selected: Int, wrap: Boolean, onSelect: (Int) -> Unit) {
    val n = labels.size
    val first = remember { if (wrap) n * 100 + selected else selected }
    val list = rememberLazyListState(first)
    val half = with(LocalDensity.current) { WHEEL_ROW.roundToPx() } / 2
    val middle by remember { derivedStateOf { list.firstVisibleItemIndex + if (list.firstVisibleItemScrollOffset > half) 1 else 0 } }
    val pick = rememberUpdatedState(onSelect)
    LaunchedEffect(list) {
        var last = first
        snapshotFlow { middle }.collect { if (it != last) { last = it; pick.value(it % n) } }
    }
    val scope = rememberCoroutineScope()
    val rule = MaterialTheme.colorScheme.outline
    val ink = MaterialTheme.colorScheme.onSurface
    Box(Modifier.size(64.dp, WHEEL_ROW * 3).semantics { contentDescription = name; stateDescription = labels[middle % n] }, contentAlignment = Alignment.Center) {
        LazyColumn(state = list, flingBehavior = rememberSnapFlingBehavior(list), contentPadding = PaddingValues(vertical = WHEEL_ROW)) {
            items(if (wrap) n * 200 else n) { i ->
                Box(
                    Modifier.size(64.dp, WHEEL_ROW).dpadHighlight(RoundedCornerShape(8.dp)).clickable { scope.launch { list.animateScrollToItem(i) } },
                    contentAlignment = Alignment.Center,
                ) { Text(labels[i % n], style = MaterialTheme.typography.titleLarge, color = if (i == middle) ink else ink.copy(alpha = 0.5f), maxLines = 1) }
            }
        }
        Box(Modifier.padding(bottom = WHEEL_ROW).size(56.dp, 1.dp).background(rule))
        Box(Modifier.padding(top = WHEEL_ROW).size(56.dp, 1.dp).background(rule))
    }
}
