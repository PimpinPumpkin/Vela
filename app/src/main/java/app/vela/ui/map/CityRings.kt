package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer

/**
 * Google's mark at a city or town in the wide view: a ring on the point with the name to its right, a dot in a double ring for a national
 * capital. On its screen (720x1604, 280 dpi) every city and town has it up to its zoom 8; from its zoom 9 the names stand on their points
 * without it (in Japan some keep it longer, which is not taken over). A large city's ring is 12 px wide, a smaller one's 10, the capital's 14,
 * the same pixels by night.
 */
internal object CityRings {
    /** No ring from this map zoom (Google's zoom 9). */
    const val UP_TO = 8f
    private class Ring(val image: String, val dp: Float, val edge: Int, val fill: Int, val dot: Boolean = false)
    private val LARGE = Ring("vela-ring-large", 6.9f, 0xFF111111.toInt(), 0xFFEAEAEA.toInt())
    private val SMALL = Ring("vela-ring-small", 5.7f, 0xFF333333.toInt(), 0xFFF1F1F1.toInt())
    private val CAPITAL = Ring("vela-ring-capital", 8f, 0xFF000000.toInt(), 0xFFEEEEEE.toInt(), dot = true)
    /** From the ring's edge to the name's box, and how far the ring sits above the middle of that box. */
    private const val GAP_DP = 4f
    private const val RISE_DP = 0.8f

    private fun bitmap(r: Ring, density: Float): Bitmap {
        val scale = density * 2 // two pixels to one of the screen, for a round edge
        val side = (r.dp * scale).toInt() + 4
        val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        bmp.density = (160 * scale).toInt()
        val c = Canvas(bmp)
        val radius = r.dp * scale / 2
        fun disc(share: Float, color: Int) = c.drawCircle(side / 2f, side / 2f, radius * share, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        disc(1f, r.edge)
        disc(0.72f, r.fill)
        if (r.dot) disc(0.43f, r.edge)
        return bmp
    }

    /** `text-offset` in ems of a name of [sp] beside a ring [dp] wide. */
    internal fun offset(dp: Float, sp: Float): Array<Float> = arrayOf((dp / 2 + GAP_DP) / sp, RISE_DP / sp)

    /** The size [GoogleNameSizes] gives a name at map zoom [zoom]: the city's up to rank 4, rank 5 and over, the capital's, the town's. */
    private fun between(zoom: Float, at4: Float, at7: Float, at10: Float): Float =
        if (zoom < 7f) at4 + (at7 - at4) * (zoom - 4f).coerceAtLeast(0f) / 3f else at7 + (at10 - at7) * (zoom - 7f) / 3f

    private fun cityOffset(z: Float): Expression = Expression.step(
        Expression.coalesce(Expression.get("rank"), Expression.literal(10)), Expression.literal(offset(LARGE.dp, between(z, 14f, 18f, 26f))),
        Expression.stop(4, Expression.literal(offset(LARGE.dp, between(z, 14f, 18f, 15.7f)))),
        Expression.stop(5, Expression.literal(offset(LARGE.dp, between(z, 11f, 15f, 15.5f)))),
        Expression.stop(6, Expression.literal(offset(SMALL.dp, between(z, 11f, 12f, 12f)))),
    )

    /** The rings and the names beside them, on the basemap's city and town names and on those off Google's tiles. */
    fun apply(style: Style, density: Float) {
        for (r in listOf(LARGE, SMALL, CAPITAL)) if (style.getImage(r.image) == null) style.addImage(r.image, bitmap(r, density))
        val bySize = Expression.step(
            Expression.coalesce(Expression.get("rank"), Expression.literal(10)), Expression.literal(LARGE.image), Expression.stop(6, Expression.literal(SMALL.image)),
        )
        val town = { _: Float -> Expression.literal(offset(SMALL.dp, 12f)) }
        ring(style, "label_city", bySize, ::cityOffset)
        ring(style, "label_city_capital", Expression.literal(CAPITAL.image)) { z -> Expression.literal(offset(CAPITAL.dp, between(z, 14.5f, 18f, 27f))) }
        ring(style, "label_town", Expression.literal(SMALL.image), town)
        ring(style, "vela-gname-city", Expression.switchCase(Expression.has("cap"), Expression.literal(CAPITAL.image), bySize), ::cityOffset)
        ring(style, "vela-gname-town", Expression.literal(SMALL.image), town)
    }

    private fun ring(style: Style, id: String, image: Expression, offsetAt: (Float) -> Expression) {
        val l = style.getLayer(id) as? SymbolLayer ?: return
        if (l.textAnchor.isExpression || l.textOffset.isExpression) return // done on this style, or a look that places its names itself
        val anchor = l.textAnchor.value ?: "center"
        val own = l.textOffset.value ?: arrayOf(0f, 0f)
        l.setProperties(
            PropertyFactory.iconImage(Expression.step(Expression.zoom(), image, Expression.stop(UP_TO, Expression.literal("")))),
            PropertyFactory.iconSize(1f),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.textAnchor(Expression.step(Expression.zoom(), Expression.literal("left"), Expression.stop(UP_TO, Expression.literal(anchor)))),
            // Layout follows the tile's whole zoom, so each takes the size in its middle.
            PropertyFactory.textOffset(
                Expression.step(
                    Expression.zoom(), offsetAt(4.5f),
                    Expression.stop(5, offsetAt(5.5f)), Expression.stop(6, offsetAt(6.5f)), Expression.stop(7, offsetAt(7.5f)),
                    Expression.stop(UP_TO, Expression.literal(own)),
                ),
            ),
        )
    }
}
