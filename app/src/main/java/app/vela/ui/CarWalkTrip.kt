package app.vela.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.ui.icons.Sym

/** The drive that starts at the parked car ([app.vela.core.nav.CarWalk]), in the route choosers. */
object CarWalkTrip {
    /** The destination whose drive starts here after all: tapped away on its row. */
    val fromHere = mutableStateOf<LatLng?>(null)
    /** Plans the open trip again. Set by the view model. */
    @Volatile var replan: ((fromHere: Boolean) -> Unit)? = null
}

/** "Includes a 5 min walk to your car", under the time it is part of. A tap plans the drive from here instead. */
@Composable
internal fun CarWalkRow(route: Route?, dim: Color, modifier: Modifier = Modifier) {
    val walk = route?.walkToCarSeconds ?: return
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier.dpadHighlight(shape).clickable(onClickLabel = stringResource(R.string.car_walk_from_here)) { CarWalkTrip.replan?.invoke(true) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Sym.DirectionsWalk, contentDescription = null, tint = dim, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.car_walk_included, formatDuration(walk)), style = MaterialTheme.typography.bodyMedium, color = dim)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.car_walk_from_here), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}
