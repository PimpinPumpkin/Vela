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
 *  the route why, with no turn; away from a GPX track the way to it; else the next turn. */
internal data class CarPhoneTurn(val lead: CardSteps.Lead, val maneuver: Maneuver?, val text: String) {
    /** The card's content with its distances as they read, so it recomposes only when that changes. */
    fun shown(): List<Any?> {
        val off = lead as? CardSteps.Lead.Off
        return listOf(lead::class, off?.why, off?.back?.side, off?.back?.meters?.let(::formatDistance), lead.meters?.let(::formatDistance), text)
    }
}

/** What the card shows for [s]: nothing outside a drive. */
internal fun carPhoneTurn(s: MapUiState): CarPhoneTurn? {
    if (!s.navigating) return null
    val lead = CardSteps.lead(s.nav)
    val m = if (lead is CardSteps.Lead.Step) s.activeRoute?.maneuvers?.getOrNull(s.nav.stepIndex) else null
    val text = when (lead) {
        is CardSteps.Lead.Off -> ""
        is CardSteps.Lead.ToTrack -> s.maneuverText
        is CardSteps.Lead.Step -> app.vela.core.util.RoadNameShort.inText(s.maneuverText, m?.road)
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
        vm.state.map(::carPhoneTurn).distinctUntilChanged { a, b -> a?.maneuver === b?.maneuver && a?.shown() == b?.shown() }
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
        Column(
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
                val m = t.maneuver
                val off = t.lead as? CardSteps.Lead.Off
                val glyph = when {
                    off != null -> if (off.why == CardSteps.OffLine.NO_SIGNAL) Sym.PublicOff else Sym.Refresh
                    t.lead is CardSteps.Lead.ToTrack -> app.vela.ui.nav.maneuverIcon(ManeuverType.DEPART)
                    m == null -> null
                    app.vela.ui.nav.isRoundabout(m.type) -> app.vela.ui.nav.rememberRoundaboutGlyph(m.roundabout)
                    else -> app.vela.ui.nav.maneuverIcon(m.type)
                }
                if (glyph != null) {
                    Icon(glyph, contentDescription = null, tint = onColor, modifier = Modifier.size(112.dp))
                    Spacer(Modifier.height(8.dp))
                }
                Text(
                    when (off?.why) {
                        CardSteps.OffLine.NO_SIGNAL -> stringResource(R.string.nav_no_signal)
                        CardSteps.OffLine.REROUTING -> stringResource(R.string.nav_rerouting)
                        null -> formatDistance(t.lead.meters ?: 0.0)
                    },
                    color = onColor,
                    fontSize = 48.sp,
                    lineHeight = 52.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                val back = off?.back
                Text(
                    if (back != null) stringResource(app.vela.ui.nav.backToRouteRes(back.side), formatDistance(back.meters)) else t.text,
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
