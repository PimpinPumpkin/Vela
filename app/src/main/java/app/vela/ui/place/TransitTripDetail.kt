package app.vela.ui.place

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.graphics.drawscope.DrawScope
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
import app.vela.ui.icons.SymOutlined
import androidx.compose.foundation.Canvas
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp

// A transit trip's own page (SPEC 8): the chain and a close button on top, then one vertical timeline, a dotted rail for walking
// and each ride in its line's own color. The body starts 20 dp in, so the rail's middle is 12 dp from it and the texts are 44 dp from it.
private val RAIL_W = 44.dp
private val RAIL_X = 12.dp
private val BAR = 18.3.dp
private val DOT = 9.1.dp
private val DOT_PITCH = 18.3.dp
private val STOP_NODE = 12.5.dp
private val STOP_BLUE = Color(0xFF4285F4)
private fun railDotColor(dark: Boolean) = if (dark) Color(0xFFCCD5D9) else Color(0xFFD0D9DD)

/** Air over a row's stop name: the first stands clear of the header, a stop after a ride clear of the ride row's rule, one after a walk needs none. */
internal fun stopTopDp(kind: TripRowKind, prev: TripRowKind?): Float = when {
    kind == TripRowKind.ORIGIN -> 21f
    prev == TripRowKind.WALK -> if (kind == TripRowKind.BOARD) 8f else 3f
    else -> 16.5f
}

/** The page's colors and measures. */
private object TripLook {
    fun chip(dark: Boolean) = if (dark) Color(0xFF303030) else Color(0xFFF2F2F2)
    /** Second lines: fare, agency, status. */
    fun fine(dark: Boolean) = if (dark) Color(0xFF9AA0A6) else Color(0xFF70757A)
    fun title(dark: Boolean) = if (dark) Color.White else Color(0xFF202124)
    fun rowInk(dark: Boolean) = if (dark) Color(0xFFE8EAED) else Color(0xFF3C4043)
    fun accent(dark: Boolean) = if (dark) Color(0xFF58B9CA) else Color(0xFF007B8B)
    fun rule(dark: Boolean) = if (dark) Color(0xFF5F6368) else Color(0xFFDADCE0)
    val CHIP_CORNER = 8.dp
    val PILL_ICON = 17.7.dp

    /** How full a train is: three people, the first in the full ink (own drawing). */
    val Crowd: androidx.compose.ui.graphics.vector.ImageVector by lazy {
        androidx.compose.ui.graphics.vector.ImageVector.Builder(name = "Trip.Crowd", defaultWidth = 29.dp, defaultHeight = 16.5.dp, viewportWidth = 29f, viewportHeight = 16.5f)
            .apply {
                CROWD_PATHS.forEach { addPath(pathData = androidx.compose.ui.graphics.vector.addPathNodes(it), fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) }
            }
            .build()
    }
}

private object TripType {
    val body: TextStyle @Composable get() = MaterialTheme.typography.bodyLarge.copy(fontSize = 14.sp, lineHeight = 22.9.sp, letterSpacing = 0.sp)
    val fine: TextStyle @Composable get() = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp, letterSpacing = 0.1.sp)
    val button: TextStyle @Composable get() = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium)
    val barTitle: TextStyle @Composable get() = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp, lineHeight = 26.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium)
    val line: TextStyle @Composable get() = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp)
    val stop: TextStyle @Composable get() = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 25.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium)
    val chip: TextStyle @Composable get() = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium)
}

/** The disc a ride starts from on the timeline: white by day, with a soft shadow on the line's bar, the vehicle on it. */
@Composable
private fun BoardingNode(vehicle: androidx.compose.ui.graphics.vector.ImageVector, dark: Boolean) {
    Box(
        Modifier.requiredSize(24.5.dp).shadow(2.dp, CircleShape).background(if (dark) Color(0xFF303134) else Color.White, CircleShape),
        contentAlignment = Alignment.Center,
    ) { Icon(vehicle, contentDescription = null, tint = TripLook.rowInk(dark), modifier = Modifier.size(16.dp)) }
}

