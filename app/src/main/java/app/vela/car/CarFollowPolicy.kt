package app.vela.car

/**
 * When the car map goes back to following the puck by itself.
 *
 * A pan or a zoom hands the camera back after [RECENTER_MS]. Route overview used to be the one
 * state that never did: it was a plain toggle, so one tap on the overview button (or a rotary
 * knob landing on it) kept the whole remaining route framed north-up for the rest of the drive.
 * It times out too now, a little later than a pan, because the driver opened it on purpose to
 * look at the whole route.
 */
internal object CarFollowPolicy {
    const val RECENTER_MS = 6_000L   // after a pan or zoom
    const val OVERVIEW_MS = 10_000L  // after the overview button

    fun refollowDue(following: Boolean, overview: Boolean, nowMs: Long, lastPanMs: Long, overviewSinceMs: Long): Boolean =
        when {
            following -> false
            overview -> nowMs - overviewSinceMs >= OVERVIEW_MS
            else -> nowMs - lastPanMs > RECENTER_MS
        }
}
