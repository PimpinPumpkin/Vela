package app.vela.ui.map

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R

/**
 * The imagery credit while satellite is on, after the OpenStreetMap credit on the same line, under
 * the scale bar and the "Search this area" button. Whose pixels are on screen: where the cover past
 * Esri's last level is Google's imagery ([SatDeep]), Google is credited from where it fades in,
 * both in the blend, and Esri's capture year goes once Esri is no longer what you are looking at.
 */
@Composable
internal fun SatelliteCredit(state: MapUiState, metersPerPixel: State<Double>) {
    if (!app.vela.ui.SatelliteLayer.on.value) return
    val zoomNow = remember(metersPerPixel.value, state.center) {
        val lat = state.center?.lat ?: 0.0
        val mpp = metersPerPixel.value
        if (mpp <= 0.0) 0.0 else kotlin.math.ln(78271.517 * kotlin.math.cos(Math.toRadians(lat)) / mpp) / kotlin.math.ln(2.0)
    }
    val deep = SatDeep.forStyle(state.satDeep, app.vela.ui.GoogleFree.on.value)
    val (from, to) = if (deep < 0) SatDeep.fade(deep) else (Float.MAX_VALUE to Float.MAX_VALUE)
    val googleOnly = zoomNow >= to
    Text(
        listOfNotNull(
            stringResource(R.string.map_satellite_attribution).takeIf { !googleOnly },
            state.imageryYear?.takeIf { !googleOnly },
            stringResource(R.string.map_satellite_attribution_google).takeIf { zoomNow >= from },
        ).joinToString(" · "),
        style = MaterialTheme.typography.labelSmall,
        // Drawn on the map: the map's light or dark, as the scale bar's.
        color = if (app.vela.ui.theme.isMapDark()) Color(0xFFB8C2CC) else Color(0xFF4A4A4A),
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
    )
}
