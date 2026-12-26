package app.vela.ui.timeline

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.timeline.TimelineAge
import app.vela.core.timeline.TimelineCamera
import app.vela.core.timeline.TimelineMatch
import app.vela.core.timeline.TripGroup
import app.vela.ui.SheetPalette
import app.vela.ui.VelaMenu
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.item
import app.vela.ui.theme.isAppInDarkTheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * The offline timeline tabs beyond the day view: Trips (stretches of days away from home as
 * region cards), Places (visit clusters in category cards with place counts, each
 * card opening the category list; the World map is a button on this tab), Cities (clusters by
 * locality in two-column cards with a place-count badge and an age line). Layout follows Google
 * Maps; where Google shows a photo Vela draws a map tile of the visited spots, since
 * the phone holds no photos of these places. Everything reads visit clusters computed on the phone
 * from timeline.db visits plus TimelineMatch names; no network.
 */

/** How the Places and Cities cards are ordered ("Sort by"). */
private enum class CardSort(val label: Int) {
    MOST(R.string.timeline_sort_most), RECENT(R.string.timeline_sort_recent), NAME(R.string.timeline_sort_name)
}

/** "Davis, CA 95616" reads "Davis" on a card, as Google names a city. */
private fun cityName(locality: String): String = locality.substringBefore(',').trim().ifEmpty { locality }

@Composable
fun TripsTab(
    trips: List<TripGroup>,
    localityOf: (LatLng) -> String? = { null },
    onOpenPlace: (LatLng, String) -> Unit,
) {
    if (trips.isEmpty()) {
        EmptyNote(R.string.timeline_trips_empty)
        return
    }
    val days = trips.sumOf { it.days }
    val fmt = remember { DateTimeFormatter.ofPattern("MMMM d, yyyy") }
    // A first tap on a card frames the whole trip on the map above (the list scrolls up to it); a tap on the framed card opens its place.
    var picked by remember(trips) { mutableStateOf<String?>(null) }
    var pickTick by remember { mutableStateOf(0) }
    val listState = rememberLazyListState()
    LaunchedEffect(pickTick) { if (pickTick > 0) listState.animateScrollToItem(0) }
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        item(key = "trips-map") {
            TimelineMap(
                pins = remember(trips) { trips.mapIndexed { i, t -> TimelinePin("trip-$i", t.anchor, false) } },
                lines = emptyList(), focusId = null, dayKey = tripsDayKey(trips),
                modifier = Modifier.fillMaxWidth().height(240.dp),
                focusTick = pickTick, focusPoints = picked?.let { k -> trips.firstOrNull { tripKey(it) == k }?.let { it.points.ifEmpty { listOf(it.anchor) } } },
            )
        }
        item(key = "trips-stats") {
            Row(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
                TripStat(trips.size, pluralStringResource(R.plurals.timeline_trips_label, trips.size), Modifier.weight(1f))
                TripStat(days, pluralStringResource(R.plurals.timeline_days_label, days), Modifier.weight(1f))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(horizontal = 16.dp))
        }
        items(trips, key = { tripKey(it) }) { t ->
            val name = localityOf(t.anchor)?.let(::cityName) ?: stringResource(R.string.timeline_trip_unnamed)
            val framed = picked == tripKey(t)
            Box(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(168.dp)
                    .clip(RoundedCornerShape(16.dp)).dpadHighlight(RoundedCornerShape(16.dp))
                    .then(if (framed) Modifier.border(BorderStroke(3.dp, Color(0xFF1A73E8)), RoundedCornerShape(16.dp)) else Modifier)
                    .clickable { if (framed) onOpenPlace(t.anchor, name) else { picked = tripKey(t); pickTick++ } },
            ) {
                PointTile(t.points, Modifier.fillMaxSize(), seed = t.firstDay.dayOfYear)
                Scrim(Modifier.fillMaxSize())
                Column(Modifier.align(Alignment.BottomStart).padding(16.dp)) {
                    Text(name, style = MaterialTheme.typography.headlineMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(fmt.format(t.firstDay), style = MaterialTheme.typography.bodyLarge, color = Color.White)
                }
            }
        }
        item(key = "trips-end") { Spacer(Modifier.height(24.dp)) }
    }
}

