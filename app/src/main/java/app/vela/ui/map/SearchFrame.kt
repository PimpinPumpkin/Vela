package app.vela.ui.map

import android.graphics.PointF
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.geometry.LatLng as MLLatLng
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/**
 * Where the map stands after a search (SPEC 5.6). The middle of the view that was searched comes to the middle of the strip
 * between the search bar and the list. The zoom stays when enough hits stand in the strip, else it goes out in whole steps.
 * When the hits are one pile it goes in. Hits too far for that are framed by themselves.
 *
 * Pure: distances are px from the searched middle, at the zoom searched from.
 */
internal object SearchFrame {
    /** Counts the searches: the camera frames each one once, from the view it was asked in. */
    @Volatile var search = 0
        private set

    /** False for "Search this area" and during a drive: that zoom was chosen, so a pile of hits does not zoom in. */
    @Volatile var mayZoomIn = false
        private set

    fun newSearch(mayZoomIn: Boolean) { search++; this.mayZoomIn = mayZoomIn }

    /** Half of the hits within this distance of the middle are one pile (Google Maps zoomed in at 18 dp and not at 28). */
    private const val PILE_DP = 22.0
    /** Whole steps out that keep the searched middle. Hits farther off are framed by themselves. */
    private const val MAX_STEPS_OUT = 3
    /** A pin's head stands this far above its point: a pin whose head shows over the list counts as seen. */
    private const val PIN_HEAD_DP = 16.0
    /** The world is this many density independent pixels wide at zoom 0. */
    private const val WORLD_DP = 512.0

    /** The part of a [w] x [h] px map that shows between the search bar and the list. */
    class Strip(val w: Double, val h: Double, val left: Double, val bottomInset: Double, val top: Double, val density: Double) {
        val listTop = h - bottomInset
        /** Where the camera's own center is drawn, with the padding the list gives it. */
        val centerY = listTop / 2
        /** Where the searched middle goes. */
        val anchorY = if (listTop > top) (top + listTop) / 2 else centerY
        val halfW = (w - left) / 2
    }

    /**
     * The camera for [hits] searched from [from]. [need] of them have to show, with [firstToo] (a name) the list's first row
     * among them. Never closer than [cap].
     */
    fun goal(
        from: ResultCamera.View, hits: List<LatLng>, need: Int, firstToo: Boolean, s: Strip, zoomIn: Boolean, cap: Double,
    ): ResultCamera.View {
        val world = WORLD_DP * s.density * 2.0.pow(from.zoom)
        val c = cos(Math.toRadians(from.bearing))
        val n = sin(Math.toRadians(from.bearing))
        val fromY = mercatorY(from.lat)
        fun px(p: LatLng): Pair<Double, Double> {
            val x = (((p.lng - from.lng + 540.0) % 360.0 + 360.0) % 360.0 - 180.0) / 360.0 * world
            val y = (mercatorY(p.lat) - fromY) * world
            return (x * c + y * n) to (y * c - x * n)
        }
        // The camera with the point (sx, sy) at the anchor, dz levels closer. Its center lies under that point's place on the screen.
        fun view(sx: Double, sy: Double, dz: Double): ResultCamera.View {
            val cy = sy + (s.centerY - s.anchorY) * 2.0.pow(-dz)
            val y = fromY + (sx * n + cy * c) / world
            val lng = from.lng + (sx * c - cy * n) / world * 360.0
            return ResultCamera.View(Math.toDegrees(asin(kotlin.math.tanh(Math.PI * (1.0 - 2.0 * y)))), (lng + 540.0).mod(360.0) - 180.0, from.zoom + dz, from.bearing, from.tilt)
        }
        val at = hits.map(::px)
        if (at.isEmpty()) return view(0.0, 0.0, 0.0)
        val head = PIN_HEAD_DP * s.density
        fun levels(ratio: Double) = ln(ratio) / ln(2.0)

        val byDistance = at.sortedBy { hypot(it.first, it.second) }
        if (zoomIn && at.size >= 6 && byDistance[(at.size + 1) / 2 - 1].let { hypot(it.first, it.second) } < PILE_DP * s.density) {
            val b = box(byDistance.take((at.size + 2) / 3))
            val fit = levels(minOf(2 * s.halfW / maxOf(b[2] - b[0], 1.0), s.listTop / maxOf(b[3] - b[1], 1.0)))
            val dz = floor(minOf(fit, cap - from.zoom))
            if (dz >= 1.0) return view((b[0] + b[2]) / 2, (b[1] + b[3]) / 2, dz)
        }
        for (step in 0..MAX_STEPS_OUT) {
            val f = 2.0.pow(-step)
            val shown = at.map { abs(it.first) * f <= s.halfW && s.anchorY + it.second * f in s.top..s.listTop + head }
            if (shown.count { it } >= minOf(need, at.size) && (!firstToo || shown[0])) return view(0.0, 0.0, -step.toDouble())
        }
        val b = box(near(hits, LatLng(from.lat, from.lng), maxOf(need, 3)).map(::px))
        val strip = maxOf(s.listTop - s.top, head)
        val dz = minOf(levels(minOf(1.6 * s.halfW / maxOf(b[2] - b[0], 1.0), 0.8 * strip / maxOf(b[3] - b[1], 1.0))), cap - from.zoom)
        return view((b[0] + b[2]) / 2, (b[1] + b[3]) / 2, dz)
    }