/** The pin at the end of a trip: a round head that runs out into a point, lighter at the top (own drawing). */
@Composable
private fun TripPin(modifier: Modifier = Modifier) {
    Canvas(modifier.requiredSize(24.dp, 41.7.dp)) {
        scale(size.width / 42f, pivot = Offset.Zero) {
            val pin = Path().apply {
                moveTo(0f, 21f)
                arcTo(androidx.compose.ui.geometry.Rect(0f, 0f, 42f, 42f), 180f, 180f, false)
                cubicTo(42f, 30f, 21f, 48f, 21.4f, 73f)
                lineTo(20.6f, 73f)
                cubicTo(21f, 48f, 0f, 30f, 0f, 21f)
                close()
            }
            drawPath(pin, Brush.verticalGradient(0f to Color(0xFFF47569), 0.5f to Color(0xFFF15C53), 0.82f to Color(0xFFED4940), 1f to Color(0xFFAF362D), startY = 0f, endY = 73f))
            drawPath(pin, Color(0x99A0332B), style = Stroke(1.6f)) // the darker rim
            drawCircle(Color(0xFF822019), 7.5f, Offset(21f, 21f))
        }
    }
}

private val CROWD_PATHS = listOf(
    "M4.01,4.01C4.01,1.8 5.8,0.01 8.01,0.01C10.22,0.01 12.01,1.8 12.01,4.01C12.01,6.22 10.22,8.01 8.01,8.01C5.8,8.01 4.01,6.22 4.01,4.01ZM0.02,16.12V12.76" +
    "C0.02,10.65 3.62,9.24 8.01,9.24C12.4,9.24 16,10.65 16,12.76V16.12Z",
    "M12.71,7.8C13.12,7.94 13.55,8.01 14,8.01C16.21,8.01 18,6.22 18,4.01C18,1.8 16.21,0.01 14,0.01C13.55,0.01 13.12,0.08 12.71,0.22" +
    "C13.55,1.26 14.05,2.58 14.05,4.01C14.05,5.44 13.55,6.76 12.71,7.8ZM18.04,16.12L21.99,16.12L21.99,12.76C21.99,10.93 19.29,9.63 15.7,9.31" +
    "C17.11,10.23 18.04,11.4 18.04,12.76L18.04,16.12ZM18.7,7.8C19.11,7.94 19.54,8.01 19.99,8.01C22.2,8.01 23.99,6.22 23.99,4.01" +
    "C23.99,1.8 22.2,0.01 19.99,0.01C19.54,0.01 19.11,0.08 18.7,0.22C19.54,1.26 20.04,2.58 20.04,4.01C20.04,5.44 19.54,6.76 18.7,7.8ZM24.03,16.12" +
    "L27.98,16.12L27.98,12.76C27.98,10.93 25.28,9.63 21.69,9.31C23.1,10.23 24.03,11.4 24.03,12.76L24.03,16.12Z",
)

/** The pinned top of the detail page: the chain of walks and lines, and the button that returns to the list. */
@Composable
internal fun TransitDetailHeader(t: TransitItinerary, dark: Boolean, ink: Color, dim: Color, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { TransitChain(t, ink, dim, dark) }
        Box(
            Modifier.padding(start = 8.dp, end = 12.dp).size(32.dp).clip(CircleShape).background(TripLook.chip(dark))
                .dpadHighlight(CircleShape).clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) { Icon(Sym.Close, contentDescription = stringResource(R.string.settings_back), tint = ink, modifier = Modifier.size(21.7.dp)) }
    }
    Box(Modifier.bleed(20.dp, 8.dp).fillMaxWidth().height(0.6.dp).background(if (dark) Color(0xFF3C4043) else Color(0xFFDEDEDE)))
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
        // Google's page ends in plain rows between rules: the cost, Add to Calendar, Agency info in the middle. The payment and phone lines are Vela's.
        if (fare != null || agencyPhone != null || agencyName != null) {
            Column(Modifier.offset(x = (-4).dp).fillMaxWidth().padding(top = 28.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                fare?.let { Text(stringResource(R.string.transit_trip_cost, it), style = TripType.body, color = TripLook.fine(dark)) }
                payWith?.let { Text(stringResource(R.string.transit_trip_pay_with, it), style = TripType.body, color = TripLook.fine(dark)) }
                val phone = agencyPhone
                val info = listOfNotNull(agencyName, phone).joinToString("  ·  ")
                if (info.isNotEmpty()) Text(
                    info, style = TripType.body,
                    color = if (phone != null) TripLook.accent(dark) else TripLook.fine(dark),
                    modifier = if (phone != null) Modifier.dpadHighlight(RoundedCornerShape(6.dp)).clickable { runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.parse("tel:" + phone.filter { it.isDigit() || it == '+' }))) } } else Modifier,
                )
            }
        }
        val dest = rows.lastOrNull()?.title.orEmpty()
        TripEndRule(dark, 28.dp, side = 8.dp)
        if (t.departureEpochSec != null) {
            Row(
                Modifier.fillMaxWidth().height(48.dp).dpadHighlight(RoundedCornerShape(6.dp)).clickable { addTripToCalendar(context, t, dest) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(SymOutlined.Event, contentDescription = null, tint = TripLook.accent(dark), modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.transit_add_calendar), style = TripType.button, color = TripLook.accent(dark))
            }
            TripEndRule(dark, 0.dp)
        }
        if (fareUrl != null) {
            Box(
                Modifier.fillMaxWidth().height(53.dp).dpadHighlight(RoundedCornerShape(6.dp)).clickable {
                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(fareUrl))) }
                },
                contentAlignment = Alignment.Center,
            ) { Text(stringResource(R.string.transit_trip_agency_info), style = TripType.button, color = TripLook.accent(dark)) }
            TripEndRule(dark, 0.dp)
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun TripEndRule(dark: Boolean, above: Dp, side: Dp = 0.dp) = Box(Modifier.padding(top = above).bleed(20.dp - side, 20.dp - side).fillMaxWidth().height(1.dp).background(TripLook.rule(dark)))

