package app.vela.core.airport

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Live security waits by IATA code. A reply is kept [ttlMs] (3 minutes); a failed lookup is kept [failTtlMs] so
 * reopening a sheet does not hammer a feed that just failed. Concurrent callers for one airport share one request.
 * [forAirport] never throws except [CancellationException].
 */
class AirportWaitRepository(
    private val adapters: Map<String, AirportAdapter> = AirportAdapters.default(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = 3 * 60_000L,
    private val failTtlMs: Long = 30_000L,
) {
    private class Entry(val at: Long, val wait: AirportWait?)

    private val cache = HashMap<String, Entry>()
    private val locks = HashMap<String, Mutex>()

    private fun key(iata: String) = iata.trim().uppercase()

    fun isSupported(iata: String): Boolean = key(iata) in adapters

    /** True while asking would first read the airport's web page: only its page and the directions do that. */
    fun needsPage(iata: String): Boolean = adapters[key(iata)]?.needsPage(key(iata)) == true

    /** The cached answer, without a request; null when absent, stale, or the last attempt failed. */
    fun cached(iata: String): AirportWait? = fresh(key(iata))?.wait

    @Synchronized private fun fresh(k: String): Entry? {
        val e = cache[k] ?: return null
        val age = clock() - e.at
        return if (age in 0 until (if (e.wait != null) ttlMs else failTtlMs)) e else null
    }

    @Synchronized private fun store(k: String, wait: AirportWait?) {
        cache[k] = Entry(clock(), wait)
    }

    @Synchronized private fun lockFor(k: String): Mutex = locks.getOrPut(k) { Mutex() }

    suspend fun forAirport(iata: String): AirportWait? {
        val k = key(iata)
        val adapter = adapters[k] ?: return null
        fresh(k)?.let { return it.wait }
        return lockFor(k).withLock {
            fresh(k)?.let { return@withLock it.wait }
            val wait = try {
                adapter.fetch(k)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            store(k, wait)
            wait
        }
    }
}
