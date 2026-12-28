package app.vela.ui.map

import android.content.Context
import app.vela.core.data.LowDataMode
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.snapshotter.MapSnapshotter

/**
 * Loads the tiles of the view a flight lands on while the camera is still on its way, so it lands on a drawn map. An off-screen
 * snapshot of the style's vector sources alone (one plain layer each, nothing of the live map is touched) puts them in the cache the
 * map reads. One at a time: a new flight drops the last one's. Nothing extra is loaded in low data mode.
 */
internal object FlightTiles {
    private var warm: MapSnapshotter? = null

    fun load(context: Context, map: MapLibreMap, lat: Double, lng: Double, zoom: Double) {
        cancel()
        if (LowDataMode.enabled) return
        runCatching {
            val style = styleOf(map.style?.json ?: return) ?: return
            val snap = MapSnapshotter(
                context,
                MapSnapshotter.Options(768, 768).withStyleJson(style)
                    .withCameraPosition(CameraPosition.Builder().target(LatLng(lat, lng)).zoom(zoom.coerceIn(0.0, TILE_MAX_ZOOM)).build()),
            )
            warm = snap
            snap.start({ if (warm === snap) warm = null }, { if (warm === snap) warm = null })
        }
    }

    fun cancel() {
        warm?.cancel()
        warm = null
    }

    /** [json]'s vector sources with one plain layer each; null when it has none. */
    fun styleOf(json: String): String? {
        val all = JSONObject(json).optJSONObject("sources") ?: return null
        val sources = JSONObject()
        val layers = JSONArray()
        for (id in all.keys()) {
            val source = all.optJSONObject(id) ?: continue
            if (source.optString("type") != "vector") continue
            sources.put(id, source)
            layers.put(
                JSONObject().put("id", "warm-$id").put("type", "fill").put("source", id).put("source-layer", "water")
                    .put("paint", JSONObject().put("fill-color", "#000000")),
            )
        }
        if (sources.length() == 0) return null
        return JSONObject().put("version", 8).put("sources", sources).put("layers", layers).toString()
    }

    /** The basemap has no tiles past this zoom: closer views draw these. */
    private const val TILE_MAX_ZOOM = 14.0
}
