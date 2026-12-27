package app.vela.ui.map

import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.HillshadeLayer
import org.maplibre.android.style.layers.TransitionOptions

// Zoom-only opacity avoids a new collision pass as details appear (SPEC 6.3).
internal object ZoomFades {
    const val SPAN = 0.4f

    val LABELS = listOf(
        "highway-name-path", "highway-name-minor", "highway-name-major", "waterway_line_label",
        "highway-shield-non-us", "road_shield_us", "highway-shield-us-interstate", "vela-exit-shield",
        "airport", "label_other", "label_village", "label_town",
        "poi_r1", "poi_r7", "poi_r20", "poi_transit", "vela-osm-parking",
        "road_one_way_arrow", "road_one_way_arrow_opposite",
    )
    val FILLS = listOf("vela-wetland", "vela-commercial", "vela-pitch", "aeroway_fill")
    /** Detail fill layers whose features arrive at higher tile zooms with minZoom=0 in the base style. */
    val DETAIL_FILLS = listOf(
        "landuse_pitch" to 13.0f,
        "landuse_track" to 13.0f,
        "landuse_cemetery" to 11.8f,
        "landuse_hospital" to 11.8f,
        "landuse_school" to 11.8f,
        "vela-plaza" to 13.6f,
    )
    val LINES = listOf(
        "vela-trails", "vela-bikeroutes", "aeroway_runway", "aeroway_taxiway",
        "road_service_track", "road_service_track_casing",
        "road_minor", "road_minor_casing",
        "road_link", "road_link-1w", "road_link_casing", "road_link_casing-1w",
        "road_motorway_link", "road_motorway_link-1w",
        "road_motorway_link_casing", "road_motorway_link_casing-1w",
        "bridge_street", "bridge_street_casing",
        "bridge_service_track", "bridge_service_track_casing",
        "bridge_link", "bridge_link-1w", "bridge_link_casing", "bridge_link_casing-1w",
        "tunnel_minor", "tunnel_street_casing",
        "tunnel_service_track", "tunnel_service_track_casing",
        "tunnel_link", "tunnel_link-1w", "tunnel_link_casing", "tunnel_link_casing-1w",
        "road_major_rail", "bridge_major_rail", "tunnel_major_rail",
        "boundary_3",
    )

    fun on(): Boolean = app.vela.ui.AppTune.on("zoomFades", true)

    private fun ramp(from: Float, to: Float, low: Float, high: Float) = Expression.interpolate(
        Expression.linear(), Expression.zoom(), Expression.stop(from, low), Expression.stop(to, high),
    )

    fun rise(from: Float, full: Float = 1f, span: Float = SPAN): Expression =
        if (on()) ramp(from, from + span, 0f, full) else Expression.literal(full)

    // Run after the palette and minZoom changes. A previous fade is already an expression.
    fun apply(style: StyleLayers) {
        if (!on()) return
        for (id in LABELS) {
            val layer = style.getLayer(id) as? SymbolLayer ?: continue
            val z = layer.minZoom
            if (z <= 0f) continue
            val fade = ramp(z, z + SPAN, 0f, 1f)
            layer.setProperties(PropertyFactory.textOpacity(fade), PropertyFactory.iconOpacity(fade))
        }
        fun fill(id: String, from: Float? = null, span: Float = SPAN, start: Float = 0f) {
            val layer = style.getLayer(id) as? FillLayer ?: return
            val z = from ?: layer.minZoom
            val opacity = layer.fillOpacity
            if (z <= 0f || opacity.isExpression) return
            val full = opacity.value ?: 1f
            layer.setProperties(PropertyFactory.fillOpacity(ramp(z, z + span, full * start, full)))
        }
        for (id in FILLS) fill(id)
        for ((id, from) in DETAIL_FILLS) fill(id, from, 0.6f)
        fill("landcover_grass", 10.5f, 1.9f, 0.4f)
        fill("landcover_wood", 10f, 2f, 0.65f)
        (style.getLayer("landuse_residential") as? FillLayer)?.apply {
            val opacity = fillOpacity
            if (!opacity.isExpression && maxZoom in 11.5f..12.5f) {
                maxZoom = 12.6f
                setProperties(PropertyFactory.fillOpacity(ramp(11.4f, 12.4f, opacity.value ?: 1f, 0f)))
            }
        }
        fun line(id: String, from: Float? = null, span: Float = SPAN) {
            val layer = style.getLayer(id) as? LineLayer ?: return
            val z = from ?: layer.minZoom
            val opacity = layer.lineOpacity
            if (z > 0f && !opacity.isExpression) {
                layer.setProperties(PropertyFactory.lineOpacity(ramp(z, z + span, 0f, opacity.value ?: 1f)))
            }
        }
        for (id in LINES) line(id)
        line("waterway_other", 11.6f, 0.6f)
        (style.getLayer(MapLayerOrder.HILLSHADE) as? HillshadeLayer)?.apply {
            hillshadeExaggerationTransition = TransitionOptions(300, 0)
            val ex = hillshadeExaggeration
            if (!ex.isExpression) setProperties(PropertyFactory.hillshadeExaggeration(ramp(15f, 16f, ex.value ?: 0.32f, 0f)))
        }
    }
}
