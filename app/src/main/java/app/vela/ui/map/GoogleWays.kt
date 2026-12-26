package app.vela.ui.map

import app.vela.core.gtiles.GAreaJson
import app.vela.ui.AppTune
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer

/**
 * Google's names of waters along their course, and its railways, ferry lines and footpaths, drawn with its ground from the same tiles (tile zoom under 17).
 * The names of waters are on. Of the lines, Google's screen leaves out some that its tiles hold (an Iowa railway at its zoom 11) and the tiles lack some it
 * shows (ferries in New York), so rails, ferries and paths stay the basemap's, but for Japan's railways: its tiles give those numbers of their own.
 * Dials: `googleWays` 1 draws all the lines, `googleRailJp` 0 leaves Japan's to the basemap, `googleWaterNames` 0 the names.
 */
internal object GoogleWays {
    /** Railways, ferries and paths. */
    fun lines(): Boolean = AppTune.on("googleWays", false)
    /** Japan's railways alone ([GAreaJson.RAIL_THIN] and on): the basemap's rails go only where these came. */
    fun japan(): Boolean = AppTune.on("googleRailJp", true)
    private val JAPAN = listOf(GAreaJson.RAIL_THIN, GAreaJson.RAIL_JP, GAreaJson.RAIL_FAST)
    private fun draws(kind: String) = lines() || japan() && kind in JAPAN
    fun names(): Boolean = AppTune.on("googleWaterNames", true)
    /** The kinds of the level on the map: the basemap's lines go only where Google's of that sort came out of its tiles. */
    private var came: Set<String> = emptySet()

    private const val PFX = "vela-gway-"
    private const val TIE = "vela-gway-tie"
    private const val NAME = "vela-gway-name"
    private const val BASE_NAME = "waterway_line_label"
    private val STRIPED = listOf(GAreaJson.RAIL_JP, GAreaJson.RAIL_FAST)
    private val LINES = listOf(GAreaJson.RAIL, GAreaJson.RAIL_THIN, GAreaJson.RAIL_JP, GAreaJson.RAIL_FAST, GAreaJson.FERRY, GAreaJson.TRAIL, GAreaJson.PATH, GAreaJson.WALK, GAreaJson.WALK_CLOSE)
    private fun stripes(kind: String) = id(kind) + "-d"
    private fun id(kind: String) = PFX + kind.lowercase()
    private fun of(kind: String) = Expression.eq(Expression.get("c"), Expression.literal(kind))

    /** Google's zoom [z] is the map's z - 1: rails and ferries from Google's 10, paths from 11, plain walks from 14 and 15. */
    private fun from(kind: String) = when (kind) {
        GAreaJson.RAIL, GAreaJson.RAIL_THIN, GAreaJson.RAIL_JP, GAreaJson.RAIL_FAST, GAreaJson.FERRY -> 9f
        GAreaJson.TRAIL, GAreaJson.PATH -> 10f
        GAreaJson.WALK -> 13f
        else -> 14f
    }

    private fun steps(vararg at: Pair<Float, Float>): Expression =
        Expression.step(Expression.zoom(), Expression.literal(at[0].second), *at.drop(1).map { Expression.stop(it.first, it.second) }.toTypedArray())

    private fun width(kind: String): Expression = when (kind) {
        GAreaJson.RAIL, GAreaJson.FERRY -> Expression.literal(0.75f)
        GAreaJson.RAIL_THIN -> steps(0f to 0.5f, 15f to 1f)
        GAreaJson.RAIL_JP, GAreaJson.RAIL_FAST -> Expression.literal(1f)
        GAreaJson.TRAIL -> steps(0f to 1f, 13f to 0.5f)
        GAreaJson.PATH -> steps(0f to 0.5f, 12f to 0.625f, 13f to 0.5f, 15f to 0.875f)
        GAreaJson.WALK -> steps(0f to 0.375f, 14f to 1f, 15f to 2f)
        else -> steps(0f to 0.75f, 15f to 1f)
    }

