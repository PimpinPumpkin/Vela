package app.vela.ui.place

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import app.vela.R
import app.vela.core.airport.AirportIdentity
import app.vela.core.airport.AirportWait
import app.vela.core.airport.Checkpoint
import app.vela.core.airport.CheckpointKind
import app.vela.core.airport.CheckpointStatus
import app.vela.core.airport.WaitSeverity
import app.vela.core.airport.displayRows
import app.vela.core.airport.noteText
import app.vela.core.airport.rangeText
import app.vela.core.model.Place
import app.vela.ui.HideExternalLinks
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym

private const val REFRESH_MS = 3 * 60_000L
private val ROW_MIN_HEIGHT = 56.dp

/** The registry airport this place is, or null when the section would not show (gate closed or not an airport). */
internal fun airportSectionIata(place: Place): String? = if (AirportWaits.allowed()) AirportWaits.iataFor(place) else null

/** The header badge for an airport wait block: red LIVE for live telemetry, neutral ESTIMATE for modeled feeds. */
internal enum class WaitBadgeKind { LIVE, ESTIMATE, NONE }

internal fun waitBadgeKind(wait: AirportWait, nowMs: Long): WaitBadgeKind = when {
    nowMs - wait.fetchedAtMs > REFRESH_MS + 60_000L -> WaitBadgeKind.NONE
    wait.isEstimate -> WaitBadgeKind.ESTIMATE
    else -> WaitBadgeKind.LIVE
}

/**
 * "Security wait times" on an airport's Overview (SPEC 5.6c), set like the Popular times block under it: the same title
 * type and spacing, hairline dividers between rows. One row per checkpoint with its wait in traffic
 * green, amber or red, a LIVE or ESTIMATE pill, and a source footer. A row with hours expands on a tap. A source that answered with
 * nothing for a checkpoint reads "No data", never a number. A failed fetch shows nothing at all.
 */
@Composable
internal fun AirportWaitSection(place: Place, dark: Boolean, ink: Color, dim: Color) {
    val iata = airportSectionIata(place) ?: return
    val gate = AirportWaits.allowed()
    var loading by remember(iata) { mutableStateOf(AirportWaits.waits[iata] == null) }
    LaunchedEffect(iata, gate) {
        if (!gate) return@LaunchedEffect
        while (true) {
            AirportWaits.load(iata)
            loading = false
            delay(REFRESH_MS)
        }
    }
    val wait = AirportWaits.waits[iata]
    val now = rememberNow()
    if (wait == null && !loading) return
    val rows = wait?.displayRows().orEmpty()
    if (wait != null && rows.isEmpty()) return

    Column(Modifier.fillMaxWidth().padding(top = 16.dp).animateContentSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.place_airport_wait_title),
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = ink,
            )
            if (wait != null) {
                when (waitBadgeKind(wait, now)) {
                    WaitBadgeKind.LIVE -> {
                        Spacer(Modifier.width(8.dp))
                        LivePill(dark)
                    }
                    WaitBadgeKind.ESTIMATE -> {
                        Spacer(Modifier.width(8.dp))
                        EstimatePill(dark, dim)
                    }
                    WaitBadgeKind.NONE -> Unit
                }
            }
        }
        if (wait == null) {
            ShimmerRows(dim, dark)
        } else {
            Spacer(Modifier.height(4.dp))
            rows.forEachIndexed { i, cp ->
                if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(dim.copy(alpha = 0.18f)))
                CheckpointRow(cp, dark, ink, dim)
            }
            Footer(place, wait, dim, now)
        }
    }
}

/** A wall clock that ticks every 30 seconds, so "Updated 2 min. ago" and the LIVE pill stay honest while the sheet is open. */
@Composable
private fun rememberNow(): Long {
    val state = remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            state.longValue = System.currentTimeMillis()
        }
    }
    return state.longValue
}

/** Google's live marker: a small red dot and "LIVE" in its red on a pale pink (dark: a deep red wash). */
@Composable
private fun LivePill(dark: Boolean) {
    val fg = if (dark) Color(0xFFF28B82) else Color(0xFFD93025)
    val bg = if (dark) Color(0xFF5C1A15) else Color(0xFFFCE8E6)
    Row(
        Modifier.clip(CircleShape).background(bg).padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(fg))
        Spacer(Modifier.width(4.dp))
        Text(stringResource(R.string.place_airport_wait_live), color = fg, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp)
    }
}

/** Neutral badge for modeled or historical estimate feeds so they are never mistaken for live sensor data. */
@Composable
private fun EstimatePill(dark: Boolean, dim: Color) {
    val fg = if (dark) Color(0xFFBDC1C6) else Color(0xFF5F6368)
    val bg = dim.copy(alpha = if (dark) 0.20f else 0.12f)
    Row(
        Modifier.clip(CircleShape).background(bg).padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.place_airport_wait_estimate), color = fg, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp)
    }
}

/** The color a wait is drawn in: Google's traffic green, amber and red, dim when nothing is known. */
internal fun severityColor(severity: WaitSeverity, dark: Boolean, dim: Color): Color = when (severity) {
    WaitSeverity.GREEN -> SheetPalette.statusGreen(dark)
    WaitSeverity.AMBER -> SheetPalette.TrafficAmber
    WaitSeverity.RED -> SheetPalette.TrafficRed
    WaitSeverity.UNKNOWN -> dim
}

