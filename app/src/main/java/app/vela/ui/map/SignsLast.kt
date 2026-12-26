package app.vela.ui.map

import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.lang.ref.WeakReference
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.SymbolLayer

/**
 * On a new style, and when a flight from far out comes down, our own signs (stop signs and lights, cameras, parking) wait until
 * the basemap has drawn something under them. Their data is on the phone, so at a place whose tiles are not there yet they stood
 * first, a few signs on an empty map.
 */
internal object SignsLast {
    private val SOURCES = setOf("vela-controls-src", "vela-speedcam-src", "vela-flock-src", "vela-flock-cluster-src", "vela-parking-src")
    private const val OFF_ZOOM = 25.2f
    private const val TICK_MS = 50L
    /** However long the basemap takes (no network, or a spot with nothing drawn), the signs come then. */
    private const val MOST_MS = 6_000L
    private val main = Handler(Looper.getMainLooper())
    private val held = HashMap<String, Float>()
    private val flight = FarFlight()
    private var at = 0L
    private var of: WeakReference<Style>? = null
    private var on: WeakReference<MapLibreMap>? = null

    /** A new style is on the map. Main thread. */
    fun begin(map: MapLibreMap, style: Style) {
        held.clear(); at = SystemClock.uptimeMillis(); on = WeakReference(map); of = WeakReference(style)
        main.removeCallbacks(tick); main.post(tick) // after the turn that puts the layers on
    }

    /** The camera moved. A flight from far out that comes down where no ground is drawn yet holds the signs once more. A drag,
     *  a short flight and a way back to a place still on the map hold nothing. Main thread. */
    fun moved(map: MapLibreMap) {
        if (!flight.landed(map.cameraPosition.zoom) || held.isNotEmpty()) return
        val style = map.style?.takeIf { it.isFullyLoaded } ?: return
        if (!drawn(map, style)) begin(map, style)
    }

    private val tick = object : Runnable {
        override fun run() {
            val map = on?.get() ?: return
            val style = of?.get()?.takeIf { it.isFullyLoaded && it === map.style } ?: return
            if (over(SystemClock.uptimeMillis() - at) { drawn(map, style) }) { release(style); return }
            for (l in style.layers) if (sourceOf(l) in SOURCES && l.minZoom < OFF_ZOOM) { held[l.id] = l.minZoom; l.minZoom = OFF_ZOOM }
            main.postDelayed(this, TICK_MS)
        }
    }

    internal fun over(ms: Long, drawn: () -> Boolean): Boolean = ms >= MOST_MS || drawn()

    /** Something of the basemap is on the screen. Satellite is a picture that cannot be asked, so it counts. */
    private fun drawn(map: MapLibreMap, style: Style): Boolean {
        if (app.vela.ui.SatelliteLayer.on.value) return true
        val base = if (style.getSource("openmaptiles") != null) "openmaptiles" else app.vela.offline.OfflineStyleJson.LOCAL_SRC
        val ids = style.layers.filter { (it is FillLayer || it is LineLayer) && sourceOf(it) == base }.map { it.id }
        if (ids.isEmpty()) return true // a style without the basemap's shapes: nothing to wait for
        val w = map.width; val h = map.height
        if (w <= 0f || h <= 0f) return false
        return map.queryRenderedFeatures(RectF(w * 0.1f, h * 0.1f, w * 0.9f, h * 0.9f), *ids.toTypedArray()).isNotEmpty()
    }

    private fun sourceOf(l: Layer): String? = when (l) {
        is FillLayer -> l.sourceId
        is LineLayer -> l.sourceId
        is SymbolLayer -> l.sourceId
        is CircleLayer -> l.sourceId
        else -> null
    }

    private fun release(style: Style) {
        // A zoom floor somebody set meanwhile is theirs and stays.
        for ((id, z) in held) style.getLayer(id)?.let { if (it.minZoom == OFF_ZOOM) it.minZoom = z }
        held.clear()
    }
}

/** Tells the one moment a flight from far out comes down: true once, when the zoom is back at street level after having been far. */
internal class FarFlight {
    private var far = false
    fun landed(zoom: Double): Boolean {
        if (zoom < FAR) { far = true; return false }
        if (!far || zoom < NEAR) return false
        far = false
        return true
    }
    companion object {
        /** Out here a whole region is on the screen. */
        const val FAR = 8.0
        /** The signs' own zooms begin about here. */
        const val NEAR = 11.0
    }
}
