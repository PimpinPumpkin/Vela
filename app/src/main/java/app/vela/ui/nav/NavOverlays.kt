package app.vela.ui.nav

import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.IconButton
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.navigationBarsPadding
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import app.vela.ui.map.coversMap
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.animation.core.animateFloat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.Lane
import app.vela.core.model.ManeuverType
import app.vela.ui.SheetPalette
import app.vela.ui.formatArrivalClock
import kotlinx.coroutines.launch
import app.vela.ui.formatDistance
import app.vela.ui.formatDuration
import app.vela.ui.theme.isAppInDarkTheme
import app.vela.ui.theme.isAppInAmoled
import androidx.compose.foundation.BorderStroke
// D-pad-only operation (docs/dpad.md) — one import block so upstream merges stay clean.
import androidx.compose.foundation.focusable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import app.vela.ui.dpadFieldEscape
import app.vela.ui.dpadAutoFocus
import app.vela.ui.dpadHighlight
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor

/**
 * Top banner during navigation, styled like Google's: a large directional turn
 * arrow for [type], the distance to the maneuver, the instruction with any
 * **highway/exit shields** pulled out of the text, a **lane-guidance** strip
 * (from [laneHint]), and a compact "then <icon>" preview of the maneuver after
 * this one ([nextText]/[nextType]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ManeuverBanner(
    text: String,
    distanceMeters: Double,
    type: ManeuverType = ManeuverType.STRAIGHT,
    // Roundabout shape for [type], when the router measured one - lets the glyph be drawn at the
    // real exit angle and circulation instead of a fixed picture (issue #259). Null draws neutral.
    roundabout: app.vela.core.model.RoundaboutGeometry? = null,
    ref: String? = null,
    // The road the shown maneuver enters, written as it stands in [text] (shortened, romanized).
    // When [text] contains it, the card puts it on its own large line ([TurnCardText]).
    road: String? = null,
    laneHint: String? = null,
    lanes: List<Lane> = emptyList(),
    nextText: String? = null,
    nextType: ManeuverType? = null,
    nextRoundabout: app.vela.core.model.RoundaboutGeometry? = null,
    nextRef: String? = null,
    currentRef: String? = null, // highway ref of the road being driven -> persistent shield chip
    nextDistanceMeters: Double? = null,
    // Destination lines for the ARRIVE step (name + address, either may be blank — offline
    // routing can have only a street, an address, or nothing but the tapped coordinates).
    destName: String? = null,
    destAddress: String? = null,
    // Approach gate for lane arrows AND the compound "then" row — speed-scaled by the caller
    // (max(800 m, v×30 s)): a 75 mph exit needs the lanes ~1 km out, a city turn at 800 m.
    laneShowM: Double = LANE_SHOW_M,
    previewing: Boolean = false,
    // Off-route latch: the banner headline becomes "Rerouting..." (Google-style) instead of a stale
    // old-route instruction. Step preview still shows the previewed step normally.
    offRoute: Boolean = false,
    // Off the route with no signal and no way back planned (NavSession): "No signal" and where
    // the route is, instead of a "Rerouting..." that never ends.
    backToRoute: app.vela.core.nav.BackToRoute? = null,
    // OpenStreetMap bans this turn and the way round was too long to take instead (TurnBans):
    // a warning line under the instruction.
    mayBeBanned: Boolean = false,
    onPreviewNext: () -> Unit = {},
    onPreviewPrev: () -> Unit = {},
    onExitPreview: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // Swiping the banner left/right walks the upcoming steps (Google-style): the
    // card grays out, shows that step, and the map's preview marker + camera move
    // there (driven by previewStepIndex). Tapping it resumes live guidance.
    // Google's banner is a DARK FREEWAY GREEN (#00654F, pixel-sampled off the
    // app): white ink, Roboto (the app font - no brand font on the banner).
    // Vela's own theme draws Google's card: the day green, the night teal while the map is dark,
    // and a swiped-ahead step in Google's preview gray, all with white ink. With the wallpaper's
    // colors on, the card takes them: the live card the scheme's primary container and a
    // swiped-ahead step its surface variant, each with its own ink. The "Then" tab under the live
    // card is a shade darker than the card either way.
    val night = app.vela.ui.theme.isMapDark()
    val material = app.vela.ui.theme.wallpaperColorsInUse()
    val scheme = MaterialTheme.colorScheme
    val container = when {
        material -> if (previewing) scheme.surfaceVariant else scheme.primaryContainer
        previewing -> NavPreviewGray
        night -> NavBannerTeal
        else -> NavBannerGreen
    }
    val content = if (material) (if (previewing) scheme.onSurfaceVariant else scheme.onPrimaryContainer)
    else androidx.compose.ui.graphics.Color.White
    val thenContainer = when {
        material -> androidx.compose.ui.graphics.lerp(container, androidx.compose.ui.graphics.Color.Black, 0.15f)
        night -> NavThenTeal
        else -> NavThenGreen
    }
    val previewSaid = stringResource(R.string.nav_preview_tap_resume)
    // The card tracks your finger as you drag (translationX = offsetX); on release
    // past a threshold it slides the rest of the way out, swaps to the next/prev
    // step, then the new card slides in from the opposite edge — like flicking a
    // pager. Below threshold it springs back.
    // The "Then" tab hangs off the card's lower left: the card's corner is square where they meet.
    // Off the route the old route's next step and lanes are stale: neither shows while it asks
    // for a new one, nor with no signal to ask with.
    val offLine = (offRoute || backToRoute != null) && !previewing
    // A swiped-ahead step shows no "Then" tab, as Google's does not.
    val thenShown = nextText != null && nextType != null && isCompoundNext(nextDistanceMeters) &&
        !previewing && distanceMeters <= laneShowM && !offLine
    // A long next step can make the tab as wide as the card: then the right corner squares off too.
    var cardW by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var tabW by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val tabSpans = thenShown && tabW > 0 && tabW >= cardW - 2
    val offsetX = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    // `pointerInput(Unit)` builds the gesture detector ONCE, capturing these lambdas
    // as they were at first composition — which closed over the *first* step index.
    // Without this, every swipe re-ran previewStep(liveStep+1) → the same card forever.
    // rememberUpdatedState keeps the captured refs pointing at the latest lambdas.
    val latestNext by rememberUpdatedState(onPreviewNext)
    val latestPrev by rememberUpdatedState(onPreviewPrev)
    // COMPACT mode on very short screens (ported from alltechdev/vela-dpad, credit ars18):
    // the 54dp glyph + full paddings buried the map on sub-500dp-tall displays, so the banner
    // shrinks its chrome there. Ordinary phones and tall head units never trip the gate.
    val compact = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 500
    // LARGE TEXT: in portrait the card and its "Then" tab stay within BANNER_MAX_FRACTION of the
    // screen. Past it the card's text steps down, never below the default size, and tries one step
    // back up at each new maneuver (never within one, so it cannot flip between two sizes).
    val baseDensity = LocalDensity.current
    val conf = LocalConfiguration.current
    // In real px (the configuration's density): "Interface size" scales LocalDensity, not the screen.
    val capPx = if (conf.screenHeightDp > conf.screenWidthDp) {
        (conf.screenHeightDp * conf.densityDpi / 160f * BANNER_MAX_FRACTION).roundToInt()
    } else Int.MAX_VALUE
    val fitFloor = (1f / baseDensity.fontScale).coerceAtMost(1f)
    val fit = remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
    LaunchedEffect(text, type, previewing, offRoute) {
        if (fit.floatValue < 1f) fit.floatValue = (fit.floatValue / BANNER_FIT_STEP).coerceAtMost(1f)
    }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalDensity provides androidx.compose.ui.unit.Density(baseDensity.density, baseDensity.fontScale * fit.floatValue),
    ) {
    // Main card + detached "then" strip share the caller's slot, so measured
    // offsets below (compass, chips) stay right.
    Column(
        modifier.onSizeChanged { s ->
            if (s.height > capPx && fit.floatValue > fitFloor + 0.001f) {
                val step = (capPx.toFloat() / s.height).coerceIn(BANNER_FIT_MIN_STEP, BANNER_FIT_STEP)
                fit.floatValue = (fit.floatValue * step).coerceAtLeast(fitFloor)
            }
        },
    ) {
    Card(
        Modifier
            .fillMaxWidth()
            .onSizeChanged { cardW = it.width }
            .graphicsLayer { translationX = offsetX.value }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onHorizontalDrag = { change, dx ->
                        change.consume()
                        scope.launch { offsetX.snapTo(offsetX.value + dx) }
                    },
                    onDragEnd = {
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        scope.launch {
                            when {
                                offsetX.value <= -110f -> {
                                    offsetX.animateTo(-w); latestNext(); offsetX.snapTo(w); offsetX.animateTo(0f)
                                }
                                offsetX.value >= 110f -> {
                                    offsetX.animateTo(w); latestPrev(); offsetX.snapTo(-w); offsetX.animateTo(0f)
                                }
                                else -> offsetX.animateTo(0f)
                            }
                        }
                    },
                )
            }
            // D-pad step preview (docs/dpad.md): focus the banner, then LEFT/RIGHT walk the
            // upcoming steps (the key mirror of the swipe above); OK resumes live guidance
            // (via the clickable below while previewing). Placed BEFORE the clickable so key
            // events bubbling up from its focus target reach this handler; the extra
            // focusable() only exists when the clickable isn't there (one focus stop always).
            .dpadHighlight(RoundedCornerShape(12.dp))
            .onKeyEvent { ev ->
                val previewKey = ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight
                when {
                    !previewKey -> false
                    ev.type != KeyEventType.KeyUp -> true // consume the DOWN so focus doesn't move
                    ev.key == Key.DirectionRight -> { latestNext(); true }
                    else -> { latestPrev(); true }
                }
            }
            .then(
                // The gray says it is a preview, as on Google's card; a screen reader hears it.
                if (previewing) Modifier.semantics { stateDescription = previewSaid }.clickable(onClick = onExitPreview) else Modifier.focusable(),
            ),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomEnd = if (tabSpans) 0.dp else 24.dp, bottomStart = if (thenShown) 0.dp else 24.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
    ) {
        val noSignal = backToRoute != null && !previewing
        val rerouting = (offRoute || noSignal) && !previewing
        val full = text.ifEmpty { stringResource(R.string.nav_maneuver_continue) }
        val strings = app.vela.core.i18n.NavStringsRegistry.current()
        // Sentence layout: headline = the SPOKEN form of the instruction (primary sign destination
        // only), so the card and the voice can never disagree; the chips row carries the stylized
        // route + exit. The sign's secondary cities ([rest]) are a dim one-liner, subordinate, and
        // harmless if a monster sign ellipsizes it (user-agreed design 2026-07-16).
        val headline = strings.spokenSign(full)
        val rest = if (headline.length < full.length) full.substring(headline.length).trim(':', ' ') else ""
        val signs = if (rerouting) emptyList() else roadSigns(text, aheadRef(type, ref, currentRef))
        // Glance layout, placed as Google's card places it: the arrow, then the distance on top,
        // the exit tab and shields on their own row (with the sign's streets beside them), and ONE
        // large line for where you are going: the road entered, or the sign's towns. The verb is
        // not shown (the arrow and the exit tab say it); a roundabout keeps its exit phrase.
        // Depart ("Head north"), the arrival, rerouting and a step the language cannot take apart
        // keep the sentence layout.
        val parts = if (rerouting || type == ManeuverType.ARRIVE || type == ManeuverType.DEPART) null
        else app.vela.core.nav.TurnCardText.of(full, road, strings.signDestination(full), signs.map { it.label })
        val glance = parts != null
        // The road you're ON, as its stylized shield - persistent for the whole stretch (user
        // 2026-07-16: on the TOP card, and always, not only when a maneuver mentions the route).
        // Skipped when the upcoming maneuver's own chips already show the same route, and while
        // rerouting (the headline owns the row).
        val cur = if (rerouting) null else currentRef?.trim()?.replace(WS_RUN, " ")
            ?.uppercase()?.takeIf { c ->
                c.isNotBlank() && !app.vela.core.nav.isHistoricRef(c) && signs.none { routeKey(it.label) == routeKey(c) }
            }
        val padV = when {
            compact -> 8.dp
            glance -> 12.dp
            else -> 16.dp
        }
        // Only show lane guidance when you're actually APPROACHING the maneuver (Google-style):
        // otherwise the arrows sit there for miles telling you to pick a lane for an exit way
        // ahead. In step preview (swiping ahead) always, since you're inspecting a step.
        val laneOn = (previewing || distanceMeters <= laneShowM) && !offLine && (lanes.isNotEmpty() || laneHint != null)
        // At a glance the arrow is as large as Google's and sits nearer the card's edge, so the
        // text starts where Google's does.
        val padStart = when {
            compact -> 12.dp
            glance -> 6.dp
            else -> 18.dp
        }
        Column {
        Column(
            Modifier.padding(
                start = padStart,
                end = if (compact) 12.dp else 18.dp,
                top = padV,
                bottom = if (laneOn) 8.dp else padV,
            ),
        ) {
            Row(verticalAlignment = if (glance) Alignment.Top else Alignment.CenterVertically) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // The refresh glyph SPINS while rerouting (user 2026-07-16: nothing moved, so a
                    // slow fetch read as frozen). The angle is read in graphicsLayer - a draw-phase
                    // read, so the infinite transition never recomposes the banner; it only exists
                    // while rerouting is showing at all.
                    if (noSignal) {
                        Icon(Sym.PublicOff, contentDescription = null, modifier = Modifier.size(if (compact) 36.dp else 54.dp))
                    } else if (rerouting) {
                        val spin = androidx.compose.animation.core.rememberInfiniteTransition(label = "reroute")
                        val angle by spin.animateFloat(
                            initialValue = 0f, targetValue = 360f,
                            animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                                androidx.compose.animation.core.tween(1100, easing = androidx.compose.animation.core.LinearEasing),
                            ),
                            label = "reroute-angle",
                        )
                        Icon(
                            Sym.Refresh,
                            contentDescription = null,
                            modifier = Modifier
                                .size(if (compact) 36.dp else 54.dp)
                                .graphicsLayer { rotationZ = angle },
                        )
                    } else Icon(
                        if (isRoundabout(type)) rememberRoundaboutGlyph(roundabout) else maneuverIcon(type),
                        // In the glance layout the arrow stands for the verb the card no longer
                        // writes, so a screen reader hears the whole instruction from it.
                        contentDescription = if (glance) full else null,
                        modifier = Modifier.size(
                            when {
                                compact -> 36.dp
                                glance -> 72.dp // Google's arrow, beside two lines of text
                                else -> 54.dp
                            },
                        ),
                    )
                }
                Spacer(Modifier.width(if (compact) 10.dp else if (glance) 6.dp else 16.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // One line that shrinks to fit beside the shield: wrapped at large text it
                        // took two headline lines. Reset only when its length changes, not on
                        // every distance tick.
                        val distText = when {
                            noSignal -> stringResource(R.string.nav_no_signal)
                            rerouting -> stringResource(R.string.nav_rerouting)
                            else -> formatDistance(distanceMeters)
                        }
                        // At a glance the distance sits above the road, a size under it and in
                        // the regular weight, as on Google's card.
                        val distStyle = when {
                            glance && compact -> MaterialTheme.typography.titleMedium
                            glance -> MaterialTheme.typography.titleLarge.copy(fontSize = 26.sp)
                            compact -> MaterialTheme.typography.titleLarge
                            else -> MaterialTheme.typography.headlineMedium
                        }
                        FitText(
                            distText,
                            style = distStyle.copy(fontWeight = if (glance) FontWeight.Normal else FontWeight.Bold),
                            color = LocalContentColor.current,
                            modifier = Modifier.weight(1f),
                            resetKey = distText.length,
                        )
                        if (cur != null) {
                            Spacer(Modifier.width(8.dp))
                            SignChip(Sign(isExit = false, label = cur), onBanner = true)
                        }
                    }
                    // The sign's streets ride beside the exit tab, as Google writes "519B J St".
                    val signRoads = parts?.signRoads.orEmpty()
                    if (signs.isNotEmpty() || signRoads.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(top = 2.dp, bottom = 1.dp),
                        ) {
                            signs.forEach { SignChip(it, onBanner = true, exitLeft = exitOnLeft(type)) }
                            if (signRoads.isNotEmpty()) Text(
                                roadNames(signRoads),
                                style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.align(Alignment.CenterVertically).clearAndSetSemantics { },
                            )
                        }
                    }
                    if (noSignal && backToRoute != null) {
                        val far = formatDistance(backToRoute.meters)
                        Text(
                            stringResource(
                                when (backToRoute.side) {
                                    app.vela.core.nav.BackToRoute.Side.LEFT -> R.string.nav_back_to_route_left
                                    app.vela.core.nav.BackToRoute.Side.RIGHT -> R.string.nav_back_to_route_right
                                    app.vela.core.nav.BackToRoute.Side.AHEAD -> R.string.nav_back_to_route_ahead
                                    app.vela.core.nav.BackToRoute.Side.BEHIND -> R.string.nav_back_to_route_behind
                                    null -> R.string.nav_back_to_route_away
                                },
                                far,
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = BANNER_HEADLINE_LINES,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (parts != null) Column(Modifier.clearAndSetSemantics { }) {
                        if (isRoundabout(type) && parts.lead.isNotEmpty()) Text(
                            parts.lead,
                            style = MaterialTheme.typography.bodyLarge,
                            color = content.copy(alpha = 0.85f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        // Empty when the sign named only the route the chips already show.
                        // Google's sizes: the road in medium, a sign's towns in the regular weight.
                        if (parts.main.isNotEmpty()) {
                            val mainStyle = (if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium.copy(fontSize = 28.sp))
                                .copy(fontWeight = if (parts.towns) FontWeight.Normal else FontWeight.Medium)
                            if (parts.towns && " / " in parts.main) {
                                // A sign's towns keep to one line, as Google's card does: as many as fit,
                                // the first at least (it may wrap). The voice still reads the whole sign.
                                androidx.compose.foundation.layout.BoxWithConstraints {
                                    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
                                    val w = constraints.maxWidth
                                    val shown = remember(parts.main, w, mainStyle) {
                                        val towns = parts.main.split(" / ")
                                        (towns.size downTo 2).map { towns.take(it).joinToString(" / ") }.firstOrNull { t ->
                                            !measurer.measure(roadNames(t), mainStyle, maxLines = 1, constraints = Constraints(maxWidth = w)).hasVisualOverflow
                                        } ?: towns.first()
                                    }
                                    Text(roadNames(shown), style = mainStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            } else Text(roadNames(parts.main), style = mainStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (parts.sub.isNotEmpty()) Text(
                            parts.sub,
                            style = MaterialTheme.typography.bodyLarge,
                            color = content.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else if (!rerouting) {
                        Text(
                            headline,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = BANNER_HEADLINE_LINES,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (rest.isNotBlank()) Text(
                            rest,
                            style = MaterialTheme.typography.bodyMedium,
                            color = content.copy(alpha = 0.8f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (mayBeBanned && !rerouting) TurnBanWarning(content)
                    // The arrive step names WHERE you're arriving (Google-style): the business or
                    // label, and its address when that adds anything. Skip a line that would just
                    // repeat the instruction text.
                    if (type == ManeuverType.ARRIVE) {
                        val name = destName?.trim().orEmpty()
                        val addr = destAddress?.trim()?.takeIf { it.isNotEmpty() && !it.equals(name, ignoreCase = true) }
                        if (name.isNotEmpty() && !text.contains(name, ignoreCase = true)) {
                            Text(
                                name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                        addr?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium, color = content.copy(alpha = 0.85f))
                        }
                    }
                }
            }
        }
        // Lanes on a darker strip across the card's foot, centered, as on Google's card: the real
        // per-lane diagram from OSRM (a cell per lane, the arrows for THIS turn lit) when we have
        // it, else the count-based hint from Google's markup.
        if (laneOn) {
            Box(
                // The per-lane diagram brings its own margins, Google's: the strip is 56 dp.
                Modifier.fillMaxWidth().background(if (previewing && !material) NavPreviewStrip else Color.Black.copy(alpha = 0.22f))
                    .padding(vertical = if (lanes.isNotEmpty()) 0.dp else 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                // With the wallpaper's colors the unlit arrows sit halfway between the ink and the strip,
                // so they stay faint but visible on a pale card as on a dark one.
                val laneDim = if (material) androidx.compose.ui.graphics.lerp(content, Color.Black.copy(alpha = 0.22f).compositeOver(container), 0.55f) else null
                if (lanes.isNotEmpty()) LaneDiagram(lanes, type, on = content, plain = true, compact = compact, dimInk = laneDim)
                else laneHint?.let { LaneGuide(it, type, on = content) }
            }
        }
        }
    }
        // Detached Google-style "then" strip: its own smaller, darker tab under the main
        // card - just "then <arrow> <full instruction>", no shield chip, no distance.
        // Same compound + approach gates as the old inline row.
        if (thenShown) {
            // Google's "Then" tab: hangs off the card's lower left, a shade darker than the card.
            Card(
                // As wide as its text needs, up to the whole card.
                Modifier.fillMaxWidth().wrapContentWidth(Alignment.Start).onSizeChanged { tabW = it.width },
                shape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp),
                colors = CardDefaults.cardColors(containerColor = thenContainer, contentColor = content),
            ) {
                Row(
                    Modifier.padding(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.nav_compound_then).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        if (isRoundabout(nextType)) rememberRoundaboutGlyph(nextRoundabout) else maneuverIcon(nextType),
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    // Vela says what the next step is; Google's tab shows the arrow alone. The short
                    // form ("Exit 72B toward CA 113 N"), in two lines so a long street name wraps
                    // instead of running off the tab (issue #799).
                    Text(app.vela.core.i18n.NavStringsRegistry.current().cue(nextText), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    }
}

/** The turn card's most height in portrait, as a fraction of the screen (large text). */
private const val BANNER_MAX_FRACTION = 0.33f
/** One step of the card's text toward fitting, and back up at a new maneuver. */
private const val BANNER_FIT_STEP = 0.9f
/** The largest single step down, for a card far over its height. */
private const val BANNER_FIT_MIN_STEP = 0.7f
/** The instruction's most lines before it is cut with an ellipsis. */
private const val BANNER_HEADLINE_LINES = 3

