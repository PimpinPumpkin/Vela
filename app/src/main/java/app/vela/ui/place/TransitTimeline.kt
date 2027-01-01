package app.vela.ui.place

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.core.model.TransitStopTime
import app.vela.core.nav.TransitProgress
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.dpadReadable
import app.vela.ui.icons.Sym

private val BAR_WIDTH = 14.dp
private val BOARD_NODE = 22.dp
private val BOARD_CENTER_Y = 16.dp
private val WALK_ICON_TOP = 14.dp
private val WALK_ICON_SIZE = 20.dp
private val DEST_PIN_COLOR = Color(0xFFEA4335)

internal fun transitStatusGreen(dark: Boolean): Color = if (dark) Color(0xFF81C995) else SheetPalette.TrafficGreen
internal fun transitStatusRed(dark: Boolean): Color = if (dark) Color(0xFFF28B82) else SheetPalette.TrafficRed
internal fun transitDividerColor(dark: Boolean): Color = if (dark) Color(0xFF2D2E30) else Color(0xFFE0E3E7)

internal object TransitTimelinePlan {
    /** The boarding station already labels a trip that starts there. */
    fun showOriginRow(originName: String?, steps: List<TransitStep>): Boolean {
        val name = originName?.trim().orEmpty()
        val boarding = steps.firstOrNull()?.takeIf { it.line != null }?.boardStop?.name?.trim()
        return name.isNotEmpty() && !name.equals(boarding, ignoreCase = true)
    }

    fun needsTopTransferDots(steps: List<TransitStep>, index: Int): Boolean =
        index > 0 && steps[index].line != null && steps[index - 1].line != null

    fun needsBottomConnectorDots(steps: List<TransitStep>, index: Int): Boolean =
        steps[index].line != null && index < steps.lastIndex
}

/** Preview and guidance share a timeline. Only the active ride receives the live position. */
@Composable
internal fun TransitTimeline(
    itinerary: TransitItinerary,
    originName: String,
    originIsMe: Boolean,
    destinationName: String,
    dark: Boolean,
    onWalkDirections: suspend (LatLng, LatLng) -> List<String>,
    modifier: Modifier = Modifier,
    activeStepIndex: Int? = null,
    liveRide: TransitProgress.LiveRideProgress? = null,
    arrived: Boolean = false,
) {
    val primary = MaterialTheme.colorScheme.primary
    val colors = remember(dark, primary) { TimelineColors(dark, primary) }
    val steps = itinerary.steps
    fun done(index: Int) = activeStepIndex != null && (arrived || index < activeStepIndex)
    Column(modifier.fillMaxWidth()) {
        if (TransitTimelinePlan.showOriginRow(originName, steps)) {
            colors.Endpoint(originName, itinerary.departureText, origin = true, here = originIsMe,
                connect = steps.isNotEmpty(), done = done(0))
        }
        steps.forEachIndexed { i, step ->
            val active = !arrived && i == activeStepIndex
            if (step.line == null) {
                colors.WalkTimelineRow(step, done(i), active, onWalkDirections)
            } else {
                colors.RideTimelineBlock(
                    step, done(i), active, if (active) liveRide else null,
                    topTransferDots = TransitTimelinePlan.needsTopTransferDots(steps, i),
                    bottomTransferDots = TransitTimelinePlan.needsBottomConnectorDots(steps, i),
                )
            }
        }
        if (destinationName.isNotBlank()) {
            colors.Endpoint(destinationName, itinerary.arrivalText, origin = false, here = arrived,
                connect = steps.isNotEmpty() && steps.last().line == null)
        }
        TripInfo(itinerary, colors.ink, colors.dim, colors.dividerColor, navigating = activeStepIndex != null)
    }
}

private class TimelineColors(val dark: Boolean, val liveDotColor: Color) {
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    val sheetBg = SheetPalette.bg(dark)
    val dotColor = if (dark) Color(0xFFBDC1C6) else Color(0xFF9AA0A6)
    val dividerColor = transitDividerColor(dark)
}

/** The label determines row height, including wrapped text and expanded directions. */
@Composable
private fun TimelineRow(
    modifier: Modifier = Modifier,
    rail: @Composable BoxScope.() -> Unit,
    label: @Composable (Modifier) -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).then(modifier), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(30.dp).fillMaxHeight(), content = rail)
        label(Modifier.weight(1f).padding(start = 12.dp))
    }
}

