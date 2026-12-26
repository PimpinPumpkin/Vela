package app.vela.ui.map

import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PaintPropertyValue
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import java.lang.ref.WeakReference

/**
 * A loaded style's paint as it was before any palette, for painting the style again in place.
 * The night palettes set what the day palettes leave alone (every label's text and halo, the
 * landuse fills' opacity, rivers and airports), so a day palette over a night one kept white
 * labels on dark halos. [restore] puts every value back, and the palette after it paints as on a
 * style loaded fresh. The phone loads its style again for a new theme; the car paints the one it
 * has (`CarMapRenderer.applyTheme`).
 *
 * Kept per layer type, whatever the palette functions name: text color, halo color and halo width
 * on symbols, color, opacity and outline on fills, color, opacity and width on lines, color on the
 * background, color and opacity on extrusions, the tint of the style's far picture. A palette that starts writing another property for one theme only adds
 * it here. The filters of the layers [PoiIcons.applyToLiberty] narrows go back too, or each new
 * palette would wrap them once more.
 */
class PaletteBaseline private constructor(owner: Any, private val saved: List<Saved>) {

    private val owner = WeakReference(owner)

    private class Saved(val id: String, val paint: List<PropertyValue<*>>, val filter: Expression?)

    /** Whether this was read from the style [style] reads. */
    fun of(style: StyleLayers): Boolean = owner.get() === style.owner

    /** Puts every value back as it was read. */
    fun restore(style: StyleLayers) {
        for (s in saved) {
            val layer = style.getLayer(s.id) ?: continue
            for (p in s.paint) {
                // An expression goes back as one; a constant or an unset value (null) as itself.
                val value: Any? = if (p.isExpression) p.expression else p.value
                runCatching { layer.setProperties(PaintPropertyValue(p.name, value)) }
            }
            if (s.filter != null) runCatching { (layer as? SymbolLayer)?.setFilter(s.filter) }
        }
    }

    /** A digest of the values [restore] covers as they are now: two looks that paint the same give
     *  the same digest. For the `VelaCar` debug log. */
    fun digest(style: StyleLayers): Int = saved.sumOf { s ->
        val layer = style.getLayer(s.id) ?: return@sumOf 0
        31 * s.id.hashCode() + paintOf(layer).joinToString { "${it.name}=${it.value}" }.hashCode()
    }

    companion object {
        /** The layers whose filter a palette pass narrows ([PoiIcons.applyToLiberty]). */
        private val FILTERED = setOf("poi_r1", "poi_r7", "poi_r20", "poi_transit")

        /** [style]'s values now. Call it before the first palette goes on. */
        fun capture(style: StyleLayers): PaletteBaseline = PaletteBaseline(
            style.owner,
            style.layers.mapNotNull { l ->
                val paint = runCatching { paintOf(l) }.getOrDefault(emptyList())
                val filter = if (l.id in FILTERED) runCatching { (l as? SymbolLayer)?.filter }.getOrNull() else null
                if (paint.isEmpty() && filter == null) null else Saved(l.id, paint, filter)
            },
        )

        private fun paintOf(l: org.maplibre.android.style.layers.Layer): List<PropertyValue<*>> = when (l) {
            is SymbolLayer -> listOf(l.textColor, l.textHaloColor, l.textHaloWidth)
            is FillLayer -> listOf(l.fillColor, l.fillOpacity, l.fillOutlineColor)
            is LineLayer -> listOf(l.lineColor, l.lineOpacity, l.lineWidth)
            is RasterLayer -> listOf(l.rasterHueRotate, l.rasterSaturation, l.rasterContrast, l.rasterBrightnessMin, l.rasterBrightnessMax, l.rasterOpacity)
            is BackgroundLayer -> listOf(l.backgroundColor)
            is FillExtrusionLayer -> listOf(l.fillExtrusionColor, l.fillExtrusionOpacity)
            else -> emptyList()
        }
    }
}
