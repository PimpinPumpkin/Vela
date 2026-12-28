package app.vela.ui.nav

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.vela.R
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.Lane
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.nav.CardSteps
import app.vela.core.nav.StayOn
import app.vela.core.nav.TurnCard
import app.vela.core.util.RoadNameShort
import app.vela.ui.PowerSaving
import app.vela.ui.dpadHighlight
import app.vela.ui.formatArrivalClock
import app.vela.ui.formatDistance
import app.vela.ui.formatDuration
import app.vela.ui.formatSpeed
import app.vela.ui.formatSpeedLimit
import app.vela.ui.icons.NavIcons
import app.vela.ui.icons.Sym
import app.vela.ui.map.MapUiState
import kotlin.math.roundToInt

private val CardColor = Color(0xFF131314)
// The card's street name as Google sets it: its size, the smaller street word, and the letters a little closer together.
private const val STREET_SP = 26.25f
private const val STREET_END_SP = 14f
private const val STREET_SPACING_SP = -0.55f
private val LaneDim = Color(0xFF717172)
private val SpeedEdge = Color(0xFF5F6368)
private val SpeedUnit = Color(0xFFBDC1C6)
private val CARD_CORNER = 16.dp

/** From here the card says which road to stay on and how far, instead of a turn that is far off. */
private const val STAY_ON_M = 4650.0

/** The turns that show the name of the street they enter even when it has a number too. A ramp, a fork and a merge keep the shield. */
private val STREET_TURNS = setOf(
    ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT,
    ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT, ManeuverType.UTURN, ManeuverType.STRAIGHT,
)

/** The street name a plain turn shows, null when the road goes by its number ([ref]) or the turn is not one of [STREET_TURNS]. */
internal fun savingStreetName(type: ManeuverType, road: String?, ref: String?): String? {
    val name = road?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (type !in STREET_TURNS) return null
    fun key(s: String) = s.filter(Char::isLetterOrDigit).lowercase()
    val r = ref?.let(::key).orEmpty()
    return name.takeIf { r.isEmpty() || !key(it).startsWith(r) }
}

private val COMPASS_LETTERS = setOf("N", "S", "E", "W", "NE", "NW", "SE", "SW")

/** The leading compass letter of a shortened name, set as small as its street word: "E 8th" is ("E", "8th"). */
internal fun leadingCompass(main: String): Pair<String?, String> {
    val cut = main.indexOf(' ')
    return if (cut > 0 && main.substring(0, cut) in COMPASS_LETTERS) main.substring(0, cut) to main.substring(cut + 1) else null to main
}

/** A shortened name and the words that close it, a street word and a compass letter: "8th St NW" is ("8th", "St NW"), and the first
 *  word always stays with the name. */
internal fun nameAndTail(name: String): Pair<String, String> {
    val words = name.trim().split(' ').filter { it.isNotEmpty() }
    var cut = words.size
    if (cut > 1 && words[cut - 1] in COMPASS_LETTERS) cut--
    if (cut > 1 && RoadNameShort.trailingType(words.take(cut).joinToString(" ")) != null) cut--
    return words.take(cut).joinToString(" ") to words.drop(cut).joinToString(" ")
}

/** Whether the screen shows now: chosen, a drive runs, and not in the mini map. */
internal fun powerSavingShows(navigating: Boolean): Boolean = PowerSaving.active.value && navigating && !app.vela.ui.PipMode.active.value

/** Before the car has moved no limit stands beside the speed, which reads 0 as on Google's screen. Under 0.4 m/s is the noise of the
 *  fix. */
internal fun beforeMoving(moved: Boolean, speedMps: Float?): Boolean = !moved && (speedMps ?: 0f) < 0.4f

/** What Google's screen asks the panel for. A screen without it takes the nearest it has, often 60. */
private const val PANEL_HZ = 30f

/** Against burn-in, Google's figures: the picture moves a pixel a minute, within 5 pixels each way across the short side. */
private const val BURN_IN_MS = 60_000L
private const val BURN_IN_PX = 5

/** Where the picture stands after [step] moves: a pixel a move from the middle, turning round at [max] each way. */
internal fun burnInAt(step: Int, max: Int): Int {
    if (max <= 0) return 0
    val p = (step + max) % (4 * max)
    return if (p <= 2 * max) p - max else 3 * max - p
}

