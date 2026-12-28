package app.vela.ui.map

import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.HeatmapLayer
import org.maplibre.android.style.layers.HillshadeLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer

/**
 * The live layer stack in logcat, for checking it against [MapLayerOrder] on a device
 * (`scripts/map-layer-order.sh`). Adb only: `setprop debug.vela.tune.layerDump <label>` before
 * the map is created arms it (so restart the app), and each later change of the label logs the
 * stack once under `VelaLayers`, bottom to top: a `begin` line with the label, the look and the
 * count, one line per layer (`index|id|type|visibility`), then `end`. Ids only, never a place.
 */
internal object MapLayerDump {
    const val TAG = "VelaLayers"
    private const val POLL_MS = 1_000L

    fun arm(map: MapLibreMap) {
        if (app.vela.ui.AppTune.text("layerDump") == null) return
        val ref = java.lang.ref.WeakReference(map)
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var last: String? = null
        handler.postDelayed(object : Runnable {
            override fun run() {
                val m = ref.get() ?: return
                val label = app.vela.ui.AppTune.text("layerDump")
                if (label != null && label != last) {
                    val style = runCatching { m.styleNow }.getOrNull()
                    if (style != null && style.isFullyLoaded) {
                        last = label
                        runCatching { log(label, style.layers) }
                    }
                }
                handler.postDelayed(this, POLL_MS)
            }
        }, POLL_MS)
    }

    private fun log(label: String, layers: List<Layer>) {
        val look = app.vela.ui.MapLook.style.value.key
        android.util.Log.i(TAG, "begin $label look=$look n=${layers.size}")
        layers.forEachIndexed { i, l ->
            android.util.Log.i(TAG, "$i|${l.id}|${typeOf(l)}|${runCatching { l.visibility.value }.getOrNull() ?: "visible"}")
        }
        android.util.Log.i(TAG, "end $label")
    }

    fun typeOf(l: Layer): String = when (l) {
        is SymbolLayer -> "symbol"
        is FillExtrusionLayer -> "fill-extrusion"
        is FillLayer -> "fill"
        is LineLayer -> "line"
        is CircleLayer -> "circle"
        is RasterLayer -> "raster"
        is HillshadeLayer -> "hillshade"
        is HeatmapLayer -> "heatmap"
        is BackgroundLayer -> "background"
        else -> "other"
    }
}
