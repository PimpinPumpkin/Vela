package app.vela.ui.place

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import app.vela.R
import app.vela.core.airport.AirportIdentity
import app.vela.core.model.LatLng

/** The registry airport a route ends at, from the destination's name and its last point; null when it is not one (never a guess). */
internal fun airportAtRouteEnd(destName: String?, end: LatLng?): String? {
    if (destName.isNullOrBlank() || end == null) return null
    return AirportIdentity.iataFor(destName, null, end.lat, end.lng)?.takeIf { AirportWaits.repository.isSupported(it) }
}

/**
 * Under the route time when the destination is a supported airport with a recent wait (SPEC 5.6c): "Arrive 5:40 PM ·
 * Security ~5 min". Fetches (or reuses the 3 minute cache) once per airport while the chooser shows it; draws nothing
 * when the setting is off, offline, under Low data, or no fresh figure exists.
 */
@Composable
internal fun AirportArrivalLine(destName: String?, end: LatLng?, etaSeconds: Double, dim: Color) {
    val iata = remember(destName, end) { airportAtRouteEnd(destName, end) } ?: return
    val gate = AirportWaits.allowed()
    LaunchedEffect(iata, gate) { if (gate) AirportWaits.load(iata) }
    val figure = AirportWaits.figure(iata) ?: return
    val clock = app.vela.core.data.ClockFormat.at(System.currentTimeMillis() / 1000 + etaSeconds.toLong(), java.time.ZoneId.systemDefault())
    val security = if (figure.openEnded) stringResource(R.string.airport_security_short_open, figure.minutes)
    else stringResource(R.string.airport_security_short, figure.minutes)
    Text(stringResource(R.string.place_arrive_security, clock, security), style = MaterialTheme.typography.bodyMedium, color = dim)
}
