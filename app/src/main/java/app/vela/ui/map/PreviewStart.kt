package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo

/**
 * Directions opened before the phone has a live position start from its last known one, which can
 * be the town before. This remembers that start, and when a live fix lies elsewhere the open
 * chooser asks again from there (SPEC 4.1, Where a preview starts). The view model's fix
 * collector and [MapViewModel] `route` are its only callers, both on the main thread.
 */
internal class PreviewStart {
    private var waiting = false
    private var from: LatLng? = null
    private var asks = 0
    /** The next ask is the one [onFix] called for. */
    private var own = false

    /** Routes were asked from [here]. [live]: a current fix, or a start that is not the phone's
     *  position, so there is nothing to wait for. */
    fun asked(here: LatLng?, live: Boolean) {
        when {
            !live -> { waiting = true; from = here }
            !own -> settle() // the ask a coarse fix brought goes on waiting for a better one
        }
        own = false
    }

    /** True when the chooser should ask again: the fix at [here], good to [accuracyM], is more than
     *  [MOVED_M] and more than its own accuracy from the start asked from. A fix of [GOOD_M] settles
     *  it either way; a coarser one leaves the start waiting for a better one, [ASKS] asks at most. */
    fun onFix(here: LatLng, accuracyM: Double?): Boolean {
        if (!waiting) return false
        val acc = accuracyM ?: MOVED_M
        val start = from
        val again = start == null || here.distanceTo(start) > maxOf(MOVED_M, acc)
        if (again) { asks++; from = here; own = true }
        if (acc <= GOOD_M || asks >= ASKS) settle()
        return again
    }

    private fun settle() { waiting = false; from = null; asks = 0 }

    companion object {
        /** About a block: a start nearer than this gives the same routes. */
        const val MOVED_M = 150.0
        const val GOOD_M = 100.0
        const val ASKS = 3
    }
}
