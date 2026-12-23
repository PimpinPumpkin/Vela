package app.vela.ui.place

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import app.vela.core.placedata.BingTranslator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** The pure rules of page translation: which texts are sent, how they are grouped, and when a page reads as foreign. */
internal object PageTranslatePolicy {
    const val MAX_STRINGS_PER_REQUEST = 300
    /** Lines (blocks) one page view may send in all: a long article is a few hundred, a runaway feed stops here. */
    const val MAX_TRANSLATOR_CALLS_PER_PAGE_VIEW = 2500
    /** The longest line (one block of text with its inline tags) that is sent; a longer block is cut into units by the page script first. */
    const val MAX_LINE_CHARS = 3500

    private val URLISH = Regex("""^(https?://|www\.)\S+$|^\S+@\S+\.\S+$""", RegexOption.IGNORE_CASE)
    private val TAGS = Regex("""</?a\d+>""")

    /** [line] without the `<aN>` markers the page script puts around the inline parts of a block, runs of spaces folded. */
    fun plain(line: String): String = line.replace(TAGS, " ").replace(Regex("""\s+"""), " ").trim()

    /**
     * True when [raw] is prose worth translating. Numbers, prices, phone numbers, times, links and e-mail addresses stay
     * as they are, and so does a short run of capitalized words ("Chez Paul", "Restaurant Le Jardin"): that is a name.
     * Inline markers do not count as text.
     */
    fun translatable(raw: String): Boolean {
        val s = plain(raw)
        if (s.length < 2 || raw.length > MAX_LINE_CHARS) return false
        val letters = s.count { it.isLetter() }
        if (letters < 2) return false
        if (URLISH.matches(s)) return false
        // Mostly digits and punctuation: a phone number, a price, a time, a date in digits.
        if (letters * 2 < s.count { !it.isWhitespace() }) return false
        if (looksLikeName(s)) return false
        return true
    }

    private fun looksLikeName(s: String): Boolean {
        val words = s.split(Regex("""\s+"""))
        if (words.size !in 2..4) return false
        return words.all { w -> w.firstOrNull()?.let { it.isUpperCase() || it.isDigit() } == true && w.none { it in ".,:;!?" } }
    }

    /** Distinct translatable strings of [all], in first-seen order, at most [MAX_STRINGS_PER_REQUEST]. For an English
     *  reader, text that already reads as English stays. */
    fun select(all: List<String>, to: String = "en"): List<String> =
        all.map { it.trim() }.filter { translatable(it) && !(to == "en" && BingTranslator.looksEnglish(plain(it))) }.distinct().take(MAX_STRINGS_PER_REQUEST)

    private val FOREIGN_WORDS = setOf(
        // French
        "le", "la", "les", "des", "du", "une", "est", "pour", "nous", "vous", "avec", "dans", "sur", "votre", "notre", "merci",
        "veuillez", "ou", "par", "pas", "que", "qui", "demande", "contacter", "réservation",
        // German
        "der", "die", "das", "und", "ist", "nicht", "mit", "für", "ein", "eine", "bitte", "sie", "wir", "zimmer", "buchen",
        // Spanish, Portuguese, Italian
        "el", "los", "las", "y", "para", "por", "con", "una", "uno", "gracias", "reserva", "il", "che", "per", "non", "di", "della", "grazie",
        "não", "uma", "você", "obrigado",
        // Dutch
        "het", "een", "van", "en", "niet", "voor", "bedankt",
    )
    private val ENGLISH_WORDS = setOf(
        "the", "and", "is", "to", "of", "in", "for", "with", "your", "you", "this", "that", "are", "be", "on", "at", "or", "we", "our",
        "sign", "reserve", "table", "party", "contact", "info", "guest", "note", "please", "book", "order",
    )

    /**
     * The runs of letters in [s], in order, in one pass. Not `Regex.findAll`: it starts a new matcher for every match, and Android's
     * matcher copies the whole text each time. The 23,000 words of a menu with 903 items made that 13 GB of copies on the main thread.
     */
    fun letterRuns(s: String): List<String> {
        val out = ArrayList<String>()
        var start = -1
        for (i in 0..s.length) {
            val letter = i < s.length && s[i].isLetter()
            if (letter && start < 0) start = i
            if (!letter && start >= 0) { out.add(s.substring(start, i)); start = -1 }
        }
        return out
    }

