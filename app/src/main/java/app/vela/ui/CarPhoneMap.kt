package app.vela.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vela.R
import app.vela.car.CarBridge
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.nav.CardSteps
import app.vela.ui.icons.Sym
import app.vela.ui.map.MapUiState
import app.vela.ui.map.MapViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The phone's map while a car screen is up (SPEC 10.6, The phone while a car is connected). As
 * Android Auto and CarPlay apps do, the phone draws no map then: [held] takes the map screen out
 * of composition, so its MapView is destroyed and none of its frame loops runs, and [CarPhoneCard]
 * stands in its place. "Show map here" brings the map back for the rest of that car session;
 * Settings > Android Auto > Show the map on the phone too ([alwaysOn]) keeps it every time. The
 * map comes back by itself when the session ends.
 */
object CarPhoneMap {
    /** Settings > Android Auto, off by default: the phone keeps its map beside the car's. */
    val alwaysOn = mutableStateOf(false)

    // The car session (CarBridge.session) in which "Show map here" was tapped; 0 for none.
    private val shownIn = mutableIntStateOf(0)

    fun init(context: Context) {
        alwaysOn.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        alwaysOn.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    /** "Show map here": the map until this car session ends. */
    fun showHere() { shownIn.intValue = CarBridge.session }

    /** Whether the phone's map is off: a car session is up, and neither the switch nor "Show map
     *  here" in this session keeps it. [live] is [CarBridge.liveState], read by the caller. */
    fun held(live: Boolean): Boolean = live && !alwaysOn.value && shownIn.intValue != CarBridge.session

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    const val KEY = "car_phone_map"
}

/** What the card shows of a drive. It leads as the phone's turn card does ([CardSteps.lead]): off
 *  the route why, with no turn; away from a GPX track the way to it; while the next step waits
 *  for the stop before it, the stop; else the next turn. */
internal data class CarPhoneTurn(val lead: CardSteps.Lead, val maneuver: Maneuver?, val text: String) {
    /** The card's content with its distances as they read, so it recomposes only when that changes. */
    fun shown(): List<Any?> {
        val off = lead as? CardSteps.Lead.Off
        return listOf(lead::class, off?.why, off?.back?.side, off?.back?.meters?.let(::formatDistance), lead.meters?.let(::formatDistance), text)
    }
}

/** What the card shows for [s]: nothing outside a drive. A street in a script the app's language
 *  cannot read shows its Latin name, as on the turn card ([app.vela.ui.nav.DriveNames]).
 *  [stopLabel] is the drive's next stop's name, as the turn card reads it. */
internal fun carPhoneTurn(s: MapUiState, stopLabel: String? = app.vela.ui.nav.NavLegFigures.leg.value?.stop?.label): CarPhoneTurn? {
    if (!s.navigating) return null
    val lead = CardSteps.lead(s.nav, stopLabel)
    val m = if (lead is CardSteps.Lead.Step) s.activeRoute?.maneuvers?.getOrNull(s.nav.stepIndex)?.let { app.vela.ui.nav.DriveNames.step(it, s.roadNameLatin) } else null
    val said = app.vela.ui.nav.DriveNames.text(s.maneuverText, s.roadNameLatin)
    val text = when (lead) {
        is CardSteps.Lead.Off -> ""
        is CardSteps.Lead.ToTrack -> said
        is CardSteps.Lead.Stop -> lead.label
        is CardSteps.Lead.Step -> app.vela.core.util.RoadNameShort.inText(said, m?.road)
    }
    return CarPhoneTurn(lead, m, text)
}

/**
 * The card in the map's place while [CarPhoneMap.held]: "Vela is on your car screen", the drive's
 * next turn in large type, and "Show map here". It draws only when its text changes: the
 * distance's rounded steps, at most about once a second. Back during a drive asks to end it, as on
 * the map; with no drive it goes to the system, as on the bare map. [backActive] is false while
 * Settings is over the card, whose own Back comes first.
 */
@Composable
fun CarPhoneCard(vm: MapViewModel, backActive: Boolean) {
    val turnFlow = remember(vm) {
        vm.state.map { carPhoneTurn(it) }.distinctUntilChanged { a, b -> a?.maneuver === b?.maneuver && a?.shown() == b?.shown() }
    }
    val turn by turnFlow.collectAsStateWithLifecycle(null)
    // MapScreen's Back during a drive: always ask first, since a Back swipe is easy to make by
    // accident. A card composed while Settings is open registers after Settings' own handler and
    // would come first, so it stands down while Settings is over it.
    val navigating = turn != null
    var confirmEnd by remember(navigating) { mutableStateOf(false) }
    BackHandler(enabled = navigating && backActive) { confirmEnd = true }
    if (confirmEnd && navigating) {
        VelaDialog(
            onDismissRequest = { confirmEnd = false },
            title = stringResource(R.string.nav_end_confirm_title),
            confirmText = stringResource(R.string.nav_end_confirm_end),
            onConfirm = { confirmEnd = false; vm.stopNav() },
            dismissText = stringResource(R.string.nav_end_confirm_keep),
            onDismiss = { confirmEnd = false },
            text = { Text(stringResource(R.string.nav_end_confirm_body)) },
        )
    }
    val onColor = MaterialTheme.colorScheme.onSurface
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).systemBarsPadding(),
        contentAlignment = Alignment.Center,
    ) {
        // A drive's mini map open when the car connects stays open (MainActivity opens none while
        // a car is up), and the whole card does not fit its window.
        if (PipMode.active.value) CarPhonePip(turn) else Column(
            Modifier.padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(Sym.DirectionsCar, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.car_phone_title),
                style = MaterialTheme.typography.titleLarge,
                color = onColor,
                textAlign = TextAlign.Center,
            )
            val t = turn
            if (t != null) {
                Spacer(Modifier.height(36.dp))
                val glyph = carTurnGlyph(t)
                if (glyph != null) {
                    Icon(glyph, contentDescription = null, tint = onColor, modifier = Modifier.size(112.dp))
                    Spacer(Modifier.height(8.dp))
                }
                Text(
                    carTurnHead(t),
                    color = onColor,
                    fontSize = 48.sp,
                    lineHeight = 52.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    carTurnUnder(t, t.text),
                    color = soft,
                    fontSize = 24.sp,
                    lineHeight = 30.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(36.dp))
            DpadRingBox(CircleShape) {
                Button(
                    onClick = { CarPhoneMap.showHere() },
                    shape = CircleShape,
                    modifier = Modifier.focusRequester(rememberDpadAutoFocus()),
                ) { Text(stringResource(R.string.car_phone_show_map)) }
            }
        }
    }
}

