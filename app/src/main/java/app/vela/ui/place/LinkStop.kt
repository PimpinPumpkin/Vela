package app.vela.ui.place

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.res.stringResource
import app.vela.R
import app.vela.core.model.Place

/**
 * A place link opened from another app while the route chooser is up (SPEC 5.6): the trip's card
 * asks whether the place is a stop on the trip or its new destination. A holder, like [LinkTrip],
 * because MapScreen takes no new parameter. The view model is the only writer.
 */
internal object LinkStop {
    /** [addStop] is null when the trip takes no stops (transit). */
    class Ask(val place: Place, val addStop: ((Place) -> Unit)?, val goThere: (Place) -> Unit)

    val ask = mutableStateOf<Ask?>(null)
}

@Composable
internal fun LinkStopDialog() {
    val ask = LinkStop.ask.value ?: return
    // The card leaves with the trip, and a question about it goes too.
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { LinkStop.ask.value = null } }
    val close = { LinkStop.ask.value = null }
    val add = ask.addStop
    app.vela.ui.VelaDialog(
        onDismissRequest = close,
        title = ask.place.name,
        confirmText = stringResource(if (add != null) R.string.place_add_stop else R.string.link_stop_new_destination),
        onConfirm = { close(); if (add != null) add(ask.place) else ask.goThere(ask.place) },
        dismissText = stringResource(if (add != null) R.string.link_stop_new_destination else R.string.mapscreen_cancel),
        onDismiss = { close(); if (add != null) ask.goThere(ask.place) },
    ) {
        val address = ask.place.address?.takeIf { it.isNotBlank() && it != ask.place.name }
        Text(listOfNotNull(address, if (add != null) stringResource(R.string.link_stop_message) else null).joinToString("\n\n"))
    }
}
