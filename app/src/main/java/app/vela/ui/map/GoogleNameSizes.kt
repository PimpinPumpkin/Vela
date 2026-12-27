package app.vela.ui.map

import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory

/**
 * The sizes Google's app writes city, town and neighborhood names in, sp by map zoom (Google's zoom less one), read off the height of the same
 * names on its screen and on ours, both 720x1604 at 280 dpi. A large city's name is so large that it needs to be placed before the signs and
 * pictures at its point ([MapLayerOrder.namesOnTop]), and it keeps one size from Google's zoom 11 to 13. City, town and village names are
 * written in one dark gray by day and one near white by night, small and large alike.
 */
internal object GoogleNameSizes {
    /** Google's map names a place at its zoom 15 and no longer at its zoom 16: from this map zoom the city and town names are gone. */
    const val UP_TO = 15f

    /** The ink of the letters on Google's screen, by day and by night. */
    const val INK_LIGHT = "#2F3034"
    const val INK_DARK = "#F0F2F5"

    fun ink(style: StyleLayers, color: String) {
        for (id in listOf("label_city_capital", "label_city", "label_town", "label_village")) style.getLayer(id)?.setProperties(PropertyFactory.textColor(color))
    }

    /** By the city's rank, 3 large to 10 small (the basemap's `rank`, and what Google's tiles are read into): up to 3, 4, 5, 6 and over. */
    fun city(): Expression = Expression.interpolate(
        Expression.linear(), Expression.zoom(),
        byRank(4f, 14f, 14f, 11f, 11f), byRank(7f, 18f, 18f, 15f, 12f), byRank(10f, 26f, 15.7f, 15.5f, 12f),
        byRank(12f, 26f, 18.5f, 15.8f, 13.7f), byRank(14f, 22f, 22f, 16f, 16f),
    )

    fun capital(): Expression = curve(4f to 14.5f, 7f to 18f, 10f to 27f, 13f to 26f)

    fun town(): Expression = curve(10f to 12f, 11f to 14f, 12f to 13.7f, 14f to 16f)
    fun hood(): Expression = curve(10f to 8.9f, 11f to 9.1f, 12f to 11f, 14f to 12.7f)

    /** The basemap's own city names, where they stand in for Google's: the same sizes, and of two cities the larger is placed first. */
    fun apply(style: Style) {
        style.getLayer("label_city")?.setProperties(PropertyFactory.textSize(city()), PropertyFactory.symbolSortKey(rankStep(0f, 1f, 2f, 3f)))
        style.getLayer("label_city_capital")?.setProperties(PropertyFactory.textSize(capital()))
        for (id in listOf("label_city_capital", "label_city", "label_town")) style.getLayer(id)?.maxZoom = UP_TO
    }

    private fun rankStep(upTo3: Float, four: Float, five: Float, more: Float): Expression = Expression.step(
        Expression.coalesce(Expression.get("rank"), Expression.literal(10)), Expression.literal(upTo3),
        Expression.stop(4, four), Expression.stop(5, five), Expression.stop(6, more),
    )

    private fun byRank(zoom: Float, upTo3: Float, four: Float, five: Float, more: Float): Expression.Stop = Expression.stop(zoom, rankStep(upTo3, four, five, more))

    private fun curve(vararg at: Pair<Float, Float>): Expression =
        Expression.interpolate(Expression.linear(), Expression.zoom(), *Array(at.size) { Expression.stop(at[it].first, at[it].second) })
}
