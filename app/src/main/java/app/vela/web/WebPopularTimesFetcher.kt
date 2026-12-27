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
import app.vela.ui.AppTune
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fetches a place's popular-times histogram through a hidden [WebView].
 *
 * When `searchPopularTimes` is on (default off), reads the week from Google Search's result page
 * (`Calibration.searchPopularTimesUrl`) via a same-origin fetch from a blank google.com document
 * whenever session cookies already exist (skipping the ~35 subresources of the home-page warm and
 * the full Maps warm). Results are cached per feature id for 7 days on disk ([PopularTimesCache],
 * "none" for 1 day), bare addresses and dropped pins are skipped ([PageResourceRules]), and images,
 * fonts and media are never fetched in the hidden view. Falls back to the Maps `tbm=map` fetch when
 * requested with [popularOnly] false.
 */
@Singleton
class WebPopularTimesFetcher @Inject constructor(
    @ApplicationContext context: Context,
    private val calibration: CalibrationStore,
) : HiddenWebView(context, "popular") {
    /** Popular times per place, 7 days, memory and disk (under cacheDir so Clear cache empties it):
     *  a place opened again needs no page. */
    private val cache = PopularTimesCache(java.io.File(context.cacheDir, "popularcache"))

    /** Drops cached popular times in memory and on disk (called on Clear history / Clear map cache). */
    fun clearCache() = cache.clear()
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

    /** Rich details for [place] (popular times, plus editorial/owner descriptions when [popularOnly]
     *  is false), or null on failure or when [place] cannot have popular times. */
    suspend fun fetch(place: Place, popularOnly: Boolean = false): PlaceDetails? {
        if (place.name.isBlank()) return null
        val searchOn = searchOn()
        if (searchOn && !PageResourceRules.popularPageWanted(place)) return null
        val query = specificQuery(place)
        val fromSearch = if (searchOn) fetchSearchPage(place, query) else null
        if (popularOnly) return fromSearch
        val d = fetchQuery(place, query)?.let { m ->
            if (m.popularTimes == null && fromSearch != null) m.copy(popularTimes = fromSearch.popularTimes) else m
        } ?: fromSearch
        return d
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
        val d = if (raw.isNullOrEmpty()) null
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

    private fun searchOn(): Boolean = AppTune.on("searchPopularTimes", false)

    override fun configure(view: WebView) {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setCookie("https://www.google.com", "SOCS=CAESHAgBEhIaAB; path=/; domain=.google.com")
        cm.setCookie("https://www.google.com", "CONSENT=YES+; path=/; domain=.google.com")
        cm.setAcceptThirdPartyCookies(view, true)
    }

    override fun onPageFinished(view: WebView, url: String?, requestId: String) {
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

    private suspend fun fetchSearchPage(place: Place, query: String): PlaceDetails? {
        val fid = place.featureId
        if (!fid.isNullOrBlank() && !AppTune.localOn("popularCacheSkip")) {
            withContext(Dispatchers.IO) { cache.get(fid) }?.let { hit ->
                Log.i(TAG, "popular: cache ${if (hit.times != null) "times" else "none"}")
                return hit.times?.let { PlaceDetails(popularTimes = it) }
            }
        }
        val hl = WebReviewsFetcher.reviewsHl()
        val gl = DiagRegion.of(context).lowercase().takeIf { it.length == 2 && it.all { c -> c in 'a'..'z' } } ?: "us"
        val url = calibration.current().searchPopularTimes(enc(query), enc(hl), gl)
        navLean = AppTune.on("popularPageLean", true)
        val raw = try {
            session {
                val first = request(TOTAL_TIMEOUT_MS) { id ->
                    ensureWarm()
                    evaluate(script(id, url))
                }
                val miss = first.isNullOrEmpty() || (!fid.isNullOrBlank() && !first.contains(fid))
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
                if (second.isNullOrEmpty()) {
                    homeRetry = false
                    withContext(Dispatchers.Main) { warm = null }
                    Log.i(TAG, "popular: home-page warm gave no page, check left for later")
                    return@session first
                }
                val homeBetter = fid.isNullOrBlank() || second.contains(fid)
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
        val navAsk = shell && AppTune.on("popularNav", true) && PageResourceRules.navWanted(place)
        val page = if (navAsk) fetchSearchByNavigation(url, fid) ?: raw else raw
        val aboutPlace = page != null && (fid.isNullOrBlank() || page.contains(fid)) && !(page === raw && shell)
        val times = if (page.isNullOrEmpty() || !aboutPlace) null else runCatching { SearchPopularTimesParser.parse(page) }.getOrNull()
        Log.i(TAG, "popular: search page raw=${raw?.length ?: -1} shell=$shell page=${page?.length ?: -1} aboutPlace=$aboutPlace times=${times != null}")
        if (!fid.isNullOrBlank() && !page.isNullOrEmpty() && aboutPlace) withContext(Dispatchers.IO) { cache.put(fid, times) }
        return times?.let { PlaceDetails(popularTimes = it) }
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
                        evaluate(popularDomScriptOf(id, fid.orEmpty(), final = false))
                    }
                    if (isPending(id)) evaluate(popularDomScriptOf(id, fid.orEmpty(), final = true))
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

    /** Google Search's own month table for a city ("Davis weather by month"), or null when the page carries none and the
     *  caller asks Open-Meteo instead. Same session and warm-up as the popular-times page. */
    suspend fun fetchClimate(place: Place, currentMonth: Int): app.vela.core.area.ClimateTable? {
        if (place.name.isBlank()) return null
        if (app.vela.ui.GoogleFree.on.value) return null
        val query = app.vela.core.area.ClimateQuery.text(place.name, place.address, place.location)
        val hl = WebReviewsFetcher.reviewsHl()
        val url = "https://www.google.com/search?q=${enc(query)}&hl=${enc(hl)}"
        Log.i("VelaArea", "climate ask q=\"$query\" hl=$hl")
        val reply = session {
            request(TOTAL_TIMEOUT_MS) { id ->
                ensureWarm()
                evaluate(climateScriptOf(id, url))
            }
        }
        val (diag, raw) = splitClimateDiag(reply)
        Log.i("VelaArea", "climate page diag=${diag ?: "none"} bytes=${raw?.length ?: -1}")
        if (raw.isNullOrEmpty()) { Log.i("VelaArea", "climate parse=null reason=no-page"); return null }
        val table = runCatching { app.vela.core.area.SearchClimateParser.parse(raw, currentMonth) }.getOrNull()
        Log.i("VelaArea", "climate parse=" + (table?.let { "rows=${it.rows.size}" }
            ?: "null reason=${app.vela.core.area.SearchClimateParser.whyNot(raw)}"))
        if (table != null || diag?.contains("\"shell\":true") != true) return table
        return fetchClimateByNavigation(url, currentMonth)
    }

    /** The shell's script is a JavaScript check that a fetch cannot pass: only a page that runs it
     *  is sent on to the full results page (a 94 KB shell first, then 495 KB with the table). So the hidden view loads the URL itself and reads the three month tables out of
     *  the finished document, a few KB over the bridge instead of the 2 MB page. */
    private suspend fun fetchClimateByNavigation(url: String, currentMonth: Int): app.vela.core.area.ClimateTable? {
        val t0 = System.currentTimeMillis()
        val reply = session {
            try {
                request(CLIMATE_NAV_TIMEOUT_MS) { id ->
                    ensureWarm()
                    load(url, id)
                    while (isPending(id) && System.currentTimeMillis() - t0 < CLIMATE_NAV_TIMEOUT_MS - 2_000L) {
                        kotlinx.coroutines.delay(700)
                        evaluate(climateDomScriptOf(id, final = false))
                    }
                    if (isPending(id)) evaluate(climateDomScriptOf(id, final = true))
                }
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    webView?.let { runCatching { it.stopLoading(); it.loadUrl("about:blank") } }
                    warm = null
                }
            }
        }
        val (diag, raw) = splitClimateDiag(reply)
        Log.i("VelaArea", "climate nav diag=${diag ?: "none"} bytes=${raw?.length ?: -1} ms=${System.currentTimeMillis() - t0}")
        if (raw.isNullOrEmpty()) { Log.i("VelaArea", "climate nav parse=null reason=no-page"); return null }
        val table = runCatching { app.vela.core.area.SearchClimateParser.parse(raw, currentMonth) }.getOrNull()
        Log.i("VelaArea", "climate nav parse=" + (table?.let { "rows=${it.rows.size}" }
            ?: "null reason=${app.vela.core.area.SearchClimateParser.whyNot(raw)}"))
        return table
    }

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
                  .then(function(r){ return r.text(); })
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
        const val CLIMATE_NAV_TIMEOUT_MS = 20_000L
        const val SETTLE_MS = 1_200L
        const val MAX_WARM_MS = 9_000L
    }
}

/** Hands the loaded Search document for request [id] over once it holds the popular-times week
 *  ([SearchPopularTimesParser.MARKERS]) and, when given, the place's feature id. */
internal fun popularDomScriptOf(id: String, fid: String, final: Boolean): String {
    fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    return """
        (function(){
          try {
            var h = document.documentElement ? document.documentElement.outerHTML : "";
            var f = ${q(fid)};
            var about = f === "" || h.indexOf(f) >= 0;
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

/** The climate script's reply is one `VDIAG {json}` line, then the page: (diag, page). */
internal fun splitClimateDiag(reply: String?): Pair<String?, String?> {
    if (reply == null || !reply.startsWith("VDIAG ")) return null to reply
    val nl = reply.indexOf('\n')
    if (nl < 0) return reply.removePrefix("VDIAG ") to ""
    return reply.substring(6, nl) to reply.substring(nl + 1)
}

/** Reads the month tables out of the loaded results page for request [id]: once the document holds
 *  `["Temperatures"` and is past loading, the Temperatures, Rainfall and Snowfall arrays (20 KB from
 *  each marker) go over the bridge behind a `VDIAG` line. [final] sends a diagnostic even without
 *  the marker (the page's path, its size and the head of the document) so the log shows what loaded. */
internal fun climateDomScriptOf(id: String, final: Boolean): String {
    val idj = "\"" + id.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    return """
        (function(){
          try {
            var h = document.documentElement ? document.documentElement.outerHTML : "";
            var i = h.indexOf('["Temperatures"');
            var ready = document.readyState !== "loading";
            if (i < 0 || !ready) {
              if ($final) VelaBridge.onResult($idj, "VDIAG " + JSON.stringify({nav:true, marker:i >= 0, ready:ready, bytes:h.length, path:location.pathname}) + "\n" + h.slice(0, 400000));
              return;
            }
            var out = [];
            ['["Temperatures"', '["Rainfall"', '["Snowfall"'].forEach(function(k){
              var j = h.indexOf(k);
              if (j >= 0) out.push(h.slice(j, j + 20000));
            });
            VelaBridge.onResult($idj, "VDIAG " + JSON.stringify({nav:true, marker:true, ready:true, bytes:h.length, path:location.pathname}) + "\n" + out.join("\n"));
          } catch (e) { if ($final) VelaBridge.onResult($idj, ""); }
        })();
    """.trimIndent()
}

/** Fetches [url] and, when the first answer is Google's shell without the table, the page its `&sei=` token names. */
internal fun climateScriptOf(id: String, url: String): String {
    fun jsStr(s: String): String =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\""
    val u = jsStr(url)
    val idj = jsStr(id)
    return """
        (function(){
          try {
            var d = {first:0, shell:false, sei:false, second:-1, marker:false, used:"first"};
            var out = function(t){ VelaBridge.onResult($idj, "VDIAG " + JSON.stringify(d) + "\n" + t.slice(0, 2000000)); };
            var hdrs = {credentials:"include", headers:{"accept-language":"en-US,en;q=0.9"}};
            fetch($u, hdrs)
              .then(function(r){ return r.text(); })
              .then(function(t){
                d.first = t.length;
                if (t.indexOf("Temperatures") >= 0) { d.marker = true; out(t); return; }
                var m = t.match(/enablejs\?sei=([A-Za-z0-9_-]+)/);
                d.shell = !!m;
                if (!m) { out(t); return; }
                d.sei = true;
                fetch($u + "&sei=" + encodeURIComponent(m[1]), hdrs)
                  .then(function(r2){ return r2.text(); })
                  .then(function(t2){
                    d.second = t2.length;
                    d.marker = t2.indexOf("Temperatures") >= 0;
                    if (d.marker) d.used = "second";
                    out(d.marker ? t2 : t);
                  })
                  .catch(function(e){ out(t); });
              })
              .catch(function(e){ VelaBridge.onResult($idj, ""); });
          } catch(e){ VelaBridge.onResult($idj, ""); }
        })();
    """.trimIndent()
}
