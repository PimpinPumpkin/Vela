package app.vela.ui.timeline

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.timeline.StoredTrip
import app.vela.core.timeline.StoredVisit
import app.vela.core.timeline.TimelineDb
import app.vela.core.timeline.TimelineStore
import app.vela.ui.VelaDialog
import app.vela.ui.dpadHighlight
import java.time.LocalDate

/**
 * The deletes: one visit, one day, a date range, or everything. Every delete
 * removes the derived rows from [TimelineDb] AND the raw recorded points from the day CSVs
 * (deleted means gone, not hidden): whole days delete their CSV file, one row rewrites its day
 * CSV without that row's points (the one allowed CSV rewrite, atomic in TimelineStore).
 */
object TimelineDeletes {
    /** One visit: its points leave the day CSV, its row is hard-deleted, the day re-segments. */
    fun deleteVisit(store: TimelineStore, db: TimelineDb, visit: StoredVisit) {
        val day = runCatching { LocalDate.parse(visit.day) }.getOrNull() ?: return
        store.removePoints(day, visit.effectiveStartMs(), visit.effectiveEndMs())
        db.deleteVisit(visit.id)
        db.syncDay(store, day)
    }

    /** One trip: same contract as [deleteVisit]. */
    fun deleteTrip(store: TimelineStore, db: TimelineDb, trip: StoredTrip) {
        val day = runCatching { LocalDate.parse(trip.day) }.getOrNull() ?: return
        store.removePoints(day, trip.effectiveStartMs(), trip.effectiveEndMs())
        db.deleteTrip(trip.id)
        db.syncDay(store, day)
    }

    fun deleteDay(store: TimelineStore, db: TimelineDb, day: LocalDate) {
        store.delete(day)
        db.deleteDay(day)
    }

    /** Whole days from [start] to [end] inclusive. Returns the days that had any fixes. */
    fun deleteRange(store: TimelineStore, db: TimelineDb, start: LocalDate, end: LocalDate): List<LocalDate> {
        val days = store.deleteRange(start, end)
        db.deleteRange(start, end)
        return days
    }

    fun deleteAll(store: TimelineStore, db: TimelineDb) {
        store.deleteAll()
        db.deleteAll()
    }
}

/**
 * Auto-delete (off, or older than 3 / 18 / 36 months). No WorkManager: the app
 * has no scheduler dependency, so the prune runs from the foreground, at most once a day
 * ([maybePrune] is called when the Timeline page loads and right after the setting changes).
 */
object TimelineAutoDelete {
    val OPTIONS = listOf(0, 3, 18, 36)
    private const val KEY_MONTHS = "timeline_auto_delete_months"
    private const val KEY_LAST = "timeline_last_prune"

    fun months(context: Context): Int =
        prefs(context).getInt(KEY_MONTHS, 0).takeIf { it in OPTIONS } ?: 0

    fun setMonths(context: Context, months: Int) {
        prefs(context).edit().putInt(KEY_MONTHS, if (months in OPTIONS) months else 0).apply()
    }

    /** The oldest kept day: days before this are pruned. Null when auto-delete is off. */
    fun cutoffDay(today: LocalDate, months: Int): LocalDate? =
        if (months in OPTIONS && months > 0) today.minusMonths(months.toLong()) else null

    /** Prunes days older than the setting. Returns the pruned days. Runs on an IO thread. */
    fun pruneNow(store: TimelineStore, db: TimelineDb, today: LocalDate, months: Int): List<LocalDate> {
        val cutoff = cutoffDay(today, months) ?: return emptyList()
        val pruned = store.pruneBefore(cutoff)
        db.pruneBefore(cutoff)
        return pruned
    }

    /** Day-gated prune: at most one run per calendar day. Returns the pruned days. */
    fun maybePrune(context: Context, store: TimelineStore, db: TimelineDb, today: LocalDate = LocalDate.now()): List<LocalDate> {
        if (prefs(context).getString(KEY_LAST, null) == today.toString()) return emptyList()
        val pruned = pruneNow(store, db, today, months(context))
        prefs(context).edit().putString(KEY_LAST, today.toString()).apply()
        return pruned
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
}

/** Auto-delete picker: off or older than 3 / 18 / 36 months. */
@Composable
fun TimelineAutoDeleteDialog(current: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    VelaDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.timeline_auto_delete),
        confirmText = stringResource(R.string.timeline_done),
        onConfirm = onDismiss,
        dismissText = stringResource(R.string.list_cancel),
        onDismiss = onDismiss,
    ) {
        Column {
            Text(stringResource(R.string.timeline_auto_delete_text))
            for (m in TimelineAutoDelete.OPTIONS) {
                val label = if (m == 0) stringResource(R.string.timeline_auto_delete_off)
                    else pluralStringResource(R.plurals.timeline_month_count, m, m)
                Row(
                    Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp))
                        .clickable { onPick(m) }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = m == current, onClick = { onPick(m) })
                    Spacer(Modifier.width(8.dp))
                    Text(label)
                }
            }
        }
    }
}

/** Date-range delete: two ISO days, start first. Invalid input keeps the dialog open. */
@Composable
fun TimelineRangeDialog(start: LocalDate, end: LocalDate, onConfirm: (LocalDate, LocalDate) -> Unit, onDismiss: () -> Unit) {
    var from by remember(start) { mutableStateOf(start.toString()) }
    var to by remember(end) { mutableStateOf(end.toString()) }
    var error by remember { mutableStateOf(false) }
    VelaDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.timeline_delete_range),
        confirmText = stringResource(R.string.timeline_delete),
        onConfirm = {
            val s = runCatching { LocalDate.parse(from.trim()) }.getOrNull()
            val e = runCatching { LocalDate.parse(to.trim()) }.getOrNull()
            if (s == null || e == null || s.isAfter(e)) error = true
            else onConfirm(s, e)
        },
        dismissText = stringResource(R.string.list_cancel),
        onDismiss = onDismiss,
    ) {
        Column {
            Text(stringResource(R.string.timeline_delete_range_text))
            OutlinedTextField(
                value = from, onValueChange = { from = it; error = false },
                label = { Text(stringResource(R.string.timeline_range_start)) },
                singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            OutlinedTextField(
                value = to, onValueChange = { to = it; error = false },
                label = { Text(stringResource(R.string.timeline_range_end)) },
                singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            if (error) Text(stringResource(R.string.timeline_range_error), modifier = Modifier.padding(top = 8.dp))
        }
    }
}
