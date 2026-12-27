package app.vela.web

import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import app.vela.core.data.MenuPhotos
import app.vela.core.model.Place
import app.vela.core.model.PlaceMenu
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Reads the menu overlay from a Search panel after matching the requested feature ID or CID. */
@Singleton
class WebMenuFetcher @Inject constructor(
    @ApplicationContext context: Context,
) : HiddenWebView(context, "menu") {
    private class Target(val fid: String, val cid: String, val onPartial: ((PlaceMenu) -> Unit)?)
    private val page = Scraper<Target>(TOTAL_TIMEOUT_MS, MAX_LOAD_MS, SETTLE_MS) { id, target ->
        extractScript(id, target.fid, target.cid)
    }

    private val redirectClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    private val cache = object : LinkedHashMap<String, PlaceMenu>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PlaceMenu>) = size > 32
    }

    override fun bridge(): Any = MenuBridge()

    private inner class MenuBridge {
        @JavascriptInterface
        fun onResult(id: String, payload: String) = deliver(id, payload)

        @JavascriptInterface
        fun onPartial(id: String, payload: String) {
            val show = page[id]?.onPartial ?: return
            val menu = MenuPhotos.parseSearchMenuPayload(payload)
            if (!menu.isEmpty) show(menu)
        }

        @JavascriptInterface
        fun onInfo(id: String, json: String) {
            Log.i(TAG, "$id $json")
        }
    }

    suspend fun fetch(
        place: Place,
        onPartial: ((PlaceMenu) -> Unit)? = null,
    ): PlaceMenu {
        val fid = place.featureId ?: return PlaceMenu()
        synchronized(cache) { cache[fid] }?.let { return it }
        val cid = cidOf(fid) ?: return PlaceMenu()

        val query = MenuPhotos.buildSearchMenuQuery(place.name, place.address)
        if (query.isBlank()) return PlaceMenu()
        val url = "https://www.google.com/search?q=${URLEncoder.encode(query, "UTF-8")}&ludocid=$cid&hl=en"

        val raw = session { page.fetch(Target(fid, cid, onPartial)) { url } } ?: return PlaceMenu()
        val menu = MenuPhotos.parseSearchMenuPayload(raw)
        val resolved = menu.menuUrl?.let { resolveMenuRedirect(it) }
        val parsed = if (resolved != null && resolved != menu.menuUrl) menu.copy(menuUrl = resolved) else menu
        if (!parsed.isEmpty) synchronized(cache) { cache[fid] = parsed }
        return parsed
    }

    /** Resolves Google's `/goto?url=...` or `/url?...` menu redirect wrapper to the restaurant's
     *  clean menu URL without loading the target page. */
    private suspend fun resolveMenuRedirect(url: String): String? = withContext(Dispatchers.IO) {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return@withContext url
        if (!uri.isGoogleCom()) return@withContext url
        fun externalLink(value: String?) = MenuPhotos.validHttpUrl(value)?.takeUnless { Uri.parse(it).isGoogleCom() }
        val path = uri.path.orEmpty()
        if (path == "/url") {
            val direct = uri.getQueryParameter("q") ?: uri.getQueryParameter("url")
            externalLink(direct)?.let { return@withContext it }
        }
        if (path != "/goto" && path != "/url") return@withContext null
        runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", app.vela.core.config.CalibrationStore.latest.userAgent)
                .build()
            redirectClient.newCall(req).execute().use { externalLink(it.header("Location")) }
        }.getOrNull() ?: url
    }

    override fun allowNavigation(url: Uri) = url.isGoogleCom()

    override fun skipResource(request: WebResourceRequest): Boolean {
        val url = request.url ?: return false
        return WebDirectionsResourceFilter.shouldBlockMenu(url.host, url.path)
    }

    override fun configure(view: WebView) {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setCookie("https://www.google.com", "SOCS=CAESHAgBEhJnd3NfMjAyNDAxMDEtMF9SQzEaAmVuIAEaBgiA_LyaBg; path=/; domain=.google.com")
        cm.setCookie("https://www.google.com", "CONSENT=YES+; path=/; domain=.google.com")
        cm.setAcceptThirdPartyCookies(view, true)
        val density = view.resources.displayMetrics.density.coerceAtLeast(1f)
        val w = (WV_WIDTH_DP * density).toInt().coerceIn(1280, 4096)
        val h = (WV_HEIGHT_DP * density).toInt().coerceIn(1800, 4800)
        view.setViewport(w, h)
    }

    override fun onPageFinished(view: WebView, url: String?, requestId: String) = page.settled(requestId)

    internal fun extractScript(id: String, featureId: String, cid: String): String {
        val idj = jsStr(id)
        val fidj = jsStr(featureId.lowercase())
        val cidj = jsStr(cid)
        return """
            (function(){
              const ID = $idj, FID = $fidj, CID = $cidj;
              const buttons = 'button,[role="button"]';
              const highlightsTitle = /^menu highlights$/i, pagesTitle = /^view the menu$/i;
              const popular = /^popular$/i;
              let tries = 0, consentClicked = false, expanded = false, menuUrl = '';
              let verifiedAt = 0, clickedAt = 0, overlayAt = 0;

              function text(el) {
                return (el && el.textContent || '').replace(/\s+/g, ' ').trim();
              }
              function leaves(el) {
                const out = [];
                for (const child of el.querySelectorAll('*')) {
                  if (child.children.length) continue;
                  const label = text(child);
                  if (label) out.push(label);
                }
                return out.length ? out : [text(el)].filter(Boolean);
              }
              function image(img) {
                if (!img) return '';
                const sources = [img.getAttribute('data-src'), img.getAttribute('data-iurl'), img.currentSrc, img.src];
                return sources.map(s => (s || '').trim()).find(s => s.startsWith('https://') && s.includes('googleusercontent.com')) || '';
              }
              function click(button) {
                try { button.click(); } catch(e) {}
              }
              function button(root, label, skipLinks) {
                for (const el of root.querySelectorAll(buttons)) {
                  if ((!skipLinks || el.tagName !== 'A') && label.test(text(el))) return el;
                }
              }
              function verify(root) {
                const ids = root.querySelectorAll('[data-fid]');
                for (const el of ids) {
                  if ((el.getAttribute('data-fid') || '').toLowerCase() === FID) return 1;
                }
                const html = (root.innerHTML || '').toLowerCase();
                if (html.includes(FID) || html.includes(CID)) return 1;
                return ids.length ? -1 : 0;
              }
              function findLink(root) {
                for (const row of root.querySelectorAll('div,span,li')) {
                  const label = text(row);
                  if (label.length >= 90 || !/^menu\s*:/i.test(label)) continue;
                  const link = row.querySelector('a[href]'), href = link && link.href;
                  if (!href || !href.startsWith('http') || href.includes('/search?') || href.includes('support.google.com') || href.endsWith('#')) continue;
                  menuUrl = href;
                  try { VelaBridge.onPartial(ID, JSON.stringify({menuUrl})); } catch(e) {}
                  return;
                }
              }

              // Find the first container around a heading with the expected content.
              function container(heading, selector) {
                for (let el = heading.parentElement; el && el !== document.body; el = el.parentElement) {
                  if (el.querySelector(selector)) return el;
                }
              }
              function photos(root, selector, add) {
                if (!root) return;
                const seen = new Set();
                for (const el of root.querySelectorAll(selector)) {
                  const url = image(selector === 'img' ? el : el.querySelector('img'));
                  const key = url.split('=')[0];
                  if (!url || seen.has(key)) continue;
                  seen.add(key);
                  add(url, el);
                }
              }
              function overlay() {
                const highlights = [], menuPages = [], sections = [];
                let hi, pages, provider = '';
                for (const el of document.querySelectorAll('*')) {
                  if (el.children.length) continue;
                  const label = text(el);
                  if (!hi && highlightsTitle.test(label)) hi = container(el, buttons);
                  if (!pages && pagesTitle.test(label)) pages = container(el, 'img');
                  if (!provider && /^provided by\b/i.test(label)) provider = text(el.parentElement);
                  if (hi && pages && provider) break;
                }
                photos(hi, buttons, (img, card) => {
                  const parts = leaves(card);
                  const name = parts.filter(t => !popular.test(t)).join(' ');
                  highlights.push({name, popular: parts.some(t => popular.test(t)), img});
                });
                photos(pages, 'img', url => menuPages.push(url));

                const seen = new Set();
                for (const group of document.querySelectorAll('[role="group"]')) {
                  if ((hi && hi.contains(group)) || (pages && pages.contains(group))) continue;
                  const title = text(group.querySelector('[role="heading"],h1,h2,h3,h4'));
                  if (!title || title.length > 180 || highlightsTitle.test(title) || pagesTitle.test(title) || seen.has(title)) continue;
                  const items = [];
                  for (const item of group.querySelectorAll(buttons)) {
                    if (/^(go to |close|open menu photo|more|previous|next)/i.test(item.getAttribute('aria-label') || '')) continue;
                    const parts = leaves(item);
                    if (parts.length) items.push({leaves: parts, img: image(item.querySelector('img'))});
                  }
                  if (!items.length) continue;
                  seen.add(title);
                  sections.push({title, items});
                }
                return {menuUrl, provider: provider.length <= 80 ? provider : '', menuPages, highlights, sections};
              }

              function finish(reason, data = {menuUrl, provider:'', menuPages:[], highlights:[], sections:[]}) {
                const info = {reason, tries, menuClicked: +!!clickedAt, link: +!!data.menuUrl,
                              hi: data.highlights.length, pages: data.menuPages.length, secs: data.sections.length};
                try { VelaBridge.onInfo(ID, JSON.stringify(info)); } catch(e) {}
                try { VelaBridge.onResult(ID, JSON.stringify(data)); } catch(e) { VelaBridge.onResult(ID, '{}'); }
              }
              function tick() {
                tries++;
                const reject = !consentClicked && button(document, /^(reject all|alle ablehnen|refuser tout)$/i);
                if (reject) {
                  consentClicked = true;
                  click(reject);
                  return setTimeout(tick, 500);
                }
                if (clickedAt) {
                  const data = overlay();
                  const ready = data.highlights.length || data.menuPages.length || data.sections.length;
                  if (ready && !overlayAt) overlayAt = tries;
                  if ((overlayAt && tries >= overlayAt + 2) || tries >= clickedAt + 18) {
                    return finish(ready ? 'overlay-ok' : 'overlay-empty', data);
                  }
                } else {
                  const rhs = document.querySelector('#rhs');
                  const root = rhs && (rhs.querySelector('[data-fid]') || text(rhs).length > 200) ? rhs : document.body;
                  const match = text(root).length > 20 ? verify(root) : 0;
                  if (match < 0) {
                    menuUrl = '';
                    return finish('wrong-place');
                  }
                  if (match) {
                    if (!verifiedAt) verifiedAt = tries;
                    if (!menuUrl) findLink(root);
                    const menu = button(root, /^menu$/i, true);
                    if (menu) {
                      clickedAt = tries;
                      click(menu);
                    } else if (!expanded) {
                      const more = button(root, /^\+\d+$/);
                      if (more) {
                        expanded = true;
                        click(more);
                      }
                    } else if (tries >= verifiedAt + 6) return finish('no-menu-btn');
                  }
                  if (tries >= 20) return finish('kp-timeout');
                }
                setTimeout(tick, 300);
              }
              tick();
            })();
        """.trimIndent()
    }

    private fun jsStr(s: String): String =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\""

    private companion object {
        const val TAG = "VelaMenu"
        const val TOTAL_TIMEOUT_MS = 18_000L
        const val SETTLE_MS = 700L
        const val MAX_LOAD_MS = 5_000L
        const val WV_WIDTH_DP = 1280
        const val WV_HEIGHT_DP = 1800
    }
}
