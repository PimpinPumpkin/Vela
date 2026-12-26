package app.vela.ui.place

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import app.vela.core.phototext.PhotoText

/** Draws a [MenuPlan]: the paper over the originals, plates under the converted prices, then the words. The plan is in photo pixels; [draw] scales it. */
internal class PhotoMenuPaint(val plan: MenuPlan, painted: IntArray, private val frame: MenuFrame, private val faces: Array<Typeface>) {
    /** The photo's own size in pixels; the plan's frame is larger when the photo was laid out leveled. */
    val w: Int get() = frame.w
    val h: Int get() = frame.h
    private val patch: Bitmap? = if (plan.items.any { it.painted.isNotEmpty() }) Bitmap.createBitmap(painted, plan.w, plan.h, Bitmap.Config.ARGB_8888) else null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)
    private val image = Paint(Paint.FILTER_BITMAP_FLAG)
    private val part = Rect()
    private val shape = RectF()

    /** [alpha] is asked per piece, by its place on the photo (0..1). */
    fun draw(canvas: Canvas, left: Float, top: Float, scale: Float, alpha: (Float, Float) -> Float) {
        canvas.save()
        canvas.translate(left, top)
        canvas.scale(scale, scale)
        canvas.clipRect(0f, 0f, w.toFloat(), h.toFloat())
        canvas.translate(w / 2f, h / 2f); canvas.rotate(frame.tilt); canvas.translate(-plan.w / 2f, -plan.h / 2f)
        // Paper, then plates, then every word: nothing of a neighbor lies over a text.
        for (pass in 0..2) for (item in plan.items) {
            val a = frame.onPhoto((item.tap[0] + item.tap[2]) / 2f, (item.tap[1] + item.tap[3]) / 2f).let { alpha(it[0] / w, it[1] / h) }
            if (a <= 0f) continue
            val shade = (a * 255).toInt()
            if (pass == 0) {
                patch?.let { for (p in item.painted) { part.set(p[0], p[1], p[2], p[3]); image.alpha = shade; canvas.drawBitmap(it, part, part, image) } }
                continue
            }
            canvas.save()
            if (item.turn != 0f) canvas.rotate(item.turn, item.pivotX, item.pivotY)
            if (pass == 1) item.plate?.let { p ->
                paint.color = item.ground; paint.alpha = shade
                val round = item.sizePx * if (item.kind == MenuKind.PRICE) 0.45f else 0.25f
                shape.set(p[0], p[1], p[2], p[3])
                // A quarter turn's plate is already upright; undo the turn for it.
                if (item.turn == 90f) { canvas.save(); canvas.rotate(-90f, item.pivotX, item.pivotY); canvas.drawRoundRect(shape, round, round, paint); canvas.restore() }
                else canvas.drawRoundRect(shape, round, round, paint)
            }
            if (pass == 1) { canvas.restore(); continue }
            paint.typeface = faces[(if (item.bold) 1 else 0) + (if (item.narrow) 2 else 0)]
            paint.textSize = item.sizePx
            paint.color = item.ink; paint.alpha = shade
            paint.textAlign = when (item.align) { -1 -> Paint.Align.LEFT; 1 -> Paint.Align.RIGHT; else -> Paint.Align.CENTER }
            val r = item.rect
            val quarter = item.turn == 90f
            val wide = if (quarter) r[3] - r[1] else r[2] - r[0]
            val x0 = if (quarter) item.pivotX - wide / 2f else r[0]
            val y0 = if (quarter) item.pivotY - (r[2] - r[0]) / 2f else r[1]
            val x = when (item.align) { -1 -> x0; 1 -> x0 + wide; else -> x0 + wide / 2f }
            val fm = paint.fontMetrics
            val high = if (quarter) (r[2] - r[0]) / item.rows.size else (r[3] - r[1]) / item.rows.size
            for ((i, row) in item.rows.withIndex()) canvas.drawText(row, x, y0 + (i + 0.5f) * high - (fm.ascent + fm.descent) / 2f, paint)
            canvas.restore()
        }
        canvas.restore()
    }

    /** One line for the log and the bench: pieces, wordings, sizes. */
    fun summary(view: androidx.compose.ui.geometry.Size, spPx: Float): String {
        val texts = plan.items.filter { it.kind == MenuKind.TEXT && it.row == 0 }
        val k = minOf(view.width / w, view.height / h)
        val low = texts.minOfOrNull { it.sizePx }?.times(k)?.div(spPx) ?: 0f
        return "items=${texts.size} left=${plan.left.size} shorter=${texts.count { it.level in 1..4 }} one_word=${texts.count { it.level == 5 }} clauses=${texts.count { it.level == 6 }} " +
            "min_sp=${"%.1f".format(java.util.Locale.US, low)}"
    }

    /** The piece under a point of the photo (photo pixels), for the card with the printed words and the whole translation. */
    fun at(px: Float, py: Float): MenuItem? = frame.inFrame(px, py).let { (x, y) -> itemAt(x, y) }

    private fun itemAt(x: Float, y: Float): MenuItem? = plan.items.lastOrNull { it.kind == MenuKind.TEXT && x >= it.tap[0] - 6 && x <= it.tap[2] + 6 && y >= it.tap[1] - 6 && y <= it.tap[3] + 6 }

    companion object {
        @Volatile private var faces: Array<Typeface>? = null

        /** The app's own Google Sans Flex: medium for the small print, bold for headings, and its narrow cut for long names (Android 10 on; the phone's font below). */
        private fun faces(context: android.content.Context): Array<Typeface> = faces ?: run {
            fun cut(weight: Int, width: Int, fallback: Typeface): Typeface = if (android.os.Build.VERSION.SDK_INT < 29) fallback else runCatching {
                val font = android.graphics.fonts.Font.Builder(context.resources, app.vela.R.font.google_sans_flex).setFontVariationSettings("'wght' $weight, 'wdth' $width").build()
                Typeface.CustomFallbackBuilder(android.graphics.fonts.FontFamily.Builder(font).build()).setSystemFallback("sans-serif").build()
            }.getOrDefault(fallback)
            arrayOf(cut(500, 100, Typeface.DEFAULT), cut(700, 100, Typeface.DEFAULT_BOLD), cut(500, 82, Typeface.DEFAULT), cut(700, 82, Typeface.DEFAULT_BOLD)).also { faces = it }
        }

        fun measure(faces: Array<Typeface>): MenuMeasure {
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply { textSize = 100f }
            return MenuMeasure { s, bold, narrow -> p.typeface = faces[(if (bold) 1 else 0) + (if (narrow) 2 else 0)]; p.measureText(s) / 100f }
        }

        /**
         * The finished overlay for [bitmap], shown [scale] screen pixels per photo pixel; [spPx] is one sp in screen pixels. Runs on a
         * background thread. [zoom]: how far the photo is pinched in; the smallest type allowed shrinks against the photo with it, so
         * more texts and fuller wordings go into their printed places.
         */
        fun make(context: android.content.Context, bitmap: Bitmap, text: PhotoText, textOn: Boolean, conversions: Map<Int, List<Pair<String, String>>>, scale: Float, spPx: Float, zoom: Float = 1f): PhotoMenuPaint? {
            val px = pixelsOf(bitmap) ?: return null
            val frame = MenuFrame.of(text, bitmap.width, bitmap.height)
            val pix = MenuPixels(frame.level(px), frame.frameW, frame.frameH)
            val layout = PhotoMenuLayout(pix, spPx / scale / zoom, measure(faces(context)))
            return PhotoMenuPaint(layout.plan(frame.level(text), textOn, conversions), pix.patch, frame, faces(context))
        }

        fun pixelsOf(bitmap: Bitmap): IntArray? = runCatching {
            IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
        }.getOrNull()
    }
}
