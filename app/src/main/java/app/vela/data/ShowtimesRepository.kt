package app.vela.data

import android.util.Log
import app.vela.core.data.LowDataMode
import app.vela.core.data.NoGoogle
import app.vela.core.model.Place
import app.vela.core.showtimes.ListingSites
import app.vela.core.showtimes.SchemaShowtimes
import app.vela.core.showtimes.ShowtimesDiag
import app.vela.core.showtimes.ShowtimesJson
import app.vela.core.showtimes.ShowtimesPolicy
import app.vela.core.showtimes.TheaterShowtimes
import app.vela.core.showtimes.TheaterSite
import app.vela.core.util.PlaceZones
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A movie theater's showtimes from one of three sources, never two: Google Search's own showtimes panel
 * (one hidden page, [app.vela.web.WebPopularTimesFetcher]); when that gives none or with "Use Vela
 * without Google", the data on the theater's own web site ([TheaterSite]); and when that has none either,
 * a cinema listing site of its country ([ListingSites]). Kept 30 minutes in memory. A page without a panel
 * or with another theater's is not kept. Nothing is asked for another kind of place or with "Use less
 * data". Closing the place ends the wait.
 */
@Singleton
class ShowtimesRepository @Inject constructor() {
    /** Set by Hilt in the app; tests leave it unset and stub [pageFetch] instead. */
    @Inject
    lateinit var web: app.vela.web.WebPopularTimesFetcher

    /** For the theater's own site; tests leave it unset and set [site] instead. */
    @Inject
    lateinit var http: OkHttpClient

    /** The theater-site source. */
    internal var site: TheaterSite? = null
        get() = field ?: (if (::http.isInitialized) TheaterSite(http).also { field = it } else null)

    /** The listing sites, asked through [site] and its rules. */
    private val listings by lazy { site?.let { ListingSites(it) } }

    /** Settings > Places "Showtimes from cinema listing sites". */
    internal var listingsOn: () -> Boolean = { app.vela.ui.ListingShowtimes.on.value }

    /** Theaters no listing site had, and when: not asked again for [HOLD_MS]. */
    private val unlisted = HashMap<String, Long>()

    /** Test seam: the hidden-page fetch. Production delegates to the hidden WebView. */
    internal var pageFetch: (suspend (Place, String) -> String?)? = null

    /** Test seam: wall clock behind the 30-minute memory cache. */
    internal var nowMs: () -> Long = System::currentTimeMillis

    private data class Entry(val at: Long, val model: TheaterShowtimes)

    private val mem = HashMap<String, Entry>()

    /** Theaters Google gave nothing for, and when: not asked again for [HOLD_MS]. */
    private val missed = HashMap<String, Long>()

    /** Sites that answered without a screening, and when: not asked again for [HOLD_MS]. */
    private val siteEmpty = HashMap<String, Long>()

    /** The pause after Google refuses a page, shared with the popular times and the reviews. Hilt gives the app's one. */
    private var pause = app.vela.web.GooglePagePause()

    @Inject
    fun usePause(shared: app.vela.web.GooglePagePause) {
        pause = shared
    }

    /** The pause as read and written here; tests keep it in their own variable. */
    internal var readHeld: () -> Long = { pause.read() }
    internal var writeHeld: (Long) -> Unit = { pause.write(it) }

