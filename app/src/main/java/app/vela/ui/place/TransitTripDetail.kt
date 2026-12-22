package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.model.TransitAlert
import app.vela.core.model.TransitCrowding
import app.vela.core.model.TransitExtras
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.ui.Clock24
import app.vela.ui.HideExternalLinks
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.transitDistanceText
import app.vela.ui.icons.Sym

// A transit trip's own page (SPEC 8): the chain and a close button on top, then one vertical timeline, a dotted rail for walking and each ride in its line's own color.
private val RAIL_W = 44.dp
private val NODE_Y = 22.dp
private val STOP_BLUE = Color(0xFF4285F4)
private val PIN_RED = Color(0xFFEA4335)

/** The pinned top of the detail page: the chain of walks and lines, and the button that returns to the list. */
@Composable
internal fun TransitDetailHeader(t: TransitItinerary, dark: Boolean, ink: Color, dim: Color, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { TransitChain(t, ink, dim, dark) }
        Box(
            Modifier.padding(start = 8.dp, end = 12.dp).size(32.dp).clip(CircleShape).background(SheetPalette.row(dark))
                .dpadHighlight(CircleShape).clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) { Icon(Sym.Close, contentDescription = stringResource(R.string.settings_back), tint = ink, modifier = Modifier.size(20.dp)) }
    }
}

/** The timeline, the service alerts and the fare with the agency's phone, in the sheet's scrolling body. */
@Composable
internal fun TransitTripDetail(
    t: TransitItinerary,
    rows: List<TripRow>,
    also: List<TransitItinerary>,
    dark: Boolean,
    ink: Color,
    dim: Color,
    onWalkDirections: suspend (LatLng, LatLng) -> List<String>,
) {
    val context = LocalContext.current
    // Fare, alerts and occupancy from the non-Google sources: one request per page, cached for 2 minutes. Until it
    // answers (or when it cannot), the page shows what the trip itself carries.
    val extras by produceState<TransitExtras?>(t.extras, t) { value = TransitTripExtrasLoader.load(context.applicationContext, t) ?: t.extras }
    Column(Modifier.fillMaxWidth().padding(end = 12.dp)) {
        // "Also at" belongs to the first boarding only; later legs board at their own stops.
        val firstBoard = rows.indexOfFirst { it.kind == TripRowKind.BOARD }
        rows.forEachIndexed { i, row ->
            val ride = rows.take(i).count { it.kind == TripRowKind.BOARD }
            TripTimelineRow(
                row, rows.getOrNull(i - 1)?.kind, rows.getOrNull(i + 1)?.kind, if (i == firstBoard) also else emptyList(), dark, ink, dim, onWalkDirections,
                crowding = if (row.kind == TripRowKind.BOARD) extras?.crowding?.getOrNull(ride) else null,
            )
        }
        val alerts = extras?.alerts?.takeIf { it.isNotEmpty() } ?: t.alertDetails.ifEmpty { t.alerts.map { TransitAlert(it) } }
        if (alerts.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                alerts.take(4).forEach { AlertRow(it, dark, ink, dim) }
            }
        }
        val fare = (extras?.fare ?: t.fare)?.takeIf { it.isNotBlank() }
        val payWith = extras?.farePayWith?.takeIf { fare != null && it.isNotBlank() }
        val fareUrl = extras?.agencyUrl?.takeIf { !HideExternalLinks.on.value }
        val agencyName = t.agency?.takeIf { it.isNotBlank() }
        val agencyPhone = t.agencyPhone?.takeIf { it.isNotBlank() }
        if (fare != null || agencyPhone != null || agencyName != null) {
            Spacer(Modifier.height(12.dp))
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(SheetPalette.row(dark)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.place_transit_tickets), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = ink)
                fare?.let { Text(stringResource(R.string.transit_trip_cost, it), fontSize = 14.sp, color = ink) }
                payWith?.let { Text(stringResource(R.string.transit_trip_pay_with, it), fontSize = 14.sp, color = dim) }
                val phone = agencyPhone
                val info = listOfNotNull(agencyName, phone).joinToString("  ·  ")
                if (info.isNotEmpty()) Text(
                    info, fontSize = 14.sp,
                    color = if (phone != null) MaterialTheme.colorScheme.primary else dim,
                    modifier = if (phone != null) Modifier.dpadHighlight(RoundedCornerShape(6.dp)).clickable { runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.parse("tel:" + phone.filter { it.isDigit() || it == '+' }))) } } else Modifier,
                )
                if (fareUrl != null) Row(
                    Modifier.padding(top = 4.dp).dpadHighlight(RoundedCornerShape(6.dp)).clickable {
                        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(fareUrl))) }
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.transit_trip_agency_info), fontSize = 14.sp, color = MaterialTheme.colorScheme.primary)
                    Icon(Sym.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 4.dp).size(14.dp))
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** One service alert as an amber banner row: the headline, and behind a chevron its long text and the agency's page. */
@Composable
private fun AlertRow(a: TransitAlert, dark: Boolean, ink: Color, dim: Color) {
    val context = LocalContext.current
    val amber = if (dark) Color(0xFFFFBB29) else Color(0xFFE37400)
    val body = a.body?.takeIf { it.isNotBlank() }
    val url = a.url?.takeIf { !HideExternalLinks.on.value }
    val canOpen = body != null || url != null
    var open by remember(a) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(amber.copy(alpha = if (dark) 0.16f else 0.12f))
            .then(if (canOpen) Modifier.dpadHighlight(RoundedCornerShape(14.dp)).clickable { open = !open } else Modifier).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            Icon(Sym.Warning, contentDescription = null, tint = amber, modifier = Modifier.size(20.dp))
            Text(a.header, fontSize = 14.sp, color = ink, maxLines = if (open) Int.MAX_VALUE else 2, modifier = Modifier.weight(1f))
            if (canOpen) Icon(if (open) Sym.ExpandLess else Sym.ExpandMore, contentDescription = stringResource(R.string.place_show_steps), tint = dim, modifier = Modifier.size(20.dp))
        }
        if (open) {
            body?.let { Text(it, fontSize = 13.sp, color = dim, modifier = Modifier.padding(start = 30.dp)) }
            url?.let { u ->
                Text(
                    stringResource(R.string.transit_alert_more), fontSize = 13.sp, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 30.dp).dpadHighlight(RoundedCornerShape(6.dp)).clickable {
                        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u))) }
                    },
                )
            }
        }
    }
}

