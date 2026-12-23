package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.vela.R
import app.vela.core.data.NearbyParking
import app.vela.core.data.ParkingKind
import app.vela.core.data.ParkingLot
import app.vela.core.feed.ParkingSpaces
import app.vela.core.feed.SpaceCount
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.source.PARKING_HOURS
import app.vela.core.source.parking
import app.vela.data.LiveSites
import app.vela.data.OtherSiteSwitches
import app.vela.ui.FeedSwitches
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.formatDistance
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined
import app.vela.ui.theme.isAppInDarkTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The "Parking nearby" list: the point it is open for, or null. The parking button's menu and a
 *  car park's own page open it, [ParkingNearbyHost] draws it over the map screen. */
internal object ParkingNearby {
    val at = mutableStateOf<LatLng?>(null)

    private val PARKING = Regex("parking|car park|parkplatz|parkhaus", RegexOption.IGNORE_CASE)

    fun isParking(p: Place): Boolean = p.category?.let(PARKING::containsMatchIn) == true

    /** The place a picked car park opens as. */
    fun placeOf(lot: ParkingLot, name: String, category: String) =
        Place(id = "parking-lot:${lot.location.lat},${lot.location.lng}", name = name, location = lot.location, category = category)
}

/** The row on a car park's own page that opens the list around it. */
@Composable
internal fun ParkingNearbyRow(place: Place, dark: Boolean) {
    if (!ParkingNearby.isParking(place)) return
    val ink = SheetPalette.ink(dark)
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp).clip(shape).background(SheetPalette.row(dark))
            .dpadHighlight(shape).clickable { ParkingNearby.at.value = place.location }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ParkingBadge()
        Text(
            stringResource(R.string.parking_nearby), style = MaterialTheme.typography.bodyLarge, color = ink,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
        Icon(SymOutlined.ChevronRight, contentDescription = null, tint = SheetPalette.dim(dark), modifier = Modifier.size(20.dp))
    }
}

/** A white P on a blue disc, the sign's own colors. */
@Composable
private fun ParkingBadge() {
    Box(Modifier.size(26.dp).clip(CircleShape).background(Color(0xFF1A73E8)), contentAlignment = Alignment.Center) {
        Icon(Sym.LocalParking, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
    }
}

/** Draws the list while [ParkingNearby.at] is set. [load] answers null when no server did. */
@Composable
internal fun ParkingNearbyHost(load: suspend (LatLng) -> List<ParkingLot>?, onPick: (Place) -> Unit) {
    val at = ParkingNearby.at.value ?: return
    ParkingNearbyList(at, load, onPick) { ParkingNearby.at.value = null }
}

/** How long the rows wait for the counts of free spaces. */
private const val COUNTS_MS = 2_500L

/** What came back; [lots] is null when the request failed. */
private class Answer(val lots: List<ParkingLot>?)

/** The public garages and lots around [at], with the walk to each; a tap opens one as a place.
 *  Nothing is asked for before this is on screen. */
@Composable
private fun ParkingNearbyList(at: LatLng, load: suspend (LatLng) -> List<ParkingLot>?, onPick: (Place) -> Unit, onDismiss: () -> Unit) {
    val dark = isAppInDarkTheme()
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    val line = dim.copy(alpha = 0.25f)
    val answer by produceState(NearbyParking.peek(at)?.let(::Answer), at) {
        if (value == null) value = Answer(load(at))
    }
    // Free spaces, where a city or a state counts them. The rows wait for them a moment, so that no row grows under a finger; a late count still comes.
    val counts by produceState<List<SpaceCount>?>(null, at) {
        val late = launch { delay(COUNTS_MS); if (value == null) value = emptyList() }
        val feeds = FeedSwitches.feeds?.let { ParkingSpaces(it).around(at) }.orEmpty()
        value = feeds + LiveSites.live?.parking(at, OtherSiteSwitches::on).orEmpty()
        late.cancel()
    }
    val lots = remember(answer, counts) { counts?.let { ParkingSpaces.join(answer?.lots.orEmpty(), it, at) }.orEmpty() }
    val category = stringResource(R.string.cat_parking)
    val closeFocus = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss) {
        LaunchedEffect(Unit) { runCatching { closeFocus.requestFocus() } }
        Surface(shape = RoundedCornerShape(24.dp), color = SheetPalette.bg(dark), contentColor = ink, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(top = 14.dp, bottom = 12.dp)) {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ParkingBadge()
                    Text(
                        stringResource(R.string.parking_nearby), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.focusRequester(closeFocus).dpadHighlight(CircleShape)) {
                        Icon(Sym.Close, contentDescription = stringResource(R.string.place_close), tint = ink)
                    }
                }
                HorizontalDivider(Modifier.padding(top = 8.dp), color = line)
                Column(Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
                    if (lots.isEmpty()) {
                        val note = when {
                            answer == null || counts == null -> R.string.parking_nearby_loading
                            answer?.lots == null -> R.string.parking_nearby_failed
                            else -> R.string.parking_nearby_none
                        }
                        Text(
                            stringResource(note), style = MaterialTheme.typography.bodyMedium, color = dim,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                        )
                    }
                    lots.forEachIndexed { i, row ->
                        val lot = row.lot
                        val name = lot.name ?: stringResource(kindName(lot.kind))
                        LotRow(lot, row.now, name, ink, dim, dark) {
                            onDismiss()
                            onPick(ParkingNearby.placeOf(lot, name, category))
                        }
                        if (i < lots.lastIndex) HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = line)
                    }
                }
                val credits = lots.mapNotNull { it.now?.feed }
                if (credits.isNotEmpty()) FeedCredits(credits, dim, Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
                val sites = lots.mapNotNull { it.now?.site }.distinct()
                if (sites.isNotEmpty()) {
                    Text(sites.joinToString(", "), style = MaterialTheme.typography.labelSmall, color = dim, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
                }
            }
        }
    }
}

