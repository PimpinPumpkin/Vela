package app.vela.web

import android.content.Context
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import app.vela.core.config.CalibrationStore
import app.vela.core.data.google.SearchPb
import app.vela.core.data.google.parse.PopularTimesParser
import app.vela.core.data.google.parse.SearchPopularTimesParser
import app.vela.core.model.Place
import app.vela.core.model.PlaceDetails
import app.vela.core.placedata.PopularTimesCache
import app.vela.core.showtimes.ShowtimesDiag
import app.vela.core.showtimes.ShowtimesScript
import app.vela.ui.AppTune
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/** What the Search step said. [keptNone] is a remembered "this place has no popular times": the asking ends there.
 *  [refused]: Google refused, or the pause after it runs. [gone]: the card was closed before anything was asked. */
internal class SearchAnswer(val details: PlaceDetails? = null, val keptNone: Boolean = false, val refused: Boolean = false, val gone: Boolean = false)

/** Asks under [query], and once more under [shortQuery] after a real miss only. */
internal suspend fun searchWithRetry(
    query: String,
    shortQuery: String?,
    ask: suspend (query: String, retry: Boolean) -> SearchAnswer,
): SearchAnswer {
    val first = ask(query, false)
    if (first.details != null || first.keptNone || first.refused || first.gone || shortQuery == null || shortQuery == query) return first
    return ask(shortQuery, true)
}

/**
 * Fetches a place's popular-times histogram through a hidden [WebView].
 *
 * When `searchPopularTimes` is on (the default), reads the week, how busy the place is right now
 * and how long people stay from Google Search's result page
 * (`Calibration.searchPopularTimesUrl`) via a same-origin fetch from a blank google.com document
 * whenever session cookies already exist (skipping the ~35 subresources of the home-page warm and
 * the full Maps warm). Results are cached per feature id for 7 days on disk ([PopularTimesCache],
 * "none" for 1 day), bare addresses and dropped pins are skipped ([PageResourceRules]), and images,
 * fonts and media are never fetched in the hidden view. Falls back to the Maps `tbm=map` fetch when
 * the Search page has no week.
 */
