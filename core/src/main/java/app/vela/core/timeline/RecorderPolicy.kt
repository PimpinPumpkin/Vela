package app.vela.core.timeline

import app.vela.core.model.distanceTo

/** What the phone is doing, as the activity-transition API (or the AOSP motion sensors) report it. */
enum class Motion { STILL, WALKING, RUNNING, CYCLING, VEHICLE }

/** One activity transition at wall-clock [tMs]: [motion] was entered ([enter]) or left. */
data class MotionEvent(val motion: Motion, val enter: Boolean, val tMs: Long) {
    /** An ENTER of anything but STILL: the event Android lets start the recorder service from the background. */
    val startsMovement: Boolean get() = enter && motion != Motion.STILL
}

/** How the recorder asks for location while moving: interval, fastest interval, distance filter, batch delay. */
data class SamplingPlan(val intervalMs: Long, val minIntervalMs: Long, val minDistanceM: Float, val maxDelayMs: Long)

/** What [RecorderPolicy] tells the service to do. */
sealed class RecorderAction {
    /** (Re)start location updates with this plan. */
    data class Sample(val plan: SamplingPlan) : RecorderAction()

    /** Leaving a stay: write a still-proof anchor at the stay's own coordinates, timed [tMs]. */
    data class Departure(val tMs: Long) : RecorderAction()

    /** The phone has stopped: take one fix, write the arrival anchor, set the stay geofence, stop recording. */
    object ConfirmStay : RecorderAction()
}

/**
 * The timeline recorder's decisions, pure so they are unit-tested (TL-2). The service feeds it events
 * and fixes and does what it answers; nothing here touches Android.
 *
 * Idle (the phone is at a stay): [mode] is null, no location is requested, the service is not running.
 * A movement event starts recording in that mode's [plan]; the phone being STILL for [STILL_CONFIRM_MS]
 * (longer than a fix batch, so a batched fix from the last moments can still veto it)
 * (or showing no movement for [NO_MOVE_MS] when the still event was missed) confirms a new stay.
 * Whether the phone was last left at a stay ([atStay]) decides if a departure anchor is due.
 */
class RecorderPolicy(atStay: Boolean, startMs: Long) {
    var atStay: Boolean = atStay
        private set
    var mode: Motion? = null
        private set
    private var inferred = false
    private var stillSinceMs: Long? = null
    private var lastMoveMs: Long = startMs
    private var ref: TimelinePoint? = null

    /** True while the recorder samples location (a movement mode is set). */
    val recording: Boolean get() = mode != null

    fun onMotion(e: MotionEvent): List<RecorderAction> = when {
        e.motion == Motion.STILL && e.enter -> {
            if (stillSinceMs == null) stillSinceMs = e.tMs // a repeated report does not push the stay later
            emptyList()
        }
        e.motion == Motion.STILL -> {
            // Leaving still without a new activity named: movement started, kind unknown.
            stillSinceMs = null
            lastMoveMs = maxOf(lastMoveMs, e.tMs)
            if (mode == null) beginMoving(e.tMs, Motion.WALKING, true) else leaveStay(e.tMs)
        }
        e.enter -> {
            stillSinceMs = null
            lastMoveMs = maxOf(lastMoveMs, e.tMs)
            beginMoving(e.tMs, e.motion, false)
        }
        else -> emptyList() // leaving a moving activity: the next ENTER (or STILL) follows
    }

    /** A hint that the phone moved with no activity named: a geofence EXIT, or the AOSP significant-motion trigger. */
    fun onMovementHint(tMs: Long): List<RecorderAction> {
        stillSinceMs = null
        lastMoveMs = maxOf(lastMoveMs, tMs)
        return if (mode != null) leaveStay(tMs) else beginMoving(tMs, Motion.WALKING, true)
    }

    /** A fix arrived (already accepted by [shouldStore]); [speedMs] is its speed when it has one. */
    fun onFix(p: TimelinePoint, speedMs: Float?): List<RecorderAction> {
        val r = ref
        var moved = speedMs != null && speedMs >= MOVING_SPEED_M_S
        if (r == null) {
            ref = p
        } else {
            val slack = (if (r.acc.isNaN()) 0.0 else r.acc) + (if (p.acc.isNaN()) 0.0 else p.acc)
            if (r.location.distanceTo(p.location) >= maxOf(MOVE_EPS_M, slack)) moved = true
            // The same place seen more accurately: measure from that fix from now on.
            else if (!moved && !p.acc.isNaN() && (r.acc.isNaN() || p.acc < r.acc)) ref = p
        }
        if (moved) {
            ref = p
            // A batched fix from before the stop can arrive after it: it neither cancels the still nor rolls time back.
            lastMoveMs = maxOf(lastMoveMs, p.t)
            if (stillSinceMs?.let { p.t >= it } == true) stillSinceMs = null
        }
        val m = mode
        // A mode that was guessed (no event named it) only ever moves up to a faster one, so a red light is not a walk.
        if (m != null && inferred && speedMs != null) {
            val want = motionForSpeed(speedMs)
            if (rank(want) > rank(m)) {
                mode = want
                return listOf(RecorderAction.Sample(plan(want)))
            }
        }
        return emptyList()
    }

