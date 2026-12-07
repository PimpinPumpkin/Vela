package app.vela.ui

import android.content.Context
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
import app.vela.ui.icons.Sym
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

/** What the card shows of a drive, so it recomposes only when one of these changes. */
private data class CarPhoneTurn(val maneuver: Maneuver?, val distanceM: Double, val text: String, val offRoute: Boolean)

/**
 * The card in the map's place while [CarPhoneMap.held]: "Vela is on your car screen", the drive's
 * next turn in large type, and "Show map here". It draws only when its text changes: the
 * distance's rounded steps, at most about once a second.
 */
@Composable
fun CarPhoneCard(vm: MapViewModel) {
    val turnFlow = remember(vm) {
        vm.state.map { s ->
            if (!s.navigating) null else {
                val m = s.activeRoute?.maneuvers?.getOrNull(s.nav.stepIndex)
                CarPhoneTurn(m, s.nav.distanceToNextManeuver, app.vela.core.util.RoadNameShort.inText(s.maneuverText, m?.road), s.nav.offRoute)
            }
        }.distinctUntilChanged { a, b ->
            a?.maneuver === b?.maneuver && a?.text == b?.text && a?.offRoute == b?.offRoute &&
                (a == null || b == null || formatDistance(a.distanceM) == formatDistance(b.distanceM))
        }
    }
    val turn by turnFlow.collectAsStateWithLifecycle(null)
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
                if (m != null) {
                    Icon(
                        if (app.vela.ui.nav.isRoundabout(m.type)) app.vela.ui.nav.rememberRoundaboutGlyph(m.roundabout)
                        else app.vela.ui.nav.maneuverIcon(m.type),
                        contentDescription = null,
                        tint = onColor,
                        modifier = Modifier.size(112.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Text(
                    if (t.offRoute) stringResource(R.string.nav_rerouting) else formatDistance(t.distanceM),
                    color = onColor,
                    fontSize = 48.sp,
                    lineHeight = 52.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    t.text,
                    color = soft,
                    fontSize = 24.sp,
                    lineHeight = 30.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(36.dp))
            Button(
                onClick = { CarPhoneMap.showHere() },
                shape = CircleShape,
                modifier = Modifier.focusRequester(rememberDpadAutoFocus()).dpadHighlight(CircleShape),
            ) { Text(stringResource(R.string.car_phone_show_map)) }
        }
    }
}
