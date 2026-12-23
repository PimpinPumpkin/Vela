package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo

/**
 * A drive that begins with a walk: the car stands a few streets away, where it was parked. Its trip is the walk there and the drive from
 * there, and is only worth it when that is faster than walking to the destination.
 */
object CarWalk {
    /** Nearer than this the car is "here". */
    const val MIN_WALK_M = 100.0
    /** Farther than this the spot is of another day or another trip. */
    const val MAX_WALK_M = 1_500.0
    /** A destination this near is walked to, and one this near the car is reached by the walk to it. */
    const val MIN_TRIP_M = 400.0
    const val MIN_FROM_CAR_M = 300.0
    const val WALK_MPS = 1.3
    /** A city drive door to door, turns and lights in it, and the way from the parking spot to the door. */
    private const val DRIVE_MPS = 8.0
    private const val LAST_WALK_S = 120.0

    /** Whether the drive from [here] to [to] starts at the [car]. */
    fun applies(here: LatLng, car: LatLng, to: LatLng): Boolean {
        val direct = here.distanceTo(to)
        val fromCar = car.distanceTo(to)
        if (here.distanceTo(car) !in MIN_WALK_M..MAX_WALK_M || direct <= MIN_TRIP_M || fromCar <= MIN_FROM_CAR_M) return false
        return seconds(here, car) + fromCar / DRIVE_MPS + LAST_WALK_S < direct / WALK_MPS
    }

    /** Whether the car parked at [car] is under way with you [here]: a [guided] drive that moves, wherever it began, or car speed near the
     *  spot. Fast somewhere else is a bus or another car. */
    fun left(car: LatLng, here: LatLng, speedMps: Float, guided: Boolean): Boolean =
        if (guided) speedMps >= GUIDED_MPS else speedMps >= CAR_MPS && car.distanceTo(here) <= NEAR_CAR_M

    private const val GUIDED_MPS = 4f
    private const val CAR_MPS = 7f
    private const val NEAR_CAR_M = 400.0

    /** The walk from [a] to [b] as the crow flies, s: when the walking router has no answer. */
    fun seconds(a: LatLng, b: LatLng): Double = a.distanceTo(b) / WALK_MPS
}