    /**
     * Whether the page reads as another language than [to]. Its language attribute decides first: a
     * different one offers translation, the same one does not (unless the text is overwhelmingly in
     * a non-Latin script while [to] is written in Latin letters, a page that kept the default). With
     * no attribute, a guess over [sample] (the page's largest text blocks, not its menus) decides:
     * the script, or for an English reader more foreign than English function words. Wrong in the
     * cheap direction: an offer nobody needs.
     */
    fun looksForeign(sample: String, lang: String, to: String = "en"): Boolean {
        val l = lang.trim().lowercase()
        val declaredSame = l.startsWith(to) && (l.length == to.length || l[to.length] == '-' || l[to.length] == '_')
        if (l.length >= 2 && !declaredSame && l[1] != '-') return true
        val letters = sample.filter { it.isLetter() }
        if (letters.length < 12) return false
        val nonLatin = letters.count { it.code > 0x24F && !(it.code in 0x1E00..0x1EFF) } * 100 >= letters.length * 20
        if (to in NON_LATIN) return !declaredSame && !nonLatin
        if (nonLatin) return true
        if (declaredSame || to != "en") return false
        val words = letterRuns(sample.lowercase())
        val foreign = words.count { it in FOREIGN_WORDS }
        val english = words.count { it in ENGLISH_WORDS }
        return foreign >= 3 && foreign * 2 >= english
    }

    /** App languages not written in Latin letters. */
    private val NON_LATIN = setOf("ar", "be", "bg", "el", "fa", "he", "iw", "hi", "ja", "ko", "mk", "ru", "sr", "th", "uk", "ur", "zh", "ka", "hy", "bn", "ta")
}

/**
 * Translates the page of a [WebView] in place, into the app's language [to], with the engines of [PageEngine] (Bing, then
 * Google's public translator). A script groups the visible text by BLOCK (a paragraph, a list item, a cell): a block with inline parts
 * (links, emphasis) is one line with each text part wrapped in an `<aN>` marker, so the engines translate the sentence whole and
 * the script puts every translated part back into its own node. Lines go here through [VelaPageTr] (text only: no field contents,
 * no URLs, no cookies), the lines on screen first, translated in batches a few requests at a time; the answers are swapped in as
 * they arrive. Later changes of the page (single-page apps) are watched and translated too. Show original puts every text back.
 * Frames of other origins inside the page are not reachable and stay as they are.
 */