/** The checkpoint's own name, without the "- who it serves" tail the source glued on. */
internal fun checkpointTitle(cp: Checkpoint): String {
    val serves = cp.serves ?: return cp.name
    val head = cp.name.removeSuffix(serves).trimEnd().trimEnd('-', '\u2013', '\u2014', '\uFFFD').trim()
    return head.ifEmpty { cp.name }
}

/** What the checkpoint is for, under its name; null when it only repeats the name. */
internal fun checkpointSubtitle(cp: Checkpoint, passportLabel: String): String? {
    val serves = cp.serves?.takeIf { it.isNotBlank() && !it.equals(checkpointTitle(cp), ignoreCase = true) }
    return when {
        cp.kind == CheckpointKind.PASSPORT -> listOfNotNull(passportLabel, serves).joinToString(" · ")
        else -> serves
    }
}

@Composable
private fun CheckpointRow(cp: Checkpoint, dark: Boolean, ink: Color, dim: Color) {
    var open by remember(cp.name) { mutableStateOf(false) }
    val hours = cp.hours?.takeIf { it.isNotBlank() }
    val closed = cp.status == CheckpointStatus.CLOSED
    val figure = if (closed) null else cp.rangeText() ?: cp.noteText()
    val color = severityColor(cp.severity, dark, dim)
    val subtitle = checkpointSubtitle(cp, stringResource(R.string.place_airport_wait_passport))
    // A word beside a number ("Normal" under "< 5 min"); a closed checkpoint says so in place of a figure.
    val status = when {
        closed -> stringResource(R.string.place_airport_wait_closed)
        cp.rangeText() != null -> cp.noteText()
        else -> null
    }
    val shape = RoundedCornerShape(8.dp)
    Column(
        Modifier.fillMaxWidth()
            .then(if (hours != null) Modifier.clip(shape).dpadHighlight(shape).clickable { open = !open } else Modifier),
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = ROW_MIN_HEIGHT).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(checkpointTitle(cp), style = MaterialTheme.typography.bodyLarge, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            Spacer(Modifier.width(12.dp))
            Column(horizontalAlignment = Alignment.End) {
                if (figure != null) {
                    Text(figure, color = color, fontSize = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                } else if (!closed) {
                    Text(stringResource(R.string.place_airport_wait_no_data), color = dim, style = MaterialTheme.typography.bodyLarge)
                }
                status?.let { Text(it, color = if (closed || cp.isEstimateNote) dim else color, fontSize = 12.sp, maxLines = 1) }
            }
            if (hours != null) {
                Spacer(Modifier.width(4.dp))
                Icon(if (open) Sym.ExpandLess else Sym.ExpandMore, contentDescription = null, tint = dim, modifier = Modifier.size(20.dp))
            }
        }
        if (hours != null) {
            AnimatedVisibility(open) {
                Text(
                    stringResource(R.string.place_airport_wait_hours, hours),
                    style = MaterialTheme.typography.bodyMedium, color = dim,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun Footer(place: Place, wait: AirportWait, dim: Color, now: Long) {
    val context = LocalContext.current
    val ageMin = ((now - wait.fetchedAtMs) / 60_000L).coerceAtLeast(0)
    val updated = if (ageMin < 1) stringResource(R.string.place_airport_wait_updated_now) else stringResource(
        R.string.place_airport_wait_updated,
        android.text.format.DateUtils.getRelativeTimeSpanString(wait.fetchedAtMs, now, android.text.format.DateUtils.MINUTE_IN_MILLIS, android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE),
    )
    val label = AirportIdentity.sourceLabel(wait.source)
    val page = if (HideExternalLinks.on.value) null else AirportIdentity.sourcePage(wait.airport, wait.source)
    Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.place_airport_wait_footer, updated, label),
            style = MaterialTheme.typography.bodySmall, color = dim.copy(alpha = 0.85f), modifier = Modifier.weight(1f),
        )
        if (page != null) {
            val shape = CircleShape
            Text(
                stringResource(R.string.place_airport_wait_source_link),
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clip(shape).dpadHighlight(shape)
                    .clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) } }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}

/** Two placeholder rows the size of real ones, with Google's moving highlight, so the real rows replace them without a jump. */
@Composable
private fun ShimmerRows(dim: Color, dark: Boolean) {
    val shift by rememberInfiniteTransition(label = "airportShimmer").animateFloat(
        initialValue = -1f, targetValue = 2f,
        animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart),
        label = "airportShimmerShift",
    )
    val base = dim.copy(alpha = if (dark) 0.18f else 0.14f)
    val glint = dim.copy(alpha = if (dark) 0.34f else 0.26f)
    fun bar(w: Int, h: Int) = Modifier.width(w.dp).height(h.dp).clip(RoundedCornerShape(h.dp / 2)).background(
        Brush.horizontalGradient(
            0f to base, (shift - 0.25f).coerceIn(0f, 1f) to base, shift.coerceIn(0f, 1f) to glint,
            (shift + 0.25f).coerceIn(0f, 1f) to base, 1f to base,
        ),
    )
    Spacer(Modifier.height(4.dp))
    repeat(2) { i ->
        if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(dim.copy(alpha = 0.18f)))
        Row(Modifier.fillMaxWidth().heightIn(min = ROW_MIN_HEIGHT).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(bar(150, 14))
                Box(bar(96, 10))
            }
            Box(bar(72, 20))
        }
    }
}