private fun tripKey(t: TripGroup): String = t.firstDay.toString() + t.anchor.lat + "," + t.anchor.lng

/** Changes when the trips' geometry does, so the map refits after edits that keep the count. */
private fun tripsDayKey(trips: List<TripGroup>): String =
    "trips-" + trips.size + "-" + trips.sumOf { it.points.size } + "-" +
        trips.firstOrNull()?.lastDay + "-" + trips.lastOrNull()?.lastDay + "-" +
        TimelineCamera.geometryKey(trips.flatMap { it.points } + trips.map { it.anchor })

@Composable
private fun TripStat(n: Int, label: String, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(n.toString(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = timelineInk())
        Text(label, style = MaterialTheme.typography.bodyMedium, color = timelineDim())
    }
}

@Composable
fun PlacesTab(
    clusters: List<TimelineMatch.VisitCluster>,
    categories: Map<String, String?> = emptyMap(),
    onOpenPlace: (LatLng, String) -> Unit,
) {
    val groups = remember(clusters, categories) { TimelineMatch.groupByCategory(clusters, categories) }
    var selected by remember { mutableStateOf<TimelineMatch.PlaceCategory?>(null) }
    var world by remember { mutableStateOf(false) }
    var sort by remember { mutableStateOf(CardSort.MOST) }
    val open = selected?.let { s -> groups.firstOrNull { it.category == s } }
    BackHandler(enabled = open != null || world) { if (world) world = false else selected = null }
    if (world) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { world = false }, modifier = Modifier.dpadHighlight(CircleShape)) {
                    Icon(Sym.ArrowBack, contentDescription = stringResource(R.string.list_cancel), tint = timelineInk())
                }
                Text(stringResource(R.string.timeline_world), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = timelineInk(), modifier = Modifier.weight(1f))
            }
            Box(Modifier.weight(1f).fillMaxWidth()) { WorldTab(clusters, onOpenPlace) }
        }
        return
    }
    if (open != null) {
        CategoryDetail(open, groups, onPick = { selected = it }, onBack = { selected = null }, onOpenPlace = onOpenPlace)
        return
    }
    if (groups.isEmpty()) {
        EmptyNote(R.string.timeline_places_empty)
        return
    }
    val names = groups.associate { it.category to categoryName(it.category) }
    val sorted = when (sort) {
        CardSort.MOST -> groups.sortedByDescending { it.clusters.size }
        CardSort.RECENT -> groups.sortedByDescending { g -> g.clusters.maxOf { it.lastVisitMs } }
        CardSort.NAME -> groups.sortedBy { names[it.category] }
    }
    Column(Modifier.fillMaxSize()) {
        CountSortRow(
            pluralStringResource(R.plurals.timeline_places_visited, clusters.size, clusters.size), sort, { sort = it },
            extra = {
                IconButton(onClick = { world = true }, modifier = Modifier.dpadHighlight(CircleShape)) {
                    Icon(Sym.Map, contentDescription = stringResource(R.string.timeline_world), tint = timelineInk())
                }
            },
        )
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize().weight(1f),
        ) {
            items(sorted, key = { it.category }) { g -> CategoryCard(g, names.getValue(g.category), onClick = { selected = g.category }) }
        }
    }
}

