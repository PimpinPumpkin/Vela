package app.vela.ui

import app.vela.ui.map.ensureEmptyGeoJson
import app.vela.ui.map.emptyKeepingGeoJson
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

/** Every source and layer id the live vehicles and the focus mode own, in one place. */
internal object VehicleIds {
    // Vehicles: one point source (dots, sprites, labels, halo, arrow, tap targets) and two polygon sources.
    const val SRC = "vela-live-vehicles-src"
    const val FLAT_SRC = "vela-live-vshape-flat-src"
    const val SOLID_SRC = "vela-live-vshape-solid-src"
    const val SHAPE_FILL = "vela-live-vshape-fill"
    const val SHAPE_LINE = "vela-live-vshape-line"
    const val SHAPE_BODY = "vela-live-vshape-body"
    const val SHAPE_ROOF = "vela-live-vshape-roof"
    const val DOT = "vela-live-vehicles"
    const val SPRITE = "vela-live-vehicles-sprite"
    const val HIT = "vela-live-vehicles-hit"
    const val HALO = "vela-live-focus-halo"
    const val LABEL = "vela-live-vehicles-label"
    const val FOCUS_LABEL = "vela-live-focus-label"
    const val ARROW = "vela-live-focus-arrow"
    // Focus route: one line source and one stop source.
    const val FOCUS_LINE_SRC = "vela-live-focus-line-src"
    const val FOCUS_STOP_SRC = "vela-live-focus-stop-src"
    const val FOCUS_CASING = "vela-live-focus-casing"
    const val FOCUS_BEHIND = "vela-live-focus-behind"
    const val FOCUS_AHEAD = "vela-live-focus-ahead"
    const val FOCUS_TRAIL = "vela-live-focus-trail"
    const val FOCUS_STOPS = "vela-live-focus-stops"
    const val FOCUS_STOP_LABELS = "vela-live-focus-stop-labels"
    // Cyber focus style (CyberFocusLayers.kt): the dim with its corridor cut out, the ghost route, the neon route, the light packets.
    const val CYBER_DIM_SRC = "vela-live-cyber-dim-src"
    const val CYBER_PACKET_SRC = "vela-live-cyber-packet-src"
    const val CYBER_DIM = "vela-live-cyber-dim"
    const val CYBER_GHOST = "vela-live-cyber-ghost"
    const val CYBER_GLOW = "vela-live-cyber-glow"
    const val CYBER_CORE = "vela-live-cyber-core"
    const val CYBER_CENTER = "vela-live-cyber-center"
    const val CYBER_PACKET_GLOW = "vela-live-cyber-packet-glow"
    const val CYBER_PACKET_CORE = "vela-live-cyber-packet-core"

    /** Vehicle layers, bottom to top. */
    val VEHICLE_LAYERS = listOf(SHAPE_FILL, SHAPE_LINE, SHAPE_BODY, SHAPE_ROOF, DOT, SPRITE, HIT, HALO, LABEL, FOCUS_LABEL, ARROW)
    /** Focus route layers, bottom to top; all sit under [SHAPE_FILL]. */
    val FOCUS_LAYERS = listOf(FOCUS_CASING, FOCUS_BEHIND, FOCUS_AHEAD, FOCUS_TRAIL, FOCUS_STOPS, FOCUS_STOP_LABELS)
    /** Cyber route layers (bottom to top), under [SHAPE_FILL] like the focus layers; [CYBER_PACKET_LAYERS] sit above the stops. */
    val CYBER_LINE_LAYERS = listOf(CYBER_DIM, CYBER_GHOST, CYBER_GLOW, CYBER_CORE, CYBER_CENTER)
    val CYBER_PACKET_LAYERS = listOf(CYBER_PACKET_GLOW, CYBER_PACKET_CORE)
    /** The layers a tap on a vehicle can hit. */
    val TAP_LAYERS = arrayOf(DOT, SPRITE, HIT, LABEL)
    const val HALO_RADIUS_DP = 26f
}

/** Creates and removes the live-vehicle layers. */
internal object VehicleLayers {
    private fun g(k: String) = Expression.get(k)
    private fun lit(v: Float) = Expression.literal(v)
    private fun dimOp(on: Float = 1f, dim: Float = 0.35f) = Expression.switchCase(g("dim"), lit(dim), lit(on))

