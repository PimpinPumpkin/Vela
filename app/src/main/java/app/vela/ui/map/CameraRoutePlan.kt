package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.nav.CameraDetour
import kotlin.math.cos
import kotlin.math.sqrt

internal class CameraRoutePlan {
    var epoch = 0
        private set
    var detourRequestsLeft = CameraDetour.MAX_REQUESTS
        private set

    fun resetDetourBudget() {
        detourRequestsLeft = CameraDetour.MAX_REQUESTS
    }

    fun invalidate() {
        epoch++
    }

    fun takeDetourRequest(): Boolean {
        if (detourRequestsLeft == 0) return false
        detourRequestsLeft--
        return true
    }

    fun invalidateForResnap(original: Route, named: Route): Boolean {
        if (original.polyline == named.polyline) return false
        invalidate()
        return true
    }

    fun isCurrent(requestEpoch: Int, mode: TravelMode, state: MapUiState): Boolean =
        requestEpoch == epoch && state.directionsOpen && state.travelMode == mode &&
            !state.navigating && !state.replaying && state.routes.isNotEmpty()

    // Saved names and toll labels can copy the row while keeping its original line.
    fun indexOfRoute(match: Route, routes: List<Route>): Int =
        routes.indexOfFirst { it === match }.takeIf { it >= 0 }
            ?: routes.indexOfFirst { it.polyline === match.polyline }

    // The route pickers' "Avoid cameras" chip turned on: the next count binds the ask to its trip.
    private var askPending = false
    private var askedFor: LatLng? = null

    /** The chip was tapped. On, the re-rank may move a saved route for this trip; off, it never does. */
    fun chipTapped(on: Boolean) {
        askPending = on
        if (!on) askedFor = null
    }

    /** A count for the trip to [dest] is starting: a pending ask from the chip now belongs to it. */
    fun bindAsk(dest: LatLng) {
        if (askPending) askedFor = dest
        askPending = false
    }

    /** Directions closed or a saved route was opened from the list: the ask is over. */
    fun clearAsk() {
        askPending = false
        askedFor = null
    }

    /** A saved route leads [routes] and stays there: it was saved on purpose, so neither the camera
     *  re-rank nor a side-street detour takes its place unless the chip asked for it on this trip.
     *  Its camera count is still shown. */
    fun keepsSavedLead(routes: List<Route>, dest: LatLng): Boolean =
        routes.firstOrNull()?.savedName != null && askedFor?.let { metersApart(it, dest) <= ASK_SAME_TRIP_M } != true

    private fun metersApart(a: LatLng, b: LatLng): Double {
        val x = Math.toRadians(b.lng - a.lng) * cos(Math.toRadians((a.lat + b.lat) / 2))
        val y = Math.toRadians(b.lat - a.lat)
        return sqrt(x * x + y * y) * 6_371_000.0
    }

    private companion object {
        // The trip's end, as the chip's ask saw it; "Your location" as the end moves a little.
        const val ASK_SAME_TRIP_M = 150.0
    }
}