/** "What's it like on board?": how full the vehicle is, only where the agency's live feed reports it. */
@Composable
private fun OnBoardBlock(level: TransitCrowding, dark: Boolean, ink: Color) {
    val label = stringResource(when (level) {
        TransitCrowding.NOT_CROWDED -> R.string.transit_crowd_not
        TransitCrowding.SOME -> R.string.transit_crowd_some
        TransitCrowding.CROWDED -> R.string.transit_crowd_crowded
    })
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(stringResource(R.string.transit_onboard), fontSize = 16.sp, fontWeight = FontWeight.Medium, color = ink)
        Row(
            Modifier.padding(top = 8.dp).height(48.dp).clip(CircleShape).background(SheetPalette.row(dark)).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Sym.Person, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(label, fontSize = 15.sp, color = ink, maxLines = 1)
        }
    }
}

/** The bar's length ("1 hr 8 min"), from [tripDurationLabel]'s "1h 8m"; "55 min" and a bare "2 d" stay. */
internal fun barDuration(label: String): String =
    label.replace(Regex("""(\d+)h"""), "$1 hr").replace(Regex("""(\d+)m"""), "$1 min").replace(Regex("""(\d+)d"""), "$1 d")

/** What the Save trip pill shows: a running save wins over an older saved copy, a failed one is [IDLE] again. */
enum class SaveTripPill { IDLE, SAVING, SAVED }

internal fun saveTripPill(tripSaved: Boolean, saving: Boolean): SaveTripPill =
    if (saving) SaveTripPill.SAVING else if (tripSaved) SaveTripPill.SAVED else SaveTripPill.IDLE

