package app.vela.ui.map

import app.vela.core.gtiles.GRoad
import app.vela.ui.AppTune
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory

/**
 * Google's own roads from map zoom 9 to 15.5, where its tiles carry them as lines ([GRoad]), in two layers: all outlines, all surfaces. The basemap has some
 * thirty layers for the same roads, by class, bridge and tunnel, each a draw call in every tile. [GoogleAreas] reads them with the ground's tiles; once they
 * stand and fill the screen it switches the basemap's road lines off ([replaces]). Paths, rails and one-way arrows stay the basemap's.
 *
 * Widths are Google's ([GRoad]), colors Vela's own for the same classes, so nothing changes its color when one set gives way to the other. The two modern
 * palettes only, and not in a drive.
 */
internal object GoogleRoads {
    private const val CASE = "bridge_vela-r-case"
    private const val FILL = "bridge_vela-r-fill"
    /** The basemap's last road surface; rails and paths on bridges lie over it. */
    private const val ANCHOR = "bridge_motorway"
    /** The first and the last zoom they are drawn at. From [UNTIL] the tiles behind are coarser than the map and lack small streets. */
    val FROM = GoogleAreasPlan.MIN_ZOOM.toFloat()
    const val UNTIL = 15.5f
    /** Where the zooms of the close tables begin. */
    private const val NEAR = 13f
    /** The map zoom of the first entry of the far tables (Google's 5). */
    private const val FAR_FIRST = 4f

    fun enabled(amoled: Boolean) = !amoled && !app.vela.ui.MapColors.classic() && AppTune.on("googleRoadsFar", true)

