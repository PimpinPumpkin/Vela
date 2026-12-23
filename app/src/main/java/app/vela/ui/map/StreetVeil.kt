package app.vela.ui.map

import android.content.res.Resources
import android.graphics.PointF
import android.graphics.RectF
import android.os.SystemClock
import app.vela.core.data.PaintedRoads
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions

/**
 * The street paint comes off the phone, often sooner than the basemap's streets: after a jump to another city its crosswalks would stand on an
 * empty map. While this is [closed] the paint is laid out but too thin to see. All of it shows in one frame once the basemap has streets where
 * the paint has them, or once the map has drawn all there is of the view. Main thread.
 */
internal class StreetVeil {
    var closed = false
        private set
    private var closedAt = 0L
    private var streetsAt = 0L
    private var lookedAt = 0L
    private var wholeAt = 0L

    fun close(now: Long = SystemClock.uptimeMillis()) {
        if (closed) return
        closed = true; closedAt = now; streetsAt = 0L; wholeAt = 0L
    }

    /** The map is asked often for the first 5 s, then at the loop's own pace. */
    fun fresh() = closed && SystemClock.uptimeMillis() - closedAt < 5_000L

    /** A frame is drawn, [whole] when nothing of the view is still to come. */
    fun framed(whole: Boolean, now: Long = SystemClock.uptimeMillis()) {
        if (!closed) return
        if (!whole) wholeAt = 0L else if (wholeAt == 0L) wholeAt = now
        ask?.invoke()
    }

    /** Opens when [streets] are drawn, and with them the paint's [own] parts, which it waits for no longer than [OWN_MS]; and whatever these say once every
     *  frame was whole for [WHOLE_MS], so paint is not missing for a street the basemap lacks, nor without a network. */
    fun opens(streets: Boolean, own: Boolean, now: Long): Boolean {
        if (wholeAt == 0L || now - wholeAt < WHOLE_MS) {
            if (!streets) { streetsAt = 0L; return false }
            if (streetsAt == 0L) streetsAt = now
            if (!own && now - streetsAt < OWN_MS) return false
        }
        closed = false; ask = null
        return true
    }

    /** Looks whether the streets are there, on every frame while the paint waits: it shows with the frame that brings them, not at the loop's next turn. */
    var ask: (() -> Unit)? = null

    fun hang(style: Style, on: Boolean = true) { runCatching { PaintedRoadsLayer.veil(style, on); PavementLayer.veil(style, on) } }

    /** Asks the drawn map at up to eight streets and eight crosswalks of the paint on the screen, and shows the paint when [opens] says so. */
    fun look(map: MapLibreMap, style: Style, ways: List<PaintedRoads.Way>, marks: List<PaintedRoads.Mark>) {
        val at = SystemClock.uptimeMillis()
        if (!closed || at - lookedAt < 30L) return
        lookedAt = at
        val density = Resources.getSystem().displayMetrics.density
        val r = (12 / map.projection.getMetersPerPixelAtLatitude(map.cameraPosition.target?.latitude ?: 0.0) * density).toFloat()
        val view = map.projection.visibleRegion.latLngBounds
        fun onScreen(at: List<LatLng>): List<PointF> = at.map { map.projection.toScreenLocation(it) }
            .filter { it.x in 0f..map.width && it.y in 0f..map.height }.let { l -> l.filterIndexed { i, _ -> i % (l.size / 8 + 1) == 0 } }
        fun drawn(at: List<PointF>, ids: List<String>, share: Double) = at.isEmpty() || ids.isEmpty() ||
            at.count { map.queryRenderedFeatures(RectF(it.x - r, it.y - r, it.x + r, it.y + r), *ids.toTypedArray()).isNotEmpty() } >= at.size * share
        val roads = onScreen(ways.filter { PaintedRoads.isStreet(it.tags) }.mapNotNull { w -> w.points.map { LatLng(it.lat, it.lng) }.firstOrNull { view.contains(it) } })
        val walks = onScreen(marks.filter { it.kind == PaintedRoads.Kind.CROSSWALK }.map { m -> m.points[0].let { LatLng(it.lat, it.lng) } }.filter { view.contains(it) })
        val base = style.layers.filter { l -> l is LineLayer && BASEMAP.any { l.id.startsWith(it) } }.map { it.id }
        val streets = drawn(roads, base, 0.7)
        val own = streets && drawn(walks, PaintedRoadsLayer.CROSSWALKS, 0.5) &&
            (!PavementLayer.drawn || map.cameraPosition.zoom < PavementLayer.MIN_ZOOM || drawn(roads, listOf(MapLayerOrder.PAVEMENT[2]), 0.5))
        if (opens(streets, own, SystemClock.uptimeMillis())) hang(style, on = false)
    }

    companion object {
        private const val OWN_MS = 600L
        /** The first frame after a jump can still be the old place's. */
        private const val WHOLE_MS = 60L
        private val BASEMAP = listOf("road_", "bridge_", "tunnel_", "highway_")
        /** Under the 1/255 a screen can show, over the 0 that MapLibre would neither draw nor find. */
        private const val THIN = 0.001f
        private val AT_ONCE = TransitionOptions(0L, 0L)

        /** [layer] too thin to see, or at its own strength ([full], null is 1). */
        fun set(layer: Layer, on: Boolean, full: Expression?) {
            val e = if (on) Expression.literal(THIN) else full ?: Expression.literal(1f)
            when (layer) {
                is LineLayer -> { layer.lineOpacityTransition = AT_ONCE; layer.setProperties(PropertyFactory.lineOpacity(e)) }
                is FillLayer -> { layer.fillOpacityTransition = AT_ONCE; layer.setProperties(PropertyFactory.fillOpacity(e)) }
                is SymbolLayer -> { layer.iconOpacityTransition = AT_ONCE; layer.setProperties(PropertyFactory.iconOpacity(e)) }
            }
        }
    }
}
