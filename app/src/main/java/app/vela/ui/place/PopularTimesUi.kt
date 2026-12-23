package app.vela.ui.place

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.DayBusyness
import app.vela.core.model.HourBusyness
import app.vela.core.model.PopularTimes
import app.vela.core.util.PlaceZone
import app.vela.ui.Clock24
import app.vela.ui.VelaMenu
import app.vela.ui.dpadHighlight
import app.vela.ui.item
import app.vela.ui.icons.SymOutlined
import app.vela.ui.theme.isAppInDarkTheme
import kotlinx.coroutines.launch

/**
 * The "Popular times" card: a day menu over a chart that can also be swiped from day to day, a line
 * that says how busy the picked hour (or this one) usually is, hung over its bar by a dotted line,
 * one bar per hour, a label at every third hour, a dot per day, and how long people usually stay.
 * [LivePopular] is how busy the place is right now: its bar is drawn over the usual one and the line
 * reads "Live 4 p.m." with Google's words, from [PopularTimes.live] while that is fresh. An hour's wait
 * wording hangs behind the busy one, and a closed day says so in place of a chart.
 */
internal class LivePopular(val hour: Int, val occupancy: Int, val label: String)

private class PopularPalette(
    val card: Color, val pill: Color, val bar: Color, val selected: Color, val ghost: Color,
    val live: Color, val liveText: Color, val dotOn: Color, val dotOff: Color,
)

private fun popularPalette(dark: Boolean) = if (dark) {
    PopularPalette(
        card = Color(0xFF1A2122), pill = Color(0xFF424849), bar = Color(0xFF5B7C83), selected = Color(0xFFD3F7FF),
        ghost = Color(0xFF204349), live = Color(0xFFB8488E), liveText = Color(0xFFFF7DD2),
        dotOn = Color(0xFFABABAB), dotOff = Color(0xFF636667),
    )
} else {
    PopularPalette(
        card = Color(0xFFEFF5F6), pill = Color(0xFFDEE3E4), bar = Color(0xFF75969D), selected = Color(0xFF007B8B),
        ghost = Color(0xFFB7DAE2), live = Color(0xFFE575BB), liveText = Color(0xFFDC258D),
        dotOn = Color(0xFF5E5E5E), dotOff = Color(0xFFA6A9AA),
    )
}

/** An hour's column is at most this wide, and the bar takes [BAR_OF_SLOT] of it. */
private val SLOT_MAX = 18.5.dp
private const val BAR_OF_SLOT = 0.73f
private val BAR_AREA = 84.dp
private val BAR_MAX = 76.dp
private val HEADLINE = 36.dp
private val LABEL_BAND = 22.dp
private val CLOSED_DAY = 50.dp
private const val UP_TO = "up to "