/** How far the picture may stand from the middle across a side of [side] pixels, the shorter side being [short]: Google leaves
 *  [BURN_IN_PX] on the short one and the same share on the long one. */
internal fun burnInRoom(side: Int, short: Int): Int = if (short > 0) BURN_IN_PX * side / short else 0

/** What Google's screen does for the panel while it is up: the low refresh rate and the slow move of the whole picture. Both are
 *  taken back when this leaves the composition, so on every way out. */
@Composable
private fun PanelCare(activity: Activity?) {
    LaunchedEffect(activity) {
        val window = activity?.window ?: return@LaunchedEffect
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@LaunchedEffect
        val mode = window.attributes.preferredDisplayModeId
        val rate = window.attributes.preferredRefreshRate
        fun ask(m: Int, r: Float) {
            val a = window.attributes
            if (a.preferredDisplayModeId == m && a.preferredRefreshRate == r) return
            a.preferredDisplayModeId = m // a chosen mode would win over the rate
            a.preferredRefreshRate = r
            window.attributes = a
        }
        try {
            // Asked again each second: whatever else asks for a rate on resume or rotation must not stay over this screen.
            while (true) { ask(0, PANEL_HZ); kotlinx.coroutines.delay(1_000) }
        } finally {
            ask(mode, rate)
        }
    }
    LaunchedEffect(activity) {
        val window = activity?.window ?: return@LaunchedEffect
        val picture = window.findViewById<android.view.View>(android.R.id.content) ?: return@LaunchedEffect
        // Black behind the picture, or a light theme's window shows as a bright line along the side it has moved from.
        val behind = window.decorView.background
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
        try {
            var step = 0
            while (true) {
                kotlinx.coroutines.delay(BURN_IN_MS)
                step++
                val short = minOf(picture.width, picture.height)
                picture.translationX = burnInAt(step, burnInRoom(picture.width, short)).toFloat()
                picture.translationY = burnInAt(step, burnInRoom(picture.height, short)).toFloat()
            }
        } finally {
            picture.translationX = 0f
            picture.translationY = 0f
            window.setBackgroundDrawable(behind)
        }
    }
}

/** The battery button of the drive's column. */
@Composable
internal fun PowerSavingButton(state: MapUiState) {
    if (state.travelMode != app.vela.core.model.TravelMode.DRIVE || !PowerSaving.on.value || !PowerSaving.showButton.value) return
    val context = LocalContext.current
    NavFab(onClick = { context.activity()?.let(PowerSaving::enterUnlocked) }, modifier = Modifier.dpadHighlight(CircleShape)) {
        Icon(NavIcons.BatteryPlus, contentDescription = stringResource(R.string.settings_power_saving))
    }
}

/** Brings the screen up after [PowerSaving.idleMs] without a touch. It sleeps until then; a touch meanwhile moves the time on. */
@Composable
internal fun PowerSavingIdleSwitch(state: MapUiState) {
    val idle = PowerSaving.idleMs.longValue
    val inPip = app.vela.ui.PipMode.active.value
    val foreground by app.vela.ui.AppVisibility.foreground.collectAsState()
    if (!PowerSaving.on.value || idle <= 0 || PowerSaving.active.value || inPip || !foreground || !state.navigating || state.navPaused ||
        state.travelMode != app.vela.core.model.TravelMode.DRIVE || state.results.isNotEmpty() || state.showSteps || state.editingStops
    ) return
    val context = LocalContext.current
    LaunchedEffect(idle, inPip, foreground) {
        while (true) {
            val wait = PowerSaving.idleRemaining(android.os.SystemClock.uptimeMillis()) ?: return@LaunchedEffect
            if (wait > 0) { kotlinx.coroutines.delay(wait); continue }
            context.activity()?.let(PowerSaving::enterUnlocked)
            kotlinx.coroutines.delay(500)
        }
    }
}

/** What stands over the black map: the next turn in a card, the speed and its limit, the time left with distance and arrival. No
 *  buttons: a tap anywhere, or OK, goes back to the map. */
