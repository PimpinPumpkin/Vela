package app.vela.ui.timeline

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.SavedPlace
import app.vela.core.timeline.StoredTrip
import app.vela.core.timeline.StoredVisit
import app.vela.core.timeline.TimelineDb
import app.vela.core.timeline.TimelineMatch
import app.vela.core.timeline.TimelineSegment
import app.vela.core.timeline.TimelineStore
import app.vela.ui.SheetPalette
import app.vela.ui.VelaMenu
import app.vela.ui.dpadHighlight
import app.vela.ui.formatDistance
import app.vela.ui.icons.Sym
import app.vela.ui.item
import app.vela.ui.theme.isAppInDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The offline Insights tab: one month at a time with
 * a month stepper, distance and time per travel mode with a six-month bar
 * chart per mode, then visit time per bucket with its place count and
 * bar chart. There is no month totals row (the
 * month math still tracks visits, places, active days, longest trip and best
 * streak for the charts). Every total reads effective times (corrections
 * win), skips deleted rows, and is computed on the phone from timeline.db
 * rows plus the day CSVs; nothing is fetched. This file imports nothing from
 * net/, web/ or geocoder clients; keep it that way.
 */

/** Distance, time and trip count for one mode in one month. */
data class ModeMonth(val distanceM: Double, val durationMs: Long, val trips: Int)

/** Visit time, visit count and distinct places for one bucket in one month. */
data class CategoryMonth(val durationMs: Long, val visits: Int, val places: Int)

/** Everything the Insights tab shows for one month. */
data class MonthSummary(
    val month: YearMonth,
    val modes: Map<TimelineSegment.Mode, ModeMonth>,
    val categories: Map<TimelineMatch.PlaceCategory, CategoryMonth>,
    val visits: Int,
    val places: Int,
    val longestTripM: Double,
    val longestTripMode: TimelineSegment.Mode?,
    val activeDays: Int,
    val bestStreak: Int,
)

/** One month per chart bar: the six calendar months ending at [end]. */
fun chartMonths(end: YearMonth, count: Int = 6): List<YearMonth> =
    (count - 1 downTo 0).map { end.minusMonths(it.toLong()) }

fun monthOf(ms: Long, zone: ZoneId): YearMonth =
    YearMonth.from(Instant.ofEpochMilli(ms).atZone(zone).toLocalDate())

/** Longest run of consecutive days in [days], 0 when empty. */
fun longestStreak(days: Set<LocalDate>): Int {
    if (days.isEmpty()) return 0
    var best = 1
    var run = 1
    val sorted = days.sorted()
    for (i in 1 until sorted.size) {
        if (sorted[i] == sorted[i - 1].plusDays(1)) {
            run++
            if (run > best) best = run
        } else if (sorted[i] != sorted[i - 1]) run = 1
    }
    return best
}

private fun placeKey(v: StoredVisit): String =
    v.placeRef ?: v.effectiveLabel() ?: v.id

/**
 * Totals for [month] over the given rows. Callers pass visible rows only
 * (deleted already filtered out by [TimelineDb.day]); times are the
 * effective ones so corrections apply. A visit or trip belongs to the month
 * of its effective start.
 */
fun summarizeMonth(
    month: YearMonth,
    visits: List<StoredVisit>,
    trips: List<StoredTrip>,
    categories: Map<String, String?> = emptyMap(),
    zone: ZoneId = ZoneId.systemDefault(),
): MonthSummary {
    val mv = visits.filter { monthOf(it.effectiveStartMs(), zone) == month }
    val mt = trips.filter { monthOf(it.effectiveStartMs(), zone) == month }
    val modes = mt.groupBy { it.effectiveMode() }.mapValues { (_, ts) ->
        ModeMonth(
            distanceM = ts.sumOf { it.distanceM },
            durationMs = ts.sumOf { (it.effectiveEndMs() - it.effectiveStartMs()).coerceAtLeast(0) },
            trips = ts.size,
        )
    }
    val cats = mv.groupBy { TimelineMatch.categoryOf(it.placeRef?.let { ref -> categories[ref] }, it.effectiveLabel()) }
        .mapValues { (_, vs) ->
            CategoryMonth(
                durationMs = vs.sumOf { (it.effectiveEndMs() - it.effectiveStartMs()).coerceAtLeast(0) },
                visits = vs.size,
                places = vs.map { placeKey(it) }.toSet().size,
            )
        }
    val longest = mt.maxByOrNull { it.distanceM }
    val days = (mv.map { Instant.ofEpochMilli(it.effectiveStartMs()).atZone(zone).toLocalDate() } +
        mt.map { Instant.ofEpochMilli(it.effectiveStartMs()).atZone(zone).toLocalDate() })
        .filter { YearMonth.from(it) == month }.toSet()
    return MonthSummary(
        month = month,
        modes = modes,
        categories = cats,
        visits = mv.size,
        places = mv.map { placeKey(it) }.toSet().size,
        longestTripM = longest?.distanceM ?: 0.0,
        longestTripMode = longest?.effectiveMode(),
        activeDays = days.size,
        bestStreak = longestStreak(days),
    )
}

