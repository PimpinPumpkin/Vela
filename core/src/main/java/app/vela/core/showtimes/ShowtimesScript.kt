package app.vela.core.showtimes

/**
 * The script a hidden page runs to read the showtimes panel of a Google Search page. It asks for the
 * Search URL from google.com itself, walks the panel and returns compact JSON, not the page's 500 KB:
 *
 * `{"theater":<data-theater-name>, "tz":<tz note text>, "days":[
 *   {"date":<data-date>, "theater":<data-theater-name>, "films":[
 *     {"name":<data-movie-name>, "title":<h3 text>, "id":<data-sm>, "link":<film href>,
 *      "formats":[{"label":<div.lr_c_vn> text, "times":[{"epoch":<data-sk seconds>,
 *      "label":<button text>}]}]}]}`.
 *
 * Selectors (desktop page, all 7 days in it): day
 * `div.WIDPrb[data-date][data-theater-name]`, film `div.lr_c_fcb[data-movie-name][data-sm]`
 * with title `h3.bNg8Rb span` and film link `a.vk_bk.lr-s-din`, one format group
 * `div.lr_c_fcc` per label `div.lr_c_vn`, one button `div.wcluHf[data-sk][data-st]` per time
 * (`data-sk` is `<filmId>,<epochSeconds>[,<extra>]`), time-zone note `div.lr_c_tz_msg`.
 * Null (or "") when the page carries no panel, so the app shows no section.
 */
object ShowtimesScript {
    /** Placeholders the app fills with its already-quoted JS strings before evaluating. */
    const val URL_TOKEN = "__SHOWTIMES_URL__"
    const val ID_TOKEN = "__SHOWTIMES_ID__"

    /** The panel walk, shared by the fetch script and the live-page script: reads a parsed
     *  document (or the live `document`) into the compact result object. */
    const val WALK = """
  function walk(doc, shell, bytes){
    var res = {theater:null, tz:null, days:[], shell:!!shell, bytes:bytes};
    var tz = doc.querySelector("div.lr_c_tz_msg");
    if (tz && tz.textContent) res.tz = tz.textContent.trim().slice(0, 80);
    var dayEls = doc.querySelectorAll("div.WIDPrb[data-date]");
    // Element counts for the log line: days with no film read say which selector stopped matching.
    var n = function(q){ return doc.querySelectorAll(q).length; };
    res.found = {days: dayEls.length, movies: n("[data-movie-name]"), groups: n("div.lr_c_fcc"), buttons: n("div.wcluHf"), sk: n("[data-sk]")};
    for (var di = 0; di < dayEls.length && di < 8; di++){
      var day = dayEls[di];
      var d = {date: day.getAttribute("data-date") || "", theater: day.getAttribute("data-theater-name") || "", films:[]};
      var films = day.querySelectorAll("div.lr_c_fcb[data-movie-name]");
      for (var fi = 0; fi < films.length; fi++){
        var f = films[fi];
        var h = f.querySelector("h3.bNg8Rb span");
        var link = f.querySelector("a.vk_bk.lr-s-din");
        var film = {name: f.getAttribute("data-movie-name") || "", title: h && h.textContent ? h.textContent.trim() : "", id: f.getAttribute("data-sm") || "", link: link ? link.getAttribute("href") || "" : "", formats:[]};
        if (!film.title) film.title = film.name;
        var groups = f.querySelectorAll("div.lr_c_fcc");
        for (var gi = 0; gi < groups.length; gi++){
          var g = groups[gi];
          var lab = g.querySelector("div.lr_c_vn");
          var fmt = {label: lab && lab.textContent ? lab.textContent.trim() : "", times:[]};
          var btns = g.querySelectorAll("div.wcluHf[data-sk]");
          for (var bi = 0; bi < btns.length; bi++){
            var b = btns[bi];
            var sk = (b.getAttribute("data-sk") || "").split(",");
            var ep = parseInt(sk[1] || "", 10);
            if (!sk[0] || isNaN(ep)) continue;
            var tl = b.textContent || "";
            fmt.times.push({epoch: ep, label: tl.replace(/\s+/g, " ").trim().slice(0, 24)});
          }
          if (fmt.times.length) film.formats.push(fmt);
        }
        if (film.formats.length) d.films.push(film);
      }
      if (!res.theater && d.theater && d.films.length) res.theater = d.theater;
      res.days.push(d);
    }
    if (res.theater) res.days = res.days.filter(function(dd){ return !dd.theater || dd.theater === res.theater; });
    return res;
  }
"""

