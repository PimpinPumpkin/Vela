package app.vela.ui.place

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.data.ClockFormat
import app.vela.core.model.Place
import app.vela.core.model.StopDeparture
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import app.vela.core.model.boardDestination
import app.vela.core.model.displayHeadsign
import app.vela.core.util.PlaceZone
import app.vela.core.util.PlaceZones
import app.vela.ui.AppVisibility
import app.vela.ui.DemoClock
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/*
 * A stop's departure board: one chip per line, then every departure of all lines in one list by time, with the days
 * parted and the ones that left folded away. A tap on a departure opens that run's stops.
 */

/** Rows the list shows at most: a large station's reply holds hundreds. */
private const val BOARD_ROWS = 80

/** Under this a departure reads in minutes, from here on by the clock. */
private const val MINUTES_UNTIL_SEC = 60L * 60L

/** A run this long gone is a previous one. */
private const val GONE_SEC = 60L

internal class BoardRow(val line: StopDepartureLine, val dep: StopDeparture)

/** The departures of [board] on [line] (null: all) by time: the ones that left, newest first, and the ones to come. */
internal fun boardRows(board: StopDepartures, line: String?, nowSec: Long): Pair<List<BoardRow>, List<BoardRow>> {
    val all = board.lines.filter { line == null || it.lineKey == line }.flatMap { l -> l.upcoming.map { BoardRow(l, it) } }
        .sortedBy { it.dep.epochSec ?: Long.MAX_VALUE }
    val (gone, next) = all.partition { (it.dep.epochSec ?: Long.MAX_VALUE) < nowSec - GONE_SEC }
    return gone.asReversed() to next.take(BOARD_ROWS)
}

/** How many days after today, at the stop, [epochSec] is. */
internal fun boardDay(epochSec: Long, nowSec: Long, zone: PlaceZone?): Long {
    fun day(s: Long) = zone?.localDateTime(s * 1000)?.toLocalDate()
        ?: java.time.Instant.ofEpochSecond(s).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    return java.time.temporal.ChronoUnit.DAYS.between(day(nowSec), day(epochSec))
}

private val MERIDIEM = Regex("""^(.+?)[\s\u00A0\u202F]+([AP]\.?M\.?)$""", RegexOption.IGNORE_CASE)

/** "4:35 PM" as its face and what stands small under it; a 24 hour time is all face. */
internal fun clockParts(clock: String?): Pair<String, String?> {
    val t = clock?.trim().orEmpty()
    val m = MERIDIEM.matchEntire(t) ?: return t to null
    return m.groupValues[1].trim() to m.groupValues[2]
}

@Composable
internal fun StopDepartureBoard(
    place: Place,
    board: StopDepartures?,
    loading: Boolean,
    ink: Color,
    dim: Color,
    dark: Boolean,
    onTapRoute: (StopDepartureLine) -> Unit,
    cachedAt: Long?,
) {
    if (board == null && !loading) return
    Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Sym.DirectionsTransit, contentDescription = null, tint = dim, modifier = Modifier.size(18.dp))
        Text(stringResource(R.string.place_departures), style = MaterialTheme.typography.titleSmall, color = ink)
    }
    // A board kept for offline says when it was seen: the lines are right, the times are of that hour.
    if (board != null && cachedAt != null) Text(
        stringResource(R.string.place_transit_cached, android.text.format.DateUtils.getRelativeTimeSpanString(cachedAt).toString()),
        style = MaterialTheme.typography.bodySmall, color = dim, modifier = Modifier.padding(top = 4.dp),
    )
    if (board == null) {
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(stringResource(R.string.place_finding_transit), style = MaterialTheme.typography.bodyMedium, color = dim)
        }
        return
    }
    val nowSec by produceState(initialValue = DemoClock.nowSec()) {
        while (true) { delay(30_000L); AppVisibility.foreground.first { it }; value = DemoClock.nowSec() }
    }
    // The feed names the stop's own zone: a stop far away reads by its own clock and days.
    val zone = remember(place.id, board.zoneId) {
        board.zoneId?.let { PlaceZones.learn(place.featureId, place.location.lat, place.location.lng, it) }
        PlaceZones.zoneFor(place)
    }
    val chips = remember(board) { board.lines.filter { it.lineKey.isNotEmpty() }.distinctBy { it.lineKey } }
    var picked by remember(place.id) { mutableStateOf<String?>(null) }
    val line = picked?.takeIf { p -> chips.any { it.lineKey == p } }
    if (chips.size > 1) LineChips(chips, line, ink, dim, dark) { picked = it }
    val (gone, next) = remember(board, line, nowSec) { boardRows(board, line, nowSec) }
    if (gone.isNotEmpty()) PreviousDepartures(gone, nowSec, zone, ink, dim, dark, onTapRoute)
    Column(Modifier.padding(top = 4.dp)) {
        var day = 0L
        next.forEachIndexed { i, r ->
            val d = r.dep.epochSec?.let { boardDay(it, nowSec, zone) } ?: 0L
            if (d > day) { day = d; Text(dayName(d, r.dep.epochSec ?: 0L, zone), style = MaterialTheme.typography.labelMedium, color = dim, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)) }
            key(r.dep.tripId ?: i, r.dep.epochSec) { DepartureRow(r, nowSec, zone, ink, dim, dark, onTapRoute) }
            if (i < next.lastIndex) HorizontalDivider(color = SheetPalette.row(dark), thickness = 0.5.dp)
        }
    }
}

