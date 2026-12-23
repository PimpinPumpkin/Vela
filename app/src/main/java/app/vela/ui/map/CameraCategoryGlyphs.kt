package app.vela.ui.map

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * The pin glyphs of the non-traffic camera categories (SPEC 4.9c): plain white outlines on the camera badge, drawn in the
 * same 44 unit square as the camera glyph. Buildings for a city view, a wave for a beach or nature view, a plane for an airport, a train
 * for rail, a lens for anything else. [draw] paints inside its inner 22 unit box so a glyph never touches the rim.
 */
internal object CameraCategoryGlyphs {
    /** Catalog category names that have a glyph; any other non-traffic name falls back to the lens. */
    val CATEGORIES = listOf("city_street", "beach_nature", "airport", "rail", "other")

    fun draw(c: Canvas, category: String) {
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 2.2f
            strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        val solid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        when (category) {
            "city_street" -> {
                c.drawRect(RectF(12f, 13f, 21f, 32f), line)
                c.drawRect(RectF(21f, 20f, 32f, 32f), line)
                for (y in listOf(18f, 23f, 28f)) c.drawCircle(16.5f, y, 1.1f, solid)
                c.drawCircle(26.5f, 25f, 1.1f, solid)
                c.drawCircle(26.5f, 29f, 1.1f, solid)
            }
            "beach_nature" -> for (y in listOf(18f, 27f)) {
                val p = Path().apply {
                    moveTo(10f, y)
                    rQuadTo(3.5f, -5f, 6f, 0f); rQuadTo(3.5f, 5f, 6f, 0f); rQuadTo(3.5f, -5f, 6f, 0f); rQuadTo(3.5f, 5f, 6f, 0f)
                }
                c.drawPath(p, line)
            }
            "airport" -> {
                val pts = floatArrayOf(
                    22f, 10f, 24f, 14f, 24f, 20f, 34f, 26f, 34f, 28.5f, 24f, 25.5f, 24f, 30f, 27f, 32.5f, 27f, 34f,
                    22f, 32.5f, 17f, 34f, 17f, 32.5f, 20f, 30f, 20f, 25.5f, 10f, 28.5f, 10f, 26f, 20f, 20f, 20f, 14f,
                )
                val p = Path().apply { moveTo(pts[0], pts[1]); for (i in 2 until pts.size step 2) lineTo(pts[i], pts[i + 1]); close() }
                c.drawPath(p, line)
            }
            "rail" -> {
                c.drawRoundRect(RectF(14f, 11f, 30f, 29f), 4f, 4f, line)
                c.drawRect(RectF(17.5f, 15f, 26.5f, 21f), line)
                c.drawCircle(18f, 25f, 1.2f, solid)
                c.drawCircle(26f, 25f, 1.2f, solid)
                c.drawLine(17f, 29f, 14f, 34f, line)
                c.drawLine(27f, 29f, 30f, 34f, line)
            }
            else -> {
                c.drawCircle(22f, 22f, 9f, line)
                c.drawCircle(22f, 22f, 3.4f, solid)
            }
        }
    }
}
