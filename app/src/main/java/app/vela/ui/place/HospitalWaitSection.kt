package app.vela.ui.place

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.hospital.ErWaitSeverity
import app.vela.core.hospital.HospitalWait
import app.vela.core.hospital.formatErWaitMinutes
import app.vela.core.model.Place
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import kotlinx.coroutines.delay

private const val HOSPITAL_REFRESH_MS = 3 * 60_000L

/**
 * Live or modeled emergency room wait-time card on a hospital's Overview sheet.
 * Shows nothing when the place is not a hospital or when no live feed covers it.
 */
@Composable
internal fun HospitalWaitSection(place: Place, dark: Boolean, ink: Color, dim: Color) {
    if (!HospitalWaits.eligible(place)) return
    LaunchedEffect(place.id) {
        while (true) {
            HospitalWaits.load(place)
            delay(HOSPITAL_REFRESH_MS)
        }
    }
    val wait = HospitalWaits.waits[place.id] ?: return
    if (!wait.hasData) return
    val ctx = LocalContext.current

    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 14.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(SheetPalette.row(dark))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.place_er_wait_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = ink,
            )
            Spacer(Modifier.width(8.dp))
            ErWaitBadge(wait, dark, dim)
        }
        Spacer(Modifier.height(6.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val mins = wait.waitMinutes
            val minM = wait.waitMinMinutes
            val maxM = wait.waitMaxMinutes
            val statusLabel = wait.statusLabel
            val headline = when {
                wait.isClosed -> stringResource(R.string.place_er_wait_closed)
                mins != null -> formatErWaitMinutes(mins)
                minM != null && maxM != null ->
                    "${formatErWaitMinutes(minM)} – ${formatErWaitMinutes(maxM)}"
                !statusLabel.isNullOrBlank() -> statusLabel
                else -> null
            }
            if (headline != null) {
                Text(
                    headline,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = erWaitColor(wait.severity, dark, ink),
                )
            }
            wait.patientsWaiting?.let { count ->
                Text(
                    pluralStringResource(R.plurals.place_er_patients_waiting, count, count),
                    style = MaterialTheme.typography.bodyMedium,
                    color = dim,
                )
            }
        }
        wait.note?.let { note ->
            Spacer(Modifier.height(4.dp))
            Text(note, style = MaterialTheme.typography.bodySmall, color = dim)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.place_er_wait_source, wait.sourceName),
            style = MaterialTheme.typography.labelSmall,
            color = dim,
            modifier = Modifier
                .dpadHighlight(RoundedCornerShape(4.dp))
                .clickable {
                    runCatching {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(wait.sourceUrl)))
                    }
                },
        )
    }
}

@Composable
private fun ErWaitBadge(wait: HospitalWait, dark: Boolean, dim: Color) {
    val (label, bg, fg) = when {
        wait.isClosed -> Triple(
            stringResource(R.string.place_er_wait_badge_closed),
            if (dark) Color(0xFF5C2626) else Color(0xFFFCE8E6),
            if (dark) Color(0xFFF28B82) else Color(0xFFC5221F),
        )
        wait.isEstimate -> Triple(
            stringResource(R.string.place_er_wait_badge_estimate),
            if (dark) Color(0xFF3C4043) else Color(0xFFE8EAED),
            dim,
        )
        else -> Triple(
            stringResource(R.string.place_er_wait_badge_live),
            if (dark) Color(0xFF5C2626) else Color(0xFFFCE8E6),
            if (dark) Color(0xFFF28B82) else Color(0xFFD93025),
        )
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = fg, letterSpacing = 0.4.sp)
    }
}

private fun erWaitColor(severity: ErWaitSeverity, dark: Boolean, fallback: Color): Color = when (severity) {
    ErWaitSeverity.GREEN -> if (dark) Color(0xFF81C995) else Color(0xFF188038)
    ErWaitSeverity.AMBER -> if (dark) Color(0xFFFDD663) else Color(0xFFB06000)
    ErWaitSeverity.RED -> if (dark) Color(0xFFF28B82) else Color(0xFFD93025)
    ErWaitSeverity.UNKNOWN -> fallback
}
