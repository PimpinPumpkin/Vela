package app.vela.ui.map

import android.graphics.PointF
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.geometry.LatLng as MLLatLng

/**
 * The camera around a place opened out of a results list (issue #1003, SPEC 5.6). One instance
 * lives with the map view.
 *
 * - Closing such a place returns the camera to the view the results showed just before it opened
 *   ([pass]), unless the map was moved by hand while it was open ([movedByHand]).
 * - A result pin tapped on the map with "Zoom in on a tapped result" off keeps the zoom. The map
 *   moves only as far as the pin needs to clear the sheet and the search bar ([panToClear]), and
 *   not at all when it already does ([reveal]).
 *
 * [sameResults] tells whether two sets of result pins are the same results.
 */
internal class ResultCamera<T>(private val sameResults: (List<T>, List<T>) -> Boolean = { a, b -> a == b }) {
    /** A camera view: its center, zoom, bearing and tilt. */
    data class View(val lat: Double, val lng: Double, val zoom: Double, val bearing: Double, val tilt: Double)

    /** A result pin tapped at [at], with the camera's center ([center], drawn at [centerX],
     *  [centerY] px) as the tap saw it, at uptime [atMs]. */
    class Tap(val at: LatLng, val center: LatLng, val centerX: Float, val centerY: Float, val atMs: Long)

    private var kept: View? = null
    private var keptPins: List<T>? = null
    private var moved = false
    private var placeOpen = false
    private var lastPins: List<T> = emptyList()
    private var tap: Tap? = null

    /**
     * One map update, run before the camera moves. [placeOpen] is whether a place sheet (or Street
     * View opened from it) is up, [pins] the result pins on the map. [view] is read once, when a
     * place opens over results. Returns the view to go back to, once, when that place closes back
     * to the same results.
     */
    fun pass(placeOpen: Boolean, pins: List<T>, view: () -> View?): View? {
        var back: View? = null
        if (placeOpen && !this.placeOpen) {
            kept = if (lastPins.isNotEmpty()) view() else null
            keptPins = lastPins
            moved = false
        } else if (!placeOpen && this.placeOpen) {
            val same = keptPins?.let { pins.isNotEmpty() && sameResults(pins, it) } == true
            if (restoresOnBack(kept != null, moved, same)) back = kept
            kept = null
            keptPins = null
        }
        this.placeOpen = placeOpen
        // With a place open the pins can be that place alone; only a map without one shows results.
        lastPins = if (placeOpen) emptyList() else pins
        return back
    }

    /** The map was moved by a finger or a map key. */
    fun movedByHand() {
        if (placeOpen) moved = true
    }

    fun tapped(t: Tap) {
        tap = t
    }

    /** The pin tap that asked for [target] in the last [TAP_MS], if one did. The tap is let go
     *  either way. */
    fun takeTap(target: LatLng, nowMs: Long): Tap? {
        val t = tap ?: return null
        tap = null
        return t.takeIf { nowMs - it.atMs in 0..TAP_MS && it.at.distanceTo(target) <= TAP_MATCH_M }
    }

    companion object {
        /** A tap older than this asked for nothing: the place it opened never moved the camera. */
        const val TAP_MS = 2_000L
        /** The opened place is the tapped pin's own point. */
        const val TAP_MATCH_M = 1.0
        /** Room kept between a revealed pin and the sides of the map. */
        const val SIDE_DP = 32f
        /** Room under the status bar in portrait: the search bar, and the pin's own height above its point. */
        const val TOP_DP = 120f
        /** In landscape the panel takes the search bar's place: the pin's own height. */
        const val TOP_LAND_DP = 56f
        /** Room kept above the sheet. */
        const val BOTTOM_DP = 24f

        /** Whether closing a place returns the camera: a view was kept when it opened, the map was
         *  not moved by hand since, and the same results are back. */
        fun restoresOnBack(kept: Boolean, movedByHand: Boolean, sameResults: Boolean): Boolean =
            kept && !movedByHand && sameResults

        /**
         * The part of the map a revealed pin's point must be in, as left, top, right, bottom px:
         * clear of the side panel ([leftInsetPx]), the bottom sheet ([bottomInsetPx]), the status
         * bar ([statusTopPx]) and the search bar.
         */
        fun clearBox(
            mapW: Float, mapH: Float, leftInsetPx: Int, bottomInsetPx: Int, statusTopPx: Int,
            density: Float, landscape: Boolean,
        ): FloatArray = floatArrayOf(
            leftInsetPx + SIDE_DP * density,
            statusTopPx + (if (landscape) TOP_LAND_DP else TOP_DP) * density,
            mapW - SIDE_DP * density,
            mapH - bottomInsetPx - BOTTOM_DP * density,
        )

        /** How far to move the map, in px, so the point at [x], [y] is inside [box] (left, top,
         *  right, bottom): zero on an axis where it already is. On an axis with no room the point
         *  goes to the middle. */
        fun panToClear(x: Float, y: Float, box: FloatArray): FloatArray =
            floatArrayOf(axis(x, box[0], box[2]), axis(y, box[1], box[3]))

        private fun axis(v: Float, lo: Float, hi: Float): Float = when {
            hi < lo -> (lo + hi) / 2f - v
            v < lo -> lo - v
            v > hi -> hi - v
            else -> 0f
        }
    }
}

/** Notes a result pin tapped at [at] on [map], with the screen as it is now. */
internal fun ResultCamera<*>.tapped(map: MapLibreMap, at: LatLng) {
    val c = map.cameraPosition.target ?: return
    val p = map.projection.toScreenLocation(c)
    tapped(ResultCamera.Tap(at, LatLng(c.latitude, c.longitude), p.x, p.y, android.os.SystemClock.uptimeMillis()))
}

/**
 * Shows the tapped pin of [tap] at the zoom the map has. A new camera padding (the sheet that
 * opened) moved the map on its own: that move is taken back at once, so the map is as the tap saw
 * it. Then, when the pin is outside [box], the map pans by [ResultCamera.panToClear]. Returns
 * whether it pans.
 */
internal fun ResultCamera.Tap.reveal(map: MapLibreMap, box: FloatArray, flight: () -> MapLibreMap.CancelableCallback): Boolean {
    val c = map.cameraPosition.target ?: return false
    val now = map.projection.toScreenLocation(c)
    // The padding keeps the camera's center and draws it at the new padded center. Anything else
    // that moved the camera since the tap leaves the map as it is.
    if (LatLng(c.latitude, c.longitude).distanceTo(center) <= ResultCamera.TAP_MATCH_M) {
        val sx = now.x - centerX
        val sy = now.y - centerY
        if (kotlin.math.hypot(sx, sy) > 0.5f) {
            map.moveCamera(CameraUpdateFactory.newLatLng(map.projection.fromScreenLocation(PointF(now.x + sx, now.y + sy))))
        }
    }
    val pin = map.projection.toScreenLocation(MLLatLng(at.lat, at.lng))
    val d = ResultCamera.panToClear(pin.x, pin.y, box)
    if (kotlin.math.hypot(d[0], d[1]) <= 0.5f) return false
    // The padded center does not move with the camera, so it is still `now`.
    map.animateCamera(CameraUpdateFactory.newLatLng(map.projection.fromScreenLocation(PointF(now.x - d[0], now.y - d[1]))), flight())
    return true
}
