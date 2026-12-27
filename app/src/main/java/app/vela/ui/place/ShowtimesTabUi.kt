package app.vela.ui.place

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.Place
import app.vela.core.showtimes.FilmShows
import app.vela.core.showtimes.ShowDay
import app.vela.core.showtimes.ShowTime
import app.vela.core.showtimes.ShowtimesPolicy
import app.vela.core.showtimes.TheaterShowtimes
import app.vela.data.ShowtimesRepository
import app.vela.ui.VelaMenu
import app.vela.ui.dpadHighlight
import app.vela.ui.item
import app.vela.ui.icons.Sym
import app.vela.ui.map.MapUiState
import app.vela.web.GooglePagePause
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val WEBSITE_WAIT_MS = 6_000L

/**
 * The showtimes of the open movie theater: and which place they are for.
 * [bind] follows the open place; the page reads [current].
 */
internal object ShowtimesHolder {
    val current = mutableStateOf<Pair<String, TheaterShowtimes>?>(null)

    /** The open place that was asked and has no times from either source. */
    val none = mutableStateOf<String?>(null)

    /** Asks for the showtimes of each movie theater that is opened, and forgets them when it closes. */
    fun bind(scope: CoroutineScope, state: StateFlow<MapUiState>, repo: ShowtimesRepository) {
        scope.launch {
            // Asked again only when the place changes or turns out to be a theater: a second ask would be a second request.
            state.map { it.selected }.distinctUntilChanged { a, b -> a?.id == b?.id && a?.let(ShowtimesPolicy::wants) == b?.let(ShowtimesPolicy::wants) }.collectLatest { p ->
                if (current.value?.first != p?.id) current.value = null
                if (none.value != p?.id) none.value = null
                if (p == null || current.value != null || !ShowtimesPolicy.wants(p) || state.value.navigating) return@collectLatest
                // A card closed again at once asks nothing.
                delay(GooglePagePause.ASK_AFTER_MS)
                // The web sources are read only after Google has none, by when the place's details have usually brought the address.
                val found = repo.load(p) {
                    withTimeoutOrNull(WEBSITE_WAIT_MS) { state.first { it.selected?.id == p.id && !it.selected.website.isNullOrBlank() } }?.selected
                        ?: state.value.selected?.takeIf { it.id == p.id } ?: p
                }
                if (found != null) current.value = p.id to found else none.value = p.id
            }
        }
    }
}

/** The showtimes to show for [place], or null (another place's, none yet, not a theater). Pure. */
internal fun showtimesForSheet(held: Pair<String, TheaterShowtimes>?, place: Place): TheaterShowtimes? =
    held?.takeIf { it.first == place.id }?.second
        ?.takeIf { it.days.isNotEmpty() && ShowtimesPolicy.wants(place) }

/** The format's name sits right-aligned in its own column, and the times start after a gap. */
internal val SHOWTIMES_FORMAT_COLUMN = 63.dp
internal val SHOWTIMES_TEXT_INSET = 6.dp
internal val SHOWTIMES_LABEL_GAP = 22.dp

internal val SHOWTIMES_CHIP_SHAPE = RoundedCornerShape(4.dp)
internal val SHOWTIMES_CHIP_HEIGHT = 33.dp

/** How many films the Overview block shows before "More dates and showtimes". */
internal const val SHOWTIMES_OVERVIEW_FILMS = 2

/**
 * The clock the times are in ("MST"), from the cinema's own zone when it has a real name (not "GMT+9");
 * null leaves the panel's own sentence.
 */
internal fun showtimesZone(zoneId: String?, nowMs: Long): String? {
    return zoneId?.takeIf { it in java.util.TimeZone.getAvailableIDs() }?.let { id ->
        val tz = java.util.TimeZone.getTimeZone(id)
        tz.getDisplayName(tz.inDaylightTime(java.util.Date(nowMs)), java.util.TimeZone.SHORT, Locale.US)
    }?.takeIf { it.isNotBlank() && '+' !in it && '-' !in it && !it.startsWith("GMT") || it == "GMT" }
}

/**
 * What is still to come: past times are dropped, then
 * a format row, a film or a day with nothing left. Null when nothing is left. Pure; [nowSec] is an
 * absolute instant, so the cinema's own zone is already in the epoch of every time.
 */
internal fun showtimesUpcoming(model: TheaterShowtimes, nowSec: Long): TheaterShowtimes? {
    val days = model.days.mapNotNull { d ->
        val films = d.films.mapNotNull { f ->
            val formats = f.formats.mapNotNull { fm ->
                val left = fm.times.filter { !showtimeIsPast(it, false, nowSec) }
                if (left.isEmpty()) null else fm.copy(times = left)
            }
            if (formats.isEmpty()) null else f.copy(formats = formats)
        }
        if (films.isEmpty()) null else d.copy(films = films)
    }
    return if (days.isEmpty()) null else model.copy(days = days)
}

