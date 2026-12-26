package app.vela.ui.timeline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.Place
import app.vela.core.model.SavedPlace
import app.vela.core.timeline.StoredTrip
import app.vela.core.timeline.StoredVisit
import app.vela.core.timeline.TimelineSegment
import app.vela.ui.VelaDialog
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The edit flow: rename a visit, pick its place from
 * on-device sources only, correct visit/trip times, correct a trip mode, remove a visit/trip.
 * Every save writes override columns in timeline.db; the day CSV is never rewritten.
 * Place search covers the same sources as TimelineMatch (saved, recents, offline pack POIs)
 * and performs zero network lookups: this file imports nothing from net/, web/ or geocoders.
 */

/** One pickable place: a saved, recent or offline-pack row already on the phone. */
data class PlaceOption(val ref: String, val label: String, val sub: String?)

/**
 * Offline place search for the edit sheet: saved first, then recents, then packs, first hit
 * order kept. Blank-named rows and permanently-closed pack POIs never surface. [query] blank
 * lists the first [limit] rows; otherwise a case-insensitive substring match on the name.
 */
fun filterPlaceOptions(
    query: String,
    saved: List<SavedPlace> = emptyList(),
    recents: List<SavedPlace> = emptyList(),
    packs: List<Place> = emptyList(),
    limit: Int = 8,
): List<PlaceOption> {
    val q = query.trim().lowercase()
    val all = ArrayList<PlaceOption>()
    for (s in saved) if (s.name.isNotBlank()) all += PlaceOption(s.id, s.name, s.address)
    for (r in recents) if (r.name.isNotBlank()) all += PlaceOption(r.id, r.name, r.address)
    for (p in packs) {
        if (p.name.isBlank() || p.permanentlyClosed) continue
        all += PlaceOption(p.id, p.name, p.address ?: p.category)
    }
    if (q.isEmpty()) return all.take(limit)
    return all.filter { it.label.lowercase().contains(q) }.take(limit)
}

/** Edit-sheet clock field: HH:mm on the row day in the system zone (24h, parseable). */
fun clockField(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val t = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime()
    return "%02d:%02d".format(t.hour, t.minute)
}

/** Parses [text] HH:mm back onto [day]; null when the text is not a time. */
fun parseClockField(text: String, day: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Long? {
    val m = Regex("""^\s*(\d{1,2})\s*:\s*(\d{2})\s*$""").matchEntire(text) ?: return null
    val h = m.groupValues[1].toIntOrNull() ?: return null
    val min = m.groupValues[2].toIntOrNull() ?: return null
    if (h !in 0..23 || min !in 0..59) return null
    return day.atTime(h, min).atZone(zone).toInstant().toEpochMilli()
}

/**
 * Edit sheet for one visit: rename (free text), pick the place from on-device rows, correct
 * start/end time, or remove. Save writes labelOverride (+ placeRef when picked) and the time
 * overrides; blank name clears the rename back to the detected name.
 */
@Composable
fun TimelineVisitEditDialog(
    visit: StoredVisit,
    currentLabel: String?,
    saved: List<SavedPlace>,
    recents: List<SavedPlace> = emptyList(),
    packs: List<Place> = emptyList(),
    onSave: (labelOverride: String?, pickedRef: String?, startOverride: Long?, endOverride: Long?) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val day = runCatching { LocalDate.parse(visit.day) }.getOrDefault(LocalDate.now())
    var name by remember(visit.id) { mutableStateOf(currentLabel ?: "") }
    var query by remember(visit.id) { mutableStateOf("") }
    var picked by remember(visit.id) { mutableStateOf<PlaceOption?>(null) }
    var startText by remember(visit.id) { mutableStateOf(clockField(visit.effectiveStartMs())) }
    var endText by remember(visit.id) { mutableStateOf(clockField(visit.effectiveEndMs())) }
    val startMs = parseClockField(startText, day)
    val endMs = parseClockField(endText, day)
    val timeOk = startMs != null && endMs != null && startMs < endMs
    val endError = when {
        endMs == null -> true
        startMs == null -> false
        else -> startMs >= endMs
    }
    val options = remember(query, saved, recents, packs) { filterPlaceOptions(query, saved, recents, packs) }
    VelaDialog(
        onDismissRequest = onDismiss,
        title = currentLabel ?: stringResource(R.string.timeline_somewhere),
        confirmText = stringResource(R.string.list_save),
        onConfirm = {
            if (!timeOk) return@VelaDialog
            onSave(
                name.ifBlank { null },
                picked?.ref,
                if (startMs != visit.startMs) startMs else null,
                if (endMs != visit.endMs) endMs else null,
            )
        },
        dismissText = stringResource(R.string.list_cancel),
        onDismiss = onDismiss,
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it.take(80)
                    if (picked != null && it != picked?.label) picked = null
                },
                singleLine = true,
                label = { Text(stringResource(R.string.timeline_edit_name)) },
                modifier = Modifier.fillMaxWidth().dpadHighlight(),
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it.take(60) },
                singleLine = true,
                label = { Text(stringResource(R.string.timeline_edit_place_search)) },
                placeholder = { Text(stringResource(R.string.timeline_edit_place_hint)) },
                modifier = Modifier.fillMaxWidth().dpadHighlight(),
            )
            options.forEach { o ->
                Row(
                    Modifier.fillMaxWidth().dpadHighlight().clickable {
                        picked = o
                        name = o.label
                    }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Sym.Place, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(o.label, style = MaterialTheme.typography.bodyLarge)
                        if (o.sub != null) Text(o.sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (picked?.ref == o.ref) Icon(Sym.Check, null, tint = MaterialTheme.colorScheme.primary)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = startText,
                    onValueChange = { startText = it.take(5) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.timeline_edit_start)) },
                    isError = startMs == null,
                    modifier = Modifier.weight(1f).dpadHighlight(),
                )
                OutlinedTextField(
                    value = endText,
                    onValueChange = { endText = it.take(5) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.timeline_edit_end)) },
                    isError = endError,
                    modifier = Modifier.weight(1f).dpadHighlight(),
                )
            }
            if (!timeOk) Text(stringResource(R.string.timeline_edit_time_error), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = onRemove, modifier = Modifier.dpadHighlight()) {
                Icon(Sym.Delete, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.timeline_remove))
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