/** "Tomorrow, Dec 23", later "Thu, Dec 24", in the stop's zone. */
@Composable
private fun dayName(days: Long, epochSec: Long, zone: PlaceZone?): String {
    fun text(pattern: String) = java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(java.util.Locale.getDefault(), pattern), java.util.Locale.getDefault())
        .apply { timeZone = zoneOf(zone, epochSec) }.format(java.util.Date(epochSec * 1000))
    return if (days == 1L) stringResource(R.string.place_board_tomorrow, text("MMMd")) else text("EEEMMMd")
}

private fun zoneOf(zone: PlaceZone?, epochSec: Long): java.util.TimeZone =
    zone?.let { java.util.SimpleTimeZone(it.offsetSec(epochSec) * 1000, "stop") } ?: java.util.TimeZone.getDefault()

/** One chip per line in the board's order, in the line's color. The picked one is ringed and the others fade; a second
 *  tap shows all lines again. */
@Composable
private fun LineChips(lines: List<StopDepartureLine>, picked: String?, ink: Color, dim: Color, dark: Boolean, onPick: (String?) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        lines.forEach { l ->
            val on = picked == l.lineKey
            val own = parseHexColor(l.colorHex)
            val fill = own ?: if (dark) Color(0xFF3C4043) else Color(0xFFE8EAED)
            val text = if (own != null) onLineColor(own, l.textColorHex) else ink
            Box(
                Modifier.height(36.dp).clip(CircleShape).background(fill.copy(alpha = if (picked == null || on) 1f else 0.4f))
                    .then(if (on) Modifier.border(2.dp, ink, CircleShape) else if (fill.luminance() > 0.9f && !dark) Modifier.border(1.dp, dim.copy(alpha = 0.4f), CircleShape) else Modifier)
                    .dpadHighlight(CircleShape).clickable { onPick(if (on) null else l.lineKey) }.padding(horizontal = 14.dp).widthIn(max = 160.dp),
                contentAlignment = Alignment.Center,
            ) { Text(l.lineKey, style = MaterialTheme.typography.labelLarge, color = text, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

private fun onLineColor(fill: Color, text: String?): Color = parseHexColor(text) ?: if (fill.luminance() > 0.5f) Color(0xFF202124) else Color.White

@Composable
private fun PreviousDepartures(gone: List<BoardRow>, nowSec: Long, zone: PlaceZone?, ink: Color, dim: Color, dark: Boolean, onTapRoute: (StopDepartureLine) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp).clip(shape).dpadHighlight(shape).clickable { open = !open }.padding(vertical = 10.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (open) Sym.ExpandLess else Sym.ExpandMore, contentDescription = null, tint = ink)
        Spacer(Modifier.width(12.dp))
        Text(stringResource(R.string.place_previous_departures), style = MaterialTheme.typography.bodyLarge, color = ink)
    }
    AnimatedVisibility(open) { Column { gone.forEach { DepartureRow(it, nowSec, zone, ink, dim, dark, onTapRoute) } } }
}

/** The line and where it goes, how it runs, and when: minutes within the hour, else the clock. */
@Composable
private fun DepartureRow(r: BoardRow, nowSec: Long, zone: PlaceZone?, ink: Color, dim: Color, dark: Boolean, onTapRoute: (StopDepartureLine) -> Unit) {
    val line = r.line
    val dep = r.dep
    // A rail line with a code and a name ("JY", "Yamanote Line") shows both, and goes "for" somewhere.
    val named = line.lineName != null
    val to = boardDestination(named, line.destination, line.headsign)?.let { if (named) stringResource(R.string.place_board_for, it) else it }
    val badge = line.lineName ?: line.label
    val beside = !named && badge != null && badge.length <= 20
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).dpadHighlight(shape).clickable { onTapRoute(line) }.padding(vertical = 12.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(modeIcon(line.mode), contentDescription = null, tint = dim, modifier = Modifier.size(20.dp))
                if (named) line.label?.let { LineBadge(it, null, null, ink, dim) }
                if (badge != null) LineBadge(badge, line.colorHex, line.textColorHex, ink, dim)
                if (beside || badge == null) (to ?: displayHeadsign(line.headsign))?.let { Destination(it, ink, Modifier.weight(1f, fill = false)) }
            }
            if (!beside && badge != null) to?.let { Destination(it, ink) }
            DepartureStatus(line, dep, zone, dim, dark)
        }
        DepartureTime(dep, nowSec, ink, dim)
    }
}