@Composable
private inline fun LabelRow(modifier: Modifier, content: @Composable RowScope.() -> Unit) =
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)

@Composable
private fun BoxScope.RailNode(top: Dp, size: Dp, fill: Color, content: @Composable BoxScope.() -> Unit) {
    Box(
        Modifier.align(Alignment.TopCenter).padding(top = top).size(size).clip(CircleShape).background(fill),
        contentAlignment = Alignment.Center, content = content,
    )
}

@Composable
private fun TimelineColors.Endpoint(
    name: String,
    time: String?,
    origin: Boolean,
    here: Boolean,
    connect: Boolean,
    done: Boolean = false,
) {
    val color = if (origin && here) liveDotColor else ink
    TimelineRow(Modifier.alpha(if (done) 0.45f else 1f), rail = {
        if (origin) {
            Canvas(Modifier.matchParentSize()) {
                val cy = 15.dp.toPx()
                if (connect) drawVerticalDots(cy + 14.dp.toPx(), size.height - 2.dp.toPx(), dotColor)
                if (here) {
                    val point = Offset(center.x, cy)
                    drawCircle(color.copy(alpha = 0.24f), radius = 9.dp.toPx(), center = point)
                    drawCircle(color, radius = 5.dp.toPx(), center = point)
                }
            }
        } else if (connect) {
            Canvas(Modifier.matchParentSize()) { drawVerticalDots(2.dp.toPx(), 8.dp.toPx(), dotColor) }
        }
        if (!origin || !here) {
            Icon(
                Sym.Place, contentDescription = null,
                tint = if (origin) ink else if (here) liveDotColor else DEST_PIN_COLOR,
                modifier = Modifier.align(Alignment.TopCenter)
                    .padding(top = if (origin) 5.dp else 10.dp).size(if (origin) 20.dp else 23.dp),
            )
        }
    }) { label ->
        if (origin) Column(label) {
            EndpointTitle(name, time, color, Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp))
            HorizontalDivider(color = dividerColor)
        } else EndpointTitle(name, time, color, label.padding(vertical = 11.dp))
    }
}

