package app.vela.ui.place

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.vela.core.data.PlaceParts
import app.vela.core.model.Place
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym

/**
 * The parts of the trip's destination offered in the route pickers (an airport's terminals, its
 * garages; core `PlaceParts`), and the one picked.
 *
 * A holder rather than state passed down: the pickers are called from MapScreen, which is at its
 * size limits and takes no new parameter. The view model is the only writer.
 */
internal object TripParts {
    data class View(
        val whole: Place,
        val parts: List<Place>,
        val picked: String? = null,
        /** False on a swapped trip: the place is where it starts. Swapped back, the row returns. */
        val shown: Boolean = true,
    ) {
        /** The same choice for a trip to [to]: kept for the place itself and its parts, gone for anywhere else. */
        fun going(to: Place): View? = when (val fid = to.featureId) {
            null -> null
            whole.featureId -> copy(picked = null)
            else -> if (parts.any { it.featureId == fid }) copy(picked = fid) else null
        }

        /** Where a tap on [part] goes: there, or back to the place itself from the one picked. */
        fun tapped(part: Place): Place = if (part.featureId == picked) whole else PlaceParts.asDestination(part, whole)
    }

    val view = mutableStateOf<View?>(null)

    /** The row for a trip to [to], given the row on screen: that one while [to] is its place or one
     *  of its parts, else the parts last [found] when they are [to]'s (a trip closed and opened
     *  again gets the same list, which `PlaceParts.latest` does not send twice). */
    fun next(now: View?, to: Place, found: PlaceParts.Found?): View? =
        now?.going(to) ?: found?.takeIf { it.destination == to.location }?.let { View(to, it.parts) }

    /** Takes the trip to another destination; set by the view model. */
    var goTo: ((Place) -> Unit)? = null
}

/** The row of parts, nothing for a place with none. The picked one carries a check; a tap on it
 *  goes back to the place itself. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun PlacePartsRow(sidePad: Dp, modifier: Modifier = Modifier) {
    val v = TripParts.view.value?.takeIf { it.shown } ?: return
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Spacer(Modifier.width((sidePad - 8.dp).coerceAtLeast(0.dp)))
        v.parts.forEach { p ->
            val on = p.featureId == v.picked
            val inView = remember { BringIntoViewRequester() }
            // The picked chip shows whole: a row opened again starts at its left end.
            LaunchedEffect(on) { if (on) inView.bringIntoView() }
            FilterChip(
                selected = on,
                onClick = { TripParts.goTo?.invoke(v.tapped(p)) },
                label = { Text(p.name, maxLines = 1) },
                leadingIcon = if (on) { { Icon(Sym.Check, contentDescription = null, modifier = Modifier.size(18.dp)) } } else null,
                shape = CircleShape,
                modifier = Modifier.bringIntoViewRequester(inView).dpadHighlight(CircleShape),
            )
        }
        Spacer(Modifier.width((sidePad - 8.dp).coerceAtLeast(0.dp)))
    }
}