@Singleton
class WebPopularTimesFetcher @Inject constructor(
    @ApplicationContext context: Context,
    private val calibration: CalibrationStore,
    private val pause: GooglePagePause,
) : HiddenWebView(context, "popular") {
    /** Popular times per place, 7 days, memory and disk (under cacheDir so Clear cache empties it):
     *  a place opened again needs no page. */
    private val cache = PopularTimesCache(java.io.File(context.cacheDir, "popularcache"))

    /** Drops cached popular times in memory and on disk (called on Clear history / Clear map cache). */
    fun clearCache() {
        cache.clear()
        missed.clear()
    }

    /** Search asks Google answered without the place, and when: not repeated for half an hour. */
    private val missed = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** One Search ask at a time, so a second open of a card waits for the first one's answer and uses it. */
    private val searchLock = Mutex()
    @Volatile private var warm: CompletableDeferred<Unit>? = null
    private var warmFinishes = 0
    /** True while the current warm is the blank google.com document, not the home page. */
    @Volatile private var warmBlank = false
    /** Persisted blank-vs-home verdict, re-validated against age and session on every use. */
    @Volatile private var cachedVerdict: PopularWarmVerdict.Stored? = null
    @Volatile private var verdictLoaded = false
    /** True while retrying with the full home-page warm during a blank-vs-home check. */
    @Volatile private var homeRetry = false
    /** True while running the Search fetch or navigation: skips script bundles and beacons too. */
    @Volatile private var navLean = false

    /**
     * Rich details for [place] (popular times, plus editorial/owner descriptions when [popularOnly]
     * is false), or null on failure or when [place] cannot have popular times. [wantLive] asks the
     * Search page again for a kept week without a live value.
     *
     * The steps: the Search page for "name address"; after a miss the same page for "name city"
     * (a suite or a mall's street number can hide the place); then the Maps search in this view.
     */
    suspend fun fetch(place: Place, popularOnly: Boolean = false, wantLive: Boolean = false, stillWanted: () -> Boolean = { true }): PlaceDetails? {
        if (place.name.isBlank()) return null
        val searchOn = searchOn()
        if (searchOn && !PageResourceRules.popularPageWanted(place)) return null
        val query = specificQuery(place)
        val search = if (searchOn) {
            searchWithRetry(query, shortSearchQuery(place)) { q, retry ->
                searchLock.withLock { fetchSearchPage(place, q, wantLive, skipCache = retry, stillWanted) }
            }
        } else SearchAnswer()
        if (search.gone) return null
        val fromSearch = search.details
        if (popularOnly) {
            if (fromSearch != null || search.keptNone) return fromSearch
            return fetchQuery(place, query)?.takeIf { it.popularTimes != null }?.also { keepTimes(place, it) }
        }
        val d = fetchQuery(place, query)?.let { m ->
            if (m.popularTimes == null && fromSearch != null) m.copy(popularTimes = fromSearch.popularTimes) else m
        } ?: fromSearch
        if (fromSearch == null) d?.let { keepTimes(place, it) }
        return d
    }

    /** A week only the Maps search found replaces the "none" the Search page left, or the next open
     *  would stop at that "none" and show nothing. */
    private suspend fun keepTimes(place: Place, d: PlaceDetails) {
        val fid = place.featureId?.takeIf { it.isNotBlank() } ?: return
        val times = d.popularTimes ?: return
        withContext(Dispatchers.IO) { cache.put(fid, times) }
    }

    /** "name city", or null when the address names no city. */
    private fun shortSearchQuery(place: Place): String? {
        val parts = place.address?.split(',')?.map { it.trim() }.orEmpty()
        val city = parts.drop(1).firstOrNull { it.length >= 3 && it.none(Char::isDigit) } ?: return null
        return "${place.name} $city"
    }

    private suspend fun fetchQuery(place: Place, query: String): PlaceDetails? {
        val cal = calibration.current()
        val pb = SearchPb.build(query, place.location, cal.searchPb)
        val url = "${cal.searchEndpoint}&q=${enc(query)}&pb=${enc(pb)}"
        val raw = session {
            request(TOTAL_TIMEOUT_MS) { id ->
                ensureWarm()
                evaluate(script(id, url))
            }
        }
        if (raw == GooglePagePause.REFUSED) pause.refused()
        val d = if (raw.isNullOrEmpty() || raw == GooglePagePause.REFUSED) null
        else runCatching { PopularTimesParser.parse(raw, place.featureId, cal.paths, at = place.location) }.getOrNull()
        Log.i(TAG, "popular: raw=${raw?.length ?: -1} parsed=${d != null} times=${d?.popularTimes != null}")
        return d
    }

    /** name + address (commas dropped), or name alone if there is no address. */
    private fun specificQuery(place: Place): String {
        val addr = place.address?.replace(',', ' ')?.replace(Regex("\\s+"), " ")?.trim()
        return if (addr.isNullOrBlank()) place.name else "${place.name} $addr"
    }

    /** Warm the session ahead of the first real fetch. Fire-and-forget; idempotent. */
    suspend fun prewarm() {
        runCatching { withTimeoutOrNull(MAX_WARM_MS + 2_000L) { session { ensureWarm() } } }
    }

    private suspend fun ensureWarm() = withContext(Dispatchers.Main) {
        warm?.let { it.await(); return@withContext }
        val w = CompletableDeferred<Unit>()
        warm = w
        warmFinishes = 0
        val wv = ensureWebView()
        warmBlank = blankWarmOk()
        if (warmBlank) {
            wv.loadDataWithBaseURL("https://www.google.com/", "<!doctype html><title></title>", "text/html", "utf-8", null)
        } else {
            wv.loadUrl(calibration.current().homeWarmUrl)
        }
        main.postDelayed({ if (!w.isCompleted) w.complete(Unit) }, MAX_WARM_MS)
        w.await()
    }

    /** With `searchPopularTimes` on, a data-only hidden page: images, fonts and media are never
     *  requested (`popularPageLean` 0 loads them again), and the Search fetch or navigation also
     *  skips script bundles and widgets. Google's own pings are left to the telemetry setting
     *  ([GoogleTelemetry]). Off, the page loads everything as before. */
    override fun skipResource(request: WebResourceRequest): Boolean = searchOn() &&
        ((AppTune.on("popularPageLean", true) && PageResourceRules.skippable(request)) ||
            (navLean && !request.isForMainFrame && PageResourceRules.navNoise(request.url?.host.orEmpty(), request.url?.path.orEmpty())))

    private fun searchOn(): Boolean = AppTune.on("searchPopularTimes", true)

    override fun configure(view: WebView) {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setCookie("https://www.google.com", "SOCS=CAESHAgBEhIaAB; path=/; domain=.google.com")
        cm.setCookie("https://www.google.com", "CONSENT=YES+; path=/; domain=.google.com")
        cm.setAcceptThirdPartyCookies(view, true)
    }

    override fun onPageFinished(view: WebView, url: String?, requestId: String) {
        // The showtimes page: the page can load itself again after its check, so every finished load looks for the panel.
        if (requestId.isNotEmpty() && requestId == showNavId) {
            view.evaluateJavascript(JsNames.of(ShowtimesScript.renderLive(jsStr(requestId))), null)
            return
        }
        val w = warm ?: return
        if (w.isCompleted) return
        warmFinishes++
        val mapsWarm = !searchOn()
        when {
            warmBlank -> w.complete(Unit)
            warmFinishes == 1 && mapsWarm -> main.postDelayed({ view.loadUrl(calibration.current().sessionWarmUrl) }, 500)
            else -> main.postDelayed({ if (!w.isCompleted) w.complete(Unit) }, SETTLE_MS)
        }
    }

    /** Whether a blank google.com document can stand in for the home-page warm: only for the
     *  Search path, only while the shared store holds Google session cookies, and never when the
     *  persisted verdict ([PopularWarmVerdict]) says the home page is needed. */
    private fun blankWarmOk(): Boolean {
        if (!searchOn()) return false
        AppTune.local("popularBlankWarm")?.let { return it >= 0.5 }
        if (homeRetry) return false
        if (activeVerdict()?.useBlank == false) return false
        if (!AppTune.on("popularBlankWarm", true)) return false
        val names = runCatching { CookieManager.getInstance().getCookie("https://www.google.com") }.getOrNull()
            ?.split(';')?.map { it.substringBefore('=').trim() }.orEmpty()
        return names.any { it == "NID" || it == "AEC" || it == "ENID" }
    }

    private fun activeVerdict(): PopularWarmVerdict.Stored? {
        if (!verdictLoaded) {
            verdictLoaded = true
            cachedVerdict = runCatching { PopularWarmVerdict.load(context) }.getOrNull()
        }
        val v = cachedVerdict
        return if (PopularWarmVerdict.shouldRecheck(v, System.currentTimeMillis(), SessionRotation.sessionStarted(context))) null else v
    }

    /** [wantLive]: a kept week without a live value is asked again; a kept "none" still answers. */
    private suspend fun fetchSearchPage(place: Place, query: String, wantLive: Boolean, skipCache: Boolean, stillWanted: () -> Boolean): SearchAnswer {
        val fid = place.featureId
        if (!skipCache && !fid.isNullOrBlank() && !AppTune.localOn("popularCacheSkip")) {
            withContext(Dispatchers.IO) { cache.get(fid) }?.takeUnless { wantLive && it.times != null && it.times?.live == null }?.let { hit ->
                Log.i(TAG, "popular: cache ${if (hit.times != null) "times" else "none"}")
                return SearchAnswer(hit.times?.let { PlaceDetails(popularTimes = it) }, keptNone = hit.times == null)
            }
        }
        val asked = "${fid.orEmpty()}|$query"
        if (pause.held()) return SearchAnswer(refused = true)
        if (missed[asked]?.let { System.currentTimeMillis() - it < GooglePagePause.HOLD_MS } == true) return SearchAnswer()
        kotlinx.coroutines.delay(GooglePagePause.ASK_AFTER_MS)
        if (!stillWanted()) return SearchAnswer(gone = true)
        val hl = WebReviewsFetcher.reviewsHl()
        val gl = DiagRegion.of(context).lowercase().takeIf { it.length == 2 && it.all { c -> c in 'a'..'z' } } ?: "us"
        val url = calibration.current().searchPopularTimes(enc(query), enc(hl), gl)
        navLean = AppTune.on("popularPageLean", true)
        val raw = try {
            session {
                if (pause.held()) return@session GooglePagePause.REFUSED // refused while this ask waited its turn
                val first = request(TOTAL_TIMEOUT_MS) { id ->
                    ensureWarm()
                    evaluate(script(id, url))
                }
                if (first == GooglePagePause.REFUSED) {
                    pause.refused()
                    return@session first
                }
                val miss = first.isNullOrEmpty() || !popularPageMatchesPlace(first, fid)
                if (!warmBlank || activeVerdict() != null || !miss || AppTune.local("popularBlankWarm") != null) return@session first
                // Blank warm missed: compare once against the full home-page warm and persist the verdict for a week.
                Log.i(TAG, "popular: blank warm page not about the place, retrying with the home page")
                homeRetry = true
                withContext(Dispatchers.Main) { warm = null }
                val second = try {
                    request(TOTAL_TIMEOUT_MS) { id ->
                        ensureWarm()
                        evaluate(script(id, url))
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    homeRetry = false
                    throw e
                }
                if (second == GooglePagePause.REFUSED) {
                    homeRetry = false
                    pause.refused()
                    return@session second
                }
                if (second.isNullOrEmpty()) {
                    homeRetry = false
                    withContext(Dispatchers.Main) { warm = null }
                    Log.i(TAG, "popular: home-page warm gave no page, check left for later")
                    return@session first
                }
                val homeBetter = popularPageMatchesPlace(second, fid)
                homeRetry = false
                val decidedNow = System.currentTimeMillis()
                val decidedSession = SessionRotation.sessionStarted(context)
                cachedVerdict = PopularWarmVerdict.Stored(useBlank = !homeBetter, checkedAtMs = decidedNow, sessionStarted = decidedSession)
                Log.i(TAG, "popular: home-page warm ${if (homeBetter) "found the place, blank warm off" else "did no better, blank warm kept"}")
                runCatching { PopularWarmVerdict.save(context, useBlank = !homeBetter, nowMs = decidedNow, sessionNow = decidedSession) }
                if (homeBetter) second else first
            }
        } finally {
            navLean = false
        }
        // A same-origin fetch can return Google's JS-required shell (`enablejs?sei=`); navigating
        // once in the hidden view lets the page's own script pass the check.
        val shell = raw != null && raw.length < 300_000 && raw.contains("enablejs?sei=") && !SearchPopularTimesParser.hasWeek(raw)
        val navAsk = shell && AppTune.on("popularNav", true) && PageResourceRules.navWanted(place, wantLive) && !pause.held()
        val page = if (navAsk) fetchSearchByNavigation(url, fid) ?: raw else raw
        if (page == GooglePagePause.REFUSED) {
            pause.refused()
            Log.i(TAG, "popular: refused, no Google page for ${GooglePagePause.HOLD_MS / 60_000} min")
            return SearchAnswer(refused = true)
        }
        val aboutPlace = page != null && popularPageMatchesPlace(page, fid) && !(page === raw && shell)
        val times = if (page.isNullOrEmpty() || !aboutPlace) null else runCatching { SearchPopularTimesParser.parse(page) }.getOrNull()
        Log.i(TAG, "popular: search page raw=${raw?.length ?: -1} shell=$shell page=${page?.length ?: -1} aboutPlace=$aboutPlace times=${times != null} live=${times?.live != null}")
        // A page asked only for its live value and without a week does not turn a kept week into "none".
        if (!fid.isNullOrBlank() && !page.isNullOrEmpty() && aboutPlace && (times != null || !wantLive)) {
            withContext(Dispatchers.IO) { cache.put(fid, times) }
        }
        if (!page.isNullOrEmpty() && !aboutPlace) {
            if (missed.size >= 200) missed.clear()
            missed[asked] = System.currentTimeMillis()
        }
        return SearchAnswer(times?.let { PlaceDetails(popularTimes = it) })
    }

    private suspend fun fetchSearchByNavigation(url: String, fid: String?): String? {
        val t0 = System.currentTimeMillis()
        val reply = session {
            navLean = AppTune.on("popularPageLean", true)
            try {
                request(NAV_TIMEOUT_MS) { id ->
                    ensureWarm()
                    load(url, id)
                    while (isPending(id) && System.currentTimeMillis() - t0 < NAV_TIMEOUT_MS - 2_000L) {
                        kotlinx.coroutines.delay(400)
                        evaluate(popularDomScriptOf(id, featureIdTokens(fid), final = false))
                    }
                    if (isPending(id)) evaluate(popularDomScriptOf(id, featureIdTokens(fid), final = true))
                }
            } finally {
                navLean = false
                withContext(NonCancellable + Dispatchers.Main) {
                    webView?.let { runCatching { it.stopLoading(); it.loadUrl("about:blank") } }
                    warm = null
                }
            }
        }
        Log.i(TAG, "popular: nav bytes=${reply?.length ?: -1} ms=${System.currentTimeMillis() - t0}")
        return reply?.takeIf { it.isNotEmpty() }
    }

    /** The classic showtimes panel's compact JSON for a theater ([ShowtimesScript]), or null when
     *  the page carries no panel. Same session, warm-up and desktop user agent as the
     *  popular-times page (the WebView identity is desktop: [WebViewIdentity]); the walk runs
     *  inside the page on the fetched text, so only kilobytes cross the bridge. The caller
     *  ([app.vela.data.ShowtimesRepository]) parses, verifies and caches the answer. */
    suspend fun fetchShowtimesJson(place: Place, query: String): String? {
        if (place.name.isBlank()) return null
        val hl = WebReviewsFetcher.reviewsHl()
        val gl = DiagRegion.of(context).lowercase().takeIf { it.length == 2 && it.all { c -> c in 'a'..'z' } } ?: "us"
        val url = calibration.current().searchPopularTimes(enc("$query showtimes"), enc(hl), gl)
        val raw = session {
            if (pause.held()) return@session null
            // 1. Same-origin fetch of the Search page.
            val first = request(TOTAL_TIMEOUT_MS) { id ->
                ensureWarm()
                evaluate(ShowtimesScript.render(jsStr(url), jsStr(id)))
            }
            if (first != null) logShowtimesFetch("fetch", first)
            // Written here, under the session lock, so the next page in line already sees it.
            if (ShowtimesDiag.refused(first)) pause.refused()
            // Nothing more unless it is the page that needs its script: not after a refusal, a failed fetch or a page
            // that already held its days.
            if (!ShowtimesDiag.needsScript(first)) return@session first
            // 2. A real navigation: the page's own script answers the shell, then the panel is read
            //    from the live DOM (desktop user agent, JavaScript on).
            val live = try {
                request(NAV_TIMEOUT_MS) { id ->
                    ensureWarm()
                    showNavId = id
                    load(url, id)
                }
            } finally {
                showNavId = null
                // The view is no longer a google.com document, so the next fetch warms again.
                withContext(NonCancellable + Dispatchers.Main) { webView?.let { runCatching { it.stopLoading(); it.loadUrl("about:blank") } }; warm = null }
            }
            logShowtimesFetch("live", live)
            if (ShowtimesDiag.refused(live)) pause.refused()
            if (ShowtimesDiag.hasPanel(live) || ShowtimesDiag.refused(live)) live else first ?: live
        }
        return raw?.takeIf { it.isNotBlank() && it.trim() != "null" }
    }

    /** One line per attempt: bytes, whether the first HTML was the widget-less shell, and the markers
     *  ([ShowtimesDiag]); no page text, no personal data. */
    private fun logShowtimesFetch(kind: String, body: String?) {
        runCatching {
            if (body == null) { Log.i("VelaShowtimes", "$kind bytes=0 shell=false none"); return }
            val bytes = Regex("\"bytes\"\\s*:\\s*(\\d+)").find(body)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: body.length
            val shell = Regex("\"shell\"\\s*:\\s*(true|false)").find(body)?.groupValues?.getOrNull(1) ?: "false"
            val panel = ShowtimesDiag.hasPanel(body)
            Log.i("VelaShowtimes", "$kind bytes=$bytes shell=$shell panel=$panel " + ShowtimesDiag.describe(body))
        }
    }

    /** The request id of a showtimes page navigation in flight: its finished loads run the live-page script. */
    @Volatile private var showNavId: String? = null

    override fun onReaped() {
        warm = null
    }

    private fun script(id: String, url: String): String {
        val u = jsStr(url)
        val idj = jsStr(id)
        return """
            (function(){
              try {
                fetch($u, {credentials:"include", headers:{"accept-language":"en-US,en;q=0.9"}})
                  .then(function(r){
                    if (r.status === 429 || (r.url && new URL(r.url).pathname.indexOf("/sorry") === 0)) return "${GooglePagePause.REFUSED}";
                    return r.text();
                  })
                  .then(function(t){ VelaBridge.onResult($idj, t.slice(0, 2000000)); })
                  .catch(function(e){ VelaBridge.onResult($idj, ""); });
              } catch(e){ VelaBridge.onResult($idj, ""); }
            })();
        """.trimIndent()
    }

    private fun jsStr(s: String): String =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\""

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private companion object {
        const val TAG = "VelaWeb"
        const val TOTAL_TIMEOUT_MS = 22_000L
        const val NAV_TIMEOUT_MS = 24_000L
        const val SETTLE_MS = 1_200L
        const val MAX_WARM_MS = 9_000L
    }
}

/** The spellings of a place's feature id a Search page can carry: the id itself, the id without
 *  leading zeros, and the decimal customer id (the second half). */
internal fun featureIdTokens(fid: String?): List<String> {
    val raw = fid?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return emptyList()
    val halves = raw.split(':').map { it.removePrefix("0x").trimStart('0').ifEmpty { "0" } }
    if (halves.size != 2) return listOf(raw)
    val decimal = halves[1].toULongOrNull(16)?.toString()?.takeIf { it.length >= 6 }
    return listOfNotNull(raw, "0x${halves[0]}:0x${halves[1]}", decimal).distinct()
}

/** Whether [page] is about the place with this feature id; always true without one. */
internal fun popularPageMatchesPlace(page: String, fid: String?): Boolean {
    val tokens = featureIdTokens(fid)
    return tokens.isEmpty() || tokens.any { page.contains(it, ignoreCase = true) }
}

/** Hands the loaded Search document for request [id] over once it holds the popular-times week
 *  ([SearchPopularTimesParser.MARKERS]) and one of [fidTokens] (any page when there are none). */
internal fun popularDomScriptOf(id: String, fidTokens: List<String>, final: Boolean): String {
    fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    return """
        (function(){
          try {
            var h = document.documentElement ? document.documentElement.outerHTML : "";
            var f = [${fidTokens.joinToString(",") { q(it) }}];
            if (location.pathname.indexOf("/sorry") === 0 || (document.readyState === "complete" && h.length < 20000 && h.indexOf("/sorry/") >= 0)) {
              VelaBridge.onResult(${q(id)}, "${GooglePagePause.REFUSED}"); return;
            }
            var low = h.toLowerCase();
            var about = f.length === 0 || f.some(function(t){ return low.indexOf(t) >= 0; });
            var ready = document.readyState !== "loading";
            var week = ${SearchPopularTimesParser.MARKERS.joinToString(" || ") { "h.indexOf(" + q(it) + ") >= 0" }};
            if (ready && about && week) { VelaBridge.onResult(${q(id)}, h.slice(0, 2000000)); return; }
            var full = document.readyState === "complete" && about && h.length > 300000;
            if (full || ($final && ready && about && h.length > 300000)) VelaBridge.onResult(${q(id)}, h.slice(0, 2000000));
            else if ($final) VelaBridge.onResult(${q(id)}, "");
          } catch (e) { if ($final) VelaBridge.onResult(${q(id)}, ""); }
        })();
    """.trimIndent()
}
