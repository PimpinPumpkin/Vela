package app.vela.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.data.WazeRouteAlertCounts
import app.vela.ui.map.alprCameraBitmap
import app.vela.ui.map.speedCamBitmap

/** The plate camera badge as the map draws it, so the welcome card and the setting that turn it
 *  on show the thing itself. */
@Composable
fun PlateCameraBadge(modifier: Modifier = Modifier) {
    val bmp = remember { alprCameraBitmap().asImageBitmap() }
    Image(bmp, contentDescription = stringResource(R.string.camera_badge_plate), modifier = modifier.size(28.dp), filterQuality = FilterQuality.High)
}

/** The speed camera badge, the same way. */
@Composable
fun SpeedCameraBadge(modifier: Modifier = Modifier) {
    val bmp = remember { speedCamBitmap().asImageBitmap() }
    Image(bmp, contentDescription = stringResource(R.string.camera_badge_speed), modifier = modifier.size(28.dp), filterQuality = FilterQuality.High)
}

/** The Waze police report badge, the same way. */
@Composable
fun PoliceBadge(modifier: Modifier = Modifier) {
    val bmp = remember { app.vela.ui.map.policeBadgeBitmap().asImageBitmap() }
    Image(bmp, contentDescription = stringResource(R.string.camera_badge_police), modifier = modifier.size(28.dp), filterQuality = FilterQuality.High)
}

/** The Waze accident alert badge. */
@Composable
fun AccidentBadge(modifier: Modifier = Modifier) {
    val bmp = remember { app.vela.ui.map.accidentBadgeBitmap().asImageBitmap() }
    Image(bmp, contentDescription = stringResource(R.string.waze_badge_accident), modifier = modifier.size(28.dp), filterQuality = FilterQuality.High)
}

/** The Waze road hazard & weather alert badge. */
@Composable
fun HazardBadge(modifier: Modifier = Modifier) {
    val bmp = remember { app.vela.ui.map.hazardBadgeBitmap().asImageBitmap() }
    Image(bmp, contentDescription = stringResource(R.string.waze_badge_hazard), modifier = modifier.size(28.dp), filterQuality = FilterQuality.High)
}

/** The Waze road closure badge. */
@Composable
fun ClosureBadge(modifier: Modifier = Modifier) {
    val bmp = remember { app.vela.ui.map.closureBadgeBitmap().asImageBitmap() }
    Image(bmp, contentDescription = stringResource(R.string.waze_badge_closure), modifier = modifier.size(28.dp), filterQuality = FilterQuality.High)
}

/** The Waze traffic jam badge. */
@Composable
fun JamBadge(modifier: Modifier = Modifier) {
    val bmp = remember { app.vela.ui.map.jamBadgeBitmap().asImageBitmap() }
    Image(bmp, contentDescription = stringResource(R.string.waze_badge_jam), modifier = modifier.size(28.dp), filterQuality = FilterQuality.High)
}

/** Compact inline summary of Waze alerts along a candidate route, with each category's real badge. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WazeRouteAlertSummary(
    counts: WazeRouteAlertCounts,
    modifier: Modifier = Modifier,
    badgeSize: Dp = 15.dp,
    compact: Boolean = false,
) {
    if (counts.isEmpty) return
    val textStyle = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodyMedium
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        if (counts.closures > 0) {
            WazeRouteCountItem(
                count = counts.closures,
                pluralRes = R.plurals.dir_waze_closures_short,
                color = Color(0xFFD32F2F),
                textStyle = textStyle,
                badge = { ClosureBadge(Modifier.size(badgeSize)) },
            )
        }
        if (counts.accidents > 0) {
            WazeRouteCountItem(
                count = counts.accidents,
                pluralRes = R.plurals.dir_waze_accidents_short,
                color = Color(0xFFE53935),
                textStyle = textStyle,
                badge = { AccidentBadge(Modifier.size(badgeSize)) },
            )
        }
        if (counts.police > 0) {
            WazeRouteCountItem(
                count = counts.police,
                pluralRes = R.plurals.dir_waze_police_short,
                color = Color(0xFF1877F2),
                textStyle = textStyle,
                badge = { PoliceBadge(Modifier.size(badgeSize)) },
            )
        }
        if (counts.hazards > 0) {
            WazeRouteCountItem(
                count = counts.hazards,
                pluralRes = R.plurals.dir_waze_hazards_short,
                color = Color(0xFFFF9800),
                textStyle = textStyle,
                badge = { HazardBadge(Modifier.size(badgeSize)) },
            )
        }
        if (counts.jams > 0) {
            WazeRouteCountItem(
                count = counts.jams,
                pluralRes = R.plurals.dir_waze_jams_short,
                color = Color(0xFFE65100),
                textStyle = textStyle,
                badge = { JamBadge(Modifier.size(badgeSize)) },
            )
        }
    }
}

@Composable
private fun WazeRouteCountItem(
    count: Int,
    pluralRes: Int,
    color: Color,
    textStyle: androidx.compose.ui.text.TextStyle,
    badge: @Composable () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        badge()
        Text(
            pluralStringResource(pluralRes, count, count),
            style = textStyle,
            color = color,
            fontWeight = FontWeight.Medium,
        )
    }
}


