package app.vela.ui.boibo

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.ui.dpadHighlight
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * ボイボナビ opening screen, in the spirit of a car-navigation head unit boot:
 * near-black field, centered logo, a theme-color glow ellipse low on the screen,
 * a Loading line, and the traffic / VOICEVOX-terms warnings along the bottom.
 * Atmosphere only - no Pioneer/carrozzeria logo or artwork is copied.
 *
 * Shown on every cold start in front of the welcome gate (VelaRoot). Tap to skip;
 * otherwise it fades out on its own after the logo settles.
 *
 * [onGreeting] is the hook for the spoken startup line: the voice side has not
 * fixed its mechanism yet, so for now the greeting is display-only and this
 * defaults to a no-op.
 * TODO(voice): 起動セリフ再生をここに接続する (音声担当の仕組み確定後)。
 */
@Composable
fun BoiboOpening(onDone: () -> Unit, onGreeting: () -> Unit = {}) {
    val context = LocalContext.current
    BoiboPrefs.ensureInit(context)
    val themeColor = if (BoiboPrefs.themeLink.value) BoiboCharacters.nurseRobo.color else Color(0xFF149387)

    val scope = rememberCoroutineScope()
    var finishing by remember { mutableStateOf(false) }
    val fadeOut = remember { Animatable(1f) }
    fun finish() {
        if (finishing) return
        finishing = true
        scope.launch {
            fadeOut.animateTo(0f, tween(280, easing = FastOutSlowInEasing))
            onDone()
        }
    }

    // Entrance choreography: glow breathes in, logo rises + settles, greeting and
    // warnings fade up in sequence, then the screen hands over.
    val logoIn = remember { Animatable(0f) }
    val greetingIn = remember { Animatable(0f) }
    val warningsIn = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        onGreeting()
        logoIn.animateTo(1f, tween(900, easing = FastOutSlowInEasing))
        greetingIn.animateTo(1f, tween(600, easing = FastOutSlowInEasing))
        warningsIn.animateTo(1f, tween(500, easing = FastOutSlowInEasing))
        delay(1400)
        finish()
    }

    val infinite = rememberInfiniteTransition(label = "boibo-op")
    // The low glow slowly breathes, head-unit style.
    val glowPulse by infinite.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "glow",
    )
    // Loading sweep: a bright segment travelling along a hairline.
    val sweep by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
        label = "sweep",
    )
    // Loading dots.
    val dotPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart),
        label = "dots",
    )

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF04070A))
            .alpha(fadeOut.value)
            .dpadHighlight(RectangleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { finish() },
    ) {
        // Bottom glow ellipse in the character theme color (青緑グロー相当をキャラ色で再構成).
        Canvas(Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height * 1.02f
            val rx = size.width * 0.95f
            val ry = size.height * 0.34f * (0.9f + 0.1f * glowPulse)
            drawOval(
                brush = Brush.radialGradient(
                    colors = listOf(
                        themeColor.copy(alpha = 0.55f * glowPulse),
                        themeColor.copy(alpha = 0.18f * glowPulse),
                        Color.Transparent,
                    ),
                    center = Offset(cx, cy),
                    radius = rx,
                ),
                topLeft = Offset(cx - rx, cy - ry),
                size = androidx.compose.ui.geometry.Size(rx * 2f, ry * 2f),
            )
            // A faint horizon hairline where the glow meets the dark.
            drawLine(
                color = themeColor.copy(alpha = 0.35f * glowPulse),
                start = Offset(size.width * 0.08f, size.height * 0.86f),
                end = Offset(size.width * 0.92f, size.height * 0.86f),
                strokeWidth = 1.5f,
            )
        }

        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))
            BoiboNavigatorIcon(
                size = 72.dp,
                color = themeColor,
                modifier = Modifier
                    .alpha(logoIn.value)
                    .graphicsLayer {
                        val s = 0.8f + 0.2f * logoIn.value
                        scaleX = s
                        scaleY = s
                        translationY = (1f - logoIn.value) * 24f
                    },
            )
            Spacer(Modifier.height(20.dp))
            Text(
                "ボイボナビ！",
                color = Color.White,
                fontSize = 44.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .alpha(logoIn.value)
                    .graphicsLayer {
                        val s = 0.92f + 0.08f * logoIn.value
                        scaleX = s
                        scaleY = s
                        translationY = (1f - logoIn.value) * 36f
                    },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "VOICEVOX ナビゲーション",
                color = themeColor.copy(alpha = 0.95f),
                fontSize = 14.sp,
                letterSpacing = 4.sp,
                modifier = Modifier.alpha(logoIn.value),
            )
            Spacer(Modifier.height(28.dp))
            // Startup greeting, display-only for now (see onGreeting hook above).
            Text(
                boiboGreetingText(),
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 15.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.alpha(greetingIn.value),
            )
            Spacer(Modifier.weight(1.2f))

            // Loading: label with animated dots over a sweeping hairline.
            val dots = ".".repeat(1 + dotPhase.toInt().coerceIn(0, 2))
            Text(
                "Loading$dots",
                color = Color.White.copy(alpha = 0.75f),
                fontSize = 13.sp,
                letterSpacing = 2.sp,
                modifier = Modifier.alpha(warningsIn.value),
            )
            Spacer(Modifier.height(10.dp))
            Canvas(
                Modifier
                    .fillMaxWidth(0.62f)
                    .height(2.dp)
                    .alpha(warningsIn.value),
            ) {
                drawLine(
                    color = Color.White.copy(alpha = 0.15f),
                    start = Offset(0f, size.height / 2f),
                    end = Offset(size.width, size.height / 2f),
                    strokeWidth = size.height,
                )
                val seg = size.width * 0.32f
                val x = -seg + sweep * (size.width + seg)
                drawLine(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, themeColor, Color.Transparent),
                        startX = x,
                        endX = x + seg,
                    ),
                    start = Offset(x, size.height / 2f),
                    end = Offset(x + seg, size.height / 2f),
                    strokeWidth = size.height,
                )
            }
            Spacer(Modifier.height(26.dp))
            Column(
                Modifier.alpha(warningsIn.value),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "実際の交通規則に従って運転してください",
                    color = Color(0xFFFFC46B),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "このアプリはVOICEVOXの利用規約に基づいて作成されています",
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    BoiboCharacters.nurseRobo.credit,
                    color = Color.White.copy(alpha = 0.45f),
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

/** Time-of-day startup greeting in the navigator's voice (display text; the
 *  spoken version hooks in through [BoiboOpening]'s onGreeting). */
fun boiboGreetingText(hour: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)): String = when (hour) {
    in 5..10 -> "おはようございます。ナースロボ_タイプＴです。\n今日の体調はいかがですか。無理のない運転でいきましょう"
    in 11..16 -> "こんにちは。ナースロボ_タイプＴです。\n水分補給はできていますか。安全運転でいきましょう"
    in 17..21 -> "こんばんは。ナースロボ_タイプＴです。\nお疲れさまです。ゆっくり帰りましょうね"
    else -> "夜遅くまでお疲れさまです。ナースロボ_タイプＴです。\n眠くなったら、無理せず休憩してくださいね"
}
