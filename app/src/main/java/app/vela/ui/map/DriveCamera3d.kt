package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType

/**
 * The 3D drive view's camera (SPEC 4.7c), pure. Closer in town than on a freeway; it moves in and flattens before a turn, earlier
 * and for longer before a ramp, fork or merge, and pulls back on a long open stretch.
 */
internal object DriveCamera3d {
    /** Zoom at a standstill and at 30 m/s. */
    private const val ZOOM_SLOW = 17.374
    private const val ZOOM_FAST = 15.6
    /** Before a turn in town, from this far out, and before one at freeway speed. */
    private const val ZOOM_TURN_TOWN = 18.72
    private const val TURN_TOWN_M = 220.0
    private const val ZOOM_TURN_FAST = 17.6
    private const val TURN_FAST_M = 450.0
    /** Town up to 8 m/s, freeway from 20, a blend between. */
    private const val TOWN_MPS = 8.0
    private const val FREEWAY_MPS = 20.0
    /** On an open road ([OpenRoad]) with this much road before the next maneuver the view pulls back, all of it at twice that. */
    private const val OPEN_M = 900.0
    private const val PULL_BACK = 1.5
    /** Off an open road the view stands no further out than the flat view at the same speed, up to this zoom. */
    private const val ZOOM_TOWN = 16.96
    /** The view eases out over this stretch past the maneuver. */
    private const val AFTER_M = 40.0
    /** A freeway exit: closer from 800 m, all the way in from 550 m, eased out over 150 m past it. */
    private const val ZOOM_EXIT = 17.85
    private const val EXIT_START_M = 800.0
    private const val EXIT_FULL_M = 550.0
    private const val EXIT_AFTER_M = 150.0

    /** The lane close-up (`LaneCloseup3d`): this much closer than the open road at the same speed, up to a ceiling. */
    private const val ZOOM_LANES = 1.5
    private const val ZOOM_LANES_MAX = 19.8
    /** It starts 9 s before the maneuver, within these, is all in after 45 percent of the way, and lets go this far past it. */
    private const val LANES_S = 9.0
    private const val LANES_MIN_M = 90.0
    private const val LANES_MAX_M = 240.0
    private const val LANES_FULL = 0.55
    private const val LANES_AFTER_M = 12.0

    const val TILT = 53.7
    /** Right before a turn. */
    const val TILT_NEAR = 47.1
    /** A maneuver at freeway speed flattens the view by this share of a town turn's. */
    private const val FAST_SHARE = 0.85

    /** The car sits (1 + this) / 2 down the map. */
    const val PAD = 0.527
    /** MapLibre lowers the steepest tilt as the top padding grows; past this much the rest is made by aiming ahead of the car ([leadM]). */
    const val PAD_APPLIED_MAX = 0.34
    /** MapLibre's focal length as a share of the map's height. */
    private const val FOCAL = 1.5

    enum class Kind { NONE, TURN, RAMP }

    fun kindOf(m: Maneuver?): Kind = when (m?.type) {
        null, ManeuverType.DEPART, ManeuverType.ARRIVE, ManeuverType.CONTINUE, ManeuverType.STRAIGHT, ManeuverType.UNKNOWN -> Kind.NONE
        ManeuverType.MERGE, ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT, ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT,
        ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT -> Kind.RAMP
        else -> Kind.TURN
    }

