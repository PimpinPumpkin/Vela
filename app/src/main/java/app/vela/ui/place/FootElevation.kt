package app.vela.ui.place

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.data.ElevationLoader
import app.vela.core.data.ElevationProfile
import app.vela.core.data.LowDataMode
import app.vela.core.data.Terrarium
import app.vela.core.model.LatLng
import app.vela.ui.SheetPalette
import app.vela.ui.Units
import app.vela.ui.theme.isAppInDarkTheme

/**
 * The climb and descent ("↑22 m ↓87 m") under a walk or ride's time, from the same profile as
 * [FootElevationChart], or "Mostly flat" when both are small. Nothing is drawn, and no gap left, with
 * no profile (offline, low data mode, a failed tile, a trip of 500 km or more).
 */
@Composable
internal fun FootClimbLine(line: List<LatLng>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val profile by produceState<ElevationProfile?>(null, line, LowDataMode.enabled) {
        value = null // a new route never shows the old one's profile while its tiles load
        value = ElevationLoader.load(context.cacheDir, line)
    }
    val p = profile ?: return
    val imperial = Units.imperial.value
    val climb = if (mostlyFlat(p.climbM, p.descentM)) null else Terrarium.climbLine(p.climbM, p.descentM, imperial)
    val text = climb ?: stringResource(R.string.foot_mostly_flat)
    val desc = if (climb == null) text
    else context.getString(R.string.foot_climb_desc, Terrarium.format(p.climbM, imperial), Terrarium.format(p.descentM, imperial))
    Text(
        text, style = MaterialTheme.typography.bodyMedium, color = SheetPalette.dim(isAppInDarkTheme()),
        modifier = modifier.semantics { contentDescription = desc },
    )
}

/** Google calls 3 m up and 14 m down over a kilometer "Mostly flat". */
private const val FLAT_BELOW_M = 15.0

internal fun mostlyFlat(climbM: Double, descentM: Double): Boolean = climbM < FLAT_BELOW_M && descentM < FLAT_BELOW_M

/** The line of the chart; its fill is the same color, faint. */
private val ChartLine = Color(0xFF4F9A97)

/**
 * The height of a walk or ride along its line: a line with a soft fill, a dot at each end, and the
 * highest and lowest point at the right in the units setting. The profile comes from
 * [ElevationLoader] only while this is on screen; with no profile it draws nothing and leaves no gap.
 */
@Composable
internal fun FootElevationChart(line: List<LatLng>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val profile by produceState<ElevationProfile?>(null, line, LowDataMode.enabled) {
        value = null // a new route never shows the old one's profile while its tiles load
        value = ElevationLoader.load(context.cacheDir, line)
    }
    val p = profile ?: return
    if (p.distances.last() <= 0.0) return
    val dark = isAppInDarkTheme()
    val dim = SheetPalette.dim(dark)
    val ink = SheetPalette.ink(dark)
    val bg = MaterialTheme.colorScheme.surface
    val imperial = Units.imperial.value
    val top = Terrarium.format(p.maxM, imperial)
    val low = Terrarium.format(p.minM, imperial)
    Row(
        modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 12.dp)
            .semantics { contentDescription = context.getString(R.string.foot_elevation_desc, low, top) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.weight(1f).height(56.dp)) {
            val pad = 6.dp.toPx()
            val range = maxOf(p.maxM - p.minM, 10.0)
            val total = p.distances.last()
            fun x(i: Int) = (p.distances[i] / total).toFloat() * size.width
            fun y(i: Int) = pad + (1f - ((p.meters[i] - p.minM) / range).toFloat()) * (size.height - 2 * pad)
            val stroke = Path().apply {
                moveTo(x(0), y(0))
                for (i in 1 until p.meters.size) lineTo(x(i), y(i))
            }
            val fill = Path().apply {
                addPath(stroke)
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
                close()
            }
            drawPath(fill, ChartLine.copy(alpha = 0.22f))
            drawPath(stroke, ChartLine, style = Stroke(width = 2.dp.toPx()))
            val r = 4.dp.toPx()
            for (i in intArrayOf(0, p.meters.lastIndex)) {
                drawCircle(bg, radius = r, center = Offset(x(i), y(i)))
                drawCircle(ChartLine, radius = r, center = Offset(x(i), y(i)), style = Stroke(width = 2.dp.toPx()))
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.height(56.dp).widthIn(min = 56.dp), verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.End) {
            Text(top, style = MaterialTheme.typography.labelMedium, color = ink)
            Text(low, style = MaterialTheme.typography.labelMedium, color = dim)
        }
    }
    HorizontalDivider(color = dim.copy(alpha = 0.2f))
}
