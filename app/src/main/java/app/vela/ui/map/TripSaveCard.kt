package app.vela.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.TripPiece
import app.vela.core.model.TripPieceKind
import app.vela.core.model.TripPieceReason
import app.vela.core.model.TripPieceStatus
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym

/**
 * A trip being saved for offline: one row per piece (place, driving, walking, transit, Street
 * View, offline map) with its own state, so a piece that came back empty says so ("No data from
 * provider") instead of the whole save claiming success. Stays up when done until closed, because
 * what was and was not saved is the answer the user needs before going offline.
 */
@Composable
internal fun TripSaveCard(ui: TripSaveUi, onCancel: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val missing = ui.pieces.any { it.status == TripPieceStatus.FAILED || it.status == TripPieceStatus.NO_DATA }
                Text(
                    when {
                        !ui.done -> stringResource(R.string.trip_saving_title, ui.name)
                        missing -> stringResource(R.string.trip_saved_partly_title, ui.name)
                        else -> stringResource(R.string.trip_saved_title, ui.name)
                    },
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = if (ui.done) onDismiss else onCancel,
                    modifier = Modifier.size(32.dp).dpadHighlight(CircleShape),
                ) {
                    Icon(
                        Sym.Close,
                        contentDescription = stringResource(if (ui.done) R.string.trip_save_done else R.string.mapscreen_cancel),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            if (!ui.done) {
                Spacer(Modifier.height(6.dp))
                app.vela.ui.VelaProgressBar(ui.pct / 100f)
            }
            Spacer(Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(end = 8.dp)) {
                ui.pieces.forEach { p -> PieceRow(p) }
            }
        }
    }
}

@Composable
private fun PieceRow(p: TripPiece) {
    val dim = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.7f)
    Row(verticalAlignment = Alignment.CenterVertically) {
        when (p.status) {
            TripPieceStatus.RUNNING -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            TripPieceStatus.SAVED -> Icon(Sym.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            TripPieceStatus.FAILED -> Icon(Sym.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
            TripPieceStatus.WAITING -> Icon(Sym.Schedule, null, tint = dim, modifier = Modifier.size(18.dp))
            else -> Icon(Sym.Remove, null, tint = dim, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(10.dp))
        Text(tripPieceLabel(p.kind), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(
            tripPieceStatusText(p),
            style = MaterialTheme.typography.bodySmall,
            color = if (p.status == TripPieceStatus.FAILED) MaterialTheme.colorScheme.error else dim,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun tripPieceLabel(kind: TripPieceKind): String = stringResource(
    when (kind) {
        TripPieceKind.PLACE -> R.string.trip_piece_place
        TripPieceKind.DRIVE -> R.string.trip_piece_drive
        TripPieceKind.WALK -> R.string.trip_piece_walk
        TripPieceKind.TRANSIT -> R.string.trip_piece_transit
        TripPieceKind.STREET_VIEW -> R.string.trip_piece_sv
        TripPieceKind.MAP -> R.string.trip_piece_map
    },
)

@Composable
internal fun tripPieceStatusText(p: TripPiece): String = when (p.status) {
    TripPieceStatus.WAITING -> stringResource(R.string.trip_status_waiting)
    TripPieceStatus.RUNNING -> stringResource(R.string.trip_status_running) + (p.pct?.let { " $it%" } ?: "")
    TripPieceStatus.NO_DATA -> stringResource(R.string.trip_status_no_data)
    TripPieceStatus.FAILED -> stringResource(if (p.reason == TripPieceReason.TIMEOUT) R.string.trip_status_timeout else R.string.trip_status_failed)
    TripPieceStatus.SKIPPED -> stringResource(
        when (p.reason) {
            TripPieceReason.NO_ORIGIN -> R.string.trip_status_no_origin
            TripPieceReason.TOO_FAR -> R.string.trip_status_too_far
            TripPieceReason.WIFI_ONLY -> R.string.trip_status_wifi
            TripPieceReason.TOO_LARGE -> R.string.trip_status_too_large
            TripPieceReason.GOOGLE_OFF -> R.string.trip_status_google_off
            TripPieceReason.PHOTOS_OFF -> R.string.trip_status_photos_off
            else -> R.string.trip_status_canceled
        },
    )
    TripPieceStatus.SAVED -> when (p.kind) {
        TripPieceKind.PLACE -> if (p.count == 0 && p.count2 == 0) stringResource(R.string.trip_count_place_bare)
        else stringResource(R.string.trip_count_place, p.count, p.count2)
        TripPieceKind.DRIVE -> if (p.count2 > 0) stringResource(R.string.trip_count_routes_back, p.count, p.count2)
        else pluralStringResource(R.plurals.trip_count_routes, p.count, p.count)
        TripPieceKind.WALK -> pluralStringResource(R.plurals.trip_count_routes, p.count, p.count)
        TripPieceKind.TRANSIT -> stringResource(R.string.trip_count_transit, p.count, p.count2)
        TripPieceKind.STREET_VIEW -> when {
            p.count2 == 0 -> pluralStringResource(R.plurals.trip_count_panos, p.count, p.count)
            p.count == 0 -> stringResource(R.string.trip_count_picture)
            else -> stringResource(R.string.trip_count_panos_picture, p.count)
        }
        TripPieceKind.MAP -> stringResource(R.string.trip_count_map, formatBytes(p.bytes))
    }
}

internal fun formatBytes(b: Long): String =
    if (b < 1024 * 1024) "${b / 1024} KB" else String.format(java.util.Locale.US, "%.1f MB", b / 1048576.0)
