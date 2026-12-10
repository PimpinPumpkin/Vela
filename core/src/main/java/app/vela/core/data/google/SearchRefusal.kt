package app.vela.core.data.google

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore

/**
 * Search when Google refuses it ([GoogleRefusal], SPEC 5.6, When Google refuses a search). A
 * refused reply to the search, its suggestions or its later pages throws [GoogleRefusedException]
 * and is not asked again. For [holdMs] after it no search request goes to Google, so typing does
 * not add to the count that caused the refusal, and the app answers from the open search.
 */
object SearchRefusal {
    /** Seconds Google's search is left alone after a refusal. */
    const val HOLD_S = 60.0

    /** Switch `searchRefusals`, on: a refused search reply throws [GoogleRefusedException] and starts
     *  the hold; off, it is a failed reply like any other (HTTP 429 reads as drift) and nothing is held. */
    fun on(c: Calibration = CalibrationStore.latest): Boolean = c.tune("searchRefusals", 1.0) >= 0.5

    /** Dial `searchRefusalHoldS`, 0 to 600; 0 asks Google again at the next search. */
    fun holdMs(c: Calibration = CalibrationStore.latest): Long =
        (c.tune("searchRefusalHoldS", HOLD_S).coerceIn(0.0, 600.0) * 1000).toLong()

    /** When the last refusal came, on [now]'s clock; null for none. */
    @Volatile private var refusedAt: Long? = null

    /** Monotonic milliseconds. */
    fun now(): Long = System.nanoTime() / 1_000_000

    /** Google refused a search request at [at]. */
    fun refused(at: Long = now()) {
        refusedAt = at
    }

    /** Whether Google's search is left alone at [at]. The dials are read at each call, so a pushed
     *  or adb change applies to a hold already running. */
    fun held(at: Long = now(), c: Calibration = CalibrationStore.latest): Boolean {
        val r = refusedAt ?: return false
        return on(c) && at - r < holdMs(c)
    }

    /** Throws [GoogleRefusedException] while [held], before anything is sent. */
    fun check() {
        if (held()) throw GoogleRefusedException("search held after a refusal")
    }

    /** Forgets the last refusal. */
    fun clear() {
        refusedAt = null
    }
}
