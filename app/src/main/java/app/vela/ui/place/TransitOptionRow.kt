package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.ui.dpadHighlight
import app.vela.ui.formatDuration
import app.vela.ui.icons.Sym

@Composable
internal fun TransitOptionRow(t: TransitItinerary, nowSec: Long, also: List<TransitItinerary>, ink: Color, dim: Color, dark: Boolean, onOpen: (TransitItinerary) -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .then(if (t.steps.isNotEmpty()) Modifier.dpadHighlight(RoundedCornerShape(12.dp)).clickable { onOpen(t) } else Modifier)
            .padding(vertical = 12.dp),
    ) { TransitOptionBody(t, nowSec, also, ink, dim, dark) }
}

/**
 * One transit option of the directions sheet: the trip's length large on the left ("1h" over "31m"), then its clock window
 * and fare, the chain of walks and lines, when and where it leaves, the later departures of the same chain, and its first
 * service alert. A tap opens the trip's own page.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun TransitOptionBody(
    t: TransitItinerary,
    nowSec: Long,
    also: List<TransitItinerary>,
    ink: Color,
    dim: Color,
    dark: Boolean,
) {
    val dur = t.durationText.orEmpty().trim()
    val big = splitDuration(dur)
    val delayedColor = if (dark) Color(0xFFF28B82) else Color(0xFFD93025)
    val onTimeColor = if (dark) Color(0xFF81C995) else Color(0xFF188038)
    val amber = if (dark) Color(0xFFFBBC04) else Color(0xFFE37400)
    Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.width(GTransit.leftCol), horizontalAlignment = Alignment.Start) {
            if (big != null) {
                Text(big.first, fontSize = GTransit.bigSp, lineHeight = GTransit.bigLineSp, fontWeight = FontWeight.Medium, color = ink)
                if (big.second.isNotEmpty()) Text(big.second, fontSize = GTransit.subSp, lineHeight = GTransit.subLineSp, fontWeight = FontWeight.Medium, color = ink)
            } else if (dur.isNotEmpty()) {
                Text(dur, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium, color = ink)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(GTransit.gap)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val dep = t.departureEpochSec
                val arr = t.arrivalEpochSec
                val range = if (dep != null && arr != null) {
                    val z = tripZone(t)
                    transitRange(epochLocal(dep, z), epochLocal(arr, arrivalZone(t)), epochLocal(nowSec, z).toLocalDate(), clockFormatter(app.vela.ui.Clock24.on.value))
                } else listOfNotNull(t.departureText, t.arrivalText).joinToString(" – ")
                Text(range.ifEmpty { dur }, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = ink, modifier = Modifier.weight(1f))
                t.fare?.let { Text(it, fontSize = GTransit.bodySp, color = dim, modifier = Modifier.padding(start = 8.dp)) }
            }
            TransitChain(t, ink, dim, dark)
            // The status line: "in N min (delayed|on time|early) from <stop>" when the
            // board stop carries live data, else "Scheduled at <clock> from <stop>". The "Also" line mirrors
            // the first line's shape entry by entry, each with its own status word.
            val ride = t.steps.firstOrNull { it.line != null }
            val live = isLiveRide(ride)
            val inText = departureIn(t.departureEpochSec, nowSec)
            val earlyWord = stringResource(R.string.place_transit_early)
            val delayedWord = stringResource(R.string.place_transit_delayed)
            val onTimeWord = stringResource(R.string.place_transit_on_time)
            val from = ride?.boardStop?.name?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.place_transit_from, it) }
            if (inText != null || from != null) {
                Text(
                    buildAnnotatedString {
                        val firstClock = t.departureEpochSec?.let { epochClock(it, tripZone(t)) } ?: t.departureText.orEmpty()
                        if (live && inText != null) {
                            append(inText)
                            append(statusSpan(ride, delayedWord, onTimeWord, earlyWord, delayedColor, onTimeColor, dim))
                        } else {
                            append(stringResource(R.string.place_transit_scheduled_at, firstClock))
                        }
                        if (from != null) { if (length > 0) append(' '); append(from) }
                    },
                    fontSize = GTransit.bodySp, lineHeight = GTransit.bodyLineSp, color = dim,
                )
            }
            // "Also ...": the same chain leaving later, from this list, each entry shaped like the first
            // line. "Also scheduled at ..." when entries are timetable-only (no live data anywhere).
            if (also.isNotEmpty()) {
                val alsoWord = stringResource(R.string.place_transit_also)
                val atWord = stringResource(R.string.place_transit_also_at)
                val schedWord = stringResource(R.string.place_transit_scheduled).lowercase()
                val anyLive = isLiveRide(ride) || also.any { isLiveRide(it.steps.firstOrNull { s -> s.line != null }) }
                // An entry with neither a live countdown nor a clock to read has nothing to say: skipped, not
                // printed as a dangling "at ".
                val alsoRows = also.mapNotNull { o ->
                    val oRide = o.steps.firstOrNull { it.line != null }
                    val oIn = departureIn(o.departureEpochSec, nowSec)
                    val oClock = o.departureEpochSec?.let { epochClock(it, tripZone(o)) } ?: o.departureText.orEmpty()
                    val live = isLiveRide(oRide) && oIn != null
                    if (!live && oClock.isEmpty()) null else AlsoRow(oRide, oIn.takeIf { live }, oClock)
                }
                if (alsoRows.isNotEmpty()) Text(
                    buildAnnotatedString {
                        append(alsoWord); append(' ')
                        if (!anyLive) { append(schedWord); append(' ') }
                        // Google reads "Also scheduled at 10:03 p.m., 10:33 p.m.": "at" once per run of timetable entries.
                        var atShown = false
                        alsoRows.forEachIndexed { i, o ->
                            if (i > 0) append(", ")
                            if (o.live != null) { append(o.live); atShown = false } else { if (!atShown) { append(atWord); append(' ') }; atShown = true; append(o.clock) }
                            append(statusSpan(o.ride, delayedWord, onTimeWord, earlyWord, delayedColor, onTimeColor, dim))
                        }
                    },
                    fontSize = GTransit.bodySp, lineHeight = GTransit.bodyLineSp, color = dim,
                )
            }
            t.alerts.firstOrNull()?.let { alert ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Sym.Warning, contentDescription = null, tint = amber, modifier = Modifier.size(GTransit.alertIcon))
                    Text(alert, fontSize = GTransit.bodySp, fontWeight = FontWeight.Medium, color = amber, maxLines = 2)
                }
            }
        }
    }
}

/** Whether a trip's chain draws the walk and vehicle glyphs: always up to three rides; with more, only unless the trip lasts [LONG_TRIP_SEC] or more (a
 *  trip of days, where Google's chain is chips alone). A trip with no times keeps its glyphs. */