/** "Add to Calendar": the phone's calendar opens on a new event with the trip's times; nothing is stored until the user saves it there. */
private fun addTripToCalendar(context: android.content.Context, t: TransitItinerary, dest: String) {
    val from = t.departureEpochSec ?: return
    runCatching {
        context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_INSERT, android.provider.CalendarContract.Events.CONTENT_URI)
                .putExtra(android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME, from * 1000L)
                .putExtra(android.provider.CalendarContract.EXTRA_EVENT_END_TIME, (t.arrivalEpochSec ?: from) * 1000L)
                .putExtra(android.provider.CalendarContract.Events.TITLE, dest)
                .putExtra(android.provider.CalendarContract.Events.EVENT_LOCATION, dest)
                .putExtra(android.provider.CalendarContract.Events.DESCRIPTION, tripShareText(t, dest, Clock24.on.value)),
        )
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
        Text(stringResource(R.string.transit_onboard), style = TripType.line, color = TripLook.title(dark))
        Row(
            Modifier.padding(top = 8.dp).height(32.dp).clip(RoundedCornerShape(TripLook.CHIP_CORNER)).background(TripLook.chip(dark)).padding(start = 8.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(TripLook.Crowd, contentDescription = null, tint = ink, modifier = Modifier.size(16.6.dp, 9.4.dp))
            Spacer(Modifier.width(6.dp))
            Text(label, style = TripType.chip, color = ink, maxLines = 1)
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
        Box(Modifier.weight(1f).align(Alignment.CenterVertically), contentAlignment = Alignment.CenterEnd) {
            Column(verticalArrangement = Arrangement.spacedBy(1.5.dp)) { // the two baselines 41 px apart
                tripDurationLabel(t.durationText)?.let { Text(barDuration(it), style = TripType.barTitle, color = ink) }
                val arrive = feedClock(t.arrivalEpochSec, t.arrivalText, Clock24.on.value, zone = arrivalZone(t))
                if (arrive != null) Text(arrive, style = TripType.line.copy(letterSpacing = 0.1.sp), color = dim)
            }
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
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick).padding(start = 12.dp, end = 16.dp), // Start 152 px, Save 151
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(TripLook.PILL_ICON))
        Spacer(Modifier.width(8.dp))
        Text(label, color = fg, style = TripType.chip, maxLines = 1)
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
    val dotted = railDotColor(dark)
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
    val top = stopTopDp(row.kind, prev).dp
    val nodeY = top + 12.5.dp // the middle of the stop's name
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(
            Modifier.width(RAIL_W).fillMaxHeight().drawBehind {
                // A walk's row has 24.5 dp over its rules and 17.5 under them, so its middle is not the row's.
                val ny = if (row.kind == TripRowKind.WALK) size.height / 2f + 3.5.dp.toPx() else if (centered) size.height / 2f else nodeY.toPx()
                // The bar runs 5 px past the last stop's node and ends round.
                val end = if (row.kind == TripRowKind.ALIGHT) ny + (STOP_NODE / 2f + 3.dp).toPx() else ny
                val clear = (if (row.kind == TripRowKind.WALK) 24.6.dp else 22.3.dp).toPx() // from a node's middle to the first dot's
                above?.let { (c, d) -> if (d) railDots(c, ny - clear, 0f) else railBar(c, 0f, end, roundEnd = row.kind == TripRowKind.ALIGHT) }
                below?.let { (c, d) -> if (d) railDots(c, ny + clear, size.height) else railBar(c, ny, size.height, roundEnd = false) }
            },
        ) {
            Box(
                Modifier.width(RAIL_X * 2).then(if (centered) Modifier.fillMaxHeight().padding(top = if (row.kind == TripRowKind.WALK) 7.dp else 0.dp) else Modifier.padding(top = nodeY - 12.dp).height(24.dp)),
                contentAlignment = Alignment.Center,
            ) {
                when (row.kind) {
                    // The pale halo, the white ring and the blue middle: 42, 23 and 19 px.
                    TripRowKind.ORIGIN -> Box(Modifier.size(24.dp).clip(CircleShape).background(if (dark) Color(0xFF42536D) else Color(0xFFD9E7FD)), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(13.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(11.dp).clip(CircleShape).background(if (dark) Color(0xFF1D75E8) else STOP_BLUE))
                        }
                    }
                    TripRowKind.DEST -> TripPin(Modifier.offset(y = 13.85.dp)) // its top 2 px over the name's
                    TripRowKind.WALK -> Icon(Sym.DirectionsWalk, contentDescription = null, tint = TripLook.rowInk(dark), modifier = Modifier.background(bg).padding(vertical = 6.dp).size(20.dp))
                    TripRowKind.BOARD -> BoardingNode(transitModeIcon(row.step?.mode ?: TransitMode.GENERIC), dark)
                    TripRowKind.ALIGHT -> Box(Modifier.size(STOP_NODE).clip(CircleShape).background(Color.White))
                    TripRowKind.RIDE -> Unit
                }
            }
        }
        Column(Modifier.weight(1f).padding(top = if (centered) 0.dp else top, bottom = if (row.kind == TripRowKind.BOARD) 16.dp else 2.dp)) {
            when (row.kind) {
                TripRowKind.ORIGIN, TripRowKind.DEST, TripRowKind.ALIGHT -> {
                    NameLine(row.title.orEmpty(), tripClock(row.time, use24), TripLook.title(dark))
                    row.step?.takeIf { row.kind == TripRowKind.ALIGHT && it.mode == TransitMode.BIKE_SHARE }?.let { BikeShareStopCount(it, pickup = false, dim) }
                }
                TripRowKind.WALK -> WalkBody(row, TripLook.title(dark), dim, onWalkDirections)
                TripRowKind.BOARD -> BoardBody(row, also, ink, dim, dark, crowding)
                TripRowKind.RIDE -> RideBody(row.step, TripLook.title(dark), dim)
            }
        }
    }
}