/** The bottom of the trip's page: Start (the guided trip), Share, Save trip, and the trip's length and arrival. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TransitTripBar(t: TransitItinerary, dest: String, dark: Boolean, ink: Color, dim: Color, save: SaveTripPill = SaveTripPill.IDLE, onSaveTrip: (() -> Unit)? = null, onStart: () -> Unit) {
    val context = LocalContext.current
    // A flow row, so a pill is never cut: when they do not fit on one line, the length drops to a line of its own.
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 8.dp, end = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BarPill(Sym.Navigation, stringResource(R.string.place_start), MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary, onStart, Modifier.align(Alignment.CenterVertically))
        BarPill(Sym.Share, stringResource(R.string.place_share), MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer, {
            shareText(context, tripShareText(t, dest, Clock24.on.value))
        }, Modifier.align(Alignment.CenterVertically))
        if (onSaveTrip != null) BarPill(
            if (save == SaveTripPill.SAVED) Sym.Bookmark else Sym.BookmarkBorder,
            stringResource(when (save) { SaveTripPill.SAVING -> R.string.trip_status_running; SaveTripPill.SAVED -> R.string.place_saved; else -> R.string.trip_save }),
            MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer,
            { if (save != SaveTripPill.SAVING) onSaveTrip() },
            Modifier.align(Alignment.CenterVertically),
        )
        Column(Modifier.weight(1f).align(Alignment.CenterVertically), horizontalAlignment = Alignment.End) {
            tripDurationLabel(t.durationText)?.let { Text(barDuration(it), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = ink) }
            val arrive = feedClock(t.arrivalEpochSec, t.arrivalText, Clock24.on.value, zone = arrivalZone(t))
            if (arrive != null) Text(arrive, fontSize = 14.sp, color = dim)
        }
    }
}

@Composable
private fun BarPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, bg: Color, fg: Color, onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.height(40.dp).clip(CircleShape).background(bg).dpadHighlight(CircleShape)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun lineColorOf(step: TransitStep?): Color =
    parseHexColor(step?.line?.colorHex) ?: if (step?.mode == TransitMode.BIKE_SHARE) bikeShareTeal() else STOP_BLUE

/** One row: the rail on the left (what runs through it, the node on it) and the text beside it. */
@Composable
private fun TripTimelineRow(
    row: TripRow,
    prev: TripRowKind?,
    next: TripRowKind?,
    also: List<TransitItinerary>,
    dark: Boolean,
    ink: Color,
    dim: Color,
    onWalkDirections: suspend (LatLng, LatLng) -> List<String>,
    crowding: TransitCrowding? = null,
) {
    val use24 = Clock24.on.value
    val dotted = dim.copy(alpha = 0.7f)
    val line = lineColorOf(row.step)
    // What the rail carries above and below the node: (color, dotted); null = nothing.
    val above: Pair<Color, Boolean>?
    val below: Pair<Color, Boolean>?
    when (row.kind) {
        TripRowKind.ORIGIN -> { above = null; below = dotted to true }
        TripRowKind.WALK -> { above = dotted to true; below = dotted to true }
        TripRowKind.BOARD -> { above = if (prev == TripRowKind.WALK || prev == TripRowKind.ORIGIN || prev == TripRowKind.ALIGHT) dotted to true else null; below = line to false }
        TripRowKind.RIDE -> { above = line to false; below = line to false }
        TripRowKind.ALIGHT -> { above = line to false; below = if (next == TripRowKind.WALK || next == TripRowKind.DEST || next == TripRowKind.BOARD) dotted to true else null }
        TripRowKind.DEST -> { above = dotted to true; below = null }
    }
    val centered = row.kind == TripRowKind.WALK || row.kind == TripRowKind.RIDE
    val bg = SheetPalette.bg(dark)
    // The rail scales with the screen's width.
    val sw = LocalConfiguration.current.screenWidthDp.dp
    val railW = sw * 0.154f
    val bar = sw * 0.0426f
    val dotDia = sw * 0.021f
    val dotPitch = sw * 0.044f
    val node = sw * 0.047f
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(
            Modifier.width(railW).fillMaxHeight().drawBehind {
                val ny = if (centered) size.height / 2f else NODE_Y.toPx()
                above?.let { (c, d) -> railSegment(c, d, 0f, ny, bar.toPx(), dotDia.toPx(), dotPitch.toPx()) }
                below?.let { (c, d) -> railSegment(c, d, ny, size.height, bar.toPx(), dotDia.toPx(), dotPitch.toPx()) }
            },
            contentAlignment = if (centered) Alignment.Center else Alignment.TopCenter,
        ) {
            Box(if (centered) Modifier else Modifier.padding(top = NODE_Y - 14.dp), contentAlignment = Alignment.Center) {
                when (row.kind) {
                    TripRowKind.ORIGIN -> Box(Modifier.size(20.dp).clip(CircleShape).background(bg).border(4.dp, STOP_BLUE, CircleShape))
                    TripRowKind.DEST -> Icon(Sym.Place, contentDescription = null, tint = PIN_RED, modifier = Modifier.size(28.dp))
                    TripRowKind.WALK -> Icon(Sym.DirectionsWalk, contentDescription = null, tint = ink, modifier = Modifier.background(bg).padding(vertical = 3.dp).size(22.dp))
                    TripRowKind.BOARD -> Box(Modifier.size(28.dp).clip(CircleShape).background(line), contentAlignment = Alignment.Center) {
                        val fg = parseHexColor(row.step?.line?.textColorHex) ?: if (line.luminance() > 0.5f) Color(0xFF202124) else Color.White
                        Icon(transitModeIcon(row.step?.mode ?: TransitMode.GENERIC), contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
                    }
                    TripRowKind.ALIGHT -> Box(Modifier.size(node).clip(CircleShape).background(Color.White))
                    TripRowKind.RIDE -> Unit
                }
            }
        }
        Column(Modifier.weight(1f).padding(bottom = if (row.kind == TripRowKind.RIDE || row.kind == TripRowKind.BOARD) 4.dp else 14.dp)) {
            when (row.kind) {
                TripRowKind.ORIGIN, TripRowKind.DEST, TripRowKind.ALIGHT -> {
                    NameLine(row.title.orEmpty(), tripClock(row.time, use24), ink)
                    row.step?.takeIf { row.kind == TripRowKind.ALIGHT && it.mode == TransitMode.BIKE_SHARE }?.let { BikeShareStopCount(it, pickup = false, dim) }
                }
                TripRowKind.WALK -> WalkBody(row, ink, dim, onWalkDirections)
                TripRowKind.BOARD -> BoardBody(row, also, ink, dim, dark, crowding)
                TripRowKind.RIDE -> RideBody(row.step, ink, dim)
            }
        }
    }
}

