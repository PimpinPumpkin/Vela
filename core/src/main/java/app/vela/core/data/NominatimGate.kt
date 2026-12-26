package app.vela.core.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Nominatim's usage policy allows one request a second at most. Every reverse lookup passes
 * here: lookups start at least [OpenServiceDials.nominatimGapMs] apart, app-wide, in the order
 * they came. A second caller waits its turn and no lookup is dropped; a caller canceled while it
 * waits leaves the line without using a turn. With `nominatimOff` set the lookup is not made and
 * the caller gets null, as from a failed one.
 */
class NominatimGate(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val line = Mutex()
    /** When the last lookup started, on [clock]. Read and written under [line] only. */
    private var lastStart: Long? = null

    suspend fun <T> pass(lookup: suspend () -> T?): T? {
        if (OpenServiceDials.nominatimOff()) return null
        line.withLock {
            lastStart?.let { prev ->
                val wait = prev + OpenServiceDials.nominatimGapMs() - clock()
                if (wait > 0) sleep(wait)
            }
            lastStart = clock()
        }
        return lookup()
    }

    companion object {
        /** Every Nominatim lookup of the process waits its turn here (Nominatim's usage policy). */
        val SHARED = NominatimGate()
    }
}