@Composable
fun CitiesTab(
    clusters: List<TimelineMatch.VisitCluster>,
    categories: Map<String, String?> = emptyMap(),
    localityOf: (LatLng) -> String? = { null },
    onOpenPlace: (LatLng, String) -> Unit,
) {
    val groups = remember(clusters, localityOf) { TimelineMatch.groupByLocality(clusters, localityOf) }
    var sort by remember { mutableStateOf(CardSort.RECENT) }
    var selected by remember { mutableStateOf<String?>(null) }
    BackHandler(enabled = selected != null) { selected = null }
    if (clusters.isEmpty()) {
        EmptyNote(R.string.timeline_places_empty)
        return
    }
    val unknown = stringResource(R.string.timeline_unknown_city)
    val sorted = remember(groups, sort, unknown) {
        val named = groups.map { g -> g to (g.name?.let(::cityName) ?: unknown) }
        when (sort) {
            CardSort.MOST -> named.sortedByDescending { it.first.clusters.size }
            CardSort.RECENT -> named.sortedByDescending { (g, _) -> g.clusters.maxOf { it.lastVisitMs } }
            CardSort.NAME -> named.sortedBy { it.second.lowercase() }
        }
    }
    val pick = selected?.let { key -> sorted.firstOrNull { it.second == key } }
    if (pick != null) {
        var picked by remember(pick.first.clusters) { mutableStateOf<String?>(null) }
        var pickTick by remember { mutableStateOf(0) }
        val cityListState = rememberLazyListState()
        LaunchedEffect(pickTick) { if (pickTick > 0) cityListState.animateScrollToItem(0) }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { selected = null }, modifier = Modifier.dpadHighlight(CircleShape)) {
                    Icon(Sym.ArrowBack, contentDescription = stringResource(R.string.list_cancel), tint = timelineInk())
                }
                Text(pick.second, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = timelineInk(), modifier = Modifier.weight(1f))
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = cityListState) {
                item(key = "city-map") {
                    ClusterMap(
                        pick.first.clusters, "city-" + pick.second, focusTick = pickTick,
                        focusPoints = picked?.let { k -> pick.first.clusters.firstOrNull { clusterKey(it) == k }?.let { listOf(it.center) } },
                    )
                }
                items(pick.first.clusters, key = { clusterKey(it) }) { c ->
                    val framed = picked == clusterKey(c)
                    ClusterRow(c, categories, onOpenPlace, framed = framed, onFrame = { picked = clusterKey(c); pickTick++ })
                }
            }
        }
        return
    }
    val today = LocalDate.now()
    Column(Modifier.fillMaxSize()) {
        CountSortRow(pluralStringResource(R.plurals.timeline_cities_visited, groups.size, groups.size), sort, { sort = it })
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize().weight(1f),
        ) {
            items(sorted.size, key = { i -> "$i/" + sorted[i].second }) { i ->
                val (g, name) = sorted[i]
                val last = Instant.ofEpochMilli(g.clusters.maxOf { it.lastVisitMs }).atZone(ZoneId.systemDefault()).toLocalDate()
                Box(
                    Modifier.fillMaxWidth().aspectRatio(1.15f).clip(RoundedCornerShape(16.dp))
                        .dpadHighlight(RoundedCornerShape(16.dp)).clickable { selected = name },
                ) {
                    PointTile(g.clusters.map { it.center }, Modifier.fillMaxSize(), seed = name.length)
                    Scrim(Modifier.fillMaxSize())
                    Surface(
                        color = Color(0xCC000000), shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
                    ) {
                        Text(
                            pluralStringResource(R.plurals.timeline_place_count, g.clusters.size, g.clusters.size),
                            style = MaterialTheme.typography.labelLarge, color = Color.White, maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                    Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
                        Text(name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(ageText(TimelineAge.of(last, today)), style = MaterialTheme.typography.bodyMedium, color = Color.White, maxLines = 1)
                    }
                }
            }
        }
    }
}

/** "761 places visited" left, optional extra button, then the "Sort by" dropdown chip. */
@Composable
private fun CountSortRow(count: String, sort: CardSort, onSort: (CardSort) -> Unit, extra: (@Composable () -> Unit)? = null) {
    val dark = isAppInDarkTheme()
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(count, style = MaterialTheme.typography.bodyLarge, color = timelineDim(), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        extra?.invoke()
        Box {
            Row(
                Modifier.height(36.dp).clip(RoundedCornerShape(10.dp)).background(if (dark) SheetPalette.RowDark else SheetPalette.RowLight)
                    .dpadHighlight(RoundedCornerShape(12.dp)).clickable { menu = true }.padding(start = 14.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.timeline_sort_by), style = MaterialTheme.typography.labelLarge, color = timelineInk(), maxLines = 1)
                Icon(Sym.ArrowDropDown, contentDescription = null, tint = timelineInk(), modifier = Modifier.size(24.dp))
            }
            VelaMenu(expanded = menu, onDismissRequest = { menu = false }) {
                CardSort.entries.forEach { s ->
                    item(stringResource(s.label), if (s == sort) Sym.Check else null) { menu = false; onSort(s) }
                }
            }
        }
    }
}

@Composable
private fun EmptyNote(text: Int) {
    Text(
        stringResource(text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp),
    )
}

