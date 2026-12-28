package app.vela.ui.map

import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.AnimatedVisibility
import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.vela.R
import app.vela.core.hazard.HazardPolicy
import app.vela.core.hazard.HazardSeverity
import app.vela.core.hazard.HazardSnapshot
import app.vela.core.hazard.HazardText
import app.vela.core.model.Route
import app.vela.data.HazardFeed
import app.vela.ui.WeatherHazards
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The two places a driver is told that a warning is on the route: a card above the time line in the route picker, and a black sheet
 * over the trip bar for about ten seconds when the drive starts. Both read [HazardFeed.alertOnRoute]; neither exists while the
 * warnings are off.
 */

/** The alert a route crosses: its cleaned title, the alert itself for the glyph, and which second line it gets. */
// A plain class: state equality would compare every outline vertex of the hazard on the main thread.
internal class RouteAlert(val title: String, val hazard: app.vela.core.hazard.Hazard, val detourIsWorse: Boolean = false)

/** A route at least this long also gets the alert's marker on its line. */
private const val ROUTE_MARK_M = 200_000.0

/** The alert the [route] crosses, or null. Checked off the main thread. */
@Composable
internal fun rememberRouteAlertTitle(route: Route?): RouteAlert? {
    if (!WeatherHazards.on.value) return null
    val line = route?.polyline
    // The fetch runs apart from the check: its own results restart the check, and as one job they cancelled themselves on every
    // arrival and never answered. Keyed on the lists' read times, so a list the drive's own poll brings gets its outlines too.
    LaunchedEffect(line, HazardFeed.snapshot.value.fetchedAtMs) { if (line != null) withContext(Dispatchers.Default) { HazardFeed.refreshForRoute(line) } }
    return produceState<RouteAlert?>(null, line, HazardFeed.listsRev.intValue) {
        value = if (line == null) null else withContext(Dispatchers.Default) {
            val h = HazardFeed.alertOnRoute(line)
            HazardFeed.routeAlert = h
            val mark = h?.takeIf { (route?.distanceMeters ?: 0.0) >= ROUTE_MARK_M }?.let { HazardPolicy.middleOnRoute(it, line) }
            // Moderate = the yellow marker image; no title and no area = no label.
            HazardFeed.routeMark.value = if (h == null || mark == null) HazardSnapshot.EMPTY else HazardSnapshot(
                listOf(h.copy(severity = HazardSeverity.MODERATE, title = "", areaDesc = null, polygons = emptyList(), point = mark)),
            )
            h?.let { RouteAlert(HazardText.title(it), it, HazardPolicy.detourIsWorse(it, route?.summary)) }
        }
    }.value
}

private val FloodRed = Color(0xFFDF2A00)

/** The flood glyph: a red disc with three white wave lines. Same drawing as the map marker. */
@Composable
internal fun FloodBadge(size: Dp, fill: Color = FloodRed, modifier: Modifier = Modifier, ink: Color = Color.White) {
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension
        val r = s / 2f
        drawCircle(fill, radius = r, center = Offset(r, r))
        val w = s * 0.56f
        val x0 = r - w / 2f
        val amp = s * 0.065f
        val q = w / 8f
        for (dy in floatArrayOf(-0.19f, 0f, 0.19f)) {
            val y = r + s * dy
            val path = Path()
            path.moveTo(x0, y)
            for (k in 0 until 4) {
                val xs = x0 + k * 2 * q
                path.quadraticTo(xs + q, y + if (k % 2 == 0) -amp * 2 else amp * 2, xs + 2 * q, y)
            }
            drawPath(path, ink, style = Stroke(width = s * 0.065f, cap = StrokeCap.Round))
        }
    }
}

