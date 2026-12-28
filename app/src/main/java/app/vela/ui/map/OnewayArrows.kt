package app.vela.ui.map

import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer

/**
 * How many one-way arrows the map draws, decided per street piece and tile zoom. The basemap splits a downtown
 * one-way street into pieces of about 50 m, each with its own OSM way id, and a line symbol puts an arrow on every
 * piece it fits on. So every [keepEvery]th piece by way id carries one, and [spacingDp] spaces the arrows along a
 * longer piece. Both are fixed for a tile zoom, so an arrow comes or goes only with a whole zoom level.
 */
internal object OnewayArrowDensity {
    const val MIN_ZOOM = 16
    const val MAX_ZOOM = 19
    /** Every Nth street piece carries an arrow, zoom 16 to 19. */
    private val STREET_EVERY = intArrayOf(6, 4, 2, 1)
    /** Arrow to arrow along one piece, dp, zoom 16 to 19. */
    private val SPACING_DP = floatArrayOf(450f, 350f, 300f, 250f)
    /** Motorway and trunk pieces run hundreds of meters, so each keeps its arrow. */
    private val MAJOR_CLASSES = arrayOf<Any>("motorway", "trunk")

    private fun slot(zoom: Int) = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM) - MIN_ZOOM
    fun keepEvery(zoom: Int): Int = STREET_EVERY[slot(zoom)]
    fun spacingDp(zoom: Int): Float = SPACING_DP[slot(zoom)]

    /** The basemap's feature id is the OSM way id times ten plus a type digit; a piece with no id is kept. */
    fun keeps(featureId: Long?, every: Int): Boolean = every <= 1 || featureId == null || Math.floorMod(featureId / 10, every.toLong()) == 0L

    /** Gives the style's arrow layers the rule, once for each style: each keeps its own picture, turn and filter. */
    fun apply(style: Style) {
        val way = Expression.floor(Expression.division(Expression.toNumber(Expression.coalesce(Expression.id(), Expression.literal(0))), Expression.literal(10)))
        val major = Expression.`in`(Expression.get("class"), Expression.literal(MAJOR_CLASSES))
        val zooms = (MIN_ZOOM + 1)..MAX_ZOOM
        val spacing = Expression.step(Expression.zoom(), Expression.literal(spacingDp(MIN_ZOOM)), *zooms.map { Expression.stop(it, spacingDp(it)) }.toTypedArray())
        for (id in MapLayerOrder.ONE_WAY_ARROWS) {
            val layer = style.getLayer(id) as? SymbolLayer ?: continue
            // A constant picture only: an expression is this rule, set already.
            val picture = layer.iconImage.takeIf { it.isValue }?.value ?: continue
            fun at(zoom: Int): Expression = keepEvery(zoom).let { n ->
                if (n <= 1) Expression.literal(picture) else Expression.switchCase(
                    Expression.any(major, Expression.eq(Expression.mod(way, Expression.literal(n)), Expression.literal(0))), Expression.literal(picture),
                    Expression.literal(""),
                )
            }
            val image = Expression.step(Expression.zoom(), at(MIN_ZOOM), *zooms.map { Expression.stop(it, at(it)) }.toTypedArray())
            layer.setProperties(PropertyFactory.iconImage(image), PropertyFactory.symbolSpacing(spacing))
        }
    }
}
