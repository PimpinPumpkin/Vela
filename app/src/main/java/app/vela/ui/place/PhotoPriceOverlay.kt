package app.vela.ui.place

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import app.vela.core.currency.PriceFit
import app.vela.core.currency.PriceFitter
import app.vela.core.currency.PricePatch
import app.vela.core.currency.PriceSlot
import app.vela.core.currency.PriceTextMeasure
import app.vela.core.phototext.PhotoLine
import app.vela.core.phototext.PhotoText

/** One converted price over its original: the line it sits on, the original's box on the canvas and the replacement text. */
internal class PricePlace(val line: PhotoLine, val slot: PriceSlot, val text: String, val angle: Float)

/**
 * Where each swapped price of a line sits along it, as a share of the line's length. The reader boxes the line, not the figure, so the share
 * is estimated from the characters: wide scripts (Hangul, Han, kana) count a full em and Latin letters, digits and signs about half
 * of one. A match that is the whole line gives 0..1 exactly.
 */
internal fun priceShares(original: String, swaps: List<Pair<String, String>>): List<Triple<Float, Float, String>> {
    fun w(c: Char) = if (c.code >= 0x1100) 1f else if (c.isWhitespace()) 0.3f else 0.55f
    val total = original.sumOf { w(it).toDouble() }.toFloat()
    if (total <= 0f) return emptyList()
    val out = ArrayList<Triple<Float, Float, String>>()
    var from = 0
    for ((orig, rep) in swaps) {
        val i = original.indexOf(orig, from)
        if (i < 0) continue
        from = i + orig.length
        val a = original.substring(0, i).sumOf { w(it).toDouble() }.toFloat() / total
        val b = original.substring(0, from).sumOf { w(it).toDouble() }.toFloat() / total
        out += Triple(a, b, rep)
    }
    return out
}

/**
 * The converted prices drawn over a photo when Translate is off: each is ONE line (no wrap), centered on the original's box, fitted by
 * [PriceFitter] (drop the approximate sign, then shrink to 70 percent of the text height, then widen the box sideways inside the room the
 * neighbors leave), one size and one baseline for the prices of a text line. Takes the photo's own pinch and pan like the translate layer.
 */
@Composable
internal fun PhotoPriceOverlay(
    text: PhotoText?, patches: Map<Int, PricePatch>?, imageSize: Size,
    scale: () -> Float, offset: () -> Offset, dismissY: () -> Float,
) {
    if (text == null || patches.isNullOrEmpty()) return
    val appear = remember(text, patches) { Animatable(0f) }
    LaunchedEffect(text, patches) { appear.animateTo(1f, tween(PhotoTranslateAnim.REDUCED_FADE_MS)) }
    Box(
        Modifier.fillMaxSize().graphicsLayer {
            val s = scale(); val o = offset(); val dy = dismissY()
            scaleX = s; scaleY = s
            translationX = o.x; translationY = o.y + dy
            alpha = (1f - dy / 1000f).coerceIn(0.4f, 1f)
        },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val fitted = fittedPhotoSize(imageSize, size)
            if (fitted.width <= 0f || fitted.height <= 0f) return@Canvas
            val ox = (size.width - fitted.width) / 2f
            val oy = (size.height - fitted.height) / 2f
            val places = ArrayList<PricePlace>()
            for ((i, patch) in patches) {
                val line = text.lines.getOrNull(i) ?: continue
                val q = clampQuadToPhoto(line.quad) ?: continue
                val rawLw = q.width * fitted.width
                val rawLh = q.height * fitted.height
                // A narrow price ("70元") can read as turned by 90 degrees on a horizontal menu: converted prices are drawn upright.
                val misrotated = kotlin.math.abs(q.angleDegrees) > 45f
                val lw = if (misrotated) maxOf(rawLw, rawLh) else rawLw
                val lh = if (misrotated) minOf(rawLw, rawLh) else rawLh
                val angle = if (misrotated) 0f else q.angleDegrees
                val rad = Math.toRadians(angle.toDouble())
                val shares = priceShares(line.original, patch.swaps)
                for ((a, b, rep) in shares) {
                    val whole = a <= 0.001f && b >= 0.999f
                    val mid = (a + b) / 2f - 0.5f
                    val width = (b - a) * lw + if (whole) 0f else 0.3f * lh // an estimated span gets room for the estimate's error
                    places += PricePlace(
                        line,
                        PriceSlot(
                            ox + q.centerX * fitted.width + (mid * lw * Math.cos(rad)).toFloat(),
                            oy + q.centerY * fitted.height + (mid * lw * Math.sin(rad)).toFloat(), width, lh,
                        ),
                        rep, angle,
                    )
                }
            }
            if (places.isEmpty()) return@Canvas
            val paint = android.graphics.Paint().apply {
                isAntiAlias = true
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            }
            val measure = PriceTextMeasure { s, px -> paint.textSize = px; paint.measureText(s) }
            val minPricePx = 11f * density * fontScale
            val fits: List<PriceFit> = PriceFitter.fitAll(places.map { it.slot }, places.map { it.text }, measure, ox, ox + fitted.width, minPricePx)
            val a = appear.value
            fun argb(c: Long): Int = android.graphics.Color.argb(
                (a * 255).toInt(), ((c shr 16) and 0xFF).toInt(), ((c shr 8) and 0xFF).toInt(), (c and 0xFF).toInt(),
            )
            drawIntoCanvas { canvas ->
                val nc = canvas.nativeCanvas
                for (pass in 0..1) for ((k, p) in places.withIndex()) {
                    val f = fits[k]
                    val fill = p.line.sampledBackgroundArgb ?: p.line.backgroundColorArgb
                    nc.save()
                    nc.clipRect(ox, oy, ox + fitted.width, oy + fitted.height)
                    nc.translate(p.slot.cx, p.slot.cy)
                    nc.rotate(p.angle)
                    paint.textSize = f.sizePx
                    val drawCx = (f.left + f.right) / 2f - p.slot.cx
                    val drawCy = f.cy - p.slot.cy
                    if (pass == 0) {
                        val edge = softEdgePx(p.slot.height)
                        val fm = paint.fontMetrics
                        val padY = maxOf(1.5f, f.sizePx * 0.10f)
                        val rl = (f.left - p.slot.cx) - edge
                        val rr = (f.right - p.slot.cx) + edge
                        val rt = minOf(f.top - p.slot.cy, drawCy + (fm.ascent - fm.descent) / 2f - padY) - edge
                        val rb = maxOf(f.bottom - p.slot.cy, drawCy + (fm.descent - fm.ascent) / 2f + padY) + edge
                        val patch = android.graphics.Paint().apply {
                            isAntiAlias = true
                            maskFilter = android.graphics.BlurMaskFilter(edge, android.graphics.BlurMaskFilter.Blur.NORMAL)
                            color = argb(fill)
                        }
                        nc.drawRoundRect(android.graphics.RectF(rl, rt, rr, rb), 3f, 3f, patch)
                    } else {
                        paint.textAlign = android.graphics.Paint.Align.CENTER
                        paint.color = argb(readableInk(fill, p.line.textColorArgb))
                        val fm = paint.fontMetrics
                        nc.drawText(f.text, drawCx, drawCy - (fm.ascent + fm.descent) / 2f, paint)
                    }
                    nc.restore()
                }
            }
        }
    }
}