    private fun smooth(t: Double): Double = t.coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }

    /** 0 to 1 over the last [windowM] before a maneuver [ahead] meters away, and back to 0 over [AFTER_M] past it. */
    fun approach(ahead: Double, windowM: Double): Double = when {
        ahead.isNaN() || ahead > windowM || ahead <= -AFTER_M -> 0.0
        ahead >= 0 -> smooth(1 - ahead / windowM)
        else -> smooth(1 + ahead / AFTER_M)
    }

    private fun freeway(speed: Double) = ((speed - TOWN_MPS) / (FREEWAY_MPS - TOWN_MPS)).coerceIn(0.0, 1.0)

    /** How far the view has turned to the maneuver, 0 to 1. */
    fun nearShare(speed: Double, ahead: Double, kind: Kind): Double {
        val f = freeway(speed)
        return when (kind) {
            Kind.NONE -> 0.0
            Kind.TURN -> approach(ahead, TURN_TOWN_M + (TURN_FAST_M - TURN_TOWN_M) * f) * (1 - f + f * FAST_SHARE)
            Kind.RAMP -> approach(ahead, TURN_FAST_M) * FAST_SHARE + approach(ahead, TURN_TOWN_M) * (1 - FAST_SHARE) * (1 - f)
        }.coerceIn(0.0, 1.0)
    }

    fun tilt(nearShare: Double): Double = TILT + (TILT_NEAR - TILT) * nearShare

    /** The flat drive view's zoom at [speed] m/s, before its own framing. */
    private fun flat(speed: Double) = 18.5 - speed.coerceIn(0.0, 30.0) / 30.0 * (18.5 - 15.8)

    /** The zoom at [speed] m/s with a maneuver of [kind] [ahead] meters away (NaN = none known). [open]: the road allows the pull-back. */
    fun zoom(speed: Double, ahead: Double, kind: Kind, open: Boolean = speed >= OpenRoad.FREE_MPS): Double {
        val own = ZOOM_SLOW - speed.coerceIn(0.0, 30.0) / 30.0 * (ZOOM_SLOW - ZOOM_FAST)
        val base = if (open) own else maxOf(own, minOf(flat(speed), ZOOM_TOWN))
        if (ahead.isNaN()) return base
        val f = freeway(speed)
        val near = when (kind) {
            Kind.NONE -> base
            Kind.TURN -> base + maxOf(0.0, ZOOM_TURN_TOWN + (ZOOM_TURN_FAST - ZOOM_TURN_TOWN) * f - base) *
                approach(ahead, TURN_TOWN_M + (TURN_FAST_M - TURN_TOWN_M) * f)
            Kind.RAMP -> {
                val z = base + maxOf(0.0, ZOOM_TURN_FAST - base) * approach(ahead, TURN_FAST_M) +
                    maxOf(0.0, ZOOM_TURN_TOWN - maxOf(base, ZOOM_TURN_FAST)) * approach(ahead, TURN_TOWN_M) * (1 - f)
                z + maxOf(0.0, ZOOM_EXIT - z) * exitShare(ahead)
            }
        }
        if (near > base) return near
        return if (ahead >= OPEN_M && open) base - PULL_BACK * ((ahead - OPEN_M) / OPEN_M).coerceIn(0.0, 1.0) else base
    }

    private fun exitShare(ahead: Double): Double = when {
        ahead >= EXIT_START_M || ahead <= -EXIT_AFTER_M -> 0.0
        ahead >= EXIT_FULL_M -> smooth((EXIT_START_M - ahead) / (EXIT_START_M - EXIT_FULL_M))
        ahead >= 0 -> 1.0
        else -> smooth(1 + ahead / EXIT_AFTER_M)
    }

    /** How much of the lane close-up is wanted, 0 to 1, with its maneuver [ahead] meters away. */
    fun laneShare(speed: Double, ahead: Double): Double {
        val start = (speed * LANES_S).coerceIn(LANES_MIN_M, LANES_MAX_M)
        return if (ahead.isNaN() || ahead > start || ahead < -LANES_AFTER_M) 0.0 else smooth((start - ahead) / (start * (1 - LANES_FULL)))
    }

    /** The zoom [z] with [share] of the lane close-up in. It never moves out. */
    fun laneZoom(z: Double, speed: Double, share: Double): Double =
        z + (maxOf(z, minOf(zoom(speed, Double.NaN, Kind.NONE) + ZOOM_LANES, ZOOM_LANES_MAX)) - z) * share

    /**
     * Meters to aim ahead of the car so that it stands as low as a top padding of [pad] puts it while only [applied] is set, on a map
     * [mapHeightPx] tall, tilted by [tiltDeg], with [mPerPx] ground meters in a screen pixel at the middle.
     */
    fun leadM(pad: Double, applied: Double, mapHeightPx: Double, tiltDeg: Double, mPerPx: Double): Double {
        val share = (pad - applied) / 2
        if (share <= 1e-5 || mapHeightPx <= 0 || mPerPx <= 0) return 0.0
        val t = Math.toRadians(tiltDeg)
        return share * mapHeightPx / (Math.cos(t) + share / FOCAL * Math.sin(t)) * mPerPx
    }

    /** The point [meters] from ([lat], [lng]) toward [bearingDeg]. */
    fun ahead(lat: Double, lng: Double, bearingDeg: Double, meters: Double): LatLng {
        val b = Math.toRadians(bearingDeg)
        return LatLng(lat + meters * Math.cos(b) / 111_320.0, lng + meters * Math.sin(b) / (111_320.0 * Math.cos(Math.toRadians(lat)).coerceAtLeast(0.1)))
    }
}

/**
 * Whether the 3D view may pull back for a far turn: that look is a freeway's. On a road with a limit of [FAST_KMH] or more once the
 * traffic moves, on any other from [FREE_MPS] on. Each has a lower speed at which it ends, so a border is not crossed to and fro.
 */
internal class OpenRoad {
    private var on = false

    fun update(mps: Double, limitKmh: Double?): Boolean {
        val fast = (limitKmh ?: 0.0) >= FAST_KMH
        on = mps >= (if (fast) (if (on) 9.0 else 12.0) else if (on) 18.0 else FREE_MPS)
        return on
    }

    companion object {
        const val FAST_KMH = 80.0
        const val FREE_MPS = 22.0
    }
}