private fun DrawScope.railSegment(color: Color, dotted: Boolean, y0: Float, y1: Float, bar: Float, dotDia: Float, dotPitch: Float) {
    val x = size.width / 2f
    if (dotted) drawLine(
        color, Offset(x, y0), Offset(x, y1), strokeWidth = dotDia, cap = StrokeCap.Round,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.1f, dotPitch), 0f),
    ) else drawLine(color, Offset(x, y0), Offset(x, y1), strokeWidth = bar)
}

/** The thin line above and below the walk and ride rows. */
@Composable
private fun RowDivider(dim: Color) = Box(Modifier.fillMaxWidth().height(1.dp).background(dim.copy(alpha = 0.35f)))

@Composable
private fun NameLine(name: String, time: String?, ink: Color) {
    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.Top) {
        Text(name, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium, color = ink, modifier = Modifier.weight(1f))
        if (time != null) Text(time, fontSize = 15.sp, color = ink, modifier = Modifier.padding(start = 12.dp, top = 3.dp))
    }
}

/** "Walk 7 min (500 m)" with the walking directions behind a chevron, then the wait for the vehicle. */
@Composable
private fun WalkBody(row: TripRow, ink: Color, dim: Color, onWalkDirections: suspend (LatLng, LatLng) -> List<String>) {
    val s = row.step ?: return
    val from = s.walkFrom
    val to = s.walkTo
    val canOpen = from != null && to != null
    // Keyed to the leg's endpoints: another itinerary's walk at this row starts closed and unfetched.
    var open by remember(from, to) { mutableStateOf(false) }
    var steps by remember(from, to) { mutableStateOf<List<String>?>(null) }
    if (open && canOpen) LaunchedEffect(from, to) { if (steps == null) steps = onWalkDirections(from!!, to!!) }
    val dur = tripDurationLabel(s.durationText).orEmpty()
    val dist = s.distanceText?.let(::transitDistanceText)
    // "Walk 2 min (70 m), then wait for up to 4 min" on one line; a change of vehicle inside a station has no distance.
    val walkText = if (dist != null) stringResource(R.string.transit_trip_walk_dist, dur, dist) else stringResource(R.string.transit_trip_walk_about, dur)
    val text = row.waitMin?.let { stringResource(R.string.transit_trip_walk_then_wait, walkText, it) } ?: walkText
    RowDivider(dim)
    Row(
        Modifier.fillMaxWidth().then(if (canOpen) Modifier.dpadHighlight(RoundedCornerShape(8.dp)).clickable { open = !open } else Modifier).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, fontSize = 16.sp, color = ink, modifier = Modifier.weight(1f))
        if (canOpen) Icon(if (open) Sym.ExpandLess else Sym.ChevronRight, contentDescription = stringResource(R.string.place_show_steps), tint = dim, modifier = Modifier.size(22.dp))
    }
    RowDivider(dim)
    if (open && canOpen) Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        when (val list = steps) {
            null -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else -> list.forEach { Text("•  $it", fontSize = 13.sp, color = dim) }
        }
    }
}

