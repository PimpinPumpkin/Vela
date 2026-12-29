package app.vela.ui.nav

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.Route
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined
import app.vela.ui.map.coversMap
import app.vela.ui.place.driveLeadText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A card a drive opens in place of the bottom bar (SPEC 4.4). [shownAtMs] is set when it is first
 *  drawn, so a card hidden by another sheet and drawn again does not count down from the start. */
internal class DriveCard(
    val title: String,
    val standMs: Long,
    /** Optional secondary line in muted ink (e.g. "Estimated arrival at 8:13 PM"). */
    val subtitle: String? = null,
    /** Ends the drive. Null on a card that only informs, whose one button is Dismiss. */
    val onExit: (() -> Unit)? = null,
    /** The route the drive started on, for the card that says why it is the one: its words are its title. */
    val route: Route? = null,
) {
    var shownAtMs = 0L
}

/** The card on screen and the one waiting for it, if any. Written by the nav controller and read by
 *  [NavControls]: a holder and not parameters, because the bar is called from MapScreen, which takes
 *  no more. */
internal object DriveCards {
    val shown = mutableStateOf<DriveCard?>(null)

    /** Comes up after the bar has been back for [CARD_GAP_MS] ([DriveCardGap]). */
    val next = mutableStateOf<DriveCard?>(null)

    fun show(card: DriveCard) { (if (shown.value == null && next.value == null) shown else next).value = card }
    fun dismiss(card: DriveCard) { if (shown.value === card) shown.value = null }
    fun advance() { if (shown.value == null) { shown.value = next.value; next.value = null } }
    fun clear() { shown.value = null; next.value = null }
}

/** Brings the waiting card up; composed while the bar is. */
@Composable
internal fun DriveCardGap() {
    val card = DriveCards.next.value ?: return
    LaunchedEffect(card) { delay(CARD_GAP_MS); DriveCards.advance() }
}

/** How long each card stands; its button fills continuously across [FILL_SHARE] of it. */
internal const val ROUTE_CARD_MS = 7_500L
internal const val CLOSED_CARD_MS = 6_000L
private const val CARD_GAP_MS = 600L
private const val FILL_SHARE = 0.94f
private const val CARD_IN_MS = 100
private const val CARD_OUT_MS = 80

/** How much of the stay button is filled [goneMs] after a card that stands [standMs] appeared. */
internal fun cardFill(goneMs: Long, standMs: Long): Float = (goneMs / (standMs * FILL_SHARE)).coerceIn(0f, 1f)

/** Whether route [index] is the one the picker calls fastest: the first with the least time. */
internal fun startsOnFastest(times: List<Double>, index: Int): Boolean =
    index >= 0 && times.indexOf(times.minOrNull()) == index

