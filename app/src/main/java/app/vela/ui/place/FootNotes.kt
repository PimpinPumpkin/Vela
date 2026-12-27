package app.vela.ui.place

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.TravelMode
import app.vela.ui.SheetPalette
import app.vela.ui.theme.isAppInDarkTheme

private val CautionAmber = Color(0xFFFFB300)
private val CautionMark = Color(0xFF131314)

/** The notice under a walk or ride summary: an amber "!" disc, the sentence and a rule. */
@Composable
internal fun FootCautionBanner(mode: TravelMode, modifier: Modifier = Modifier) {
    val dark = isAppInDarkTheme()
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(24.dp).clip(CircleShape).background(CautionAmber), contentAlignment = Alignment.Center) {
                Text("!", color = CautionMark, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.width(16.dp))
            Text(
                stringResource(if (mode == TravelMode.BICYCLE) R.string.foot_caution_bike else R.string.foot_caution_walk),
                style = MaterialTheme.typography.bodyMedium, color = SheetPalette.ink(dark),
            )
        }
        HorizontalDivider(color = SheetPalette.dim(dark).copy(alpha = 0.2f))
    }
}

/** "Stairs" under a walk's time: a small blue disc with steps drawn in it, and the word. */
@Composable
internal fun StairsRemark(modifier: Modifier = Modifier) {
    val dark = isAppInDarkTheme()
    val disc = if (dark) Color(0xFFA8C7FA) else Color(0xFF0B57D0)
    val steps = if (dark) Color(0xFF062E6F) else Color.White
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(18.dp)) {
            drawCircle(disc)
            val u = size.width / 18f
            val way = Path().apply {
                moveTo(4.2f * u, 12.2f * u); lineTo(6.7f * u, 12.2f * u); lineTo(6.7f * u, 10f * u); lineTo(8.9f * u, 10f * u)
                lineTo(8.9f * u, 7.8f * u); lineTo(11.1f * u, 7.8f * u); lineTo(11.1f * u, 5.6f * u); lineTo(13.7f * u, 5.6f * u)
            }
            drawPath(way, steps, style = Stroke(width = 1.1f * u))
        }
        Spacer(Modifier.width(4.5.dp))
        Text(stringResource(R.string.foot_stairs), style = MaterialTheme.typography.bodyMedium, color = SheetPalette.dim(dark))
    }
}
