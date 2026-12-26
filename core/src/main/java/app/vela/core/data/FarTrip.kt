package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo

/** A trip of days. Its routes have a hundred thousand points and more, so what is made for an
 *  ordinary trip beside its route (the other modes' whole routes for a tab's one number, the road
 *  files along it) is megabytes each, and it is not asked for. */
object FarTrip {
    const val FAR_M = 500_000.0

    /** By the straight line between its ends. */
    fun far(origin: LatLng, destination: LatLng): Boolean = origin.distanceTo(destination) >= FAR_M
}