@Composable
internal fun BoxScope.PowerSavingScreen(state: MapUiState) {
    val activity = LocalContext.current.activity()
    val currentDark = androidx.compose.runtime.rememberUpdatedState(app.vela.ui.theme.isAppInDarkTheme())
    // White status bar icons on black, dim ones in a black navigation bar; the current theme's own come back on the way out.
    DisposableEffect(activity) {
        val window = activity?.window
        val bars = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) }
        @Suppress("DEPRECATION")
        val barColor = window?.navigationBarColor
        // The system's own wash behind the buttons is near white under dark icons: off, and the bar black.
        val wash = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window?.isNavigationBarContrastEnforced else null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window?.isNavigationBarContrastEnforced = false
        @Suppress("DEPRECATION")
        window?.navigationBarColor = android.graphics.Color.BLACK
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = true
        onDispose {
            val lightBars = !currentDark.value
            bars?.isAppearanceLightStatusBars = lightBars
            bars?.isAppearanceLightNavigationBars = lightBars
            @Suppress("DEPRECATION")
            barColor?.let { window?.navigationBarColor = it }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) wash?.let { window?.isNavigationBarContrastEnforced = it }
        }
    }
    PanelCare(activity)
    androidx.activity.compose.BackHandler { activity?.let(PowerSaving::requestExit) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(
        Modifier
            .fillMaxSize()
            .focusRequester(focus)
            .onKeyEvent { ev ->
                val ok = ev.key == Key.Enter || ev.key == Key.NumPadEnter || ev.key == Key.DirectionCenter
                if (ok && ev.type == KeyEventType.KeyUp) activity?.let(PowerSaving::requestExit)
                ok
            }
            .focusable()
            .pointerInput(activity) { detectTapGestures(onTap = { activity?.let(PowerSaving::requestExit) }) },
    )
    TurnPart(state, Modifier.align(Alignment.TopStart))
    BottomPart(state)
}

@Composable
private fun TurnPart(state: MapUiState, modifier: Modifier) {
    val mans = state.activeRoute?.maneuvers
    val step = state.nav.stepIndex
    val off = CardSteps.offLine(state.nav)
    val shown = if (off != null) null else mans?.getOrNull(step)?.let { DriveNames.step(it, state.roadNameLatin) }
    val toTurn = state.nav.distanceToNextManeuver
    val text = DriveNames.text(state.maneuverText, state.roadNameLatin)
    val on = mans?.getOrNull(step - 1)?.let { m -> val gone = m.distanceMeters - toTurn; m.roadAt(gone).first to m.shieldRefAt(gone) }
    val (endStep, toEnd) = if (mans != null && shown != null) StayOn.target(mans, step, toTurn) else step to toTurn
    val end = mans?.getOrNull(endStep)?.let { DriveNames.step(it, state.roadNameLatin) }
    val stayOn = shown != null && end != null && end.type != ManeuverType.ARRIVE && step > 0 && toEnd >= STAY_ON_M && (on?.first ?: on?.second) != null
    Column(modifier.statusBarsPadding().padding(start = 11.5.dp, end = 11.dp, top = 15.dp).fillMaxWidth()) {
        Surface(color = CardColor, contentColor = Color.White, shape = RoundedCornerShape(CARD_CORNER), modifier = Modifier.fillMaxWidth().zIndex(1f)) {
            Column {
                when {
                    shown == null || text.isEmpty() -> OffLineRow(off, state)
                    stayOn && on != null && end != null -> StayOnRows(on.first, on.second, toEnd, end, if (endStep == step) text else end.instruction)
                    else -> TurnRow(shown, text, toTurn, on?.second)
                }
                val lanes = shown?.lanes.orEmpty()
                if (shown != null && !stayOn && TurnCard.lanesShown(toTurn, TurnCard.laneShowM(state.mySpeed?.toDouble()), false, false, lanes, null)) {
                    Box(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) { LaneStrip(lanes, shown.type) }
                }
            }
        }
        val next = mans?.let { it.getOrNull(CardSteps.next(it, step)) }
        if (shown != null && !stayOn && next != null && next.type != ManeuverType.ARRIVE && TurnCard.isCompoundNext(CardSteps.gapM(mans, step))) {
            // It starts behind the card, so the card's round corner leaves no notch between them.
            Surface(
                color = CardColor, contentColor = Color.White, shape = RoundedCornerShape(bottomStart = CARD_CORNER, bottomEnd = CARD_CORNER),
                modifier = Modifier.offset(y = -CARD_CORNER),
            ) {
                Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp + CARD_CORNER, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.nav_compound_then).replaceFirstChar { it.uppercase() }, fontSize = 17.sp)
                    Spacer(Modifier.width(8.dp))
                    StepGlyph(next, 22)
                }
            }
        }
    }
}

