package app.vela.ui.place

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.pointerInput
import app.vela.R
import app.vela.core.phototext.PhotoText
import app.vela.core.phototext.PhotoTextAlignment
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.SymOutlined
import kotlin.math.abs
import java.util.Locale
import kotlinx.coroutines.launch

private val TOGGLE_OFF_SCRIM = Color.Black.copy(alpha = 0.58f)
private val TOGGLE_RIM = Color.White.copy(alpha = 0.26f)

/** The Translate toggle in the viewer's right column: 40 dp dark scrim disc when off (legible on white menus), primary fill when on. */
@Composable
internal fun TranslateToggleButton(on: Boolean, onClick: () -> Unit) {
    val description = stringResource(R.string.place_photo_translate)
    val bg = if (on) MaterialTheme.colorScheme.primary else TOGGLE_OFF_SCRIM
    Box(
        Modifier
            .size(48.dp)
            .semantics { contentDescription = description }
            .dpadHighlight(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(bg).border(1.dp, TOGGLE_RIM, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(SymOutlined.Language, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
    }
}

/** The Convert prices toggle beside Translate: same 48 dp target, 40 dp dark scrim disc when off, primary fill when on. */
@Composable
internal fun CurrencyToggleButton(on: Boolean, onClick: () -> Unit) {
    val description = stringResource(R.string.place_photo_currency)
    val bg = if (on) MaterialTheme.colorScheme.primary else TOGGLE_OFF_SCRIM
    Box(
        Modifier
            .size(48.dp)
            .semantics { contentDescription = description }
            .dpadHighlight(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(bg).border(1.dp, TOGGLE_RIM, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(SymOutlined.LocalAtm, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
    }
}

/**
 * Draws the English lines over one photo and runs the sweep. All animation values are read only in
 * the draw phase, so a frame costs no recomposition. The layer takes the image's own graphicsLayer
 * transform, so it follows pinch zoom and pan exactly.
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
    /** False: the photo is only read, for its prices, and no translation is drawn. */
    translateIt: Boolean = true,
    /** The converted prices by line, drawn inside the translation. */
    prices: Map<Int, app.vela.core.currency.PricePatch>? = null,
) {
    val context = LocalContext.current
    var result by remember(url) { mutableStateOf<PhotoText?>(null) }
    var readOnly by remember(url) { mutableStateOf(false) } // the result was only read, not translated
    val shown = remember(result, translateIt, prices) { if (translateIt) composePricedText(result, true, prices) else null }
    var bandMode by remember(url) { mutableIntStateOf(0) } // 0 off, 1 first sweep, 2 slow repeat
    val sweep = remember(url) { Animatable(0f) }
    val reveal = remember(url) { Animatable(0f) }
    val fade = remember(url) { Animatable(0f) }
    // Lines drawn as an ellipsis: their box (l, t, r, b in canvas pixels) and the full translation a tap shows.
    val ellipsized = remember(url) { ArrayList<Pair<FloatArray, String>>() }
    val reduced = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    LaunchedEffect(active) {
        if (!active && result != null) {
            fade.animateTo(0f, tween(PhotoTranslateAnim.OFF_FADE_MS))
            result = null
            reveal.snapTo(0f)
        }
        if (!active && result == null) {
            bandMode = 0
            fade.snapTo(0f)
        }
    }
    var shownLang by remember(url) { mutableStateOf(explicitLang) }
    LaunchedEffect(active, isCurrent, url, explicitLang, translateIt) {
        try {
            if (!active || !isCurrent) return@LaunchedEffect
        if (shownLang != explicitLang || translateIt && readOnly) {
            // The chip picked another language, or the photo was only read so far: it is translated now.
            shownLang = explicitLang
            result = null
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
        when (val outcome = OfflinePhotoTranslate.translate(context, url, target, explicitLang, country, readOnly = !translateIt).also { readOnly = !translateIt }) {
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
    if (!active && result == null) return
    Box(
        Modifier.fillMaxSize().graphicsLayer {
            val s = scale(); val o = offset(); val dy = dismissY()
            scaleX = s; scaleY = s
            translationX = o.x; translationY = o.y + dy
            alpha = (1f - dy / 1000f).coerceIn(0.4f, 1f)
        }.pointerInput(url) {
            // A tap on an ellipsized line shows its full translation; any other touch passes through to the viewer.
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val hit = ellipsized.firstOrNull { (b, _) -> down.position.x in b[0]..b[2] && down.position.y in b[1]..b[3] } ?: return@awaitEachGesture
                down.consume()
                val up = waitForUpOrCancellation()
                if (up != null) { up.consume(); android.widget.Toast.makeText(context, hit.second, android.widget.Toast.LENGTH_LONG).show() }
            }
        },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val text = shown
            val fitted = fittedPhotoSize(imageSize, size)
            val originX = (size.width - fitted.width) / 2f
            val originY = (size.height - fitted.height) / 2f
            if (text != null && fitted.width > 0f && fitted.height > 0f) {
                val paint = android.graphics.Paint().apply {
                    isAntiAlias = true
                    typeface = android.graphics.Typeface.DEFAULT
                }
                // One size, weight and spacing per block (see PhotoTranslateLayout); vertical blocks keep their own fit.
                // Boxes are clamped inside the photo and stray bracket fragments are stripped before anything is sized.
                // A line whose own text is blank still belongs to its paragraph: the translation often puts the whole wrapped
                // sentence on the first line, and the block flow lays it back over every original line.
                val translatedParagraphs = text.lines.filter { it.paragraph >= 0 && cleanTranslatedLine(it.translated).isNotEmpty() }
                    .map { it.paragraph }.toSet()
                val shown = text.lines.map { line ->
                    val q = clampQuadToPhoto(line.quad)
                    val cleaned = cleanTranslatedLine(line.translated)
                    if (q == null || (cleaned.isEmpty() && line.paragraph !in translatedParagraphs)) null
                    else ShownLine(line, q, cleaned, isVerticalBlock(q.width * fitted.width, q.height * fitted.height, q.angleDegrees))
                }
                val horizontal = shown.indices.filter { shown[it]?.vertical == false }
                fun alignOf(sl: ShownLine) = when (sl.line.alignment) {
                    PhotoTextAlignment.RIGHT -> 1
                    PhotoTextAlignment.CENTER -> 0
                    else -> -1
                }
                val styled: StyledMeasure = { str, px, bold, track ->
                    paint.typeface = if (bold) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
                    paint.letterSpacing = track
                    paint.textSize = px
                    paint.measureText(str)
                }
                val minTextPx = app.vela.core.phototext.PhotoOverlayFit.MIN_SP * density * fontScale
                val laidSet = horizontal.toSet()
                val obstacles = text.lines.indices.filter { it !in laidSet && text.lines[it].original.any { c -> c.isLetterOrDigit() } }.mapNotNull { i ->
                    clampQuadToPhoto(text.lines[i].quad)?.let { q ->
                        val bw = q.width * fitted.width; val bh = q.height * fitted.height
                        val cx0 = originX + q.centerX * fitted.width; val cy0 = originY + q.centerY * fitted.height
                        floatArrayOf(cx0 - bw / 2f, cy0 - bh / 2f, cx0 + bw / 2f, cy0 + bh / 2f)
                    }
                }
                val laid = layoutBlocks(
                    horizontal.map { i ->
                        val sl = shown[i]!!; val q = sl.quad
                        BlockLine(
                            i, sl.line.paragraph, originX + q.centerX * fitted.width, originY + q.centerY * fitted.height,
                            q.width * fitted.width, q.height * fitted.height, alignOf(sl), sl.line.original, sl.text, sl.line.inkRunPx, sl.line.letterGap,
                        )
                    },
                    styled, originX, originX + fitted.width, true, minTextPx, obstacles,
                )
                val measure = { str: String, px: Float -> paint.typeface = android.graphics.Typeface.DEFAULT; paint.letterSpacing = 0f; paint.textSize = px; paint.measureText(str) }
                val lineHeightOf = { px: Float -> paint.textSize = px; val m = paint.fontMetrics; m.descent - m.ascent }
                val plans = ArrayList<LinePlan>()
                val items = ArrayList<PlaceItem>()
                val fixed = HashMap<Int, LineFit?>()
                for ((lineIndex, sl) in shown.withIndex()) {
                    if (sl == null) continue
                    val q = sl.quad
                    val style = laid[lineIndex]
                    if (!sl.vertical && style == null) continue // the block's translation cannot fit: every line of it stays as photographed
                    var cx = style?.cx ?: (originX + q.centerX * fitted.width)
                    val cy = originY + q.centerY * fitted.height
                    val w = style?.w ?: (q.width * fitted.width)
                    val h = q.height * fitted.height
                    if (w <= 1f || h <= 1f) continue
                    val fit = if (style != null) {
                        LineFit(style.text.split(NL), style.sizePx)
                    } else {
                        // Vertical writing: horizontal translation inside the block's own width, wrapped inside its height; skipped when it cannot fit.
                        fitVerticalBlockText(sl.text, w, w, measure, h, lineHeightOf)
                    }
                    if (fit == null) continue // cannot fit: the photo's own text stays, no fill
                    if (sl.vertical) {
                        paint.textSize = fit.sizePx
                        val half = fit.parts.maxOf { paint.measureText(it) } / 2f
                        if (half * 2f < fitted.width) cx = cx.coerceIn(originX + half, originX + fitted.width - half)
                    }
                    val align = if (sl.vertical) 0 else when (sl.line.alignment) {
                        PhotoTextAlignment.RIGHT -> 1
                        PhotoTextAlignment.CENTER -> 0
                        else -> -1
                    }
                    plans += LinePlan(lineIndex, sl, cx, cy, w, h, style)
                    // Block lines share one size by construction and never go through the per-line collision shrink.
                    if (style == null) items += PlaceItem(lineIndex, fit, cx, cy, w, h, q.angleDegrees, align, sl.vertical, w * h)
                    else fixed[lineIndex] = fit
                }
                // No vertical text draws over another box: shrink first, then drop the smaller one (its original stays visible).
                val placed = resolveCollisions(items, measure, lineHeightOf) + fixed
                ellipsized.clear()
                for (pl in plans) if (placed[pl.index] != null && pl.style?.fullText != null)
                    ellipsized += floatArrayOf(pl.cx - pl.w / 2f, pl.cy - pl.h / 2f, pl.cx + pl.w / 2f + pl.style.growW, pl.cy + pl.h / 2f) to pl.style.fullText
                fun argbWithAlpha(argb: Long, alpha: Float): Int = android.graphics.Color.argb(
                    (alpha * 255).toInt(),
                    ((argb shr 16) and 0xFF).toInt(),
                    ((argb shr 8) and 0xFF).toInt(),
                    (argb and 0xFF).toInt(),
                )
                // Same-colored neighbors stretch their fills toward each other so no stripe shows between lines.
                val bridges = fillBridges(plans.mapNotNull { pl ->
                    if (placed[pl.index] == null) null
                    else FillLine(pl.index, pl.cx, pl.cy, pl.w, pl.h, pl.sl.quad.angleDegrees, pl.sl.line.sampledBackgroundArgb, pl.sl.vertical)
                })
                // Boxes of lines that stay as photographed (skipped as bilingual, or not drawn): no fill may reach them.
                val patched = plans.filter { placed[it.index] != null }.map { it.index }.toSet()
                val keepIdx = text.lines.indices.filter { it !in patched && text.lines[it].original.any { c -> c.isLetter() } }
                val keepBoxes = keepIdx.map { i ->
                    val q = clampQuadToPhoto(text.lines[i].quad)
                    if (q == null) floatArrayOf(0f, 0f, 0f, 0f) else {
                        val ang = Math.toRadians(q.angleDegrees.toDouble())
                        val bw = (q.width * fitted.width * abs(Math.cos(ang)) + q.height * fitted.height * abs(Math.sin(ang))).toFloat()
                        val bh = (q.width * fitted.width * abs(Math.sin(ang)) + q.height * fitted.height * abs(Math.cos(ang))).toFloat()
                        val cx0 = originX + q.centerX * fitted.width; val cy0 = originY + q.centerY * fitted.height
                        floatArrayOf(cx0 - bw / 2f, cy0 - bh / 2f, cx0 + bw / 2f, cy0 + bh / 2f)
                    }
                }
                // Pass 0 hides every original under its fill; pass 1 prints the translations, so no fill covers another line's text.
                for (pass in 0..1) for (plan in plans) {
                    val fit = placed[plan.index] ?: continue
                    val sl = plan.sl
                    val line = sl.line
                    val q = sl.quad
                    val lineAlpha = lineRevealAlpha(sweepProjection(q.centerX, q.centerY), reveal.value) * fade.value
                    if (lineAlpha <= 0f) continue
                    val w = plan.w
                    val h = plan.h
                    with(drawContext.canvas.nativeCanvas) {
                        save()
                        clipRect(originX, originY, originX + fitted.width, originY + fitted.height) // a fill never leaves the photo
                        // Text sits on the block's own line grid (original pitch); the fill stays on the original box.
                        val textDy = if (pass == 1 && plan.style != null && abs(q.angleDegrees) < 2f) plan.style.textCy - plan.style.cy else 0f
                        translate(plan.cx, plan.cy + textDy)
                        rotate(if (sl.vertical) 0f else q.angleDegrees)
                        val fill = line.sampledBackgroundArgb
                        val fillEnd = line.sampledGradientEndArgb
                        paint.typeface = if (plan.style?.bold == true) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
                        paint.letterSpacing = plan.style?.trackingEm ?: 0f
                        paint.textSize = fit.sizePx
                        paint.textAlign = if (sl.vertical) android.graphics.Paint.Align.CENTER else when (line.alignment) {
                            PhotoTextAlignment.RIGHT -> android.graphics.Paint.Align.RIGHT
                            PhotoTextAlignment.CENTER -> android.graphics.Paint.Align.CENTER
                            else -> android.graphics.Paint.Align.LEFT
                        }
                        val tx = if (sl.vertical) 0f else when (line.alignment) {
                            PhotoTextAlignment.RIGHT -> w / 2f
                            PhotoTextAlignment.CENTER -> 0f
                            else -> -w / 2f
                        }
                        val fm = paint.fontMetrics
                        val lh = fm.descent - fm.ascent
                        if (pass == 0) {
                            // Measure exact rendered text bounds (including horizontal extension, growW, wrapped lines, and textDy)
                            // so the background fill/scrim ALWAYS encloses every translated character cleanly.
                            val rowDy = if (plan.style != null && abs(q.angleDegrees) < 2f) plan.style.textCy - plan.style.cy else 0f
                            val nonBlankParts = fit.parts.any { it.isNotBlank() }
                            val maxTextW = if (nonBlankParts) fit.parts.maxOf { paint.measureText(it) } else 0f
                            val textL = when (paint.textAlign) {
                                android.graphics.Paint.Align.RIGHT -> tx - maxTextW
                                android.graphics.Paint.Align.CENTER -> tx - maxTextW / 2f
                                else -> tx
                            }
                            val textR = textL + maxTextW
                            val baseFirst = (if (plan.style != null) 0f else -(fit.parts.size - 1) / 2f) * lh - (fm.ascent + fm.descent) / 2f + rowDy
                            val baseLast = (if (plan.style != null) (fit.parts.size - 1).toFloat() else (fit.parts.size - 1) / 2f) * lh - (fm.ascent + fm.descent) / 2f + rowDy
                            val textT = baseFirst + fm.ascent
                            val textB = baseLast + fm.descent
                            val tPadX = maxOf(2f, fit.sizePx * 0.16f)
                            val tPadY = maxOf(1.5f, fit.sizePx * 0.12f)
                            if (fill != null) {
                                // Union of the ORIGINAL OCR box (erasing every foreign glyph) and the rendered translated text box
                                // (so extended/wrapped English text never bleeds raw outside its fill patch).
                                val edge = softEdgePx(h)
                                val g = fillGrowPx(w, h)
                                val br = bridges[plan.index] ?: FloatArray(4)
                                val fh = (plan.style?.fillH ?: h) * 1.1f
                                val open = if (sl.vertical) 0f else h * 0.35f
                                val padL = if (sl.vertical) 0f else if (line.alignment == PhotoTextAlignment.LEFT) h * 0.1f else h * 0.25f
                                val padR = if (line.alignment == PhotoTextAlignment.RIGHT) padL.coerceAtMost(h * 0.1f) else open
                                var rl = -w / 2f - g - br[2] - edge - padL
                                var rt = -fh / 2f - g - br[0] - edge
                                var rr = w / 2f + g + br[3] + edge + padR
                                var rb = fh / 2f + g + br[1] + edge
                                if (nonBlankParts) {
                                    rl = minOf(rl, textL - tPadX - edge)
                                    rr = maxOf(rr, textR + tPadX + edge)
                                    rt = minOf(rt, textT - tPadY - edge)
                                    rb = maxOf(rb, textB + tPadY + edge)
                                }
                                if (!sl.vertical && abs(q.angleDegrees) < 2f) {
                                    val local = keepBoxes.map { floatArrayOf(it[0] - plan.cx, it[1] - plan.cy, it[2] - plan.cx, it[3] - plan.cy) }
                                    // Cut back to the line's own neighborhood: never over a line that stays as photographed.
                                    val t = trimFillRect(floatArrayOf(rl, rt, rr, rb), floatArrayOf(-w / 2f, -h / 2f, w / 2f, h / 2f), local)
                                    rl = t[0]; rt = t[1]; rr = t[2]; rb = t[3]
                                }
                                val rect = android.graphics.RectF(rl, rt, rr, rb)
                                val patchPaint = android.graphics.Paint().apply {
                                    isAntiAlias = true
                                    maskFilter = android.graphics.BlurMaskFilter(edge, android.graphics.BlurMaskFilter.Blur.NORMAL)
                                    color = argbWithAlpha(fill, lineAlpha)
                                    if (fillEnd != null) {
                                        shader = android.graphics.LinearGradient(
                                            rl, 0f, rr, 0f, argbWithAlpha(fill, lineAlpha), argbWithAlpha(fillEnd, lineAlpha),
                                            android.graphics.Shader.TileMode.CLAMP,
                                        )
                                    }
                                }
                                drawRoundRect(rect, 3f, 3f, patchPaint)
                            } else if (nonBlankParts) {
                                // No background color could be decided: a clean dark scrim aligned tightly around all drawn lines.
                                val pad = maxOf(3f, fit.sizePx * 0.16f)
                                val scrim = android.graphics.Paint().apply { isAntiAlias = true; color = argbWithAlpha(0xFF000000L, lineAlpha * 0.54f) }
                                drawRoundRect(android.graphics.RectF(textL - pad, textT - pad * 0.7f, textR + pad, textB + pad * 0.7f), pad, pad, scrim)
                            }
                        } else {
                            // Ink is chosen against the fill; on the scrim it must read on dark, and a vertical block spills past its column, so those are outlined.
                            val outlined = fill == null
                            val fgArgb = readableInk(fill ?: 0xFF303030L, line.textColorArgb)
                            for ((pi, part) in fit.parts.withIndex()) {
                                // A wrapped block line starts on its own line and continues below it; vertical text stays centered.
                                val baseline = (if (plan.style != null) pi.toFloat() else pi - (fit.parts.size - 1) / 2f) * lh - (fm.ascent + fm.descent) / 2f
                                if (outlined) {
                                    paint.style = android.graphics.Paint.Style.STROKE
                                    paint.strokeWidth = fit.sizePx * 0.14f
                                    paint.strokeJoin = android.graphics.Paint.Join.ROUND
                                    paint.color = argbWithAlpha(outlineColorFor(fgArgb), lineAlpha)
                                    drawText(part, tx, baseline, paint)
                                    paint.style = android.graphics.Paint.Style.FILL
                                }
                                paint.color = argbWithAlpha(fgArgb, lineAlpha)
                                drawText(part, tx, baseline, paint)
                            }
                        }
                        restore()
                    }
                }
            }
            if (bandMode != 0) {
                val repeat = bandMode == 2
                val p = if (bandMode == 3) reveal.value else sweep.value
                drawSweepBand(p, if (repeat) 0.4f else 1f, originX, originY, fitted)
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

/** One line ready to draw: its clamped box, cleaned text and whether it is a vertical block. */
private class LinePlan(val index: Int, val sl: ShownLine, val cx: Float, val cy: Float, val w: Float, val h: Float, val style: LaidLine?)

private class ShownLine(
    val line: app.vela.core.phototext.PhotoLine,
    val quad: app.vela.core.phototext.PhotoQuad,
    val text: String,
    val vertical: Boolean,
)