    fun install(style: Style, src: String, dark: Boolean, amoled: Boolean, drive: Boolean) {
        if (style.getLayer(ANCHOR) == null || !enabled(amoled)) return
        for ((id, under) in listOf(CASE to ANCHOR, FILL to CASE)) if (style.getLayer(id) == null) {
            val l = LineLayer(id, src).ofMade()
            l.setFilter(Expression.any(*GRoad.entries.map { Expression.eq(Expression.get("c"), Expression.literal(it.key)) }.toTypedArray()))
            l.minZoom = FROM; l.maxZoom = UNTIL
            l.setProperties(PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND), PropertyFactory.lineSortKey(each { Expression.literal(it.ordinal) }),
                PropertyFactory.lineWidth(width { fill, edge -> if (id == FILL) fill else if (edge == 0) 0 else fill + edge }))
            style.addLayerAbove(l, under)
        }
        paint(style, dark, amoled, drive)
    }

    fun stands(style: Style) = style.getLayer(FILL) != null

    fun paint(style: Style, dark: Boolean, amoled: Boolean, drive: Boolean) {
        if (!stands(style)) return
        val on = PropertyFactory.visibility(if (!drive && enabled(amoled)) Property.VISIBLE else Property.NONE)
        style.getLayer(FILL)?.setProperties(on, PropertyFactory.lineColor(ink({ farInk(it, dark) }) { k, z -> Ramps.at(surface(k, dark), z) or (0xFF shl 24) }))
        // Google's own, by its style table: by day the main roads have a darker edge than the streets.
        style.getLayer(CASE)?.setProperties(on, PropertyFactory.lineColor(ink({ farEdge(it, dark) }) { k, _ ->
            val rgb = when {
                dark -> if (k >= GRoad.TUNNEL) 0x131B27 else 0x06080C
                k >= GRoad.TUNNEL -> 0x7090B2
                k == GRoad.PRIVATE -> 0x9CA5B4
                k >= GRoad.MAIN_FAINT -> 0xBDC8D0
                else -> 0xC7D0D7
            }
            rgb or ((if (k == GRoad.PRIVATE) 0x4D else 0xFF) shl 24)
        }))
    }

    fun drop(style: Style) { for (id in listOf(FILL, CASE)) style.getLayer(id)?.let { style.removeLayer(it) } }

    /** A line layer of the basemap that these take the place of. */
    fun replaces(id: String): Boolean = (id.startsWith("road_") || id.startsWith("bridge_") || id.startsWith("tunnel_")) && "vela" !in id &&
        "rail" !in id && "path" !in id && "area" !in id && "arrow" !in id

    private fun surface(k: GRoad, dark: Boolean): Ramp = when (k) {
        GRoad.FREEWAY, GRoad.HIGHWAY, GRoad.HIGHWAY_DIM, GRoad.HIGHWAY_SLIM -> listOf(NEAR to if (dark) DarkGround.HIGHWAY else "#8BA5C1")
        GRoad.EXPRESS -> if (dark) listOf(NEAR to "#4A6B96") else listOf(NEAR to "#8BA5C1", 14f to "#7090B2")
        GRoad.TUNNEL -> listOf(NEAR to if (dark) "#21323F" else "#D8E0E7")
        GRoad.MAIN, GRoad.MAIN_FAINT, GRoad.MAJOR, GRoad.MAJOR_EDGED -> if (dark) listOf(NEAR to DarkGround.STREET) else LightGround.PRIMARY
        GRoad.LESSER -> if (dark) listOf(NEAR to "#2E3E4E", 14f to DarkGround.STREET) else LightGround.MIDDLE
        GRoad.LOCAL -> if (dark) FAINT + (14f to DarkGround.STREET) else LightGround.MINOR
        GRoad.LOCAL_JAPAN -> if (dark) listOf(NEAR to "#3A4A5E", 14f to "#2E425A") else LightGround.MINOR
        GRoad.PRIVATE -> if (dark) FAINT + (14f to "#28394C") else LightGround.SERVICE
    }

    /** The smallest streets at Google's zoom 14, off its screen: its style table says #3C4D62, a line of half a dp comes out darker there than here. */
    private val FAINT = listOf(NEAR to "#2A3A4E")

    /** Google's surfaces at its zoom 5 to 13, out of its style table and, where that is not what one sees, off its screen (Dec 25 2026); the last one goes on. The faint main roads and the smaller streets by night off its screen, where
     *  they are darker than a meadow, not lighter (Davis). Its freeways by day are halfway to the next zoom's at 13 (day pairs). */
    private fun farInk(k: GRoad, dark: Boolean): List<String> = when (k) {
        GRoad.FREEWAY, GRoad.HIGHWAY, GRoad.EXPRESS -> if (dark) listOf("#995D7FA2", "#995D7FA2", "#D95D7FA2", "#5D7FA2", "#5D7FA2", "#47688A")
            else listOf("#4D8FACE4", "#4D8FACE4", "#998FACE4", "#ABBCD6", "#96A8CA", "#8EA2C2", "#8094BA", "#ABBCD6", "#9BB0CB")
        GRoad.HIGHWAY_DIM -> if (dark) listOf("#4D27303F", "#4D27303F", "#9927303F", "#27303F", "#27303F", "#405D82")
            else listOf("#4D8FACE4", "#4D8FACE4", "#998FACE4", "#ABBCD6", "#96A8CA", "#8EA2C2", "#8094BA", "#ABBCD6", "#9BB0CB")
        GRoad.HIGHWAY_SLIM -> if (dark) listOf("#27303F", "#27303F", "#27303F", "#5D7FA2", "#5D7FA2", "#47688A")
            else listOf("#A8BCDB", "#A8BCDB", "#A8BCDB", "#A8BCDB", "#A8BCDB", "#A8BCDB", "#A8BCDB", "#ABBCD6", "#9BB0CB")
        GRoad.TUNNEL -> if (dark) listOf("#21323F") else from9("#B4BBC9", "#B4BBC9", "#B4BBC9", "#B4BBC9", "#D8E0E7")
        GRoad.MAJOR_EDGED -> if (dark) from9("#803C4D62", "#3C4D62", "#3C4D62", "#3C4D62", "#3E526E") else from9("#808FA0BC", "#8FA0BC", "#8FA0BC", "#CFD9E3")
        GRoad.MAJOR -> if (dark) from9("#3C4D62", "#3C4D62", "#3C4D62", "#3C4D62", "#3E526E") else from9("#D6DEE6", "#D6DEE6", "#D6DEE6", "#D6DEE6", "#D8E0E7")
        GRoad.MAIN_FAINT -> if (dark) from9("#4D28394C", "#1A3242", "#1A3242", "#203646", "#2A3242") else from9("#4DA8BCDB", "#808595B0", "#808595B0", "#338595B0", "#CCD7E0")
        GRoad.MAIN -> if (dark) from9("#28394C", "#28394C", "#28394C", "#28394C", "#2E425A") else from9("#D6DEE6", "#D6DEE6", "#D6DEE6", "#D6DEE6", "#D8E0E7")
        GRoad.PRIVATE -> listOf(if (dark) "#28394C" else "#CFD9E3")
        else -> if (dark) from9("#1A2E3E", "#1A2E3E", "#1A2E3E", "#1A2E3E", "#1E303F") else listOf("#D8E0E7")
    }
    /** The first of [c] up to zoom 9, then one for each. */
    private fun from9(vararg c: String): List<String> = List(4) { c[0] } + c

    /** As [farInk], the outlines. */
    private fun farEdge(k: GRoad, dark: Boolean): List<String> = when (k) {
        GRoad.FREEWAY -> if (dark) from9("#8027303F", "#80131B27") else listOf("#677BAA")
        GRoad.TUNNEL -> if (dark) listOf("#80141B29") else from9("#80B4BBC9", "#80B4BBC9", "#80B4BBC9", "#80B4BBC9", "#80C7D0D7")
        GRoad.HIGHWAY, GRoad.HIGHWAY_DIM, GRoad.EXPRESS -> if (dark) listOf("#4D27303F", "#4D27303F", "#9927303F", "#27303F", "#27303F", "#131B27") else listOf("#4D677BAA", "#4D677BAA", "#99677BAA", "#677BAA")
        GRoad.HIGHWAY_SLIM -> if (dark) from9("#27303F", "#131B27") else from9("#A8BCDB", "#A8BCDB", "#A8BCDB", "#677BAA")
        GRoad.MAJOR_EDGED -> listOf(if (dark) "#06080C" else "#8595B0")
        GRoad.MAIN_FAINT -> listOf(if (dark) "#B306080C" else "#C7D0D7")
        else -> listOf(if (dark) "#06080C" else "#C7D0D7")
    }

    /** [value] by road class. */
    private fun each(value: (GRoad) -> Expression): Expression = Expression.match(Expression.get("c"), value(GRoad.LOCAL),
        *GRoad.entries.filter { it != GRoad.LOCAL }.map { Expression.stop(it.key, value(it)) }.toTypedArray())

    /** Eighths of a dp at Google's zooms, one more than the map's. */
    private fun width(eighths: (Int, Int) -> Int): Expression = Expression.interpolate(Expression.exponential(2f), Expression.zoom(),
        *((0..8).map { i -> Expression.stop(FAR_FIRST + i, each { Expression.literal(eighths(it.farFill[i], it.farEdge[i]) / 8f) }) } +
            (0..3).map { i -> Expression.stop(NEAR + i, each { Expression.literal(eighths(it.fill[i], it.edge[i]) / 8f) }) }).toTypedArray())

    private fun ink(further: (GRoad) -> List<String>, at: (GRoad, Float) -> Int): Expression = Expression.interpolate(Expression.linear(), Expression.zoom(),
        *((0..8).map { i -> Expression.stop(FAR_FIRST + i, each { k -> further(k).let { c -> Expression.color(android.graphics.Color.parseColor(c[minOf(i, c.size - 1)])) } }) } +
            listOf(NEAR, 14f, 15f, UNTIL).map { z -> Expression.stop(z, each { Expression.color(at(it, z)) }) }).toTypedArray())
}