internal fun chainKeepsGlyphs(rides: Int, departEpochSec: Long?, arriveEpochSec: Long?): Boolean {
    if (rides <= 3) return true
    if (departEpochSec == null || arriveEpochSec == null) return true
    return arriveEpochSec - departEpochSec < LONG_TRIP_SEC
}

private const val LONG_TRIP_SEC = 12L * 3600L

/** One "Also ..." entry: the leg it boards, its live countdown (null = timetable only) and its clock text. */
private class AlsoRow(val ride: TransitStep?, val live: String?, val clock: String)

/** The chain of a trip: its walks (minutes under the glyph) and its lines (mode glyph and badge in the agency's colors). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun TransitChain(t: TransitItinerary, ink: Color, dim: Color, dark: Boolean) {
    val legs = chainLegs(t.steps)
    // A chain of many rides on a trip of days drops the vehicle glyphs and keeps the chips, as Google's does; a city trip of
    // four or more rides keeps its icons and wraps to more lines (a bare walk number reads as a route number).
    val glyphs = chainKeepsGlyphs(legs.count { it.line != null }, t.departureEpochSec, t.arrivalEpochSec)
    if (legs.isNotEmpty() || t.lines.isNotEmpty()) {
        // A long chain (a trip of days) packs tighter, like Google's: 3 dp between chips instead of 6.
        val gap = if (glyphs) GTransit.chainGap else 3.dp
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            if (legs.isEmpty()) t.lines.take(6).forEachIndexed { i, line ->
                if (i > 0) Box(Modifier.align(Alignment.CenterVertically)) { ChainChevron(dim) }
                Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GTransit.vehicleGap)) {
                    GLegIcon(line.mode, ink)
                    GLinePill(line, dark)
                }
            } else legs.take(12).forEachIndexed { i, leg ->
                if (i > 0) Box(Modifier.align(Alignment.CenterVertically)) { ChainChevron(dim) }
                val line = leg.line
                if (line != null) {
                    Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GTransit.vehicleGap)) {
                        if (glyphs) GLegIcon(leg.mode, ink)
                        GLinePill(line, dark)
                    }
                } else Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.Bottom) {
                    // A long chain keeps only the walk's minutes (Google's "7"), the glyph is spoken through the description.
                    if (glyphs) Icon(Sym.DirectionsWalk, contentDescription = stringResource(R.string.place_walk), tint = ink, modifier = Modifier.size(GTransit.walkIcon))
                    val walkDesc = stringResource(R.string.place_walk)
                    leg.durationText?.let { d -> walkMinutes(d)?.let { Text(it, fontSize = if (glyphs) GTransit.walkSubSp else 12.sp, lineHeight = if (glyphs) GTransit.walkSubLineSp else 14.sp, color = ink, modifier = if (glyphs) Modifier else Modifier.semantics { contentDescription = walkDesc }) } }
                }
            }
        }
    }
}

/** Sizes of the option row, in one place. */
private object GTransit {
    val leftCol = 48.dp
    val bigSp = 28.sp; val bigLineSp = 30.sp
    val subSp = 16.sp; val subLineSp = 20.sp
    val bodySp = 14.sp; val bodyLineSp = 20.sp
    val walkSubSp = 10.sp; val walkSubLineSp = 11.sp
    val gap = 3.dp
    val chainGap = 6.dp
    val vehicleGap = 4.dp
    val walkIcon = 20.dp
    val vehicleIcon = 20.dp
    val chevron = 14.dp
    val alertIcon = 18.dp
    val chipSp = 14.sp; val chipLineSp = 16.sp
    val chipMaxWidth = 76.dp
    val chipCorner = 7.dp
}