/** The selected month plus one summary per chart bar, oldest first. */
data class InsightsData(val month: YearMonth, val series: List<MonthSummary>) {
    val selected: MonthSummary get() = series.last()
}

/** Names one visit from places already on the phone, in memory only. */
private fun namedCopy(
    v: StoredVisit,
    saved: List<SavedPlace>,
    recents: List<SavedPlace>,
    packsNear: ((LatLng, Double) -> List<Place>)?,
    counts: Map<String, Int>,
): StoredVisit {
    if (v.effectiveLabel() != null) return v
    val at = LatLng(v.lat, v.lng)
    val dwell = (v.endMs - v.startMs).coerceAtLeast(0)
    val packs = packsNear?.invoke(at, TimelineMatch.matchRadius(TimelineMatch.PACK_RADIUS_M, dwell, Double.NaN)).orEmpty()
    val m = TimelineMatch.match(
        at, dwell,
        Double.NaN, saved = saved, recents = recents, packs = packs, visitCounts = counts,
    ) ?: return v
    return v.copy(placeRef = v.placeRef ?: m.placeRef, label = v.label ?: m.label)
}

@Composable
fun InsightsTab(
    store: TimelineStore,
    db: TimelineDb,
    saved: List<SavedPlace>,
    visitCounts: Map<String, Int>,
    recents: List<SavedPlace> = emptyList(),
    packsNear: ((LatLng, Double) -> List<Place>)? = null,
    categories: Map<String, String?> = emptyMap(),
    refreshTick: Int = 0,
    onSeePlaces: () -> Unit,
) {
    var month by remember { mutableStateOf(YearMonth.now()) }
    val zone = remember { ZoneId.systemDefault() }
    val data by produceState<InsightsData?>(null, month, refreshTick) {
        value = withContext(Dispatchers.IO) {
            val charts = chartMonths(month)
            val first = charts.first().atDay(1)
            val last = month.atEndOfMonth()
            val visits = ArrayList<StoredVisit>()
            val trips = ArrayList<StoredTrip>()
            for (d in store.days()) {
                if (d.isBefore(first) || d.isAfter(last)) continue
                val synced = runCatching { db.syncDay(store, d) }.getOrNull() ?: continue
                visits += synced.visits.map { namedCopy(it, saved, recents, packsNear, visitCounts) }
                trips += synced.trips
            }
            InsightsData(month, charts.map { m -> summarizeMonth(m, visits, trips, categories, zone) })
        }
    }
    val months = remember(month) { chartMonths(month) }
    val selected = data?.selected
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { month = month.minusMonths(1) }, modifier = Modifier.dpadHighlight(CircleShape)) {
                Icon(Sym.ChevronLeft, contentDescription = stringResource(R.string.timeline_earlier_month), tint = timelineInk())
            }
            var monthMenu by remember { mutableStateOf(false) }
            val monthFmt = remember { DateTimeFormatter.ofPattern("MMMM yyyy") }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Row(
                    Modifier.dpadHighlight(RoundedCornerShape(8.dp)).clickable { monthMenu = true }.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(monthFmt.format(month), style = MaterialTheme.typography.titleMedium, color = timelineInk())
                    Icon(Sym.ArrowDropDown, contentDescription = null, tint = timelineInk(), modifier = Modifier.size(24.dp))
                }
                VelaMenu(expanded = monthMenu, onDismissRequest = { monthMenu = false }) {
                    val nowMonth = YearMonth.now()
                    // The last twelve months, plus the one on show when it is older than that.
                    (0..11).map { nowMonth.minusMonths(it.toLong()) }.let { if (month in it) it else it + month }.forEach { m ->
                        item(monthFmt.format(m), if (m == month) Sym.Check else null) { monthMenu = false; month = m }
                    }
                }
            }
            IconButton(
                onClick = { month = month.plusMonths(1) },
                enabled = month < YearMonth.now(),
                modifier = Modifier.dpadHighlight(CircleShape),
            ) {
                Icon(Sym.ChevronRight, contentDescription = stringResource(R.string.timeline_later_month), tint = if (month < YearMonth.now()) timelineInk() else timelineDim().copy(alpha = 0.4f))
            }
        }
        if (data == null) {
            Text(
                stringResource(R.string.timeline_insights_empty),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp),
            )
            return@Column
        }
        val s = selected!!
        if (s.visits == 0 && s.modes.isEmpty()) {
            Text(
                stringResource(R.string.timeline_insights_empty),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp),
            )
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            val order = listOf(
                TimelineSegment.Mode.WALKING, TimelineSegment.Mode.CYCLING,
                TimelineSegment.Mode.DRIVING, TimelineSegment.Mode.TRANSIT,
            ) + (if (s.modes.keys.any { it == TimelineSegment.Mode.MOVING }) listOf(TimelineSegment.Mode.MOVING) else emptyList())
            if (order.any { s.modes[it] != null }) item(key = "travel") {
                Text(
                    stringResource(R.string.timeline_insights_travel), style = MaterialTheme.typography.titleLarge, color = timelineInk(),
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                )
            }
            for (m in order) {
                val t = s.modes[m] ?: continue
                val series = data!!.series.map { it.modes[m]?.distanceM ?: 0.0 }
                item(key = "mode:" + m.name) {
                    InsightSection(
                        chip = modeChip(m), title = formatDistance(t.distanceM), sub = fmtDuration(t.durationMs),
                        values = series, light = MODE_LIGHT, dark = MODE_DARK, months = months, link = null,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
            item(key = "visits") {
                Text(
                    stringResource(R.string.timeline_visits),
                    style = MaterialTheme.typography.titleLarge, color = timelineInk(),
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                )
            }
            val cats = listOf(
                TimelineMatch.PlaceCategory.SHOPPING, TimelineMatch.PlaceCategory.FOOD_DRINK,
                TimelineMatch.PlaceCategory.HOTELS, TimelineMatch.PlaceCategory.CULTURE,
                TimelineMatch.PlaceCategory.ATTRACTIONS, TimelineMatch.PlaceCategory.SPORTS,
                TimelineMatch.PlaceCategory.OTHER,
            )
            for (c in cats) {
                val t = s.categories[c] ?: continue
                val series = data!!.series.map { it.categories[c]?.durationMs?.toDouble() ?: 0.0 }
                val cc = categoryBars(c)
                item(key = "cat:" + c.name) {
                    InsightSection(
                        chip = categoryChip(c), title = fmtDuration(t.durationMs), sub = null,
                        values = series, light = cc.first, dark = cc.second, months = months,
                        link = pluralStringResource(R.plurals.timeline_see_places, t.places, t.places),
                        onLink = onSeePlaces,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

private data class Chip(val icon: ImageVector, val label: String, val fill: Color, val darkFill: Color)

@Composable
private fun modeChip(m: TimelineSegment.Mode): Chip {
    val label = stringResource(
        when (m) {
            TimelineSegment.Mode.WALKING -> R.string.timeline_walking
            TimelineSegment.Mode.CYCLING -> R.string.timeline_cycling
            TimelineSegment.Mode.DRIVING -> R.string.timeline_driving
            TimelineSegment.Mode.TRANSIT -> R.string.timeline_transit
            TimelineSegment.Mode.MOVING -> R.string.timeline_moving
        },
    )
    val icon = when (m) {
        TimelineSegment.Mode.WALKING -> Sym.DirectionsWalk
        TimelineSegment.Mode.CYCLING -> Sym.DirectionsBike
        TimelineSegment.Mode.DRIVING -> Sym.DirectionsCar
        TimelineSegment.Mode.TRANSIT -> Sym.DirectionsBus
        TimelineSegment.Mode.MOVING -> Sym.Timeline
    }
    return Chip(icon, label, MODE_LIGHT, SheetPalette.RowDark)
}

@Composable
private fun categoryChip(c: TimelineMatch.PlaceCategory): Chip {
    val label = stringResource(
        when (c) {
            TimelineMatch.PlaceCategory.SHOPPING -> R.string.timeline_category_shopping
            TimelineMatch.PlaceCategory.FOOD_DRINK -> R.string.timeline_category_food
            TimelineMatch.PlaceCategory.HOTELS -> R.string.timeline_category_hotels
            TimelineMatch.PlaceCategory.CULTURE -> R.string.timeline_category_culture
            TimelineMatch.PlaceCategory.ATTRACTIONS -> R.string.timeline_category_attractions
            TimelineMatch.PlaceCategory.SPORTS -> R.string.timeline_category_sports
            TimelineMatch.PlaceCategory.OTHER -> R.string.timeline_category_other
        },
    )
    val icon = when (c) {
        TimelineMatch.PlaceCategory.SHOPPING -> Sym.ShoppingCart
        TimelineMatch.PlaceCategory.FOOD_DRINK -> Sym.Restaurant
        TimelineMatch.PlaceCategory.HOTELS -> Sym.Hotel
        TimelineMatch.PlaceCategory.CULTURE -> Sym.AccountBalance
        TimelineMatch.PlaceCategory.ATTRACTIONS -> Sym.Attractions
        TimelineMatch.PlaceCategory.SPORTS -> Sym.SportsScore
        TimelineMatch.PlaceCategory.OTHER -> Sym.Category
    }
    return Chip(icon, label, categoryBars(c).first, categoryBars(c).second.copy(alpha = 0.3f))
}

/** One Insights row: chip plus totals on the left, six-month bars on the right. */
@Composable
private fun InsightSection(
    chip: Chip,
    title: String,
    sub: String?,
    values: List<Double>,
    light: Color,
    dark: Color,
    months: List<YearMonth>,
    link: String?,
    onLink: (() -> Unit)? = null,
) {
    val darkTheme = isAppInDarkTheme()
    val ink = timelineInk()
    // Dark theme: the chip is a tinted dark box and the bars are the saturated color, past months faded.
    val selected = if (darkTheme) (if (light == MODE_LIGHT) Color(0xFF58B9CA) else dark) else dark
    val past = if (darkTheme) selected.copy(alpha = 0.3f) else light
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Surface(color = if (darkTheme) chip.darkFill else chip.fill, shape = RoundedCornerShape(8.dp)) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    val chipInk = if (darkTheme) ink else Color(0xFF1F1F1F)
                    Icon(chip.icon, null, tint = chipInk, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(chip.label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = chipInk)
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = ink)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = timelineDim())
            if (link != null) {
                Text(
                    link, style = MaterialTheme.typography.bodyMedium, color = timelineTeal(),
                    modifier = Modifier.dpadHighlight(RoundedCornerShape(8.dp)).let { if (onLink != null) it.clickable(onClick = onLink) else it }
                        .padding(vertical = 4.dp),
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        MonthBars(values, past, selected, months)
    }
}

@Composable
private fun MonthBars(values: List<Double>, light: Color, dark: Color, months: List<YearMonth>) {
    val max = (values.maxOrNull() ?: 0.0).coerceAtLeast(1.0)
    val fmt = remember { DateTimeFormatter.ofPattern("MMM") }
    Column(horizontalAlignment = Alignment.End) {
        Row(Modifier.width(140.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(fmt.format(months.first()), style = MaterialTheme.typography.labelSmall, color = timelineDim())
            Text(fmt.format(months.last()), style = MaterialTheme.typography.labelSmall, color = timelineDim())
        }
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier.width(140.dp).height(48.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            verticalAlignment = Alignment.Bottom,
        ) {
            values.forEachIndexed { i, v ->
                val frac = (v / max).toFloat().coerceIn(0f, 1f)
                Box(
                    Modifier.width(16.dp).height((6 + frac * 42).dp)
                        .background(if (i == values.size - 1) dark else light, RoundedCornerShape(2.dp)),
                )
            }
        }
    }
}

private fun fmtDuration(ms: Long): String {
    val m = (ms / 60_000L).coerceAtLeast(1)
    return if (m < 60) "$m min" else if (m % 60 == 0L) "${m / 60} hr" else "${m / 60} hr ${m % 60} min"
}

/** Measured pale teal bar fill shared by the travel-mode charts. */
private val MODE_LIGHT = Color(0xFFCCE5E9)

/** Measured dark teal for the selected month bar. */
private val MODE_DARK = Color(0xFF007687)

/**
 * Measured bar fills per bucket (light past months, saturated selected
 * month); other buckets reuse their Places card hue.
 */
private fun categoryBars(c: TimelineMatch.PlaceCategory): Pair<Color, Color> = when (c) {
    TimelineMatch.PlaceCategory.SHOPPING -> Color(0xFFCEEAFF) to Color(0xFF0296FF)
    TimelineMatch.PlaceCategory.FOOD_DRINK -> Color(0xFFFFE4D1) to Color(0xFFFB7B18)
    TimelineMatch.PlaceCategory.HOTELS -> Color(0xFFB2DFDB) to Color(0xFF009688)
    TimelineMatch.PlaceCategory.CULTURE -> Color(0xFFF0DFFF) to Color(0xFFAF5CF4)
    TimelineMatch.PlaceCategory.ATTRACTIONS -> Color(0xFFF8BBD0) to Color(0xFFD81B60)
    TimelineMatch.PlaceCategory.SPORTS -> Color(0xFFC8E6C9) to Color(0xFF34A853)
    TimelineMatch.PlaceCategory.OTHER -> Color(0xFFE0E0E0) to Color(0xFF9AA0A6)
}
