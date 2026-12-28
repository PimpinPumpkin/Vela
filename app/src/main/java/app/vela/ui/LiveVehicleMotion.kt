package app.vela.ui

/**
 * The pure rules that keep a live vehicle's drawn motion continuous (no Android types):
 * how long a new fix's correction melts away, which fixes are too fast to be believed,
 * and how the Follow camera eases onto the vehicle instead of jumping.
 */
internal object VehicleMotion {
    /** Extra speed a correction may add or take away, m/s: a vehicle catches up at most this much faster than it drives. */
    const val MAX_CATCHUP_MPS = 10.0
    /** Catching up never draws a vehicle faster than this in all (80 km/h) unless its own speed is higher. */
    const val CATCHUP_TOP_MPS = 22.2
    /** The least extra speed a vehicle drawn behind catches up with, m/s (also when it already drives at [CATCHUP_TOP_MPS]). */
    const val MIN_CATCHUP_MPS = 2.0
    /** The correction cap before 11-28 (a catch-up over 40 s drew buses at 90+ km/h); now only a bound in tests. */
    const val MAX_DECAY_S = 40.0
    /** A stopped vehicle drawn ahead of its fix settles back onto it: peak rate (m/s) where the gap is small, and the longest it takes (s). */
    const val SETTLE_MPS = 12.0
    const val SETTLE_MAX_S = 30.0
    /** A fix that implies more than this (130 km/h) within [LONG_GAP_S] is a glitch, not a bus. */
    const val IMPLAUSIBLE_MPS = 36.0
    const val LONG_GAP_S = 90L
    /** Fixes in a row that may be refused; the next one is taken, so a real move is never ignored for long. */
    const val MAX_REJECTS = 2

    /**
     * Seconds a correction of [jumpM] melts over: [jumpM] is the drawn distance minus the new estimate,
     * positive when the vehicle was drawn ahead of where the fix puts it. The smoothstep's peak rate is
     * 1.5 * jump / T. Drawn ahead: T is long enough that the peak never exceeds the vehicle's speed, so it
     * slows down and never reverses; a vehicle with no speed settles back onto the fix over [SETTLE_MPS] / [SETTLE_MAX_S]
     * (it was drawn ahead by a prediction, and standing off the fix for a minute read as a bus parked 300 m from its stop). Drawn behind: it catches up at most [MAX_CATCHUP_MPS] faster, and never faster
     * than [CATCHUP_TOP_MPS] in all unless its own speed is (a 40 s cap on T used to draw buses at 90+ km/h).
     */
    fun decayS(jumpM: Double, predSpeed: Double): Double {
        val a = Math.abs(jumpM)
        if (!a.isFinite()) return VehicleTrack.CORRECTION_DECAY_S
        val v = if (predSpeed.isFinite()) Math.max(predSpeed, 0.0) else 0.0
        if (jumpM > 0.0) {
            // A stopped vehicle (no speed to slow down from) drawn ahead of its fix goes back onto it over a bounded time, never stands off it:
            // at most SETTLE_MPS at the smoothstep's peak where the gap allows, in under SETTLE_MAX_S (a 400 m gap settles in 30 s).
            if (v < 0.25) return (1.5 * a / SETTLE_MPS).coerceIn(VehicleTrack.CORRECTION_DECAY_S, SETTLE_MAX_S)
            return maxOf(1.5 * a / v, 1.5 * a / MAX_CATCHUP_MPS, VehicleTrack.CORRECTION_DECAY_S)
        }
        val extra = Math.min(MAX_CATCHUP_MPS, Math.max(CATCHUP_TOP_MPS - v, MIN_CATCHUP_MPS))
        return Math.max(1.5 * a / extra, VehicleTrack.CORRECTION_DECAY_S)
    }

    /**
     * Speed along the shape from the fix history ([histD] meters at [histT] seconds, oldest first, [n] kept)
     * to the new fix ([d] at [t]): progress since the newest kept fix at least [WINDOW_S] old, else since the
     * oldest kept one. The feed's fixes come 20-40 s apart and are ~26 s old when they arrive, so the last pair
     * alone drew a bus that sped between two stops 800 m past the stop it stood at. Null when no older fix.
     */
    fun windowSpeed(histD: DoubleArray, histT: LongArray, n: Int, d: Double, t: Long): Double? {
        if (n <= 0) return null
        var ref = 0
        for (i in 0 until n) if (t - histT[i] >= WINDOW_S) ref = i
        if (t <= histT[ref]) return null
        val v = (d - histD[ref]) / (t - histT[ref]).toDouble()
        return if (v.isFinite()) v.coerceIn(0.0, VehicleTrack.MAX_SPEED_MPS) else null
    }

    /** The speed window, s, and how long fixes are kept for it. */
    const val WINDOW_S = 90L
    const val HISTORY_S = 180L
    const val HISTORY_N = 8

    /** What is left of a [jumpM] correction [elapsedS] after it began, over [decayS]: a smoothstep, so the speed change starts and ends at zero. */
    fun eased(jumpM: Double, elapsedS: Double, decayS: Double): Double {
        if (!jumpM.isFinite()) return 0.0
        if (elapsedS <= 0.0) return jumpM
        if (decayS <= 0.0 || elapsedS >= decayS) return 0.0
        return jumpM * (1.0 - VehicleTrack.smoothstep(elapsedS / decayS))
    }

    /** True when the new fix [moveM] along the shape from the last one, [dtS] seconds later, cannot be a real move and was not refused too often already. */
    fun implausible(moveM: Double, dtS: Long, rejects: Int): Boolean {
        if (dtS <= 0L || dtS > LONG_GAP_S || rejects >= MAX_REJECTS) return false
        return moveM / dtS.toDouble() > IMPLAUSIBLE_MPS
    }

    /** The speed a reset vehicle starts with: the one its fix carries when it is readable, else 0 until a second fix gives a real one. */
    fun initialSpeed(fixSpeed: Double): Double =
        if (fixSpeed.isFinite() && fixSpeed >= 0.0) fixSpeed.coerceAtMost(VehicleTrack.MAX_SPEED_MPS) else 0.0

    // ---- Follow camera ----

    /** The first-frame glide of the Follow camera onto the vehicle, ms: about a second, longer for a far vehicle. */
    fun followEaseMs(distM: Double): Double = (700.0 + 0.6 * distM).coerceIn(800.0, 1600.0)

    /** Share of the way from where Follow began to the vehicle, [elapsedMs] into a glide of [durMs]. */
    fun followShare(elapsedMs: Double, durMs: Double): Double =
        if (durMs <= 0.0 || elapsedMs >= durMs) 1.0 else VehicleTrack.smoothstep(Math.max(0.0, elapsedMs) / durMs)

    /** Most the camera center may move in one frame after the glide, in screen pixels: a vehicle that teleports is followed in a quick glide, never a jump. */
    const val FOLLOW_MAX_STEP_PX = 60.0

    /** [stepM] cut to the per-frame cap at [metersPerPixel]. */
    fun capStep(stepM: Double, metersPerPixel: Double): Double = Math.min(stepM, FOLLOW_MAX_STEP_PX * Math.max(metersPerPixel, 1e-6))
}