@Composable
private fun ChainChevron(dim: Color) {
    Icon(Sym.ChevronRight, contentDescription = null, tint = dim, modifier = Modifier.size(GTransit.chevron))
}

@Composable
private fun GLegIcon(mode: TransitMode, ink: Color) {
    Icon(transitModeIcon(mode), contentDescription = null, tint = ink, modifier = Modifier.size(GTransit.vehicleIcon))
}

/** The chip's fill and text: the agency's own pair, but its text color only over its own fill (a feed's white text
 *  on the fallback pale gray would vanish); else the pale gray with dark text. */
internal fun linePillColors(colorHex: String?, textColorHex: String?, dark: Boolean): Pair<Color, Color> {
    val custom = parseHexColor(colorHex)
    val bg = custom ?: if (dark) Color(0xFFE8EAED) else Color(0xFFEDEDED)
    val fg = custom?.let { parseHexColor(textColorHex) } ?: if (bg.luminance() > 0.5f) Color(0xFF202124) else Color.White
    return bg to fg
}

/** The line chip: the agency's own fill and text colors when the feed carries them, else a
 *  pale gray chip with dark text. */
@Composable
internal fun GLinePill(line: TransitLine, dark: Boolean) {
    val (bg, fg) = linePillColors(line.colorHex, line.textColorHex, dark)
    Box(
        Modifier.clip(RoundedCornerShape(GTransit.chipCorner)).background(bg)
            // A color that would melt into the sheet gets a thin outline, as on the boards.
            .then(if (BadgeContrast.needsOutline(bg, dark)) Modifier.border(1.dp, app.vela.ui.SheetPalette.dim(dark).copy(alpha = 0.7f), RoundedCornerShape(GTransit.chipCorner)) else Modifier)
            .padding(horizontal = 6.dp, vertical = 1.5.dp),
        contentAlignment = Alignment.Center,
    ) {
        // A carrier without a route number is its name: cut with an ellipsis ("FlixBu...") as on Google's.
        Text(
            line.name, fontSize = GTransit.chipSp, lineHeight = GTransit.chipLineSp, fontWeight = FontWeight.Medium, color = fg,
            maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = GTransit.chipMaxWidth),
        )
    }
}

