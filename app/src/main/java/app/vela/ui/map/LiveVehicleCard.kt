package app.vela.ui.map

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.ui.CyberFocus
import app.vela.ui.CyberGeo
import app.vela.ui.FocusStylePref
import app.vela.ui.LiveVehicles
import app.vela.ui.SheetPalette
import app.vela.ui.VehicleFocus
import app.vela.ui.formatSpeed
import app.vela.ui.icons.Sym
import kotlinx.coroutines.delay

/**
 * How much room the vehicle card takes at the bottom of the map, so the floating map buttons (my location, directions,
 * scale bar, attribution) stand above it, never under it. [liftDp] is the
 * card's own height plus the gap, 0 when no card is up; MapScreen adds it to its chrome lift.
 */
internal object VehicleCardInset {
    private val heightDp = androidx.compose.runtime.mutableFloatStateOf(0f)
    const val GAP_DP = 16f

    /** The extra bottom lift the map chrome needs now (a snapshot read: recomposes the reader when the card appears, grows or goes). */
    fun liftDp(): Float = heightDp.floatValue.let { if (it > 0f) it + GAP_DP else 0f }

    /** How far the map's bottom controls stand up: over the minimized results, and over the card. Worked out here because MapScreen has room for no more. */
    fun chromeLift(resultsMinimized: Boolean): androidx.compose.ui.unit.Dp = (if (resultsMinimized) 76f else 0f).plus(liftDp()).dp

    internal fun report(h: Float) { if (h == 0f || Math.abs(heightDp.floatValue - h) >= 0.5f) heightDp.floatValue = h }
}

/** A modifier that measures the card and keeps [VehicleCardInset] in step; the inset is cleared when the card leaves. */
@Composable
private fun cardHeightModifier(): Modifier {
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { VehicleCardInset.report(0f) } }
    return Modifier.onSizeChanged { VehicleCardInset.report(it.height / density) }
}

/** Reads the picked vehicle, its focus state and Follow, and shows the card; nothing when none is picked. */
@Composable
internal fun LiveVehicleCardHost() {
    val sel by LiveVehicles.selection.collectAsState()
    val focus by VehicleFocus.state.collectAsState()
    val following by LiveVehicles.following.collectAsState()
    val cyber = FocusStylePref.cyber.value
    val ctx = LocalContext.current
    val s = sel ?: return
    if (app.vela.ui.PipMode.active.value) return
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        LiveVehicleCard(
            sel = s,
            focus = focus?.takeIf { it.vid == s.id },
            following = following,
            onFollow = { LiveVehicles.setFollowing(!following) },
            onClose = { LiveVehicles.clearSelection() },
            cyber = cyber,
            onToggleStyle = { FocusStylePref.set(ctx, !cyber) },
        )
    }
}

/**
 * The card of the picked vehicle: the line in its color, where it is headed, live or timetable, the next three
 * stops with their times, a style button and a Follow button. [cyber] draws it black and monospace ([CyberVehicleCard]).
 */
@Composable
internal fun LiveVehicleCard(
    sel: LiveVehicles.SelectedVehicle,
    focus: VehicleFocus.FocusState?,
    following: Boolean,
    onFollow: () -> Unit,
    onClose: () -> Unit,
    cyber: Boolean = false,
    onToggleStyle: () -> Unit = {},
) {
    val dark = app.vela.ui.theme.isAppInDarkTheme()
    val head = focus?.headsign?.takeIf { it.isNotBlank() } ?: sel.dest
    val destLine = if (sel.transit && head.isNotBlank()) stringResource(R.string.live_vehicle_to, head) else head
    val status = when {
        !sel.realTime -> stringResource(R.string.live_vehicle_scheduled)
        sel.delayMin == null -> stringResource(R.string.live_vehicle_live)
        sel.delayMin > 0 -> stringResource(R.string.live_vehicle_live) + " · " + stringResource(R.string.live_vehicle_min_late, sel.delayMin)
        sel.delayMin < 0 -> stringResource(R.string.live_vehicle_live) + " · " + stringResource(R.string.live_vehicle_min_early, -sel.delayMin)
        else -> stringResource(R.string.live_vehicle_live) + " · " + stringResource(R.string.live_vehicle_on_time)
    }
    val cardBg = SheetPalette.bg(dark)
    val lineColor = runCatching { Color(android.graphics.Color.parseColor(sel.color)) }
        .getOrNull()?.takeIf { app.vela.ui.contrast(it, cardBg) >= 3f } // the rule for large text
        ?: SheetPalette.ink(dark)
    val title = sel.line.ifBlank { destLine }.ifBlank { status }
    val sub = if (sel.line.isNotBlank() && destLine.isNotBlank()) destLine else null
    // The stop times tick on their own clock: a minute count read a minute ago must not stay on the card.
    val nowS by produceState(System.currentTimeMillis() / 1000) {
        while (true) { delay(15_000); value = System.currentTimeMillis() / 1000 }
    }
    val next = remember(focus?.route, nowS) { focus?.route?.let { VehicleFocus.nextStops(it.stops, nowS) }.orEmpty() }
    val ctx = LocalContext.current
    val clock = remember(ctx) { android.text.format.DateFormat.getTimeFormat(ctx) }
    if (cyber) {
        CyberVehicleCard(sel, focus, head, status, following, onFollow, onClose, onToggleStyle)
        return
    }
    Card(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp).then(cardHeightModifier()),
        colors = CardDefaults.cardColors(containerColor = cardBg),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.SemiBold, color = lineColor)
                    if (sub != null) {
                        Text(sub, style = MaterialTheme.typography.bodySmall, color = SheetPalette.dim(dark))
                    }
                    Text(
                        status,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (sel.realTime) SheetPalette.statusGreen(dark) else SheetPalette.dim(dark),
                    )
                }
                TextButton(onClick = onClose) { Text(stringResource(R.string.mapscreen_dismiss)) }
            }
            if (next.isNotEmpty()) {
                Text(
                    stringResource(R.string.live_vehicle_next_stops),
                    style = MaterialTheme.typography.labelMedium,
                    color = SheetPalette.dim(dark),
                    modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
                )
                for (stop in next) {
                    val t = stop.timeS ?: continue
                    val mins = Math.ceil((t - nowS) / 60.0).toInt()
                    val whenText = when {
                        mins <= 0 -> stringResource(R.string.live_vehicle_now)
                        mins < 60 -> stringResource(R.string.live_vehicle_in_min, mins)
                        else -> clock.format(java.util.Date(t * 1000))
                    }
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            stop.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = SheetPalette.ink(dark), style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(whenText, color = SheetPalette.dim(dark), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                StyleToggle(onToggleStyle, SheetPalette.ink(dark))
                if (following) {
                    Button(onClick = onFollow) { Text(stringResource(R.string.live_vehicle_following)) }
                } else {
                    OutlinedButton(onClick = onFollow) { Text(stringResource(R.string.live_vehicle_follow)) }
                }
            }
        }
    }
}

