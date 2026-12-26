package app.vela.ui.place

import android.content.Context
import android.net.ConnectivityManager
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * The place page's own answers (food hygiene, crime), asked before the page is built: when a search lists places, when a place or
 * pin is picked, and (the bundled tables only) when the map rests. Every gate of the rows applies, so Low data asks nothing here.
 */
object AskAhead {
    private const val ROWS = 10
    /** A lookup sends at most two requests to one source: this gap keeps a list at or under two a second. */
    private const val SOURCE_GAP_MS = 1_000L
    /** Crime answers that need a request are asked ahead for these first rows only, one after another. */
    private const val CRIME_ROWS = 3
    /** A street level police answer is a dozen requests; data.police.uk allows 15 a second with bursts of 30. */
    private const val POLICE = "uk-police"
    private const val POLICE_GAP_MS = 1_000L
    private const val CRIME_GAP_MS = 2_000L
    /** Different sources are different hosts. */
    private const val HOSTS_AT_ONCE = 3
    private const val REST_ZOOM = 9.0
    private const val LIST_ZOOM = 11.0
    private const val START_MS = 3_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val restedSources = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private var net: ConnectivityManager? = null
    private var rowIds: List<String> = emptyList()
    private var rowJob: Job? = null
    @Volatile private var rested = false

    fun init(context: Context) {
        net = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }

    private fun metered(): Boolean = runCatching { net?.isActiveNetworkMetered != false }.getOrDefault(true)

    private fun standIn(p: Place) {
        SafetyNotes.repository.ahead(p.location, SafetyNotes.isoOf(p), SafetyNotes.prefersHood(p))
    }

    private suspend fun crime(p: Place) {
        SafetyNotes.assess(p.location, SafetyNotes.isoOf(p), SafetyNotes.prefersHood(p))
    }

    /** The place being opened. */
    fun one(place: Place) {
        if (SafetyNotes.allowed()) {
            // Tables already parsed: the bundled answer takes a few milliseconds and is there before the page's first frame.
            if (SafetyNotes.repository.isWarm(place.location)) standIn(place)
            scope.launch {
                standIn(place)
                crime(place)
            }
        }
        if (FoodInspectionNotes.allowed() && FoodInspectionNotes.skipReason(place) == null) scope.launch { FoodInspectionNotes.lookup(place) }
    }

    /** The first rows of a list; called on every state change, so the same rows start nothing. */
    fun rows(results: List<Place>) {
        val first = results.take(ROWS)
        val ids = first.map { it.id }
        if (ids == rowIds) return
        rowIds = ids
        rowJob?.cancel()
        if (first.isEmpty()) return
        rowJob = scope.launch {
            launch {
                if (!SafetyNotes.allowed()) return@launch
                first.forEach { standIn(it) }
                first.forEachIndexed { i, p ->
                    val source = SafetyNotes.repository.requestSource(p.location, SafetyNotes.isoOf(p))
                    if (source != null && i >= CRIME_ROWS) return@forEachIndexed
                    crime(p)
                    if (source != null) delay(if (source == POLICE) POLICE_GAP_MS else CRIME_GAP_MS)
                }
            }
            val turns = Semaphore(HOSTS_AT_ONCE)
            first.groupBy { FoodInspectionNotes.sourceAt(it) }.values.forEach { sameHost ->
                launch {
                    turns.withPermit {
                        for (p in sameHost) {
                            if (!FoodInspectionNotes.allowed() || FoodInspectionNotes.skipReason(p) != null || FoodInspectionNotes.known(p) != null || FoodInspectionNotes.openedOnly(p)) continue
                            FoodInspectionNotes.lookup(p)
                            delay(SOURCE_GAP_MS)
                        }
                    }
                }
            }
        }
    }

    /**
     * The map rests: parse what the app carries for this area. On unmetered data, download the hygiene lists that come as one file and
     * ask a source that reads a whole state at once (street level police answers are only asked for rows and picks).
     */
    fun rest(at: LatLng, zoom: Double, navigating: Boolean) {
        if (zoom < REST_ZOOM || navigating) return
        val first = !rested
        rested = true
        scope.launch {
            if (first) delay(START_MS) // the tables take 1.7 s of processor time the first time: not beside the first streets
            if (SafetyNotes.allowed()) {
                SafetyNotes.repository.ahead(at)
                val source = SafetyNotes.repository.requestSource(at)
                if (source != null && source != POLICE && !metered() && restedSources.put(source, true) == null) SafetyNotes.assess(at)
            }
            if (zoom >= LIST_ZOOM && FoodInspectionNotes.allowed() && !app.vela.ui.MemoryPressure.lowRam) {
                FoodInspectionNotes.warm(at.lat, at.lng)
                FoodInspectionNotes.preload(at.lat, at.lng, metered())
            }
        }
    }
}
