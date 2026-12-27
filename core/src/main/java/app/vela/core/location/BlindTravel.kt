package app.vela.core.location

import app.vela.core.config.CalibrationStore
import kotlin.math.exp

/**
 * How far a drive has gone while no fix comes: a tunnel, a parking structure, a feed that stalled
 * (SPEC 4.6, Tunnels). The car is taken to keep the speed it had, counted from the last fix, until
 * the phone's motion sensor says it stands still. Not thread safe: one loop drives it.
 *
 * [second] is called once a second for the whole drive, fixes or not, so the sensor's answer is
 * already settled when the fixes stop, and so a car too smooth for the sensor is known: one that
 * read at rest while the GPS had it moving is not asked again on that drive.
 */
class BlindTravel {
    private val window = ArrayDeque<Boolean>()
    private var cruise = 0
    private var cruiseRest = 0

    private var alongM = Double.NaN
    private var capM = 0.0
    private var speed = 0.0
    /** The speed the car is taken to keep. */
    val speedMps: Double get() = speed
    /** The speed right now: [speed], or less while the car picks it up again after a stop. */
    private var rolling = 0.0
    private var blindM = 0.0

    /** Whether an estimate is running. */
    val running: Boolean get() = !alongM.isNaN()

    /** One guess: [alongM] meters along the route at [speedMps]. */
    data class Guess(val alongM: Double, val speedMps: Double)

    /** One second of the drive: the sensor's flag ([Stillness.still]) and the speed of a fresh fix, null with none. */
    fun second(still: Boolean, fixSpeedMps: Double?) {
        window.addLast(still)
        while (window.size > REST_WINDOW_S) window.removeFirst()
        if (fixSpeedMps != null && fixSpeedMps >= CRUISE_MPS) {
            cruise++
            if (readsAtRest()) cruiseRest++
        }
    }

    private fun readsAtRest(): Boolean {
        val share = restShare()
        return share > 0.0 && window.size >= REST_WINDOW_S && window.count { it } >= share * window.size
    }

    /** The sensor has read at rest for [REST_SHARE] of the last [REST_WINDOW_S] seconds, in a car it can tell moving from standing. */
    val atRest: Boolean get() = cruise >= CRUISE_MIN_S && cruiseRest <= cruise * CRUISE_REST_MAX && readsAtRest()

    /** The fixes stopped [quietS] seconds ago at [fromM] along the route and [speedMps]; the estimate never passes [capM]. */
    fun start(fromM: Double, capM: Double, speedMps: Double, quietS: Double) {
        alongM = fromM
        this.capM = capM
        speed = speedMps
        rolling = speedMps
        blindM = 0.0
        if (hold()) advance(quietS)
    }

    /** [dtS] seconds on: where the car is taken to be, at speed 0 while it stands. Null while the
     *  estimate waits at [capM] or past its limit. */
    fun next(dtS: Double): Guess? {
        if (!running) return null
        if (hold()) {
            val ramp = ramp()
            if (atRest) {
                if (ramp > 0.0) rolling = 0.0
                return Guess(alongM, 0.0)
            }
            rolling = if (ramp > 0.0) minOf(speed, rolling + ramp * dtS) else speed
        } else {
            speed *= exp(-dtS / DECAY_S)
            if (speed < MIN_SPEED_MPS) return null
            rolling = speed
        }
        if (blindM > maxM() || alongM >= capM) return null
        advance(dtS)
        return Guess(alongM, rolling)
    }

    private fun advance(dtS: Double) {
        val step = minOf(rolling * dtS, (capM - alongM).coerceAtLeast(0.0))
        alongM += step
        blindM += step
    }

    /** The drive's line was replaced while blind (a traffic re-check): the same car, [fromM] along the new line. */
    fun onto(fromM: Double, capM: Double) {
        if (!running) return
        alongM = fromM
        this.capM = capM
    }

    /** Fixes are back, or the drive cannot be estimated any more. */
    fun stop() { alongM = Double.NaN }

    /** A new drive: another car, or the phone held another way. */
    fun reset() {
        stop()
        window.clear()
        cruise = 0
        cruiseRest = 0
    }

    companion object {
        /** Under this no estimate starts: a standstill at signal loss. */
        const val MIN_SPEED_MPS = 1.5

        /** Seconds of the sensor's flag looked at. On 39 recorded drives the raw flag read at rest
         *  for 12% of the seconds above 8 m/s; this window at [REST_SHARE] for 1.5%. */
        const val REST_WINDOW_S = 10
        const val REST_SHARE = 0.8

        /** The sensor is believed only after [CRUISE_MIN_S] seconds at [CRUISE_MPS] or more in which
         *  it read at rest at most [CRUISE_REST_MAX] of the time (7% on the worst of those drives). */
        const val CRUISE_MPS = 8.0
        const val CRUISE_MIN_S = 20
        const val CRUISE_REST_MAX = 0.1

        /** The most travel guessed without a fix (dial `tunnelMaxM`). */
        const val MAX_M = 10_000.0

        /** How fast a car that stood picks its speed up again, m/s² (dial `tunnelRampMps2`; 0 gives
         *  it the whole speed at once). Outages of 120 s from 15 m/s or more with a stop in them, cut
         *  into 41 recorded drives: off by a median of 338 m, against 448 m at once; with no stop
         *  in them 193 m against 182 m, from the seconds a moving car reads at rest. */
        const val RAMP_MPS2 = 1.0

        /** With `tunnelHold` off: the speed fades with this time constant and travel stops at [FADE_MAX_M]. */
        const val DECAY_S = 60.0
        const val FADE_MAX_M = 3_000.0

        /** The speed is kept (dial `tunnelHold`); off, it fades as it did before. */
        fun hold() = CalibrationStore.latest.tune("tunnelHold", 1.0) >= 0.5
        private fun maxM() = if (hold()) CalibrationStore.latest.tune("tunnelMaxM", MAX_M).coerceIn(500.0, 30_000.0) else FADE_MAX_M
        private fun ramp() = CalibrationStore.latest.tune("tunnelRampMps2", RAMP_MPS2).let { if (it <= 0.0) 0.0 else it.coerceIn(0.2, 5.0) }
        private fun restShare() = CalibrationStore.latest.tune("tunnelRestShare", REST_SHARE).let { if (it <= 0.0) 0.0 else it.coerceIn(0.5, 1.0) }
    }
}