/** The Normal/Cyber switch beside Follow on both cards; the choice is remembered (FocusStylePref). */
@Composable
private fun StyleToggle(onClick: () -> Unit, tint: Color) {
    IconButton(onClick = onClick) {
        Icon(Sym.Palette, contentDescription = stringResource(R.string.live_vehicle_style_toggle), tint = tint)
    }
}

private val HudCyan = Color(0xFF00E5FF)
private val HudInk = Color(0xFFE8FFFF)
private val HudDim = Color(0xFF7FC8D4)

/**
 * The card in the Cyber style: black, a thin cyan rule across the top, monospace. "LINE -> HEADSIGN", the
 * next stop with a countdown that ticks every second, the two after it, speed and delay, an
 * outlined cyan Follow and the style button.
 */
@Composable
private fun CyberVehicleCard(
    sel: LiveVehicles.SelectedVehicle,
    focus: VehicleFocus.FocusState?,
    head: String,
    status: String,
    following: Boolean,
    onFollow: () -> Unit,
    onClose: () -> Unit,
    onToggleStyle: () -> Unit,
) {
    val mono = FontFamily.Monospace
    // One tick a second: the countdown, and the speed the overlay's estimate has by then.
    val nowS by produceState(System.currentTimeMillis() / 1000) {
        while (true) { delay(1_000); value = System.currentTimeMillis() / 1000 }
    }
    val next = remember(focus?.route, nowS / 15) { focus?.route?.let { VehicleFocus.nextStops(it.stops, nowS, 3) }.orEmpty() }
    val title = sel.line.ifBlank { head }
    val headline = if (sel.line.isNotBlank() && head.isNotBlank()) title + " \u2192 " + head else title.ifBlank { status }
    val speed = LiveVehicles.pickedSpeedMps.takeIf { !it.isNaN() } ?: CyberFocus.speedMps
    val speedText = if (speed.isNaN() || speed < 0.5) null else formatSpeed(speed.toFloat()).let { "${it.first} ${it.second}" }
    val rule = listOfNotNull(speedText, status.uppercase()).joinToString("  \u00B7  ")
    Card(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp).then(cardHeightModifier()),
        shape = RoundedCornerShape(6.dp),
        colors = CardDefaults.cardColors(containerColor = Color.Black),
        border = BorderStroke(1.dp, HudCyan.copy(alpha = 0.35f)),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().height(2.dp).background(HudCyan))
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        headline, Modifier.weight(1f), fontFamily = mono, fontWeight = FontWeight.Bold, fontSize = 15.sp,
                        color = HudInk, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(onClick = onClose) { Text(stringResource(R.string.mapscreen_dismiss), fontFamily = mono, color = HudDim) }
                }
                val first = next.firstOrNull()
                if (first != null) {
                    val sec = (first.timeS ?: nowS) - nowS
                    Text(
                        stringResource(R.string.live_vehicle_cyber_next, first.name, CyberGeo.countdown(sec)),
                        Modifier.padding(top = 8.dp), fontFamily = mono, fontSize = 13.sp, color = HudCyan, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (next.size > 1) {
                        Text(
                            stringResource(R.string.live_vehicle_cyber_then, next.drop(1).joinToString(" \u00B7 ") { it.name }),
                            Modifier.padding(top = 2.dp), fontFamily = mono, fontSize = 12.sp, color = HudDim, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(rule, Modifier.padding(top = 6.dp), fontFamily = mono, fontSize = 12.sp, color = if (sel.realTime) HudInk else HudDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    StyleToggle(onToggleStyle, HudCyan)
                    OutlinedButton(
                        onClick = onFollow,
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(if (following) 2.dp else 1.dp, HudCyan),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = HudCyan, containerColor = if (following) HudCyan.copy(alpha = 0.16f) else Color.Transparent),
                    ) {
                        Text(
                            stringResource(if (following) R.string.live_vehicle_following else R.string.live_vehicle_follow).uppercase(),
                            fontFamily = mono, fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}