    /** [details] (the place with its website and address) is asked for only when Google gives nothing, so it
     *  may wait for them. */
    suspend fun load(place: Place, details: suspend () -> Place = { place }): TheaterShowtimes? {
        if (!ShowtimesPolicy.wants(place)) {
            logSkip("not-theater")
            return null
        }
        if (place.name.isBlank()) {
            logSkip("no-name")
            return null
        }
        if (LowDataMode.enabled) {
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
                logOk(hit)
                return hit
            }
        }
        // A place only its category or name calls a cinema: its own site, never Google.
        val google = if (NoGoogle.enabled || !ShowtimesPolicy.appliesTo(place)) null else fromGoogle(place, now)
        val model = google ?: details().let { d -> fromSite(d, now) ?: fromListing(d, now) } ?: return null
        synchronized(mem) {
            if (mem.size >= MAX_MEM) mem.clear()
            mem[place.id] = Entry(now, model)
        }
        logOk(model)
        return model
    }

    /** One ask of Google per theater opened, its locality in the query from the start: a theater far from the
     *  phone's map is not found by its name alone (Google's panel follows the searcher's area). None during the
     *  pause after a refusal, nor again within [HOLD_MS] for a theater it gave nothing for. */
    private suspend fun fromGoogle(place: Place, now: Long): TheaterShowtimes? {
        // A stored end further off than a whole pause means the phone's clock moved: not kept.
        if (readHeld() - now in 1..HOLD_MS) {
            logSkip("held")
            return null
        }
        if (synchronized(mem) { missed[place.id] }?.let { now - it < HOLD_MS } == true) {
            logSkip("asked")
            return null
        }
        val model = fetchModel(place, ShowtimesPolicy.searchQuery(place.name, place.address), now)
        // A different theater's showtimes are worse than none.
        val ours = model?.takeIf { ShowtimesPolicy.nameMatches(place.name, it.theaterName) }
        if (model != null && ours == null) logNone("name-mismatch panel=${model.theaterName.take(60).replace('\n', ' ')}")
        if (ours == null) synchronized(mem) {
            if (missed.size >= MAX_MEM) missed.clear()
            missed[place.id] = now
        }
        return ours
    }

    private suspend fun fromSite(place: Place, now: Long): TheaterShowtimes? {
        val source = site ?: return null
        val url = place.website?.takeIf { it.isNotBlank() } ?: run {
            logNone("no-website")
            return null
        }
        if (synchronized(mem) { siteEmpty[url] }?.let { now - it < HOLD_MS } == true) {
            logSkip("site-asked")
            return null
        }
        val model = try {
            withContext(Dispatchers.IO) {
                val host = url.toHttpUrlOrNull()?.host?.removePrefix("www.") ?: return@withContext null
                SchemaShowtimes.build(source.shows(url), place.name, PlaceZones.zoneFor(place), host, now)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            logNone("site-error:${e::class.simpleName ?: "Unknown"}")
            return null
        }
        if (model == null) {
            logNone("site-empty")
            synchronized(mem) {
                if (siteEmpty.size >= MAX_MEM) siteEmpty.clear()
                siteEmpty[url] = now
            }
        }
        return model
    }

    /** A movie theater only, and after the theater's own site. */
    private suspend fun fromListing(place: Place, now: Long): TheaterShowtimes? {
        if (!ShowtimesPolicy.appliesTo(place) || !listingsOn()) return null
        val source = listings ?: return null
        if (synchronized(mem) { unlisted[place.id] }?.let { now - it < HOLD_MS } == true) {
            logSkip("listing-asked")
            return null
        }
        val model = try {
            withContext(Dispatchers.IO) { source.showtimes(place, PlaceZones.zoneFor(place), now) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            logNone("listing-error:${e::class.simpleName ?: "Unknown"}")
            return null
        }
        if (model == null) {
            logNone("listing-empty")
            synchronized(mem) {
                if (unlisted.size >= MAX_MEM) unlisted.clear()
                unlisted[place.id] = now
            }
        }
        return model
    }

    /** One page fetch and parse for [query]. A refusal stops every showtimes ask of Google for [HOLD_MS]. */
    private suspend fun fetchModel(place: Place, query: String, now: Long): TheaterShowtimes? {
        val raw: String? = try {
            pageFetch?.invoke(place, query) ?: web.fetchShowtimesJson(place, query)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            logNone("error:${e::class.simpleName ?: "Unknown"}")
            return null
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
            return null
        }
        if (model == null) {
            if (ShowtimesDiag.refused(raw)) {
                writeHeld(now + HOLD_MS)
                logNone("refused")
            } else if (raw.isNullOrBlank() || raw.trim() == "null") logNone("no-panel")
            else logNone("parse-empty")
        }
        return model
    }

    private fun logSkip(reason: String) {
        runCatching { Log.i(TAG, "skip reason=$reason") }
    }

    private fun logNone(reason: String) {
        runCatching { Log.i(TAG, "none reason=$reason") }
    }

    private fun logOk(model: TheaterShowtimes) {
        val from = when {
            model.source == "Google" -> "google"
            model.source in ListingSites.HOSTS -> model.source
            else -> "site"
        }
        runCatching { Log.i(TAG, "ok films=${model.allFilms().size} days=${model.days.size} from=$from") }
    }

    companion object {
        const val TAG = "VelaShowtimes"
        const val MEM_TTL_MS = 30L * 60 * 1_000
        const val HOLD_MS = app.vela.web.GooglePagePause.HOLD_MS
        private const val MAX_MEM = 60
    }
}
