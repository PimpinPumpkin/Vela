package app.vela.car

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.util.LruCache
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarIconSpan
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.drawable.IconCompat
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.Maneuver
import app.vela.core.nav.CueSigns
import app.vela.core.nav.CueSigns.Badge
import app.vela.core.nav.ShieldType
import app.vela.ui.MemoryPressure
import app.vela.ui.nav.InterstateBlue
import app.vela.ui.nav.InterstateRed
import app.vela.ui.nav.ShieldInk
import app.vela.ui.nav.shieldPath
import kotlin.math.ceil

internal object CarSignSpan {
    private val icons = LruCache<Badge, CarIcon>(16)
    private const val EXIT_GREEN = 0xFF1E7E34.toInt()
    private const val HEIGHT = 52
    private const val OUTLINE = 4

    init {
        MemoryPressure.register { level -> if (MemoryPressure.isSevere(level)) icons.evictAll() }
    }

    fun on(shortCue: String, maneuver: Maneuver): CharSequence {
        val (text, signs) = CueSigns.cue(shortCue, maneuver, NavStringsRegistry.current())
        if (signs.isEmpty()) return text
        val cue = SpannableString(text)
        for ((range, sign) in signs) {
            val icon = icons.get(sign) ?: bitmap(sign)?.let {
                CarIcon.Builder(IconCompat.createWithBitmap(it)).build().also { icon -> icons.put(sign, icon) }
            } ?: continue
            cue.setSpan(CarIconSpan.create(icon, CarIconSpan.ALIGN_CENTER), range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return cue
    }

    private fun bitmap(sign: Badge): Bitmap? {
        if (sign.label.length > 16) return null
        val exit = sign.type == null
        val interstate = sign.type == ShieldType.INTERSTATE
        val ink = ShieldInk.toArgb()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textSize = if (exit) 29f else 25f
        }
        val w = ceil(paint.measureText(sign.label) + 10f).toInt().coerceAtLeast(if (exit) 0 else 62)
        if (w > 184) return null // Leave oversized labels as scalable host text.
        val h = HEIGHT.toFloat()
        val bounds = Rect()
        sign.direction?.let { paint.getTextBounds(it, 0, it.length, bounds) }
        val bmp = Bitmap.createBitmap(w + (if (sign.direction == null) 0 else bounds.width() + OUTLINE), HEIGHT, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        if (exit || sign.type == ShieldType.STATE) {
            val radius = h * 0.35f
            paint.color = if (exit) EXIT_GREEN else ink
            c.drawRoundRect(0f, 0f, w.toFloat(), h, radius, radius, paint)
            if (!exit) {
                paint.color = Color.WHITE
                c.drawRoundRect(2f, 2f, w - 2f, h - 2f, radius - 2f, radius - 2f, paint)
            }
        } else {
            val path = shieldPath(w.toFloat(), h).asAndroidPath()
            paint.color = if (interstate) InterstateBlue.toArgb() else Color.WHITE
            c.drawPath(path, paint)
            if (interstate) {
                c.save()
                c.clipPath(path)
                paint.color = InterstateRed.toArgb()
                c.drawRect(0f, 0f, w.toFloat(), h * 0.30f, paint)
                c.restore()
            } else {
                paint.color = ink
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 3f
                c.drawPath(path, paint)
                paint.style = Paint.Style.FILL
            }
        }
        val baseline = (h - paint.ascent() - paint.descent()) / 2f
        paint.textAlign = Paint.Align.CENTER
        paint.color = if (exit || interstate) Color.WHITE else ink
        c.drawText(sign.label, w / 2f, baseline + (if (interstate) h * 0.06f else 0f), paint)
        sign.direction?.let {
            // Outline the letter beside the shield so it survives both host palettes.
            val x = w + OUTLINE / 2f - bounds.left
            paint.textAlign = Paint.Align.LEFT
            paint.color = ink
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = OUTLINE.toFloat()
            c.drawText(it, x, baseline, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            c.drawText(it, x, baseline, paint)
        }
        return bmp
    }
}
