package app.vela.ui.map.car

/**
 * The car's motion (SPEC 3.7, Settings): rolling and steering wheels, a small suspension, and the distance the glass scrolls its street
 * reflection by.
 *
 * The UI thread feeds [onSample] with the puck speed and the path curvature ahead (1/m,
 * positive on a right turn); the GL thread polls [poll] once per drawn frame. [poll] is the
 * only place the angles advance, so a frame that is never drawn never moves the car.
 *
 * Wheels: spin integrates speed / tire radius; steer follows the bicycle model
 * atan(wheelbase * curvature), clamped to [MAX_STEER] and eased. The spin angle is the true
 * one; the renderer washes the spokes out ([Anim.blur]) past [BLUR_LO] so a fast wheel reads
 * as a blur instead of strobing backwards.
 *
 * Suspension: pitch tracks the smoothed longitudinal acceleration (braking dips the nose),
 * roll tracks the lateral acceleration v^2 * curvature (a turn leans the body outward), each
 * through a critically damped spring clamped to [MAX_TILT], settled at rest.
 */
object CarDynamics {
    @Volatile var speedMps = 0.0
    @Volatile var curvature = 0.0
    @Volatile private var settled = true

    class Anim(val spin: Float, val steer: Float, val pitch: Float, val roll: Float, val blur: Float, val dist: Float)

    /** UI thread: one speed + curvature sample per ticker frame. */
    fun onSample(speed: Double, curvaturePerM: Double) {
        speedMps = speed
        curvature = curvaturePerM.coerceIn(-0.15, 0.15)
    }

    // GL thread state only.
    private var lastMs = -1L
    private var spin = 0.0
    private var steer = 0.0
    private var pitch = 0.0
    private var pitchV = 0.0
    private var roll = 0.0
    private var rollV = 0.0
    private var accel = 0.0
    private var dist = 0.0
    // The last ACCEL_WINDOW_MS of (time, speed), a ring: acceleration is the slope across it.
    private val histT = LongArray(HIST)
    private val histV = DoubleArray(HIST)
    private var histHead = 0
    private var histN = 0

    /** GL thread: advance to [nowMs] and return the frame's angles (radians). */
    fun poll(nowMs: Long, tireR: Float, wheelbase: Float): Anim {
        val dt = if (lastMs < 0L) 0.016 else ((nowMs - lastMs) / 1000.0).coerceIn(0.0, 0.1)
        // No frame for a while (parked and settled, in the background): the speeds in the
        // ring are from before the pause, so the first second back would read the whole pause as
        // one acceleration and pitch a parked car. Start the window afresh.
        if (lastMs >= 0L && nowMs - lastMs > GAP_MS) { histHead = 0; histN = 0; accel = 0.0 }
        lastMs = nowMs
        val v = speedMps
        val k = curvature
        if (dt > 0.0) {
            spin = (spin + v / tireR * dt) % (2.0 * Math.PI)
            val steerT = Math.atan((wheelbase * k).toDouble()).coerceIn(-MAX_STEER, MAX_STEER)
            steer += (steerT - steer) * (1.0 - Math.exp(-dt / 0.25))
            // The speed arrives as a staircase (one step per fix, 1 Hz on a demo drive), so a
            // per-frame derivative spikes after every step and the nose nodded once a second
            // while braking. The slope across a 1 s window holds
            // exactly one step of a 1 Hz staircase, and is plain smoothing on a smooth feed.
            accel += (windowSlope(nowMs, v) - accel) * (1.0 - Math.exp(-dt / 0.2))
            val pitchT = (accel * PITCH_GAIN).coerceIn(-MAX_TILT, MAX_TILT)
            val pA = SPRING_K * (pitchT - pitch) - SPRING_C * pitchV
            pitchV += pA * dt
            pitch += pitchV * dt
            val rollT = (-v * v * k * ROLL_GAIN).coerceIn(-MAX_TILT, MAX_TILT)
            val rA = SPRING_K * (rollT - roll) - SPRING_C * rollV
            rollV += rA * dt
            roll += rollV * dt
            dist += v * dt
            settled = Math.abs(pitch - pitchT) < 5e-4 && Math.abs(pitchV) < 2e-3 &&
                Math.abs(roll - rollT) < 5e-4 && Math.abs(rollV) < 2e-3 &&
                Math.abs(steer - steerT) < 2e-3
        }
        val omega = Math.abs(v / tireR)
        val t = ((omega - BLUR_LO) / (BLUR_HI - BLUR_LO)).coerceIn(0.0, 1.0)
        return Anim(spin.toFloat(), steer.toFloat(), pitch.toFloat(), roll.toFloat(), (t * t * (3.0 - 2.0 * t)).toFloat(), dist.toFloat())
    }

    private fun windowSlope(nowMs: Long, v: Double): Double {
        histT[histHead] = nowMs; histV[histHead] = v
        histHead = (histHead + 1) % HIST
        if (histN < HIST) histN++
        // The newest sample at least the window old (or the oldest kept).
        var oi = -1
        for (k in 1..histN) {
            val i = (histHead - k + HIST) % HIST
            oi = i
            if (nowMs - histT[i] >= ACCEL_WINDOW_MS) break
        }
        val span = (nowMs - histT[oi]) / 1000.0
        return if (span >= 0.25) (v - histV[oi]) / span else 0.0
    }

    /** GL thread: whether the car needs its own frames (spin, a turn, or a settling spring). */
    fun needsFrames(): Boolean = Math.abs(speedMps) > 0.4 || !settled

    internal fun reset() {
        lastMs = -1L; spin = 0.0; steer = 0.0; pitch = 0.0; pitchV = 0.0
        roll = 0.0; rollV = 0.0; accel = 0.0; dist = 0.0; settled = true
        histHead = 0; histN = 0
    }

    /** Front steer clamp, about 35 degrees. */
    const val MAX_STEER = 0.6109
    /** Suspension clamp, about 2 degrees. */
    const val MAX_TILT = 0.0349
    private const val PITCH_GAIN = 0.012
    private const val ROLL_GAIN = 0.008
    private const val SPRING_K = 60.0
    private const val SPRING_C = 15.5
    /** Spoke wash: full blur past about 8 rev/s, starting near 3. */
    private const val BLUR_LO = 18.0
    private const val BLUR_HI = 50.0
    private const val ACCEL_WINDOW_MS = 1000L
    /** A gap between drawn frames longer than this restarts the acceleration window. */
    private const val GAP_MS = 500L
    /** Ring size: a second of frames at up to 120 Hz plus slack. */
    private const val HIST = 160
}