/** The alert's glyph matching the map badge 1:1 (flood waves, snowflake, wind gusts, flame, bolt, sun, or exclamation mark). */
@Composable
internal fun HazardBadgeIcon(h: app.vela.core.hazard.Hazard, size: Dp, modifier: Modifier = Modifier, fill: Color? = null, ink: Color = Color.White) {
    val key = app.vela.core.hazard.HazardBadge.imageKey(h)
    val glyph = key.substringBefore('-')
    val disc = fill ?: Color(android.graphics.Color.parseColor(app.vela.core.hazard.HazardBadge.colorOf(key)))
    if (glyph == "flood") { FloodBadge(size, disc, modifier, ink); return }
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension
        val r = s / 2f
        drawCircle(disc, radius = r, center = Offset(r, r))
        val sw = Stroke(width = s * 0.072f, cap = StrokeCap.Round)
        when (glyph) {
            "winter" -> {
                // A six-pointed snowflake.
                val arm = s * 0.28f
                val barb = s * 0.095f
                val bAt = arm * 0.60f
                for (i in 0 until 6) {
                    val a = Math.toRadians(i * 60.0 - 90.0)
                    val ca = kotlin.math.cos(a).toFloat()
                    val sa = kotlin.math.sin(a).toFloat()
                    drawLine(ink, Offset(r, r), Offset(r + arm * ca, r + arm * sa), strokeWidth = sw.width, cap = StrokeCap.Round)
                    val bx = r + bAt * ca
                    val by = r + bAt * sa
                    for (da in doubleArrayOf(-0.68, 0.68)) {
                        val ba = a + da
                        drawLine(
                            ink,
                            Offset(bx, by),
                            Offset(bx + barb * kotlin.math.cos(ba).toFloat(), by + barb * kotlin.math.sin(ba).toFloat()),
                            strokeWidth = sw.width * 0.85f,
                            cap = StrokeCap.Round,
                        )
                    }
                }
            }
            "wind" -> {
                val p = Path().apply {
                    moveTo(s * 0.23f, s * 0.42f); lineTo(s * 0.66f, s * 0.42f)
                    cubicTo(s * 0.77f, s * 0.42f, s * 0.77f, s * 0.27f, s * 0.65f, s * 0.28f)
                    moveTo(s * 0.20f, s * 0.56f); lineTo(s * 0.74f, s * 0.56f)
                    moveTo(s * 0.28f, s * 0.68f); lineTo(s * 0.60f, s * 0.68f)
                    cubicTo(s * 0.71f, s * 0.68f, s * 0.71f, s * 0.81f, s * 0.59f, s * 0.79f)
                }
                drawPath(p, ink, style = sw)
            }
            "fire" -> {
                val p = Path().apply {
                    moveTo(r, s * 0.20f)
                    cubicTo(s * 0.68f, s * 0.36f, s * 0.74f, s * 0.56f, s * 0.68f, s * 0.68f)
                    cubicTo(s * 0.63f, s * 0.77f, s * 0.56f, s * 0.80f, r, s * 0.80f)
                    cubicTo(s * 0.38f, s * 0.80f, s * 0.30f, s * 0.70f, s * 0.32f, s * 0.56f)
                    cubicTo(s * 0.34f, s * 0.44f, s * 0.44f, s * 0.34f, r, s * 0.20f)
                    close()
                }
                drawPath(p, ink)
            }
            "storm" -> {
                val p = Path().apply {
                    moveTo(s * 0.56f, s * 0.20f)
                    lineTo(s * 0.32f, s * 0.54f)
                    lineTo(s * 0.50f, s * 0.54f)
                    lineTo(s * 0.43f, s * 0.81f)
                    lineTo(s * 0.69f, s * 0.45f)
                    lineTo(s * 0.51f, s * 0.45f)
                    close()
                }
                drawPath(p, ink)
            }
            "heat" -> {
                drawCircle(ink, radius = s * 0.14f, center = Offset(r, r))
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val ca = kotlin.math.cos(a).toFloat()
                    val sa = kotlin.math.sin(a).toFloat()
                    drawLine(ink, Offset(r + s * 0.21f * ca, r + s * 0.21f * sa), Offset(r + s * 0.30f * ca, r + s * 0.30f * sa), strokeWidth = sw.width, cap = StrokeCap.Round)
                }
            }
            else -> {
                val barW = s * 0.09f
                drawRoundRect(
                    ink, topLeft = Offset(r - barW / 2f, s * 0.26f), size = androidx.compose.ui.geometry.Size(barW, s * 0.32f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2f),
                )
                drawCircle(ink, radius = s * 0.05f, center = Offset(r, s * 0.72f))
            }
        }
    }
}

private val RouteSalmon = Color(0xFFF48A7F) // the route card's and the drive sheet's disc on dark
private val RouteGlyph = Color(0xFF212121)

/** The route picker's card: the alert's title over what it means for the route, between the mode tabs and the time line. A tap opens the alert. */
@Composable
internal fun RouteAlertCard(alert: RouteAlert, dark: Boolean, modifier: Modifier = Modifier, onOpen: () -> Unit = {}) {
    val ink = if (dark) Color(0xFFE8EAED) else Color(0xFF202124)
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (dark) Color(0xFF281D1C) else Color(0xFFFFF0EF))
            .dpadHighlight(shape)
            .clickable { onOpen(); HazardFeed.openOnRoute(alert.hazard) }
            .padding(start = 15.dp, end = 16.dp, top = 15.dp, bottom = 16.dp),
    ) {
        if (dark) HazardBadgeIcon(alert.hazard, 25.dp, fill = RouteSalmon, ink = RouteGlyph) else HazardBadgeIcon(alert.hazard, 25.dp, fill = FloodRed)
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(alert.title, color = ink, fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium)
            Text(
                stringResource(if (alert.detourIsWorse) R.string.hazard_route_major_roads else R.string.hazard_route_affected),
                color = ink, fontSize = 14.sp, lineHeight = 18.sp,
            )
        }
        Icon(Sym.ChevronRight, contentDescription = stringResource(R.string.hazard_open_alert), tint = ink, modifier = Modifier.size(24.dp))
    }
}

private const val NAV_SHEET_MS = 9_700
private const val NAV_SHEET_CAR_DP = 67 // the car's middle stays this far above the sheet

/** The drive-start sheet's height in px above the system bar, portrait only (0 = no sheet): the speed box and the buttons stand on it.
 *  In landscape it is in the left column, and lifting the buttons there would push them off the top. */
