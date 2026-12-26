package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.Route
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TravelMode
import app.vela.core.nav.RouteCrossings
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.formatDuration
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The other modes' times for the trip in the route picker, in seconds, and its first public
 *  transport trip: what the mode tabs were filled from. Written by the view model. */
internal object ModeTimes {
    class Trip(val seconds: Map<TravelMode, Double>, val transit: TransitItinerary?)

    val shown = mutableStateOf(Trip(emptyMap(), null))
}

/** A trip's own length, by its clock times. */
internal fun tripSeconds(t: TransitItinerary): Double? {
    val from = t.departureEpochSec ?: return null
    val to = t.arrivalEpochSec ?: return null
    return (to - from).toDouble().takeIf { it > 0.0 }
}

/** "Also consider" ([AlsoConsider]): public transport or a walk instead of this drive, with its time
 *  and lines; a tap opens that tab. Nothing where it does not make sense. */
@Composable
internal fun AlsoConsiderCard(route: Route, dark: Boolean, ink: Color, dim: Color, onMode: (TravelMode) -> Unit, modifier: Modifier = Modifier) {
    val from = route.polyline.firstOrNull() ?: return
    val city = remember(route.polyline) { AlsoConsider.cityOf(from, route.polyline.last()) } ?: return
    val trip = ModeTimes.shown.value
    val driveS = route.durationInTrafficSeconds ?: route.durationSeconds
    val pick = AlsoConsider.pick(city, driveS, trip.seconds[TravelMode.TRANSIT], trip.seconds[TravelMode.WALK]) ?: return
    val transit = pick == AlsoConsider.Mode.TRANSIT
    val mode = if (transit) TravelMode.TRANSIT else TravelMode.WALK
    val seconds = trip.seconds[mode] ?: return
    val steps = trip.transit?.steps.orEmpty().takeIf { transit }.orEmpty()
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier.fillMaxWidth().clip(shape).border(1.dp, dim.copy(alpha = 0.45f), shape)
            .dpadHighlight(shape).clickable { onMode(mode) }
            .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.route_also_consider), style = MaterialTheme.typography.titleSmall, color = ink, modifier = Modifier.weight(1f))
            AlsoConsider.badge(pick, driveS, seconds, steps.count { it.line != null }.takeIf { it > 0 })?.let { b ->
                Text(
                    stringResource(
                        when (b) {
                            AlsoConsider.Badge.FASTER -> R.string.route_also_faster
                            AlsoConsider.Badge.SHORT_WALK -> R.string.route_also_short_walk
                            AlsoConsider.Badge.NO_TRANSFERS -> R.string.route_also_no_transfers
                        },
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (dark) Color(0xFF81C995) else Color(0xFF137333),
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(if (dark) Color(0xFF163322) else Color(0xFFE6F4EA)).padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (transit) Sym.DirectionsBus else Sym.DirectionsWalk, contentDescription = stringResource(if (transit) R.string.place_mode_transit else R.string.place_mode_walk), tint = ink, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text(formatDuration(seconds), style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 1)
            Spacer(Modifier.width(12.dp))
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                steps.take(5).forEachIndexed { i, s ->
                    if (i > 0) Icon(Sym.ChevronRight, contentDescription = null, tint = dim, modifier = Modifier.size(14.dp))
                    s.line?.let { LinePill(it) } ?: run {
                        Icon(Sym.DirectionsWalk, contentDescription = stringResource(R.string.place_mode_walk), tint = dim, modifier = Modifier.size(16.dp))
                        s.durationText?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = dim, maxLines = 1) }
                    }
                }
            }
            Icon(Sym.ChevronRight, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
        }
    }
}

/** The borders on [route] as the phone works them out ([RouteCrossings]), for a route without Google's own remarks. */
@Composable
private fun borderNotices(route: Route): List<String> {
    val found by produceState<RouteCrossings.Found?>(null, route.polyline, route.notes.isEmpty()) {
        value = if (route.notes.isNotEmpty()) null else withContext(Dispatchers.Default) { runCatching { RouteCrossings.of(route.polyline) }.getOrNull() }
    }
    val f = found ?: return emptyList()
    val names = f.through.map { iso -> Locale("", iso).displayCountry.ifBlank { iso } }
    return listOfNotNull(
        if (names.isEmpty()) null else stringResource(R.string.route_through_countries, names.joinToString(", ")),
        if (f.otherClock) stringResource(R.string.route_other_time_zone) else null,
    )
}

/** What a drive's sheet has to say about [route] beyond its line: Google's remarks (a ferry, a border,
 *  another time zone), else the borders the phone finds itself, and level crossings on the way. */
@Composable
private fun routeNotices(route: Route, info: RouteExtrasInfo?): List<String> =
    route.notes + borderNotices(route) + listOfNotNull(info?.crossings?.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.route_level_crossings, it, it) })

/** The notices, one per row, at the top of the open sheet. Folded ([expanded] false): how many there are. */
@Composable
internal fun RouteNotices(route: Route, info: RouteExtrasInfo?, expanded: Boolean, ink: Color, dim: Color, modifier: Modifier = Modifier) {
    val rows = routeNotices(route, info)
    if (rows.isEmpty()) return
    if (!expanded) {
        Row(modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(SymOutlined.Info, contentDescription = null, tint = SheetPalette.TrafficAmber, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(pluralStringResource(R.plurals.route_notices, rows.size, rows.size), style = MaterialTheme.typography.bodyMedium, color = dim)
        }
        return
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEach { text ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(SymOutlined.Info, contentDescription = null, tint = SheetPalette.TrafficAmber, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
                Text(text, style = MaterialTheme.typography.bodyLarge, color = ink)
            }
        }
    }
}

/** Where the drive ends: the place's name and the picture of it from the street, the one its own page
 *  shows, under the same photo settings. A tap opens Street View there. */
@Composable
internal fun DestinationCard(dest: Place, dark: Boolean, ink: Color, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val pano = dest.svPanoId?.takeIf { app.vela.ui.LoadPhotos.on.value && !app.vela.ui.PhotosOnTap.on.value && !app.vela.ui.GoogleFree.on.value } ?: return
    val url = remember(pano, dest.svYawDeg) { app.vela.core.config.CalibrationStore.latest.streetViewThumb(pano, dest.svYawDeg ?: 0.0) }
    var failed by remember(pano) { mutableStateOf(false) }
    if (failed) return
    val shape = RoundedCornerShape(18.dp)
    val label = stringResource(R.string.place_street_view)
    Column(
        modifier.fillMaxWidth().clip(shape).background(SheetPalette.row(dark)).dpadHighlight(shape).clickable(onClickLabel = label, onClick = onOpen).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Sym.Place, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text(dest.name, style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Icon(Sym.ChevronRight, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
        }
        Box(Modifier.fillMaxWidth().aspectRatio(2f).clip(RoundedCornerShape(12.dp))) {
            coil.compose.AsyncImage(model = url, contentDescription = label, contentScale = ContentScale.Crop, onError = { failed = true }, modifier = Modifier.matchParentSize())
            Icon(
                Sym.Streetview, contentDescription = null, tint = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).size(24.dp).background(Color(0x99000000), CircleShape).padding(3.dp),
            )
        }
    }
}
