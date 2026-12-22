package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import org.maplibre.android.maps.Style

/**
 * The marks of the stations, piers, terminals and car parks off Google's tiles ([GooglePlaceLayers]): a small rounded square with a sign, drawn here after the
 * look of Google's map. Two operators have their own mark there and here, drawn from plain shapes: Amtrak and the London Underground.
 */
internal object StationBadges {
    const val LOT = "vela-gstop-lot"
    private const val TERMINAL_SIGN = 55
    /** Look of `GPlaces` to its sign: a letter of the icon font, or a drawing of [PoiGlyphs]. */
    private val SIGNS = mapOf("tram" to 0xe571, "subway" to 0xe56f, "train" to 0xe570, "ferry" to 50, "monorail" to 51, "funicular" to 52, "gondola" to 53, "metro" to 54, "terminal" to TERMINAL_SIGN)

    fun has(look: String): Boolean = look in SIGNS || look == "mark-amtrak" || look == "mark-underground"
    fun image(look: String): String = "vela-gstop-$look"

    /** Every image at [density]; [night]: a dark map without a satellite picture. */
    fun addTo(style: Style, tf: Typeface, density: Float, densityDpi: Int, night: Boolean) {
        fun put(id: String, size: Int, paint: Canvas.() -> Unit) {
            if (style.getImage(id) != null) return
            val unit = density / 1.74f // as [PlacePins]
            val px = Math.round(size * unit).coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            bmp.density = densityDpi
            val canvas = Canvas(bmp)
            canvas.scale(unit, unit)
            canvas.paint()
            style.addImage(id, bmp)
        }
        for ((look, sign) in SIGNS) put(image(look), if (sign == TERMINAL_SIGN) 48 else 32) { badge(this, tf, sign, night, if (sign == TERMINAL_SIGN) 24f else 16f) }
        put(LOT, 48) { lot(this, night) }
        put(image("mark-amtrak"), 37) { amtrak(this) }
        put(image("mark-underground"), 33) { underground(this) }
    }

    private fun ink(hex: String) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(hex) }
    private fun shadow() = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x59000000; maskFilter = BlurMaskFilter(1.8f, BlurMaskFilter.Blur.NORMAL) }

    private fun badge(canvas: Canvas, tf: Typeface, sign: Int, night: Boolean, c: Float) {
        val terminal = sign == TERMINAL_SIGN // as large as a pin, and round at the top
        fun box(half: Float, corner: Float, dy: Float, paint: Paint) {
            if (!terminal) return canvas.drawRoundRect(c - half, c - half + dy, c + half, c + half + dy, corner, corner, paint)
            val r = if (half > 12f) 21f else 17.5f
            val foot = r * 0.56f
            canvas.drawPath(Path().apply { addRoundRect(c - r, c - r + dy, c + r, c + r + dy, floatArrayOf(r, r, r, r, foot, foot, foot, foot), Path.Direction.CW) }, paint)
        }
        box(13.4f, 9.5f, 1.2f, shadow())
        box(13.4f, 9.5f, 0f, ink(if (night) "#657085" else "#FFFFFF"))
        box(11.4f, 7.5f, 0f, ink(if (night) "#C8C8C8" else "#4A6276"))
        val text = ink(if (night) "#191A1C" else "#FFFFFF")
        if (PoiGlyphs.draw(canvas, sign, c, c, if (terminal) 1.75f else 1.2f, text.color)) return
        letter(canvas, text, tf, String(Character.toChars(sign)), 19f, c)
    }

    private fun lot(canvas: Canvas, night: Boolean) {
        val c = 24f
        canvas.drawCircle(c, c + 1.2f, 21.5f, shadow())
        canvas.drawCircle(c, c, 21.5f, ink(if (night) "#6D7B98" else "#FFFFFF"))
        canvas.drawCircle(c, c, 17.5f, ink("#B3C8FF"))
        letter(canvas, ink(if (night) "#191A1C" else "#4C3CFF"), Typeface.create(Typeface.DEFAULT, Typeface.BOLD), "P", 25f, c)
    }

    private fun letter(canvas: Canvas, paint: Paint, tf: Typeface, text: String, size: Float, c: Float) {
        paint.typeface = tf; paint.textSize = size; paint.textAlign = Paint.Align.CENTER
        val fm = paint.fontMetrics
        canvas.drawText(text, c, c - (fm.ascent + fm.descent) / 2f, paint)
    }

    private fun amtrak(canvas: Canvas) {
        canvas.drawRoundRect(0f, 0f, 37f, 37f, 6.5f, 6.5f, ink("#FFFFFF"))
        canvas.drawRoundRect(2f, 2f, 35f, 35f, 4.5f, 4.5f, ink("#04507C"))
        // three stripes running together to the right
        for (s in listOf(floatArrayOf(3.5f, 15.6f, 7f, 18.2f, 17f, 14.2f), floatArrayOf(9.5f, 18.8f, 13.5f, 21f, 25f, 14.5f), floatArrayOf(16f, 22.2f, 20.5f, 24f, 33f, 14.2f)))
            canvas.drawPath(Path().apply { moveTo(s[0], s[1]); lineTo(s[2], s[3]); lineTo(s[4] + 1.5f, s[5]); lineTo(s[4] - 3f, s[5]); close() }, ink("#FFFFFF"))
    }

    private fun underground(canvas: Canvas) {
        canvas.drawCircle(16.5f, 16.5f, 16.5f, ink("#FFFFFF"))
        canvas.drawCircle(16.5f, 16.5f, 10.5f, ink("#E41F1F").apply { style = Paint.Style.STROKE; strokeWidth = 4f })
        canvas.drawRect(1.5f, 13.5f, 31.5f, 19.5f, ink("#353C92"))
    }
}
