package app.vela.ui.map

/**
 * When the building-overlay gate may run its probes (SPEC 6.4). A probe is a
 * `queryRenderedFeatures` call, which waits on the render thread, and the events that ask for a
 * verdict can fire every frame, so this bounds how often a run starts whatever asks. Main thread
 * only. The view keeps the verdict, the probe points and the run's frames; this keeps the clock.
 */
internal class OverlayGate {
    /** A run is under way: one probe a frame until it ends or stops. */
    var running = false
        private set
    private var startedMs = NEVER
    private var endedMs = NEVER
    private var busyUntilMs = NEVER
    private var tilesLoading = false

    /** A map frame finished; [fully] is false while tiles are still loading. */
    fun frame(fully: Boolean) {
        if (!fully) tilesLoading = true
    }

    /** The map finished rendering: true when tiles landed since the last call. Only that can change
     *  the verdict of a view the gate has judged; a redraw of the puck or a line cannot. */
    fun tilesLanded(): Boolean = tilesLoading.also { tilesLoading = false }

    /**
     * What to do when asked for a verdict on the view [key]: [PROBE] now, [SKIP] (nothing new to
     * judge, wait for the next event), or the milliseconds after which to ask again. [lastKey] is
     * the view of the last verdict, [dirty] that tiles landed since it (or it was not kept),
     * [nav] that a drive's camera follows the car, [sinceMoveMs] how long ago the camera last moved.
     */
    fun decide(nowMs: Long, key: String, lastKey: String, dirty: Boolean, nav: Boolean, sinceMoveMs: Long): Long {
        if (running) return SKIP
        val newView = key != lastKey
        // A drive's camera never rests and loads tiles all the time: once per cell.
        if (!newView && (nav || !dirty)) return SKIP
        // Counted from the end of the last run: a run whose probes waited long ends late, and the
        // next starts a whole gap after it, never at once.
        val floor = maxOf(endedMs + MIN_GAP_MS, busyUntilMs) - nowMs
        if (floor > 0) return floor
        // The same view, asked again because tiles landed, while the camera moves: a camera that
        // follows a fix loads tiles at its edges all the time, so each gap would start another
        // run. Within a cell it asks again after MOVING_GAP_MS, or once the camera has been still
        // for STILL_MS.
        if (!newView && sinceMoveMs < STILL_MS) {
            val again = startedMs + MOVING_GAP_MS - nowMs
            if (again > 0) return minOf(again, STILL_MS - sinceMoveMs)
        }
        return PROBE
    }

    fun started(nowMs: Long) {
        running = true
        startedMs = nowMs
    }

    /** One probe of the run waited [waitedMs] on the render thread. False: the render thread is
     *  busy (a map just shown again, a hot phone, a frame cap), so the run stops here with no
     *  verdict ([busy]). */
    fun probed(nowMs: Long, waitedMs: Long, slowMs: Long): Boolean {
        if (waitedMs <= slowMs) return true
        busy(nowMs)
        return false
    }

    /** The run stops with no verdict because the render thread is busy: the next waits [BUSY_GAP_MS]. */
    fun busy(nowMs: Long) {
        ended(nowMs)
        busyUntilMs = nowMs + BUSY_GAP_MS
    }

    /** The run finished, or stopped for a reason of its own (the style went away). */
    fun ended(nowMs: Long) {
        running = false
        endedMs = nowMs
    }

    companion object {
        /**
         * The render thread is behind: the camera moved within [STILL_MS], after the last frame the
         * map finished, and that frame is over [BEHIND_MS] old. A probe now would wait for the frame
         * it owes. Uptime milliseconds. A camera at rest never counts, so a move that draws nothing
         * cannot hold the gate shut.
         */
        fun renderBehind(nowMs: Long, lastMoveMs: Long, lastFrameMs: Long): Boolean =
            nowMs - lastMoveMs < STILL_MS && lastMoveMs > lastFrameMs && nowMs - lastFrameMs > BEHIND_MS

        const val PROBE = 0L
        const val SKIP = -1L
        /** The least time between the end of one run and the start of the next. */
        const val MIN_GAP_MS = 1200L
        /** After a probe that waited over the limit. */
        const val BUSY_GAP_MS = 10_000L
        /** A moving camera asks again about the cell it is in this often. */
        const val MOVING_GAP_MS = 4_000L
        /** The camera is still once it has not moved for this long. */
        const val STILL_MS = 1_000L
        /** A frame owed for longer than this means the render thread is behind. */
        const val BEHIND_MS = 250L
        /** A probe that waits longer than this on the render thread stops the run (the
         *  `overlayProbeSlowMs` dial). A Pixel 4a answers one in a few milliseconds. */
        const val SLOW_PROBE_MS = 50L
        private const val NEVER = Long.MIN_VALUE / 4
    }
}