// Show the lane diagram only within this distance of the maneuver (~0.5 mi) — beyond it the arrows are
// just noise telling you to pick a lane for an exit miles ahead.
internal const val LANE_SHOW_M = 800.0

/** [text] in a first-strong isolate (U+2068 .. U+2069): a figure and its unit ("15.3 mi") keep
 *  their order and stay together inside a line in a right-to-left language. */
internal fun bidiIsolate(text: String): String = "\u2068" + text + "\u2069"

/** Google's nav-banner freeway green, pixel-sampled off the Maps app (#00654F). */
internal val NavBannerGreen = androidx.compose.ui.graphics.Color(0xFF00654F)

/** Google's night teal for the live card, and the darker "Then" tab under each card: the night tab
 *  is sampled off Google Maps; the day tab is the day green darkened by the same ratio. */
internal val NavBannerTeal = androidx.compose.ui.graphics.Color(0xFF015F61)
internal val NavThenTeal = androidx.compose.ui.graphics.Color(0xFF005153)
internal val NavThenGreen = androidx.compose.ui.graphics.Color(0xFF005643)

/** Google's card for a swiped-ahead step and the lane strip under it, sampled off Google Maps. */
internal val NavPreviewGray = androidx.compose.ui.graphics.Color(0xFF5F6368)
internal val NavPreviewStrip = androidx.compose.ui.graphics.Color(0xFF474747)
// The nav bottom bar as a drag handle (see NavControls): how far it must be lifted to commit to
// the step sheet, how far it may lift at all, and the upward fling speed that commits regardless.
private const val NAV_BAR_LIFT_COMMIT_DP = 56
private const val NAV_BAR_LIFT_MAX_FRACTION = 0.5f // of the screen height: the sheet's list cap
private const val NAV_BAR_FLING_PX_S = 900f

