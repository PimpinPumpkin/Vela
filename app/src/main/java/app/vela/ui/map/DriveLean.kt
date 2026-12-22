package app.vela.ui.map

/**
 * The 3D drive view's lean (SPEC 4.7c): under power the camera trails the car a little, under braking it leads it. Returned as a share
 * of the map's height, positive trailing. Less of it near a maneuver, so the junction stands still. Time comes in, so a test can drive it.
 */
internal class DriveLean {
    private val speeds = ArrayDeque<Pair<Long, Double>>()
    private val medians = ArrayDeque<Pair<Long, Double>>()
    private var atM = Double.NaN
    private var sinceS = RECOVER_S
    private var x = 0.0
    private var v = 0.0

    /** [aheadM] to the maneuver that is [atM] meters along the route (NaN = none known), at [speed] m/s. */
    fun step(dtS: Double, nowMs: Long, speed: Double, aheadM: Double, atM: Double, on: Boolean): Double {
        while (speeds.isNotEmpty() && nowMs - speeds.first().first > SPEED_MS) speeds.removeFirst()
        speeds.addLast(nowMs to speed)
        val sorted = speeds.map { it.second }.sorted()
        val median = (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
        // The slope of the median, so one bad fix does not lean the camera.
        while (medians.isNotEmpty() && nowMs - medians.first().first > SLOPE_MS) medians.removeFirst()
        medians.addLast(nowMs to median)
        val span = (nowMs - medians.first().first) / 1000.0
        val accel = if (span >= 0.25) (median - medians.first().second) / span else 0.0
        if (atM.compareTo(this.atM) != 0) { this.atM = atM; sinceS = 0.0 } else sinceS = minOf(sinceS + dtS, RECOVER_S)
        val fade = if (aheadM.isNaN()) 1.0 else (aheadM / maxOf(NEAR_M, NEAR_S * median)).coerceIn(0.0, 1.0)
        val target = if (!on || median < MIN_MPS) 0.0 else (accel / FULL_ACCEL).coerceIn(-1.0, 1.0) * MAX * fade * sinceS / RECOVER_S
        val w = 1 / TAU_S
        v += (w * w * (target - x) - 2 * w * v) * dtS
        x += v * dtS
        if (target == 0.0 && Math.abs(x) < 1e-5 && Math.abs(v) < 1e-5) { x = 0.0; v = 0.0 }
        return x
    }

    companion object {
        /** All of it: a fiftieth of the map's height, at 3 m/s2. None under 15 km/h. */
        const val MAX = 0.02
        private const val FULL_ACCEL = 3.0
        private const val MIN_MPS = 15 / 3.6
        private const val TAU_S = 0.3
        private const val SPEED_MS = 750L
        private const val SLOPE_MS = 400L
        /** It fades over the last 300 m or 20 s before a maneuver, and comes back over 3 s after it. */
        private const val NEAR_M = 300.0
        private const val NEAR_S = 20.0
        private const val RECOVER_S = 3.0
    }
}
