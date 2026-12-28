package app.vela.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import app.vela.ui.AppFont

/**
 * The turn bubble of the power saving screen, one picture drawn to the measures of Google's (on a 720 px wide phone at 1.75 px a
 * dp): a rounded gray box with a white edge whose lower corner toward the turn grows into a long slanted tail, the tail's tip on
 * the corner of the route. The picture's lower corner is that tip. All figures are dp.
 */
internal object PowerSavingBubble {
    /** Added to a side's name for a bubble that stands below its tip. */
    const val BELOW = "-below"
    const val HEIGHT = 43f
    const val STROKE = 3.2f
    /** Google writes a turn at a light or a stop sign in a lower box with a thinner edge. */
    const val LIGHT_HEIGHT = 36.2f
    const val LIGHT_STROKE = 2.3f
    private const val RADIUS = 15f
    /** From the box's edge to the name. */
    const val SIDE = 12.5f
    private const val LIGHT_SIDE = 11.5f
    private const val TEXT = 16.2f
    /** The name's baseline under the box's middle. */
    private const val BASELINE = 5.7f
    // The tail's outer corners, from the box's lower corner: up the side, out and down to the tip, along the bottom.
    private const val SIDE_JOIN = 8.8f
    const val TIP_OUT = 5.5f
    const val TIP_DOWN = 4.9f
    private const val FOOT = 7.7f

    private class Line(val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
        /** This line [by] to its right (screen axes). */
        fun moved(by: Float): Line {
            val len = kotlin.math.hypot(x1 - x0, y1 - y0)
            val nx = -(y1 - y0) / len * by
            val ny = (x1 - x0) / len * by
            return Line(x0 + nx, y0 + ny, x1 + nx, y1 + ny)
        }

        fun cross(o: Line): Pair<Float, Float> {
            val den = (x0 - x1) * (o.y0 - o.y1) - (y0 - y1) * (o.x0 - o.x1)
            val t = ((x0 - o.x0) * (o.y0 - o.y1) - (y0 - o.y0) * (o.x0 - o.x1)) / den
            return (x0 + t * (x1 - x0)) to (y0 + t * (y1 - y0))
        }
    }

    /** The tail's three corners [inset] inside the outer edge of a box [height] high, its top left at 0, 0: where the side ends,
     *  the tip and where the bottom begins. */
    fun tail(height: Float, inset: Float): List<Pair<Float, Float>> {
        val side = Line(0f, 0f, 0f, height - SIDE_JOIN).moved(-inset)
        val down = Line(0f, height - SIDE_JOIN, -TIP_OUT, height + TIP_DOWN).moved(-inset)
        val back = Line(-TIP_OUT, height + TIP_DOWN, FOOT, height).moved(-inset)
        val bottom = Line(FOOT, height, 100f, height).moved(-inset)
        return listOf(side.cross(down), down.cross(back), back.cross(bottom))
    }

    /** The closed outline [inset] inside the outer edge of a box [width] by [height], tail at its lower left, in px. */
    private fun outline(width: Float, height: Float, inset: Float, density: Float): Path {
        val r = RADIUS - inset
        val (side, tip, foot) = tail(height, inset)
        fun corner(cx: Float, cy: Float) = RectF((cx - r) * density, (cy - r) * density, (cx + r) * density, (cy + r) * density)
        return Path().apply {
            moveTo(foot.first * density, foot.second * density)
            arcTo(corner(width - RADIUS, height - RADIUS), 90f, -90f)
            arcTo(corner(width - RADIUS, RADIUS), 0f, -90f)
            arcTo(corner(RADIUS, RADIUS), 270f, -90f)
            lineTo(side.first * density, side.second * density)
            lineTo(tip.first * density, tip.second * density)
            close()
        }
    }

    /** The app's own font, medium: the bubble is a picture, so it is asked for as a typeface. */
    private fun face(context: Context): Typeface = runCatching {
        createFontFamilyResolver(context).resolve(AppFont.family.value ?: FontFamily.Default, FontWeight.Medium).value as Typeface
    }.getOrDefault(Typeface.create("sans-serif-medium", Typeface.NORMAL))

    /** The name's paint at [density]. */
    // Linear and subpixel text: the letters' widths are the font's own, not rounded to whole pixels.
    fun paint(context: Context, density: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = face(context)
        textSize = TEXT * density
        color = PowerSavingMap.BUBBLE_EDGE
    }

    /** Which way the bubble stands from its tip: to the [right] or left of it, [below] or above. */
    data class Corner(val right: Boolean, val below: Boolean)

    /** The corner for a bubble [w] by [h] whose tip is at [x], [y] on a map whose free part is [left], [top], [edge], [bottom],
     *  all px: the one it has [now] while it stays inside, else its [own] side of the turn, that side mirrored, and the two
     *  below the tip, the first with [slack] to spare. It stays on the side it went to until that stops fitting; from below the
     *  tip it goes back above once there is half its height to spare there (the corner only comes down the screen). */
    fun corner(now: Corner, own: Corner, x: Float, y: Float, w: Float, h: Float, left: Float, top: Float, edge: Float, bottom: Float, slack: Float): Corner {
        fun fits(c: Corner, spare: Float): Boolean {
            val x0 = if (c.right) x else x - w
            val y0 = if (c.below) y else y - h
            return x0 >= left + spare && x0 + w <= edge - spare && y0 >= top + spare && y0 + h <= bottom - spare
        }
        val up = now.copy(below = false)
        if (now.below && fits(up, h / 2)) return up
        if (fits(now, 0f)) return now
        val order = listOf(own, own.copy(right = !own.right), own.copy(below = !own.below), Corner(!own.right, !own.below))
        return order.firstOrNull { fits(it, slack) } ?: order.firstOrNull { fits(it, 0f) } ?: now
    }

    /** The bubble for [name]: [right] of its tip (the tail at its left) or left of it, [below] the tip (the tail at its top) or
     *  above it, [light] for a turn at a light. The tip is the picture's corner that faces it. */
    fun bitmap(context: Context, name: String, right: Boolean, below: Boolean, light: Boolean, density: Float): Bitmap {
        val paint = paint(context, density)
        val height = if (light) LIGHT_HEIGHT else HEIGHT
        val margin = if (light) LIGHT_SIDE else SIDE
        val width = paint.measureText(name) / density + 2 * margin
        val w = kotlin.math.ceil((TIP_OUT + width) * density).toInt() + 1
        val h = kotlin.math.ceil((height + TIP_DOWN) * density).toInt() + 1
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val top = h - (height + TIP_DOWN) * density
        canvas.save()
        if (!right) canvas.scale(-1f, 1f, w / 2f, 0f)
        if (below) canvas.scale(1f, -1f, 0f, h / 2f)
        canvas.translate(TIP_OUT * density, top)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PowerSavingMap.BUBBLE_EDGE }
        canvas.drawPath(outline(width, height, 0f, density), fill)
        fill.color = PowerSavingMap.BUBBLE
        canvas.drawPath(outline(width, height, if (light) LIGHT_STROKE else STROKE, density), fill)
        canvas.restore()
        val left = if (right) TIP_OUT * density else w - (TIP_OUT + width) * density
        val boxTop = if (below) h - top - height * density else top
        canvas.drawText(name, left + margin * density, boxTop + (height / 2 + BASELINE) * density, paint)
        return bmp
    }
}