/** [showtimesForSheet] with the past times removed (the tab and the Overview block draw this). */
internal fun showtimesUpcomingForSheet(
    held: Pair<String, TheaterShowtimes>?,
    place: Place,
    nowSec: Long = showtimesLocalNowSec(app.vela.core.util.PlaceZones.zoneFor(place)),
): TheaterShowtimes? = showtimesForSheet(held, place)
    ?.copy(zone = app.vela.core.util.PlaceZones.zoneFor(place))
    ?.let { showtimesUpcoming(it, nowSec) }

/**
 * Google's showtime epochs (`data-sk`) are the cinema's wall clock written as if it were UTC (14:15 UTC
 * is "2:15 p.m." at any cinema), not real instants. So everything here is read in UTC, and "now" is the
 * cinema's wall clock now in the same scale: real seconds plus the cinema zone's offset (the phone's
 * zone only when the cinema's is unknown). Pure.
 */
internal fun showtimesLocalNowSec(zone: app.vela.core.util.PlaceZone?, nowMs: Long = System.currentTimeMillis()): Long {
    val s = Math.floorDiv(nowMs, 1000L)
    return s + (zone?.offsetSec(s) ?: (java.util.TimeZone.getDefault().getOffset(nowMs) / 1000))
}

/** The cinema's calendar day now ("today" for the day header), from [showtimesLocalNowSec]. */
internal fun showtimesLocalToday(nowLocalSec: Long): LocalDate =
    Instant.ofEpochSecond(nowLocalSec).atZone(ZoneOffset.UTC).toLocalDate()

/** One chip's clock: the epoch's wall clock read in UTC, in the device's 12/24-hour format. */
internal fun showtimeClock(epochSec: Long): String =
    showtimeLocalTime(epochSec).format(app.vela.ui.clockTimeFormatter())

internal fun showtimeLocalTime(epochSec: Long): java.time.LocalTime =
    Instant.ofEpochSecond(epochSec).atZone(ZoneOffset.UTC).toLocalTime()

/** The films the Overview block shows: the first two of the first day, in the tab's order. Pure. */
internal fun showtimesOverviewFilms(showtimes: TheaterShowtimes): List<FilmShows> =
    showtimes.days.firstOrNull()?.films.orEmpty().take(SHOWTIMES_OVERVIEW_FILMS)

internal enum class ShowtimesDayKind { TODAY, TOMORROW, OTHER }

/** The calendar day a [ShowDay] belongs to (its anchor is the day's earliest showtime). */
internal fun showtimesDayDate(day: ShowDay, zone: ZoneId = ZoneOffset.UTC): LocalDate =
    Instant.ofEpochSecond(day.date).atZone(zone).toLocalDate()

internal fun showtimesDayKind(day: ShowDay, today: LocalDate, zone: ZoneId = ZoneOffset.UTC): ShowtimesDayKind =
    when (showtimesDayDate(day, zone)) {
        today -> ShowtimesDayKind.TODAY
        today.plusDays(1) -> ShowtimesDayKind.TOMORROW
        else -> ShowtimesDayKind.OTHER
    }

/** The date text after "Today, " / "Tomorrow, " ("Nov 30"), or the whole label for a
 *  later day ("Wed, Dec 2"). */
internal fun showtimesDayShort(
    day: ShowDay,
    today: LocalDate,
    zone: ZoneId = ZoneOffset.UTC,
    locale: Locale = Locale.getDefault(),
): String = when (showtimesDayKind(day, today, zone)) {
    ShowtimesDayKind.OTHER ->
        DateTimeFormatter.ofPattern("EEE, MMM d", locale).format(showtimesDayDate(day, zone)).withoutPeriods()
    else -> DateTimeFormatter.ofPattern("MMM d", locale).format(showtimesDayDate(day, zone)).withoutPeriods()
}

/** "Nov 30" without the period some locales put after the month. */
private fun String.withoutPeriods(): String = replace(".", "")

/** True when a showtime is already past: its epoch against the cinema's wall clock now ([nowEpochSec], same
 *  scale as the epoch). The model's own `past` flag is not used: it is set against real time at parse. */
internal fun showtimeIsPast(time: ShowTime, isToday: Boolean, nowEpochSec: Long): Boolean =
    time.epochSeconds < nowEpochSec

/** Stable chip key for one row of a format's [LazyRow]: two auditoriums can share a
 *  clock (or the feed can repeat a time), so the row index disambiguates. Pure. */
internal fun showtimeChipKey(filmId: String, formatLabel: String, epochSeconds: Long, index: Int): String =
    "$filmId|$formatLabel|$epochSeconds|$index"

