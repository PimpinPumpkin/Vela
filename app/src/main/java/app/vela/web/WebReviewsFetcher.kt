package app.vela.web

import android.content.Context
import android.net.Uri
import android.webkit.JavascriptInterface
import android.webkit.WebView
import app.vela.core.data.google.parse.ReviewsWebParser
import app.vela.core.model.Review
import dagger.hilt.android.qualifiers.ApplicationContext
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fetches a place's reviews through a hidden [WebView] - the keyless reviews source after Google
 * **deleted** the old `listentitiesreviews` endpoint (now HTTP 404) and moved reviews behind a
 * `batchexecute` RPC (`rpcids=T4jwAf`) whose request proto resisted capture.
 *
 * Rather than replay that RPC, we let Google's own JS render the reviews (loading the place's
 * canonical `?cid=` page, anonymous/no-login, desktop UA - same tactic as [WebPhotoFetcher] and
 * `WebDirectionsFetcher`) and read them back out of the DOM: per review the star rating, author,
 * relative date, text **and the reviewer's uploaded photos** (the old endpoint only ever served
 * avatars - this is also how per-review photos finally arrive). The page builds a JSON array over a
 * JS bridge; [ReviewsWebParser] (in `:core`) turns it into [Review]s.
 *
 * Strictly best-effort + lazy: any failure/timeout returns empty and the place sheet just shows no
 * reviews. Serialized by the base session since the single WebView navigates per place.
 */