    /** The script with [URL_TOKEN] / [ID_TOKEN] still in place (kept for tests). The reply carries
     *  `diag`: what the first page and the `&sei=` follow-up looked like (markers only). */
    const val SCRIPT = """
(function(){
  function out(id, obj){ try{ VelaBridge.onResult(id, JSON.stringify(obj).slice(0, 1500000)); }catch(e){ try{ VelaBridge.onResult(id, ""); }catch(_){} } }
  $WALK
  function mark(tt){
    return {bytes: tt.length, wid: tt.indexOf("WIDPrb") >= 0, enablejs: tt.indexOf("enablejs") >= 0, refresh: tt.indexOf("http-equiv=\"refresh\"") >= 0, sorry: tt.indexOf("/sorry/") >= 0 || tt.indexOf("unusual traffic") >= 0};
  }
  var id = "__SHOWTIMES_ID__";
  var diag = {first:null, second:null};
  try {
    var u = "__SHOWTIMES_URL__";
    fetch(u, {credentials:"include", headers:{"accept-language":"en-US,en;q=0.9"}})
      .then(function(r){ return r.text().then(function(t){ diag.first = mark(t); diag.first.status = r.status; return t; }); })
      .then(function(t){
        function handle(tt, shell){
        var doc = null;
        try { doc = new DOMParser().parseFromString(tt, "text/html"); } catch(e){ out(id, null); return; }
        var res = walk(doc, shell, tt.length);
        res.diag = diag;
        out(id, res);
        }
        (function(){
        var doc0 = null;
        try { doc0 = new DOMParser().parseFromString(t, "text/html"); } catch(e){ handle(t, true); return; }
        if (doc0.querySelectorAll("div.WIDPrb[data-date]").length){ handle(t, false); return; }
        var m = t.match(/enablejs\?sei=([A-Za-z0-9_-]+)/);
        if (!m){ handle(t, true); return; }
        fetch(u + "&sei=" + encodeURIComponent(m[1]), {credentials:"include", headers:{"accept-language":"en-US,en;q=0.9"}})
          .then(function(r){ return r.text().then(function(t2){ diag.second = mark(t2); diag.second.status = r.status; diag.second.seiLen = m[1].length; return t2; }); })
          .then(function(t2){
            var d2 = null;
            try { d2 = new DOMParser().parseFromString(t2, "text/html"); } catch(e){ handle(t, true); return; }
            handle(d2.querySelectorAll("div.WIDPrb[data-date]").length ? t2 : t, true);
          })
          .catch(function(){ handle(t, true); });
        })();
      })
      .catch(function(){ out(id, null); });
  } catch(e){ out(id, null); }
})();
"""

    /** Live-page script: the hidden WebView navigated to the Search URL itself (the page's own
     *  script ran), so wait for the panel in the real DOM (up to 8 s) and walk it. */
    const val LIVE_SCRIPT = """
(function(){
  function out(id, obj){ try{ VelaBridge.onResult(id, JSON.stringify(obj).slice(0, 1500000)); }catch(e){ try{ VelaBridge.onResult(id, ""); }catch(_){} } }
  $WALK
  var id = "__SHOWTIMES_ID__";
  var t0 = Date.now(), n = 0;
  function tick(){
    n++;
    var has = document.querySelectorAll("div.WIDPrb[data-date]").length;
    if (has || Date.now() - t0 > 8000){
      var res = walk(document, false, 0);
      var html = document.documentElement ? document.documentElement.outerHTML : "";
      res.bytes = html.length;
      res.diag = {live: {polls: n, ms: Date.now() - t0, wid: has, bytes: html.length, enablejs: html.indexOf("enablejs") >= 0, sorry: html.indexOf("/sorry/") >= 0 || html.indexOf("unusual traffic") >= 0, path: location.pathname}};
      out(id, res);
      return;
    }
    setTimeout(tick, 400);
  }
  tick();
})();
"""

    /** [LIVE_SCRIPT] with the request id filled in (already-quoted JS string). */
    fun renderLive(idQuoted: String): String = LIVE_SCRIPT.replace("\"$ID_TOKEN\"", idQuoted)

    /** Fill the placeholders with the app's already-quoted JS strings (see `jsStr`). */
    fun render(urlQuoted: String, idQuoted: String): String =
        SCRIPT.replace("\"$URL_TOKEN\"", urlQuoted).replace("\"$ID_TOKEN\"", idQuoted)
}