@Composable
internal fun ShowtimesTab(
    showtimes: TheaterShowtimes,
    dayIndex: Int,
    onDay: (Int) -> Unit,
    ink: Color,
    dim: Color,
) {
    val days = showtimes.days
    val selected = dayIndex.coerceIn(0, days.lastIndex.coerceAtLeast(0))
    val nowSec = remember { showtimesLocalNowSec(showtimes.zone) }
    val today = remember { showtimesLocalToday(nowSec) }
    var menuOpen by remember { mutableStateOf(false) }
    if (days.isEmpty()) return

    Column(Modifier.fillMaxWidth()) {
        Box {
            Row(
                Modifier
                    .dpadHighlight(RoundedCornerShape(8.dp))
                    .clickable { menuOpen = true }
                    .padding(start = SHOWTIMES_TEXT_INSET, bottom = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    showtimesHeader(days[selected], today),
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp),
                    color = ink,
                )
                Spacer(Modifier.width(52.dp))
                Canvas(Modifier.size(width = 9.dp, height = 5.dp)) {
                    val path = Path().apply {
                        moveTo(0f, 0f)
                        lineTo(size.width, 0f)
                        lineTo(size.width / 2f, size.height)
                        close()
                    }
                    drawPath(path, dim)
                }
            }
            VelaMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                days.forEachIndexed { i, d ->
                    item(showtimesHeader(d, today), if (i == selected) Sym.Check else null) {
                        menuOpen = false
                        onDay(i)
                    }
                }
            }
        }
        ShowtimesDivider(dim)
        Crossfade(targetState = selected, animationSpec = tween(150), label = "showtimesDay") { dayIx ->
            val day = days[dayIx.coerceIn(0, days.lastIndex)]
            Column(Modifier.fillMaxWidth()) {
                ShowtimesFilms(day.films, showtimesDayKind(day, today) == ShowtimesDayKind.TODAY, nowSec, ink, dim)
            }
        }
        ShowtimesSource(showtimes.source, dim)
    }
}

/** Where a movie theater has no times from either source: a row that opens its own page, as the website row does. */
@Composable
internal fun TheaterSiteShowtimes(place: Place, dim: Color) {
    if (ShowtimesHolder.none.value != place.id || !ShowtimesPolicy.appliesTo(place) || app.vela.ui.HideExternalLinks.on.value) return
    val url = ShowtimesPolicy.ownPage(place.website, place.actionUrl, place.actionLabel) ?: return
    val context = LocalContext.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 16.dp)
            .dpadHighlight(RoundedCornerShape(8.dp))
            .clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
            .padding(horizontal = SHOWTIMES_TEXT_INSET, vertical = 8.dp),
    ) {
        Text(stringResource(R.string.showtimes_theater_site), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
        Text(Uri.parse(url).host?.removePrefix("www.").orEmpty(), style = MaterialTheme.typography.bodySmall, color = dim, maxLines = 1)
    }
}

/** Who the times are from. */
@Composable
private fun ShowtimesSource(source: String?, dim: Color) {
    if (source == null) return
    Text(
        stringResource(R.string.showtimes_source, source),
        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 16.sp),
        color = dim,
        modifier = Modifier.padding(start = SHOWTIMES_TEXT_INSET, top = 10.dp),
    )
}

/**
 * The Showtimes block on Overview, between the info rows and the review
 * summary: a "Showtimes . Today, Nov 30" line, the clock the times are in, a divider, the first two
 * films laid out exactly like the tab, then a "More dates and showtimes" link.
 */
@Composable
internal fun OverviewShowtimes(
    showtimes: TheaterShowtimes,
    ink: Color,
    dim: Color,
    zoneId: String? = null,
    onOpenTab: () -> Unit,
) {
    val films = showtimesOverviewFilms(showtimes)
    val day = showtimes.days.firstOrNull() ?: return
    if (films.isEmpty()) return
    val nowSec = remember { showtimesLocalNowSec(showtimes.zone) }
    val today = remember { showtimesLocalToday(nowSec) }
    val teal = MaterialTheme.colorScheme.primary
    Column(Modifier.fillMaxWidth().padding(top = 24.dp)) {
        Text(
            stringResource(R.string.showtimes_overview_head, showtimesHeader(day, today)),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
            color = ink,
            modifier = Modifier.padding(start = SHOWTIMES_TEXT_INSET),
        )
        (showtimesZone(zoneId, System.currentTimeMillis())?.let { stringResource(R.string.showtimes_zone, it) } ?: showtimes.timeZoneNote?.takeIf { it.isNotBlank() })?.let { note ->
            Text(
                note,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = dim,
                modifier = Modifier.padding(start = SHOWTIMES_TEXT_INSET, top = 10.dp),
            )
        }
        ShowtimesSource(showtimes.source, dim)
        Spacer(Modifier.height(20.dp))
        ShowtimesDivider(dim)
        ShowtimesFilms(films, showtimesDayKind(day, today) == ShowtimesDayKind.TODAY, nowSec, ink, dim)
        Box(
            Modifier
                .fillMaxWidth()
                .dpadHighlight(RoundedCornerShape(8.dp))
                .clickable(onClick = onOpenTab)
                .padding(top = 19.dp, bottom = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                stringResource(R.string.showtimes_more_dates),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 14.sp, lineHeight = 20.sp),
                color = teal,
            )
        }
    }
}