/**
 * Edit sheet for one trip: correct the travel mode and start/end time, or remove. Saving a mode
 * equal to the detected one clears the correction; times follow the same override contract as
 * visits and never touch the CSV or the drawn path.
 */
@Composable
fun TimelineTripEditDialog(
    trip: StoredTrip,
    onSave: (modeOverride: TimelineSegment.Mode?, startOverride: Long?, endOverride: Long?) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val day = runCatching { LocalDate.parse(trip.day) }.getOrDefault(LocalDate.now())
    var mode by remember(trip.id) { mutableStateOf(trip.effectiveMode()) }
    var startText by remember(trip.id) { mutableStateOf(clockField(trip.effectiveStartMs())) }
    var endText by remember(trip.id) { mutableStateOf(clockField(trip.effectiveEndMs())) }
    val startMs = parseClockField(startText, day)
    val endMs = parseClockField(endText, day)
    val timeOk = startMs != null && endMs != null && startMs < endMs
    val endError = when {
        endMs == null -> true
        startMs == null -> false
        else -> startMs >= endMs
    }
    VelaDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.timeline_edit_trip),
        confirmText = stringResource(R.string.list_save),
        onConfirm = {
            if (!timeOk) return@VelaDialog
            onSave(
                if (mode == trip.mode) null else mode,
                if (startMs != trip.startMs) startMs else null,
                if (endMs != trip.endMs) endMs else null,
            )
        },
        dismissText = stringResource(R.string.list_cancel),
        onDismiss = onDismiss,
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.timeline_edit_mode), style = MaterialTheme.typography.labelLarge)
            TimelineSegment.Mode.entries.forEach { m ->
                Row(
                    Modifier.fillMaxWidth().dpadHighlight().clickable { mode = m }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = mode == m, onClick = { mode = m })
                    Spacer(Modifier.width(8.dp))
                    Text(modeName(m), style = MaterialTheme.typography.bodyLarge)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = startText,
                    onValueChange = { startText = it.take(5) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.timeline_edit_start)) },
                    isError = startMs == null,
                    modifier = Modifier.weight(1f).dpadHighlight(),
                )
                OutlinedTextField(
                    value = endText,
                    onValueChange = { endText = it.take(5) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.timeline_edit_end)) },
                    isError = endError,
                    modifier = Modifier.weight(1f).dpadHighlight(),
                )
            }
            if (!timeOk) Text(stringResource(R.string.timeline_edit_time_error), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = onRemove, modifier = Modifier.dpadHighlight()) {
                Icon(Sym.Delete, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.timeline_remove))
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun modeName(m: TimelineSegment.Mode): String = stringResource(
    when (m) {
        TimelineSegment.Mode.WALKING -> R.string.timeline_walking
        TimelineSegment.Mode.CYCLING -> R.string.timeline_cycling
        TimelineSegment.Mode.DRIVING -> R.string.timeline_driving
        TimelineSegment.Mode.TRANSIT -> R.string.timeline_transit
        TimelineSegment.Mode.MOVING -> R.string.timeline_moving
    },
)