/** A darkening toward the bottom so white card text reads on any tile. */
@Composable
private fun Scrim(modifier: Modifier) {
    Box(modifier.background(Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000)))))
}

/**
 * A small map-like tile: a street-grid backdrop with the visited spots plotted to scale and joined
 * in order. It stands where Google shows a photo, drawn from the visit positions alone.
 */
@Composable
private fun PointTile(points: List<LatLng>, modifier: Modifier = Modifier, seed: Int = 0) {
    val dark = isAppInDarkTheme()
    val base = if (dark) Color(0xFF1B2733) else Color(0xFFCFE3EA)
    val road = if (dark) Color(0xFF2B3B4A) else Color(0xFFE9F2F5)
    val ink = if (dark) Color(0xFF58B9CA) else Color(0xFF007B8B)
    Canvas(modifier) {
        drawRect(base)
        if (size.minDimension < 8f) return@Canvas
        val dp = 1.dp.toPx()
        val step = size.minDimension / 4f
        var x = (seed % 5) * step / 5f
        while (x < size.width) {
            drawLine(road, Offset(x, 0f), Offset(x + step * 0.35f, size.height), strokeWidth = 2 * dp)
            x += step
        }
        var y = ((seed / 5) % 5) * step / 5f
        while (y < size.height) {
            drawLine(road, Offset(0f, y), Offset(size.width, y - step * 0.25f), strokeWidth = 2 * dp)
            y += step
        }
        val pts = points.take(80)
        if (pts.isEmpty()) return@Canvas
        val cLat = (pts.minOf { it.lat } + pts.maxOf { it.lat }) / 2
        val cLng = (pts.minOf { it.lng } + pts.maxOf { it.lng }) / 2
        val k = Math.cos(Math.toRadians(cLat))
        val span = maxOf((pts.maxOf { it.lng } - pts.minOf { it.lng }) * k, pts.maxOf { it.lat } - pts.minOf { it.lat }, 0.004)
        val room = size.minDimension * 0.62f
        fun at(p: LatLng) = Offset(
            size.width / 2f + ((p.lng - cLng) * k / span * room).toFloat(),
            size.height / 2f - ((p.lat - cLat) / span * room).toFloat(),
        )
        for (i in 1 until pts.size) drawLine(ink.copy(alpha = 0.55f), at(pts[i - 1]), at(pts[i]), strokeWidth = 1.5f * dp)
        for (p in pts) {
            drawCircle(Color.White, radius = 3.5f * dp, center = at(p))
            drawCircle(ink, radius = 2.5f * dp, center = at(p))
        }
    }
}

@Composable
private fun ageText(a: TimelineAge): String = when (a.unit) {
    TimelineAge.Unit.TODAY -> stringResource(R.string.you_today)
    TimelineAge.Unit.YESTERDAY -> stringResource(R.string.you_yesterday)
    TimelineAge.Unit.DAYS -> pluralStringResource(R.plurals.timeline_age_days, a.n, a.n)
    TimelineAge.Unit.WEEKS -> pluralStringResource(R.plurals.timeline_age_weeks, a.n, a.n)
    TimelineAge.Unit.MONTHS -> pluralStringResource(R.plurals.timeline_age_months, a.n, a.n)
    TimelineAge.Unit.LAST_YEAR -> stringResource(R.string.timeline_age_last_year)
    TimelineAge.Unit.YEARS -> pluralStringResource(R.plurals.timeline_age_years, a.n, a.n)
}