@Composable
internal fun PopularTimesSection(pt: PopularTimes, ink: Color, dim: Color, live: LivePopular? = null, zone: PlaceZone? = null) {
    val dark = isAppInDarkTheme()
    val pal = remember(dark) { popularPalette(dark) }
    // The bars are the place's local hours, so "today" and "now" are the place's clock, not the phone's.
    val placeNow = remember(zone) { zone?.localDateTime(System.currentTimeMillis()) ?: java.time.LocalDateTime.now() }
    // Google's day runs 4 am to 3 am, so before 4 am the chart that is "today" is yesterday's (a live 1 am bar sits on it).
    val today = (if (placeNow.hour < 4) placeNow.minusDays(1) else placeNow).dayOfWeek.value // 1=Mon..7=Sun
    val currentHour = placeNow.hour
    val use24 = Clock24.on.value
    val days = remember(pt) { popularDayOrder(pt) }
    if (days.isEmpty()) return
    val axis = remember(pt) { popularAxis(pt) }
    if (axis.hours.isEmpty()) return
    val pager = rememberPagerState(initialPage = days.indexOfFirst { it.dayOfWeek == today }.coerceAtLeast(0)) { days.size }
    val scope = rememberCoroutineScope()
    // The bar that was tapped, with its day (that hour is read out above the chart).
    var picked by remember(pt) { mutableStateOf<Pair<Int, Int>?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    val page = pager.currentPage.coerceIn(0, days.size - 1)

    Column(
        Modifier.fillMaxWidth().padding(top = 12.dp, start = 4.dp, end = 4.dp)
            .clip(RoundedCornerShape(20.dp)).background(pal.card)
            .padding(top = 8.dp, bottom = 16.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(32.dp).padding(start = 16.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            PeopleGlyph(ink)
            Spacer(Modifier.width(18.dp))
            Text(stringResource(R.string.place_popular_times), fontSize = 14.sp, letterSpacing = 0.1.sp, color = ink, modifier = Modifier.weight(1f), maxLines = 1)
            Box {
                Row(
                    Modifier.height(32.dp).clip(RoundedCornerShape(8.dp)).background(pal.pill).dpadHighlight(RoundedCornerShape(8.dp))
                        .clickable { menuOpen = true }.padding(start = 12.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(dayPlural(days[page].dayOfWeek), fontSize = 14.sp, letterSpacing = 0.1.sp, fontWeight = FontWeight.Medium, color = ink, maxLines = 1)
                    Icon(SymOutlined.ArrowDropDown, contentDescription = null, tint = ink, modifier = Modifier.padding(start = 4.5.dp).size(18.dp))
                }
                VelaMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    days.forEachIndexed { i, d ->
                        item(dayPlural(d.dayOfWeek)) { menuOpen = false; scope.launch { pager.animateScrollToPage(i) } }
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Icon(SymOutlined.Info, contentDescription = stringResource(R.string.place_popular_info), tint = dim, modifier = Modifier.padding(end = 4.dp).size(16.dp))
        }
        Spacer(Modifier.height(27.dp))
        HorizontalPager(state = pager, modifier = Modifier.fillMaxWidth(), key = { days[it].dayOfWeek }) { i ->
            val day = days[i]
            val isToday = day.dayOfWeek == today
            val pickedHour = picked?.takeIf { it.first == day.dayOfWeek }?.second
            // Only hours with a bar speak: a closed hour (0) has no bar and no line, so the picked hour is always a drawn one.
            val headline = popularTimesHeadline(day.hours.filter { it.occupancy > 0 }, isToday, currentHour, pickedHour)
            PopularChartPage(
                day = day, axis = axis, isToday = isToday, pickedHour = pickedHour, headline = headline,
                live = live.takeIf { isToday }, pal = pal, ink = ink, dim = dim, use24 = use24,
                onPick = { hour -> picked = if (hour == null || hour == pickedHour) null else day.dayOfWeek to hour },
            )
        }
        Spacer(Modifier.height(20.dp))
        PageDots(count = days.size, current = page, pal = pal, modifier = Modifier.align(Alignment.CenterHorizontally))
        pt.timeSpent?.let { spend ->
            Spacer(Modifier.height(14.dp))
            val template = stringResource(R.string.place_popular_spend, "\u0000")
            val (before, after) = template.split("\u0000").let { it.first() to it.getOrElse(1) { "" } }
            // "up to 1.5 hours": only the time is emphasized, not the "up to".
            val upTo = if (spend.startsWith(UP_TO)) UP_TO else ""
            Text(
                androidx.compose.ui.text.buildAnnotatedString {
                    append(before)
                    append(upTo)
                    pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Medium))
                    append(spend.removePrefix(upTo))
                    pop()
                    append(after)
                },
                fontSize = 12.sp, letterSpacing = 0.2.sp, lineHeight = 16.sp, color = ink, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            )
        }
    }
}

/** One day's chart: headline block over [BAR_AREA] of bars, the tick labels under it. */
@Composable
private fun PopularChartPage(
    day: DayBusyness, axis: PopularAxis, isToday: Boolean, pickedHour: Int?, headline: PopularTimesLine?, live: LivePopular?,
    pal: PopularPalette, ink: Color, dim: Color, use24: Boolean, onPick: (Int?) -> Unit,
) {
    val byHour = remember(day) { day.hours.filter { it.occupancy > 0 }.associate { it.hour to it.occupancy } }
    if (byHour.isEmpty() && !(isToday && live != null)) {
        ClosedDayPage(day.dayOfWeek, ink)
        return
    }
    val n = axis.hours.size
    val measurer = rememberTextMeasurer()
    // The hour labels are Medium, 11 sp with 0.2 sp tracking.
    val labelStyle = TextStyle(fontFamily = app.vela.ui.AppFont.family.value, fontWeight = FontWeight.Medium, fontSize = 11.sp, letterSpacing = 0.2.sp, color = ink)
    // The bar that carries the highlight: the tapped one, else the live hour, else this hour on today's chart.
    val markedHour = pickedHour ?: if (isToday) (live?.hour ?: headline?.hour) else null
    val liveHeadline = live != null && pickedHour == null && isToday
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        val density = LocalDensity.current
        val contentPx = with(density) { maxWidth.toPx() }
        val slotPx = minOf(with(density) { SLOT_MAX.toPx() }, contentPx / n)
        val leftPx = (contentPx - slotPx * n) / 2f
        val markedIdx = axis.hours.indexOf(markedHour ?: -1)
        Column {
            Layout(
                content = {
                    if (headline != null || liveHeadline) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            if (liveHeadline && live != null) {
                                Text(stringResource(R.string.place_popular_live, hourWords(live.hour, use24)), fontSize = 12.sp, letterSpacing = 0.2.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium, color = pal.liveText)
                                Text(withWait(live.label, day.hours.firstOrNull { it.hour == live.hour }?.wait), fontSize = 12.sp, letterSpacing = 0.2.sp, lineHeight = 15.sp, color = ink)
                            } else if (headline != null) {
                                if (headline.picked) Text(hourWords(headline.hour, use24), fontSize = 12.sp, letterSpacing = 0.2.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium, color = ink)
                                Text(withWait(stringResource(typicalBusyRes(headline.busy)), headline.wait), fontSize = 12.sp, letterSpacing = 0.2.sp, lineHeight = 15.sp, color = ink)
                            }
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().height(HEADLINE),
            ) { measurables, c ->
                val p = measurables.firstOrNull()?.measure(c.copy(minWidth = 0, minHeight = 0))
                layout(c.maxWidth, c.maxHeight) {
                    if (p != null) {
                        val center = leftPx + slotPx * (markedIdx.coerceAtLeast(0) + 0.5f)
                        val x = (center - p.width / 2f).coerceIn(0f, (c.maxWidth - p.width).toFloat().coerceAtLeast(0f))
                        // A single line (an unpicked hour) hangs at the bottom of the block, over the dotted line.
                        p.place(x.toInt(), (c.maxHeight - p.height - with(density) { 3.dp.roundToPx() }).coerceAtLeast(0))
                    }
                }
            }
            Canvas(
                Modifier.fillMaxWidth().height(BAR_AREA + LABEL_BAND)
                    // The key path for the tap: LEFT/RIGHT walk the hours that have a bar, OK or the same bar again clears it.
                    .dpadHighlight(RoundedCornerShape(8.dp))
                    .onKeyEvent { ev ->
                        val hours = axis.hours.filter { it in byHour }
                        val at = hours.indexOf(markedHour ?: -1)
                        val next = when {
                            ev.type != KeyEventType.KeyDown || hours.isEmpty() -> null
                            ev.key == Key.DirectionRight -> hours.getOrNull(at + 1) ?: hours.first().takeIf { at < 0 }
                            ev.key == Key.DirectionLeft -> hours.getOrNull(at - 1) ?: hours.last().takeIf { at < 0 }
                            else -> null
                        }
                        if (next != null) { onPick(next); true } else if (ev.type == KeyEventType.KeyDown && (ev.key == Key.Enter || ev.key == Key.DirectionCenter) && pickedHour != null) { onPick(null); true } else false
                    }
                    .focusable()
                    .pointerInput(axis, byHour, pickedHour, leftPx, slotPx) {
                    detectTapGestures { at ->
                        val idx = ((at.x - leftPx) / slotPx).toInt()
                        val hour = axis.hours.getOrNull(idx)?.takeIf { it in byHour }
                        if (hour != null) onPick(hour)
                    }
                },
            ) {
                val barsBottom = BAR_AREA.toPx()
                val barW = slotPx * BAR_OF_SLOT
                val minH = 4.dp.toPx() // an hour with almost nobody is a short dash
                val corner = CornerRadius(barW / 2f)
                axis.hours.forEachIndexed { i, hr ->
                    val occ = byHour[hr] ?: return@forEachIndexed
                    val h = (occ / 100f * BAR_MAX.toPx()).coerceAtLeast(minH).coerceAtMost(barsBottom)
                    val x = leftPx + i * slotPx + (slotPx - barW) / 2f
                    val isLive = live != null && hr == live.hour && pickedHour != hr
                    val color = when {
                        hr == markedHour && !isLive -> pal.selected
                        isLive -> pal.ghost
                        else -> pal.bar
                    }
                    drawRoundRect(color, Offset(x, barsBottom - h), Size(barW, h), corner)
                    if (isLive && live != null) {
                        val lh = (live.occupancy.coerceIn(0, 100) / 100f * BAR_MAX.toPx()).coerceAtLeast(minH)
                        drawRoundRect(pal.live, Offset(x, barsBottom - lh), Size(barW, lh), corner)
                    }
                }
                // Dotted line from the top of the bar area down to the marked bar.
                if (markedIdx >= 0) {
                    val hr = axis.hours[markedIdx]
                    val occ = byHour[hr] ?: 0
                    val topOfBar = barsBottom - (occ / 100f * BAR_MAX.toPx()).coerceAtLeast(minH).coerceAtMost(barsBottom)
                    val cx = leftPx + (markedIdx + 0.5f) * slotPx
                    if (topOfBar > 4.dp.toPx() && occ > 0) {
                        drawLine(
                            dim, Offset(cx, 0f), Offset(cx, topOfBar - 2.dp.toPx()), strokeWidth = 1.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(1.dp.toPx(), 1.5.dp.toPx())),
                        )
                    }
                }
                // A tick at every third hour (at the slot's left edge, i.e. the hour's start), labeled under it; none on the
                // two ends of the axis.
                for (i in 1 until n) {
                    val hr = ((axis.hours[0] + i) % 24)
                    if (hr % 3 != 0) continue
                    val x = leftPx + i * slotPx
                    drawLine(ink, Offset(x, barsBottom + 1.dp.toPx()), Offset(x, barsBottom + 4.dp.toPx()), strokeWidth = 1.dp.toPx())
                    val text = axisLabel(hr, use24)
                    val m = measurer.measure(text, labelStyle)
                    val tx = (x - m.size.width / 2f).coerceIn(0f, (size.width - m.size.width).coerceAtLeast(0f))
                    drawText(m, topLeft = Offset(tx, barsBottom + 5.1.dp.toPx()))
                }
            }
        }
    }
}

/** A day with no hours: two centered lines and no axis. */
@Composable
private fun ClosedDayPage(dow: Int, ink: Color) {
    Column(Modifier.fillMaxWidth().height(CLOSED_DAY).padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.place_popular_closed_day, dayPlural(dow)), fontSize = 14.sp, letterSpacing = 0.1.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, color = ink)
        Text(stringResource(R.string.place_popular_pick_day), fontSize = 14.sp, letterSpacing = 0.1.sp, lineHeight = 17.sp, color = ink)
    }
}