// A "then <next>" compound preview only makes sense when the next maneuver closely follows this one
// (~0.3 mi) — an exit-then-merge, not a turn 5 miles later. Matches Google's compound-maneuver treatment.
private const val COMPOUND_M = 500.0

/** True when the next maneuver follows closely enough to show the compound "then …" preview. */
internal fun isCompoundNext(nextDistanceMeters: Double?): Boolean =
    nextDistanceMeters != null && nextDistanceMeters <= COMPOUND_M

// An exit number after the word for exit, in English and in Romanian ("ieșirea"), the two
// languages whose turn card drops the sentence for the sign (TurnCardText). The number has a
// digit, so "the 1st exit onto" and "the exit toward" make no tab.
private val EXIT_RE = Regex("""\b(?:exit|ie[șş]irea)\s+((?=[\w-]*\d)\w[\w-]*)""", RegexOption.IGNORE_CASE)
// I / US / SR / Hwy (space or dash), plus any 2-letter-DASH-number for state/provincial routes
// (TX-35, ON-401, CA-99) — the dash keeps it route-like so it doesn't grab random "to 5" text;
// parseRouteRef's state set then filters an unknown 2-letter prefix back to a plain chip.
// The bare two-letter state alternative ("NV 28", "NV-28") is CASE-SENSITIVE inside the otherwise
// case-insensitive pattern ((?-i:...)) - a case-blind "[a-z]{2} \d+" would turn "on 5" and "to 96"
// into shields. It previously required the hyphen form, so OSRM's spaced "NV 28" never chipped
// (user replay report 2026-07-16).
// An ordinal ("12th") is a street's number, never a route's. A compass pair and a number with a
// street word after it ("SW 3 Rd") is a street; without one, NE 2 is Nebraska's route 2.
// A capital letter written against the number is part of it ("US 31W", "I-35E"); a direction
// follows a space. A business, alternate, bypass, spur, loop, truck or connector route keeps its
// banner word ("I 80 Business"), and a frontage road is no route.
/** Street words that make "SW 3 Rd" a street ([ROUTE_RE]). */
private const val STREET_WORDS = "St|Street|Ave|Av|Avenue|Rd|Road|Blvd|Boulevard|Dr|Drive|Ln|Lane|Ct|Court|Pl|Place|Way|Ter|Terrace|Cir|Circle|Pkwy|Parkway|Trl|Trail|Sq|Square"
private val ROUTE_RE = Regex(
    """\b(?:(?:I|US|CA|SR|US-?Hwy|Hwy)[-\s]?\d+|(?-i:(?:NW|NE|SW|SE)[-\s]\d+(?!\s+(?i:$STREET_WORDS)\b)|(?!(?:NW|NE|SW|SE)\b)[A-Z]{2}[-\s]\d+))""" +
        """(?!\d|(?:st|nd|rd|th)\b)(?-i:[A-Z](?![A-Za-z]))?(?!\s+Frontage\b)(?:\s+(?:Business|Bus|Alternate|Alt|Bypass|Byp|Spur|Loop|Truck|Connector|Conn)\b)?(?:\s[NSEW]\b)?""",
    RegexOption.IGNORE_CASE,
)

/** A historic marker straight after a route number ("US 40 Hist"). */
private val HIST_AFTER = Regex("""\s+Hist(oric)?\b""", RegexOption.IGNORE_CASE)

/** The direction letter at the end of a route label ("I 5 N", "I 80 BUS E"). A letter written
 *  against the number ("I-35E") is part of the number. */
private val ROUTE_DIR = Regex("""(?<=[0-9A-Z])\s([NSEW])$""")

/** Names as the turn card writes them: each name's closing street word ("St", "Blvd") smaller,
 *  as Google's card does. Names are split at the card's " / ". */
private fun roadNames(text: String): androidx.compose.ui.text.AnnotatedString =
    androidx.compose.ui.text.buildAnnotatedString {
        text.split(" / ").forEachIndexed { i, name ->
            if (i > 0) append(" / ")
            val t = app.vela.core.util.RoadNameShort.trailingType(name)
            if (t == null) append(name)
            else {
                // A no-break space keeps the small word on the line with the last word of the name:
                // a wrap left "Hwy" alone under "Dwight D. Eisenhower".
                append(name.substring(0, name.length - t.length).trimEnd()); append('\u00A0')
                pushStyle(androidx.compose.ui.text.SpanStyle(fontSize = 0.6.em)); append(t); pop()
            }
        }
    }

/** True when the exit leaves on the left, so its tab's arrow points that way. */
internal fun exitOnLeft(type: ManeuverType): Boolean = when (type) {
    ManeuverType.RAMP_LEFT, ManeuverType.SLIGHT_LEFT, ManeuverType.KEEP_LEFT, ManeuverType.FORK_LEFT,
    ManeuverType.TURN_LEFT, ManeuverType.SHARP_LEFT -> true
    else -> false
}

/** A highway shield or exit tab extracted from an instruction. */
internal data class Sign(val isExit: Boolean, val label: String)

/** Pull route shields ("I-80 E") and the exit tab ("Exit 71") out of an instruction so they can be
 *  rendered as Google-style badges. [explicitRef] is the maneuver's own ref field (OSRM's `ref`): a
 *  highway can have a NAME in the text and a ref that never appears there ("Continue onto Yolo Causeway",
 *  ref "I 80"), so pass it to still get the shield. */
internal fun roadSigns(text: String, explicitRef: String? = null): List<Sign> {
    val seen = HashSet<String>()
    val bothWays = HashSet<String>()
    val out = ArrayList<Sign>()
    EXIT_RE.find(text)?.let {
        val label = "Exit ${it.groupValues[1]}"
        if (seen.add(label.lowercase())) out.add(Sign(isExit = true, label = label))
    }
    explicitRef?.trim()?.replace(WS_RUN, " ")?.uppercase()?.let { app.vela.core.nav.shortQualifiers(it) }?.takeIf { it.isNotBlank() && !app.vela.core.nav.isHistoricRef(it) }?.let {
        if (seen.add(routeKey(it))) out.add(Sign(isExit = false, label = it))
    }
    ROUTE_RE.findAll(text).forEach { m ->
        // "US 40 Hist" is a historic route, not signed as US 40 today: no shield.
        if (HIST_AFTER.matchesAt(text, m.range.last + 1)) return@forEach
        val label = app.vela.core.nav.shortQualifiers(m.value.trim().replace(WS_RUN, " ").uppercase())
        val k = routeKey(label)
        // A bare "Hwy 71" in a name says no system: it is the route the card already shields with
        // that number ("SH 71", "US 50"), not a second one.
        val bareHwy = label.startsWith("HWY")
        val number = app.vela.core.nav.parseRouteRef(label).number
        if (bareHwy && number.isNotEmpty() && out.any { !it.isExit && app.vela.core.nav.parseRouteRef(it.label).number == number }) return@forEach
        if (seen.add(k)) out.add(Sign(isExit = false, label = label))
        else {
            val i = out.indexOfFirst { !it.isExit && routeKey(it.label) == k }
            if (i >= 0 && k !in bothWays) {
                val had = out[i].label
                val dirHad = ROUTE_DIR.find(had)?.groupValues?.get(1)
                val dirNew = ROUTE_DIR.find(label)?.groupValues?.get(1)
                if (dirHad != null && dirNew != null && dirHad != dirNew) {
                    // "toward I 5 N, I 5 S": the ramp serves both ways, so the shield has none.
                    bothWays.add(k)
                    out[i] = Sign(isExit = false, label = had.replace(ROUTE_DIR, "").trimEnd())
                } else if (dirNew != null && dirHad == null) {
                    // The same route from the ref, without its direction: the text's "I 80 E" keeps the E.
                    out[i] = Sign(isExit = false, label = label)
                }
            }
        }
    }
    return out.take(3)
}

/** The step's own ref for its shields, or null for an exit whose ref is the road being driven
 *  ([currentRef]): an exit leaves that road, so its number is the road behind the exit, not the
 *  one ahead. A sign that names the road still gives its shield ("Take exit 52 to stay on I 80"). */
internal fun aheadRef(type: ManeuverType?, ref: String?, currentRef: String?): String? {
    if (ref.isNullOrBlank() || currentRef.isNullOrBlank()) return ref
    if (type != ManeuverType.RAMP_LEFT && type != ManeuverType.RAMP_RIGHT) return ref
    return ref.takeUnless { routeKey(it.trim().uppercase()) == routeKey(currentRef.trim().uppercase()) }
}

/** One route however it is written: the maneuver's ref "I 5" and the sign text's "I-5 N" are one
 *  shield, and so are a state route's "SR 113", "CA 113" and the name's "Hwy 113" (the card
 *  shortens "State Highway 113" to "State Hwy 113"). The shield's kind and number, a trailing
 *  direction dropped; a label of no known kind keeps its letters and number. A letter written
 *  against the number is part of it ("I 35E" and "I 35W" are two routes), and so is a route's
 *  banner ("I 80 BUS" is not I 80). */
internal fun routeKey(label: String): String {
    val ref = app.vela.core.nav.parseRouteRef(label)
    if (ref.number.isNotEmpty()) when (ref.type) {
        app.vela.core.nav.ShieldType.INTERSTATE -> return "I" + ref.number
        app.vela.core.nav.ShieldType.US_ROUTE -> return "US" + ref.number
        app.vela.core.nav.ShieldType.STATE -> return "S" + ref.number
        app.vela.core.nav.ShieldType.GENERIC -> Unit
    }
    val compact = label.uppercase().replace(Regex("[\\s-]"), "")
    val lead = Regex("^([A-Z]*?)\\d").find(compact)?.groupValues?.get(1) ?: return compact
    return lead + ref.number + (ref.qualifier?.let { "-$it" } ?: "")
}

