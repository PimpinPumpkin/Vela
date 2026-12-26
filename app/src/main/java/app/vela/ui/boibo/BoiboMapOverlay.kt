package app.vela.ui.boibo

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.ui.dpadHighlight
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * ボイボナビ map overlay, car-navigation flavored but kept out of the map's way:
 *  - navigator badge, always present, tap opens Settings > Voice
 *  - left-edge 広域/詳細 scale rail with the current scale distance
 *  - clock pill
 *  - slim warning banner along the bottom: shown only for the first few
 *    seconds after the map appears (like a car navi's startup caution), then
 *    fades out for good - it must not sit over navigation
 *
 * Portrait folds these into the left/bottom edges clear of the search bar,
 * chips, layers/compass corner and the locate FAB; landscape leans toward the
 * head-unit layout (scale rail left, clock top-right, badge bottom-right).
 *
 * Composed inside MapScreen's root Box, so Settings (an opaque overlay above
 * the map in VelaRoot) never shows it; the caller additionally gates it off
 * Street View / pick-on-map.
 */
@Composable
fun BoxScope.BoiboMapOverlay(
    metersPerPixel: Double,
    landscape: Boolean,
    bannerVisible: Boolean,
    bannerLift: Dp,
    bottomLift: Dp,
    onOpenVoiceSettings: () -> Unit,
) {
    val context = LocalContext.current
    BoiboPrefs.ensureInit(context)
    val themeColor = if (BoiboPrefs.themeLink.value) BoiboCharacters.nurseRobo.color
        else MaterialTheme.colorScheme.primary

    // Left-edge scale rail (広域 top / 詳細 bottom), vertically centered.
    ScaleRail(
        metersPerPixel = metersPerPixel,
        themeColor = themeColor,
        modifier = Modifier
            .align(Alignment.CenterStart)
            .padding(start = 4.dp),
    )

    if (landscape) {
        // Head-unit layout: clock top-right, badge bottom-right above the locate FAB.
        ClockPill(
            Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 10.dp, end = 12.dp),
        )
        NavigatorBadge(
            themeColor = themeColor,
            onClick = onOpenVoiceSettings,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 16.dp, bottom = 92.dp + bottomLift),
        )
    } else {
        // Portrait: clock + badge stacked bottom-left, above the scale bar /
        // attribution corner and clear of the locate FAB on the right.
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .navigationBarsPadding()
                .padding(start = 12.dp, bottom = 64.dp + bottomLift),
            horizontalAlignment = Alignment.Start,
        ) {
            ClockPill(Modifier)
            Spacer(Modifier.height(8.dp))
            NavigatorBadge(themeColor = themeColor, onClick = onOpenVoiceSettings, modifier = Modifier)
        }
    }

    // Startup caution only: fade out a few seconds after the map first
    // appears and never come back during this session.
    var bannerAlive by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(5_000L)
        bannerAlive = false
    }
    AnimatedVisibility(
        visible = bannerVisible && bannerAlive,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(bottom = bannerLift, start = 72.dp, end = 72.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(percent = 50),
            color = Color(0xCC10151A),
        ) {
            Text(
                "実際の交通規則に従って運転してください",
                color = Color(0xFFFFC46B),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
            )
        }
    }
}

@Composable
private fun NavigatorBadge(themeColor: Color, onClick: () -> Unit, modifier: Modifier) {
    Box(
        modifier
            .size(52.dp)
            .shadow(8.dp, CircleShape)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface)
            .dpadHighlight(CircleShape)
            .clickable(onClick = onClick)
            .padding(3.dp),
        contentAlignment = Alignment.Center,
    ) {
        BoiboNavigatorIcon(size = 46.dp, color = themeColor)
    }
}

@Composable
private fun ClockPill(modifier: Modifier) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(10_000L)
        }
    }
    val text = remember(now) { SimpleDateFormat("H:mm", Locale.JAPAN).format(Date(now)) }
    Surface(
        shape = RoundedCornerShape(percent = 50),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
        shadowElevation = 4.dp,
        modifier = modifier,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
        )
    }
}

/** Vertical scale rail: 広域 at the top, 詳細 at the bottom, ticks between, and
 *  the current round scale distance (from the live meters-per-pixel) in a pill
 *  at the middle. Display only - pinch/buttons still own zooming. */
@Composable
private fun ScaleRail(metersPerPixel: Double, themeColor: Color, modifier: Modifier) {
    val label = remember(metersPerPixel) { scaleLabel(metersPerPixel) }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
        shadowElevation = 4.dp,
        modifier = modifier,
    ) {
        Column(
            Modifier.padding(horizontal = 5.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("広域", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            Box(Modifier.height(96.dp).width(18.dp), contentAlignment = Alignment.Center) {
                val ink = MaterialTheme.colorScheme.onSurfaceVariant
                Canvas(Modifier.fillMaxHeight().width(18.dp)) {
                    val cx = size.width / 2f
                    drawLine(ink, Offset(cx, 0f), Offset(cx, size.height), strokeWidth = 2f)
                    // Ticks: long at the ends, short between.
                    val ticks = 5
                    for (i in 0 until ticks) {
                        val y = size.height * i / (ticks - 1)
                        val half = if (i == 0 || i == ticks - 1) size.width * 0.42f else size.width * 0.26f
                        drawLine(ink, Offset(cx - half, y), Offset(cx + half, y), strokeWidth = 2f)
                    }
                    // Current-position marker in the theme color, mid-rail.
                    drawCircle(themeColor, radius = 5f, center = Offset(cx, size.height / 2f))
                    drawCircle(Color.White, radius = 5f, center = Offset(cx, size.height / 2f), style = androidx.compose.ui.graphics.drawscope.Stroke(1.5f))
                }
            }
            Spacer(Modifier.height(4.dp))
            Text("詳細", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (label != null) {
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .background(themeColor.copy(alpha = 0.16f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(label, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

/** Round scale distance for ~80dp of map, metric (the ScaleBar ladder). */
private fun scaleLabel(metersPerPixel: Double): String? {
    if (metersPerPixel <= 0.0 || metersPerPixel.isNaN() || metersPerPixel.isInfinite()) return null
    val maxMeters = metersPerPixel * 80.0
    val ladder = doubleArrayOf(
        5.0, 10.0, 20.0, 50.0, 100.0, 200.0, 500.0,
        1000.0, 2000.0, 5000.0, 10_000.0, 20_000.0, 50_000.0, 100_000.0, 200_000.0, 500_000.0,
    )
    var pick = ladder[0]
    for (s in ladder) if (s <= maxMeters) pick = s
    return if (pick < 1000.0) "${pick.toInt()} m" else "${(pick / 1000).toInt()} km"
}