@Composable
private fun Destination(text: String, ink: Color, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.bodyLarge, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)

/** The line's name on its own color, or in a thin frame when no source gives one. */
@Composable
private fun LineBadge(text: String, colorHex: String?, textColorHex: String?, ink: Color, dim: Color) {
    val fill = parseHexColor(colorHex)
    val shape = RoundedCornerShape(4.dp)
    val framed = fill == null || fill.luminance() > 0.9f
    Text(
        text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        color = if (fill == null) ink else onLineColor(fill, textColorHex),
        modifier = Modifier.widthIn(max = 240.dp).background(fill ?: Color.Transparent, shape)
            .then(if (framed) Modifier.border(1.dp, dim.copy(alpha = 0.5f), shape) else Modifier).padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

/** "Delayed 4 min" with the time it should have left, "On time", or "Scheduled" with no live word; then platform, kind of
 *  service, how often it runs and how full it is, each only when a source says so. */
@Composable
private fun DepartureStatus(line: StopDepartureLine, dep: StopDeparture, zone: PlaceZone?, dim: Color, dark: Boolean) {
    val delay = dep.delayMin ?: 0
    val style = MaterialTheme.typography.labelMedium
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            when {
                !dep.realtime -> stringResource(R.string.place_transit_scheduled)
                delay > 0 -> stringResource(R.string.place_board_delayed, delay)
                delay < 0 -> stringResource(R.string.place_board_early, -delay)
                else -> stringResource(R.string.place_board_on_time)
            },
            style = style, maxLines = 1,
            color = if (!dep.realtime) dim else if (delay > 0) SheetPalette.TrafficRed else SheetPalette.statusGreen(dark),
        )
        if (dep.realtime && delay > 0) dep.epochSec?.let { live ->
            val at = live - delay * 60L
            val text = remember(at, zone, ClockFormat.use24h) {
                java.text.SimpleDateFormat(if (ClockFormat.use24h) "HH:mm" else "h:mm a", java.util.Locale.US).apply { timeZone = zoneOf(zone, at) }.format(java.util.Date(at * 1000))
            }
            Text(text, style = style, color = dim, textDecoration = TextDecoration.LineThrough, maxLines = 1)
        }
        val more = listOfNotNull(dep.platform?.let { stringResource(R.string.place_board_platform, it) }, line.serviceType, line.headwayText?.let { stringResource(R.string.place_every, it) })
        if (more.isNotEmpty()) Text("· " + more.joinToString(" · "), style = style, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (dep.crowding != null) Icon(
            Sym.Person, tint = dim, modifier = Modifier.size(16.dp),
            contentDescription = stringResource(if (dep.crowding == "least") R.string.place_board_not_crowded else R.string.place_board_crowding),
        )
    }
}

@Composable
private fun DepartureTime(dep: StopDeparture, nowSec: Long, ink: Color, dim: Color) {
    val (face, half) = clockParts(dep.clockText)
    val left = dep.epochSec?.let { it - nowSec }
    val soon = left != null && left >= -GONE_SEC && left < MINUTES_UNTIL_SEC
    val minutes = if (soon) ((left!! + 30) / 60).toInt().takeIf { it > 0 } else null
    val big = MaterialTheme.typography.titleLarge.copy(fontSize = 24.sp, lineHeight = 28.sp)
    Column(Modifier.padding(start = 8.dp), horizontalAlignment = Alignment.End) {
        Text(if (!soon) face else minutes?.toString() ?: stringResource(R.string.place_board_now), style = big, fontWeight = FontWeight.Medium, color = ink, maxLines = 1)
        val small = if (minutes != null) stringResource(R.string.place_board_min) else half.takeIf { !soon }
        if (small != null) Text(small, style = MaterialTheme.typography.labelSmall, color = dim)
    }
}