    /** Called every [TICK_MS] while recording. */
    fun onTick(nowMs: Long): List<RecorderAction> {
        if (mode == null) return emptyList()
        val still = stillSinceMs
        if (still != null && nowMs - still >= STILL_CONFIRM_MS && lastMoveMs <= still + CLOCK_SKEW_MS) return listOf(RecorderAction.ConfirmStay)
        if (nowMs - lastMoveMs >= NO_MOVE_MS) return listOf(RecorderAction.ConfirmStay)
        return emptyList()
    }

    /** When the stay being confirmed began: the still event's time, else the last movement. */
    fun stayStartMs(nowMs: Long): Long = minOf(nowMs, stillSinceMs ?: lastMoveMs)

    /** The service wrote the arrival anchor and the geofence: back to idle at a stay. */
    fun onStayConfirmed(nowMs: Long) {
        atStay = true
        mode = null
        inferred = false
        stillSinceMs = null
        ref = null
        lastMoveMs = nowMs
    }

    private fun beginMoving(tMs: Long, m: Motion, guessed: Boolean): List<RecorderAction> {
        val out = ArrayList<RecorderAction>(leaveStay(tMs))
        if (mode != m) {
            mode = m
            out += RecorderAction.Sample(plan(m))
        }
        inferred = guessed
        ref = null
        return out
    }

    private fun leaveStay(tMs: Long): List<RecorderAction> {
        if (!atStay) return emptyList()
        atStay = false
        return listOf(RecorderAction.Departure(tMs))
    }

    private fun rank(m: Motion) = when (m) {
        Motion.VEHICLE -> 3
        Motion.CYCLING -> 2
        Motion.RUNNING -> 1
        else -> 0
    }

    companion object {
        /** The phone being STILL this long (and not moving by its fixes) confirms a stay. */
        const val STILL_CONFIRM_MS = 90_000L
        /** Slack between the event clock and the fix clock when asking "did it move after it stopped". */
        const val CLOCK_SKEW_MS = 5_000L
        /** No movement by the fixes for this long confirms a stay even if the still event never came. */
        const val NO_MOVE_MS = 3 * 60_000L
        /** The service checks the policy this often while recording. */
        const val TICK_MS = 30_000L
        /** A fix this far from the last moving one (or beyond both accuracies) counts as movement. */
        const val MOVE_EPS_M = 60.0
        const val MOVING_SPEED_M_S = 1.5f
        /** The stay geofence: 150 m, EXIT only, reported within 5 minutes (the cheap setting). */
        const val STAY_RADIUS_M = 150f
        const val GEOFENCE_RESPONSIVENESS_MS = 300_000
        /** Fixes worse than this are not stored. */
        const val MAX_ACCURACY_M = 100f
        /** The same fix twice (two feeds, or a jitter in place) inside this time and distance is stored once. */
        const val REPEAT_MS = 20_000L
        const val REPEAT_M = 15.0

        /** Sampling per mode: driving and cycling every 10 s, walking every 20 s, always batched to one wake a minute. */
        fun plan(m: Motion): SamplingPlan = when (m) {
            Motion.VEHICLE -> SamplingPlan(10_000L, 5_000L, 20f, 60_000L)
            Motion.CYCLING -> SamplingPlan(10_000L, 5_000L, 15f, 60_000L)
            Motion.RUNNING -> SamplingPlan(10_000L, 5_000L, 10f, 60_000L)
            Motion.WALKING, Motion.STILL -> SamplingPlan(20_000L, 10_000L, 10f, 60_000L)
        }

        /** A mode guessed from speed alone (m/s): the bands the day view uses for a trip's mode. */
        fun motionForSpeed(speedMs: Float): Motion = when {
            speedMs >= 6.5f -> Motion.VEHICLE
            speedMs >= 3.5f -> Motion.CYCLING
            else -> Motion.WALKING
        }

        /** Whether a fix is worth a line in the day file: accurate enough, and not a repeat of [prev]. */
        fun shouldStore(prev: TimelinePoint?, p: TimelinePoint): Boolean {
            if (!p.acc.isNaN() && p.acc > MAX_ACCURACY_M) return false
            if (prev != null && Math.abs(p.t - prev.t) < REPEAT_MS && prev.location.distanceTo(p.location) < REPEAT_M) return false
            return true
        }
    }
}