/**
 * The card in a picture-in-picture window, a few hundred pixels across, whose content takes no
 * taps: the car glyph, then the turn as the card shows it, smaller, under the road the turn enters
 * as the mini map names it ([app.vela.ui.map.pipRoad]); with no drive the car glyph and the title.
 * No "Show map here": opening the window shows the whole card and its button.
 */
@Composable
private fun CarPhonePip(t: CarPhoneTurn?) {
    val onColor = MaterialTheme.colorScheme.onSurface
    Column(
        Modifier.fillMaxSize().padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Sym.DirectionsCar,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(if (t == null) 36.dp else 20.dp),
        )
        if (t == null) {
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.car_phone_title),
                style = MaterialTheme.typography.titleSmall,
                color = onColor,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Spacer(Modifier.height(4.dp))
            val glyph = carTurnGlyph(t)
            if (glyph != null) Icon(glyph, contentDescription = null, tint = onColor, modifier = Modifier.size(44.dp))
            Text(
                carTurnHead(t),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = onColor,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // Last, and given what height is left, so a large font cuts it short instead of
            // pushing the turn out of the window.
            Text(
                carTurnUnder(t, t.maneuver?.let { app.vela.ui.map.pipRoad(it) } ?: t.text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}

/** The card's glyph: off the route why, away from a GPX track the departure, before a stop the
 *  arrival, else the turn. */
@Composable
private fun carTurnGlyph(t: CarPhoneTurn): androidx.compose.ui.graphics.vector.ImageVector? {
    val m = t.maneuver
    val off = t.lead as? CardSteps.Lead.Off
    return when {
        off != null -> if (off.why == CardSteps.OffLine.NO_SIGNAL) Sym.PublicOff else Sym.Refresh
        t.lead is CardSteps.Lead.ToTrack -> app.vela.ui.nav.maneuverIcon(ManeuverType.DEPART)
        t.lead is CardSteps.Lead.Stop -> app.vela.ui.nav.maneuverIcon(ManeuverType.ARRIVE)
        m == null -> null
        app.vela.ui.nav.isRoundabout(m.type) -> app.vela.ui.nav.rememberRoundaboutGlyph(m.roundabout)
        else -> app.vela.ui.nav.maneuverIcon(m.type)
    }
}

/** The card's large line: the distance, or off the route why. */
@Composable
private fun carTurnHead(t: CarPhoneTurn): String = when ((t.lead as? CardSteps.Lead.Off)?.why) {
    CardSteps.OffLine.NO_SIGNAL -> stringResource(R.string.nav_no_signal)
    CardSteps.OffLine.REROUTING -> stringResource(R.string.nav_rerouting)
    null -> formatDistance(t.lead.meters ?: 0.0)
}

/** The line under it: off the route where the route is, else [text]. */
@Composable
private fun carTurnUnder(t: CarPhoneTurn, text: String): String {
    val back = (t.lead as? CardSteps.Lead.Off)?.back
    return if (back != null) stringResource(app.vela.ui.nav.backToRouteRes(back.side), formatDistance(back.meters)) else text
}
