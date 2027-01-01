package app.vela.ui.map

import android.graphics.RectF
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import java.lang.ref.WeakReference

/**
 * The app's own land/water data as the map draws it: whether a rendered "water" polygon (sea, lake) lies within [radiusM] of a
 * point. Needs the point on screen with its tiles loaded; main thread only. Null = cannot tell yet.
 */
object ShoreProbe {
    @Volatile var map: WeakReference<MapLibreMap>? = null

    fun nearWater(lat: Double, lng: Double, radiusM: Double): Boolean? {
        val m = map?.get() ?: return null
        if (m.cameraPosition.zoom < 13.0 || m.width <= 0 || m.height <= 0) return null
        val proj = m.projection
        val pt = proj.toScreenLocation(LatLng(lat, lng))
        val r = (radiusM / proj.getMetersPerPixelAtLatitude(lat)).toFloat().coerceIn(4f, 600f)
        if (pt.x < r || pt.y < r || pt.x > m.width - r || pt.y > m.height - r) return null
        return runCatching { m.queryRenderedFeatures(RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r), "water").isNotEmpty() }.getOrNull()
    }
}