@Composable
fun WorldTab(
    clusters: List<TimelineMatch.VisitCluster>,
    onOpenPlace: (LatLng, String) -> Unit,
) {
    if (clusters.isEmpty()) {
        Text(
            stringResource(R.string.timeline_places_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp),
        )
        return
    }
    val visits = clusters.sumOf { it.visitCount }
    val days = clusters.flatMap { c -> c.visits.map { it.day } }.toSet().size
    var picked by remember(clusters) { mutableStateOf<String?>(null) }
    var pickTick by remember { mutableStateOf(0) }
    val worldListState = rememberLazyListState()
    LaunchedEffect(pickTick) { if (pickTick > 0) worldListState.animateScrollToItem(0) }
    LazyColumn(Modifier.fillMaxSize(), state = worldListState) {
        item(key = "world-map") {
            TimelineMap(
                pins = clusters.mapIndexed { i, c -> TimelinePin("world-$i", c.center, false) },
                lines = emptyList(),
                focusId = null,
                focusTick = pickTick,
                focusPoints = picked?.let { k -> clusters.firstOrNull { clusterKey(it) == k }?.let { listOf(it.center) } },
                dayKey = "world-" + clusters.size + "-" + clusters.sumOf { it.visitCount } + "-" + TimelineCamera.geometryKey(clusters.map { it.center }),
                modifier = Modifier.fillMaxWidth().height(260.dp),
            )
        }
        item(key = "world-total") {
            Text(
                pluralStringResource(R.plurals.timeline_place_count, clusters.size, clusters.size) + " · " +
                    pluralStringResource(R.plurals.timeline_visit_count, visits, visits) + " · " +
                    pluralStringResource(R.plurals.timeline_day_count, days, days),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            )
        }
        items(clusters, key = { clusterKey(it) }) { c ->
            val framed = picked == clusterKey(c)
            ClusterRow(c, emptyMap(), onOpenPlace, framed = framed, onFrame = { picked = clusterKey(c); pickTick++ })
        }
    }
}

/** One Places card: the category color as the tile, the glyph in a dark disc, name and place count centered. */
@Composable
private fun CategoryCard(g: TimelineMatch.PlaceGroup, name: String, onClick: () -> Unit) {
    val color = categoryColor(g.category)
    Box(
        Modifier.fillMaxWidth().aspectRatio(1.05f).clip(RoundedCornerShape(16.dp))
            .background(Brush.verticalGradient(listOf(color, color.copy(alpha = 0.72f))))
            .dpadHighlight(RoundedCornerShape(16.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Scrim(Modifier.fillMaxSize())
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(48.dp).background(Color(0xCC000000), CircleShape), contentAlignment = Alignment.Center) {
                Icon(categoryIcon(g.category), null, tint = Color.White, modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.height(8.dp))
            Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 8.dp))
            Text(pluralStringResource(R.plurals.timeline_place_count, g.clusters.size, g.clusters.size), style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.85f))
        }
    }
}

/** One open category: back header, chips to switch buckets, most visited first. */
@Composable
private fun CategoryDetail(
    open: TimelineMatch.PlaceGroup,
    groups: List<TimelineMatch.PlaceGroup>,
    onPick: (TimelineMatch.PlaceCategory) -> Unit,
    onBack: () -> Unit,
    onOpenPlace: (LatLng, String) -> Unit,
) {
    var picked by remember(open.clusters) { mutableStateOf<String?>(null) }
    var pickTick by remember { mutableStateOf(0) }
    val categoryListState = rememberLazyListState()
    LaunchedEffect(pickTick) { if (pickTick > 0) categoryListState.animateScrollToItem(0) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.dpadHighlight(CircleShape)) {
                Icon(Sym.ArrowBack, contentDescription = stringResource(R.string.list_cancel))
            }
            Text(categoryName(open.category), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(groups, key = { it.category }) { g ->
                FilterChip(
                    selected = g.category == open.category,
                    onClick = { onPick(g.category) },
                    label = { Text(categoryName(g.category)) },
                    shape = CircleShape,
                    modifier = Modifier.dpadHighlight(CircleShape),
                )
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = categoryListState) {
            item(key = "category-map") {
                ClusterMap(
                    open.clusters, "category-" + open.category, focusTick = pickTick,
                    focusPoints = picked?.let { k -> open.clusters.firstOrNull { clusterKey(it) == k }?.let { listOf(it.center) } },
                )
            }
            items(open.clusters, key = { clusterKey(it) }) { c ->
                val framed = picked == clusterKey(c)
                ClusterRow(c, emptyMap(), onOpenPlace, category = open.category, framed = framed, onFrame = { picked = clusterKey(c); pickTick++ })
            }
        }
    }
}