/** "This turn may not be allowed": OpenStreetMap bans the turn Google takes (TurnBans). */
@Composable
internal fun TurnBanWarning(color: Color, modifier: Modifier = Modifier) {
    Row(modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(app.vela.ui.icons.SymOutlined.Warning, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            stringResource(R.string.nav_turn_may_be_banned),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = color,
        )
    }
}

@Composable
internal fun SignChip(sign: Sign, onBanner: Boolean = false, exitLeft: Boolean = false) {
    // On the turn card the tab and the shield's direction take the card's own ink: white on the
    // live green card, dark on a previewed step's light card in the light theme.
    val bannerInk = LocalContentColor.current
    if (sign.isExit) {
        // Google's exit tab: the number in an outlined box with an arrow to the exit's side
        // ("4A" and an arrow up and to the right).
        val ink = if (onBanner) bannerInk else MaterialTheme.colorScheme.onPrimaryContainer
        Row(
            Modifier
                .border(1.5.dp, ink, RoundedCornerShape(4.dp))
                .padding(start = 6.dp, end = 3.dp, top = 1.dp, bottom = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                sign.label.removePrefix("Exit ").trim(),
                color = ink,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
            )
            Icon(
                Sym.NorthWest,
                contentDescription = null,
                tint = ink,
                modifier = Modifier.size(16.dp).graphicsLayer { if (!exitLeft) scaleX = -1f },
            )
        }
    } else {
        // Real highway-shield shapes (interstate / US-route / state marker), inferred from the
        // ref; falls back to the plain bordered chip for anything unrecognized. `onBanner`
        // carries the card's content color; elsewhere it defaults to the theme ink.
        RouteShield(
            sign.label,
            ink = if (onBanner) bannerInk else MaterialTheme.colorScheme.onPrimaryContainer,
            // On the card the direction word is as white as the rest, as on Google's.
            dim = if (onBanner) bannerInk else MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
        )
    }
}

/** Lane-guidance strip from a hint like "Use the left 2 lanes": a row of
 *  turn-direction arrows for the lanes you want, plus the hint text. We don't
 *  get a per-lane diagram from Google's response, so this shows the count and
 *  direction rather than faking the full lane layout. */
/** Single-line text that SHRINKS to fit its width (never wraps, never ellipsizes) — for the
 *  nav card's trip time against the big driving buttons and Interface-size scaling. Steps down
 *  8% per layout pass while overflowing, floored at 55% of the base size. */
@Composable
private fun FitText(
    text: String,
    style: androidx.compose.ui.text.TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    resetKey: Any = text, // what starts the fit over at full size
) {
    val scaleState = remember(resetKey) { androidx.compose.runtime.mutableStateOf(1f) }
    val scale = scaleState.value
    Text(
        text,
        style = style,
        color = color,
        maxLines = 1,
        softWrap = false,
        fontSize = style.fontSize * scale,
        onTextLayout = { if (it.hasVisualOverflow && scaleState.value > 0.55f) scaleState.value *= 0.92f },
        modifier = modifier,
    )
}

/** [FitText] for the trip time: the numbers in semibold, the units in the regular weight. */
@Composable
private fun FitDuration(text: String, style: androidx.compose.ui.text.TextStyle, color: Color) {
    val scaleState = remember(text) { androidx.compose.runtime.mutableStateOf(1f) }
    val styled = remember(text) {
        androidx.compose.ui.text.buildAnnotatedString {
            text.forEach { ch ->
                pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = if (ch.isDigit() || ch == '<') FontWeight.SemiBold else FontWeight.Normal))
                append(ch); pop()
            }
        }
    }
    Text(
        styled, style = style, color = color, maxLines = 1, softWrap = false,
        fontSize = style.fontSize * scaleState.value,
        onTextLayout = { if (it.hasVisualOverflow && scaleState.value > 0.55f) scaleState.value *= 0.92f },
    )
}

