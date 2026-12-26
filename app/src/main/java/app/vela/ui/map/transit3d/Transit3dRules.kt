package app.vela.ui.map.transit3d

/**
 * Whether a visible vehicle changed enough since the last DRAWN frame to be worth a new frame (pure, unit tested): it moved
 * [movePx] screen pixels or turned [headDeg] degrees. A camera change always draws and is decided elsewhere.
 */
internal class FrameChangeRule(val movePx: Double, val headDeg: Double) {
    /** [movedM] ground meters since the last drawn frame, [mppPx] meters per screen pixel there. */
    fun moved(movedM: Double, mppPx: Double): Boolean = movedM > movePx * mppPx

    /** Heading [a] against [b], degrees clockwise; unknown (NaN) on either side counts as turned. A rule without a heading limit never turns. */
    fun turned(a: Double, b: Double): Boolean {
        if (!(headDeg > 0.0)) return false
        if (a.isNaN() || b.isNaN()) return true
        var d = Math.abs(a - b) % 360.0
        if (d > 180.0) d = 360.0 - d
        return d >= headDeg
    }
}

/**
 * When the overlay may skip a display frame (pure, unit tested). While the camera moves, and until it has been still
 * for [STILL_MS], every display frame is drawn (a skipped frame shows the vehicles one camera behind the map); after
 * that at most [capHz] drawn frames a second (0 = no cap).
 */
internal object CapRule {
    const val STILL_MS = 250.0

    /** Milliseconds to wait before the next draw, 0 = draw now. */
    fun waitMs(capHz: Double, sinceCamMoveMs: Double, sinceDrawMs: Double): Double {
        if (!(capHz > 0.0) || sinceCamMoveMs < STILL_MS) return 0.0
        return Math.max(0.0, 1000.0 / capHz - sinceDrawMs)
    }

    /**
     * How long the loop rests after a DRAWN frame: [restMs] (the move rule's answer, 0 = next vsync) or, when the cap will hold the next draw
     * anyway (camera still), until the cap's wait is nearly over, so no callback runs only to find the cap in the way. Each callback costs a
     * Choreographer vsync request (a binder call) on the UI thread. [earlyMs] = the wake margin, [minMs] = the shortest rest worth posting.
     */
    fun restAfterDraw(capHz: Double, sinceCamMoveMs: Double, restMs: Long, earlyMs: Double, minMs: Long): Long {
        if (restMs < 0L) return restMs
        val w = waitMs(capHz, sinceCamMoveMs, 0.0) - earlyMs
        return if (w < minMs) restMs else Math.max(restMs, w.toLong())
    }
}

/** The vehicle pass on a still camera (pure, unit tested): the overlay moves every vehicle itself, the pass only needs to look again now and then. */
internal object IdlePass {
    const val IDLE_PASS_MS = 250L

    /** Skip this pass: [armed] (still camera, nothing picked, overlay drawing) and the last full pass is younger than [IDLE_PASS_MS]. */
    fun skip(armed: Boolean, sinceFullPassMs: Long): Boolean = armed && sinceFullPassMs in 0 until IDLE_PASS_MS
}

/** Which vehicles count when deciding whether a frame changed (pure, unit tested): the screen and a margin around it. */
internal object ScreenGate {
    /** Margin around the screen, as a fraction of its long side: covers a long vehicle's half length and its badge. */
    const val MARGIN = 0.15

    fun visible(sx: Double, sy: Double, w: Double, h: Double): Boolean {
        val m = MARGIN * Math.max(w, h)
        return sx >= -m && sx <= w + m && sy >= -m && sy <= h + m
    }
}

/** At most one overlay frame per display frame (pure, unit tested): every Choreographer callback of one vsync carries the same frame time. */
internal class FrameGate {
    private var lastVsync = Long.MIN_VALUE

    /** True for the first call at [vsyncNs], false for any further call in the same display frame. */
    fun tryDraw(vsyncNs: Long): Boolean {
        if (vsyncNs == lastVsync) return false
        lastVsync = vsyncNs
        return true
    }
}
