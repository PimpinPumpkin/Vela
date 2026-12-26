package app.vela.ui.map.car

/** Which lamps of the car are lit: the headlights with a dark map, the brake lamps while it slows or stands. */
data class CarLights(val headlights: Boolean = false, val brake: Boolean = false)

/** What the drive says about the car, read by its renderer every frame: the lamps. Written from the nav frame loop. */
object CarLightsState {
    @Volatile var current = CarLights()
        private set
    private val brake = BrakeDetector()

    fun onDark(dark: Boolean) { current = current.copy(headlights = dark) }

    fun onSpeed(speedMps: Double, nowMs: Long) {
        val b = brake.update(speedMps, nowMs)
        if (b != current.brake) current = current.copy(brake = b)
    }
}

/**
 * The brake lamps from the arrow's speed: on while it slows by more than [BRAKE_ON_MPS2] (smoothed) or stands still after moving, off once
 * it holds speed again. The two thresholds and the least time on keep a noisy speed from flickering the lamps.
 */
class BrakeDetector {
    private var lastT = Long.MIN_VALUE
    private var lastV = 0.0
    private var accel = 0.0
    private var on = false
    private var onSinceMs = 0L
    private var moved = false

    /** Feed one speed sample (m/s) at [nowMs]; returns whether the brake lights are lit. */
    fun update(speed: Double, nowMs: Long): Boolean {
        if (lastT == Long.MIN_VALUE) { lastT = nowMs; lastV = speed; return on }
        val dt = (nowMs - lastT) / 1000.0
        if (dt <= 0.0) return on
        lastT = nowMs
        if (dt > 2.0) { lastV = speed; accel = 0.0; return on } // a gap: no slope to read
        val a = (speed - lastV) / dt
        lastV = speed
        val k = 1.0 - kotlin.math.exp(-dt / ACCEL_TAU_S)
        accel += (a - accel) * k
        if (speed > MOVING_MPS) moved = true
        val stopped = speed < STOPPED_MPS && moved
        val want = when {
            stopped -> true
            accel < BRAKE_ON_MPS2 && speed > STOPPED_MPS -> true
            on && accel < BRAKE_OFF_MPS2 && speed > STOPPED_MPS -> true
            else -> false
        }
        if (want && !on) { on = true; onSinceMs = nowMs }
        else if (!want && on && nowMs - onSinceMs >= MIN_ON_MS) on = false
        return on
    }

    companion object {
        const val ACCEL_TAU_S = 0.4
        const val BRAKE_ON_MPS2 = -1.3
        const val BRAKE_OFF_MPS2 = -0.4
        const val STOPPED_MPS = 0.5
        const val MOVING_MPS = 2.0
        const val MIN_ON_MS = 600L
    }
}
