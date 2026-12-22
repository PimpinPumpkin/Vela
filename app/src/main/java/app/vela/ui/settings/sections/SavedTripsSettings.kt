package app.vela.ui.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.TripPieceStatus
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.map.MapUiState
import app.vela.ui.map.MapViewModel
import app.vela.ui.map.formatBytes
import app.vela.ui.map.tripPieceLabel
import app.vela.ui.settings.GroupDivider
import app.vela.ui.settings.Hint
import app.vela.ui.settings.SettingsGroup

/**
 * Settings > Offline maps > Saved trips: every trip kept with "Save trip", newest first, with its
 * date, the space it takes (files plus its map), what is missing from it, and Open / Update /
 * Delete. Open and Update go back to the map, where the trip or the save card shows.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun SavedTripsGroup(vm: MapViewModel, state: MapUiState, onCloseSettings: () -> Unit) {
    LaunchedEffect(Unit) { vm.savedTrips.refresh() }
    val context = androidx.compose.ui.platform.LocalContext.current
    SettingsGroup(title = stringResource(R.string.settings_saved_trips)) {
        Hint(stringResource(R.string.settings_saved_trips_hint))
        if (state.savedTrips.isEmpty()) {
            Text(
                stringResource(R.string.settings_saved_trips_none),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            )
        }
        state.savedTrips.forEachIndexed { i, trip ->
            if (i > 0) GroupDivider()
            Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(trip.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val date = android.text.format.DateUtils.formatDateTime(
                            context, trip.createdAtMs,
                            android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_ABBREV_MONTH,
                        )
                        Text(
                            stringResource(R.string.settings_saved_trip_meta, date, formatBytes(trip.sizeBytes + trip.tileBytes)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val missing = trip.pieces.filter { it.status != TripPieceStatus.SAVED }
                        if (trip.pieces.isEmpty()) {
                            // Saved by an earlier build that did not record its pieces.
                            Text(
                                stringResource(R.string.settings_saved_trip_old),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else if (missing.isNotEmpty()) {
                            Text(
                                stringResource(R.string.settings_saved_trip_missing, missing.map { tripPieceLabel(it.kind) }.joinToString(", ")),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    IconButton(
                        onClick = { vm.savedTrips.delete(trip.id) },
                        modifier = Modifier.dpadHighlight(CircleShape),
                    ) { Icon(Sym.Delete, contentDescription = stringResource(R.string.settings_saved_trip_delete)) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    FilledTonalButton(
                        onClick = { vm.savedTrips.open(trip.id); onCloseSettings() },
                        modifier = Modifier.dpadHighlight(CircleShape),
                    ) { Text(stringResource(R.string.settings_saved_trip_open)) }
                    if (trip.pieces.any { it.kind == app.vela.core.model.TripPieceKind.DRIVE && it.count2 > 0 }) {
                        FilledTonalButton(
                            onClick = { vm.savedTrips.open(trip.id, wayBack = true); onCloseSettings() },
                            modifier = Modifier.dpadHighlight(CircleShape),
                        ) { Text(stringResource(R.string.settings_saved_trip_back)) }
                    }
                    FilledTonalButton(
                        onClick = { vm.savedTrips.saveAgain(trip.id); onCloseSettings() },
                        enabled = !state.offline && state.tripSave?.done != false,
                        modifier = Modifier.dpadHighlight(CircleShape),
                    ) {
                        Icon(Sym.Refresh, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
                        Text(stringResource(R.string.settings_saved_trip_update))
                    }
                }
            }
        }
    }
}
