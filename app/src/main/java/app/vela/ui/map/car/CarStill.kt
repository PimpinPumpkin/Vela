package app.vela.ui.map.car

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** One still of a detailed car for Settings and the icon picker, drawn without GL: a depth buffer, one light and the materials' own colors. */
internal object CarStill {
    fun bitmap(model: CarModel, paint: CarPaint, sizePx: Int, headingDeg: Float = 25f, tiltDeg: Float = 50f): Bitmap {
        val px = render(model, paint, sizePx * 2, headingDeg, tiltDeg)
        val big = Bitmap.createBitmap(px, sizePx * 2, sizePx * 2, Bitmap.Config.ARGB_8888)
        return Bitmap.createScaledBitmap(big, sizePx, sizePx, true)
    }

    /** [size] x [size] ARGB pixels, clear around the car. */
    fun render(model: CarModel, paint: CarPaint, size: Int, headingDeg: Float, tiltDeg: Float): IntArray {
        val h = Math.toRadians(-headingDeg.toDouble()); val t = Math.toRadians(tiltDeg.toDouble())
        val ch = cos(h).toFloat(); val sh = sin(h).toFloat(); val ct = cos(t).toFloat(); val st = sin(t).toFloat()
        val scale = size * 0.9f / model.length
        val n = model.vertices.capacity() / CarModel.STRIDE
        val sx = FloatArray(n); val sy = FloatArray(n); val near = FloatArray(n)
        for (i in 0 until n) {
            val o = i * CarModel.STRIDE
            val x0 = model.vertices.getFloat(o); val y0 = model.vertices.getFloat(o + 4); val z = model.vertices.getFloat(o + 8) - model.height / 2
            val x = x0 * ch - y0 * sh; val y = x0 * sh + y0 * ch
            sx[i] = size / 2f + x * scale
            sy[i] = size / 2f - (y * ct + z * st) * scale
            near[i] = z * ct - y * st
        }
        val out = IntArray(size * size)
        val depth = FloatArray(size * size) { -Float.MAX_VALUE }
        for (p in model.parts) {
            val m = CarRenderer.MATERIALS[p.material]
            val base = if (p.material == CarModel.PAINT) paint.base else m
            var i = p.firstIndex
            while (i < p.firstIndex + p.indexCount) {
                val a = model.index(i); val b = model.index(i + 1); val c = model.index(i + 2)
                i += 3
                val area = (sx[b] - sx[a]) * (sy[c] - sy[a]) - (sx[c] - sx[a]) * (sy[b] - sy[a])
                if (abs(area) < 1e-6f) continue
                val color = shade(model, a, base, ch, sh)
                val x0 = minOf(sx[a], sx[b], sx[c]).toInt().coerceIn(0, size - 1); val x1 = maxOf(sx[a], sx[b], sx[c]).toInt().coerceIn(0, size - 1)
                val y0 = minOf(sy[a], sy[b], sy[c]).toInt().coerceIn(0, size - 1); val y1 = maxOf(sy[a], sy[b], sy[c]).toInt().coerceIn(0, size - 1)
                for (y in y0..y1) for (x in x0..x1) {
                    val u = ((sx[b] - x - 0.5f) * (sy[c] - y - 0.5f) - (sx[c] - x - 0.5f) * (sy[b] - y - 0.5f)) / area
                    val v = ((sx[c] - x - 0.5f) * (sy[a] - y - 0.5f) - (sx[a] - x - 0.5f) * (sy[c] - y - 0.5f)) / area
                    val w = 1f - u - v
                    if (u < 0f || v < 0f || w < 0f) continue
                    val d = u * near[a] + v * near[b] + w * near[c]
                    val at = y * size + x
                    if (d > depth[at]) { depth[at] = d; out[at] = color }
                }
            }
        }
        return out
    }

    /** The color of the face at vertex [v], lit from the upper right behind the camera. */
    private fun shade(model: CarModel, v: Int, base: FloatArray, ch: Float, sh: Float): Int {
        val o = v * CarModel.STRIDE + 12
        val x0 = model.vertices.get(o).toFloat(); val y0 = model.vertices.get(o + 1).toFloat(); val z = model.vertices.get(o + 2).toFloat()
        val len = sqrt(x0 * x0 + y0 * y0 + z * z).coerceAtLeast(1f)
        val light = 0.55f + 0.5f * (((x0 * ch - y0 * sh) * 0.35f - (x0 * sh + y0 * ch) * 0.45f + z * 0.82f) / len).coerceAtLeast(0f)
        fun c(k: Int) = (base[k] * light * 255f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (c(0) shl 16) or (c(1) shl 8) or c(2)
    }
}
