package app.vela.ui.map

import app.vela.ui.AppTune
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.HeatmapLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.FeatureCollection
import java.util.WeakHashMap

// MapLibre still computes visible tiles for an empty source. Park its layers below zoom zero
// until feed() supplies data. Changing the zoom range avoids a new layout. Main thread only.
internal object IdleSources {
    private class Sheet {
        // Absent = filled, null = waiting for layers, otherwise the zooms to restore.
        val empty = HashMap<String, List<Pair<String, Float>>?>()
        var layersOf: Map<String, List<String>> = emptyMap()
        var fresh = false

        fun index(style: Style) { layersOf = style.layers.groupBy(::sourceOf) { it.id } }
        fun park(style: Style, id: String) {
            layersOf[id]?.let { empty[id] = style.parkLayers(it) }
        }
    }

    private val sheets = WeakHashMap<Style, Sheet>()

    fun made(style: Style, source: String, empty: Boolean) {
        val sheet = sheets.getOrPut(style) { Sheet() }
        if (empty) {
            sheet.empty[source] = null
            sheet.fresh = true
        } else sheet.empty.remove(source)
    }

    // A source is installed before its layers. Index all the new layers in one pass.
    fun settle(style: Style) {
        val sheet = sheets[style]?.takeIf { it.fresh } ?: return
        sheet.fresh = false
        if (!AppTune.on("idleSources", true)) return
        sheet.index(style)
        for ((id, saved) in sheet.empty) if (saved == null) sheet.park(style, id)
    }

    fun fed(style: Style, source: String, empty: Boolean): Boolean {
        val sheet = sheets.getOrPut(style) { Sheet() }
        if (!empty) {
            sheet.empty.remove(source)?.let(style::restoreLayers)
        } else {
            if (source in sheet.empty) return false
            sheet.empty[source] = null
            if (AppTune.on("idleSources", true)) {
                if (source !in sheet.layersOf) sheet.index(style)
                sheet.park(style, source)
            }
        }
        return true
    }

    private fun sourceOf(l: Layer): String = when (l) {
        is SymbolLayer -> l.sourceId
        is LineLayer -> l.sourceId
        is FillLayer -> l.sourceId
        is CircleLayer -> l.sourceId
        is FillExtrusionLayer -> l.sourceId
        is HeatmapLayer -> l.sourceId
        else -> ""
    }
}

internal fun Style.addFedSource(id: String, options: GeoJsonOptions = GeoJsonOptions(), data: FeatureCollection? = null) {
    addSource(if (data == null) GeoJsonSource(id, options) else GeoJsonSource(id, data, options))
    IdleSources.made(this, id, data?.features().isNullOrEmpty())
}

internal fun Style.feed(id: String, data: FeatureCollection) {
    val source = getSourceAs<GeoJsonSource>(id) ?: return
    if (IdleSources.fed(this, id, data.features().isNullOrEmpty())) source.setGeoJson(data)
}

internal fun Style.parkLayers(ids: List<String>) = ids.mapNotNull { id ->
    val layer = getLayer(id) ?: return@mapNotNull null
    (id to layer.maxZoom).also { layer.maxZoom = -1f }
}

internal fun Style.restoreLayers(saved: List<Pair<String, Float>>) {
    for ((id, max) in saved) getLayer(id)?.maxZoom = max
}