internal val navAlertSheetPx = androidx.compose.runtime.mutableIntStateOf(0)

/** The same sheet with the system bar: what the camera keeps the car above. */
internal val navAlertSheetCoverPx = androidx.compose.runtime.mutableIntStateOf(0)

/**
 * The bottom padding (a share of [heightPx]) that lifts the car clear of a sheet covering [coverPx], for a car the follow
 * camera draws at (1 + [topPad] - bottom) / 2 of the height. 0 without a sheet, or when the car already stands higher.
 */
internal fun navSheetPadBottom(topPad: Double, coverPx: Int, heightPx: Double, density: Float): Double {
    if (coverPx <= 0 || heightPx <= 0.0) return 0.0
    val carAt = (heightPx - coverPx - NAV_SHEET_CAR_DP * density) / heightPx
    return (1.0 + topPad - 2.0 * carAt).coerceIn(0.0, 0.5)
}

/** The drive-start sheet: over the trip bar, full width, black in both themes, with a Dismiss pill that fills up until it leaves. */
@Composable
private fun BoxScope.NavWeatherSheet(alert: RouteAlert, onGone: () -> Unit) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val up = remember { MutableTransitionState(false).apply { targetState = true } }
    val clock = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    fun clear() { navAlertSheetPx.intValue = 0; navAlertSheetCoverPx.intValue = 0 }
    fun close() { clear(); up.targetState = false } // the car and the speed box start down with the sheet
    LaunchedEffect(Unit) {
        // The frame clock, not an animation: with "remove animations" on, one would end at once and take the warning with it.
        val from = androidx.compose.runtime.withFrameMillis { it }
        while (clock.floatValue < 1f) androidx.compose.runtime.withFrameMillis { clock.floatValue = ((it - from).toFloat() / NAV_SHEET_MS).coerceAtMost(1f) }
        close()
    }
    LaunchedEffect(up.isIdle, up.currentState) { if (up.isIdle && !up.currentState) onGone() }
    DisposableEffect(Unit) { onDispose { clear() } }
    AnimatedVisibility(
        up,
        modifier = Modifier.align(if (landscape) AbsoluteAlignment.BottomLeft else Alignment.BottomCenter).zIndex(2f),
        enter = slideInVertically { it }, exit = slideOutVertically { it },
    ) { Column(
        Modifier
            .widthIn(max = if (landscape) HAZARD_SHEET_LANDSCAPE_WIDTH else Dp.Unspecified)
            .fillMaxWidth()
            .onSizeChanged { navAlertSheetCoverPx.intValue = if (landscape) 0 else it.height }
            .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
            .background(Color.Black)
            .pointerInput(Unit) { detectTapGestures {} } // the trip bar under it takes no touch
            .navigationBarsPadding()
            .onSizeChanged { navAlertSheetPx.intValue = if (landscape) 0 else it.height }
            .then(if (landscape) Modifier.displayCutoutPadding() else Modifier)
            .padding(start = 17.dp, end = 16.dp, top = 9.dp, bottom = 16.dp),
    ) {
        Row {
            HazardBadgeIcon(alert.hazard, 28.dp, fill = RouteSalmon, ink = RouteGlyph)
            Spacer(Modifier.width(19.dp))
            Column(Modifier.weight(1f).padding(top = 2.dp)) {
                Text(stringResource(R.string.hazard_nav_may_affect, alert.title), color = Color.White, fontSize = 18.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium)
                if (alert.detourIsWorse) Text(
                    stringResource(R.string.hazard_route_major_roads), color = Color(0xFF9AA0A6), fontSize = 17.sp, lineHeight = 23.sp,
                    modifier = Modifier.padding(top = 5.dp),
                )
            }
        }
        Row(
            Modifier
                .padding(top = 16.dp)
                .align(AbsoluteAlignment.Right)
                .clip(CircleShape)
                .background(Color(0xFF60C0C7))
                .drawBehind { drawRect(Color(0xFF90D3D8), size = size.copy(width = size.width * clock.floatValue)) }
                .dpadHighlight(CircleShape)
                .clickable { close() }
                .heightIn(min = 56.dp)
                .padding(horizontal = 40.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Sym.Close, contentDescription = null, tint = Color(0xFF062E33), modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.mapscreen_dismiss), color = Color(0xFF062E33), fontSize = 18.sp, fontWeight = FontWeight.Medium)
        }
    } }
}

/** What this drive has shown. File-level: picture-in-picture drops the host from the screen, and a sheet that was dismissed must
 *  not come back with it. */
private object NavNotice {
    var shown by mutableStateOf(false)
}

/** "<warning> may affect your route" at the start of a drive, once per drive: a reroute does not bring it back. */
@Composable
internal fun BoxScope.NavWeatherNotice(route: Route?) {
    LaunchedEffect(route == null) { if (route == null) NavNotice.shown = false }
    if (route == null || app.vela.ui.PipMode.active.value) return
    val alert = rememberRouteAlertTitle(route) ?: return
    if (!NavNotice.shown) NavWeatherSheet(alert) { NavNotice.shown = true }
}
