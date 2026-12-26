package app.vela.ui.map.car

/**
 * When the 3D car may draw: at most once per display frame, and not at all while nothing wants a
 * frame. Pure bookkeeping (no Android types) so the rule is unit tested; [CarGlView] owns the
 * Choreographer and the GL thread and asks this class what to do.
 *
 * - [wake] (a new pose, a size change, a lights timer) marks the car dirty and returns true when the
 *   caller must post a vsync callback; any number of wakes before that vsync share one callback.
 * - [onVsync] runs in the vsync callback and returns true when a draw should be posted: the car is
 *   dirty or is animating (wheels, suspension). The draw itself reads the NEWEST pose.
 * - [settle] runs on the GL thread after a draw (or a skipped one) with whether motion needs the
 *   next frame, and returns true when the caller must post another vsync callback.
 */
class CarDrawScheduler {
    private var framePending = false
    private var dirty = false
    private var continuous = false

    @Synchronized fun wake(): Boolean {
        dirty = true
        return arm()
    }

    @Synchronized fun onVsync(): Boolean {
        framePending = false
        if (!dirty && !continuous) return false
        dirty = false
        return true
    }

    @Synchronized fun settle(animating: Boolean): Boolean {
        continuous = animating
        return animating && arm()
    }

    @Synchronized fun reset() {
        framePending = false; dirty = false; continuous = false
    }

    private fun arm(): Boolean {
        if (framePending) return false
        framePending = true
        return true
    }
}
