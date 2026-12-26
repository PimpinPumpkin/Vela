package app.vela.ui.place

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.phototext.PhotoText
import app.vela.core.phototext.isSameLanguageOnly
import app.vela.ui.icons.SymOutlined
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Translate toggle in the viewer's right column: a bare glyph when off, primary fill when on. */
@Composable
internal fun TranslateToggleButton(on: Boolean, onClick: () -> Unit) {
    ViewerColumnButton(SymOutlined.Language, stringResource(R.string.place_photo_translate),
        if (on) MaterialTheme.colorScheme.primary else null, onClick)
}

private val ZOOM_STEPS = floatArrayOf(1f, 1.4f, 2f, 2.8f, 4f)
private val MARK = Color(0xFFFDD663)

/** What a tap on a photo does before the viewer turns the page: true when a translated text was under it. Set by the current page's overlay. */
internal class PhotoTextTap {
    var handler: ((Offset) -> Boolean)? = null
    var cardOpen by mutableStateOf(false) // a tapped text's card stands over the bottom of the screen
}

/**
 * Draws the translated texts over one photo and runs the sweep. The layout is made once per photo, size and zoom step on a background
 * thread ([PhotoMenuPaint]); all animation values are read only in the draw phase, so a frame costs no recomposition. The layer takes
 * the image's own graphicsLayer transform, so it follows pinch zoom and pan exactly and stays sharp.
 */
