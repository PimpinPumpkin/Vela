package app.vela.ui.map

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import app.vela.R

/**
 * The imagery credit while satellite is on: bottom center, clear of the scale bar and FABs, the
 * capture year centered on its own line under it. Whose pixels are on screen: where the cover past
 * Esri's last level is Google's imagery ([SatDeep]), Google is credited from where it fades in,
 * both in the blend, and Esri's capture year goes once Esri is no longer what you are looking at.
 * Out of `MapScreen` (CLAUDE.md, its size limits).
 */
@Composable
internal fun BoxScope.SatelliteCredit(state: MapUiState, metersPerPixel: State<Double>, start: Dp, bottom: Dp) {
    if (!app.vela.ui.SatelliteLayer.on.value) return
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .liftAbovePeekCard()
            .navigationBarsPadding()
            // Centered in the map STRIP while the landscape panel owns the left.
            .padding(start = start)
            .padding(bottom = bottom),
    ) {
        val zoomNow = remember(metersPerPixel.value, state.center) {
            val lat = state.center?.lat ?: 0.0
            val mpp = metersPerPixel.value
            if (mpp <= 0.0) 0.0 else kotlin.math.ln(78271.517 * kotlin.math.cos(Math.toRadians(lat)) / mpp) / kotlin.math.ln(2.0)
        }
        val deep = SatDeep.forStyle(state.satDeep, app.vela.ui.GoogleFree.on.value)
        val (from, to) = if (deep < 0) SatDeep.fade(deep) else (Float.MAX_VALUE to Float.MAX_VALUE)
        val googleDeep = zoomNow >= from
        val googleOnly = zoomNow >= to
        // Drawn on the map: the map's light or dark, as the scale bar's.
        val ink = if (app.vela.ui.theme.isMapDark()) Color(0xFFB8C2CC) else Color(0xFF4A4A4A)
        Text(
            when {
                googleOnly -> stringResource(R.string.map_satellite_attribution_google)
                googleDeep -> stringResource(R.string.map_satellite_attribution) + " · " + stringResource(R.string.map_satellite_attribution_google)
                else -> stringResource(R.string.map_satellite_attribution)
            },
            style = MaterialTheme.typography.labelSmall,
            color = ink,
        )
        state.imageryYear?.takeIf { !googleOnly }?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = ink)
        }
    }
}
