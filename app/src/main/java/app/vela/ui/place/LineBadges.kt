package app.vela.ui.place

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import app.vela.ui.SheetPalette
import app.vela.ui.icons.Sym
import app.vela.ui.theme.isAppInDarkTheme
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest

private val MARK = 18.dp
private val MARK_GAP = 4.dp
private val RUN_GAP = 4.dp
private val CHEVRON = 12.dp
private val NAME_PAD = 4.5.dp
private val SINGLE_NAME_PAD = 6.dp
private val NAME_PAD_V = 1.dp
private val BADGE_RADIUS = 4.5.dp

private const val MAX_RIDES = 5

@Composable
private fun badgeStyle() = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold)

/** Chevrons separate rides. Show either all alternatives wrapped or as many as fit on one row. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TripLines(lines: List<TransitLine>, dim: Color, all: Boolean, modifier: Modifier = Modifier) {
    val rides = remember(lines) { lines.take(MAX_RIDES).map { it.lineChoices() } }
    val more = lines.size - rides.size
    if (all) {
        FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(RUN_GAP), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val centered = Modifier.align(Alignment.CenterVertically)
            rides.forEachIndexed { i, ride ->
                if (i > 0) Chevron(dim, centered)
                Ride(remember(ride) { lineRuns(ride, wrap = true) }, centered)
            }
            if (more > 0) Text("+$more", style = MaterialTheme.typography.labelMedium, color = dim, modifier = centered)
        }
        return
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val measurer = rememberTextMeasurer()
        val style = badgeStyle()
        val density = LocalDensity.current
        val room = constraints.maxWidth.toFloat()
        val shown = remember(rides, more, room, density, style, measurer) {
            with(density) {
                // Measure each prefix once. The fitting rounds only look up a width per ride.
                val widths = rides.map { ride ->
                    val pad = if (ride.size == 1) SINGLE_NAME_PAD else NAME_PAD
                    var gaps = -1
                    var marks = 0
                    var names = 0.0
                    FloatArray(ride.size + 1) { count ->
                        if (count == 0) return@FloatArray MARK.toPx()
                        val line = ride[count - 1]
                        if (count == 1 || !sameVehicle(line, ride[count - 2])) {
                            gaps++
                            if (line.lineIcon == null) marks++
                        }
                        names += if (line.lineIcon != null) (MARK + 2.dp).toPx()
                            else measurer.measure(line.name, style, maxLines = 1).size.width + pad.toPx() * 2
                        gaps * RUN_GAP.toPx() + marks * (MARK + MARK_GAP).toPx() + names.toFloat()
                    }
                }
                val rest = if (more > 0) measurer.measure("+$more", style).size.width + RUN_GAP.toPx() else 0f
                val fixed = rest + (rides.size - 1) * (CHEVRON + RUN_GAP * 2).toPx()
                fitLines(rides.map { it.size }, room) { counts ->
                    fixed + rides.indices.sumOf { widths[it][counts[it]].toDouble() }.toFloat()
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(RUN_GAP), verticalAlignment = Alignment.CenterVertically) {
            rides.forEachIndexed { i, ride ->
                if (i > 0) Chevron(dim)
                if (shown[i] == 0) TransitMark(ride[0], SheetPalette.ink(isAppInDarkTheme()), MARK)
                else Ride(remember(ride, shown[i]) { lineRuns(ride.take(shown[i])) })
            }
            if (more > 0) Text("+$more", style = style, color = dim, maxLines = 1)
        }
    }
}

@Composable
private fun Chevron(dim: Color, modifier: Modifier = Modifier) =
    Icon(Sym.ChevronRight, contentDescription = null, tint = dim, modifier = modifier.size(CHEVRON))

/** One ride: each run of lines behind its mark. One child per run. */
@Composable
private fun Ride(runs: List<List<TransitLine>>, modifier: Modifier = Modifier, mark: Boolean = true) {
    runs.forEachIndexed { i, run ->
        if (run[0].lineIcon != null) Row(modifier, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            run.forEach { LineSign(it) }
        } else Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MARK_GAP)) {
            val changed = i == 0 || !sameVehicle(runs[i - 1][0], run[0])
            if (changed && (mark || i > 0)) TransitMark(run[0], SheetPalette.ink(isAppInDarkTheme()), MARK)
            JoinedLines(run)
        }
    }
}