    fun remove(style: Style) {
        for (id in VehicleIds.VEHICLE_LAYERS.asReversed()) runCatching { style.removeLayer(id) }
        // The sources stay (emptied): a removed source may still have a setGeoJson in flight, and its completion then crashes the main thread.
        for (id in listOf(VehicleIds.SRC, VehicleIds.FLAT_SRC, VehicleIds.SOLID_SRC)) style.emptyKeepingGeoJson(id)
    }


    private fun add(style: Style, layer: org.maplibre.android.style.layers.Layer, below: String?) {
        if (below != null && style.getLayer(below) != null) style.addLayerBelow(layer, below) else style.addLayer(layer)
    }

    fun install(style: Style, belowLayerId: String?, vehicleStyle: Boolean) {
        remove(style)
        style.ensureEmptyGeoJson(VehicleIds.SRC)
        style.ensureEmptyGeoJson(VehicleIds.FLAT_SRC)
        style.ensureEmptyGeoJson(VehicleIds.SOLID_SRC)
        val below = belowLayerId

        // Footprints at street zoom: flat fill plus outline, and (tilted map) solid vehicles as extrusions.
        add(style, FillLayer(VehicleIds.SHAPE_FILL, VehicleIds.FLAT_SRC).withProperties(
            PropertyFactory.fillColor(Expression.toColor(g("c"))),
            PropertyFactory.fillOpacity(Expression.switchCase(g("hollow"), dimOp(0.14f, 0.05f), dimOp())),
            PropertyFactory.fillAntialias(true),
        ), below)
        add(style, LineLayer(VehicleIds.SHAPE_LINE, VehicleIds.FLAT_SRC).withProperties(
            PropertyFactory.lineColor(Expression.switchCase(g("hollow"), Expression.toColor(g("c")), Expression.color(android.graphics.Color.WHITE))),
            PropertyFactory.lineWidth(Expression.switchCase(g("sel"), lit(2.4f), Expression.switchCase(g("hollow"), lit(1.7f), lit(1f)))),
            PropertyFactory.lineOpacity(dimOp()),
        ), below)
        add(style, FillExtrusionLayer(VehicleIds.SHAPE_BODY, VehicleIds.SOLID_SRC).withProperties(
            PropertyFactory.fillExtrusionColor(Expression.toColor(g("c"))),
            PropertyFactory.fillExtrusionHeight(g("hb")),
            PropertyFactory.fillExtrusionBase(0f),
            PropertyFactory.fillExtrusionOpacity(1f),
            PropertyFactory.fillExtrusionVerticalGradient(true),
        ), below)
        add(style, FillExtrusionLayer(VehicleIds.SHAPE_ROOF, VehicleIds.SOLID_SRC).withProperties(
            PropertyFactory.fillExtrusionColor(Expression.toColor(g("cl"))),
            PropertyFactory.fillExtrusionHeight(g("h")),
            PropertyFactory.fillExtrusionBase(g("hb")),
            PropertyFactory.fillExtrusionOpacity(1f),
            PropertyFactory.fillExtrusionVerticalGradient(true),
        ), below)

        // Dots: every vehicle at low zoom, and the whole dot style. Solid = live, hollow ring = timetable only.
        fun radius(rail: Float, bus: Float) = Expression.switchCase(g("sel"), lit(rail * 1.3f), Expression.switchCase(g("rail"), lit(rail), lit(bus)))
        add(style, CircleLayer(VehicleIds.DOT, VehicleIds.SRC).withProperties(
            PropertyFactory.circleColor(Expression.switchCase(g("live"), Expression.toColor(g("color")), Expression.color(android.graphics.Color.WHITE))),
            PropertyFactory.circleRadius(
                Expression.interpolate(
                    Expression.linear(), Expression.zoom(),
                    Expression.stop(11, radius(4.5f, 3f)),
                    Expression.stop(15, radius(9f, 7f)),
                ),
            ),
            PropertyFactory.circleStrokeColor(Expression.switchCase(g("live"), Expression.color(android.graphics.Color.WHITE), Expression.toColor(g("color")))),
            PropertyFactory.circleStrokeWidth(Expression.switchCase(g("live"), lit(1.5f), lit(2.6f))),
            PropertyFactory.circleOpacity(dimOp()),
            PropertyFactory.circleStrokeOpacity(dimOp()),
            PropertyFactory.circlePitchAlignment("map"),
        ).also { it.setFilter(g("dot")) }, below)

        // Flat sprites, lying on the map and turned to the heading.
        add(style, SymbolLayer(VehicleIds.SPRITE, VehicleIds.SRC).withProperties(
            PropertyFactory.iconImage(g("img")),
            PropertyFactory.iconSize(
                Expression.interpolate(
                    Expression.linear(), Expression.zoom(),
                    Expression.stop(12.5, 0.45f), Expression.stop(15.5, 0.75f), Expression.stop(19, 1.1f),
                ),
            ),
            PropertyFactory.iconRotate(g("hd")),
            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconOpacity(dimOp()),
            PropertyFactory.symbolSortKey(g("sk")),
        ).also { it.setFilter(g("spr")) }, below)

        // Tap target for footprint vehicles (which draw no point): nearly clear.
        add(style, CircleLayer(VehicleIds.HIT, VehicleIds.SRC).withProperties(
            PropertyFactory.circleColor("#000000"),
            PropertyFactory.circleRadius(14f),
            PropertyFactory.circleOpacity(0.01f),
            PropertyFactory.circlePitchAlignment("viewport"),
        ).also { it.setFilter(g("shape")) }, below)

        // Focus: a soft ring in the line color under the picked vehicle.
        add(style, CircleLayer(VehicleIds.HALO, VehicleIds.SRC).withProperties(
            PropertyFactory.circleColor(Expression.toColor(g("color"))),
            PropertyFactory.circleRadius(VehicleIds.HALO_RADIUS_DP),
            PropertyFactory.circleOpacity(0.18f),
            PropertyFactory.circleStrokeColor(Expression.toColor(g("color"))),
            PropertyFactory.circleStrokeWidth(1.2f),
            PropertyFactory.circleStrokeOpacity(0.55f),
            PropertyFactory.circlePitchAlignment("map"),
        ).also { it.setFilter(g("sel")) }, below)

        // Line number: a badge (text on a halo in the line color) with vehicle drawing from z14, plain colored text with dots from z13.
        val label = SymbolLayer(VehicleIds.LABEL, VehicleIds.SRC).withProperties(
            PropertyFactory.textField(g("label")),
            PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
            PropertyFactory.textSize(11f),
            if (vehicleStyle) PropertyFactory.textColor(Expression.toColor(g("tc"))) else PropertyFactory.textColor(Expression.toColor(g("color"))),
            if (vehicleStyle) PropertyFactory.textHaloColor(Expression.toColor(g("color"))) else PropertyFactory.textHaloColor("#FFFFFF"),
            PropertyFactory.textHaloWidth(if (vehicleStyle) 2.4f else 1.6f),
            PropertyFactory.textOffset(arrayOf(0f, if (vehicleStyle) -1.6f else -1.3f)),
            PropertyFactory.textAllowOverlap(false),
            PropertyFactory.textOpacity(dimOp()),
        ).also { it.setFilter(Expression.not(g("sel"))) }
        label.minZoom = if (vehicleStyle) 14f else 13f
        add(style, label, below)
        add(style, SymbolLayer(VehicleIds.FOCUS_LABEL, VehicleIds.SRC).withProperties(
            PropertyFactory.textField(g("label")),
            PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
            PropertyFactory.textSize(13.5f),
            PropertyFactory.textColor(Expression.toColor(g("tc"))),
            PropertyFactory.textHaloColor(Expression.toColor(g("color"))),
            PropertyFactory.textHaloWidth(3.2f),
            // Above the heading arrow, which stands on the 26 dp ring (16 dp tall): the two never share pixels.
            PropertyFactory.textOffset(arrayOf(0f, -3.7f)),
            PropertyFactory.textAllowOverlap(true),
            PropertyFactory.textIgnorePlacement(true),
        ).also { it.setFilter(g("sel")) }, below)

        // Focus: a white arrow on the ring pointing along the heading.
        add(style, SymbolLayer(VehicleIds.ARROW, VehicleIds.SRC).withProperties(
            PropertyFactory.iconImage(VehicleSprites.ARROW),
            PropertyFactory.iconRotate(g("hd")),
            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
            PropertyFactory.iconOffset(arrayOf(0f, -VehicleIds.HALO_RADIUS_DP)),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        ).also { it.setFilter(g("sel")) }, below)
    }
}