/** The dots of a walk, from the one nearest the node at [first] outward until their middle would pass [limit]; short rows have none. */
private fun DrawScope.railDots(color: Color, first: Float, limit: Float) {
    val step = DOT_PITCH.toPx() * if (limit < first) -1 else 1
    if (first < 0f || first > size.height) return
    var y = first
    while (if (step < 0) y >= limit else y <= limit) { drawCircle(color, DOT.toPx() / 2f, Offset(RAIL_X.toPx(), y)); y += step }
}

private fun DrawScope.railBar(color: Color, y0: Float, y1: Float, roundEnd: Boolean) {
    val x = RAIL_X.toPx()
    val bar = BAR.toPx()
    if (roundEnd) {
        drawLine(color, Offset(x, y0), Offset(x, y1 - bar / 2f), strokeWidth = bar)
        drawCircle(color, bar / 2f, Offset(x, y1 - bar / 2f))
    } else drawLine(color, Offset(x, y0), Offset(x, y1), strokeWidth = bar)
}

/** The thin line above and below the walk and ride rows. */
@Composable
private fun RowDivider() = Box(Modifier.fillMaxWidth().height(1.dp).background(TripLook.rule(app.vela.ui.theme.isAppInDarkTheme())))

@Composable
private fun NameLine(name: String, time: String?, ink: Color) {
    Row(verticalAlignment = Alignment.Top) {
        Text(name, style = TripType.stop, color = ink, modifier = Modifier.weight(1f))
        if (time != null) Text(time, style = TripType.line.copy(lineHeight = 25.sp), color = ink, modifier = Modifier.padding(start = 12.dp))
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
    Spacer(Modifier.height(24.5.dp))
    RowDivider()
    Row(
        Modifier.fillMaxWidth().then(if (canOpen) Modifier.dpadHighlight(RoundedCornerShape(8.dp)).clickable { open = !open } else Modifier).heightIn(min = 51.5.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = TripType.body.copy(lineHeight = 20.sp), color = ink, modifier = Modifier.weight(1f))
        if (canOpen) Icon(if (open) Sym.ExpandLess else Sym.ChevronRight, contentDescription = stringResource(R.string.place_show_steps), tint = TripLook.fine(app.vela.ui.theme.isAppInDarkTheme()), modifier = Modifier.size(23.4.dp))
    }
    RowDivider()
    Spacer(Modifier.height(17.5.dp))
    if (open && canOpen) Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        when (val list = steps) {
            null -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else -> list.forEach { Text("•  $it", style = TripType.fine, color = dim) }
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
    val fine = TripLook.fine(dark)
    Text(row.title.orEmpty(), style = TripType.stop, color = TripLook.title(dark))
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.5.dp)) {
                s.line?.let { GLinePill(it, dark) }
                s.headsign?.let { Text(it, style = TripType.body.copy(lineHeight = 20.sp), color = TripLook.rowInk(dark), maxLines = 2, modifier = Modifier.weight(1f, fill = false)) }
            }
            // Late and early in the list's colors; a plain "Live" is gray.
            if (s.mode != TransitMode.BIKE_SHARE) Text(
                s.delayText ?: stringResource(if (live) R.string.place_transit_live else R.string.place_transit_scheduled),
                style = TripType.line, color = if (late) (if (dark) Color(0xFFF28B82) else Color(0xFFD93025)) else fine,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(face, style = MaterialTheme.typography.titleLarge.copy(fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Normal), color = TripLook.title(dark), modifier = Modifier.offset(y = 1.2.dp))
            if (meridiem != null) Text(meridiem, style = TripType.fine.copy(fontSize = 11.sp, lineHeight = 14.sp), color = fine)
        }
    }
    if (s.mode == TransitMode.BIKE_SHARE) BikeShareStopCount(s, pickup = true, dim)
    if (crowding != null) OnBoardBlock(crowding, dark, ink)
    val alsoTimes = alsoAtTimes(also, use24)
    if (alsoTimes.isNotEmpty()) {
        val times = alsoTimes.joinToString(", ")
        val full = stringResource(R.string.transit_trip_also_at, times)
        Text(
            androidx.compose.ui.text.buildAnnotatedString {
                append(full)
                val at = full.indexOf(times)
                if (at >= 0) addStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Medium), at, at + times.length)
            },
            style = TripType.body, color = TripLook.title(dark), modifier = Modifier.padding(top = 16.dp),
        )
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
    RowDivider()
    Row(
        Modifier.fillMaxWidth().then(if (canOpen) Modifier.dpadHighlight(RoundedCornerShape(8.dp)).clickable { open = !open } else Modifier).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (canOpen) Icon(if (open) Sym.ExpandLess else Sym.ExpandMore, contentDescription = stringResource(R.string.place_show_steps), tint = ink, modifier = Modifier.padding(end = 4.dp).offset(x = (-6).dp).size(24.dp))
        val label = when {
            stops != null && dur != null -> stringResource(R.string.transit_trip_ride, stops, dur)
            else -> (stops ?: dur)?.let { stringResource(R.string.transit_trip_ride_time, it) } ?: ""
        }
        Text(label, style = TripType.body, color = ink)
    }
    if (!open) RowDivider()
    if (open && canOpen) Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        s.intermediateStops.forEach { st ->
            Row(verticalAlignment = Alignment.Top) {
                Text(st.name, style = TripType.body, color = ink, modifier = Modifier.weight(1f))
                tripClock(st.timeText, use24)?.let { Text(it, style = TripType.line, color = dim, modifier = Modifier.padding(start = 12.dp)) }
            }
        }
    }
}