/** The map above a city's or a category's places: fits all of them (one place gets the close street view). A tap on a row frames that place; a tap on the framed row opens it. */
@Composable
private fun ClusterMap(
    clusters: List<TimelineMatch.VisitCluster>,
    key: String,
    focusTick: Int = 0,
    focusPoints: List<LatLng>? = null,
) {
    TimelineMap(
        pins = remember(clusters) { clusters.mapIndexed { i, c -> TimelinePin("c-$i", c.center, false) } },
        lines = emptyList(), focusId = null, focusTick = focusTick, focusPoints = focusPoints,
        dayKey = key + "-" + clusters.size + "-" + clusters.sumOf { it.visitCount } + "-" + TimelineCamera.geometryKey(clusters.map { it.center }),
        modifier = Modifier.fillMaxWidth().height(220.dp),
    )
}

private fun clusterKey(c: TimelineMatch.VisitCluster): String =
    c.visits.firstOrNull()?.id ?: (c.center.lat.toString() + "," + c.center.lng)

/** One place row everywhere: category disc, name, last visit and visit count. A first tap frames the place on the map above ([onFrame]); a tap on the framed row opens it. */
@Composable
private fun ClusterRow(
    c: TimelineMatch.VisitCluster,
    categories: Map<String, String?>,
    onOpenPlace: (LatLng, String) -> Unit,
    category: TimelineMatch.PlaceCategory? = null,
    framed: Boolean = false,
    onFrame: (() -> Unit)? = null,
) {
    val cat = category ?: TimelineMatch.categoryOf(c.placeRef?.let { categories[it] }, c.label)
    val title = c.label ?: TimelineMatch.displayFallback(c.center.lat, c.center.lng)
    Row(
        Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp))
            .then(if (framed) Modifier.border(BorderStroke(2.dp, Color(0xFF1A73E8)), RoundedCornerShape(8.dp)) else Modifier)
            .clickable { if (framed || onFrame == null) onOpenPlace(c.center, title) else onFrame() }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).background(categoryColor(cat), CircleShape), contentAlignment = Alignment.Center) {
            Icon(categoryIcon(cat), null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                stringResource(R.string.timeline_last_visit, clusterDate(c.lastVisitMs)) + " · " +
                    pluralStringResource(R.plurals.timeline_visit_count, c.visitCount, c.visitCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun clusterDate(ms: Long): String {
    val day = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
    val today = LocalDate.now()
    return when (day) {
        today -> stringResource(R.string.you_today)
        today.minusDays(1) -> stringResource(R.string.you_yesterday)
        else -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(day)
    }
}

@Composable
private fun categoryName(c: TimelineMatch.PlaceCategory): String = stringResource(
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

private fun categoryIcon(c: TimelineMatch.PlaceCategory): ImageVector = when (c) {
    TimelineMatch.PlaceCategory.SHOPPING -> Sym.ShoppingCart
    TimelineMatch.PlaceCategory.FOOD_DRINK -> Sym.Restaurant
    TimelineMatch.PlaceCategory.HOTELS -> Sym.Hotel
    TimelineMatch.PlaceCategory.CULTURE -> Sym.AccountBalance
    TimelineMatch.PlaceCategory.ATTRACTIONS -> Sym.Attractions
    TimelineMatch.PlaceCategory.SPORTS -> Sym.SportsScore
    TimelineMatch.PlaceCategory.OTHER -> Sym.Category
}

/** Fixed hues that read on both themes; there are no photos here. */
private fun categoryColor(c: TimelineMatch.PlaceCategory): Color = when (c) {
    TimelineMatch.PlaceCategory.SHOPPING -> Color(0xFF4187E9)
    TimelineMatch.PlaceCategory.FOOD_DRINK -> Color(0xFFE8710A)
    TimelineMatch.PlaceCategory.HOTELS -> Color(0xFF009688)
    TimelineMatch.PlaceCategory.CULTURE -> Color(0xFF9334E6)
    TimelineMatch.PlaceCategory.ATTRACTIONS -> Color(0xFFD81B60)
    TimelineMatch.PlaceCategory.SPORTS -> Color(0xFF34A853)
    TimelineMatch.PlaceCategory.OTHER -> Color(0xFF9AA0A6)
}

/** The Places, Cities and World tabs read `null` clusters as "not loaded yet": that is a loading state, never the "no places" note. */
internal fun placesLoading(clusters: List<*>?): Boolean = clusters == null

/** The loading state of a tab whose list has not landed: the tab's full area with a small centered spinner. */
@Composable
internal fun TimelineLoading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        androidx.compose.material3.CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
    }
}
