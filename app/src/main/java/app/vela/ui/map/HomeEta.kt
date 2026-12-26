package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.ShortcutKind
import app.vela.core.model.TrafficGrade
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
import app.vela.ui.formatDuration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * The travel time on the search page's Home and Work shortcuts ("12 min" under "Home" while you are away from it).
 * The rules live here as pure functions; [HomeEtaHub] carries the one cached time per shortcut. No coordinate is ever logged.
 */
internal object HomeEtaRules {
    /** Within this of the place the address shows, as it does today. */
    const val NEAR_M = 200.0
    /** A time older than this is never shown as current and is asked for again. */
    const val FRESH_MS = 5 * 60_000L
    /** A time computed from a start point within this of the current one is still the answer. */
    const val DRIFT_M = 300.0
    /** The map's chip asks again only when the cached time is older than this and nothing else moved it sooner. */
    const val CHIP_REFRESH_MS = 10 * 60_000L
    /** The browse map must have been still this long before the chip's first ask. */
    const val CHIP_IDLE_MS = 2_000L
}

/** One answer: the seconds to show, in traffic for a drive when it is known, and how heavy that traffic is. */
internal data class HomeEtaTimes(val seconds: Double, val grade: TrafficGrade?)

/** A travel time computed from [from] to [to] at [atMs] (elapsed clock). */
internal data class HomeEtaResult(
    val seconds: Double, val from: LatLng, val to: LatLng, val atMs: Long,
    val grade: TrafficGrade? = null, val mode: TravelMode = TravelMode.DRIVE,
)

/** ROUTE: the app's own route sources, as a route's Drive chip asks them; OFFLINE: the downloaded roads alone. */
internal enum class HomeEtaAsk { USE_CACHED, ROUTE, OFFLINE, SKIP }

/** Is [r] still current for a trip from [start] to [place] at [nowMs]? Young enough, same place, start point close. */
internal fun homeEtaFresh(r: HomeEtaResult?, start: LatLng?, place: LatLng, nowMs: Long): Boolean {
    if (r == null || start == null) return false
    val age = nowMs - r.atMs
    return age in 0 until HomeEtaRules.FRESH_MS && r.to == place && r.from.distanceTo(start) <= HomeEtaRules.DRIFT_M
}

/**
 * Whether to ask for a time. No fix or within 200 m of the place: SKIP (the address shows). A fresh cached time: USE_CACHED.
 * Low data and offline ask nothing over the network: the offline router answers when a download covers both ends
 * ([offlineCovered]), otherwise SKIP. Public transport has no one time to show: SKIP.
 */
internal fun homeEtaDecision(
    start: LatLng?, place: LatLng, mode: TravelMode, lowData: Boolean, offline: Boolean,
    cached: HomeEtaResult?, nowMs: Long, offlineCovered: Boolean,
): HomeEtaAsk = when {
    start == null || mode == TravelMode.TRANSIT -> HomeEtaAsk.SKIP
    start.distanceTo(place) <= HomeEtaRules.NEAR_M -> HomeEtaAsk.SKIP
    homeEtaFresh(cached, start, place, nowMs) -> HomeEtaAsk.USE_CACHED
    lowData || offline -> if (offlineCovered) HomeEtaAsk.OFFLINE else HomeEtaAsk.SKIP
    else -> HomeEtaAsk.ROUTE
}

/**
 * The second line of a Home or Work cell: "Set location" when unset, the time ("12 min", the app's one duration
 * formatter) when [seconds] is a current time, otherwise the address (or the name when it has none).
 */
internal fun homeEtaSubtitle(placeSet: Boolean, address: String?, name: String?, unset: String, seconds: Double?): String = when {
    !placeSet -> unset
    seconds != null -> formatDuration(seconds)
    else -> address ?: name.orEmpty()
}

/**
 * The seconds a cell may show right now: the cached time while it is younger than 5 minutes and belongs to [place],
 * and the user is still more than 200 m from the place; otherwise null (the address shows).
 */
internal fun homeEtaShownSeconds(r: HomeEtaResult?, place: LatLng, here: LatLng?, nowMs: Long): Double? =
    homeEtaShown(r, place, here, nowMs)?.seconds

/** The result a cell may show now (see [homeEtaShownSeconds]), or null. */
internal fun homeEtaShown(r: HomeEtaResult?, place: LatLng, here: LatLng?, nowMs: Long): HomeEtaResult? {
    if (r == null || r.to != place) return null
    if (nowMs - r.atMs !in 0 until HomeEtaRules.FRESH_MS) return null
    if (here != null && here.distanceTo(place) <= HomeEtaRules.NEAR_M) return null
    return r
}

/** The map's Home chip shows only with a saved Home, a live fix more than 200 m from it and a time under 5 minutes old. */
internal fun homeEtaChipShown(r: HomeEtaResult?, home: LatLng?, here: LatLng?, nowMs: Long): Boolean =
    home != null && here != null && homeEtaShown(r, home, here, nowMs) != null

/**
 * Whether the map's home screen should ask for Home's time now. Needs the chips visible and the app in the foreground,
 * a fix more than 200 m from Home, and at least 5 minutes since the last ask (so at most 12 asks an hour whatever
 * else is true). The first ask of a foreground session goes at once (the caller waits the 2 s idle); after that only
 * when the cached time is over 5 minutes old and the user has moved over 300 m since it, or it is over 10 minutes old.
 */