/** The page indicator: a 6 dp dot per day, the current one stretched to a 20 dp pill. */
@Composable
private fun PageDots(count: Int, current: Int, pal: PopularPalette, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { i ->
            val w by animateDpAsState(if (i == current) 20.dp else 6.dp, animationSpec = tween(200), label = "popularDot")
            Box(Modifier.width(w).height(6.dp).clip(RoundedCornerShape(3.dp)).background(if (i == current) pal.dotOn else pal.dotOff))
        }
    }
}

/** The two-person glyph in the card header: 18 dp, 20 dp in from the card's edge, in the 24 dp the row keeps for it. */
@Composable
private fun PeopleGlyph(tint: Color) {
    Icon(SymOutlined.Group, contentDescription = null, tint = tint, modifier = Modifier.padding(start = 4.dp, end = 2.dp).size(18.dp))
}

/** The chart's pages: Sunday first, then Monday..Saturday, for the days the data has. */
internal fun popularDayOrder(pt: PopularTimes): List<DayBusyness> {
    val byDow = pt.days.associateBy { it.dayOfWeek }
    return listOf(7, 1, 2, 3, 4, 5, 6).mapNotNull { byDow[it] }
}

/** "Saturdays" (English: the day's name plus an s); other languages show the plain day name. */
private fun dayPlural(dow: Int): String {
    val locale = java.util.Locale.getDefault()
    val name = java.time.DayOfWeek.of(dow).getDisplayName(java.time.format.TextStyle.FULL, locale)
    return if (locale.language == "en") name + "s" else name
}

