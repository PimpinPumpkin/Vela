package app.vela.ui.map

import org.maplibre.android.style.expressions.Expression

/**
 * The sizes Google's app writes towns and neighborhoods in, sp by map zoom (Google's zoom less one), read off the height of the same names on
 * its screen and on ours, both 720x1604 at 280 dpi. Cities keep the basemap's size: in Google's, a large city's name is so much larger that
 * MapLibre left it out where a sign or a picture stands at its point.
 */
internal object GoogleNameSizes {
    fun town(): Expression = curve(10f to 12f, 11f to 14f, 12f to 13.7f, 14f to 16f)
    fun hood(): Expression = curve(10f to 8.9f, 11f to 9.1f, 12f to 11f, 14f to 12.7f)

    private fun curve(vararg at: Pair<Float, Float>): Expression =
        Expression.interpolate(Expression.linear(), Expression.zoom(), *Array(at.size) { Expression.stop(at[it].first, at[it].second) })
}
