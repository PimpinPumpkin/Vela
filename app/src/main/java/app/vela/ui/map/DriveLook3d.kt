package app.vela.ui.map

import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue

/**
 * What the 3D drive view (SPEC 4.7c) changes on a loaded style, and changes back: buildings at their full height from z15, roads wider
 * than real, and on the dark modern map a blue ground with brighter roads. Every value is read before it is set and put back
 * when the view ends, so the map is exactly as it was.
 */
internal object DriveLook3d {
    /** The route is drawn as this view's stripe (`routeWidth` and its outline in VelaMapView). */
    @Volatile var route = false

    /** Roads are drawn this much wider than they are, and may grow this much past the usual limits. */
    const val ROAD_SCALE = 1.4
    const val ROAD_CAP_SCALE = 3.0

    /** The route: dp at the drive's zoom, about the same at every zoom, a fifth wider up close; its edge is [ROUTE_EDGE_DP] a side. */
    private const val ROUTE_DP = 11.6f
    const val ROUTE_EDGE_DP = 2.2
    private val ROUTE_STOPS = listOf(10f to 5.6f, 14f to 11f, 16f to ROUTE_DP, 17.5f to ROUTE_DP * 1.2f, 20f to ROUTE_DP * 1.2f)

    fun routeWidth(factor: Double, edge: Boolean): Expression = Expression.interpolate(
        Expression.linear(), Expression.zoom(),
        *ROUTE_STOPS.map { (z, dp) -> Expression.stop(z, ((dp + if (edge) 2 * ROUTE_EDGE_DP else 0.0) * factor).toFloat()) }.toTypedArray(),
    )

    /** The turn arrows shrink with the stripe they lie on. */
    fun arrowScale() = if (route) 0.6 else 1.0

    /** The route's own color and its edge's, by day and by night. */
    fun routeColor(dark: Boolean) = if (dark) "#14DEE0" else "#380CD8"
    fun routeEdge(dark: Boolean) = if (dark) "#065A80" else "#0E0158"

    /** Traffic lights and stop signs, against the usual drive's. */
    const val CONTROLS_SCALE = 1.1f

    private const val BUILDINGS = "building-3d"
    private const val BUILDINGS_FROM = 15f
    private const val ROOF_LIGHT = "#b4b8bc"
    private const val ROOF_DARK = "#42547e"
    private const val ROOF_ALPHA_LIGHT = 0.55f

    /** How see-through the buildings are: by day the streets behind them show. */
    fun buildingAlpha(dark: Boolean) = if (dark) 1f else ROOF_ALPHA_LIGHT

    private val undo = ArrayList<() -> Unit>()
    private var undoStyle: Style? = null

    /** Puts the look on [style]. [recolor]: the dark modern palette, whose colors change too. */
    fun apply(style: Style, dark: Boolean, recolor: Boolean) {
        clear(style)
        undoStyle = style
        (style.getLayer(BUILDINGS) as? FillExtrusionLayer)?.let { l ->
            val from = l.minZoom
            keep(l, l.fillExtrusionHeight, l.fillExtrusionBase, l.fillExtrusionColor, l.fillExtrusionVerticalGradient)
            undo += { l.setMinZoom(from) }
            l.setMinZoom(BUILDINGS_FROM)
            l.setProperties(
                PropertyFactory.fillExtrusionHeight(Expression.get("render_height")),
                PropertyFactory.fillExtrusionBase(Expression.get("render_min_height")),
                PropertyFactory.fillExtrusionColor(if (dark) ROOF_DARK else ROOF_LIGHT),
                PropertyFactory.fillExtrusionVerticalGradient(true),
            )
        }
        val host = StyleHost(style)
        widenStreets(host, ROAD_SCALE, ROAD_CAP_SCALE)
        undo += { widenStreets(host) }
        if (dark && recolor) recolor(style)
    }

    /** Puts everything back as it was. Nothing to do on a style loaded since. */
    fun clear(style: Style) {
        if (undoStyle === style) for (u in undo.asReversed()) runCatching { u() }
        undo.clear()
        undoStyle = null
    }

    private const val LAND = "#1D3A58"
    private const val GREEN = "#004D66"
    private const val WATER = "#002258"
    private const val FREEWAY = "#6888C4"
    private const val STREET = "#6478A8"
    private const val SERVICE = "#4F6390"
    private const val EDGE = "#2C4560"
    private const val EDGE_SERVICE = "#3A4D72"

    private fun recolor(style: Style) {
        (style.getLayer("background") as? BackgroundLayer)?.let { keep(it, it.backgroundColor); it.setProperties(PropertyFactory.backgroundColor(LAND)) }
        fun fill(color: String, vararg ids: String) = ids.forEach { id ->
            (style.getLayer(id) as? FillLayer)?.let { keep(it, it.fillColor); it.setProperties(PropertyFactory.fillColor(color)) }
        }
        fill(WATER, "water")
        fill(GREEN, "park", "landcover_wood", "landcover_grass", "vela-wetland")
        (style.getLayer("building") as? FillLayer)?.let {
            keep(it, it.fillColor, it.fillOutlineColor)
            it.setProperties(PropertyFactory.fillColor("#2F4C72"), PropertyFactory.fillOutlineColor("#40567B"))
        }
        fun line(color: String, ids: List<String>) = ids.flatMap { listOf(it, "$it-1w") }.forEach { id ->
            (style.getLayer(id) as? LineLayer)?.let { keep(it, it.lineColor); it.setProperties(PropertyFactory.lineColor(color)) }
        }
        line(WATER, listOf("waterway_river", "waterway_other", "waterway_tunnel"))
        val kinds = listOf("road", "bridge")
        val freeways = kinds.flatMap { listOf("${it}_motorway", "${it}_motorway_link") }
        val streets = kinds.flatMap { listOf("${it}_trunk_primary", "${it}_secondary_tertiary", "${it}_link") } + listOf("road_minor", "bridge_street")
        val service = kinds.map { "${it}_service_track" }
        line(FREEWAY, freeways)
        line(STREET, streets)
        line(SERVICE, service)
        line(EDGE, (freeways + streets).map { "${it}_casing" })
        line(EDGE_SERVICE, service.map { "${it}_casing" })
    }

    /** Remembers [props] of [layer] for [clear]. An expression is read back as one, or it would be set as plain data. */
    private fun keep(layer: Layer, vararg props: PropertyValue<*>) {
        val was = props.mapNotNull { p ->
            val v: Any = (if (p.isExpression) p.expression else p.value) ?: return@mapNotNull null
            org.maplibre.android.style.layers.PaintPropertyValue(p.name, v)
        }.toTypedArray<PropertyValue<*>>()
        if (was.isNotEmpty()) undo += { layer.setProperties(*was) }
    }
}