@Composable
private fun LotRow(lot: ParkingLot, now: SpaceCount?, name: String, ink: Color, dim: Color, dark: Boolean, onClick: () -> Unit) {
    // The kind is said once: a car park with no name is named by it already.
    val about = listOfNotNull(
        formatDistance(lot.distanceMeters),
        lot.kind.takeIf { lot.name != null && it != ParkingKind.OTHER }?.let { stringResource(kindName(it)) },
        lot.capacity?.let { pluralStringResource(R.plurals.parking_nearby_spaces, it, it) },
        lot.fee?.let { stringResource(if (it) R.string.parking_nearby_paid else R.string.parking_nearby_free) },
    ).joinToString(" \u00B7 ") { app.vela.ui.nav.bidiIsolate(it) }
    Row(
        Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(10.dp)).clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(about, style = MaterialTheme.typography.bodySmall, color = dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val live = listOfNotNull(
                now?.free?.let { pluralStringResource(R.plurals.parking_nearby_free_now, it, it) },
                now?.hourly?.let { stringResource(R.string.parking_nearby_hourly, it) },
                now?.booking?.let { stringResource(R.string.parking_nearby_booking, it, PARKING_HOURS) },
            )
            if (live.isNotEmpty()) {
                Text(live.joinToString(" \u00B7 "), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(10.dp))
        Row(
            Modifier.clip(CircleShape).background(SheetPalette.row(dark)).padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Sym.DirectionsWalk, contentDescription = stringResource(R.string.parking_nearby_walk), tint = ink, modifier = Modifier.size(14.dp))
            Text(
                pluralStringResource(R.plurals.parking_nearby_minutes, lot.walkMinutes, lot.walkMinutes),
                style = MaterialTheme.typography.labelMedium, color = ink, modifier = Modifier.padding(start = 3.dp),
            )
        }
    }
}

private fun kindName(kind: ParkingKind): Int = when (kind) {
    ParkingKind.GARAGE -> R.string.parking_nearby_garage
    ParkingKind.UNDERGROUND -> R.string.parking_nearby_underground
    ParkingKind.ROOFTOP -> R.string.parking_nearby_rooftop
    ParkingKind.LOT, ParkingKind.OTHER -> R.string.parking_nearby_lot
}