@Singleton
class WebReviewsFetcher @Inject constructor(
    @ApplicationContext context: Context,
    private val diag: app.vela.core.diag.DiagLog,
    private val calibration: app.vela.core.config.CalibrationStore,
) : HiddenWebView(context, "reviews") {
    private val progress = ConcurrentHashMap<String, (Int) -> Unit>()
    private val partial = ConcurrentHashMap<String, (List<Review>) -> Unit>()
    private val caps = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val hists = ConcurrentHashMap<String, (List<Int>) -> Unit>()
    private val featureOf = ConcurrentHashMap<String, String>()
    // Request ids whose scraper is already in the page: the settle timer and the load cap race
    // to inject it, and only the first may.
    private val injected = java.util.Collections.synchronizedSet(HashSet<String>())

    override fun bridge(): Any = ReviewBridge()

    private inner class ReviewBridge {
        @JavascriptInterface
        fun onResult(id: String, payload: String) = deliver(id, payload)

        // Live "N reviews found so far" ticks from the scraper (the scrape runs ~10-40 s on busy
        // pages; the UI shows this so the wait reads as progress, not a hang). Arrives on the
        // WebView's JavaBridge thread, so the callback must be thread-safe.
        @JavascriptInterface
        fun onProgress(id: String, n: Int) {
            progress[id]?.invoke(n)
        }

        // Scrape PROBE (diagnostics only): what the page looks like from inside the hidden
        // WebView every few seconds - tabs found, whether the reviews tab opened, cards on
        // screen, viewport size. This is how a "collecting reviews" that never lands gets
        // diagnosed from a Diagnostics export instead of a guess (issue #359).
        @JavascriptInterface
        fun onInfo(id: String, text: String) {
            android.util.Log.i("VelaReviews", text)
            diag.record("reviews", "probe", text)
        }

        // The accumulated reviews SO FAR, sent whenever the count grows: the sheet streams them
        // into the list under the progress bar instead of making the user stare at a bar for 30 s.
        // Same JavaBridge thread; parse failures are dropped (the final onResult is authoritative).
        // Whether request [id] still has a waiter: false once the sheet closed, the place changed or
        // the fetch timed out, so the page's poll loop stops instead of ticking on for nobody.
        @JavascriptInterface
        fun alive(id: String): Boolean = isPending(id)

        // The star breakdown ([5-star..1-star] counts), read off the same page in passing.
        @JavascriptInterface
        fun onHistogram(id: String, json: String) {
            val cb = hists[id] ?: return
            runCatching { org.json.JSONArray(json).let { a -> List(a.length()) { a.getInt(it) } } }.getOrNull()
                ?.takeIf { it.size == 5 && it.sum() > 0 }?.let(cb)
        }

        // The topic chips ("wait time ×139") of the Reviews tab, kept for the tab's chip row.
        @JavascriptInterface
        fun onChips(id: String, json: String) {
            val fid = featureOf[id] ?: return
            val list = runCatching { org.json.JSONArray(json).let { a -> List(a.length()) { a.getString(it) } } }.getOrNull()
                ?.filter { it.isNotBlank() }?.take(24)?.takeIf { it.isNotEmpty() } ?: return
            main.post { app.vela.ui.place.ReviewTopicsSink.offer(fid, list) }
        }

        @JavascriptInterface
        fun onPartial(id: String, payload: String) {
            val cb = partial[id] ?: return
            runCatching { ReviewsWebParser.parse(payload) }.getOrNull()?.let { if (it.isNotEmpty()) cb(it) }
        }
    }

    /** Reviews for [featureId] (`0x..:0x..`), newest/most-relevant first as Google renders them,
     *  each with its uploaded photos, or empty on any failure. [onProgress] streams the running
     *  count while the scrape is in flight; [onPartial] streams the accumulated reviews themselves
     *  (a growing prefix of the final result). Both are called off the main thread. */
    suspend fun fetch(
        featureId: String,
        onProgress: (Int) -> Unit = {},
        onPartial: (List<Review>) -> Unit = {},
        // How many to scrape before stopping: a place tap takes the first page (FIRST_REVIEWS in
        // MapViewModel), the full-load setting keeps the old 50. Each page past the first is
        // another feed request to Google.
        cap: Int = 50,
        onHistogram: (List<Int>) -> Unit = {},
    ): List<Review> {
        val cid = cidOf(featureId) ?: return emptyList()
        return session {
            var reqId = ""
            val raw = try {
                request(TOTAL_TIMEOUT_MS) { id ->
                    reqId = id
                    progress[id] = onProgress
                    partial[id] = onPartial
                    caps[id] = cap
                    hists[id] = onHistogram
                    featureOf[id] = featureId
                    // Blank the PREVIOUS place's DOM before navigating: a slow load could otherwise
                    // let the MAX_LOAD cap inject the scraper into the old page and return the
                    // previous place's reviews for THIS featureId (empty > wrong).
                    evaluate("try{document.documentElement.innerHTML=''}catch(e){}")
                    val hl = reviewsHl()
                    diag.record("reviews", "load hl=$hl app=${app.vela.ui.AppLocale.language.value.ifBlank { "system" }} region=${DiagRegion.of(context)}", "cid=$cid")
                    load(app.vela.core.config.CalibrationStore.latest.placePage(cid, hl), id)
                    // Proceed even if the SPA's onPageFinished is slow.
                    main.postDelayed({ inject(id) }, MAX_LOAD_MS)
                }
            } finally {
                progress.remove(reqId)
                partial.remove(reqId)
                caps.remove(reqId)
                hists.remove(reqId)
                featureOf.remove(reqId)
                injected.remove(reqId)
            }
            val parsed = if (raw.isNullOrEmpty()) emptyList() else runCatching { ReviewsWebParser.parse(raw) }.getOrDefault(emptyList())
            diag.record(
                "reviews",
                if (raw == null) "timed out after ${TOTAL_TIMEOUT_MS / 1000} s with nothing" else "${parsed.size} review(s) parsed",
                parsed.firstOrNull()?.text?.take(60)?.let { "first text: $it" },
            )
            parsed
        }
    }

    /** Only google.com pages: a stray click on an external link (the place's website or menu
     *  action) must not navigate the hidden WebView away. */
    override fun allowNavigation(url: Uri): Boolean {
        val host = url.host.orEmpty()
        return host == "google.com" || host.endsWith(".google.com")
    }

    override fun configure(view: WebView) {
        // Desktop-WIDTH layout, not just a desktop UA: without the wide viewport the page lays
        // out at the WebView's CSS width (1200 physical px is ~450 CSS px on a 2.75x phone), which
        // is Google's narrow layout where the Reviews tab shows five cards and a button, and the
        // scrape settled on those five (2026-09-13). With it the CSS viewport is the desktop 980
        // px and the tab holds the full paged list the browser shows.
        view.settings.useWideViewPort = true
        view.settings.loadWithOverviewMode = true
        // Give the hidden (never-attached) WebView a REAL offscreen viewport. Google's reviews list is
        // virtualized + lazy-loaded off the scroll viewport; a 0x0 headless WebView renders the chrome
        // (rating histogram, topic filters) but NEVER the review cards. A tall explicit layout makes the
        // scroll pane real so the list renders + pages. (The photo gallery's category grids need the
        // same treatment, see WebPhotoFetcher.)
        // The size is in CSS px x density: Google's page carries a width=device-width viewport
        // meta, which makes useWideViewPort a no-op, so the DESKTOP layout (the full paged review
        // list in the tab) only comes from a physically wide view. 1200 physical px on a 2.75x phone
        // was 436 CSS px, the narrow layout with five cards and a button, and the scrape settled
        // on those five (2026-09-13).
        val density = view.resources.displayMetrics.density.coerceAtLeast(1f)
        val wPx = (WV_WIDTH * density).toInt()
        val hPx = (WV_HEIGHT * density).toInt()
        view.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(wPx, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(hPx, android.view.View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, wPx, hPx)
        // A never-attached WebView reads as a BACKGROUND page to Chromium: JS timers throttle
        // toward 1 Hz and rAF-driven rendering slows, which is why the visible Google Maps
        // WebView pages reviews near-instantly while this scrape crawled. Resume the timers once
        // so the renderer runs at foreground cadence (the session resumes the view per fetch).
        view.onResume()
        view.resumeTimers()
    }

    override fun onPageFinished(view: WebView, url: String?, requestId: String) {
        // Diagnostics: which page Google actually served, and in what language (issue #359: a
        // reader whose reviews stay English while the app asks for zh-TW; the export says which
        // side to blame).
        view.evaluateJavascript(
            JsNames.of("location.host+location.pathname.split('/@')[0].slice(0,40)+' lang='+document.documentElement.lang+' nav='+navigator.language"),
        ) { v -> diag.record("reviews", "page loaded", v?.trim('"')) }
        main.postDelayed({ inject(requestId) }, SETTLE_MS)
    }

    /** Start the scrape for request [id] once: the page-finish settle and the load cap both call
     *  this, and a request that is gone (timed out, superseded) gets nothing injected. */
    private fun inject(id: String) {
        if (!isPending(id) || !injected.add(id)) return
        webView?.evaluateJavascript(JsNames.of(extractScript(id, caps[id] ?: 50)), null)
    }

    /** The Google "cid" = the LOW half of the `0xHIGH:0xLOW` feature id as an unsigned decimal, the
     *  canonical `maps.google.com?cid=` deep-link to a place. */
    private fun cidOf(featureId: String): String? {
        val low = featureId.substringAfter(":", "").removePrefix("0x").ifBlank { return null }
        return runCatching { BigInteger(low, 16).toString() }.getOrNull()
    }

    /** Self-polling DOM scraper: open the full reviews list, then scroll it a window at a time,
     *  ACCUMULATING each review card into a keyed set (Google virtualizes the panel - it recycles
     *  DOM nodes as you scroll, so any single snapshot holds only ~10 cards; the union across scroll
     *  positions is the full list). Bridges the accumulated JSON array back once the list is exhausted
     *  or the cap is hit. */
    /** The :core review-word patterns, quoted for embedding in the scraper's JavaScript. */
    // Words + selectors come from the signed calibration bundle when it carries them
    // (`reviewWords`, `reviewSelectors`), else the compiled values - so a rotated class name or a
    // language Google renames the tab in is a config edit (2026-09-13).
    private fun reviewPatternJs(): String =
        jsString(calibration.current().reviewWords?.get("review") ?: app.vela.core.data.ReviewWords.REVIEW_PATTERN)
    private fun allPatternJs(): String =
        jsString(calibration.current().reviewWords?.get("all") ?: app.vela.core.data.ReviewWords.ALL_PATTERN)
    private fun morePatternJs(): String =
        jsString(calibration.current().reviewWords?.get("more") ?: app.vela.core.data.ReviewWords.MORE_PATTERN)
    private fun selectorsJs(): String {
        val r = calibration.current().reviewSelectors.orEmpty()
        fun sel(k: String, def: String) = "\"$k\":" + jsString(r[k] ?: def)
        return "{" + listOf(
            sel("card", DEFAULT_CARD_SEL), sel("id", DEFAULT_ID_SEL), sel("moreToggle", DEFAULT_MORE_TOGGLE_SEL),
            sel("author", DEFAULT_AUTHOR_SEL), sel("text", DEFAULT_TEXT_SEL), sel("date", DEFAULT_DATE_SEL),
        ).joinToString(",") + "}"
    }

    private fun jsString(v: String): String =
        "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun extractScript(id: String, cap: Int = 50): String {
        val idj = "\"" + id.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        return """
            (function(){
              var ID=$idj, tries=0, opened=false, acc={}, accN=0, lastN=0, noGrow=0, atBottom=0;
              try{ VelaBridge.onInfo(ID, JSON.stringify({start:1,title:(document.title||'').slice(0,40),url:location.pathname.split('/@')[0].slice(0,60),ready:document.readyState,w:window.innerWidth,h:window.innerHeight})); }catch(e){}
              window.onerror=function(m,src,l){ try{ VelaBridge.onInfo(ID,'jserror '+m+' @'+l); }catch(e){} };
              var openedAt=-1, lastRep=-1, openedBy='', sawEntry=false, everCards=false, btnReclicks=0, allClicked=false;
              var CAP=$cap;
              // The rating sits at the FRONT of the star widget's aria-label in every language
              // ("5 stars", "5 顆星", "5 étoiles"), so read the leading number rather than looking
              // for the English word - that match returned 0 for every review the moment the page
              // was not English (issue #278).
              function num(s){ var m=(s||'').match(/^\s*([1-5])(?:[.,]0)?\b/); return m?parseInt(m[1],10):0; }
              // "Reviews" across the languages Vela ships, for the TAB (matched only against
              // role="tab", where the choices are Overview / Reviews / About, so a loose contains
              // is safe) and for the "more reviews" BUTTON. The button additionally requires a
              // "more" word: a bare review-word match there would hit "Write a review" (zh-TW
              // "撰寫評論"), and clicking that opens the review composer instead of the list.
              // The word lists live in :core ReviewWords so they can be unit-tested; a list that
              // silently stops matching is invisible until someone reports missing reviews.
              // Kotlin templates: `${'$'}{...}` here would emit the LITERAL text into the page
              // (it did from 2026-09-06 to 2026-09-13: "missing ) after argument list" at this
              // line, every scrape timed out with nothing, issue #359 for every language).
              var REVIEW_WORD=new RegExp(${reviewPatternJs()},'i');
              $STRIP_PLACE_NAME_JS
              var MORE_WORD=new RegExp(${morePatternJs()},'i');
              var SEL=${selectorsJs()};
              function t1(c,sel){ var e=c.querySelector(sel); return e?(e.textContent||'').trim():''; }
              function extract(){
                // Review cards are `.jJc9Ad`, each with a unique `data-review-id` - far more robust than the
                // old "div with one star + text" heuristic, which also matched the place header ("4.6 stars
                // (57,969)") and affiliate ticket cards, and missed most real reviews.
                var revs=[].slice.call(document.querySelectorAll(SEL.card));
                return revs.map(function(c){
                  var idEl=c.querySelector(SEL.id); var rid=idEl?(idEl.getAttribute('data-review-id')||idEl.getAttribute('data-id')||''):'';
                  // Rating: the star widget's aria-label LEADS WITH THE NUMBER in every language
                  // ("5 stars", "5 顆星", "5 étoiles", "5 звёзд"), so key on that instead of the
                  // English word. The old `aria-label*="star"` selector matched nothing the moment
                  // the page was served in the user's own language, and every rating came back
                  // null (issue #278; verified live on a zh-TW page where the label read "5 顆星").
                  var star=null;
                  var cand=[].slice.call(c.querySelectorAll('[role="img"][aria-label],span[aria-label]'));
                  for(var si=0;si<cand.length;si++){
                    var sl=(cand[si].getAttribute('aria-label')||'').trim();
                    if(/^[1-5]([.,]0)?(\s|\u00a0)*\D/.test(sl)){ star=cand[si]; break; }
                  }
                  // author: Google's review name class, else pull the NAME out of a button aria - the
                  // name is always right before "'s review" (after a "Share "/"Photo N on " prefix) or
                  // after "Photo of ". (Class names rotate; the aria phrasing is stable + semantic.)
                  var author=t1(c,SEL.author);
                  if(!author){ var bs=[].slice.call(c.querySelectorAll('button[aria-label],a[aria-label]'));
                    var strip=/^(?:Share|Like|Response from|Photo of|Photo\s*\d*\s*on|\+?\s*\d*\s*(?:more\s*)?photos?\s*on|\d+\s*photos?\s*on)\s+/i;
                    for(var i=0;i<bs.length;i++){ var a=bs[i].getAttribute('aria-label')||'';
                      var m=a.match(/^(.+?)'s review\b/); var cand=m?m[1]:(a.match(/^Photo of (.+)${'$'}/)||[])[1];
                      if(cand){ var nm=cand.replace(strip,'').trim(); if(nm){ author=nm; break; } } } }
                  // review text: the wiI7pd body, else the longest leaf span that isn't chrome.
                  var text=t1(c,SEL.text);
                  if(!text){ var best=0; [].slice.call(c.querySelectorAll('span')).forEach(function(s){ if(s.childElementCount===0){ var tt=(s.textContent||'').trim(); if(tt.length>best && tt.length>12 && !/^(see more|more|like|share|response from|local guide)/i.test(tt) && !/\bstar/i.test(tt)){ best=tt.length; text=tt; } } }); }
                  // relative date. `.rsqaWe` is the date element when present; else scan leaf spans.
                  // The old fallback grabbed the FIRST span merely CONTAINING "ago" (tt<22, /\bago\b/) -
                  // which also matches a short sentence in the review body ("been pthere ago"… any body
                  // span with "ago") and only knew English "ago"/bare-year. Anchor to the full relative-
                  // date shape ("10 months ago", "a year ago", "Edited 2 weeks ago") or a lone year,
                  // skip owner "Response" lines, and skip spans whose text is part of the review body -
                  // so we pick the real date, not a phrase out of the prose.
                  var date=t1(c,SEL.date);
                  if(!date){ var body=(text||'').toLowerCase();
                    var reRel=/^(?:edited\s+)?(?:an?|\d+)\s+(?:second|minute|hour|day|week|month|year)s?\s+ago${'$'}/i;
                    [].slice.call(c.querySelectorAll('span')).forEach(function(s){ if(date||s.childElementCount>0) return;
                      var tt=(s.textContent||'').trim();
                      if(tt.length<28 && (reRel.test(tt)||/^20\d\d${'$'}/.test(tt)) && !/^response/i.test(tt) && body.indexOf(tt.toLowerCase())<0) date=tt; }); }
                  var avatar=''; var ai=c.querySelector('img'); if(ai && /googleusercontent/.test(ai.src||'')) avatar=ai.src;
                  var photos=[];
                  function addPhoto(u){ if(u && u!==avatar && /googleusercontent/.test(u) && !/\/a[\/-]|ACg8oc|ALV-/.test(u) && photos.indexOf(u)<0) photos.push(u); }
                  // Uploaded review photos are a <button>/<a> with a background-image on most layouts, but
                  // some cards expose them as plain <img> tiles - collect BOTH (avatar-filtered) so a card
                  // whose photos aren't button-backed still gets a tappable, author·date-captioned strip.
                  // (Was button-background-only, which silently dropped the whole strip on those cards.)
                  [].slice.call(c.querySelectorAll('button,a')).forEach(function(b){
                    var bg=''; try{ bg=getComputedStyle(b).backgroundImage||''; }catch(e){}
                    var mm=bg.match(/url\(["']?(https:\/\/[^"')]+googleusercontent[^"')]+)/);
                    if(mm) addPhoto(mm[1]);
                  });
                  [].slice.call(c.querySelectorAll('img')).forEach(function(im){ addPhoto(im.src||''); });
                  // A review Google translated: the card carries a switch ("Translated by Google . See original (Japanese)"),
                  // aria-checked true while the translation shows. sw 1 = translation shows, 2 = original shows, 0 = no switch
                  // (Google's own markup hook, the same in every UI language; a card without a review id is not tracked).
                  var swEl=rid?c.querySelector('button[role="switch"][jsaction*="showReviewInOriginal"]'):null, sw=0, lg='';
                  if(swEl){ sw=(swEl.getAttribute('aria-checked')==='true')?1:2; var lm=(swEl.textContent||'').match(/\(([^)]{2,40})\)/); if(lm) lg=lm[1].trim(); }
                  return { rid:rid, r:num(star&&star.getAttribute('aria-label')), a:author.slice(0,80), d:date, t:text, av:avatar, p:photos.slice(0,10), sw:sw, lg:lg };
                  // Require an AUTHOR (rid stays the de-dup key): the parser drops author-less entries
                  // anyway, so letting them through only wastes CAP slots on cards we can't render.
                }).filter(function(x){ return x.a; });
              }
              // Expand truncated review bodies. The class hook (`.w8nwRe` is the card's More toggle)
              // works in EVERY UI language; the label regex stays as a fallback for older layouts
              // (it only knows English, which silently skipped expansion under any other hl).
              function expand(){
                [].slice.call(document.querySelectorAll(SEL.moreToggle)).forEach(function(b){ try{ b.click(); }catch(e){} });
                [].slice.call(document.querySelectorAll('button')).forEach(function(b){ var l=((b.getAttribute('aria-label')||b.textContent)||'').trim(); if(/^(see more|more)${'$'}/i.test(l)){ try{ b.click(); }catch(e){} } });
              }
              // De-dupe across scroll windows by the review's stable id (falls back to author+date+text).
              function key(x){ return x.rid || ((x.a||'')+'|'+(x.d||'')+'|'+((x.t||'').slice(0,48))); }
              // The accumulated reviews so far, capped - used for both the partial streams and the
              // final result, so a partial is always a prefix-consistent snapshot of the final list.
              // A card seen only in its original so far goes out with that text as the body, as a COPY: snap() also runs for
              // progress updates, and moving the fields in place made a later, longer original look like a second text.
              function snap(){ var o=[]; for(var k in acc){ var e=acc[k]; o.push((e.sw && !e.t) ? Object.assign({}, e, {t:e.ot, ot:''}) : e); } return o.slice(0,CAP); }
              // Scroll each tall left-column panel down by ~80% of a viewport (windows overlap so no
              // card is skipped past). Returns true if anything actually moved (false ⇒ at the bottom).
              function scrollStep(){
                var moved=false;
                try{ [].slice.call(document.querySelectorAll('div')).forEach(function(d){
                  if(d.scrollHeight>d.clientHeight+200 && d.clientHeight>250 && d.getBoundingClientRect().left<640){
                    var before=d.scrollTop; d.scrollTop=Math.min(d.scrollHeight, d.scrollTop+Math.round(d.clientHeight*0.8));
                    if(d.scrollTop>before+5) moved=true;
                  }
                }); }catch(e){}
                // Narrow layout (the hidden WebView is ~450 CSS px wide on a 2.75x phone): the
                // review feed is not always an inner scroller, the DOCUMENT pages it. Scroll the
                // window too, or the scrape settles on the first 5 cards (2026-09-13).
                if(!moved){ try{ var y0=window.scrollY; window.scrollBy(0, Math.round(window.innerHeight*0.8)); if(window.scrollY>y0+5) moved=true; }catch(e){} }
                return moved;
              }
              // Open the FULL reviews list. The canonical entry is the "Reviews" role=tab; fall back to a
              // "More reviews" button for layouts that only expose that. On busy pages (food/retail) the
              // tab's list can take ~8 s to render after the click - the idle-bail is gated on `sawCards`
              // below so we never quit during that blank window (that was the "only 3 reviews" bug).
              function openFull(){
                // Prefer the "Reviews" role=tab. Click it every tick UNTIL it actually reports selected -
                // a click on a not-yet-hydrated tab silently no-ops, so one-and-done can leave the list
                // unopened. Once selected we latch `opened` and STOP clicking: re-clicking a selected-but-
                // still-loading list restarts its ~8 s render (that regression turned busy pages back to 3).
                var ts=[].slice.call(document.querySelectorAll('[role="tab"]'));
                for(var i=0;i<ts.length;i++){
                  var tl=velaNoName(((ts[i].getAttribute('aria-label')||ts[i].textContent)||'').trim());
                  if(REVIEW_WORD.test(tl)){
                    sawEntry=true;
                    if((ts[i].getAttribute('aria-selected')||'')==='true'){ if(!opened){ opened=true; openedAt=tries; openedBy='tab'; } return; }
                    try{ ts[i].click(); }catch(e){}
                    return;
                  }
                }
                // No reviews tab in this layout - fall back to the "More reviews" button. Unlike the
                // tab there's no aria-selected to confirm the click took, so it's clicked once and
                // the tick loop re-arms it ONE time if nothing ever renders (a not-yet-hydrated
                // button silently no-ops, same as the tab).
                if(opened) return;
                var bs=[].slice.call(document.querySelectorAll('button'));
                for(var i=0;i<bs.length;i++){ var l=velaNoName((bs[i].getAttribute('aria-label')||bs[i].textContent)||''); if(REVIEW_WORD.test(l)&&MORE_WORD.test(l)){ sawEntry=true; try{ bs[i].click(); }catch(e){} opened=true; openedAt=tries; openedBy='btn'; return; } }
              }
              var histSent=false;
              function hist(){ if(histSent) return; var c={};
                [].slice.call(document.querySelectorAll('tr[aria-label]')).forEach(function(r){
                  var m=(r.getAttribute('aria-label')||'').match(/^\s*([1-5])(?!\d|[.,]\d)\D+?(\d[\d.,\s\u00a0\u202f]*)/);
                  if(m) c[m[1]]=parseInt(m[2].replace(/\D/g,''),10);
                });
                if(c['5']!==undefined && c['1']!==undefined){ histSent=true; try{ VelaBridge.onHistogram(ID, JSON.stringify([c['5']||0,c['4']||0,c['3']||0,c['2']||0,c['1']||0])); }catch(e){} }
              }
              // The topic chips row of the Reviews tab, anchored by its "All" chip like the panel's own reader:
              // sent once as "label ×count" texts; the sheet shows them over the tab's list.
              var ALL_WORD=new RegExp(${allPatternJs()},'i'), chipsSent=false;
              function chips(){ if(chipsSent) return;
                var all=[].slice.call(document.querySelectorAll('[role="main"] button')).filter(function(b){ return ALL_WORD.test((b.textContent||'').trim()); })[0];
                if(!all) return;
                var row=all.parentElement;
                for(var i=0;i<4 && row;i++){ if(row.querySelectorAll('button').length>=2) break; row=row.parentElement; }
                if(!row) return;
                var out=[];
                [].slice.call(row.querySelectorAll('button')).forEach(function(b){
                  var t=(b.textContent||'').trim(); if(!t || t.length>32 || ALL_WORD.test(t)) return;
                  var m=t.match(/^(.*?)\s*(\d+)${'$'}/);
                  out.push(m && m[1] ? (m[1].trim()+' ×'+m[2]) : t);
                });
                if(out.length){ chipsSent=true; try{ VelaBridge.onChips(ID, JSON.stringify(out)); }catch(e){} }
              }
              // A translated card keeps BOTH texts: t = Google's translation (what shows first), ot = the writer's own words,
              // each side the longest capture seen (a truncated first capture is replaced once More has expanded it).
              function mergeTr(k,x){
                var cur=acc[k];
                if(!cur){ cur={rid:x.rid,r:x.r,a:x.a,d:x.d,t:'',ot:'',lg:'',av:x.av,p:x.p,sw:1}; acc[k]=cur; accN++; }
                // The switch names the SOURCE language only while the translation shows ("See original (Japanese)");
                // once flipped it reads "See translation (English)", which must not overwrite it.
                if(x.sw===1 && x.lg) cur.lg=x.lg;
                var side=(x.sw===1)?'t':'ot';
                if((x.t||'').length>(cur[side]||'').length) cur[side]=x.t;
                if(x.p && x.p.length>(cur.p||[]).length) cur.p=x.p;
              }
              // Once a translated card's translation is fully read (expanded and unchanged since the last tick), press its switch ONCE
              // so the page shows the original; the next ticks read it. This page is hidden, so it is never switched back.
              var flipped={}, stab={};
              function flipPass(){
                [].slice.call(document.querySelectorAll(SEL.card)).forEach(function(c){
                  var idEl=c.querySelector(SEL.id); var rid=idEl?(idEl.getAttribute('data-review-id')||idEl.getAttribute('data-id')||''):'';
                  var cur=rid&&acc[rid]; if(!cur||!cur.sw||flipped[rid]) return;
                  var sw=c.querySelector('button[role="switch"][jsaction*="showReviewInOriginal"]');
                  if(!sw||sw.getAttribute('aria-checked')!=='true') return;
                  var n=(cur.t||'').length, prev=stab[rid]; stab[rid]=n;
                  if(!n||prev!==n||c.querySelector(SEL.moreToggle+'[aria-expanded="false"]')) return;
                  flipped[rid]=1; try{ sw.click(); }catch(e){}
                });
              }
              function tick(){
                // Nobody is waiting any more (sheet closed, other place, timed out): stop polling.
                var live=true; try{ live=VelaBridge.alive(ID); }catch(e){}
                if(!live) return;
                tries++;
                hist(); chips();
                // Let the SPA hydrate a beat before clicking the Reviews tab - clicking a not-yet-live
                // tab on tick 1 can silently no-op, and then the list only renders much later.
                if(tries>=2) openFull();
                expand();
                // ACCUMULATE this window's cards (don't replace) - the panel virtualizes, so each
                // scroll position exposes a fresh ~10 that would otherwise be lost when recycled.
                // Except the TEXT: a card is often harvested on the tick its More toggle was
                // clicked, before Google's async re-render swaps in the full body - so a longer
                // text for a known key REPLACES the stored entry (the "…"-truncated first capture
                // otherwise won forever; the ellipsis was in our data, not the UI).
                var revs=extract();
                for(var i=0;i<revs.length;i++){ var k=key(revs[i]); if(k.length>2){ if(revs[i].sw){ mergeTr(k,revs[i]); } else if(!acc[k]){ acc[k]=revs[i]; accN++; } else if((revs[i].t||'').length>(acc[k].t||'').length){ acc[k]=revs[i]; } } }
                flipPass();
                // Stream progress whenever the count grows: the running count (drives the "N of ~M"
                // bar) AND the accumulated reviews themselves, so the sheet fills in under the bar
                // while the scrape grinds instead of making the user stare at a bar for 30 s.
                if(accN!==lastRep){ lastRep=accN;
                  try{ VelaBridge.onProgress(ID, accN); }catch(e){}
                  try{ VelaBridge.onPartial(ID, JSON.stringify(snap())); }catch(e){}
                }
                // Are review cards rendered RIGHT NOW? On busy business pages (food, retail) the Reviews
                // tab's list can take ~8 s to populate after the click; until then the panel holds only
                // the rating histogram + topic chips, NOT the cards. This must be a per-tick check, not a
                // once-latched flag: the OVERVIEW's 3 preview cards render briefly before the tab click
                // blanks the panel, and a latch set by those let the idle-bail fire during the blank
                // window with exactly 3 accumulated (the "loaded 3 then stopped" bug).
                var cardsNow = document.querySelectorAll(SEL.card).length>0;
                if(cardsNow) everCards=true;
                if(tries===2 || tries%16===0){
                  try{
                    var tabLabels=[].slice.call(document.querySelectorAll('[role="tab"]')).map(function(t){ return ((t.getAttribute('aria-label')||t.textContent)||'').trim().slice(0,40); }).slice(0,4);
                    VelaBridge.onInfo(ID, JSON.stringify({tries:tries,tabs:tabLabels,sawEntry:sawEntry,opened:opened,by:openedBy,cardsNow:document.querySelectorAll(SEL.card).length,acc:accN,w:window.innerWidth,h:window.innerHeight,main:!!document.querySelector('[role="main"]'),title:(document.title||'').slice(0,40),body:((document.body&&document.body.innerText)||'').length,url:location.pathname.split('/@')[0].slice(0,60)}));
                  }catch(e){}
                }
                var moved=scrollStep();
                atBottom = moved ? 0 : atBottom+1;
                noGrow = (accN===lastN) ? noGrow+1 : 0;
                lastN=accN;
                // Desktop layout (2026-09-13): the Reviews TAB shows a handful of cards and an
                // "All reviews" button opens the full paged list. The tab path latches `opened`,
                // so that button was never pressed and the scrape settled on the handful. Press
                // it once, after the tab has had its render window, if the list is still short.
                if(opened && openedBy==='tab' && !allClicked && tries>=openedAt+10 && accN<=12){
                  allClicked=true;
                  var abs=[].slice.call(document.querySelectorAll('button'));
                  for(var i=0;i<abs.length;i++){ var al=((abs[i].getAttribute('aria-label')||abs[i].textContent)||''); if(REVIEW_WORD.test(al)&&MORE_WORD.test(al)){ try{ abs[i].click(); }catch(e){} openedAt=tries; noGrow=0; break; } }
                }
                // Button-path no-op retry: the click was fired blind (no aria-selected to confirm)
                // and nothing has rendered since - re-arm openFull once. Tab clicks self-retry.
                if(opened && openedBy==='btn' && !everCards && tries>=openedAt+18 && btnReclicks<1){ opened=false; openedAt=-1; btnReclicks++; }
                // Idle-bail ONLY while cards are actually on screen. When an entry (tab/button)
                // exists but hasn't opened yet, hold longer so a late-hydrating tab still gets its
                // click; a layout with NO entry at all (a tiny place whose full list IS the
                // overview) settles quickly - there's nothing more to open.
                var settled = cardsNow && (opened ? tries>=openedAt+13 : (sawEntry ? tries>=30 : tries>=17));
                // Zero-review places: no card will EVER render, so "settled" never fires - bail on
                // a generous empty deadline instead of grinding to the 60-tick hard stop (~33 s of
                // blank spinner on every review-less place).
                var emptyDone = !everCards && accN===0 && (opened ? tries>=openedAt+52 : tries>=65);
                // Idle patience: the OPENED full list pages over the network - Google's lazy-loader
                // routinely takes >2 s to fetch the next ~10 on a busy place, and 4 quiet ticks
                // (2.2 s) misread that as "done" (Taco Bell returned ~15 of 612). The unopened
                // overview has nothing to page, so it keeps the short fuse.
                var idle = opened ? (atBottom>=13 && noGrow>=18) : (atBottom>=9 && noGrow>=9);
                // Done: cap hit, OR settled at the bottom with no new reviews, OR provably empty,
                // OR ran long.
                // Stalled: the list is open, cards rendered, and nothing new for STALL_TICKS ticks. Atbottom
                // is not required: a page that keeps reporting a scroll move (a limited view of 5 cards)
                // never reached `idle` and polled to the hard stop.
                var stalled = opened && everCards && accN>0 && noGrow>=${app.vela.core.data.ReviewPoll.STALL_TICKS};
                if( accN>=CAP || (settled && idle) || stalled || emptyDone || tries>130 ){
                  try{ VelaBridge.onResult(ID, JSON.stringify(snap())); }catch(e){ try{ VelaBridge.onResult(ID,'[]'); }catch(e2){} }
                  return;
                }
                setTimeout(tick, 250);
              }
              tick();
            })();
        """.trimIndent()
    }

    internal companion object {
        // Must outlast the script's own hard stop (130 ticks x 250 ms ~ 33 s + page load) - if Kotlin
        // times out first we return EMPTY, which is worse than few. Lazy + best-effort as ever.
        const val TOTAL_TIMEOUT_MS = 45_000L
        // Compiled selector defaults (the calibration bundle's `reviewSelectors` overrides per key).
        const val DEFAULT_CARD_SEL = ".jJc9Ad"
        const val DEFAULT_ID_SEL = "[data-review-id]"
        const val DEFAULT_MORE_TOGGLE_SEL = "button.w8nwRe"
        const val DEFAULT_AUTHOR_SEL = ".d4r55,.Vpc5Fe,.TSUbDb"
        const val DEFAULT_TEXT_SEL = ".wiI7pd"
        const val DEFAULT_DATE_SEL = ".rsqaWe"
        const val SETTLE_MS = 150L

        /** Languages whose review-page wording the scraper's word lists cover (see `reviewsHl`).
         *  Outside this set the page stays English: a language the scraper cannot navigate would
         *  return FEWER reviews than English does. */
        // NB "iw" as well as "he": java.util.Locale.getLanguage() returns the OBSOLETE ISO code
        // for Hebrew on Android (the app's own resource dir is values-iw), so a "he"-only set
        // sends every Hebrew reader back to the English page - the one locale whose review words
        // were added by hand. Indonesian ("in") and Yiddish ("ji") carry the same trap.
        val SUPPORTED_HL = setOf("en", "fr", "de", "es", "it", "pt", "nl", "ru", "pl", "sv", "uk", "hu", "ro", "zh", "ja", "he", "iw")

        /** The page language for the hidden reviews WebView: the app's language when the scraper's
         *  word lists cover it (issue #278: the page language decides WHICH reviews Google serves,
         *  so a Chinese reader on an English page got English reviews), English otherwise. Chinese
         *  keeps its script (zh-TW for Traditional regions). This is the half of #307 that was
         *  described but never wired (review 2026-09-06). */
        fun reviewsHl(): String {
            val loc = app.vela.ui.AppLocale.effective()
            val lang = loc.language.lowercase()
            if (lang !in SUPPORTED_HL) return "en"
            // Google's own parameter for Hebrew is the legacy code, which is also what the
            // locale reports - pass it through rather than "correcting" it.
            if (lang == "he") return "iw"
            if (lang == "zh") {
                val hant = loc.script.equals("Hant", ignoreCase = true) || loc.country.uppercase() in setOf("TW", "HK", "MO")
                return if (hant) "zh-TW" else "zh-CN"
            }
            return lang
        }
        const val MAX_LOAD_MS = 7_000L
        // Offscreen viewport for the headless WebView - tall so the virtualized review list renders a
        // healthy batch per scroll position.
        const val WV_WIDTH = 1200  // CSS px (scaled by density at layout): the desktop layout's width
        const val WV_HEIGHT = 1000 // CSS px: SHORTER than the feed, so the pane scrolls and Google pages the next cards in (a 2400 px pane held the first 8 with nothing to scroll, 2026-09-13)
    }
}