@Composable
internal fun PhotoTranslateOverlay(
    url: String,
    active: Boolean,
    isCurrent: Boolean,
    scale: () -> Float,
    offset: () -> Offset,
    dismissY: () -> Float,
    imageSize: Size,
    onResult: (PhotoText) -> Unit,
    onNoText: () -> Unit,
    onFailure: () -> Unit,
    onNeedsDownload: () -> Unit,
    /** The photo's text is already in the reader's language; nothing is drawn. */
    onSameLanguage: (PhotoText) -> Unit,
    /** The source language the user picked on the chip (null: the app chooses), and the place's country code. */
    explicitLang: String? = null,
    country: String? = null,
    /** The viewer's tap hook while this page is the one in front; null otherwise. */
    taps: PhotoTextTap? = null,
    /** Gets the rows of the list view once the photo is laid out. */
    onRows: (List<MenuRow>, tooSmall: Boolean) -> Unit = { _, _ -> },
    /** A row's place to show on the photo. */
    mark: MenuRow? = null,
) {
    val context = LocalContext.current
    var result by remember(url) { mutableStateOf<PhotoText?>(null) }
    var bandMode by remember(url) { mutableIntStateOf(0) } // 0 off, 1 first sweep, 2 slow repeat
    val sweep = remember(url) { Animatable(0f) }
    val reveal = remember(url) { Animatable(0f) }
    val fade = remember(url) { Animatable(0f) }
    var view by remember(url) { mutableStateOf(Size.Zero) }
    var paint by remember(url) { mutableStateOf<PhotoMenuPaint?>(null) }
    var card by remember(url) { mutableStateOf<MenuItem?>(null) }
    val spPx = with(LocalDensity.current) { 1.sp.toPx() }
    val reduced = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    // Pinched in, the text is laid out again for the nearest step: larger on screen, and fuller where the short wording had to do.
    val zoom by remember(url) { derivedStateOf { val s = scale(); ZOOM_STEPS.last { it <= maxOf(1f, s * 1.05f) } } }
    var laidZoom by remember(url) { mutableStateOf(1f) }
    LaunchedEffect(result, view, active, zoom) {
        if (!active) return@LaunchedEffect // fading out: what is drawn stays until it is gone
        val text = result?.takeIf { !it.isSameLanguageOnly }
        if (text == null || view.width <= 0f) { paint = null; card = null; return@LaunchedEffect }
        if (zoom != laidZoom) delay(180) // the pinch is still moving
        val t0 = android.os.SystemClock.elapsedRealtime()
        val made = withContext(Dispatchers.Default) {
            val loaded = OfflinePhotoTranslate.loadBitmap(context, url.atWidth(1280)) ?: return@withContext null
            try {
                val fitted = fittedPhotoSize(Size(loaded.first.width.toFloat(), loaded.first.height.toFloat()), view)
                PhotoMenuPaint.make(context, loaded.first, text, fitted.width / loaded.first.width, spPx, zoom)
            } finally { if (loaded.second) runCatching { loaded.first.recycle() } }
        }
        paint = made; laidZoom = zoom; card = null
        if (made != null) onRows(made.plan.rows, made.tooSmall)
        if (made != null) android.util.Log.i(PHOTO_TRANSLATE_TAG, "layout ${made.summary(view, spPx)} ms=${android.os.SystemClock.elapsedRealtime() - t0}")
    }
    LaunchedEffect(active) {
        if (!active && result != null) {
            card = null
            fade.animateTo(0f, tween(PhotoTranslateAnim.OFF_FADE_MS))
            result = null
            paint = null
            reveal.snapTo(0f)
        }
        if (!active && result == null) {
            bandMode = 0
            fade.snapTo(0f)
        }
    }
    var shownLang by remember(url) { mutableStateOf(explicitLang) }
    LaunchedEffect(active, isCurrent, url, explicitLang) {
        try {
            if (!active || !isCurrent) return@LaunchedEffect
        if (shownLang != explicitLang) {
            // The chip picked another language: this photo is translated again with it.
            shownLang = explicitLang
            result = null
            paint = null
            reveal.snapTo(0f)
        }
        if (result != null) {
            fade.snapTo(1f)
            if (reveal.value < 1f) reveal.animateTo(1f, tween(PhotoTranslateAnim.REDUCED_FADE_MS))
            return@LaunchedEffect
        }
        fade.snapTo(1f)
        val target = app.vela.core.phototext.PhotoLanguages.of(Locale.getDefault().toLanguageTag())
        val firstSweep = kotlinx.coroutines.CompletableDeferred<Unit>()
        val bandJob = launch {
            if (reduced) { firstSweep.complete(Unit); return@launch }
            bandMode = 1
            sweep.snapTo(0f)
            sweep.animateTo(1f, tween(PhotoTranslateAnim.SWEEP_MS, easing = LinearEasing))
            firstSweep.complete(Unit)
            bandMode = 2
            while (true) {
                sweep.snapTo(0f)
                sweep.animateTo(1f, tween(PhotoTranslateAnim.REPEAT_MS, easing = LinearEasing))
            }
        }
        when (val outcome = OfflinePhotoTranslate.translate(context, url, target, explicitLang, country)) {
            is PhotoTranslateResult.Success -> {
                // The first sweep always plays fully, even when the reply was already cached.
                firstSweep.await()
                bandJob.cancel()
                result = outcome.text
                onResult(outcome.text)
                if (reduced) {
                    bandMode = 0
                    reveal.animateTo(1f, tween(PhotoTranslateAnim.REDUCED_FADE_MS))
                } else {
                    // Lines reveal along a second band, so the band is drawn from the reveal progress.
                    bandMode = 3
                    reveal.snapTo(0f)
                    reveal.animateTo(1f, tween(PhotoTranslateAnim.REVEAL_MS, easing = LinearEasing))
                    bandMode = 0
                }
            }
            PhotoTranslateResult.NoText -> { bandJob.cancel(); bandMode = 0; onNoText() }
            PhotoTranslateResult.Failure -> { bandJob.cancel(); bandMode = 0; onFailure() }
            PhotoTranslateResult.NeedsDownload -> { bandJob.cancel(); bandMode = 0; onNeedsDownload() }
            is PhotoTranslateResult.SameLanguage -> {
                bandJob.cancel(); bandMode = 0
                result = outcome.text
                reveal.snapTo(1f)
                onSameLanguage(outcome.text)
            }
        }
        } finally {
            bandMode = 0
        }
    }
    // A tap on a translated text opens its card, a tap on anything closes it; the viewer asks here before it turns the page.
    androidx.compose.runtime.DisposableEffect(taps, imageSize) {
        val mine: (Offset) -> Boolean = handler@{ at ->
            if (card != null) { card = null; return@handler true }
            val p = paint ?: return@handler false
            val fitted = fittedPhotoSize(imageSize, view)
            val mid = Offset(view.width / 2f, view.height / 2f)
            val on = (at - mid - offset()) / scale() + Offset(fitted.width / 2f, fitted.height / 2f)
            val k = p.w / fitted.width.coerceAtLeast(1f)
            p.at(on.x * k, on.y * k)?.let { card = it; true } ?: false
        }
        taps?.handler = mine
        onDispose { if (taps?.handler === mine) taps?.handler = null; card = null }
    }
    if (taps != null) androidx.compose.runtime.SideEffect { taps.cardOpen = card != null }
    if (!active && result == null) return
    Box(
        Modifier.fillMaxSize().onSizeChanged { view = Size(it.width.toFloat(), it.height.toFloat()) }.graphicsLayer {
            val s = scale(); val o = offset(); val dy = dismissY()
            scaleX = s; scaleY = s
            translationX = o.x; translationY = o.y + dy
            alpha = (1f - dy / 1000f).coerceIn(0.4f, 1f)
        },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val fitted = fittedPhotoSize(imageSize, size)
            val originX = (size.width - fitted.width) / 2f
            val originY = (size.height - fitted.height) / 2f
            val p = paint
            if (p != null && fitted.width > 0f && fitted.height > 0f) {
                p.draw(drawContext.canvas.nativeCanvas, originX, originY, fitted.width / p.w) { x, y ->
                    lineRevealAlpha(sweepProjection(x, y), reveal.value) * fade.value
                }
            }
            if (mark != null && p != null) {
                val k = fitted.width / p.w; val pad = 6.dp.toPx()
                val m = p.onPhoto(p.plan.items.firstOrNull { it.original == mark.original && it.full == mark.text }?.tap ?: mark.box)
                val at = Offset(originX + m[0] * k - pad, originY + m[1] * k - pad); val area = Size((m[2] - m[0]) * k + 2 * pad, (m[3] - m[1]) * k + 2 * pad)
                val round = androidx.compose.ui.geometry.CornerRadius(8.dp.toPx())
                drawRoundRect(MARK.copy(alpha = 0.18f), at, area, round)
                drawRoundRect(MARK, at, area, round, androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx() / scale()))
            }
            if (bandMode != 0) {
                val repeat = bandMode == 2
                val at = if (bandMode == 3) reveal.value else sweep.value
                drawSweepBand(at, if (repeat) 0.4f else 1f, originX, originY, fitted)
            }
        }
    }
    card?.let { item ->
        // The printed words and the whole translation of the text under the finger.
        Column(
            Modifier.fillMaxSize().padding(start = 16.dp, end = 72.dp, bottom = 112.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.Bottom,
        ) {
            Column(Modifier.background(Color(0xF2202124), RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(item.original, color = Color(0xFFBDC1C6), fontSize = 14.sp, lineHeight = 20.sp)
                Text(item.full, color = Color.White, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/**
 * One band crossing the photo along the top-left to bottom-right axis: a dark halo (darkens bright areas),
 * a white core (lightens dark areas) and a thin bright leading edge, so it reads on dark and bright photos.
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSweepBand(
    progress: Float, strength: Float, originX: Float, originY: Float, fitted: Size,
) {
    val half = PhotoTranslateAnim.VISIBLE_WIDTH / 2f
    val center = -half + progress.coerceIn(0f, 1f) * (1f + PhotoTranslateAnim.VISIBLE_WIDTH)
    val edge = half * 0.18f
    fun band(shade: Boolean): Array<Pair<Float, Color>> {
        val tone = if (shade) Color.Black else Color.White
        val a = (if (shade) PhotoTranslateAnim.BAND_SHADE_ALPHA else PhotoTranslateAnim.VISIBLE_CORE_ALPHA) * strength
        val stops = arrayListOf(
            (center - half) to Color.Transparent,
            (center - half * 0.3f) to tone.copy(alpha = a),
            center to tone.copy(alpha = a),
            (center + half) to Color.Transparent,
        )
        if (!shade) {
            stops += (center + half * 0.3f) to Color.White.copy(alpha = PhotoTranslateAnim.EDGE_ALPHA * strength)
            stops += (center + half * 0.3f + edge) to Color.Transparent
        }
        return stops.map { it.first.coerceIn(0f, 1f) to it.second }.sortedBy { it.first }.distinctBy { it.first }.toTypedArray()
    }
    for (shade in listOf(true, false)) {
        val stops = band(shade)
        if (stops.size < 2) continue
        drawRect(
            brush = Brush.linearGradient(
                colorStops = stops,
                start = Offset(originX, originY),
                end = Offset(originX + fitted.width, originY + fitted.height),
            ),
            topLeft = Offset(originX, originY),
            size = fitted,
        )
    }
}
