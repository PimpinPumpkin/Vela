package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.PropertyValue

/**
 * The dot before a city's name (a double ring for a national capital) with the name to its right, from zoom 3 to
 * 9 ([MapTypography.RING_MAX_ZOOM]). The bitmaps are drawn once per style load at the screen's density, two images
 * (city, capital), the same by day and by night. The layers' own marker and anchor come back in a drive, like the
 * sizes.
 */
internal object CityMarkers {
    private const val OUTLINE_CITY = 0xFF333333.toInt()
    private const val FILL_CITY = 0xFFECECEC.toInt()
    private const val BAND = 0xFFF2F2F2.toInt()
    private const val HALO_ALPHA = 60
    /** Oversampling: the bitmap has 2 px per device px, so the capital's icon-size curve shrinks it cleanly. */
    private const val OVERSAMPLE = 2f

    private val ownImage = mutableMapOf<String, PropertyValue<*>>()
    private val ownAnchor = mutableMapOf<String, PropertyValue<*>>()
    private val ownOffset = mutableMapOf<String, PropertyValue<*>>()
    private val ownIconSize = mutableMapOf<String, PropertyValue<*>>()

    /** A new style has its own values again. */
    fun newStyle() { ownImage.clear(); ownAnchor.clear(); ownOffset.clear(); ownIconSize.clear() }

    private fun bitmap(capital: Boolean, density: Float): Bitmap {
        val outerDp = if (capital) MapTypography.RING_CAPITAL_DP_Z7 else MapTypography.RING_CITY_DP
        val halo = 1.2f / 1.75f // dp: a faint light halo lifts the ring off the land
        val scale = density * OVERSAMPLE
        val size = Math.ceil(((outerDp + 2 * halo) * scale).toDouble()).toInt() + 2
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bmp.density = Math.round(160f * scale)
        val c = Canvas(bmp)
        val cx = size / 2f
        val r = outerDp * scale / 2f
        fun ring(radius: Float, stroke: Float, color: Int, alpha: Int = 255) = c.drawCircle(cx, cx, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = stroke; this.color = color; this.alpha = alpha
        })
        fun disc(radius: Float, color: Int) = c.drawCircle(cx, cx, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        ring(r + halo * scale / 2f, halo * scale, Color.WHITE, HALO_ALPHA)
        if (capital) {
            val stroke = 0.29f * r
            disc(r, Color.BLACK)
            disc(r - stroke, BAND)
            disc(0.43f * r, Color.BLACK)
        } else {
            val stroke = 0.27f * r
            disc(r, OUTLINE_CITY)
            disc(r - stroke, FILL_CITY)
        }
        return bmp
    }

    private fun ensureImages(style: Style, density: Float) {
        if (style.getImage(MapTypography.RING_CITY_IMG) == null) style.addImage(MapTypography.RING_CITY_IMG, bitmap(false, density))
        if (style.getImage(MapTypography.RING_CAPITAL_IMG) == null) style.addImage(MapTypography.RING_CAPITAL_IMG, bitmap(true, density))
    }

    /** Style load and every browse-look flip. [browse] false puts the style's own marker, anchor and offset back. */
    fun apply(style: Style, browse: Boolean, density: Float) {
        if (browse) ensureImages(style, density)
        // Towns wear the ring too; the village layer starts where the ring ends.
        for ((id, capital) in listOf("label_city" to false, "label_city_capital" to true, "label_town" to false)) {
            val l = style.getLayer(id) as? SymbolLayer ?: continue
            if (id !in ownImage) {
                ownImage[id] = l.iconImage; ownAnchor[id] = l.textAnchor; ownOffset[id] = l.textOffset; ownIconSize[id] = l.iconSize
            }
            if (browse) {
                val own = l.textOffset.value?.toList()?.map { it ?: 0f } ?: listOf(0f, 0f)
                l.setProperties(
                    PropertyFactory.iconImage(Expression.raw(MapTypography.ringImageJson(if (capital) MapTypography.RING_CAPITAL_IMG else MapTypography.RING_CITY_IMG))),
                    PropertyFactory.iconSize(if (capital) Expression.raw(MapTypography.capitalRingSizeJson()) else Expression.literal(1f)),
                    PropertyFactory.textAnchor(Expression.raw(MapTypography.ringAnchorJson())),
                    PropertyFactory.textOffset(Expression.raw(if (id == "label_town") MapTypography.townRingOffsetJson(ownOffsetOf(id, own))
                        else MapTypography.ringOffsetJson(capital, ownOffsetOf(id, own)))),
                )
            } else {
                runCatching { ownImage.getValue(id).let { l.setProperties(it) } }
                runCatching { ownAnchor.getValue(id).let { l.setProperties(it) } }
                runCatching { ownOffset.getValue(id).let { l.setProperties(it) } }
                runCatching { ownIconSize.getValue(id).let { l.setProperties(it) } }
            }
        }
    }

    /** The style's own `text-offset` of the layer in ems: read from the first capture, never from a ring write. */
    private fun ownOffsetOf(id: String, current: List<Float>): List<Float> =
        (ownOffset[id]?.value as? Array<*>)?.let { a -> a.map { (it as? Number)?.toFloat() ?: 0f } }?.takeIf { it.size == 2 } ?: current
}