@Composable
private fun TimelineColors.EndpointTitle(name: String, time: String?, color: Color, modifier: Modifier) {
    LabelRow(modifier) {
        Text(
            name, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = color,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        CallTime(time)
    }
}

@Composable
private fun TimelineColors.WalkTimelineRow(
    step: TransitStep,
    done: Boolean,
    active: Boolean,
    onWalkDirections: suspend (LatLng, LatLng) -> List<String>,
) {
    val from = step.walkFrom
    val to = step.walkTo
    val canExpand = from != null && to != null
    var open by remember { mutableStateOf(false) }
    val tint = if (active) liveDotColor else ink
    TimelineRow(Modifier.alpha(if (done) 0.45f else 1f), rail = {
        Canvas(Modifier.matchParentSize()) {
            val iconTop = WALK_ICON_TOP.toPx()
            val iconBottom = iconTop + WALK_ICON_SIZE.toPx()
            drawVerticalDots(3.dp.toPx(), iconTop - 3.dp.toPx(), if (active) liveDotColor.copy(alpha = 0.6f) else dotColor)
            drawVerticalDots(iconBottom + 5.dp.toPx(), size.height - 3.dp.toPx(), dotColor)
            if (active && size.height - iconBottom > 14.dp.toPx()) {
                drawLiveLocationDot((iconBottom + size.height) / 2f, this@WalkTimelineRow)
            }
        }
        RailNode(WALK_ICON_TOP, WALK_ICON_SIZE, if (active) liveDotColor.copy(alpha = 0.16f) else sheetBg) {
            Icon(transitModeIcon(step.mode), contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        }
    }) { label ->
        Column(label) {
            val toggle = if (canExpand) Modifier.stepToggle(8.dp) { open = !open } else Modifier
            LabelRow(Modifier.fillMaxWidth().then(toggle).padding(vertical = 14.dp)) {
                val summary = buildString {
                    append(stringResource(R.string.place_walk))
                    step.durationText?.let { append(" $it") }
                    step.distanceText?.let { append(" ($it)") }
                }
                Text(
                    summary, fontSize = 14.sp, color = tint, modifier = Modifier.weight(1f),
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                )
                if (canExpand) StepsChevron(open, dim, Sym.ChevronRight)
            }
            StepInstructions(open, from, to, dim, onWalkDirections, timeline = true)
            HorizontalDivider(color = dividerColor)
        }
    }
}

private fun Modifier.stepToggle(radius: Dp, onClick: () -> Unit): Modifier {
    val shape = RoundedCornerShape(radius)
    return clip(shape).dpadHighlight(shape).clickable(onClick = onClick)
}

@Composable
private fun TimelineColors.StopTitle(stop: TransitStopTime?, fallback: String = "", color: Color = ink) {
    Text(stop?.name ?: fallback, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = color)
    stop?.code?.let { Text(stringResource(R.string.place_transit_stop_id, it), fontSize = 13.sp, color = dim) }
}

@Composable
private fun TimelineColors.RideTimelineBlock(
    step: TransitStep,
    done: Boolean,
    active: Boolean,
    liveProgress: TransitProgress.LiveRideProgress?,
    topTransferDots: Boolean,
    bottomTransferDots: Boolean,
) {
    val line = step.line ?: return
    val fullBarColor = lineFill(line)
    val bar = remember(fullBarColor, done, this) { RideBar(fullBarColor, done, this) }
    val rowModifier = Modifier.alpha(if (done) 0.48f else 1f)
    val hasBrandSign = line.networkIcon != null || line.lineIcon != null
    val nodeBg = if (dark && !hasBrandSign) Color(0xFF282A2C) else Color(0xFFF1F3F4)
    var stopsOpen by remember(step, active) { mutableStateOf(active && step.intermediateStops.isNotEmpty()) }

    val lastStopIdx = step.intermediateStops.size + 1 // 0 = board, 1..n = intermediates, n+1 = alight
    val liveStopIdx = liveProgress?.stopIndex
    val liveFrac = liveProgress?.segmentFraction ?: 0f

    val boardPassed = liveStopIdx != null && (liveStopIdx > 0 || liveFrac > 0f)
    val liveLeavingBoard = liveStopIdx == 0 && liveFrac > 0f
    TimelineRow(rowModifier, rail = {
        Canvas(Modifier.matchParentSize()) {
            val topY = BOARD_CENTER_Y.toPx()
            if (topTransferDots) {
                drawVerticalDots(2.dp.toPx(), topY - 14.dp.toPx(), dotColor)
            }
            if (liveLeavingBoard && !stopsOpen) {
                val y = topY + (size.height - topY) * liveFrac.coerceIn(0.25f, 0.85f)
                drawProgress(bar, y, top = topY)
            } else {
                val color = if (boardPassed && !liveLeavingBoard) bar.passed else bar.fill
                drawBarSegment(topY, size.height, color, if (boardPassed) null else bar.outline)
                if (liveStopIdx == 0 && liveFrac == 0f) {
                    drawLiveLocationDot(topY + minOf(size.height, 26.dp.toPx()), bar.colors)
                }
            }
        }
        RailNode(BOARD_CENTER_Y - BOARD_NODE / 2, BOARD_NODE, nodeBg) {
            TransitMark(line, if (hasBrandSign) Color(0xFF202124) else ink, if (hasBrandSign) 20.dp else 15.dp)
        }
    }) { label ->
        Column(
            label.padding(top = 5.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val depColor = if (boardPassed) dim else ink
            StopTitle(step.boardStop, line.name, depColor)
            LabelRow(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LegHeading(step, line, depColor, dim, timeline = true)
                    LiveDeparture(step, boardPassed)
                }
                CallTime(step.boardStop?.timeText ?: step.departText, 20.sp, depColor)
            }
            if (step.mode == TransitMode.BIKE_SHARE) {
                BikeShareStopCount(step, pickup = true, dim = dim, startPadding = 0.dp)
            }
        }
    }

    val expandable = step.intermediateStops.isNotEmpty()
    val bike = !expandable && step.mode == TransitMode.BIKE_SHARE
    val rideLabel = buildString {
        step.numStops?.let { append(pluralStringResource(R.plurals.place_transit_stops, it, it)) }
        step.durationText?.let { append(if (isEmpty()) it else " ($it)") }
    }
    if (expandable || bike || rideLabel.isNotEmpty()) {
        val passed = expandable && liveStopIdx != null && liveStopIdx >= 1
        val ratio = when {
            bike || liveStopIdx == null -> null
            !stopsOpen && liveStopIdx in 1 until lastStopIdx ->
                ((liveStopIdx + liveFrac) / lastStopIdx).coerceIn(0.15f, 0.85f)
            liveLeavingBoard && stopsOpen -> liveFrac.coerceIn(0.2f, 0.8f)
            else -> null
        }
        TimelineRow(rowModifier, rail = {
            Canvas(Modifier.matchParentSize()) {
                drawProgress(bar, ratio?.let { size.height * it }, passed = passed)
            }
        }) { label ->
            Column(if (bike) label.padding(vertical = 4.dp) else label) {
                HorizontalDivider(color = dividerColor, modifier = if (bike) Modifier.padding(bottom = 5.dp) else Modifier)
                when {
                    bike -> BikeShareRideSteps(step, rideLabel, dim)
                    expandable -> Row(
                        Modifier.fillMaxWidth().stepToggle(6.dp) { stopsOpen = !stopsOpen }.padding(vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        StepsChevron(stopsOpen, dim)
                        Text(rideLabel, fontSize = 14.sp, color = ink)
                    }
                    else -> Text(rideLabel, fontSize = 14.sp, color = ink, modifier = Modifier.padding(vertical = 11.dp))
                }
            }
        }
    }
    if (stopsOpen) {
        step.intermediateStops.forEachIndexed { index, stop ->
            val stopIndex = index + 1
            val fraction = liveProgress?.takeIf { it.stopIndex == stopIndex }?.segmentFraction
            val passed = liveStopIdx != null && (stopIndex < liveStopIdx || (fraction != null && fraction > 0f))
            IntermediateStopTimelineRow(stop, bar, passed, fraction, active)
        }
    }

    val liveAtAlight = liveStopIdx != null && liveStopIdx >= lastStopIdx
    TimelineRow(rowModifier, rail = {
        Canvas(Modifier.matchParentSize()) {
            val cx = size.width / 2f
            val cy = 20.dp.toPx()
            val bw = BAR_WIDTH.toPx()
            val r = bw / 2f
            val capColor = if (liveAtAlight) bar.passed else bar.fill
            drawBarSegment(0f, cy, capColor, if (liveAtAlight) null else bar.outline)
            drawCircle(color = capColor, radius = r, center = Offset(cx, cy))
            if (bar.outline != null && !liveAtAlight) {
                drawArc(
                    bar.outline, startAngle = 0f, sweepAngle = 180f, useCenter = false,
                    topLeft = Offset(cx - r, cy - r), size = Size(bw, bw), style = Stroke(1.dp.toPx()),
                )
            }
            if (liveAtAlight) {
                drawLiveLocationDot(cy, bar.colors)
            } else {
                val alightDot = if (fullBarColor.luminance() > 0.65f) Color(0xFF202124) else Color.White
                drawCircle(color = alightDot, radius = 4.dp.toPx(), center = Offset(cx, cy))
            }
            if (bottomTransferDots) {
                drawVerticalDots(cy + r + 5.dp.toPx(), size.height - 2.dp.toPx(), dotColor)
            }
        }
    }) { label ->
        Column(label) {
            HorizontalDivider(color = dividerColor)
            val alight = step.alightStop
            LabelRow(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    StopTitle(alight)
                    if (step.mode == TransitMode.BIKE_SHARE) {
                        BikeShareStopCount(step, pickup = false, dim = dim, startPadding = 0.dp)
                    }
                }
                CallTime(alight?.timeText ?: step.arriveText)
            }
            HorizontalDivider(color = dividerColor)
        }
    }
}

@Composable
private fun TimelineColors.IntermediateStopTimelineRow(
    stop: TransitStopTime,
    bar: RideBar,
    passed: Boolean,
    liveFraction: Float?,
    active: Boolean,
) {
    val liveAtStop = liveFraction == 0f
    TimelineRow(Modifier.dpadReadable(), rail = {
        Canvas(Modifier.matchParentSize()) {
            val y = when {
                liveAtStop -> center.y
                liveFraction != null -> center.y + center.y * liveFraction.coerceIn(0.25f, 0.9f)
                else -> null
            }
            drawProgress(bar, y, passed = passed, showStop = !liveAtStop)
        }
    }) { label ->
        LabelRow(label.padding(vertical = 4.dp)) {
            Text(
                stop.name,
                fontSize = 13.5.sp,
                fontWeight = if (liveAtStop) FontWeight.SemiBold else FontWeight.Normal,
                color = when {
                    liveAtStop -> liveDotColor
                    passed -> dim.copy(alpha = 0.45f)
                    active -> ink.copy(alpha = 0.92f)
                    else -> dim
                },
                modifier = Modifier.weight(1f),
            )
            CallTime(stop.timeText, 12.sp, if (passed) dim.copy(alpha = 0.4f) else dim)
        }
    }
}

@Composable
private fun TimelineColors.CallTime(time: String?, size: TextUnit = 14.sp, color: Color = ink) {
    if (time != null) Text(time, style = TextStyle(
        fontSize = size, fontWeight = FontWeight.Normal, color = color, fontFeatureSettings = "tnum",
    ))
}

@Composable
private fun TimelineColors.LiveDeparture(step: TransitStep, passed: Boolean) {
    val delay = step.delayText
    val scheduled = step.boardStop?.scheduledText
    if (delay == null && scheduled == null) return
    val statusColor = when {
        passed -> dim.copy(alpha = 0.7f)
        delay != null -> transitStatusRed(dark)
        else -> transitStatusGreen(dark)
    }
    val status = delay ?: stringResource(R.string.place_transit_live)
    Text(buildAnnotatedString {
        withStyle(SpanStyle(color = statusColor)) { append(status) }
        if (scheduled != null) {
            val strike = if (delay != null) TextDecoration.LineThrough else TextDecoration.None
            withStyle(SpanStyle(color = dim)) { append("  ·  ") }
            withStyle(SpanStyle(color = dim, textDecoration = strike)) { append(scheduled) }
        }
    }, fontSize = 13.sp)
}

private fun DrawScope.drawLiveLocationDot(y: Float, colors: TimelineColors) {
    val location = Offset(center.x, y)
    drawCircle(colors.liveDotColor.copy(alpha = 0.28f), 9.5.dp.toPx(), location)
    drawCircle(colors.sheetBg, 6.dp.toPx(), location)
    drawCircle(colors.liveDotColor, 4.2.dp.toPx(), location)
}

private class RideBar(color: Color, done: Boolean, val colors: TimelineColors) {
    val passed = color.copy(alpha = if (colors.dark) 0.28f else 0.34f)
    val fill = if (done) passed else color
    val outline = if (!done && BadgeContrast.needsOutline(color, colors.dark)) colors.dim.copy(alpha = 0.4f) else null
    val stopDot = if (color.luminance() > 0.55f) Color(0xFF202124).copy(alpha = 0.45f) else Color.White.copy(alpha = 0.88f)
}

/** Draw a continuous bar, fading the part behind the rider. Stop dots sit below the live marker. */
private fun DrawScope.drawProgress(
    bar: RideBar,
    liveY: Float?,
    top: Float = 0f,
    passed: Boolean = false,
    showStop: Boolean = false,
) {
    val split = liveY ?: if (passed) size.height else top
    drawBarSegment(top, split, bar.passed, null)
    drawBarSegment(split, size.height, bar.fill, bar.outline)
    if (showStop) {
        val color = when {
            liveY != null -> bar.stopDot.copy(alpha = 0.5f)
            passed -> bar.stopDot.copy(alpha = 0.45f)
            else -> bar.stopDot
        }
        drawCircle(color, radius = if (passed) 2.6.dp.toPx() else 2.8.dp.toPx(), center = center)
    }
    if (liveY != null) drawLiveLocationDot(liveY, bar.colors)
}

private fun DrawScope.drawBarSegment(top: Float, bottom: Float, color: Color, outline: Color?) {
    if (bottom <= top) return
    val cx = center.x
    val bw = BAR_WIDTH.toPx()
    val half = bw / 2f
    // Slight vertical overlap (0.5px) prevents sub-pixel hairlines between stacked rows.
    drawRect(color = color, topLeft = Offset(cx - half, top - 0.5f), size = Size(bw, bottom - top + 1f))
    if (outline != null) {
        val sw = 1.dp.toPx()
        drawLine(outline, Offset(cx - half, top), Offset(cx - half, bottom), strokeWidth = sw)
        drawLine(outline, Offset(cx + half, top), Offset(cx + half, bottom), strokeWidth = sw)
    }
}

private fun DrawScope.drawVerticalDots(startY: Float, endY: Float, color: Color) {
    val r = 2.75.dp.toPx()
    val step = 9.dp.toPx()
    var y = startY
    while (y <= endY - r) {
        drawCircle(color = color, radius = r, center = Offset(center.x, y))
        y += step
    }
}