/** Off the route the old next turn is stale: the card says what the turn card says there. */
@Composable
private fun OffLineRow(off: CardSteps.OffLine?, state: MapUiState) {
    Row(Modifier.heightIn(min = 90.dp).padding(horizontal = 22.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        val noSignal = off == CardSteps.OffLine.NO_SIGNAL
        Icon(if (noSignal) Sym.PublicOff else Sym.Refresh, contentDescription = null, modifier = Modifier.size(40.dp))
        Spacer(Modifier.width(22.dp))
        Column {
            if (off != null) Text(stringResource(if (noSignal) R.string.nav_no_signal else R.string.nav_rerouting), fontSize = 24.sp)
            state.nav.backToRoute?.let { Text(stringResource(backToRouteRes(it.side), formatDistance(it.meters)), fontSize = 17.sp) }
        }
    }
}

@Composable
private fun StepGlyph(m: Maneuver, sizeDp: Int) = Icon(
    if (m.type == ManeuverType.ROUNDABOUT || m.type == ManeuverType.EXIT_ROUNDABOUT) rememberRoundaboutGlyph(m.roundabout) else maneuverIcon(m.type),
    contentDescription = null, modifier = Modifier.size(sizeDp.dp),
)

@Composable
private fun TurnRow(m: Maneuver, text: String, toTurn: Double, currentRef: String?) {
    Row(Modifier.heightIn(min = 90.dp).padding(end = 16.dp, top = 11.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(85.dp).padding(start = 5.dp)) { StepGlyph(m, 72) }
        Column {
            // The start ("Head north") has no distance.
            if (m.type != ManeuverType.DEPART && toTurn >= 1.0) Text(formatDistance(toTurn), fontSize = 24.sp, maxLines = 1, modifier = Modifier.padding(bottom = 5.dp))
            val signs = TurnCard.signs(text, m.shieldRef, m.type, currentRef, rerouting = false)
            val exit = signs.firstOrNull { it.isExit }
            val street = if (exit == null) savingStreetName(m.type, m.road, m.ref) else null
            val shield = signs.firstOrNull { !it.isExit }.takeIf { street == null }
            val sign = NavStringsRegistry.current().signDestination(text)
            if (exit != null || shield != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    exit?.let { SignChip(it, onBanner = true, exitLeft = exitOnLeft(m.type)) }
                    shield?.let { SignChip(it, onBanner = true) }
                }
                val toward = sign ?: m.road?.takeIf { it.isNotBlank() && shield == null }
                if (toward != null) Text(roadHeadline(toward, 21.5f, 13f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                val road = street ?: m.road?.takeIf { it.isNotBlank() }
                // A name that wraps is set in one size, so no short word is left alone on a smaller second line.
                var wrapped by remember(road) { mutableStateOf(false) }
                if (road == null) Text(RoadNameShort.inText(text, null), fontSize = 22.sp, lineHeight = 27.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                else Text(
                    roadHeadline(road, STREET_SP, if (wrapped) STREET_SP else STREET_END_SP), lineHeight = 32.sp, letterSpacing = STREET_SPACING_SP.sp, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { if (it.lineCount > 1) wrapped = true },
                )
            }
        }
    }
}

/** "Stay on [road]" over "5.9 mi to [exit or road]". */
@Composable
private fun StayOnRows(name: String?, ref: String?, toTurn: Double, m: Maneuver, text: String) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 9.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.power_saving_stay_on), fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            val shield = ref?.let { TurnCard.currentShield(it, false, emptyList()) }
            if (shield != null) SignChip(Sign(isExit = false, label = shield), onBanner = true)
            else Text(roadHeadline(name ?: ref.orEmpty(), 19f, 12f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.power_saving_distance_to, formatDistance(toTurn)), fontSize = 19.sp, maxLines = 1)
            val exit = TurnCard.signs(text, m.shieldRef, m.type, ref, rerouting = false).firstOrNull { it.isExit }
            if (exit != null) SignChip(exit, onBanner = true, exitLeft = exitOnLeft(m.type))
            else (m.road ?: m.ref)?.let { Text(roadHeadline(it, 19f, 12f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** A road name with its leading compass letter, street word and direction small on the same line ("E 8th St"). */
private fun roadHeadline(road: String, bigSp: Float, smallSp: Float): AnnotatedString {
    val (main, suffix) = nameAndTail(RoadNameShort.shorten(road))
    val (lead, name) = leadingCompass(main)
    val small = SpanStyle(fontSize = smallSp.sp, fontWeight = FontWeight.Medium)
    return buildAnnotatedString {
        if (lead != null) { pushStyle(small); append("$lead "); pop() }
        pushStyle(SpanStyle(fontSize = bigSp.sp, fontWeight = FontWeight.Medium)); append(name); pop()
        if (suffix.isNotEmpty()) { pushStyle(small); append(" $suffix"); pop() }
    }
}

@Composable
private fun BoxScope.BottomPart(state: MapUiState) {
    val showSpeed = app.vela.ui.SpeedDisplay.on.value && state.mySpeed != null
    val moved = remember { mutableStateOf(false) }
    if ((state.mySpeed ?: 0f) > 1.5f) moved.value = true
    var note by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(NOTE_MS); note = false }
    Column(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black).navigationBarsPadding().padding(top = 14.4.dp, bottom = 6.9.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(0.6.dp),
    ) {
        // Beside the speed boxes, which stand on the panel's left end.
        if (note) Text(
            stringResource(R.string.power_saving_is_on), color = Color.White, fontSize = 14.sp, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(start = if (showSpeed) 158.dp else 16.dp, end = 16.dp),
        )
        val left = state.nav.remainingDuration
        // The time in the face the app has for titles, as on Google's screen.
        val titles = LocalTextStyle.current.copy(fontFamily = MaterialTheme.typography.titleLarge.fontFamily)
        Text(formatDuration(left), color = Color.White, fontSize = 27.6.sp, style = titles, maxLines = 1)
        Text(formatDistance(state.nav.remainingDistance) + "  \u2022  " + formatArrivalClock(left), color = Color.White, fontSize = 17.sp, maxLines = 1)
    }
    if (showSpeed) SpeedBoxes(
        state.mySpeed, state.speedLimitKmh ?: state.speedLimitOverlayKmh, moved.value,
        Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(start = 19.dp, bottom = 69.dp),
    )
}

private const val NOTE_MS = 5_000L

/** The speed over its unit in a black box, and the posted limit beside it: the rectangle or the red ring of the country's signs.
 *  Over the limit the number is red. No animation: the screen draws as little as it can. */
@Composable
private fun SpeedBoxes(speedMps: Float?, limitKmh: Double?, moved: Boolean, modifier: Modifier) {
    val still = beforeMoving(moved, speedMps)
    val (value, unit) = formatSpeed((speedMps ?: 0f).let { if (it < 0.4f) 0f else it })
    val limit = limitKmh?.let { formatSpeedLimit(it).first }
    val imperial = app.vela.ui.Units.imperial.value
    Row(modifier, verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(15.dp)) {
        val box = RoundedCornerShape(12.dp)
        Column(
            Modifier.size(62.dp).background(Color.Black, box).border(1.5.dp, SpeedEdge, box),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            val over = limit != null && !still && value > limit
            // Google writes its speed in the phone's own font, not in its app font.
            Text("$value", color = if (over) Color(0xFFF28B82) else Color.White, fontSize = 26.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Default, maxLines = 1)
            Text(unit, color = SpeedUnit, fontSize = 11.25.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, fontFamily = FontFamily.Default, maxLines = 1, modifier = Modifier.offset(y = (-3.3).dp))
        }
        if (limit == null || still) return@Row
        if (app.vela.core.nav.RegionRules.rectangleSpeedSign(app.vela.ui.Units.region, imperial)) {
            val sign = RoundedCornerShape(6.dp)
            Column(
                Modifier.size(width = 54.dp, height = 62.dp).background(Color.Black, sign).border(2.dp, Color.White, sign).padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("LIMIT", color = Color.White, fontSize = 9.sp, lineHeight = 11.sp, maxLines = 1)
                Text("$limit", color = Color.White, fontSize = if (limit > 99) 20.sp else 24.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        } else Box(Modifier.size(48.dp).background(Color.Black, CircleShape).border(4.dp, Color(0xFFD32F2F), CircleShape), contentAlignment = Alignment.Center) {
            Text("$limit", color = Color.White, fontSize = if (limit > 99) 16.sp else 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

/** The lanes along the bottom of the card: a gray arrow each, white for the ones to use, a tick between two lanes. */
@Composable
private fun LaneStrip(lanes: List<Lane>, maneuver: ManeuverType) {
    val cells = TurnCard.laneArrows(lanes, maneuver).take(8)
    Row(horizontalArrangement = Arrangement.Center) {
        cells.forEachIndexed { i, cell ->
            Canvas(Modifier.size(width = 31.dp, height = 45.7.dp)) {
                val stroke = 3.7.dp.toPx()
                val baseX = size.width / 2f
                val bottom = 36.dp.toPx()
                val stemTop = bottom - 10.2.dp.toPx()
                drawLine(if (cell.lit.isNotEmpty()) Color.White else LaneDim, Offset(baseX, bottom), Offset(baseX, stemTop), stroke, cap = StrokeCap.Butt)
                cell.kinds.sortedBy { if (it in cell.lit) 1 else 0 }.forEach { laneHead(it, if (it in cell.lit) Color.White else LaneDim, baseX, stemTop, bottom, stroke) }
                if (i < cells.size - 1) drawLine(LaneDim, Offset(size.width, bottom + 1.2.dp.toPx()), Offset(size.width, size.height), 1.2.dp.toPx())
            }
        }
    }
}

/** One lane's arrow: straight on, a turn that bends square off the stem, or a slight turn at 45 degrees. */
private fun DrawScope.laneHead(indication: String, color: Color, baseX: Float, stemTop: Float, bottom: Float, stroke: Float) {
    val deg = when (indication.trim().lowercase().replace('_', ' ')) {
        "slight right", "merge to right" -> 45f
        "slight left", "merge to left" -> -45f
        "right", "sharp right", "uturn" -> 90f
        "left", "sharp left" -> -90f
        else -> 0f
    }
    // The chevron: its middle line's corner at (cx, cy), pointing along (ux, uy), both arms 45 degrees back.
    fun chevron(cx: Float, cy: Float, ux: Float, uy: Float) {
        val a = 3.8.dp.toPx()
        drawPath(Path().apply {
            moveTo(cx + (-ux - uy) * a, cy + (-uy + ux) * a); lineTo(cx, cy); lineTo(cx + (-ux + uy) * a, cy + (-uy - ux) * a)
        }, color, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Miter))
    }
    if (kotlin.math.abs(deg) == 90f) {
        val sgn = if (deg < 0f) -1f else 1f
        val y = bottom - 18.dp.toPx(); val r = 3.7.dp.toPx(); val cornerX = baseX + sgn * (20.9.dp.toPx() - 0.707f * stroke)
        drawPath(Path().apply {
            moveTo(baseX, bottom - 8.dp.toPx()); lineTo(baseX, y + r); quadraticBezierTo(baseX, y, baseX + sgn * r, y); lineTo(cornerX, y)
        }, color, style = Stroke(width = stroke, cap = StrokeCap.Butt))
        chevron(cornerX, y, sgn, 0f)
        return
    }
    if (deg != 0f) {
        val u = 0.602.dp.toPx()
        val sgn = if (deg < 0f) -1f else 1f
        fun at(x: Float, yUp: Float) = Offset(baseX + sgn * x * u, bottom - yUp * u)
        val bend = Path().apply {
            // The foot sits a full stroke inside the stem, or a hairline shows where the two meet.
            val a = at(0f, 14f); val c = at(0f, 21.3f); val e = at(3f, 24.3f); val k = at(18.65f, 39.95f)
            moveTo(a.x, a.y)
            quadraticBezierTo(c.x, c.y, e.x, e.y)
            lineTo(k.x, k.y)
        }
        drawPath(bend, color, style = Stroke(width = stroke, cap = StrokeCap.Butt))
        fun arm(x0: Float, y0: Float, x1: Float, y1: Float) {
            val p0 = at(x0, y0); val p1 = at(x1, y1)
            drawRect(color, Offset(minOf(p0.x, p1.x), minOf(p0.y, p1.y)), Size(kotlin.math.abs(p1.x - p0.x), kotlin.math.abs(p1.y - p0.y)))
        }
        arm(8.4f, 35.7f, 21.4f, 42.7f)
        arm(14.4f, 29.2f, 21.4f, 42.7f)
        return
    }
    val cy = 0.707f * stroke
    // From inside the stem, so the two read as one line.
    drawLine(color, Offset(baseX, stemTop + stroke * 0.5f), Offset(baseX, cy), stroke, cap = StrokeCap.Butt)
    chevron(baseX, cy, 0f, -1f)
}

private fun Context.activity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper && c !is Activity) c = c.baseContext
    return c as? Activity
}
