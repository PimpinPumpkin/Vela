package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.LatLng
import app.vela.ui.Clock24
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.map.coversMap
import app.vela.ui.theme.isAppInDarkTheme

private val GO_BLUE = Color(0xFF4285F4)

/**
 * The started transit trip (SPEC 8): the current step, a bar with the End pill and the time
 * left over the arrival clock, a status strip with the next ride's live state, and the step timeline with a marker
 * on the current step. Tapping a timeline row jumps the guidance to that step. GPS auto-advance and the voice cues stay in `MapViewModel`.
 */
@Composable
internal fun TransitGoSheet(
    nav: app.vela.ui.map.TransitNavState,
    onNext: () -> Unit,
    onBack: () -> Unit,
    onEnd: () -> Unit,
    onWalkDirections: suspend (LatLng, LatLng) -> List<String>,
    modifier: Modifier = Modifier,
) {
    val dark = isAppInDarkTheme()
    val ink = if (dark) SheetPalette.InkDark else SheetPalette.InkLight
    val dim = if (dark) SheetPalette.DimDark else SheetPalette.DimLight
    val itin = nav.itinerary
    // The time left re-reads once a minute; a live update replaces the itinerary and recomposes at once.
    var nowSec by remember { mutableLongStateOf(System.currentTimeMillis() / 1000L) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(60_000L)
            nowSec = System.currentTimeMillis() / 1000L
        }
    }
    Surface(
        modifier.coversMap().fillMaxWidth().fillMaxHeight(0.48f),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        color = if (dark) SheetPalette.Dark else SheetPalette.Light,
    ) {
        Column(Modifier.fillMaxSize().navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
            // Bar: End pill, then the time left (bold) over the arrival clock.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.height(40.dp).clip(CircleShape)
                        .background(if (dark) Color(0xFFF6AEA9) else Color(0xFFFAD2CF))
                        .dpadHighlight(CircleShape).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onEnd)
                        .padding(horizontal = 22.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.transit_go_end), fontSize = 15.sp, fontWeight = FontWeight.Medium,
                        color = if (dark) Color(0xFF5C1A15) else Color(0xFFB3261E),
                    )
                }
                Spacer(Modifier.weight(1f))
                if (nav.arrived) {
                    Text(stringResource(R.string.transit_nav_arrived), fontSize = 16.sp, fontWeight = FontWeight.Medium, color = ink)
                } else {
                    Column(horizontalAlignment = Alignment.End) {
                        goRemainingText(nowSec, itin.arrivalEpochSec)?.let { Text(it, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = ink) }
                        feedClock(itin.arrivalEpochSec, itin.arrivalText, Clock24.on.value, zone = arrivalZone(itin))
                            ?.let { Text(it, fontSize = 14.sp, color = dim) }
                    }
                }
                IconButton(onClick = onEnd) { Icon(Sym.Close, contentDescription = stringResource(R.string.place_close_directions), tint = dim) }
            }
            // Status strip: the next ride's badge and its live state.
            val rideIdx = goNextRideIndex(itin.steps, nav.stepIndex)
            val ride = rideIdx?.let { itin.steps[it] }
            val status = goStatus(ride)
            val line = ride?.line
            if (line != null && status != null) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f, fill = false)) { LinePill(line) } // the status text keeps its width; a long agency name ellipsizes
                    val word = stringResource(
                        when (status.state) {
                            GoState.SCHEDULED -> R.string.transit_go_scheduled
                            GoState.ON_TIME -> R.string.transit_go_on_time
                            GoState.DELAYED -> R.string.transit_go_delayed
                            GoState.EARLY -> R.string.transit_go_early
                            GoState.CANCELED -> R.string.transit_go_canceled
                        },
                    )
                    val color = when (status.state) {
                        GoState.DELAYED, GoState.CANCELED -> SheetPalette.TrafficRed
                        GoState.ON_TIME, GoState.EARLY -> SheetPalette.statusGreen(dark)
                        GoState.SCHEDULED -> dim
                    }
                    Text(
                        listOfNotNull(word, status.timeText).joinToString("  ·  "),
                        fontSize = 14.sp, fontWeight = FontWeight.Medium, color = color, maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            // The timeline: a rail with the current-step marker; a tap on a row moves the guidance there.
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                itin.steps.forEachIndexed { i, step ->
                    val current = i == nav.stepIndex && !nav.arrived
                    val past = i < nav.stepIndex || nav.arrived
                    Row(
                        Modifier.fillMaxWidth().height(IntrinsicSize.Min).dpadHighlight(RoundedCornerShape(8.dp))
                            .clickable {
                                val d = i - nav.stepIndex
                                if (d > 0) repeat(d) { onNext() } else repeat(-d) { onBack() }
                            },
                    ) {
                        Box(
                            Modifier.width(28.dp).fillMaxHeight().drawBehind {
                                val x = size.width / 2f
                                val c = if (dark) dim.copy(alpha = 0.4f) else Color(0xFFDADCE0)
                                drawLine(c, Offset(x, if (i == 0) size.height / 2f else 0f), Offset(x, if (i == itin.steps.lastIndex) size.height / 2f else size.height), 3f)
                            },
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            when {
                                current -> Box(Modifier.padding(top = 4.dp).size(16.dp).clip(CircleShape).background(GO_BLUE).border(3.dp, Color.White, CircleShape))
                                past -> Box(Modifier.padding(top = 8.dp).size(8.dp).clip(CircleShape).background(dim.copy(alpha = 0.6f)))
                                else -> Box(Modifier.padding(top = 6.dp).size(12.dp).clip(CircleShape).background(if (dark) SheetPalette.Dark else SheetPalette.Light).border(2.dp, dim, CircleShape))
                            }
                        }
                        Column(Modifier.weight(1f).padding(start = 6.dp, bottom = 12.dp)) {
                            TransitStepRow(step, if (past) dim else ink, dim, onWalkDirections)
                        }
                    }
                }
            }
        }
    }
}