/** The boarding stop: its name, the line chip with its headsign, the status, and the big departure time on the right. */
@Composable
private fun BoardBody(row: TripRow, also: List<TransitItinerary>, ink: Color, dim: Color, dark: Boolean, crowding: TransitCrowding? = null) {
    val s = row.step ?: return
    val use24 = Clock24.on.value
    val (face, meridiem) = splitClockText(tripClock(row.time, use24))
    val live = s.delayText != null || s.boardStop?.realtime == true
    val late = s.delayText?.endsWith("late") == true
    Text(row.title.orEmpty(), fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium, color = ink, modifier = Modifier.padding(top = 10.dp))
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                s.line?.let { GLinePill(it, dark) }
                s.headsign?.let { Text(it, fontSize = 16.sp, color = ink, maxLines = 2, modifier = Modifier.weight(1f, fill = false)) }
            }
            if (s.mode != TransitMode.BIKE_SHARE) Text(
                s.delayText ?: stringResource(if (live) R.string.place_transit_live else R.string.place_transit_scheduled),
                fontSize = 16.sp,
                color = if (late) SheetPalette.TrafficRed else if (live) SheetPalette.statusGreen(dark) else dim,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(face, fontSize = 28.sp, lineHeight = 30.sp, fontWeight = FontWeight.Medium, color = ink)
            if (meridiem != null) Text(meridiem, fontSize = 14.sp, color = dim)
        }
    }
    if (s.mode == TransitMode.BIKE_SHARE) BikeShareStopCount(s, pickup = true, dim)
    if (crowding != null) OnBoardBlock(crowding, dark, ink)
    val alsoTimes = alsoAtTimes(also, use24)
    if (alsoTimes.isNotEmpty()) {
        val times = alsoTimes.joinToString(", ")
        Text(stringResource(R.string.transit_trip_also_at, times), fontSize = 14.sp, color = dim, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
    }
}

/** "Ride 5 stops (7 min)": the expander over the in-between stops. */
@Composable
private fun RideBody(s: TransitStep?, ink: Color, dim: Color) {
    s ?: return
    if (s.mode == TransitMode.BIKE_SHARE) { BikeShareRideSteps(s, tripDurationLabel(s.durationText).orEmpty(), dim); return }
    val use24 = Clock24.on.value
    var open by remember(s) { mutableStateOf(false) }
    val dur = tripDurationLabel(s.durationText)
    val stops = s.numStops?.let { pluralStringResource(R.plurals.place_transit_stops, it, it) }
    val canOpen = s.intermediateStops.isNotEmpty()
    RowDivider(dim)
    Row(
        Modifier.fillMaxWidth().then(if (canOpen) Modifier.dpadHighlight(RoundedCornerShape(8.dp)).clickable { open = !open } else Modifier).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (canOpen) Icon(if (open) Sym.ExpandLess else Sym.ExpandMore, contentDescription = stringResource(R.string.place_show_steps), tint = ink, modifier = Modifier.padding(end = 12.dp).size(22.dp))
        val label = when {
            stops != null && dur != null -> stringResource(R.string.transit_trip_ride, stops, dur)
            else -> (stops ?: dur)?.let { stringResource(R.string.transit_trip_ride_time, it) } ?: ""
        }
        Text(label, fontSize = 16.sp, color = ink)
    }
    if (!open) RowDivider(dim)
    if (open && canOpen) Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        s.intermediateStops.forEach { st ->
            Row(verticalAlignment = Alignment.Top) {
                Text(st.name, fontSize = 15.sp, color = ink, modifier = Modifier.weight(1f))
                tripClock(st.timeText, use24)?.let { Text(it, fontSize = 14.sp, color = dim, modifier = Modifier.padding(start = 12.dp)) }
            }
        }
    }
}
