package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo

/** The arithmetic of framing a results list near the view it was searched from (frameNearResults in VelaMapView). */
internal object ResultFrame {
    /** True for a search typed or picked while browsing, false for "Search this area" and a search during a drive. */
    @Volatile var browseSearch = false

    /** How long the map takes to its new place. */
    fun moveMs(): Int = if (browseSearch) 240 else 700

    /**
     * How far (px, at the zoom before the move) above the view's old middle the new one lies: the room of the pins' heads. [zoomOut] is the change of zoom, 0 or negative.
     */
    fun lift(mapHeight: Float, zoomOut: Double): Float = if (browseSearch) mapHeight * 0.0305f * Math.pow(2.0, -zoomOut).toFloat() else 0f

    /**
     * Zoom levels (0 or negative) to add so that [need] of the hits stand within the strip's half size ([halfW], [halfH]) round the view's
     * middle. [offsets] are each hit's distances in px from that middle at the current zoom. Null when fewer than [need] hits, or with
     * [firstToo] (a name search) not the list's first one, lie in the view that was searched ([viewHalfW], [viewHalfH], the list's part included).
     */
    fun zoomOut(offsets: List<Pair<Float, Float>>, need: Int, halfW: Float, halfH: Float, viewHalfW: Float, viewHalfH: Float, firstToo: Boolean): Double? {
        val inView = offsets.filter { it.first <= viewHalfW && it.second <= viewHalfH }
        val n = minOf(need, offsets.size)
        if (n < 1 || inView.size < n || halfW <= 0f || halfH <= 0f) return null
        if (firstToo && offsets.first() !in inView) return null
        // How many times its half strip each hit is away: above 1 the zoom has to give way by that factor.
        val over = inView.map { maxOf(it.first / halfW, it.second / halfH) }.sorted()[n - 1]
        return if (over <= 1f) 0.0 else -(Math.log(over.toDouble()) / Math.log(2.0))
    }

    /** The hits to fit when the searched view holds too few: the [need] nearest to [from] and all within twice their distance, always with the list's first. */
    fun near(pts: List<LatLng>, from: LatLng, need: Int): List<LatLng> {
        if (pts.isEmpty()) return pts
        val nth = pts.map { it.distanceTo(from) }.sorted()[minOf(need, pts.size) - 1]
        val reach = maxOf(nth * 2, pts.first().distanceTo(from))
        return pts.filter { it.distanceTo(from) <= reach }
    }
}
