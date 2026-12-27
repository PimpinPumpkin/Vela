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
 * The panel is found by its data attributes, not by Google's generated class names, which change: a day is an
 * element with `data-date` and `data-theater-name`, a film one with `data-movie-name` in it (id `data-sm`,
 * title `h3 span`), a time one with `data-sk` in that (`<filmId>,<epochSeconds>[,<extra>]`). A time's format
 * is the `div.lr_c_vn` heading of the nearest group around it, else its `data-st`; the time-zone note is
 * `div.lr_c_tz_msg`. A reply with days and no film read carries `shape`, the first day's tags and attribute
 * names (no text, no values), so the log line shows what changed. Null (or "") when the page carries no
 * panel, so the app shows no section.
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
    var all = function(el, q){ return Array.prototype.slice.call(el.querySelectorAll(q)); };
    // Only the outermost matches: a day or a film repeats its attribute on parts of itself.
    var outer = function(el, q){ return all(el, q).filter(function(x){ var p = x.parentElement; return !(p && p !== el && p.closest(q) && el.contains(p.closest(q))); }); };
    var text = function(x){ return x && x.textContent ? x.textContent.replace(/\s+/g, " ").trim() : ""; };
    var tz = doc.querySelector("div.lr_c_tz_msg");
    if (tz && tz.textContent) res.tz = tz.textContent.trim().slice(0, 80);
    var dayEls = outer(doc, "[data-date][data-theater-name]");
    // Element counts for the log line.
    var n = function(q){ return doc.querySelectorAll(q).length; };
    res.found = {days: n("[data-date]"), movies: n("[data-movie-name]"), sk: n("[data-sk]")};
    var read = 0;
    for (var di = 0; di < dayEls.length && di < 8; di++){
      var day = dayEls[di];
      var d = {date: day.getAttribute("data-date") || "", theater: day.getAttribute("data-theater-name") || "", films:[]};
      var films = outer(day, "[data-movie-name]");
      for (var fi = 0; fi < films.length; fi++){
        var f = films[fi];
        var link = f.querySelector("a[href]");
        var name = f.getAttribute("data-movie-name") || "";
        var film = {name: name, title: text(f.querySelector("h3 span")) || name, id: f.getAttribute("data-sm") || name, link: link ? link.getAttribute("href") || "" : "", formats:[]};
        var byLabel = {}, seen = {};
        var btns = all(f, "[data-sk]");
        for (var bi = 0; bi < btns.length; bi++){
          var b = btns[bi];
          var sk = (b.getAttribute("data-sk") || "").split(",");
          var ep = parseInt(sk[1] || "", 10);
          if (!sk[0] || isNaN(ep)) continue;
          var label = "";
          for (var up = b.parentElement; up && up !== f && !label; up = up.parentElement) label = text(up.querySelector("div.lr_c_vn"));
          if (!label) label = b.getAttribute("data-st") || "";
          if (seen[label + "|" + ep]) continue;
          seen[label + "|" + ep] = true;
          if (!byLabel["_" + label]) { byLabel["_" + label] = {label: label, times:[]}; film.formats.push(byLabel["_" + label]); }
          byLabel["_" + label].times.push({epoch: ep, label: text(b).slice(0, 24)});
        }
        if (film.formats.length) { d.films.push(film); read++; }
      }
      if (!res.theater && d.theater && d.films.length) res.theater = d.theater;
      res.days.push(d);
    }
    if (res.theater) res.days = res.days.filter(function(dd){ return !dd.theater || dd.theater === res.theater; });
    var first = doc.querySelector("[data-date]");
    if (first && !read) {
      // Tag, classes and attribute names only, never text or values; alike siblings once.
      var shape = function(el, depth){
        var attrs = Array.prototype.map.call(el.attributes, function(a){ return a.name; }).filter(function(a){ return a !== "class" && a !== "style" && a !== "id"; });
        var cls = (el.getAttribute("class") || "").trim().split(/\s+/).filter(Boolean).slice(0, 3);
        var own = el.tagName.toLowerCase() + cls.map(function(c){ return "." + c; }).join("") + (attrs.length ? "[" + attrs.slice(0, 6).join(" ") + "]" : "");
        var kids = [];
        if (depth < 7) for (var i = 0; i < el.children.length && kids.length < 6; i++){ var k = shape(el.children[i], depth + 1); if (kids.indexOf(k) < 0) kids.push(k); }
        return own + (kids.length ? "{" + kids.join(",") + "}" : "");
      };
      res.shape = shape(first, 0).slice(0, 900);
    }
    return res;
  }
"""

    /** The script with [URL_TOKEN] / [ID_TOKEN] still in place (kept for tests). The reply carries
     *  `diag`: what the page looked like (markers only). One request: a page that needs its script is left to the
     *  live page, asked for once by the caller. */
    const val SCRIPT = """
(function(){
  function out(id, obj){ try{ VelaBridge.onResult(id, JSON.stringify(obj).slice(0, 1500000)); }catch(e){ try{ VelaBridge.onResult(id, ""); }catch(_){} } }
  $WALK
  function mark(tt){
    return {bytes: tt.length, wid: tt.indexOf("WIDPrb") >= 0, enablejs: tt.indexOf("enablejs") >= 0, refresh: tt.indexOf("http-equiv=\"refresh\"") >= 0, sorry: tt.indexOf("/sorry/") >= 0 || tt.indexOf("unusual traffic") >= 0};
  }
  var id = "__SHOWTIMES_ID__";
  var diag = {first:null};
  try {
    var u = "__SHOWTIMES_URL__";
    fetch(u, {credentials:"include", headers:{"accept-language":"en-US,en;q=0.9"}})
      .then(function(r){ return r.text().then(function(t){ diag.first = mark(t); diag.first.status = r.status; try { diag.first.path = new URL(r.url).pathname; } catch(e){} return t; }); })
      .then(function(t){
        var doc = null;
        try { doc = new DOMParser().parseFromString(t, "text/html"); } catch(e){ out(id, null); return; }
        var days = doc.querySelectorAll("[data-date][data-theater-name]").length;
        var res = walk(doc, !days, t.length);
        res.diag = diag;
        out(id, res);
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
    var has = document.querySelectorAll("[data-date][data-theater-name]").length;
    // Google's refusal page ends the wait at once: nothing is done with it.
    if (has || document.getElementById("captcha-form") || Date.now() - t0 > 8000){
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