    fun install(style: Style, source: String, dark: Boolean, kinds: Set<String>) {
        came = kinds
        val anchor = style.layers.firstOrNull { it.id.startsWith("tunnel_") || it.id.startsWith("road_") }?.id ?: return
        for (kind in LINES) if (draws(kind) && kind in kinds && style.getLayer(id(kind)) == null) {
            val l = LineLayer(id(kind), source).ofMade()
            l.setFilter(of(kind))
            l.minZoom = from(kind)
            l.setProperties(PropertyFactory.lineWidth(width(kind)), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND))
            // Google's dashes, 3 to 1 for a ferry and 2 to 1 for a trail, in line widths.
            if (kind == GAreaJson.FERRY) l.setProperties(PropertyFactory.lineDasharray(arrayOf(3f, 1f)))
            if (kind == GAreaJson.TRAIL) l.setProperties(PropertyFactory.lineDasharray(arrayOf(2f, 1f)))
            style.addLayerBelow(l, anchor)
        }
        // Japan's two main kinds: a line with light stripes over it.
        for (kind in STRIPED) if (draws(kind) && style.getLayer(id(kind)) != null && style.getLayer(stripes(kind)) == null) {
            val l = LineLayer(stripes(kind), source).ofMade()
            l.setFilter(of(kind))
            l.minZoom = from(kind)
            l.setProperties(PropertyFactory.lineWidth(steps(0f to 1.5f, 13f to 2f)), PropertyFactory.lineDasharray(arrayOf(2.5f, 2.5f)))
            style.addLayerAbove(l, id(kind))
        }
        // The cross ties of a railway from Google's zoom 14.
        if (lines() && style.getLayer(id(GAreaJson.RAIL)) != null && style.getLayer(TIE) == null) {
            val l = LineLayer(TIE, source).ofMade()
            l.setFilter(of(GAreaJson.RAIL))
            l.minZoom = 13f
            l.setProperties(PropertyFactory.lineWidth(4f), PropertyFactory.lineDasharray(arrayOf(0.26f, 3.77f)))
            style.addLayerBelow(l, id(GAreaJson.RAIL))
        }
        if (names() && GAreaJson.WATER_NAME in kinds && style.getLayer(NAME) == null) {
            val l = SymbolLayer(NAME, source).ofMade()
            l.setFilter(of(GAreaJson.WATER_NAME))
            l.minZoom = 9f
            l.setProperties(PropertyFactory.textField(Expression.get("n")), PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")), PropertyFactory.textSize(12f), PropertyFactory.textMaxAngle(30f), PropertyFactory.symbolSpacing(400f))
            if (style.getLayer(BASE_NAME) != null) style.addLayerAbove(l, BASE_NAME) else style.addLayer(l)
        }
        paint(style, dark)
    }

    fun paint(style: Style, dark: Boolean) {
        fun ink(kind: String, day: String, night: String) { style.getLayer(id(kind))?.setProperties(PropertyFactory.lineColor(if (dark) night else day)) }
        ink(GAreaJson.RAIL, "#DADCE0", "#444F6F")
        style.getLayer(TIE)?.setProperties(PropertyFactory.lineColor(if (dark) "#444F6F" else "#E8EAED"))
        ink(GAreaJson.RAIL_THIN, "#181717", "#3F4D61")
        ink(GAreaJson.RAIL_JP, "#A0A0A0", "#191A1C")
        ink(GAreaJson.RAIL_FAST, "#148CA0", "#191A1C")
        style.getLayer(stripes(GAreaJson.RAIL_JP))?.setProperties(PropertyFactory.lineColor(if (dark) "#90A4AE" else "#DEE2E6"))
        style.getLayer(stripes(GAreaJson.RAIL_FAST))?.setProperties(PropertyFactory.lineColor(if (dark) "#147A8D" else "#FFFFFF"))
        ink(GAreaJson.FERRY, "#51C2E1", "#44608B")
        ink(GAreaJson.TRAIL, "#75C7AC", "#1D7C54")
        ink(GAreaJson.PATH, "#95DABD", "#196356")
        ink(GAreaJson.WALK, "#CFD9E3", "#253546")
        ink(GAreaJson.WALK_CLOSE, "#CFD9E3", "#253546")
        // The names wear what the basemap's own wear under this palette: its face, its ink and its halo.
        val name = style.getLayer(NAME) as? SymbolLayer ?: return
        val base = style.getLayer(BASE_NAME) as? SymbolLayer ?: return
        runCatching { name.setProperties(*arrayOf(base.textFont, base.textSize, base.textColor, base.textHaloColor, base.textHaloWidth, base.textLetterSpacing).map(::worn).toTypedArray()) }
    }

    fun drop(style: Style) { for (l in STRIPED.map(::stripes) + LINES.map(::id) + TIE + NAME) style.getLayer(l)?.let { style.removeLayer(it) }; came = emptySet() }

    /** A layer of the basemap whose things Google's tiles brought: it goes off where Google's ground stands. */
    fun replaces(id: String): Boolean {
        if (id == BASE_NAME) return names() && GAreaJson.WATER_NAME in came
        val basemap = (id.startsWith("road_") || id.startsWith("bridge_") || id.startsWith("tunnel_")) && "vela" !in id
        if (!lines()) return japan() && basemap && "rail" in id && JAPAN.any { it in came }
        val rail = came.any { it.startsWith(GAreaJson.RAIL) }
        val foot = GAreaJson.PATH in came || GAreaJson.TRAIL in came || GAreaJson.WALK in came
        return basemap && ("rail" in id && rail || "_path_" in id && foot) || (id == "vela-ferry" || id == "vela-ferry-name") && GAreaJson.FERRY in came
    }
}
