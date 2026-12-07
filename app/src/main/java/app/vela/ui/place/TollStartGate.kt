package app.vela.ui.place

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.ui.TollWarning
import app.vela.ui.VelaDialog
import app.vela.ui.dpadHighlight
import kotlinx.coroutines.flow.filter

/**
 * The route chooser's Start, asking first when [TollWarning] says to (issue #909). The dialog says
 * the route may have tolls, or has them with the price when the toll file has one ([routeTollText]),
 * and offers Avoid tolls this trip ([onAvoidTollsThisTrip]), which plans the trip again without
 * tolls, stays in the chooser and leaves the saved Avoid tolls toggle alone, or Continue, which
 * starts the drive. "Don't ask again" turns the setting off. Returns the click for the Start
 * buttons. Off, it is [onStartNav] as it is. A Start from outside the chooser that decided to
 * ask ([TollWarning.askNow]) shows the same question here.
 */
@Composable
fun tollCheckedStart(
    mode: TravelMode,
    route: Route?,
    avoidTolls: Boolean,
    onAvoidTollsThisTrip: () -> Unit,
    onStartNav: () -> Unit,
): () -> Unit {
    // The price is worked out only while the setting is on and the trip is a drive with tolls allowed.
    val armed = TollWarning.on.value && mode == TravelMode.DRIVE && !avoidTolls && route != null
    val price = if (armed && route != null) routeTollText(route) else null
    var asking by remember { mutableStateOf(false) }
    // A question left open when the trip stops qualifying (Avoid tolls chosen, another mode) is
    // dropped, so it does not come back by itself later.
    LaunchedEffect(armed) { if (!armed) asking = false }
    if (asking && armed) {
        val context = LocalContext.current
        var stopAsking by remember { mutableStateOf(false) }
        fun answered() {
            asking = false
            if (stopAsking) TollWarning.set(context, false)
        }
        VelaDialog(
            onDismissRequest = { asking = false },
            title = stringResource(if (price != null) R.string.toll_warn_title else R.string.toll_warn_title_may),
            confirmText = stringResource(R.string.toll_warn_continue),
            onConfirm = { answered(); onStartNav() },
            dismissText = stringResource(R.string.toll_warn_avoid),
            onDismiss = { answered(); onAvoidTollsThisTrip() },
        ) {
            Column {
                if (price != null) Text(price)
                // Clipped and padded inside its ring, so the key focus fill keeps to the ring and
                // the ring does not cross the box or the text.
                Row(
                    Modifier.padding(top = if (price != null) 8.dp else 0.dp)
                        .dpadHighlight(RoundedCornerShape(12.dp))
                        .clip(RoundedCornerShape(12.dp))
                        .toggleable(value = stopAsking, onValueChange = { stopAsking = it })
                        .padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = stopAsking, onCheckedChange = null)
                    Text(stringResource(R.string.toll_warn_dont_ask), modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
    // A one-tap Start decided to ask ([TollWarning.askNow]): show the question here. One listener
    // for the gate's life, so clearing the flag does not cancel it.
    LaunchedEffect(Unit) {
        snapshotFlow { TollWarning.askNow.value }.filter { it }.collect {
            TollWarning.askNow.value = false
            asking = true
        }
    }
    if (!armed) return onStartNav
    return {
        if (TollWarning.shouldAsk(TollWarning.on.value, mode, avoidTolls, route?.tolls, price != null)) asking = true
        else onStartNav()
    }
}
