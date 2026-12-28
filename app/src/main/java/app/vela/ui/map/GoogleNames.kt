package app.vela.ui.map

import app.vela.core.gtiles.GStreetNames
import app.vela.ui.AppTune
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer

/**
 * Street names written where Google writes them: along the path its tile gives each ([GStreetNames]), from map zoom 13. Each wears what the basemap's own
 * name of that size wears under the palette in use (face, size, ink, halo), so nothing changes its look where one set gives way to the other. The basemap's
 * end while Google's stand and fill the screen ([replaces]). Not in a drive. Dial `googleStreetNames` 0 turns it off.
 */
internal object GoogleNames {
    /** Coarse tiles are drawn from here to [CLOSE], close ones from there on. */
    const val FROM = 13f
    private const val CLOSE = 16f
    private const val SMALL_DP = 10.5f
    private const val FAR_ID = "vela-gstreet-name-far"
    private const val NEAR_ID = "vela-gstreet-name"
    /** Google's size of letters to the basemap layer whose look it takes. */
    private val LOOKS = listOf("service" to "highway-name-path", "minor" to "highway-name-minor", "primary" to "highway-name-major")

    fun enabled() = AppTune.on("googleStreetNames", true)

    private fun id(base: String, cls: String) = "$base-$cls"

    /** The layers of one level on its source; [near]: the close tiles'. */
    fun install(style: Style, source: String, near: Boolean, drive: Boolean) {
        if (!enabled()) return
        val base = if (near) NEAR_ID else FAR_ID
        for ((cls, like) in LOOKS) {
            val id = id(base, cls)
            if (style.getLayer(id) != null || style.getLayer(like) == null) continue
            val l = SymbolLayer(id, source)
            l.setFilter(Expression.all(Expression.eq(Expression.get("c"), Expression.literal(GStreetNames.KIND)), Expression.eq(Expression.get(GStreetNames.CLASS), Expression.literal(cls))))
            l.minZoom = if (near) CLOSE else FROM
            if (!near) l.maxZoom = CLOSE
            l.setProperties(PropertyFactory.textField(Expression.get("n")), PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE_CENTER),
                PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_MAP), PropertyFactory.textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_VIEWPORT),
                PropertyFactory.textMaxAngle(60f), PropertyFactory.textPadding(2f))
            style.addLayerAbove(l, like)
        }
        paint(style, drive)
    }

    /** After the map's colors are painted: the basemap's names carry them. */
    fun paint(style: Style, drive: Boolean) {
        val on = PropertyFactory.visibility(if (!drive && enabled()) Property.VISIBLE else Property.NONE)
        for (base in listOf(FAR_ID, NEAR_ID)) for ((cls, like) in LOOKS) {
            val l = style.getLayer(id(base, cls)) as? SymbolLayer ?: continue
            val b = style.getLayer(like) as? SymbolLayer ?: continue
            l.setProperties(on)
            // A path's or an alley's name in the ink of the streets', as Google writes it, not in the basemap's path brown.
            val ink = (style.getLayer(if (cls == "service") "highway-name-minor" else like) as? SymbolLayer) ?: b
            runCatching {
                l.setProperties(b.textFont, b.textSize, ink.textColor, ink.textHaloColor, ink.textHaloWidth, b.textLetterSpacing)
                // Paths, alleys and lanes: Google writes them light and small (13 letters were 69 dp wide on its screen).
                if (cls == "service") l.setProperties(PropertyFactory.textFont(arrayOf("Noto Sans Regular")), PropertyFactory.textSize(SMALL_DP), PropertyFactory.textLetterSpacing(0f))
            }
        }
    }

    fun drop(style: Style) { for (base in listOf(FAR_ID, NEAR_ID)) for ((cls, _) in LOOKS) style.getLayer(id(base, cls))?.let { style.removeLayer(it) } }

    /** A layer of the basemap whose names Google's stand in for. */
    fun replaces(id: String) = LOOKS.any { it.second == id }
}
