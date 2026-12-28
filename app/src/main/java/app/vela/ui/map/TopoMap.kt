package app.vela.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import app.vela.core.data.tiles.TopoMapTiles
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.HillshadeLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet

/** The Topographic map type on the map ([app.vela.ui.TopoLayer]): its raster where the satellite photo goes, and the basemap out of the way. */
internal object TopoMap {
    private const val SRC = "vela-topo-src"
    const val LAYER = MapLayerOrder.TOPO

    /** Vela's own lines that are drawn from the basemap's source and stay: rail highlights, bike paths and trails. */
    private val KEEP = setOf("vela-transit", "vela-bikeroutes", "vela-trails")

    /**
     * Whether layer [id] from [source] goes away under the topographic map: everything of the basemap's own source but [KEEP], its
     * paper background and its far picture. The raster has its own roads, names and ground, and two sets of names on the
     * same roads fight with its contours. Everything from other sources (route, pins, traffic, stops, the location dot) stays.
     */
    fun hides(id: String, source: String?, basemap: String?): Boolean =
        if (id in KEEP) false else id == "background" || id == "natural_earth" || (basemap != null && source == basemap)

    private fun sourceOf(l: Layer): String? = when (l) {
        is CircleLayer -> l.sourceId
        is FillLayer -> l.sourceId
        is FillExtrusionLayer -> l.sourceId
        is HillshadeLayer -> l.sourceId
        is LineLayer -> l.sourceId
        is RasterLayer -> l.sourceId
        is SymbolLayer -> l.sourceId
        else -> null
    }

    /** On a style that has just loaded; turning the map type off loads the style again. */
    fun install(style: Style, basemap: String?) {
        if (style.getSource(SRC) == null) style.addSource(
            RasterSource(
                SRC,
                TileSet("2.2.0", *TopoMapTiles.tiles().toTypedArray()).apply { minZoom = TopoMapTiles.MIN_ZOOM; maxZoom = TopoMapTiles.MAX_ZOOM },
                TopoMapTiles.TILE_SIZE,
            ),
        )
        if (style.getLayer(LAYER) == null) style.place(
            // A little dimmer and grayer, so the names and pins on it stay readable, as with the satellite photo.
            RasterLayer(LAYER, SRC).withProperties(PropertyFactory.rasterBrightnessMax(0.80f), PropertyFactory.rasterSaturation(-0.1f)),
            MapLayerOrder.satellite(StyleStack(style)),
        )
        hideBasemap(style, basemap)
    }

    fun hideBasemap(style: Style, basemap: String?) {
        for (l in style.layers) if (l.id != LAYER && hides(l.id, sourceOf(l), basemap) && l.visibility.value != Property.NONE)
            l.setProperties(PropertyFactory.visibility(Property.NONE))
    }

    /** A drive's start and end show the layers its own declutter hides again; the basemap's go back under. Compose this after it. */
    @Composable
    fun KeepHidden(on: Boolean, style: Style?, drive: Boolean, basemap: (Style) -> String?) {
        LaunchedEffect(on, style, drive) {
            if (on && style != null) runCatching { if (style.getLayer(LAYER) != null) hideBasemap(style, basemap(style)) }
        }
    }
}