internal fun homeEtaChipShouldAsk(
    visible: Boolean, foreground: Boolean, here: LatLng?, home: LatLng?, last: HomeEtaResult?,
    sessionAsked: Boolean, lastAskMs: Long?, nowMs: Long,
): Boolean {
    if (!visible || !foreground || here == null || home == null) return false
    if (here.distanceTo(home) <= HomeEtaRules.NEAR_M) return false
    if (lastAskMs != null && nowMs - lastAskMs < HomeEtaRules.FRESH_MS) return false
    if (!sessionAsked) return true
    val age = last?.let { nowMs - it.atMs } ?: return true
    if (age < HomeEtaRules.FRESH_MS) return false
    return last.from.distanceTo(here) > HomeEtaRules.DRIFT_M || age > HomeEtaRules.CHIP_REFRESH_MS
}

/**
 * The clock the chip's visibility test reads. The slot's own tick only moves every 30 s, so a time that arrived after the
 * last tick looked "from the future" (negative age) and stayed hidden until the next one; the clock never runs behind the
 * result it judges.
 */
internal fun homeEtaChipClock(tickMs: Long, r: HomeEtaResult?): Long = if (r == null) tickMs else maxOf(tickMs, r.atMs)

/** How long the chip driver waits before looking again: a second while the first ask of the session still lacks a fix, else 30 s. */
internal fun homeEtaChipLookDelayMs(sessionAsked: Boolean, here: LatLng?): Long = if (!sessionAsked && here == null) 1_000L else 30_000L

/** The chip's timing line: row shown to ask, ask to answer, and whether a time came back. No coordinate. */
internal fun homeEtaChipTimingLine(shownToAskMs: Long?, askToAnswerMs: Long, answered: Boolean): String =
    "chip ask shownToAskMs=${shownToAskMs ?: -1} askToAnswerMs=$askToAnswerMs answered=$answered"

/** Settings > Search "Travel times to Home and Work", on by default. */
object HomeTimes {
    val on = androidx.compose.runtime.mutableStateOf(true)

    fun init(context: android.content.Context) { on.value = prefs(context).getBoolean(KEY, true) }

    fun set(context: android.content.Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: android.content.Context) = c.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
    private const val KEY = "home_work_times"
}

/**
 * Process-wide holder the search page's shortcut row reads and asks through, so the row needs no argument from the map
 * screen. The view model binds [env] and the two time sources once; the row calls [refresh] when it opens and cancels
 * with the page.
 */
internal object HomeEtaHub {
    /** What the view model knows right now; null fix means no location. */
    class Env(
        val here: LatLng?, val mode: TravelMode, val lowData: Boolean, val offline: Boolean,
        val offlineCovered: (LatLng, LatLng) -> Boolean,
    )

    @Volatile var env: (() -> Env)? = null
    /** The app's route sources for one trip; null when none answered. */
    @Volatile var network: (suspend (LatLng, LatLng, TravelMode) -> HomeEtaTimes?)? = null
    @Volatile var offlineTime: (suspend (LatLng, LatLng, TravelMode) -> HomeEtaTimes?)? = null
    /** The saved Home's position, and the action of the Home shortcut (the map's Home chip runs it). */
    @Volatile var homeNow: (() -> LatLng?)? = null
    @Volatile var onHome: (() -> Unit)? = null

    /** Chip bookkeeping: whether this foreground session has asked, and when the last ask went out. */
    @Volatile var sessionAsked = false
    @Volatile var lastAskMs: Long? = null
    /** When the chip row last became visible (elapsed clock), set by the driver; only for the timing line. */
    @Volatile var rowShownMs: Long? = null

    /** Ask for Home's time for the map chip; marks the session asked and the ask time, and logs the timing. */
    suspend fun refreshChip(place: LatLng, nowMs: () -> Long) {
        sessionAsked = true
        val t0 = nowMs()
        lastAskMs = t0
        val before = _results.value[ShortcutKind.HOME]
        refresh(ShortcutKind.HOME, place, nowMs)
        val after = _results.value[ShortcutKind.HOME]
        runCatching {
            android.util.Log.i("VelaHomeEta", homeEtaChipTimingLine(rowShownMs?.let { t0 - it }, nowMs() - t0, after != null && after !== before))
        }
    }

    private val _results = MutableStateFlow<Map<ShortcutKind, HomeEtaResult>>(emptyMap())
    val results: StateFlow<Map<ShortcutKind, HomeEtaResult>> = _results
    private val inFlight = HashSet<ShortcutKind>()

    /** The live fix (null when none or stale), cheap enough to read while composing. */
    @Volatile var hereNow: (() -> LatLng?)? = null

    fun here(): LatLng? = hereNow?.invoke()

    /** Ask for [kind]'s time to [place] when [homeEtaDecision] says so. Cancellation reaches the request. */
    suspend fun refresh(kind: ShortcutKind, place: LatLng, nowMs: () -> Long) {
        if (!HomeTimes.on.value) return
        val e = env?.invoke() ?: return
        val cached = _results.value[kind]
        val ask = homeEtaDecision(e.here, place, e.mode, e.lowData, e.offline, cached, nowMs(), e.here != null && e.offlineCovered(e.here, place))
        if (ask == HomeEtaAsk.SKIP || ask == HomeEtaAsk.USE_CACHED) return
        val from = e.here ?: return
        synchronized(inFlight) { if (!inFlight.add(kind)) return }
        try {
            val t = (if (ask == HomeEtaAsk.ROUTE) network?.invoke(from, place, e.mode) else offlineTime?.invoke(from, place, e.mode)) ?: return
            _results.update { it + (kind to HomeEtaResult(t.seconds, from, place, nowMs(), t.grade, e.mode)) }
        } finally {
            synchronized(inFlight) { inFlight.remove(kind) }
        }
    }
}