/** A single line's badge. [mark] false leaves out the mark, for a row that already shows it. */
@Composable
internal fun LinePill(line: TransitLine, modifier: Modifier = Modifier, mark: Boolean = true) =
    Ride(listOf(listOf(line)), modifier, mark)

/** Fall back to the vehicle glyph while the network sign loads. */
@Composable
internal fun TransitMark(line: TransitLine, tint: Color, size: Dp, modifier: Modifier = Modifier) =
    Sign(line.networkIcon ?: line.lineIcon, null, size, modifier) {
        Icon(transitModeIcon(line.mode), contentDescription = null, tint = tint, modifier = modifier.size(size))
    }

/** A line whose sign is its whole name (New York's A); its name in a badge until the sign is in. */
@Composable
private fun LineSign(line: TransitLine) = Sign(line.lineIcon, line.name, MARK) { JoinedLines(listOf(line)) }

@Composable
private fun Sign(address: String?, name: String?, size: Dp, modifier: Modifier = Modifier, otherwise: @Composable () -> Unit) {
    if (address == null) return otherwise()
    val px = with(LocalDensity.current) { size.roundToPx() }
    val context = LocalContext.current
    val painter = rememberAsyncImagePainter(remember(address, px) { ImageRequest.Builder(context).data(address).size(px).build() })
    if (painter.state is AsyncImagePainter.State.Success) Image(painter, contentDescription = name, modifier = modifier.size(size)) else otherwise()
}

@Composable
internal fun lineFill(line: TransitLine): Color =
    parseHexColor(line.colorHex)?.let { if (it == Color.White) Color(0xFFE8EAED) else it }
        ?: if (line.mode == TransitMode.BIKE_SHARE) bikeShareTeal() else MaterialTheme.colorScheme.primary

/** Adjacent names share a badge, with a slanted cut and an outline on low-contrast fills. */
@Composable
private fun JoinedLines(lines: List<TransitLine>) {
    val dark = isAppInDarkTheme()
    val shape = RoundedCornerShape(BADGE_RADIUS)
    val style = badgeStyle()
    val fills = lines.map { lineFill(it) }
    Row(
        Modifier
            .clip(shape)
            .then(if (fills.any { BadgeContrast.needsOutline(it, dark) }) Modifier.border(1.dp, SheetPalette.dim(dark).copy(alpha = 0.7f), shape) else Modifier),
    ) {
        lines.forEachIndexed { i, line ->
            val fill = fills[i]
            val ink = parseHexColor(line.textColorHex) ?: if (fill.luminance() > 0.5f) Color(0xFF202124) else Color.White
            Text(
                line.name,
                style = style,
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .drawWithCache {
                        // Each side with a neighbor is cut along a slant, past the text's own box.
                        val lean = 2.dp.toPx()
                        val gap = 0.75.dp.toPx()
                        val rtl = layoutDirection == LayoutDirection.Rtl
                        val cutLeft = if (rtl) i < lines.lastIndex else i > 0
                        val cutRight = if (rtl) i > 0 else i < lines.lastIndex
                        val path = Path().apply {
                            moveTo(if (cutLeft) lean + gap else 0f, 0f)
                            lineTo(if (cutRight) size.width + lean - gap else size.width, 0f)
                            lineTo(if (cutRight) size.width - lean - gap else size.width, size.height)
                            lineTo(if (cutLeft) -lean + gap else 0f, size.height)
                            close()
                        }
                        onDrawBehind { drawPath(path, fill) }
                    }
                    .padding(horizontal = if (lines.size == 1) SINGLE_NAME_PAD else NAME_PAD, vertical = NAME_PAD_V),
            )
        }
    }
}