internal class PageTranslator(
    private val web: WebView,
    private val scope: CoroutineScope,
    private val to: String,
    private val newEngine: (log: (String) -> Unit) -> PageEngine,
    private val log: (String) -> Unit = { Log.i(TAG, it) },
    private val onState: (State) -> Unit,
) {
    /** The page script; text written right to left keeps its direction when the reader's language is too. */
    private val install = INSTALL.replace("KEEP_DIR", if (to in setOf("ar", "he", "iw", "fa", "ur")) "1" else "0")

    enum class State { Idle, Offer, Working, Translated, Failed }

    private val main = Handler(Looper.getMainLooper())
    private var lines = 0
    private var changed = 0
    private var running = 0
    private var attached = true
    private var engine: PageEngine? = null
    /** Per page: source line to its translation (null = the engines returned it unchanged). Failed lines are not kept, so Translate again retries them. */
    private val pageCache = HashMap<String, String?>()
    private var tapAt = 0L
    private var firstPartLogged = false
    /** Set once the reader asked for translation: later pages of this screen are translated without asking again. */
    var sticky = false
        private set

    fun attach() { web.addJavascriptInterface(Bridge(), BRIDGE) }

    fun detach() {
        attached = false
        runCatching { web.removeJavascriptInterface(BRIDGE) }
    }

    /** Called when a page has finished loading: installs the script, then offers (or continues) translation. */
    fun onPageLoaded(offerChecks: Int = 3) {
        if (!attached) return
        engine = null
        pageCache.clear()
        lines = 0
        eval(install) { }
        if (sticky) { start(); return }
        checkOffer(offerChecks)
    }

    private fun checkOffer(left: Int) {
        if (left <= 0 || !attached) return
        eval("window.__velaTr?__velaTr.sample():''") { raw ->
            val json = runCatching { JSONObject(decode(raw)) }.getOrNull()
            val foreign = json != null && PageTranslatePolicy.looksForeign(json.optString("text"), json.optString("lang"), to)
            if (foreign && !sticky) onState(State.Offer)
            else if (left > 1) main.postDelayed({ checkOffer(left - 1) }, 1800L)
        }
    }

    fun start() {
        if (!attached) return
        sticky = true
        changed = 0
        firstPartLogged = false
        tapAt = System.nanoTime() / 1_000_000L
        if (engine == null) engine = newEngine(log)
        onState(State.Working)
        eval(install) { eval("__velaTr.start()") { } }
    }

    fun showOriginal() {
        sticky = false
        eval("window.__velaTr&&__velaTr.stop()") { }
        onState(State.Idle)
    }

    private fun eval(js: String, cb: (String?) -> Unit) {
        main.post { if (attached) runCatching { web.evaluateJavascript(js) { cb(it) } } }
    }

    private fun decode(raw: String?): String {
        if (raw == null || raw == "null") return ""
        return runCatching { org.json.JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
    }

    private inner class Bridge {
        /** The only method the page can call: [json] is an array of lines; the answers come back through the script's own functions. */
        @JavascriptInterface
        fun translate(req: Int, json: String) {
            val all = runCatching { JSONArray(json) }.getOrNull()?.let { a -> List(a.length()) { a.optString(it) } } ?: return
            scope.launch { handle(req, all) }
        }
    }

    private fun sinceTap() = System.nanoTime() / 1_000_000L - tapAt

    private suspend fun handle(req: Int, all: List<String>) {
        if (!attached) return
        running++
        val wanted = PageTranslatePolicy.select(all, to)
        val untouched = all.map { it.trim() }.filter { it !in wanted }.distinct()
        if (untouched.isNotEmpty()) sendPart(req, untouched.associateWith { null })
        val known = wanted.filter { pageCache.containsKey(it) }
        if (known.isNotEmpty()) sendPart(req, known.associateWith { pageCache[it] })
        val room = (PageTranslatePolicy.MAX_TRANSLATOR_CALLS_PER_PAGE_VIEW - lines).coerceAtLeast(0)
        val todo = wanted.filter { !pageCache.containsKey(it) }.take(room)
        val skipped = wanted.filter { !pageCache.containsKey(it) }.drop(room)
        lines += todo.size
        log("lines req=$req sent=${all.size} wanted=${wanted.size} cached=${known.size} todo=${todo.size} overBudget=${skipped.size} engine=${engine?.engineName}")
        if (skipped.isNotEmpty()) sendPart(req, skipped.associateWith { null })
        val eng = engine
        if (todo.isNotEmpty() && eng != null) {
            val failed = eng.run(todo) { part ->
                pageCache.putAll(part)
                changed += part.values.count { it != null }
                if (!firstPartLogged) { firstPartLogged = true; log("first answer ms=${sinceTap()}") }
                sendPart(req, part)
            }
            // "" = no engine could do it: the page keeps the original and asks again only after Show original and Translate.
            if (failed.isNotEmpty()) sendPart(req, failed.associateWith { "" })
        }
        running--
        if (running == 0 && attached) {
            eval("__velaTr.end($req)") { }
            // Counted in the page, not here: a second Translate after Show original asks for nothing (the page re-applies its cache)
            // and must still read as translated.
            eval("window.__velaTr?__velaTr.count():0") { n ->
                val applied = n?.toIntOrNull() ?: 0
                log("done ms=${sinceTap()} lines=$lines changed=$changed applied=$applied engine=${engine?.engineName}")
                onState(if (changed > 0 || applied > 0) State.Translated else State.Failed)
            }
            eval("window.__velaTr?__velaTr.stats():''") { log("page ${decode(it)}") }
        }
    }

    private fun sendPart(req: Int, part: Map<String, String?>) {
        val o = JSONObject()
        part.forEach { (k, v) -> o.put(k, v ?: JSONObject.NULL) }
        val text = o.toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        eval("window.__velaTr&&__velaTr.part($req,$text)") { }
    }

    companion object {
        const val BRIDGE = "VelaPageTr"
        const val TAG = "VelaPageTr"

        /**
         * Idempotent: a page that already has the script keeps it. Written in plain ES5 plus one Unicode regex.
         * A unit is one line: the text of one block (nearest non-inline ancestor of its text nodes), cut at about 900 characters. With
         * several text nodes every node is wrapped as `<aN>text</aN>`; the answer's markers put each part back into its node, and a
         * damaged answer falls back to plain text in the first direct node with the other nodes emptied.
         */
        val INSTALL = """
(function(){
if(window.__velaTr){return;}
var NO={SCRIPT:1,STYLE:1,NOSCRIPT:1,TEXTAREA:1,CODE:1,PRE:1,SVG:1,IFRAME:1,TEMPLATE:1,OBJECT:1,KBD:1,SAMP:1};
var CHROME='nav,header,footer,aside,[role=navigation],[role=banner],[role=contentinfo],[role=dialog],[aria-modal=true]';
var S={on:false,units:[],seen:new WeakSet(),seenA:new WeakSet(),seenR:new WeakSet(),by:new WeakMap(),cache:{},seq:0,obs:null,timer:0,asked:{},dirs:[],scanMs:0,nodes:0,fb:0,fbDup:0,fbShort:0,fbLong:0,tagged:0};
function bad(e){for(;e;e=e.parentElement){if(NO[e.tagName])return true;if(e.isContentEditable)return true;
 if(e.getAttribute&&e.getAttribute('translate')==='no')return true;if(e.classList&&e.classList.contains('notranslate'))return true;}return false;}
function hasLetter(v){try{return /\p{L}/u.test(v);}catch(x){return /[A-Za-z\u00C0-\uFFFF]/.test(v);}}
function inl(e,memo){var d=memo.get(e);if(d===undefined){var s=getComputedStyle(e).display;d=(s==='inline'||s==='contents');memo.set(e,d);}return d;}
function blockOf(n,memo){var e=n.parentElement;while(e&&e!==document.body&&inl(e,memo))e=e.parentElement;return e||n.getRootNode().host||document.body;}
function shadows(){var out=[],all=document.querySelectorAll('*'),i,j;for(i=0;i<all.length;i++){if(all[i].shadowRoot)out.push(all[i].shadowRoot);}
 for(j=0;j<out.length;j++){var inner=out[j].querySelectorAll('*');for(i=0;i<inner.length;i++){if(inner[i].shadowRoot)out.push(inner[i].shadowRoot);}}return out;}
function sp(pv,cv,pr,cr){if(!pv||!cv||/\s$/.test(pv)||/^\s/.test(cv))return '';
 if(!/[\p{L}\p{N}.,;:!?)\]"'\u201D\u00BB%]$/u.test(pv)||(!/^[\p{L}\p{N}(\u201C\u2018]/u.test(cv)&&!(cv.charAt(0)==='"'&&cv.indexOf('"',1)>0)))return '';
 return (/[A-Za-z\u00C0-\u024F]$/.test(pr.core)&&/^[A-Za-z\u00C0-\u024F]/.test(cr.core))?'':' ';}
function inView(el){var r=el.getBoundingClientRect();return r.bottom>0&&r.top<(window.innerHeight||800)&&r.right>0&&r.left<(window.innerWidth||600);}
function rec(n,a,v){var lead=a?'':v.match(/^\s*/)[0],tail=a?'':v.match(/\s*$/)[0];
 return {n:n,a:a,o:v,lead:lead,tail:tail,core:v.trim().replace(/\s+/g,' '),t:null,dead:false};}
function build(el,nodes,vis){
 var u={el:el,nodes:nodes,k:'',tag:nodes.length>1,vis:vis,d:0,on:false};
 if(!u.tag){u.k=nodes[0].core;}else{var p=[];for(var i=0;i<nodes.length;i++)p.push('<a'+i+'>'+nodes[i].core+'</a'+i+'>');u.k=p.join(' ');}
 return u;}
function cut(el,nodes,vis,out){var cur=[],len=0;
 for(var i=0;i<nodes.length;i++){if(cur.length&&len+nodes[i].core.length>900){out.push(build(el,cur,vis));cur=[];len=0;}
  cur.push(nodes[i]);len+=nodes[i].core.length+8;}
 if(cur.length)out.push(build(el,cur,vis));}
function scan(){
 var base=document.body||document.documentElement;if(!base)return;
 var roots=[base].concat(shadows()),groups=new Map(),order=[],memo=new Map(),cnt=0,n;
 for(var q=0;q<roots.length&&cnt<3000;q++){
  if(q>0&&S.obs&&!S.seenR.has(roots[q])){S.seenR.add(roots[q]);S.obs.observe(roots[q],{childList:true,subtree:true,characterData:true});}
  var w=document.createTreeWalker(roots[q],NodeFilter.SHOW_TEXT,null);
  while((n=w.nextNode())){
   if(S.seen.has(n))continue;var v=n.nodeValue;if(!v||!hasLetter(v))continue;
   var e=n.parentElement;if(!e||bad(e)||!e.getClientRects().length)continue;
   S.seen.add(n);var b=blockOf(n,memo);var g=groups.get(b);if(!g){g=[];groups.set(b,g);order.push(b);}
   var r=rec(n,null,v);S.by.set(n,r);g.push(r);if(++cnt>=3000)break;}}
 for(var i=0;i<order.length;i++){var el=order[i];cut(el,groups.get(el),inView(el),S.units);}
 var els=document.querySelectorAll('input[placeholder],textarea[placeholder],input[type=button],input[type=submit]');
 for(var j=0;j<els.length;j++){var el2=els[j];if(bad(el2.parentElement)||el2.type==='password')continue;
  var a=el2.hasAttribute('placeholder')?'placeholder':'value';
  if(S.seenA.has(el2)&&el2.__velaK===a)continue;
  var val=el2.getAttribute(a);if(!val||!hasLetter(val))continue;
  S.seenA.add(el2);el2.__velaK=a;S.units.push(build(el2,[rec(el2,a,val)],inView(el2)));}
 S.nodes+=cnt;}
function read(r){return r.a?r.n.getAttribute(r.a):r.n.nodeValue;}
function write(r,v){if(r.a)r.n.setAttribute(r.a,v);else r.n.nodeValue=v;}
function unent(s){return s.replace(/&lt;/g,'<').replace(/&gt;/g,'>').replace(/&quot;/g,'"').replace(/&#39;/g,"'").replace(/&amp;/g,'&');}
function parse(tr,k){
 var t=tr.replace(/<\s*\/\s*a\s*(\d+)\s*>/gi,'</a$1>').replace(/<\s*a\s*(\d+)\s*>/gi,'<a$1>');
 var re=/<a(\d+)>([\s\S]*?)<\/a\1>/g,m,vals=[],c=0,last=0,prev=-1,lead='',first=-1,i;
 function nt(x){return x.replace(/<\/?a\d+>/g,' ').replace(/\s+/g,' ').trim();}
 function gap(x){x=nt(x);if(!x)return;if(prev>=0)vals[prev]+=' '+x;else lead=x;}
 while((m=re.exec(t))){i=parseInt(m[1],10);if(i>=k||vals[i]!==undefined){S.fbDup++;return null;}
  gap(t.slice(last,m.index));vals[i]=nt(m[2]);c++;prev=i;last=re.lastIndex;if(first<0)first=i;}
 gap(t.slice(last));
 if(c===0){S.fbShort++;return null;}
 if(lead)vals[first]=lead+' '+vals[first];
 // Missing markers: the engine merged the part into a neighbor (its words are in that part's text), so its node is emptied and the rest keeps its own node.
 if(c<k){S.fbShort++;for(i=0;i<k;i++){if(vals[i]===undefined)vals[i]='';}}
 return vals;}
function strip(t){return unent(t.replace(/<\/?\s*a\s*\d+\s*>/gi,'')).replace(/\s+/g,' ').replace(/\s+([.,;:!?)\]%])/g,'$1').trim();}
function ltr(u){if(KEEP_DIR)return;var el=u.el;if(!el||el.__velaDir||!el.getAttribute)return;
 var cs=getComputedStyle(el);if(cs.direction!=='rtl')return;
 el.__velaDir={dir:el.getAttribute('dir'),ta:el.style.textAlign};S.dirs.push(el);
 el.setAttribute('dir','ltr');if(cs.textAlign==='right')el.style.textAlign='left';}
function apply(u){
 var tr=S.cache[u.k];if(tr===undefined||tr===null||tr===''){u.d=1;return;}
 var live=false,i;for(i=0;i<u.nodes.length;i++){if(!u.nodes[i].dead&&u.nodes[i].n.isConnected)live=true;}
 if(!live){u.d=1;return;}
 var vals=null;
 if(!u.tag){vals=[strip(tr)];}
 else{S.tagged++;vals=parse(tr,u.nodes.length);
  if(vals){for(i=0;i<vals.length;i++)vals[i]=unent(vals[i]);}
  else{S.fb++;var p=strip(tr),first=0;vals=[];
   for(i=0;i<u.nodes.length;i++)vals.push('');
   for(i=0;i<u.nodes.length;i++){if(u.nodes[i].n.parentElement===u.el){first=i;break;}}
   vals[first]=p;}}
 var pv='',pr=null;
 for(i=0;i<u.nodes.length;i++){var r=u.nodes[i];if(r.dead||!r.n.isConnected)continue;
  var v=vals[i]===''?'':r.lead+vals[i]+r.tail;
  if(u.tag&&pr&&v)v=sp(pv,v,pr,r)+v;
  r.t=v;write(r,v);if(v){pv=v;pr=r;}}
 u.on=true;u.d=0;ltr(u);}
function send(list){
 for(var i=0;i<list.length;i+=150){var part=list.slice(i,i+150);for(var j=0;j<part.length;j++)S.asked[part[j]]=1;
  S.seq++;VelaPageTr.translate(S.seq,JSON.stringify(part));}}
function run(){
 var t0=Date.now();scan();
 var vis=[],rest=[],seen={},any=false;
 for(var j=0;j<S.units.length;j++){var u=S.units[j];if(u.d||u.on)continue;
  if(Object.prototype.hasOwnProperty.call(S.cache,u.k)){apply(u);continue;}
  var k=u.k;if(S.asked[k]||seen[k])continue;seen[k]=1;(u.vis?vis:rest).push(k);}
 S.scanMs=Date.now()-t0;
 if(vis.length)send(vis);if(rest.length)send(rest);
 if(!vis.length&&!rest.length)VelaPageTr.translate(0,'[]');}
function watch(){
 if(S.obs)return;
 S.obs=new MutationObserver(function(rs){var go=false;
  for(var i=0;i<rs.length;i++){var r=rs[i];
   if(r.type==='characterData'){var rc=S.by.get(r.target);
    if(rc&&rc.t!==null){if(r.target.nodeValue===rc.t)continue;rc.dead=true;rc.t=null;S.seen.delete(r.target);}
    go=true;}else go=true;}
  if(go){clearTimeout(S.timer);S.timer=setTimeout(function(){if(S.on)run();},700);}});
 S.obs.observe(document.documentElement,{childList:true,subtree:true,characterData:true,attributes:true,attributeFilter:['class','hidden','open','aria-expanded']});}
window.__velaTr={
 sample:function(){var lang=document.documentElement.getAttribute('lang')||'';
  if(!lang){var m=document.querySelector('meta[http-equiv="content-language" i]');if(m)lang=m.getAttribute('content')||'';}
  var root=document.body;if(!root)return JSON.stringify({lang:lang,text:''});
  var w=document.createTreeWalker(root,NodeFilter.SHOW_TEXT,null),n,memo=new Map(),g=new Map(),cnt=0;
  while((n=w.nextNode())&&cnt<1500){var v=n.nodeValue;if(!v||!hasLetter(v))continue;var e=n.parentElement;
   if(!e||bad(e)||!e.getClientRects().length)continue;cnt++;if(e.closest&&e.closest(CHROME))continue;
   var b=blockOf(n,memo);g.set(b,(g.get(b)||'')+v.trim()+' ');}
  var arr=[];g.forEach(function(t){arr.push(t);});arr.sort(function(a,b){return b.length-a.length;});
  var t='';for(var i=0;i<arr.length&&t.length<900;i++)t+=arr[i];
  return JSON.stringify({lang:lang,text:t});},
 start:function(){S.on=true;for(var i=0;i<S.units.length;i++){if(!S.units[i].on)S.units[i].d=0;}watch();run();},
 part:function(id,m){for(var k in m){if(m[k]==='')continue;S.cache[k]=m[k];}
  for(var i=0;i<S.units.length;i++){var u=S.units[i];if(!u.on&&!u.d&&Object.prototype.hasOwnProperty.call(S.cache,u.k))apply(u);}},
 end:function(id){},
 count:function(){var n=0;for(var i=0;i<S.units.length;i++){if(S.units[i].on&&S.on)n++;}return n;},
 stats:function(){var on=0;for(var i=0;i<S.units.length;i++){if(S.units[i].on)on++;}
  return 'units='+S.units.length+' applied='+on+' tagged='+S.tagged+' plainFallback='+S.fb+' partial='+S.fbShort+' dup='+S.fbDup+' textNodes='+S.nodes+' scanMs='+S.scanMs;},
 stop:function(){S.on=false;clearTimeout(S.timer);
  for(var i=0;i<S.units.length;i++){var u=S.units[i];
   for(var j=0;j<u.nodes.length;j++){var r=u.nodes[j];if(r.t!==null&&r.n.isConnected&&read(r)===r.t)write(r,r.o);r.t=null;}
   u.on=false;u.d=0;}
  for(var d=0;d<S.dirs.length;d++){var el=S.dirs[d],s=el.__velaDir;if(!s)continue;
   if(s.dir===null)el.removeAttribute('dir');else el.setAttribute('dir',s.dir);el.style.textAlign=s.ta;el.__velaDir=null;}
  S.dirs=[];S.asked={};}
};
})();
"""
    }
}