/** A board stop is live when the feed carries real-time data for it: a signed delay, or a live
 *  time distinct from silence. Timetable-only trips carry neither, so they read as scheduled. */
private fun isLiveRide(ride: TransitStep?): Boolean {
    if (ride == null) return false
    return ride.delayText != null || ride.boardStop?.realtime == true
}

/** " (delayed)" in red, " (on time)" in green, " (early)" in the plain dim tone, nothing when the
 *  feed carries no live time for the board stop. */
private fun statusSpan(ride: TransitStep?, delayed: String, onTime: String, early: String, delayedColor: Color, onTimeColor: Color, plain: Color): androidx.compose.ui.text.AnnotatedString = buildAnnotatedString {
    if (!isLiveRide(ride)) return@buildAnnotatedString
    val late = ride?.delayText?.endsWith("late") == true
    val word = if (late) delayed else if (ride?.delayText?.endsWith("early") == true) early else onTime
    append(" (")
    withStyle(SpanStyle(color = if (late) delayedColor else if (word == early) plain else onTimeColor)) { append(word) }
    append(")")
}

/** "in 15 min", "in 1 h 6 min", "now"; null once the bus has left or when it is hours away. */
@Composable
private fun departureIn(depEpochSec: Long?, nowSec: Long): String? {
    val dep = depEpochSec ?: return null
    val diff = dep - nowSec
    if (diff < -60L || diff > 12L * 3600L) return null
    if (diff <= 60L) return stringResource(R.string.place_transit_leaves_now)
    val mins = ((diff + 30L) / 60L).toInt()
    if (mins >= 60) return stringResource(R.string.place_transit_in_duration, formatDuration(diff.toDouble()))
    return stringResource(R.string.place_transit_in_min, mins)
}

private val DURATION_D = Regex("""(\d+)\s*d(?:ays?)?(?![A-Za-z])""")
private val DURATION_H = Regex("""(\d+)\s*h""")
private val DURATION_MIN = Regex("""(\d+)\s*min""")

/** True when the "h" and "min" parts account for every number in [dur]: "1 day 15 mins" or "1 ora 20 min" carry a
 *  number the two patterns do not read, and a truncated "15" or "20" would pass for the whole duration. */
private fun durationFullyRead(dur: String): Boolean =
    dur.replace(DURATION_D, "").replace(DURATION_H, "").replace(DURATION_MIN, "").none { it.isDigit() }

/** "1 h 31 min" -> ("1h", "31m"); "28 min" -> ("28", "min"); a day or more reads "2 days 12 hr" or "60 h" -> ("2d", "12h"); days with minutes stay one line;
 *  null when the text is in another shape. */
internal fun splitDuration(dur: String): Pair<String, String>? {
    if (!durationFullyRead(dur)) return null
    var d = DURATION_D.find(dur)?.groupValues?.get(1)?.toIntOrNull()
    var h = DURATION_H.find(dur)?.groupValues?.get(1)?.toIntOrNull()
    if (d == null && h != null && h >= 24) { d = h / 24; h %= 24 }
    // Days with minutes ("1 day 15 mins") stay in the plain single line: the two-line form has no room for the minutes.
    if (d != null && DURATION_MIN.containsMatchIn(dur)) return null
    if (d != null) return (d.toString() + "d") to (h?.takeIf { it > 0 }?.let { it.toString() + "h" } ?: "")
    return splitHourMinute(DURATION_H.find(dur)?.groupValues?.get(1), DURATION_MIN.find(dur)?.groupValues?.get(1))
}