/** The hours the chart's x-axis spans, in time order: [hours] are the slots (one hour each). */
internal class PopularAxis(val hours: List<Int>)

/**
 * Every hour the data has is drawn, open or not, centered in the card (a cafe busy 7 a.m. to 5 p.m. still
 * shows 6 a.m. to 11 p.m.): the hour order of the longest day.
 */
internal fun popularAxis(pt: PopularTimes): PopularAxis =
    PopularAxis(pt.days.maxByOrNull { it.hours.size }?.hours?.map { it.hour }.orEmpty())

/** "3 p.m." (English) / "3 PM" (US English) / "15:00": the tapped hour as the headline's first line. */
internal fun hourWords(hour: Int, use24: Boolean, locale: java.util.Locale = java.util.Locale.getDefault()): String {
    val h = hour.coerceIn(0, 23)
    if (use24) return java.time.LocalTime.of(h, 0).format(java.time.format.DateTimeFormatter.ofPattern("HH:mm", locale))
    // A phone set to US English reads "9 AM", other English "9 a.m.".
    if (locale.language == "en") return "${if (h % 12 == 0) 12 else h % 12} ${if (locale.country == "US") (if (h < 12) "AM" else "PM") else if (h < 12) "a.m." else "p.m."}"
    return java.time.LocalTime.of(h, 0).format(java.time.format.DateTimeFormatter.ofPattern("h a", locale))
}

