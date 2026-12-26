package app.vela.data

import android.util.Log
import app.vela.core.data.LowDataMode
import app.vela.core.data.NoGoogle
import app.vela.core.model.Place
import app.vela.core.showtimes.ShowtimesJson
import app.vela.core.showtimes.ShowtimesPolicy
import app.vela.core.showtimes.TheaterShowtimes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A movie theater's showtimes: one hidden page per theater opened (Google Search's own showtimes panel,
 * [app.vela.web.WebPopularTimesFetcher]), kept 30 minutes in memory. A page without a panel or with another
 * theater's is not kept. Nothing is asked for another kind of place, with "Use Vela without Google" or with
 * "Use less data". Closing the place ends the wait.
 */
@Singleton
class ShowtimesRepository @Inject constructor() {
    /** Set by Hilt in the app; tests leave it unset and stub [pageFetch] instead. */
    @Inject
    lateinit var web: app.vela.web.WebPopularTimesFetcher

    /** Test seam: the hidden-page fetch. Production delegates to the hidden WebView. */
    internal var pageFetch: (suspend (Place, String) -> String?)? = null

    /** Test seam: wall clock behind the 30-minute memory cache. */
    internal var nowMs: () -> Long = System::currentTimeMillis

    private data class Entry(val at: Long, val model: TheaterShowtimes)

    private val mem = HashMap<String, Entry>()

    suspend fun load(place: Place): TheaterShowtimes? {
        if (!ShowtimesPolicy.appliesTo(place)) {
            logSkip("not-theater")
            return null
        }
        if (place.name.isBlank()) {
            logSkip("no-name")
            return null
        }
        if (NoGoogle.enabled || LowDataMode.enabled) {
            logSkip("mode")
            return null
        }
        try {
            currentCoroutineContext().ensureActive()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        }
        val now = nowMs()
        synchronized(mem) { mem[place.id] }?.let { e ->
            if (now - e.at < MEM_TTL_MS) {
                val hit = ShowtimesJson.refreshPast(e.model, now / 1_000)
                logOk(hit.allFilms().size, hit.days.size)
                return hit
            }
        }
        val query = ShowtimesPolicy.queryFor(place.name, place.address)
        var fetched = fetchModel(place, query, now)
        // A theater far from the phone's map is not found by its name alone (Google's panel follows the searcher's area): one
        // more ask with the theater's own locality, only after a miss and only when that makes a different query.
        if (fetched.model == null && fetched.retryable) {
            ShowtimesPolicy.retryQuery(place.name, place.address, query)?.let {
                logNone("retry-with-locality")
                fetched = fetchModel(place, it, now)
            }
        }
        val model = fetched.model ?: return null
        // A different theater's showtimes are worse than none.
        if (!ShowtimesPolicy.nameMatches(place.name, model.theaterName)) {
            logNone("name-mismatch panel=${model.theaterName.take(60).replace('\n', ' ')}")
            return null
        }
        synchronized(mem) {
            if (mem.size >= MAX_MEM) mem.clear()
            mem[place.id] = Entry(now, model)
        }
        logOk(model.allFilms().size, model.days.size)
        return model
    }

    /** One page fetch and parse for [query]; [retryable] is true only for a page without a panel (an error is final). */
    private class Fetched(val model: TheaterShowtimes?, val retryable: Boolean)

    private suspend fun fetchModel(place: Place, query: String, now: Long): Fetched {
        val raw: String? = try {
            pageFetch?.invoke(place, query) ?: web.fetchShowtimesJson(place, query)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            logNone("error:${e::class.simpleName ?: "Unknown"}")
            return Fetched(null, false)
        }
        try {
            currentCoroutineContext().ensureActive()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        }
        // Up to 1.5 MB of JSON: never on the caller's (possibly main) thread.
        val model = try {
            raw?.let { withContext(Dispatchers.Default) { ShowtimesJson.parse(it, now / 1000) } }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            logNone("error:${e::class.simpleName ?: "Unknown"}")
            return Fetched(null, false)
        }
        if (model == null) {
            if (raw.isNullOrBlank() || raw.trim() == "null") logNone("no-panel")
            else logNone("parse-empty")
        }
        return Fetched(model, model == null && app.vela.core.showtimes.ShowtimesDiag.noPanelPage(raw))
    }

    private fun logSkip(reason: String) {
        runCatching { Log.i(TAG, "skip reason=$reason") }
    }

    private fun logNone(reason: String) {
        runCatching { Log.i(TAG, "none reason=$reason") }
    }

    private fun logOk(films: Int, days: Int) {
        runCatching { Log.i(TAG, "ok films=$films days=$days") }
    }

    companion object {
        const val TAG = "VelaShowtimes"
        const val MEM_TTL_MS = 30L * 60 * 1_000
        private const val MAX_MEM = 60
    }
}