@Composable
private fun LaneGuide(hint: String, type: ManeuverType, on: Color = MaterialTheme.colorScheme.onPrimaryContainer) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            color = on.copy(alpha = 0.14f),
            shape = RoundedCornerShape(6.dp),
        ) {
            Row(
                Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                repeat(laneArrowCount(hint)) {
                    Icon(maneuverIcon(type), contentDescription = null, modifier = Modifier.size(18.dp))
                }
            }
        }
        Text(hint, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

private fun laneArrowCount(hint: String): Int {
    val n = Regex("\\d+").find(hint)?.value?.toIntOrNull()
    return (n ?: if (hint.contains("any", ignoreCase = true)) 2 else 1).coerceIn(1, 3)
}

/** Google-style lane diagram: one cell per approach lane, drawn in road order, each showing the
 *  arrow(s) that lane permits. Lanes that serve THIS maneuver ([Lane.valid]) are bright; the rest are
 *  dimmed — so you can see which lane to be in. Data is OSRM's per-lane `indications`/`valid`. */
@Composable
internal fun LaneDiagram(
    lanes: List<Lane>,
    maneuver: ManeuverType = ManeuverType.STRAIGHT,
    on: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    modifier: Modifier = Modifier,
    plain: Boolean = false, // no tile of its own: the turn card's lane strip is the background
    compact: Boolean = false, // the compact card on a short screen: smaller lanes, like its arrow
    dimInk: Color? = null, // the unlit arrows' color, when the card's own colors call for another
) {
    val bright = on
    // Flat mid-gray for the arrows you're NOT taking — a solid color (not a translucent tint of
    // `on`) so overlapping strokes don't build up into a muddy skeuomorphic blob.
    // On the turn card's strip it is Google's unlit arrow gray.
    val dim = dimInk ?: if (plain) Color(0xFF909090) else Color(0xFF80868B)
    // One unit of Google's lane glyph, which is 97 units tall: 37 dp on the turn card's strip, as
    // Google's, 24 dp on the compact card of a short screen (landscape), whose arrow and text are
    // smaller too, and 21 dp in the step list and the glance card.
    val unit = when {
        plain && compact -> (24f / 97f).dp
        plain -> (1f / 2.625f).dp
        else -> (21f / 97f).dp
    }
    val shown = lanes.take(8)
    val laneSets = laneArrows(lanes, maneuver)
    Surface(color = if (plain) Color.Transparent else on.copy(alpha = 0.10f), shape = RoundedCornerShape(8.dp), modifier = modifier) {
        Row(
            Modifier.padding(start = 8.dp, end = 8.dp, top = if (plain) unit * LANE_TOP else 6.dp, bottom = if (plain) 0.dp else 2.dp),
            verticalAlignment = Alignment.Top,
        ) {
            shown.forEachIndexed { i, _ ->
                val arrows = laneSets[i]
                fun lit(ind: String) = ind in arrows.lit
                // Every arrow the lane allows stands whole on the lane's center (laneGlyphs); dim
                // ones are drawn first so the lit one lies on top where they share the shaft. Glyphs
                // reach past the cell to the side, as Google's do; a short dash under the arrows
                // parts the lanes.
                Canvas(Modifier.size(width = unit * LANE_PITCH, height = unit * (LANE_GLYPH + LANE_FOOT))) {
                    val u = unit.toPx()
                    val foot = u * LANE_GLYPH
                    val body = Stroke(u * LANE_STROKE, cap = StrokeCap.Butt, join = StrokeJoin.Round)
                    laneGlyphs(arrows.kinds, size.width / 2f, foot, u).sortedBy { if (lit(it.indication)) 1 else 0 }.forEach { g ->
                        val color = if (lit(g.indication)) bright else dim
                        drawPath(lanePath(g.body), color, style = body)
                        drawPath(lanePath(laneHeadOutline(g, u)).apply { close() }, color)
                    }
                    if (i < shown.lastIndex) drawLine(dim, Offset(size.width, foot + u * 2f), Offset(size.width, foot + u * LANE_FOOT), u * 5f)
                }
            }
        }
    }
}

/** A lane indication as the diagram draws it: "none" is straight and a merge is a slight turn. */
private fun laneIndication(raw: String): String = when (val k = raw.trim().lowercase().replace('_', ' ')) {
    "", "none", "through" -> "straight"
    "merge to left" -> "slight left"
    "merge to right" -> "slight right"
    "reverse" -> "uturn"
    else -> k
}

/** One lane's arrows ([kinds], each drawn once) and the ones lit for the turn being made. */
internal class LaneArrows(val kinds: List<String>, val lit: Set<String>)

/**
 * The arrows [lane] draws for [maneuver], on the phone and on the car. In a valid lane only the
 * arrow nearest the maneuver's direction lights, so a straight-or-right lane at a right turn lights
 * its right arrow and leaves the straight one dim; and only when that arrow is within a step of
 * the maneuver's direction (a slight or sharp one for a turn), so a lane the data marks valid with
 * no arrow that way lights nothing: a straight arrow never lights for a left turn. When the
 * maneuver's type does not say which side it goes (a merge, a roundabout, arriving), every arrow
 * of a valid lane lights. Lanes that are not valid light nothing.
 *
 * With [unmarkedTurn] (see the list form) a valid lane also draws the maneuver's own arrow, and
 * that one is lit.
 */
internal fun laneArrows(lane: Lane, maneuver: ManeuverType, unmarkedTurn: Boolean = false): LaneArrows {
    val kinds = laneKinds(lane)
    val target = maneuverBucket(maneuver)
    if (unmarkedTurn && lane.valid && target != null) {
        val turn = turnKind(target)
        return LaneArrows((kinds + turn).distinct(), setOf(turn))
    }
    val lit = when {
        !lane.valid -> emptySet()
        target == null -> kinds.toSet()
        else -> setOfNotNull(
            kinds.minByOrNull { kotlin.math.abs(laneBucket(it) - target) }
                ?.takeIf { kotlin.math.abs(laneBucket(it) - target) <= 1 },
        )
    }
    return LaneArrows(kinds, lit)
}

/**
 * The arrows of each of [lanes] for [maneuver]. When the maneuver turns and no lane has an arrow
 * within a step of its direction, the data never marked the lane the turn is made from (an
 * unmarked lane, or a straight-only marking on a lane that also turns): each valid lane then
 * draws the turn's arrow too, lit, so the diagram shows the lane the voice names ("use the right
 * lane"). Otherwise each lane as [laneArrows] draws it.
 */
internal fun laneArrows(lanes: List<Lane>, maneuver: ManeuverType): List<LaneArrows> {
    val target = maneuverBucket(maneuver)
    val unmarked = target != null && target != 0 && lanes.any { it.valid } &&
        lanes.none { l -> laneKinds(l).any { kotlin.math.abs(laneBucket(it) - target) <= 1 } }
    return lanes.map { laneArrows(it, maneuver, unmarked) }
}

private fun laneKinds(lane: Lane): List<String> =
    lane.indications.map { laneKind(laneIndication(it)) }.ifEmpty { listOf("straight") }.distinct()

/** The glyph for a maneuver's direction ([maneuverBucket]). */
private fun turnKind(bucket: Int): String = when {
    bucket <= -4 -> "uturn"
    bucket == -3 -> "sharp left"
    bucket == -2 -> "left"
    bucket == -1 -> "slight left"
    bucket == 1 -> "slight right"
    bucket == 2 -> "right"
    bucket >= 3 -> "sharp right"
    else -> "straight"
}

/** The glyph an indication draws: anything unknown is straight. */
private fun laneKind(indication: String): String = when (indication) {
    "slight right", "slight left", "right", "left", "sharp right", "sharp left", "uturn" -> indication
    else -> "straight"
}

// Google's lane glyph, measured off its turn card, in units of a glyph 97 tall (its pixels at 2.625x).
internal const val LANE_GLYPH = 97f   // tip of a straight arrow above the lane's foot
internal const val LANE_STROKE = 10.1f
internal const val LANE_PITCH = 83f   // lane to lane
internal const val LANE_TOP = 26f     // strip above the tallest tip
internal const val LANE_FOOT = 25f    // strip under the foot, where the lane dashes are
internal const val LANE_BARB = 19.2f   // each side of the head, a 90 degree chevron
internal const val LANE_ROUND = 3.3f   // radius of the corners at the barbs' ends; the point is sharp

/** One arrow of a lane in canvas pixels: [body] runs from the lane's foot up through its bend to
 *  the head, and [head] is the chevron (barb end, point, barb end). */
internal class LaneGlyph(val indication: String, val body: List<Offset>, val head: List<Offset>)

/**
 * The arrows of one lane whose foot is at ([cx], [foot]), [u] pixels to the unit (a glyph is 97
 * units tall). They are Google's: every arrow the lane allows is its own whole glyph standing on
 * the lane's center, and a lane with several draws them over one another. So a straight-or-right
 * lane is a straight arrow with the right arrow's bend coming off its shaft, and that turn looks
 * the same as in the right-only lane beside it.
 *
 * In units, x out from the center and y up from the foot: a straight arrow's head is at 89.9. A
 * turn bends 90 degrees at 48.5 on a radius of 8 and its head is 49.4 out. A slight turn bends 45
 * degrees at 50.6 on a radius of 20, head 52.8 along. A sharp turn bends 135 degrees at 37.3 on a
 * radius of 4 and its head, pointing down and out, is 44.7 along. A U-turn goes to the left: up to
 * 52, over a half circle of radius 12.5, and down to a head at 10. Unknown indications are
 * straight.
 */
internal fun laneGlyphs(indications: List<String>, cx: Float, foot: Float, u: Float): List<LaneGlyph> {
    fun at(x: Double, y: Double) = Offset(cx + (x * u).toFloat(), foot - (y * u).toFloat())
    fun glyph(ind: String, pts: List<Pair<Double, Double>>, dx: Double, dy: Double): LaneGlyph {
        val (px, py) = pts.last()
        val barbs = listOf(135.0, -135.0).map { d ->
            val a = Math.toRadians(d)
            at(px + LANE_BARB * (dx * kotlin.math.cos(a) - dy * kotlin.math.sin(a)), py + LANE_BARB * (dx * kotlin.math.sin(a) + dy * kotlin.math.cos(a)))
        }
        return LaneGlyph(ind, pts.map { (x, y) -> at(x, y) }, listOf(barbs[0], at(px, py), barbs[1]))
    }
    // Up the shaft, a bend of [deg] (clockwise, so a right turn is positive) at [corner] on [radius],
    // and on [along] from the corner to the head.
    fun bent(ind: String, deg: Double, corner: Double, radius: Double, along: Double): LaneGlyph {
        val side = kotlin.math.sign(deg); val turn = Math.toRadians(kotlin.math.abs(deg))
        val tangent = radius * kotlin.math.tan(turn / 2)
        val ox = side * radius; val oy = corner - tangent
        val arc = (0..8).map { k -> val a = turn * k / 8; ox - side * radius * kotlin.math.cos(a) to oy + radius * kotlin.math.sin(a) }
        val dx = side * kotlin.math.sin(turn); val dy = kotlin.math.cos(turn)
        return glyph(ind, listOf(0.0 to 0.0) + arc + listOf(dx * along to corner + dy * along), dx, dy)
    }
    return indications.map(::laneKind).distinct().map { ind ->
        when (ind) {
            "right" -> bent(ind, 90.0, 48.5, 8.0, 49.4)
            "left" -> bent(ind, -90.0, 48.5, 8.0, 49.4)
            "slight right" -> bent(ind, 45.0, 50.6, 20.0, 52.8)
            "slight left" -> bent(ind, -45.0, 50.6, 20.0, 52.8)
            "sharp right" -> bent(ind, 135.0, 37.3, 4.0, 44.7)
            "sharp left" -> bent(ind, -135.0, 37.3, 4.0, 44.7)
            "uturn" -> {
                val over = (0..12).map { k -> val a = Math.PI * k / 12; -12.5 + 12.5 * kotlin.math.cos(a) to 52.0 + 12.5 * kotlin.math.sin(a) }
                glyph(ind, listOf(0.0 to 0.0) + over + listOf(-25.0 to 10.0), 0.0, -1.0)
            }
            else -> glyph(ind, listOf(0.0 to 0.0, 0.0 to 89.9), 0.0, 1.0)
        }
    }
}

/**
 * The outline of [g]'s head in canvas pixels, [u] to the unit: a chevron one stroke wide with a
 * sharp point and square barb ends whose four corners are rounded (radius [LANE_ROUND]), as on
 * Google's card. It runs point, outer and inner corner of one barb, the inner vertex the shaft
 * meets, then the other barb.
 */
internal fun laneHeadOutline(g: LaneGlyph, u: Float): List<Offset> {
    val h = LANE_STROKE / 2f * u
    val p = g.head[1]
    fun unit(o: Offset): Offset { val l = kotlin.math.hypot(o.x, o.y); return Offset(o.x / l, o.y / l) }
    val b = listOf(g.head[0], g.head[2]).map { unit(it - p) }
    val d = unit(-(b[0] + b[1]))
    val corners = listOf(0, 1).map { i ->
        val e = if (i == 0) g.head[0] else g.head[2]
        val other = if (i == 0) g.head[2] else g.head[0]
        val n = Offset(-b[i].y, b[i].x).let { if ((it.x * (other.x - e.x) + it.y * (other.y - e.y)) > 0f) -it else it }
        (e + n * h) to (e - n * h)
    }
    val miter = h * kotlin.math.sqrt(2f)
    val poly = listOf(p + d * miter, corners[0].first, corners[0].second, p - d * miter, corners[1].second, corners[1].first)
    val r = LANE_ROUND * u
    return poly.flatMapIndexed { i, c ->
        if (i == 0 || i == 3) return@flatMapIndexed listOf(c)
        val from = unit(c - poly[i - 1]); val to = unit(poly[(i + 1) % poly.size] - c)
        val a = c - from * r; val z = c + to * r
        (0..4).map { k -> val t = k / 4f; a * ((1 - t) * (1 - t)) + c * (2 * t * (1 - t)) + z * (t * t) }
    }
}

private fun lanePath(points: List<Offset>) = Path().apply {
    moveTo(points[0].x, points[0].y)
    points.drop(1).forEach { lineTo(it.x, it.y) }
}

/** Coarse signed direction level for a lane indication (straight 0, right +, left −); used to
 *  match a lane's allowed directions against the maneuver we're actually taking. A u-turn is a
 *  hard LEFT (−4), so it matches a "uturn" indication AND, absent one, the left-most arrow. */
private fun laneBucket(indication: String): Int = when (indication.trim().lowercase().replace('_', ' ')) {
    "uturn" -> -4
    "sharp left" -> -3
    "left" -> -2
    "slight left", "merge to left" -> -1
    "slight right", "merge to right" -> 1
    "right" -> 2
    "sharp right" -> 3
    else -> 0 // straight / none / ""
}

/** The maneuver's signed direction, or null when the type doesn't pin a side (a valid lane then
 *  lights all its arrows rather than guessing wrong). */
private fun maneuverBucket(type: ManeuverType): Int? = when (type) {
    ManeuverType.UTURN -> -4
    ManeuverType.SHARP_LEFT -> -3
    ManeuverType.TURN_LEFT -> -2
    ManeuverType.SLIGHT_LEFT, ManeuverType.FORK_LEFT, ManeuverType.KEEP_LEFT, ManeuverType.RAMP_LEFT -> -1
    ManeuverType.SLIGHT_RIGHT, ManeuverType.FORK_RIGHT, ManeuverType.KEEP_RIGHT, ManeuverType.RAMP_RIGHT -> 1
    ManeuverType.TURN_RIGHT -> 2
    ManeuverType.SHARP_RIGHT -> 3
    ManeuverType.STRAIGHT, ManeuverType.CONTINUE, ManeuverType.DEPART -> 0
    // MERGE / ROUNDABOUT / EXIT_ROUNDABOUT / ARRIVE / UNKNOWN — side not encoded in the type.
    else -> null
}

/** In-nav search-along-route chips: one row above the controls bar while the search button is
 *  armed. Same one-shot categories as the route chooser's row; a pick searches the REMAINING
 *  route and the results list takes the bottom slot. */
@Composable
fun NavSearchChips(
    query: String,
    onQueryChange: (String) -> Unit,
    onPick: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    recents: List<app.vela.core.data.RecentQuery> = emptyList(),
) {
    val dark = isAppInDarkTheme()
    val amoled = isAppInAmoled()
    val cfg = LocalConfiguration.current
    val landscape = cfg.screenWidthDp > cfg.screenHeightDp
    val autoFocus = app.vela.ui.rememberDpadAutoFocus()
    Box(modifier.fillMaxSize().coversMap()) {
        // Landscape: the rest of the route stays in view under a tint; a tap on it closes the page.
        // A tap target only, never a focus stop: with keys the close button and Back do this.
        if (landscape) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))
                    .pointerInput(Unit) { detectTapGestures { onClose() } },
            )
        }
        Surface(
            color = SheetPalette.bg(dark, amoled),
            contentColor = SheetPalette.ink(dark),
            modifier = if (landscape) Modifier.fillMaxHeight().width(app.vela.ui.map.sidePanelWidth()) else Modifier.fillMaxSize(),
        ) {
            Column(
                Modifier.statusBarsPadding()
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Start))
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().background(SheetPalette.row(dark, amoled), androidx.compose.foundation.shape.CircleShape).padding(horizontal = 4.dp),
                ) {
                    IconButton(onClick = onClose, modifier = Modifier.focusRequester(autoFocus).dpadHighlight(androidx.compose.foundation.shape.CircleShape)) {
                        Icon(Sym.ArrowBack, contentDescription = stringResource(R.string.place_back), tint = SheetPalette.ink(dark))
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = SheetPalette.ink(dark)),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { if (query.isNotBlank()) onPick(query.trim()) }),
                        decorationBox = { inner ->
                            if (query.isEmpty()) {
                                Text(
                                    stringResource(R.string.place_search_along_route),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = SheetPalette.dim(dark),
                                )
                            }
                            inner()
                        },
                        // dpadFieldEscape: UP/DOWN leave the field instead of being eaten as cursor
                        // moves, so the tiles below stay key-reachable (docs/dpad.md).
                        modifier = Modifier.weight(1f).padding(vertical = 14.dp).dpadFieldEscape(),
                    )
                }
                // The same categories as everywhere else (fuel and charging first), as large tiles: three to a row.
                Column(
                    Modifier.padding(top = 12.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val tile = RoundedCornerShape(12.dp)
                    app.vela.ui.QuickCategories.forDrive().chunked(3).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { chip ->
                                Column(
                                    Modifier.weight(1f)
                                        .border(BorderStroke(1.dp, SheetPalette.dim(dark).copy(alpha = 0.45f)), tile)
                                        .clip(tile)
                                        .dpadHighlight(tile)
                                        .clickable { onPick(chip.query) }
                                        .padding(vertical = 14.dp, horizontal = 4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Icon(chip.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        stringResource(chip.label), style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                    // Recent searches under the tiles, as on Google's page: a tap runs it along the route.
                    if (recents.isNotEmpty()) {
                        Text(
                            stringResource(R.string.mapscreen_section_recent), style = MaterialTheme.typography.titleSmall,
                            color = SheetPalette.dim(dark), modifier = Modifier.padding(top = 12.dp, start = 4.dp),
                        )
                        recents.take(6).forEach { r ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).dpadHighlight(RoundedCornerShape(10.dp))
                                    .clickable { onPick(r.query) }.padding(horizontal = 4.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Sym.History, contentDescription = null, tint = SheetPalette.dim(dark), modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(12.dp))
                                Text(r.query, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Bottom bar during navigation: remaining time/distance + an End button. */
@Composable
fun NavControls(
    remainingDistanceMeters: Double,
    remainingSeconds: Double,
    offRoute: Boolean,
    paused: Boolean = false,
    onStop: () -> Unit,
    onSteps: () -> Unit,
    traffic: app.vela.core.model.TrafficGrade? = null,
    showListButton: Boolean = true, // false = the chevron handle alone (a focusable button itself)
    // A drag that commits reports how far the bar's top edge had risen (px), so the step sheet
    // can take over from exactly there instead of sliding in from the screen bottom.
    onStepsFromDrag: ((liftPx: Float) -> Unit)? = null,
    // What shows UNDER the figures while the bar is being pulled up: the step rows, rendered by
    // the same composable the sheet uses, so a partial drag already reads the list (Google's one
    // continuous sheet). Null = the bar just grows blank.
    preview: (@Composable () -> Unit)? = null,
    // How far the drag may open the well: the same cap the sheet's list gets (null = half the
    // screen), so the bar never stands taller than the sheet that replaces it.
    maxLift: androidx.compose.ui.unit.Dp? = null,
    // The road you are on, shown in the handle row instead of the floating pill (issue #553).
    roadName: String? = null,
    // Pause in the bar's right slot; null leaves the slot as it was.
    onPause: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val dark = isAppInDarkTheme()
    val amoled = isAppInAmoled()
    // Google's gesture: the ETA bar is the handle for the step list. Drag it UP and the card GROWS
    // with the finger, its bottom edge anchored and its top rising like a sheet, the step rows
    // showing in the space that opens under the figures; past NAV_BAR_LIFT_COMMIT_DP (or an
    // upward fling) it commits and StepsSheet takes over from the lifted edge with the same
    // header and rows; below that it springs back. The list button stays as the tap and D-pad
    // path (docs/dpad.md), so keypad phones lose nothing.
    val lift = remember { Animatable(0f) }
    val liftScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val latestSteps by rememberUpdatedState(onSteps)
    val maxLiftPx = with(density) { (maxLift ?: (LocalConfiguration.current.screenHeightDp * NAV_BAR_LIFT_MAX_FRACTION).dp).toPx() }
    // The preview's natural height (set in the well's layout pass): the drag never opens the
    // well past the rows it has, or the card would stand taller than the sheet that replaces it.
    val previewNaturalPx = remember { floatArrayOf(0f) }
    Card(
        modifier
            .coversMap() // docs/dpad.md, map keys
            .fillMaxWidth()
            // dpad-ok: OK on NavBarTop's handle opens the step list, the same as this drag.
            .pointerInput(Unit) {
                val commitPx = with(density) { NAV_BAR_LIFT_COMMIT_DP.dp.toPx() }
                val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                detectVerticalDragGestures(
                    onDragStart = { tracker.resetTracking() },
                    onVerticalDrag = { change, dy ->
                        change.consume()
                        tracker.addPosition(change.uptimeMillis, change.position)
                        val cap = if (previewNaturalPx[0] > 0f) minOf(maxLiftPx, previewNaturalPx[0]) else maxLiftPx
                        liftScope.launch { lift.snapTo((lift.value + dy).coerceIn(-cap, 0f)) }
                    },
                    onDragEnd = {
                        val vy = tracker.calculateVelocity().y
                        val commit = -lift.value > commitPx || vy < -NAV_BAR_FLING_PX_S
                        liftScope.launch {
                            if (commit) {
                                // Left lifted on purpose: the sheet replaces this bar on the next
                                // frame, starting from the edge the finger left it at.
                                val fromDrag = onStepsFromDrag
                                if (fromDrag != null) fromDrag(-lift.value) else latestSteps()
                            } else {
                                lift.animateTo(0f)
                            }
                        }
                    },
                    onDragCancel = { liftScope.launch { lift.animateTo(0f) } },
                )
            },
        // Match the banner's treatment: generous radius + shadow, a floating pill not a bar.
        // Google's bar is OLED BLACK in both themes (the bottom bar in the screenshots);
        // white figures sit on it, so it saves power and matches the map chrome.
        shape = navBarShape(),
        border = if (amoled) BorderStroke(1.dp, SheetPalette.BorderAmoled) else null,
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
        colors = CardDefaults.cardColors(
            containerColor = navBarLook().bg,
            contentColor = navBarLook().ink,
        ),
    ) {
        // LAYOUT (issue #273): End on the LEFT as an icon, the trip figures CENTERD, Steps on the
        // right. Previously the figures sat left with two controls crowded right, one an icon and
        // one a labeled button - two different shapes doing the same job at the same size. As
        // icons they read as a matched pair with the numbers between them, which is also the one
        // arrangement where the two 54dp targets cannot be hit by mistake for each other.
        NavBarTop(
            remainingDistanceMeters = remainingDistanceMeters,
            remainingSeconds = remainingSeconds,
            offRoute = offRoute,
            paused = paused,
            onStop = onStop,
            onSteps = onSteps,
            traffic = traffic,
            showListButton = showListButton,
            handleUp = true,
            roadName = roadName,
            onPause = onPause,
        )
        // The well the drag opens under the figures: exactly the lift tall, clipped, holding the
        // step rows at the sheet's own list padding so they do not move at the handover. Read in
        // the layout phase, so the drag never recomposes the bar.
        if (preview != null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val h = (-lift.value).roundToInt().coerceAtLeast(0)
                        val p = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                        previewNaturalPx[0] = p.height.toFloat()
                        layout(p.width, h) { p.place(0, 0) }
                    }
                    .padding(start = 20.dp, end = 8.dp, bottom = 8.dp),
            ) { Column { preview() } }
        }
        if (navBarFlush()) Spacer(Modifier.navigationBarsPadding())
    }
}

/** A button on the nav bar, Google's dress and size: a thin ring on the bar's black, a white
 *  glyph. [filled] = the state it controls is on (the drive is paused). */
@Composable
fun NavBarButton(onClick: () -> Unit, filled: Boolean = false, end: Boolean = false, content: @Composable () -> Unit) {
    androidx.compose.material3.OutlinedIconButton(
        onClick = onClick,
        modifier = Modifier.size(60.dp).dpadHighlight(androidx.compose.foundation.shape.CircleShape),
        border = BorderStroke(1.5.dp, navBarLook().ink.copy(alpha = if (filled) 0f else 0.5f)),
        colors = androidx.compose.material3.IconButtonDefaults.outlinedIconButtonColors(
            containerColor = if (filled) MaterialTheme.colorScheme.primary else Color.Transparent,
            contentColor = if (filled) MaterialTheme.colorScheme.onPrimary else navBarLook().ink,
        ),
    ) { content() }
}

/** A button floating over the nav map: a black circle with a white glyph, which reads on any
 *  map; with wallpaper colors turned on (Settings > Appearance) it takes the theme's instead. */
@Composable
fun NavFab(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val themed = app.vela.ui.theme.wallpaperColorsInUse()
    androidx.compose.material3.FloatingActionButton(
        onClick = onClick, modifier = modifier, shape = androidx.compose.foundation.shape.CircleShape,
        // Off wallpaper colors the buttons wear what the bar wears: white in the light theme, near black in the dark ones.
        containerColor = if (themed) MaterialTheme.colorScheme.primaryContainer else navBarLook().bg,
        contentColor = if (themed) MaterialTheme.colorScheme.onPrimaryContainer else navBarLook().ink,
    ) { content() }
}

/** Google's Re-center: a labeled pill at the bottom left while the camera is away from the car. */
@Composable
fun NavRecenterPill(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val themed = app.vela.ui.theme.wallpaperColorsInUse()
    androidx.compose.material3.ExtendedFloatingActionButton(
        onClick = onClick,
        modifier = modifier.dpadHighlight(androidx.compose.foundation.shape.CircleShape),
        shape = androidx.compose.foundation.shape.CircleShape,
        // Off wallpaper colors the buttons wear what the bar wears: white in the light theme, near black in the dark ones.
        containerColor = if (themed) MaterialTheme.colorScheme.primaryContainer else navBarLook().bg,
        contentColor = if (themed) MaterialTheme.colorScheme.onPrimaryContainer else navBarLook().ink,
    ) {
        Icon(SymOutlined.Navigation, contentDescription = null, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.mapscreen_recenter), style = MaterialTheme.typography.titleMedium)
    }
}

/** The nav bar's surface, shared with the step sheet it opens into: near black in every theme. */
val NavBarColor = androidx.compose.ui.graphics.Color(0xFF101214)

/** What the drive's bottom bar wears: the theme's own surface and inks under wallpaper colors,
 *  white with dark inks in the light theme, near-black with light inks in the dark ones. It was
 *  near-black in every theme for a while (Google's bar), which sat badly under a light app
 *  (issue #679). [onDark] says which set of fixed inks sits on it. */
class NavBarLook(val bg: Color, val ink: Color, val dim: Color, val onDark: Boolean)

@Composable
fun navBarLook(): NavBarLook =
    if (app.vela.ui.theme.wallpaperColorsInUse()) NavBarLook(
        MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurface,
        MaterialTheme.colorScheme.onSurfaceVariant, isAppInDarkTheme(),
    ) else if (!isAppInDarkTheme()) NavBarLook(SheetPalette.bg(false, false), SheetPalette.InkLight, SheetPalette.DimLight, false)
    else NavBarLook(NavBarColor, SheetPalette.InkDark, SheetPalette.DimDark, true)

/** Portrait: the bar sits flush on the screen's bottom edge, like Google's. Landscape: a card. */
@Composable
fun navBarFlush(): Boolean = true

@Composable
fun navBarShape(): androidx.compose.ui.graphics.Shape =
    RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)

/** The bar's top: the chevron handle and the End | figures | list row. Drawn by [NavControls] and,
 *  with [handleUp] false, as the header of the expanded [StepsSheet] during nav, so the two are
 *  pixel-identical where they meet. */
@Composable
fun NavBarTop(
    remainingDistanceMeters: Double,
    remainingSeconds: Double,
    offRoute: Boolean,
    paused: Boolean = false,
    onStop: () -> Unit,
    onSteps: () -> Unit,
    traffic: app.vela.core.model.TrafficGrade?,
    showListButton: Boolean,
    handleUp: Boolean,
    roadName: String? = null,
    // Pause in the bar's right slot (user 2026-09-18). Null keeps the slot empty, which is what a
    // touch phone had there: a 54 dp spacer holding the figures centered against End. The list
    // button still wins the slot when it is asked for.
    onPause: (() -> Unit)? = null,
) {
    val dark = isAppInDarkTheme()
    // The bar surface is OLED black (see NavControls), so the handle chevron and
    // the in-bar road name always use the dark inks - never the light sheet ink.
    val look = navBarLook()
    val barInk = look.ink
    val barDim = look.dim
    // No-traffic-signal ETA: Google's bar reads white-on-black here, not the
    // sheet ink - the bar is a black pill in both themes (see NavControls).
    val etaColor = when (traffic) {
        null -> look.ink
        app.vela.core.model.TrafficGrade.HEAVY -> SheetPalette.TrafficRed
        app.vela.core.model.TrafficGrade.MODERATE -> SheetPalette.TrafficAmber
        // Good-traffic green on the black pill: Google's vivid green, not the deep
        // light-theme value. A themed light bar takes the deep one.
        app.vela.core.model.TrafficGrade.LIGHT -> if (look.onDark) androidx.compose.ui.graphics.Color(0xFF4CAF50) else androidx.compose.ui.graphics.Color(0xFF188038)
    }
    Column {
        // The handle: a grab bar that says "this lifts" (or "this closes", pointing down on the
        // expanded sheet), and a real button (tap, focus ring, OK) so the gesture is never the
        // only way in. Sits in the card's top padding.
        Box(
            Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                // A fixed 20 dp cut the road name's descenders (issue #617): the row grows to the
                // text when a name is shown.
                .then(if (roadName.isNullOrBlank()) Modifier.height(20.dp) else Modifier.heightIn(min = 20.dp))
                .dpadHighlight(RoundedCornerShape(10.dp))
                .clickable(onClick = onSteps),
            contentAlignment = Alignment.Center,
        ) {
            if (roadName.isNullOrBlank()) {
                // A flat grab bar, as on Google's: plainer to see on the black than the thin chevron.
                val handleCd = stringResource(if (handleUp) R.string.nav_steps_handle_cd else R.string.steps_close_cd)
                Box(
                    Modifier.size(width = 40.dp, height = 5.dp)
                        .background(barInk.copy(alpha = 0.6f), RoundedCornerShape(3.dp))
                        .semantics { contentDescription = handleCd },
                )
            } else {
                // The road you are on takes the handle row (issue #553); a small chevron stays
                // beside it so the row still reads as "this lifts".
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 56.dp)) {
                    Icon(
                        if (handleUp) Sym.KeyboardArrowUp else Sym.KeyboardArrowDown,
                        contentDescription = stringResource(if (handleUp) R.string.nav_steps_handle_cd else R.string.steps_close_cd),
                        tint = barDim,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        roadName,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = barInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 0.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // End keeps a DESTRUCTIVE color rather than the tonal fill Steps uses: it is the one
            // control here that throws the drive away, and an unlabeled X must not look like just
            // another button. The label survives as its accessibility name.
            NavBarButton(onClick = onStop, end = true) {
                Icon(Sym.Close, contentDescription = stringResource(R.string.nav_end), modifier = Modifier.size(30.dp))
            }
            Spacer(Modifier.width(8.dp))
            // With a stop still ahead the main figures are the stop's, a line under them names it,
            // and the whole trip's time and arrival follow on a line of their own. The stop's name
            // needs its line to itself: on one line the two cut each other off.
            val leg = NavLegFigures.leg.value
            val shownSeconds = leg?.stop?.seconds ?: remainingSeconds
            val shownMeters = leg?.stop?.distanceM ?: remainingDistanceMeters
            val stopName = leg?.stop?.label?.takeIf { it.isNotBlank() } ?: stringResource(R.string.nav_bar_your_stop)
            // A screen reader hears both, in words: the stop's figures, then the whole trip's.
            val figuresCd = leg?.let {
                stringResource(
                    R.string.nav_bar_stop_cd,
                    formatDuration(it.stop.seconds), formatDistance(it.stop.distanceM), stopName, formatArrivalClock(it.stop.seconds),
                    formatDuration(it.tripSeconds), formatDistance(it.tripMeters), formatArrivalClock(it.tripSeconds),
                )
            }
            Column(
                Modifier.weight(1f).then(
                    if (figuresCd != null) Modifier.clearAndSetSemantics { contentDescription = figuresCd } else Modifier,
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Both lines SHRINK to fit rather than wrap or ellipsize: the 54dp buttons (and
                // any Interface-size scale) squeezed the column and "1 hr 25 min" wrapped rough,
                // while ellipsis on the second line cut off the arrival TIME (user 2026-07-11).
                FitDuration(formatDuration(shownSeconds), style = MaterialTheme.typography.headlineSmall, color = etaColor)
                // While PAUSED nothing updates the nav state, so nothing would recompose this and
                // the arrival clock would sit frozen at whatever minute the stop began - the one
                // figure that should keep moving while you stand still, because it is what the stop
                // is costing you. A half-minute tick keeps it honest.
                var pausedTick by remember { mutableStateOf(0) }
                LaunchedEffect(paused) { while (paused) { kotlinx.coroutines.delay(30_000); pausedTick++ } }
                FitText(
                    // Each figure isolated: in a right-to-left language "15.3 mi · 20:45" came out
                    // "mi · 20:45 15.3", the unit cut from its number (Hebrew).
                    bidiIsolate(formatDistance(shownMeters)) +
                        " · " + bidiIsolate(formatArrivalClock(shownSeconds).also { pausedTick }) +
                        when {
                            paused -> " · " + stringResource(R.string.nav_paused)
                            offRoute -> " · " + stringResource(R.string.nav_rerouting)
                            else -> ""
                        },
                    // A size up and nearly white: this line is read at a glance too.
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (paused) MaterialTheme.colorScheme.primary else if (look.onDark) androidx.compose.ui.graphics.Color(0xFFDADCE0) else barDim,
                )
                // Which stop the figures above are for; a long name is cut, never the figures.
                if (leg != null) {
                    Text(
                        stringResource(R.string.nav_bar_to_stop, stopName),
                        style = MaterialTheme.typography.labelLarge,
                        color = barDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    FitText(
                        stringResource(R.string.nav_bar_trip, formatDuration(leg.tripSeconds), formatArrivalClock(leg.tripSeconds).also { pausedTick }),
                        style = MaterialTheme.typography.labelLarge,
                        color = barDim,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            // Bigger driving targets (user 2026-07-11, car-screen use): 54dp buttons, 26dp glyphs.
            // Both can want this slot: the step-list button is asked for by "Prefer buttons over
            // swipes", and pause is the default. Someone who asked for buttons gets both rather
            // than a silent choice between them; the figures column shrinks to fit (FitText).
            if (showListButton) {
                NavBarButton(onClick = onSteps) {
                    Icon(Sym.List, contentDescription = stringResource(R.string.nav_steps), modifier = Modifier.size(26.dp))
                }
            }
            if (showListButton && onPause != null) Spacer(Modifier.width(6.dp))
            if (onPause != null) {
                // Paused, it fills like End does: the bar already says "Paused" beside the figures,
                // and the control that put the drive on hold should look held.
                NavBarButton(onClick = onPause, filled = paused) {
                    Icon(
                        if (paused) Sym.PlayArrow else Sym.Pause,
                        contentDescription = stringResource(if (paused) R.string.nav_resume else R.string.nav_pause),
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
            if (!showListButton && onPause == null) {
                Spacer(Modifier.size(54.dp)) // keeps the figures centered against the End button
            }
        }
    }
}

/** Arrival/trip summary shown when nav reaches the destination: a "you've
 *  arrived" card with the trip's total time and distance, and a Done button to
 *  return to the map. */
@Composable
fun ArrivalSummary(
    destinationLabel: String,
    destinationAddress: String = "",
    tripSeconds: Double,
    tripDistanceMeters: Double,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    // "Save the way you drove" (issue #622): shown when the drive left the planned route.
    onSaveDriven: ((String) -> Unit)? = null,
    drivenDefaultName: String = "",
) {
    var naming by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    if (naming && onSaveDriven != null) {
        var draft by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(drivenDefaultName) }
        app.vela.ui.VelaDialog(
            onDismissRequest = { naming = false },
            title = stringResource(R.string.route_save_title),
            confirmText = stringResource(R.string.list_save),
            onConfirm = { naming = false; onSaveDriven(draft) },
            dismissText = stringResource(R.string.list_cancel),
            onDismiss = { naming = false },
        ) {
            androidx.compose.material3.OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.take(60) },
                singleLine = true,
                label = { Text(stringResource(R.string.route_save_hint)) },
                modifier = Modifier.fillMaxWidth().dpadFieldEscape(),
            )
        }
    }
    Card(
        modifier.coversMap().fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Sym.CheckCircle, contentDescription = null, modifier = Modifier.padding(end = 12.dp))
                Column {
                    Text(stringResource(R.string.nav_arrived), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    if (destinationLabel.isNotBlank()) {
                        Text(destinationLabel, style = MaterialTheme.typography.bodyLarge)
                    }
                    if (destinationAddress.isNotBlank() && !destinationAddress.equals(destinationLabel, ignoreCase = true)) {
                        Text(destinationAddress, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Column {
                    Text(stringResource(R.string.nav_trip_time), style = MaterialTheme.typography.labelMedium)
                    Text(
                        formatDuration(tripSeconds),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Column {
                    Text(stringResource(R.string.nav_distance), style = MaterialTheme.typography.labelMedium)
                    Text(
                        formatDistance(tripDistanceMeters),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            // Where the drive ended is where the car is: one tap saves it, the same as the map's
            // parking button. Not offered after a walk or a ride, or with that button hidden.
            if (app.vela.ui.ParkingButton.on.value && app.vela.ui.ParkingActions.arrivedByCar?.invoke() == true) {
                var parked by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
                val context = androidx.compose.ui.platform.LocalContext.current
                val noFix = stringResource(R.string.map_parking_no_fix)
                Spacer(Modifier.height(16.dp))
                androidx.compose.material3.OutlinedButton(
                    onClick = {
                        if (app.vela.ui.ParkingActions.saveHere?.invoke() == true) parked = true
                        else android.widget.Toast.makeText(context, noFix, android.widget.Toast.LENGTH_SHORT).show()
                    },
                    enabled = !parked,
                    modifier = Modifier.fillMaxWidth().dpadHighlight(androidx.compose.material3.ButtonDefaults.outlinedShape),
                ) {
                    Icon(Sym.LocalParking, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
                    Text(stringResource(if (parked) R.string.map_parking_saved else R.string.map_parking_save))
                }
            }
            if (onSaveDriven != null) {
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.driven_route_title), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                androidx.compose.material3.OutlinedButton(
                    onClick = { naming = true },
                    modifier = Modifier.fillMaxWidth().dpadHighlight(androidx.compose.material3.ButtonDefaults.outlinedShape),
                ) {
                    Text(stringResource(R.string.driven_route_save))
                }
            }
            Spacer(Modifier.height(16.dp))
            // Key-first devices: the card opens on Done, so OK ends the trip.
            val doneFocus = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
            Button(
                onClick = onDone,
                modifier = Modifier.fillMaxWidth().dpadAutoFocus(doneFocus).dpadHighlight(androidx.compose.material3.ButtonDefaults.shape),
            ) {
                Text(stringResource(R.string.nav_done))
            }
        }
    }
}

/**
 * The in-drive "add this as a stop?" card (Settings > Navigation, off by default). A tap on a place
 * while driving only OFFERS it; this card's button is the second tap that changes the drive, which
 * is the whole point: one stray touch at speed must not re-route you.
 *
 * The card takes itself away. [autoDismissMs] counts down on the ring around the close button and
 * calls [onDismiss] at zero, so an offer the driver ignores cannot sit over the map for the rest of
 * the drive; the countdown restarts whenever [name] changes, which is the next tap. Key paths get a
 * longer window from the caller, since reaching the button takes more presses than a thumb does.
 */
@Composable
fun NavStopOffer(
    name: String,
    meta: String,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    // Issue #604: the tapped place is already a stop, so the card also offers to take it out.
    onRemove: (() -> Unit)? = null,
    autoDismissMs: Long = 10_000L,
    // Changes on every offer, so a second tap on the same place restarts the clock.
    offerKey: Any = name,
) {
    // Restarts on a new place, and only on a new place: a recomposition while the same offer is up
    // (a speedo tick, the detour figure landing) must not give the driver back their ten seconds.
    val left = remember(offerKey, autoDismissMs) { androidx.compose.animation.core.Animatable(1f) }
    val dismiss = rememberUpdatedState(onDismiss)
    LaunchedEffect(offerKey, autoDismissMs) {
        left.snapTo(1f)
        left.animateTo(
            0f,
            androidx.compose.animation.core.tween(
                autoDismissMs.toInt(),
                easing = androidx.compose.animation.core.LinearEasing,
            ),
        )
        dismiss.value()
    }
    val ringColor = MaterialTheme.colorScheme.primary
    Surface(
        modifier = modifier.coversMap().fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        shadowElevation = 6.dp,
    ) {
        Row(
            Modifier.padding(start = 18.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                if (meta.isNotBlank()) {
                    Text(
                        meta,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            if (onRemove != null) {
                androidx.compose.material3.TextButton(
                    onClick = onRemove,
                    modifier = Modifier.dpadHighlight(RoundedCornerShape(20.dp)),
                ) { Text(stringResource(R.string.nav_stop_offer_remove)) }
            }
            androidx.compose.material3.Button(
                onClick = onAdd,
                modifier = Modifier.dpadHighlight(RoundedCornerShape(20.dp)),
            ) { Text(stringResource(R.string.nav_stop_offer_add)) }
            androidx.compose.material3.IconButton(
                onClick = onDismiss,
                modifier = Modifier.dpadHighlight(androidx.compose.foundation.shape.CircleShape),
            ) {
                // The ring is the clock: it says the offer is about to go without adding a number
                // to read at speed. Drawn behind the X, read in the draw phase so the countdown
                // never recomposes the card.
                androidx.compose.foundation.Canvas(Modifier.size(36.dp)) {
                    val stroke = 2.5.dp.toPx()
                    val inset = stroke / 2f
                    drawArc(
                        color = ringColor,
                        startAngle = -90f,
                        sweepAngle = -360f * left.value,
                        useCenter = false,
                        topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
                        size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round),
                    )
                }
                Icon(
                    Sym.Close,
                    contentDescription = stringResource(R.string.place_close_directions),
                )
            }
        }
    }
}

/**
 * The drive's two "hold something" controls behind ONE button (user 2026-09-18).
 *
 * Pause and mute used to sit as a two-target pill in the nav stack, which is 112 dp of a small
 * phone's right edge for two things you touch rarely. Now there is one 56 dp button: on a running
 * drive the FIRST tap slides the three voice choices out beside it for [OPEN_MS], on, alerts only
 * and off with the current one filled, and a second tap on the same button pauses (pausing on the
 * first tap made holding the drive the only way to reach the voice); while paused, one tap resumes.
 * A LONG PRESS steps the voice through the three, for people who know where it is. The button
 * carries both states - the glyph is pause or resume, the accent fill says the drive is held, and a
 * muted drive wears a small crossed speaker (a bell in "Alerts only") - because one control
 * standing for two states has to show both.
 *
 * Long press is touch-only by nature; the slide-out is the key path to the voice, which is what
 * keeps this D-pad legal.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun NavHoldControls(
    paused: Boolean,
    muted: Boolean,
    onPause: () -> Unit,
    onVoice: (muted: Boolean, alertsOnly: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    var openedAt by remember { mutableStateOf(0L) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    LaunchedEffect(open, openedAt) {
        if (open) {
            kotlinx.coroutines.delay(OPEN_MS)
            open = false
        }
    }
    // A pick by keypad removes the focused choice with the slide-out, so focus comes back to the
    // button instead of jumping to the turn card.
    val buttonFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        VoiceSlideOut(
            open = open,
            muted = muted,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            onVoice = onVoice,
        ) { open = false; runCatching { buttonFocus.requestFocus() } }
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = if (paused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primaryContainer,
            contentColor = if (paused) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onPrimaryContainer,
            shadowElevation = 6.dp,
        ) {
            Box(
                Modifier
                    .size(56.dp)
                    .focusRequester(buttonFocus)
                    .dpadHighlight(RoundedCornerShape(16.dp))
                    .combinedClickable(
                        // The FIRST tap only opens the pop-out (user 2026-09-18). Pausing on that
                        // tap meant the one way to reach mute was to hold the drive first, which
                        // is not what the reach was for; the second tap on the same target, which
                        // has not moved, pauses. Anyone who knows the long press never sees this.
                        onClick = {
                            // Paused, the glyph already says what a tap does, so resuming is never
                            // the two-tap case.
                            if (open || paused) onPause() else open = true
                            openedAt = System.currentTimeMillis()
                        },
                        onLongClick = {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                            // Steps on, alerts only, off, for people who know where it is.
                            val alertsOnly = app.vela.ui.VoiceAlertsOnly.on.value
                            if (!muted) onVoice(true, true) else if (alertsOnly) onVoice(true, false) else onVoice(false, false)
                            open = false
                        },
                        onClickLabel = stringResource(
                            when {
                                paused -> R.string.nav_resume
                                open -> R.string.nav_pause
                                else -> R.string.nav_hold_controls
                            }
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (paused) Sym.PlayArrow else Sym.Pause,
                    contentDescription = stringResource(R.string.nav_hold_controls),
                )
                if (muted) {
                    // The second state, as a badge rather than a second button: a held drive and a
                    // silent one are different things and the button has to say which it is.
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .size(18.dp),
                    ) {
                        Icon(
                            if (app.vela.ui.VoiceAlertsOnly.on.value) Sym.NotificationsActive else Sym.VolumeOff,
                            contentDescription = null,
                            modifier = Modifier.padding(3.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * The drive's speaker button with Pause in the bar: the glyph is the current voice mode, and a
 * tap slides the three choices out beside it for [OPEN_MS] (issue 735). It wears what the other
 * floating buttons wear, and so does its slide-out.
 */
@Composable
fun NavVoiceButton(
    muted: Boolean,
    onVoice: (muted: Boolean, alertsOnly: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    var openedAt by remember { mutableStateOf(0L) }
    LaunchedEffect(open, openedAt) {
        if (open) {
            kotlinx.coroutines.delay(OPEN_MS)
            open = false
        }
    }
    val themed = app.vela.ui.theme.wallpaperColorsInUse()
    val alertsOnly = app.vela.ui.VoiceAlertsOnly.on.value
    // A pick by keypad removes the focused choice with the slide-out, so focus comes back to the
    // button instead of jumping to the turn card.
    val buttonFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        VoiceSlideOut(
            open = open,
            muted = muted,
            color = if (themed) MaterialTheme.colorScheme.primaryContainer else navBarLook().bg,
            contentColor = if (themed) MaterialTheme.colorScheme.onPrimaryContainer else navBarLook().ink,
            onVoice = onVoice,
        ) { open = false; runCatching { buttonFocus.requestFocus() } }
        NavFab(
            onClick = { open = !open; openedAt = System.currentTimeMillis() },
            modifier = Modifier.focusRequester(buttonFocus).dpadHighlight(CircleShape),
        ) {
            Icon(
                if (!muted) Sym.VolumeUp else if (alertsOnly) Sym.NotificationsActive else Sym.VolumeOff,
                contentDescription = stringResource(R.string.nav_voice_button),
            )
        }
    }
}

/** The three voice modes side by side with the current one filled, the way the other apps' sound
 *  menu reads (issue 735), sliding out from the button to its right. A choice sets its mode
 *  outright and closes the slide-out. */
@Composable
private fun VoiceSlideOut(
    open: Boolean,
    muted: Boolean,
    color: Color,
    contentColor: Color,
    onVoice: (muted: Boolean, alertsOnly: Boolean) -> Unit,
    close: () -> Unit,
) {
    // The map credit fades while this row is out: the row runs across its strip (issue #840).
    androidx.compose.runtime.SideEffect { VoiceSlideOutOpen.value = open }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { VoiceSlideOutOpen.value = false } }
    androidx.compose.animation.AnimatedVisibility(
        visible = open,
        enter = androidx.compose.animation.expandHorizontally(expandFrom = Alignment.End) +
            androidx.compose.animation.fadeIn(),
        exit = androidx.compose.animation.shrinkHorizontally(shrinkTowards = Alignment.End) +
            androidx.compose.animation.fadeOut(),
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = color,
            contentColor = contentColor,
            shadowElevation = 6.dp,
            modifier = Modifier.padding(end = 8.dp),
        ) {
            val alertsOnly = app.vela.ui.VoiceAlertsOnly.on.value
            Row {
                HoldChoice(
                    icon = Sym.VolumeUp,
                    label = stringResource(R.string.settings_voice_mode_on),
                    filled = !muted,
                ) { onVoice(false, false); close() }
                HoldChoice(
                    icon = Sym.NotificationsActive,
                    label = stringResource(R.string.settings_voice_mode_alerts),
                    filled = muted && alertsOnly,
                ) { onVoice(true, true); close() }
                HoldChoice(
                    icon = Sym.VolumeOff,
                    label = stringResource(R.string.settings_voice_mode_off),
                    filled = muted && !alertsOnly,
                ) { onVoice(true, false); close() }
            }
        }
    }
}

/** Whether the speaker's three voice choices are slid out: the map's OpenStreetMap credit
 *  (`OsmCredit` in MapScreen.kt during a drive, DrivingChrome's in driving mode) fades while they
 *  are, since they run across its strip (#840). */
internal val VoiceSlideOutOpen = androidx.compose.runtime.mutableStateOf(false)

/** One voice choice in the slide-out: the glyph over its name, filled when it is the current mode. */
@Composable
private fun HoldChoice(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    filled: Boolean,
    onClick: () -> Unit,
) {
    val tint = if (filled) MaterialTheme.colorScheme.onPrimary else LocalContentColor.current
    Column(
        Modifier
            .height(56.dp)
            .widthIn(min = 56.dp)
            .background(if (filled) MaterialTheme.colorScheme.primary else Color.Transparent)
            .dpadHighlight(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/** How long the pop-out waits before closing itself. Long enough to open it, look, and reach the
 *  second target from the wheel; short enough that it is never still there at the next junction. */
private const val OPEN_MS = 6_000L

/** A run of whitespace, compiled once (the banner used to compile it on every fix). */
private val WS_RUN = Regex("\\s+")