@Composable
internal fun DriveCardView(card: DriveCard, modifier: Modifier = Modifier) {
    val look = navBarLook()
    val themed = app.vela.ui.theme.wallpaperColorsInUse()
    val scheme = MaterialTheme.colorScheme
    val filled = if (themed) scheme.primary else if (look.onDark) Color(0xFF89CED9) else Color(0xFF00696F)
    val rest = if (themed) scheme.primary.copy(alpha = 0.6f) else if (look.onDark) Color(0xFF57B8CA) else Color(0xFF007B8B)
    val onStay = if (themed) scheme.onPrimary else if (look.onDark) Color(0xFF012031) else Color.White
    val red = if (look.onDark) Color(0xFFED615A) else Color(0xFFD93025)
    val night = look.onDark && !themed
    val surface = if (night) Color.Black else look.bg
    val text = if (night) Color(0xFFE8E8E8) else look.ink

    val enter = remember(card) { Animatable(if (card.shownAtMs == 0L) 0f else 1f) }
    val fill = remember(card) { mutableFloatStateOf(0f) }
    LaunchedEffect(card) {
        if (card.shownAtMs == 0L) card.shownAtMs = SystemClock.elapsedRealtime()
        launch { enter.animateTo(1f, tween(CARD_IN_MS)) }
        // By the clock, not an animation: with animations switched off the card still stands as long.
        fun gone() = SystemClock.elapsedRealtime() - card.shownAtMs
        while (fill.floatValue < 1f) withFrameMillis { fill.floatValue = cardFill(gone(), card.standMs) }
        delay((card.standMs - gone()).coerceAtLeast(0L))
        enter.animateTo(0f, tween(CARD_OUT_MS, easing = LinearEasing))
        DriveCards.dismiss(card)
    }

    Surface(
        modifier = modifier
            .coversMap() // docs/dpad.md, map keys
            .fillMaxWidth()
            .graphicsLayer { translationY = (1f - enter.value) * size.height },
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        color = surface,
        contentColor = text,
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 7.dp)) {
            Row {
                if (card.onExit == null) {
                    Box(Modifier.size(35.dp).background(Color(0xFF077036), CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.ThumbUp, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                    }
                } else {
                    Icon(SymOutlined.Schedule, contentDescription = null, tint = red, modifier = Modifier.size(35.dp))
                }
                Spacer(Modifier.width(13.dp))
                Column(Modifier.padding(top = 4.dp)) {
                    Text(
                        card.route?.let { driveLeadText(it) } ?: card.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.6.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
                    )
                    if (!card.subtitle.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            card.subtitle,
                            color = if (look.onDark) Color(0xFF9AA0A6) else Color(0xFF5F6368),
                            fontSize = 15.sp,
                            lineHeight = 19.sp,
                        )
                    }
                }
            }
            Spacer(Modifier.height(15.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                // The counting button: Dismiss alone on the right half, or Continue beside Exit.
                val exits = card.onExit
                if (exits == null) Spacer(Modifier.weight(1f))
                CardButton(
                    label = stringResource(if (exits == null) R.string.mapscreen_dismiss else R.string.nav_card_continue),
                    icon = if (exits == null) Sym.Close else ContinueArrow,
                    ink = onStay,
                    onClick = { DriveCards.dismiss(card) },
                    modifier = Modifier.weight(1f),
                    face = Modifier.drawBehind {
                        drawRect(rest)
                        drawRect(filled, size = Size(size.width * fill.floatValue, size.height))
                    },
                )
                if (exits != null) CardButton(
                    label = stringResource(R.string.nav_card_exit),
                    icon = Sym.Close,
                    ink = if (look.onDark) Color(0xFFE93F2B) else Color(0xFFD93025),
                    border = BorderStroke(1.dp, text),
                    onClick = { DriveCards.dismiss(card); exits() },
                    modifier = Modifier.weight(1f),
                )
            }
            val inset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            // A gesture strip is room enough to stand in; a button bar is not, so the margin goes above it.
            Spacer(Modifier.height(if (inset > 24.dp) inset + 16.dp else maxOf(inset, 16.dp)))
        }
    }
}

/** The hollow arrow on Continue: 33 x 41 px with a 5 px line on a 417 dpi screen, as Google's. */
private val ContinueArrow: ImageVector by lazy {
    ImageVector.Builder(name = "ContinueArrow", defaultWidth = 12.66.dp, defaultHeight = 15.73.dp, viewportWidth = 33f, viewportHeight = 41f)
        .addPath(
            pathData = addPathNodes("M16.5 2.5L30.5 38.5L16.5 32.5L2.5 38.5Z"),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 5f,
            strokeLineJoin = StrokeJoin.Round,
        )
        .build()
}

/** One of the card's two pills, Google's size: 56 dp tall, the glyph before the word. */
@Composable
private fun CardButton(
    label: String,
    icon: ImageVector,
    ink: Color,
    onClick: () -> Unit,
    modifier: Modifier,
    face: Modifier = Modifier,
    border: BorderStroke? = null,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(56.dp).dpadHighlight(CircleShape),
        shape = CircleShape,
        color = Color.Transparent,
        contentColor = ink,
        border = border,
    ) {
        Row(face.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            // Every glyph in a 20 dp box, the arrow at its own narrower size: that centers the pair as Google does.
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = ink, modifier = if (icon === ContinueArrow) Modifier else Modifier.size(20.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(label, fontSize = 17.sp, letterSpacing = (-0.2).sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}
