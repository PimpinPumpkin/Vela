package app.vela.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import org.maplibre.android.maps.Style

/**
 * The flat top-down bus and train sprites (heading up), drawn once per line color on first use
 * and added to the style: a rounded body in the line color with a white outline, a dark
 * windscreen at the front, a lighter roof detail. A timetable-only vehicle gets the hollow twin
 * (outline in the line color, a faint fill). At most [MAX_IMAGES] images are kept; past that a
 * vehicle falls back to its dot.
 */
internal object VehicleSprites {
    const val ARROW = "vela-veh-arrow"
    const val MAX_IMAGES = 160
    private var forStyle: Style? = null
    private val names = HashMap<String, Array<String?>>()
    private var count = 0

    /** The cached image name for this look, adding the image on first use; null past the image cap. */
    fun name(style: Style, train: Boolean, color: String, hollow: Boolean, density: Float): String? {
        if (forStyle !== style) { forStyle = style; names.clear(); count = 0 }
        val arr = names.getOrPut(color) { arrayOfNulls(4) }
        val slot = (if (train) 2 else 0) + (if (hollow) 1 else 0)
        arr[slot]?.let { return it }
        if (count >= MAX_IMAGES) return null
        val nm = "vela-veh-" + (if (train) "t" else "b") + (if (hollow) "h" else "s") + "-" + color.removePrefix("#")
        val ok = runCatching { style.addImage(nm, bitmap(train, color, hollow, density)) }.isSuccess
        if (!ok) return null
        count++
        arr[slot] = nm
        return nm
    }

    /** Adds the white direction arrow once per style. */
    fun ensureArrow(style: Style, density: Float) {
        if (style.getImage(ARROW) != null) return
        runCatching { style.addImage(ARROW, arrowBitmap(density)) }
    }

    private fun newBitmap(wDp: Float, hDp: Float, k: Float): Bitmap {
        val bmp = Bitmap.createBitmap(Math.ceil((wDp * k).toDouble()).toInt(), Math.ceil((hDp * k).toDouble()).toInt(), Bitmap.Config.ARGB_8888)
        bmp.density = (160f * k).toInt() // MapLibre reads density / 160 as the pixel ratio: the image is wDp wide on screen
        return bmp
    }

    private fun parse(color: String): Int = runCatching { android.graphics.Color.parseColor(color) }.getOrDefault(0xFF5F6368.toInt())

    private fun darken(c: Int, f: Float): Int =
        android.graphics.Color.rgb(
            (android.graphics.Color.red(c) * f).toInt(), (android.graphics.Color.green(c) * f).toInt(), (android.graphics.Color.blue(c) * f).toInt(),
        )

    private fun lighten(c: Int, f: Float): Int =
        android.graphics.Color.rgb(
            (android.graphics.Color.red(c) + (255 - android.graphics.Color.red(c)) * f).toInt(),
            (android.graphics.Color.green(c) + (255 - android.graphics.Color.green(c)) * f).toInt(),
            (android.graphics.Color.blue(c) + (255 - android.graphics.Color.blue(c)) * f).toInt(),
        )

    internal fun bitmap(train: Boolean, colorStr: String, hollow: Boolean, k: Float): Bitmap {
        val w = if (train) 12f else 14f
        val h = if (train) 36f else 28f
        val bmp = newBitmap(w, h, k)
        val c = Canvas(bmp)
        c.scale(k, k)
        val col = parse(colorStr)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val body = if (train) RectF(2f, 2f, 10f, 34f) else RectF(2f, 2f, 12f, 26f)
        val r = if (train) 3.2f else 2.6f
        // Body.
        p.style = Paint.Style.FILL
        p.color = if (hollow) (col and 0x00FFFFFF) or 0x3C000000 else col
        c.drawRoundRect(body, r, r, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = if (hollow) 1.9f else 1.4f
        p.color = if (hollow) col else 0xFFFFFFFF.toInt()
        c.drawRoundRect(body, r, r, p)
        // Windscreen at the front (top), rear window, roof detail.
        val glass = if (hollow) col else darken(col, 0.45f)
        val roof = if (hollow) col else lighten(col, 0.3f)
        p.style = if (hollow) Paint.Style.STROKE else Paint.Style.FILL
        p.strokeWidth = 1.0f
        p.color = glass
        if (train) {
            val cab = Path().apply { moveTo(3.3f, 4.2f); lineTo(8.7f, 4.2f); lineTo(8.2f, 9.4f); lineTo(3.8f, 9.4f); close() }
            c.drawPath(cab, p)
            c.drawRoundRect(RectF(3.8f, 28.6f, 8.2f, 31.6f), 1f, 1f, p)
        } else {
            c.drawRoundRect(RectF(3.4f, 3.6f, 10.6f, 8.2f), 1.2f, 1.2f, p)
            c.drawRoundRect(RectF(3.8f, 22.6f, 10.2f, 24.2f), 0.8f, 0.8f, p)
        }
        p.color = roof
        if (train) {
            c.drawRoundRect(RectF(5.2f, 12.4f, 6.8f, 26.4f), 0.8f, 0.8f, p)
            c.drawRoundRect(RectF(3.8f, 17.4f, 8.2f, 21.4f), 0.8f, 0.8f, p)
        } else {
            c.drawRoundRect(RectF(4.6f, 11.6f, 9.4f, 19.4f), 1.2f, 1.2f, p)
        }
        return bmp
    }

    internal fun arrowBitmap(k: Float): Bitmap {
        val bmp = newBitmap(16f, 16f, k)
        val c = Canvas(bmp)
        c.scale(k, k)
        val path = Path().apply { moveTo(8f, 1.5f); lineTo(14f, 14f); lineTo(8f, 10.6f); lineTo(2f, 14f); close() }
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.style = Paint.Style.FILL
        p.color = 0xFFFFFFFF.toInt()
        c.drawPath(path, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.1f
        p.strokeJoin = Paint.Join.ROUND
        p.color = 0xB3263238.toInt()
        c.drawPath(path, p)
        return bmp
    }
}
