package app.vela.web

import android.content.Context
import android.net.Uri
import android.webkit.JavascriptInterface
import android.webkit.WebView
import app.vela.core.data.MenuPhotos
import app.vela.core.model.Photo
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fetches a place's photo gallery through a hidden [WebView] by **loading the place's own
 * `?cid=` page and scraping the rendered photo URLs out of the DOM** - the same tactic as
 * [WebReviewsFetcher].
 *
 * Why not the dedicated `hspqX` photos RPC? On-device logging (2026-06-28) proved Google
 * **degrades a bare anonymous `hspqX` POST per-session** to a single Street-View-only reply
 * (`streetviewpixels`, ~2 KB) - and a same-session retry returns the byte-identical degraded
 * answer, so the RPC is unreliable keyless. But Google **renders the real photo collage to a
 * logged-out browser on the place PAGE itself** (that's how a user sees them). So we let
 * Google's own JS draw the page and read the `googleusercontent` photo URLs back out of the
 * DOM - much harder for it to bot-degrade than a naked RPC call.
 *
 * Anonymous / no-login, desktop UA (a mobile UA deep-links to `intent://`). Strictly
 * best-effort + lazy: any failure/timeout returns empty and the caller keeps the search-preview
 * photo. Serialized by the base session since the single WebView navigates per place.
 */
@Singleton
class WebPhotoFetcher @Inject constructor(
    @ApplicationContext context: Context,
) : HiddenWebView(context, "photos") {
    private class Walk(
        val fid: String,
        val count: Int,
        val early: Boolean,
        val onPartial: ((List<Photo>) -> Unit)?,
        val onHistogram: ((List<Int>) -> Unit)?,
        val onDates: ((List<Pair<String, String>>) -> Unit)?,
        val onMenuUrl: ((String) -> Unit)?,
        val onDishes: ((List<Photo>) -> Unit)?,
    )
    private val page = Scraper<Walk>(TOTAL_TIMEOUT_MS, MAX_LOAD_MS, SETTLE_MS) { id, walk ->
        extractScript(id, walk.count, walk.early)
    }
    private val dishCache = ConcurrentHashMap<String, List<Photo>>()
    private val dateCache = ConcurrentHashMap<String, List<Pair<String, String>>>()
    private val menuUrlCache = ConcurrentHashMap<String, String>()
    // Feature ids whose TAB-LESS cached gallery already got its one self-heal retry this session.
    private val retriedTabless = java.util.Collections.synchronizedSet(HashSet<String>())
    // featureId -> [5-star..1-star] counts, so a cached-gallery revisit still gets its histogram
    // (the photo cache hit skips the whole walk). Tiny payloads; same rough cap as the photo LRU.
    private val histCache = ConcurrentHashMap<String, List<Int>>()
    @Volatile private var warming: CompletableDeferred<Unit>? = null
    @Volatile private var warmed = false

    // featureId -> its scraped gallery. Re-tapping a place (or bouncing back from directions) then
    // shows photos INSTANTLY instead of re-running the ~20 s scrape. Access-order LRU, small cap.
    private val cache = object : LinkedHashMap<String, List<Photo>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Photo>>) = size > 32
    }

    override fun bridge(): Any = PhotoBridge()

    private inner class PhotoBridge {
        @JavascriptInterface
        fun onResult(id: String, payload: String) = deliver(id, payload)

        // Streaming: the scraper reports the accumulated set whenever it GROWS, so the gallery
        // fills in as tabs are visited instead of arriving all at once at the end. JavaBridge
        // thread: the callback must be thread-safe.
        @JavascriptInterface
        fun onPartial(id: String, payload: String) {
            page[id]?.onPartial?.invoke(parseLines(payload))
        }

        // Per-photo posted dates mined from the place page's own APP_INITIALIZATION_STATE, the
        // replacement for the dead hspqX RPC (probe 2026-07-11: the blob carries relative
        // "N ago" strings AND absolute [Y,M,D] arrays beside the photo urls). Zero extra
        // requests; JSON = [[url, dateText], ...].
        @JavascriptInterface
        fun onDates(id: String, json: String) {
            val pairs = runCatching {
                val a = org.json.JSONArray(json)
                (0 until a.length()).mapNotNull { i ->
                    val e = a.optJSONArray(i) ?: return@mapNotNull null
                    val u = e.optString(0); val d = e.optString(1)
                    if (u.isNotBlank() && d.isNotBlank()) u to d else null
                }
            }.getOrNull().orEmpty()
            val walk = page[id] ?: return
            if (pairs.isEmpty()) return
            dateCache[walk.fid] = pairs
            walk.onDates?.invoke(pairs)
        }

        @JavascriptInterface
        fun onMenuDetails(id: String, raw: String) {
            val walk = page[id] ?: return
            if (raw.length > 256_000) return
            val (url, dishes) = app.vela.core.data.google.parse.SearchParser.embeddedMenu(raw, walk.fid) ?: return
            if (url != null) onMenuUrl(id, url)
            if (dishes.isNotEmpty()) {
                dishCache[walk.fid] = dishes
                walk.onDishes?.invoke(dishes)
            }
        }

        @JavascriptInterface
        fun onMenuUrl(id: String, url: String) {
            val walk = page[id] ?: return
            val link = MenuPhotos.validHttpUrl(url) ?: return
            menuUrlCache[walk.fid] = link
            walk.onMenuUrl?.invoke(link)
        }

        // Why the walk ended the way it did (tab count, when the gallery opened, whether the
        // late-tab rescue fired, total ticks): the menu tab's no-show diagnosis (user 2026-07-11).
        @JavascriptInterface
        fun onInfo(id: String, json: String) {
            android.util.Log.i("VelaPhotoWalk", "$id $json")
        }

        // The place page's rating distribution ([5-star..1-star] counts) scraped in passing while
        // the photo walk is on the overview, the same aria-label table rows the reviews panel
        // reads. One-shot per fetch; JavaBridge thread, callback must be thread-safe.
        @JavascriptInterface
        fun onHistogram(id: String, json: String) {
            val counts = runCatching {
                val a = org.json.JSONArray(json); (0 until a.length()).map { a.getInt(it) }
            }.getOrNull()?.takeIf { it.size == 5 } ?: return
            val walk = page[id] ?: return
            histCache[walk.fid] = counts
            walk.onHistogram?.invoke(counts)
        }
    }

    /** Prime the hidden WebView BEFORE the first place is opened (call once results land):
     *  creates the WebView and loads maps.google.com once, so the first real photo fetch reuses
     *  a live renderer, warm HTTP/2 connections, cookies, and cached JS, instead of paying the
     *  whole cold start on top of the place page load. Booted, not running: the session puts
     *  the view to sleep once the page has landed. No-op while the view exists. */
    suspend fun warm() {
        if (warmed) return
        session {
            if (warmed || webView != null) return@session
            warmed = true
            val w = CompletableDeferred<Unit>()
            warming = w
            withContext(Dispatchers.Main) {
                ensureWebView().loadUrl(app.vela.core.config.CalibrationStore.latest.photoWarmUrl)
                main.postDelayed({ if (!w.isCompleted) w.complete(Unit) }, MAX_WARM_MS)
            }
            w.await()
            warming = null
        }
    }

    override fun onReaped() {
        warmed = false // a later search boots it again
        warming?.complete(Unit)
    }

    /** The gallery for [featureId] (`0x..:0x..`): each [Photo] is its URL plus the gallery-tab
     *  [Photo.category] when Google tagged it (Menu / Food & drink / Vibe / By owner; null = All).
     *  No posted date from a DOM scrape. Empty on any failure. [count] caps how many we keep. */
    suspend fun fetch(
        featureId: String,
        count: Int = 80,
        // FIRST BATCH (2026-09-23): stop the walk as soon as [count] photos are in, instead of
        // visiting every gallery tab. A place tap takes the first few; "More photos" asks again
        // without it. A first batch is never cached as the gallery (it is not the gallery).
        early: Boolean = false,
        onPartial: ((List<Photo>) -> Unit)? = null,
        onHistogram: ((List<Int>) -> Unit)? = null,
        onPhotoDates: ((List<Pair<String, String>>) -> Unit)? = null,
        onMenuUrl: ((String) -> Unit)? = null,
        onDishes: ((List<Photo>) -> Unit)? = null,
    ): List<Photo> {
        val cid = cidOf(featureId) ?: return emptyList()
        synchronized(cache) { cache[featureId] }?.let { cached ->
            if (onHistogram != null) histCache[featureId]?.let(onHistogram) // cached walk = cached histogram
            if (onPhotoDates != null) dateCache[featureId]?.let(onPhotoDates)
            if (onDishes != null) dishCache[featureId]?.let(onDishes)
            if (onMenuUrl != null) menuUrlCache[featureId]?.let(onMenuUrl)
            // A CATEGORIZED gallery is served from cache forever (it can't get better). A
            // TAB-LESS one gets ONE fresh walk per session: one flaky fetch used to poison the
            // place all session, "sometimes there's just no Menu tab" (user 2026-07-11). The
            // cached set still shows instantly; the retry streams over it if it finds more.
            if (cached.any { it.category != null } || !retriedTabless.add(featureId)) return cached
            onPartial?.invoke(cached)
        }
        return session {
            val walk = Walk(featureId, count, early, onPartial, onHistogram, onPhotoDates, onMenuUrl, onDishes)
            val raw = page.fetch(walk) { app.vela.core.config.CalibrationStore.latest.placePage(cid, "en") }
            val out = raw?.let { parseLines(it) } ?: emptyList()
            if (out.isNotEmpty() && !early) synchronized(cache) { cache[featureId] = out } // cache only real, whole galleries
            out
        }
    }

    /** Google.com pages only: the overview has a bare "Menu" ACTION LINK to the restaurant's own
     *  site; following it would kill the scrape (and quietly load a third-party site here). */
    override fun allowNavigation(url: Uri) = url.isGoogleCom()

    override fun configure(view: WebView) {
        // Real offscreen viewport: the category grids are VIRTUALIZED (like the reviews list); at
        // 0x0 a category tab renders only ~1 tile, so a tall viewport is what makes each category
        // populate fully.
        view.setViewport(WV_WIDTH, WV_HEIGHT)
    }

    /** Loaded whole: a picture that does not load is taken off the page by Google's script, the
     *  place's main photo first, and the walk then misses it. */
    override fun skipResource(request: android.webkit.WebResourceRequest) = false

    override fun onPageFinished(view: WebView, url: String?, requestId: String) {
        warming?.let { w -> main.postDelayed({ if (!w.isCompleted) w.complete(Unit) }, WARM_SETTLE_MS); return }
        page.settled(requestId)
    }

    /** Each line is "category\turl" (category "" = uncategorized/All), shared by the final result
     *  and the streamed partials. */
    private fun parseLines(raw: String): List<Photo> = raw.split("\n").mapNotNull { line ->
        if (line.isBlank()) return@mapNotNull null
        val tab = line.indexOf('\t')
        if (tab < 0) Photo(upsize(line.trim()))
        else Photo(upsize(line.substring(tab + 1).trim()), category = line.substring(0, tab).trim().ifBlank { null })
    }

    /** Up-size a FIFE thumbnail URL for the sheet's photo strip. */
    private fun upsize(u: String): String =
        u.replace(Regex("=w\\d+-h\\d+[^=]*$"), "=w600-h450").replace(Regex("=s\\d+[^=]*$"), "=s600")

    /** Self-polling DOM scraper: open the gallery, then VISIT EACH CATEGORY TAB (Menu / Food & drink /
     *  Vibe / By owner) in turn - clicking it, scrolling, and tagging the photos it shows with that
     *  category - then sweep the "All" view for the rest (uncategorized). Bridges "category\turl" lines
     *  back, de-duped by image id (first category a photo appears under wins). Avatars + Street View
     *  excluded. Google keeps these tabs in the DOM (verified on-device), so this is keyless. */
    private fun extractScript(id: String, cap: Int, early: Boolean = false): String {
        val idj = "\"" + id.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        return """
            (function(){
              var ID=$idj, CAP=$cap, EARLY=${if (early) "true" else "false"}, acc={}, tries=0, phase=0, cats=[], ci=0, sub=0, opened=false, pre={}, openedAt=0, rescued=0;
              // The gallery tabs worth tagging (skip All/Latest/Videos/Street View - All is the fallback
              // sweep). Menu names cover the app's 11 languages (tabs arrive localized).
              var CATRE=/^(menu|menú|menù|speisekarte|cardápio|menukaart|меню|meny|food|drink|vibe|by owner)/i;
              var MENURE=/^(menu|menú|menù|speisekarte|cardápio|menukaart|меню|meny)/i;
              function ok(u){ return !!u && u.indexOf('googleusercontent')>=0 && !/streetviewpixels/.test(u) && !/\/a[\/-]|ACg8oc|ALV-/.test(u); }
              function idOf(u){ return u.replace(/=[wshpc].*$/,''); }
              function urlOf(el){ var u=el.currentSrc||el.src||''; if(!u || u.indexOf('googleusercontent')<0){ var bg=el.style.backgroundImage||''; if(!bg){ try{ bg=getComputedStyle(el).backgroundImage||''; }catch(e){} } var m=bg.match(/url\(["']?([^"')]+)/); if(m) u=m[1]; } return u; }
              function collect(cat,skip){ [].slice.call(document.querySelectorAll('img,[role="img"],button,a,[style*="background"]')).forEach(function(el){ var u=urlOf(el); if(ok(u)){ var k=idOf(u); if(skip && skip[k]) return; if(!acc[k]) acc[k]={c:cat,u:u}; else if(cat && !acc[k].c) acc[k].c=cat; } }); }
              function snap(){ var s={}; [].slice.call(document.querySelectorAll('img,[role="img"],button,a,[style*="background"]')).forEach(function(el){ var u=urlOf(el); if(ok(u)) s[idOf(u)]=1; }); return s; }
              // Tabs come from role="tab" ONLY: the place overview also has a bare "Menu" ACTION LINK (an
              // <a> to the restaurant's own site) - clicking that would navigate the WebView off Maps and
              // kill the scrape. (The Kotlin side also blocks off-google navigations as a belt-and-braces.)
              function tabEls(){ return [].slice.call(document.querySelectorAll('[role="tab"]')); }
              // Google can announce a count in aria-label while displaying a plain category.
              // Use the same normalized name for discovery, activation and selection.
              function tabName(el){
                var visible=(el.textContent||'').trim();
                var label=(el.getAttribute('aria-label')||'').trim();
                var name=CATRE.test(visible) ? visible : label||visible;
                return name.replace(/\s*\(?[\d,.]+\)?$/,'').trim();
              }
              function tabFor(name){ return tabEls().find(function(el){ return tabName(el)===name; }); }
              function clickTab(name){ var el=tabFor(name); if(el) el.click(); }
              function tabSelected(name){ var el=tabFor(name); return !!el && el.getAttribute('aria-selected')==='true'; }
              // One-shot: after the gallery opens, its own tiles carry "Photo 2 of 45"-style labels that
              // match /photos?/ - re-firing this would click INTO a photo lightbox and break the tab walk.
              function clickPhotos(){ if(opened) return; var bs=[].slice.call(document.querySelectorAll('button,a')); for(var i=0;i<bs.length;i++){ var l=((bs[i].getAttribute('aria-label')||'')+' '+(bs[i].textContent||'')).toLowerCase(); if((/(^|\s)photos?(\s|${'$'})|see (all )?photos|all photos/.test(l)) && !/street ?view|review|profile|video/.test(l)){ try{ bs[i].click(); }catch(e){} opened=true; openedAt=tries; return; } } }
              function scroll(){ try{ [].slice.call(document.querySelectorAll('div')).forEach(function(d){ if(d.scrollHeight>d.clientHeight+300 && d.clientHeight>200) d.scrollTop=d.scrollHeight; }); }catch(e){} }
              // A real category tab is a clean name ("Menu", "Menú", "Speisekarte & Getränke",
              // "Food & drink", "By owner") - exclude photo captions ("Menu · Photo 1 of 12") via
              // the no-dot/no-digit test, and sort Menu tabs first so the Menu tab fills right away.
              function tabsNow(){ var out=[]; tabEls().forEach(function(e){ var t=tabName(e); if(t && t.length<32 && CATRE.test(t) && !/[·•\d]/.test(t) && out.indexOf(t)<0) out.push(t); }); out.sort(function(a,b){ return (MENURE.test(b)?1:0)-(MENURE.test(a)?1:0); }); return out; }
              function lines(){
                // The overview can already fill CAP before the Menu grid appears.
                var menu=[], rest=[];
                for(var k in acc){
                  var item=acc[k], category=item.c||'';
                  (MENURE.test(category) ? menu : rest).push(category+'\t'+item.u);
                }
                return menu.concat(rest).slice(0,CAP).join("\n");
              }
              function finish(){ try{ VelaBridge.onInfo(ID, JSON.stringify({tabs:cats.length, opened:opened?1:0, openedAt:openedAt, rescued:rescued, ticks:tries})); }catch(e){} try{ VelaBridge.onResult(ID, lines()); }catch(e){ try{ VelaBridge.onResult(ID,''); }catch(e2){} } }
              var histSent=0, menuUrlSent=0;
              function findMenuUrl(){
                if(menuUrlSent) return;
                try{
                  var a=document.querySelector('a[data-item-id="menu"][href^="http"]');
                  if(!a){
                    var ls=[].slice.call(document.querySelectorAll('a[href^="http"]'));
                    for(var i=0;i<ls.length;i++){
                      var lbl=((ls[i].getAttribute('aria-label')||'')+' '+(ls[i].textContent||'')).trim();
                      var href=ls[i].getAttribute('href')||'';
                      if((MENURE.test(lbl) || /^(open|view) menu\b/i.test(lbl)) && ls[i].getAttribute("data-item-id")!=="authority" && !/^https?:\/\/([^\/]*\.)?google\./i.test(href)){ a=ls[i]; break; }
                    }
                  }
                  if(a && a.href){ menuUrlSent=1; VelaBridge.onMenuUrl(ID, a.href); }
                }catch(e){}
              }
              // The overview's rating-distribution table (each row: "5 stars, 612 reviews") - the
              // same rows the reviews panel carves; grabbed once in passing, costs nothing extra.
              function hist(){ if(histSent) return; var rows=[].slice.call(document.querySelectorAll('tr[aria-label]')).filter(function(r){ return /^\s*\d\s+stars?,/i.test(r.getAttribute('aria-label')||''); }); if(rows.length<5) return; var c={}; rows.forEach(function(r){ var m=(r.getAttribute('aria-label')||'').match(/^\s*(\d)\s+stars?,\s*([\d,]+)/i); if(m) c[m[1]]=parseInt(m[2].replace(/,/g,''),10); }); if(c['5']!==undefined && c['1']!==undefined){ histSent=1; try{ VelaBridge.onHistogram(ID, JSON.stringify([c['5']||0,c['4']||0,c['3']||0,c['2']||0,c['1']||0])); }catch(e){} } }
              var sentSig='';
              // Stream growth (both new photos and newly categorized Menu photos): the sheet fills in
              // as tabs are visited instead of waiting ~20s for the full tab walk.
              function partial(){ var n=0, c=0; for(var k in acc){ n++; if(acc[k].c) c++; } var sig=n+':'+c; if(n>0 && sig!==sentSig){ sentSig=sig; try{ VelaBridge.onPartial(ID, lines()); }catch(e){} } }
              // One-shot probe (menu-date hunt, user 2026-07-11): does the place page's own
              // APP_INITIALIZATION_STATE carry per-photo relative dates ("3 months ago")? If a
              // clean url-near-date shape shows in the snippet, extraction replaces the dead
              // hspqX RPC as the date source at zero extra requests. Logcat: VelaPhotoWalk.
              // Mine the page's APP_INITIALIZATION_STATE for per-photo posted dates - the
              // photo entries carry the url at [6][0] (the dead RPC's shape) with a relative
              // "N ago" string or an absolute [Y,M,D] array nearby. One shot per page; zero
              // extra requests (menu-date hunt, user 2026-07-11).
              // Mine the page's APP_INITIALIZATION_STATE for photo urls with a nearby date -
              // relative "N ago" string or absolute [Y,M,D] array. The url match is LOOSE (any
              // array carrying a googleusercontent string directly or as a member's [0]): the
              // first cut required the dead RPC's [6][0] shape and found nothing (2026-07-11).
              // Review photos pairing with their review's date is CORRECT data. One shot/page.
              function aisDates(){
                if(window.__velaAisDates) return; window.__velaAisDates=1;
                try{
                  var out=[], urls=0, seen={};
                  function isArr(x){ return Object.prototype.toString.call(x)==='[object Array]'; }
                  function hunt(m,dd){
                    if(!m || dd>4) return null;
                    if(isArr(m)){
                      if(m.length>=3 && m.length<=4 && typeof m[0]==='number' && m[0]>2004 && m[0]<2100 &&
                         typeof m[1]==='number' && m[1]>=1 && m[1]<=12 && typeof m[2]==='number' && m[2]>=1 && m[2]<=31){
                        return m[0]+'-'+m[1]+'-'+m[2];
                      }
                      for(var i=0;i<m.length;i++){ var r=hunt(m[i],dd+1); if(r) return r; }
                    } else if(typeof m==='string' && / ago${'$'}/.test(m) && m.length<40){ return m; }
                    return null;
                  }
                  function urlIn(n){
                    for(var i=0;i<n.length;i++){
                      var v=n[i];
                      if(typeof v==='string' && v.indexOf('http')===0 && v.indexOf('googleusercontent.com')>=0) return v;
                      if(isArr(v) && typeof v[0]==='string' && v[0].indexOf('http')===0 && v[0].indexOf('googleusercontent.com')>=0) return v[0];
                    }
                    return null;
                  }
                  function walk(n,d){
                    if(!n || d>18 || out.length>=250) return;
                    if(isArr(n)){
                      var u=urlIn(n);
                      if(u){
                        var k=u.replace(/=[^=]*${'$'}/,'');
                        if(!seen[k]){ seen[k]=1; urls++; var dt=hunt(n,0); if(dt) out.push([u,dt]); }
                      }
                      for(var i=0;i<n.length;i++) walk(n[i],d+1);
                    }
                  }
                  // AIS's payloads are EMBEDDED JSON STRINGS (the ")]}'"-guarded blobs the
                  // transit fetcher reads) - the live tree has no photo urls (probed: 0).
                  // Parse every big string leaf that mentions photos and walk the PARSED tree.
                  var blobs=0, bigStr=0, withImg=0, withAgo=0;
                  function harvest(n,d){
                    if(!n || d>40) return;
                    if(isArr(n)){ for(var i=0;i<n.length;i++) harvest(n[i],d+1); }
                    else if(typeof n==='string' && n.length>2000){
                      bigStr++;
                      if(n.indexOf(' ago')>=0) withAgo++;
                      if(n.indexOf('googleusercontent')>=0 || n.indexOf('lh3.')>=0 || n.indexOf('https:')>=0){
                        withImg++;
                        var t=n; if(t.indexOf(")]}'")===0) t=t.substring(4);
                        var k=t.indexOf('['); if(k>=0 && k<8){
                          try{
                            var parsed=JSON.parse(t.substring(k)); blobs++; walk(parsed,0);
                            var place=parsed[6];
                            if(isArr(place) && typeof place[10]==='string' && (place[38] || place[75] || place[120])){
                              var menu=[];
                              [10,38,75,120,146].forEach(function(i){menu[i]=place[i];});
                              VelaBridge.onMenuDetails(ID,JSON.stringify(menu));
                            }
                          }catch(e3){}
                        }
                      }
                    }
                  }
                  harvest(window.APP_INITIALIZATION_STATE,0);
                  try{ VelaBridge.onInfo(ID, JSON.stringify({bigStr:bigStr, withImg:withImg, withAgo:withAgo, blobs:blobs, aisUrls:urls, aisDated:out.length, sample:((out[0]||[])[0]||'').slice(0,60)})); }catch(e2){}
                  if(out.length) VelaBridge.onDates(ID, JSON.stringify(out));
                }catch(e){}
              }
              function tick(){
                tries++;
                aisDates();
                hist();
                findMenuUrl();
                if(phase===0){
                  collect(''); clickPhotos(); scroll();
                  // Wait until the gallery's category tabs actually exist. The old 8-tick (4 s)
                  // cap counted from SCRIPT START - page load + finding the Photos button + the
                  // gallery render routinely ate it all on a cold WebView, so real menu tabs got
                  // skipped and the place walked tab-less (the inconsistent-Menu report, user
                  // 2026-07-11). Now: give the OPENED gallery 6 more ticks to grow tabs, and only
                  // hard-stop at 20 ticks when the gallery never opened at all.
                  cats=tabsNow();
                  if(cats.length>0 || (opened && tries>=openedAt+6) || tries>=20){ ci=0; sub=0; phase=1; }
                }
                else if(phase===1){
                  if(ci>=cats.length){ phase=2; sub=0; }
                  // Per tab: SNAPSHOT what's already on screen, click, then collect ONLY images that
                  // appear after the switch (and only once aria-selected confirms it) - the whole-document
                  // sweep was tagging page chrome + the previous grid's leftover tiles with the category
                  // (the "Menu tab full of non-menu pics" report, 2026-07-10). Menu tabs get a LONGER
                  // scroll dwell so a long menu is walked to the end, not sampled.
                  else { if(sub===0){ pre=snap(); clickTab(cats[ci]); } if(sub>=1 && tabSelected(cats[ci])) { collect(cats[ci], pre); scroll(); } sub++; var dwell=MENURE.test(cats[ci])?14:6; if(sub>=dwell){ ci++; sub=0; } }
                }
                else {
                  // Late-tab rescue: tabs that appeared AFTER phase 0 gave up would silently be
                  // swept uncategorized - jump back and walk them once.
                  if(sub===0 && cats.length===0 && !rescued){
                    var late=tabsNow();
                    if(late.length>0){ rescued=1; cats=late; ci=0; sub=0; phase=1; partial(); setTimeout(tick, 500); return; }
                  }
                  // The All sweep: click, give the grid one no-collect settle tick, then sweep uncategorized.
                  if(sub===0) clickTab('All');
                  scroll(); if(sub>=1) collect('');
                  sub++; if(sub>=5){ finish(); return; }
                }
                if(tries>84){ collect(''); finish(); return; }
                partial();
                // First batch: done as soon as the cap is reached (a place tap needs a handful, not
                // every tab), so the page stops making requests.
                if(EARLY){ var have=0; for(var k0 in acc) have++; if(have>=CAP){ finish(); return; } }
                setTimeout(tick, 500);
              }
              tick();
            })();
        """.trimIndent()
    }

    private companion object {
        // Must outlast the script's own hard stop (84 ticks x 500 ms = 42 s + page load <= 8 s): if the
        // Kotlin timeout fires first we return NULL and throw away everything the walk accumulated,
        // instead of the partial set the script's salvage path would deliver.
        const val TOTAL_TIMEOUT_MS = 55_000L
        const val SETTLE_MS = 1_200L
        const val MAX_LOAD_MS = 7_000L
        const val MAX_WARM_MS = 9_000L
        const val WARM_SETTLE_MS = 2_000L
        // Offscreen viewport so the virtualized category grids render a full batch (not ~1 tile).
        const val WV_WIDTH = 1200
        const val WV_HEIGHT = 3200
    }
}
