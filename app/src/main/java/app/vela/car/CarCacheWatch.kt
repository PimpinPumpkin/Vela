package app.vela.car

/**
 * Whether the car's snapshots of the streamed map held offline (`BasemapPick.CACHED`, SPEC 10.6)
 * still draw. A snapshot waits for every source and tile and fails whole on one that fails, so a
 * cache that lacks the tile index leaves the car screen black or frozen. Plain Kotlin for the unit
 * test; [CarMapRenderer] reports each snapshot of the cached map and asks once a second, and the
 * files draw instead once this says so.
 */
internal class CarCacheWatch(private val failsMax: Int = FAILS_MAX, private val waitMs: Long = WAIT_MS) {
    private var fails = 0
    private var startedMs = 0L
    private var out = false

    /** A snapshot started at [nowMs]. */
    fun started(nowMs: Long) {
        startedMs = nowMs
        out = true
    }

    /** The snapshot drew. */
    fun drew() {
        fails = 0
        out = false
    }

    /** The snapshot failed. True when that makes [failsMax] in a row. */
    fun failed(): Boolean {
        out = false
        fails++
        return fails >= failsMax
    }

    /** A snapshot has been out longer than [waitMs] at [nowMs]. */
    fun stuck(nowMs: Long): Boolean = out && nowMs - startedMs > waitMs

    /** A new style: nothing counts from before it. */
    fun reset() {
        fails = 0
        out = false
    }

    companion object {
        /** Failed snapshots in a row that hand the car map to the files. */
        const val FAILS_MAX = 3
        /** A snapshot out this long hands the car map to the files. */
        const val WAIT_MS = 8_000L
    }
}
