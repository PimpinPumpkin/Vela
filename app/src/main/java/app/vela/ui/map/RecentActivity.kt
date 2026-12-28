package app.vela.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.data.PlaceActivity
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.theme.isAppInDarkTheme

/** How many lines of activity the You page shows. */
private const val ACTIVITY_SHOWN = 60

/** Recent activity on the You page: newest first under its day, a tap opens the place, the cross takes the line away. */
internal fun LazyListScope.recentActivity(activity: List<PlaceActivity>, header: @Composable () -> Unit, onOpen: (PlaceActivity) -> Unit, onRemove: (PlaceActivity) -> Unit) {
    if (activity.isEmpty()) return
    item(key = "activity-head") { header() }
    var lastDay = ""
    activity.take(ACTIVITY_SHOWN).forEach { a ->
        val day = activityDay(a.at)
        if (day != lastDay) {
            item(key = "day:$day:${a.at}") {
                Text(activityDayLabel(a.at), style = MaterialTheme.typography.labelLarge, color = SheetPalette.dim(isAppInDarkTheme()), modifier = Modifier.padding(start = 20.dp, top = 10.dp, bottom = 2.dp))
            }
            lastDay = day
        }
        item(key = "act:${a.place.id}:${a.kind}:${a.at}") {
            ActivityRow(activityIcon(a.kind), a.place.name, stringResource(activityLabel(a.kind)) + " \u00B7 " + activityTime(a.at), onRemove = { onRemove(a) }) { onOpen(a) }
        }
    }
}

private fun activityDay(at: Long): String =
    java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()

@Composable
private fun activityDayLabel(at: Long): String {
    val day = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    val today = java.time.LocalDate.now()
    return when (day) {
        today -> stringResource(R.string.you_today)
        today.minusDays(1) -> stringResource(R.string.you_yesterday)
        else -> java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).format(day)
    }
}

/** The clock time of [at], following the 12/24-hour setting like the arrival clock. */
private fun activityTime(at: Long): String {
    val t = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
    val fmt = if (app.vela.ui.Clock24.on.value) java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        else java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT)
    return t.format(fmt)
}

private fun activityIcon(kind: String): androidx.compose.ui.graphics.vector.ImageVector = when (kind) {
    app.vela.core.data.PlaceActivityStore.KIND_DIRECTIONS -> Sym.Directions
    app.vela.core.data.PlaceActivityStore.KIND_CALLED -> Sym.Call
    app.vela.core.data.PlaceActivityStore.KIND_SHARED -> Sym.Share
    app.vela.core.data.PlaceActivityStore.KIND_SAVED -> Sym.Bookmark
    else -> Sym.History
}

private fun activityLabel(kind: String): Int = when (kind) {
    app.vela.core.data.PlaceActivityStore.KIND_DIRECTIONS -> R.string.you_act_directions
    app.vela.core.data.PlaceActivityStore.KIND_CALLED -> R.string.you_act_called
    app.vela.core.data.PlaceActivityStore.KIND_SHARED -> R.string.you_act_shared
    app.vela.core.data.PlaceActivityStore.KIND_SAVED -> R.string.you_act_saved
    else -> R.string.you_act_viewed
}

/** One row of the You page: a glyph in a tinted circle, a title and a line under it; tap opens. */
@Composable
internal fun ActivityRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String?, onRemove: (() -> Unit)? = null, onOpen: () -> Unit) {
    val dark = isAppInDarkTheme()
    val amoled = app.vela.ui.theme.isAppInAmoled()
    Row(
        Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).clickable(onClick = onOpen).padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(38.dp).background(SheetPalette.dim(dark).copy(alpha = if (amoled) 0.24f else 0.14f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = SheetPalette.dim(dark), modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = SheetPalette.ink(dark), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (!sub.isNullOrBlank()) Text(sub, style = MaterialTheme.typography.bodySmall, color = SheetPalette.dim(dark), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (onRemove != null) {
            IconButton(onClick = onRemove, modifier = Modifier.size(36.dp).dpadHighlight(CircleShape)) {
                Icon(Sym.Close, contentDescription = stringResource(R.string.you_remove), tint = SheetPalette.dim(dark), modifier = Modifier.size(18.dp))
            }
        }
    }
}