/** The 1 dp divider between films, inset 3 dp from the sheet's padding. */
@Composable
private fun ShowtimesDivider(dim: Color) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 3.dp)
            .height(1.dp)
            .background(dim.copy(alpha = 0.3f)),
    )
}

/** One block per film (title, one row per format) with a divider after each; shared by the tab and the Overview. */
@Composable
private fun ShowtimesFilms(films: List<FilmShows>, isToday: Boolean, nowSec: Long, ink: Color, dim: Color) {
    val accent = MaterialTheme.colorScheme.primary
    val outline = dim.copy(alpha = 0.4f)
    val labelColor = dim
    val context = LocalContext.current
    val links = !app.vela.ui.HideExternalLinks.on.value
    films.forEach { film ->
        val labelled = film.formats.any { it.label.isNotBlank() }
        Text(
            film.title,
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 14.sp, lineHeight = 20.sp),
            color = ink,
            modifier = Modifier.padding(start = SHOWTIMES_TEXT_INSET, top = 14.5.dp, bottom = 25.dp),
        )
        Column(
            Modifier.fillMaxWidth().padding(start = SHOWTIMES_TEXT_INSET),
            verticalArrangement = Arrangement.spacedBy(18.5.dp),
        ) {
            film.formats.forEach { format ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (labelled) {
                        Text(
                            format.label,
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 16.sp),
                            color = labelColor,
                            textAlign = TextAlign.End,
                            maxLines = 3,
                            modifier = Modifier.width(SHOWTIMES_FORMAT_COLUMN),
                        )
                        Spacer(Modifier.width(SHOWTIMES_LABEL_GAP))
                    }
                    LazyRow(Modifier.weight(1f).showtimesRowBleed(), contentPadding = PaddingValues(end = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        items(format.times.size, key = { ti -> showtimeChipKey(film.filmId, format.label, format.times[ti].epochSeconds, ti) }) { ti ->
                            val time = format.times[ti]
                            ShowtimeChip(
                                label = showtimeClock(time.epochSeconds),
                                past = showtimeIsPast(time, isToday, nowSec),
                                accent = accent,
                                dim = dim,
                                outline = outline,
                                onClick = time.url?.takeIf { links }?.let { url ->
                                    { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
                                },
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(23.5.dp))
        ShowtimesDivider(dim)
    }
}

/** The chip row runs on to the screen edge through the sheet's 16 dp gutter (as the app's other chip rows do), so a chip scrolled
 *  past the row is never cut at an inset; the row's end padding lets the last chip rest clear of the edge. */
private fun Modifier.showtimesRowBleed(): Modifier = layout { m, c ->
    val px = 16.dp.roundToPx()
    val p = m.measure(c.copy(maxWidth = if (c.hasBoundedWidth) c.maxWidth + px else c.maxWidth))
    layout(minOf(p.width, c.maxWidth), p.height) { p.place(0, 0) }
}

/** The dropdown's big label for one day: "Today, Nov 30" / "Tomorrow, Dec 1" / "Wed, Dec 2". */
@Composable
private fun showtimesHeader(day: ShowDay, today: LocalDate): String =
    when (showtimesDayKind(day, today)) {
        ShowtimesDayKind.TODAY -> stringResource(R.string.showtimes_today, showtimesDayShort(day, today))
        ShowtimesDayKind.TOMORROW -> stringResource(R.string.showtimes_tomorrow, showtimesDayShort(day, today))
        ShowtimesDayKind.OTHER -> showtimesDayShort(day, today)
    }

@Composable
private fun ShowtimeChip(
    label: String,
    past: Boolean,
    accent: Color,
    dim: Color,
    outline: Color,
    onClick: (() -> Unit)? = null,
) {
    val tap = if (onClick == null) Modifier else Modifier.dpadHighlight(SHOWTIMES_CHIP_SHAPE).clickable { onClick() }
    Box(
        Modifier.height(SHOWTIMES_CHIP_HEIGHT).then(tap).border(1.dp, outline, SHOWTIMES_CHIP_SHAPE).padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Normal),
            color = if (past) dim else accent,
            maxLines = 1,
        )
    }
}
