package app.vela.core.nav

import app.vela.core.model.ManeuverType

/**
 * When the navigation camera moves in close at a grade separated interchange (SPEC 4.7g).
 *
 * Google Maps draws its detailed style, wide carriageways with the route
 * running in the lane to take, only on interchange ground (ramps, merges, diverges, forks)
 * while the junction is near: about 300 m before a ramp merge at town speed to about 700 m
 * before a diverge at freeway speed, until just after the maneuver is passed. Freeway
 * mainlines, downtown streets and at grade turns stay plain at every distance.
 *
 * The trigger is type plus distance only. Speed sets how far out the window opens, nothing
 * else: the switch was observed at steady speed, and mainline at higher speed stays plain.
 */
object InterchangeTrigger {
    /** Maneuvers that can open the window: ramps, forks, keeps and merges. */
    val TRIGGER_TYPES = setOf(
        ManeuverType.RAMP_LEFT,
        ManeuverType.RAMP_RIGHT,
        ManeuverType.FORK_LEFT,
        ManeuverType.FORK_RIGHT,
        ManeuverType.KEEP_LEFT,
        ManeuverType.KEEP_RIGHT,
        ManeuverType.MERGE,
    )

    /** The window stays open this far past the maneuver point. */
    const val AFTER_M = 100.0

    /** The window opens no nearer than this and no farther than this. */
    const val MIN_START_M = 300.0
    const val MAX_START_M = 700.0

    /** Seconds of driving that open the window below town speed. */
    const val START_SECONDS = 25.0

    /** At town speed and below the window opens at the clamp: the measured ramp-merge onset. */
    const val TOWN_SPEED_MPS = 12.0

    /** Extra meters per m/s above town speed: with START_SECONDS this opens the window about
     *  650 m out at highway speed (the reference is already in its close-up about 600 m
     *  before a freeway exit at 20 m/s), still clamped to MAX_START_M. */
    const val HIGHWAY_EXTRA_S = 18.75

    /** True for a maneuver type that can open the window. */
    fun isInterchange(type: ManeuverType): Boolean = type in TRIGGER_TYPES

    /**
     * How far before the maneuver the window opens at [speedMps]: about 25 s of driving at
     * town speed and below, stretching to about 650 m out at highway speed, clamped to
     * 300 to 700 m. Pure.
     */
    fun startDistance(speedMps: Double): Double {
        val s = speedMps.coerceAtLeast(0.0)
        return (s * START_SECONDS + (s - TOWN_SPEED_MPS).coerceAtLeast(0.0) * HIGHWAY_EXTRA_S)
            .coerceIn(MIN_START_M, MAX_START_M)
    }

    /**
     * True while the close-up is active: the next maneuver is an interchange type and the car
     * is between the speed based start distance before it and 100 m past it. [aheadM] is the
     * maneuver distance minus the driven progress, positive before the maneuver. Pure.
     */
    fun isActive(type: ManeuverType, aheadM: Double, speedMps: Double): Boolean {
        if (!isInterchange(type)) return false
        if (aheadM.isNaN()) return false
        return aheadM <= startDistance(speedMps) && aheadM >= -AFTER_M
    }

    /**
     * The camera target for the frame loop: 1 while [isActive] holds, else 0. Pure.
     */
    fun target(type: ManeuverType, aheadM: Double, speedMps: Double): Double =
        if (isActive(type, aheadM, speedMps)) 1.0 else 0.0
}