private fun splitHourMinute(h: String?, m: String?): Pair<String, String>? {
    return when {
        h != null -> (h + "h") to (m?.let { it + "m" } ?: "")
        m != null -> m to "min"
        else -> null
    }
}

/** The walk leg's minutes for the chain's subscript ("7 min" -> "7", "1 h 5 min" -> "65"). */
internal fun walkMinutes(dur: String): String? {
    if (!durationFullyRead(dur)) return null
    if (DURATION_D.containsMatchIn(dur)) return null // a walk of days has no minute subscript
    val h = DURATION_H.find(dur)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    val m = DURATION_MIN.find(dur)?.groupValues?.get(1)?.toIntOrNull()
    return if (m == null && h == 0) null else (h * 60 + (m ?: 0)).toString()
}

/** The zone of where the trip starts (its first boarding stop), when Google described a place near it: the clock a feed epoch is read in. */
internal fun tripZone(t: TransitItinerary): app.vela.core.util.PlaceZone? =
    t.steps.firstNotNullOfOrNull { it.boardStop?.location }?.let { app.vela.core.util.PlaceZones.zoneFor(null, it.lat, it.lng) }

/** The zone of where the trip ends (its last alighting stop; the start's zone when none is known): the clock the arrival epoch is read in. */
internal fun arrivalZone(t: TransitItinerary): app.vela.core.util.PlaceZone? =
    t.steps.asReversed().firstNotNullOfOrNull { it.alightStop?.location }
        ?.let { app.vela.core.util.PlaceZones.zoneFor(null, it.lat, it.lng) } ?: tripZone(t)

/** A clock time in the device's own format, from a departure epoch. */
internal fun epochClock(epochSec: Long, zone: app.vela.core.util.PlaceZone? = null): String {
    val t = zone?.localDateTime(epochSec * 1000L)?.toLocalTime()
        ?: java.time.Instant.ofEpochSecond(epochSec).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
    return t.format(clockFormatter(app.vela.ui.Clock24.on.value))
}

/** The short clock format for the app's own 12/24-hour choice (Clock24): "HH:mm" for 24-hour; for 12-hour the locale's
 *  own short format, or "h:mm a" when the locale's is 24-hour (a device in de-DE with the app set to 12-hour). */
internal fun clockFormatter(use24: Boolean, locale: java.util.Locale = java.util.Locale.getDefault()): java.time.format.DateTimeFormatter {
    if (use24) return java.time.format.DateTimeFormatter.ofPattern("HH:mm")
    val local = java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT).withLocale(locale)
    return if (java.time.LocalTime.of(13, 0).format(local).contains("13")) java.time.format.DateTimeFormatter.ofPattern("h:mm a", locale) else local
}

/** The other options of the list that ride the same chain of lines from the same boarding stop,
 *  soonest first: Google's "Also in 49 min, 8:26 p.m." line, read off the options already fetched. */
internal fun sameChainLater(all: List<TransitItinerary>, t: TransitItinerary): List<TransitItinerary> {
    fun key(x: TransitItinerary): String? {
        val rides = x.steps.filter { it.line != null }
        if (rides.isEmpty()) return null
        return rides.joinToString(">") { it.line?.name.orEmpty() } + "@" + rides.first().boardStop?.name.orEmpty()
    }
    val k = key(t) ?: return emptyList()
    return all.filter { it !== t && key(it) == k }.sortedBy { it.departureEpochSec ?: Long.MAX_VALUE }
}

private val CLOCK_MERIDIEM = Regex("""^(.+?)[\s\u00A0\u202F]+([AP]\.?M\.?)$""", RegexOption.IGNORE_CASE)

/** Splits a localized clock ("4:35 AM", NBSP/narrow-NBSP variants included) into face + meridiem
 *  so the board can set the "AM" small under the time, reference-style. No meridiem (24 h
 *  locales) -> the whole clock is the face. */
internal fun splitClockText(clock: String?): Pair<String, String?> {
    if (clock.isNullOrBlank()) return "" to null
    val m = CLOCK_MERIDIEM.matchEntire(clock.trim())
    return if (m != null) m.groupValues[1].trim() to m.groupValues[2] else clock to null
}