    /** The [need] hits nearest to [from] and all within twice their distance, always with the list's first. */
    fun near(pts: List<LatLng>, from: LatLng, need: Int): List<LatLng> {
        if (pts.isEmpty()) return pts
        val nth = pts.map { it.distanceTo(from) }.sorted()[minOf(need, pts.size) - 1]
        val reach = maxOf(nth * 2, pts.first().distanceTo(from))
        return pts.filter { it.distanceTo(from) <= reach }
    }

    /** Web Mercator y of [lat], 0 at the north edge of the world to 1 at its south edge. */
    fun mercatorY(lat: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
        return 0.5 - ln(kotlin.math.tan(Math.PI / 4 + r / 2)) / (2 * Math.PI)
    }

    private fun box(b: List<Pair<Double, Double>>) =
        doubleArrayOf(b.minOf { it.first }, b.minOf { it.second }, b.maxOf { it.first }, b.maxOf { it.second })
}

/** The camera of the search that is up. One instance lives with the map view. */
internal class SearchCamera {
    private class Framed(val id: Int, val from: ResultCamera.View, val to: ResultCamera.View, val hits: Set<LatLng>)

    private var framed: Framed? = null

    /** The list went away: the next one is framed anew. */
    fun reset() { framed = null }

    /**
     * Frames [hits] once per search. Later pages of the same search leave the camera alone; other rows (a filter) are framed
     * from the searched view again. [shiftX], [shiftY]: how far a new padding has just moved the picture, which is taken back,
     * so the map moves from where it was seen.
     */
    fun frame(
        map: MapLibreMap, hits: List<LatLng>, need: Int, firstToo: Boolean, strip: SearchFrame.Strip, shiftX: Float, shiftY: Float,
        cap: Double, flight: () -> MapLibreMap.CancelableCallback,
    ) {
        val at = map.cameraPosition
        val t = at.target ?: return
        val here = ResultCamera.View(t.latitude, t.longitude, at.zoom, at.bearing, at.tilt)
        val prev = framed
        if (prev != null && prev.id == SearchFrame.search && hits.toHashSet().containsAll(prev.hits)) return
        // A map nobody moved since keeps the middle that was searched first, or each search would carry it a little further down.
        val from = if (prev != null && same(prev.to, here)) prev.from.let { if (prev.id == SearchFrame.search) it else it.copy(zoom = here.zoom) } else here
        val to = SearchFrame.goal(from, hits, need, firstToo, strip, SearchFrame.mayZoomIn, cap)
        framed = Framed(SearchFrame.search, from, to, hits.toHashSet())
        if (hypot(shiftX, shiftY) > 0.5f) {
            val now = map.projection.toScreenLocation(t)
            map.moveCamera(CameraUpdateFactory.newLatLng(map.projection.fromScreenLocation(PointF(now.x + shiftX, now.y + shiftY))))
        }
        val update = CameraUpdateFactory.newCameraPosition(
            CameraPosition.Builder().target(MLLatLng(to.lat, to.lng)).zoom(to.zoom).bearing(to.bearing).tilt(to.tilt).build(),
        )
        val p = map.projection.toScreenLocation(MLLatLng(to.lat, to.lng))
        val far = hypot(p.x - map.width / 2, p.y - map.height / 2) > 2 * hypot(map.width, map.height)
        if (far) map.animateCamera(update, FAR_MS, flight()) else map.easeCamera(update, NEAR_MS, flight())
    }

    private fun same(a: ResultCamera.View, b: ResultCamera.View) =
        abs(a.zoom - b.zoom) < 0.01 && LatLng(a.lat, a.lng).distanceTo(LatLng(b.lat, b.lng)) * 2.0.pow(a.zoom) < 60_000.0

    private companion object {
        /** Google Maps takes 260 to 290 ms. */
        const val NEAR_MS = 265
        const val FAR_MS = 700
    }
}