/** "9a" or "9am" / "12p" or "12pm" / "15": an axis tick label. */
internal fun axisLabel(hour: Int, use24: Boolean, locale: java.util.Locale = java.util.Locale.getDefault()): String {
    val h = hour.coerceIn(0, 23)
    // US English: "9a", "12p"; other English "9am".
    return if (use24) "$h" else "${if (h % 12 == 0) 12 else h % 12}${if (h < 12) "a" else "p"}${if (locale.country == "US") "" else "m"}"
}

/** How busy an hour usually is, in Google's own four steps. */
internal enum class TypicalBusy { NOT_BUSY, NOT_TOO_BUSY, A_LITTLE_BUSY, AS_BUSY_AS_IT_GETS }

/** The tier of a typical occupancy (0..100, the week's busiest hour = 100). */
internal fun typicalBusy(occupancy: Int): TypicalBusy = when {
    occupancy < 25 -> TypicalBusy.NOT_BUSY
    occupancy < 52 -> TypicalBusy.NOT_TOO_BUSY
    occupancy < 82 -> TypicalBusy.A_LITTLE_BUSY
    else -> TypicalBusy.AS_BUSY_AS_IT_GETS
}

private fun typicalBusyRes(b: TypicalBusy): Int = when (b) {
    TypicalBusy.NOT_BUSY -> R.string.place_busy_typical_not
    TypicalBusy.NOT_TOO_BUSY -> R.string.place_busy_typical_not_too
    TypicalBusy.A_LITTLE_BUSY -> R.string.place_busy_typical_little
    TypicalBusy.AS_BUSY_AS_IT_GETS -> R.string.place_busy_typical_max
}

/** The line above the popular-times chart: the hour it speaks of, its typical tier, whether that bar was [picked]
 *  (then the hour is named), and the hour's [wait] wording. */
internal class PopularTimesLine(val hour: Int, val busy: TypicalBusy, val picked: Boolean, val wait: String? = null)

/** The busy wording with the wait wording behind a middle dot, where the page carries one. */
internal fun withWait(words: String, wait: String?): String = if (wait.isNullOrBlank()) words else "$words \u00b7 $wait"

/** A tapped hour's line, else (today's chart only) the current hour's; null when neither has a bar. */
internal fun popularTimesHeadline(hours: List<HourBusyness>, isToday: Boolean, currentHour: Int, pickedHour: Int?): PopularTimesLine? {
    val picked = pickedHour?.let { p -> hours.firstOrNull { it.hour == p } }
    if (picked != null) return PopularTimesLine(picked.hour, typicalBusy(picked.occupancy), true, picked.wait)
    val now = if (isToday) hours.firstOrNull { it.hour == currentHour } else null
    return now?.let { PopularTimesLine(it.hour, typicalBusy(it.occupancy), false, it.wait) }
}
