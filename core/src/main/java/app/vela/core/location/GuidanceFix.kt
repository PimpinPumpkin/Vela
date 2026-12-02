package app.vela.core.location

import app.vela.core.model.LatLng

/**
 * The live position guidance steers by, shared by both feeds of the one nav engine: the phone's
 * (the map's view model) and the car screen's (`VelaCarSession`, which is what runs under
 * Android Auto, Android Automotive, Gearslip and myCar). One [PositionFilter] serves both, so a
 * drive that moves from one feed to the other keeps its model, and a fix both feeds receive is
 * handed to the engine once.
 *
 * The phone's feed is the drive's when it runs: it records the trip and gates the speed. It
 * marks each fix it hands the engine ([phoneFed]); the car's feed stands down while that mark is
 * fresh ([phoneFeeding]) and steers on its own only when the phone app is closed, as on an
 * Automotive head unit or a projection with the phone locked.
 *
 * With FreeFused switched off ([rawWhen]), guidance steers by the GPS fix as it came, as
 * before the filter. The filter is still fed, so switching it back on mid-drive finds it current.
 */
object GuidanceFix {
    /** How long after the phone's feed last handed the engine a fix the car's stands down. */
    const val PHONE_FRESH_MS = 2_500L

    private val filter = PositionFilter()
    private var lastT = Double.NaN
    private var lastOut: PositionFilter.Out? = null
    private var startFix: LatLng? = null
    private var startCourse: Double? = null

    @Volatile private var phoneFedAtMs = 0L

    /** True while guidance steers by the raw GPS fix: Settings > Navigation "FreeFused" off, or
     *  the remote settings' `freeFusedOff` dial. Asked once a fix. */
    @Volatile var rawWhen: () -> Boolean = { false }

    /** One fix taken by [PositionFilter.update]. [fresh] false: this fix (by its time) was taken
     *  already, by the other feed, and is not to be handed to the engine again. [raw]: [out] is
     *  the fix as it came, because FreeFused is off. */
    class Take(val out: PositionFilter.Out, val fresh: Boolean, val raw: Boolean = false)

    @Synchronized
    fun take(
        fix: LatLng, tSec: Double, accuracyM: Double?, speedMps: Double?, speedAccMps: Double?,
        bearingDeg: Double?, bearingAccDeg: Double?, still: Boolean,
    ): Take {
        val raw = rawWhen()
        lastOut?.let { if (tSec == lastT) return Take(it, fresh = false, raw = raw) }
        val fused = filter.update(fix, tSec, accuracyM, speedMps, speedAccMps, bearingDeg, bearingAccDeg, still)
        val out = if (raw) PositionFilter.Out(fix, true, accuracyM ?: fused.sigmaM) else fused
        lastT = tSec
        lastOut = out
        startFix = fix.takeIf { out.accepted && accuracyM != null && accuracyM in 0.0..50.0 }
        val moving = speedMps != null && speedMps.isFinite() && speedMps >= Stillness.SLOW_MPS &&
            (speedAccMps == null || speedAccMps in 0.0..<speedMps)
        startCourse = bearingDeg?.takeIf {
            it.isFinite() && moving && accuracyM != null && accuracyM <= Stillness.ACC_TRUST_M &&
                (bearingAccDeg == null || bearingAccDeg in 0.0..45.0)
        }
        return Take(out, fresh = true, raw = raw)
    }

    class Start(val position: LatLng, val courseDeg: Double?)

    /** Use the accepted guidance position only for the same GPS measurement on the boot clock. */
    @Synchronized
    internal fun forStart(origin: LatLng, tSec: Double, nowSec: Double): Start? {
        val ageMs = (nowSec - lastT) * 1000.0
        if (tSec <= 0 || tSec != lastT || origin != startFix || ageMs !in 0.0..<PHONE_FRESH_MS.toDouble()) return null
        return lastOut?.let { Start(it.position, startCourse) }
    }

    /** The phone's feed handed the engine a fix at [nowMs] (elapsed realtime). */
    fun phoneFed(nowMs: Long) {
        phoneFedAtMs = nowMs
    }

    /** The phone's feed is running: the car's stands down. */
    fun phoneFeeding(nowMs: Long): Boolean = phoneFedAtMs > 0L && nowMs - phoneFedAtMs < PHONE_FRESH_MS

    /** Start over (tests). */
    @Synchronized
    fun reset() {
        filter.reset()
        lastT = Double.NaN
        lastOut = null
        startFix = null
        startCourse = null
        phoneFedAtMs = 0L
        rawWhen = { false }
    }
}
