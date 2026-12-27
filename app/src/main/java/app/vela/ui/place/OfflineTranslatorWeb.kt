package app.vela.ui.place

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.vela.core.phototext.OfflineAddonPack
import app.vela.core.phototext.OfflinePhotoPolicy
import app.vela.ui.MemoryPressure
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/**
 * The offline translator: Bergamot (Firefox's on-device translation engine) as its WASM build in a hidden WebView.
 * 30 lines take about a second, and the first translation 3 to 5 seconds more. The WebView is created on
 * the first translation, never at app start, and destroyed after [OfflinePhotoPolicy.IDLE_RELEASE_MS] unused or on a
 * severe trim (its renderer peaks at 0.6 to 0.8 GB while a model loads). Every file comes from the add-on folder
 * through [ORIGIN]; any other request is refused, so the page can reach nothing off the phone.
 */
internal object OfflineTranslatorWeb {
    private const val ORIGIN = "https://appassets.androidplatform.net"
    private const val PAGE = "$ORIGIN/vela-mt/index.html"
    private const val LOAD_TIMEOUT_MS = 60_000L
    private const val TRANSLATE_TIMEOUT_MS = 90_000L

    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var ready: CompletableDeferred<Unit>? = null
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<List<String>>>()
    private val nextId = AtomicInteger(1)
    private val inFlight = AtomicInteger(0)
    private var releaser: AutoCloseable? = null
    private val reap = Runnable { if (inFlight.get() == 0) destroy() }

    /** Translates [texts] with [pack]; the result has one entry per input, in order. Throws on failure or timeout. */
    suspend fun translate(context: Context, pack: OfflineAddonPack, texts: List<String>): List<String> {
        if (texts.isEmpty()) return emptyList()
        inFlight.incrementAndGet()
        try {
            val loaded = withContext(Dispatchers.Main) {
                main.removeCallbacks(reap)
                ensureWeb(context.applicationContext)
            }
            withTimeout(LOAD_TIMEOUT_MS) { loaded.await() }
            val id = nextId.getAndIncrement()
            val done = CompletableDeferred<List<String>>()
            pending[id] = done
            try {
                val arg = JSONObject().put("id", id).put("from", pack.from).put("to", pack.to)
                    .put("dir", pack.files.first { it.path.endsWith("model.bin") }.path.substringBeforeLast('/'))
                    // One vocabulary for both sides, or the source's then the target's.
                    .put("vocabs", JSONArray(pack.files.filter { it.path.endsWith(".spm") }.map { it.path.substringAfterLast('/') }))
                    .put("texts", JSONArray(texts)).toString()
                withContext(Dispatchers.Main) { web?.evaluateJavascript("velaTranslate($arg)", null) ?: error("translator gone") }
                return withTimeout(TRANSLATE_TIMEOUT_MS) { done.await() }
            } finally {
                pending.remove(id)
            }
        } finally {
            inFlight.decrementAndGet()
            main.removeCallbacks(reap)
            main.postDelayed(reap, OfflinePhotoPolicy.IDLE_RELEASE_MS)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWeb(app: Context): CompletableDeferred<Unit> {
        web?.let { return ready!! }
        val root = OfflinePhotoAddon.root(app)
        val r = CompletableDeferred<Unit>()
        ready = r
        val w = WebView(app)
        w.settings.javaScriptEnabled = true
        w.settings.allowFileAccess = false
        w.settings.allowContentAccess = false
        w.settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        // A detached WebView still runs script; give it a size so the engine does not treat it as zero-area.
        w.layout(0, 0, 1, 1)
        w.addJavascriptInterface(Bridge, "VelaMt")
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                serve(root, request.url.toString())
        }
        web = w
        if (releaser == null) {
            releaser = MemoryPressure.register { level -> if (MemoryPressure.isSevere(level)) main.post { if (inFlight.get() == 0) destroy() } }
        }
        w.loadUrl(PAGE)
        android.util.Log.i(PHOTO_TRANSLATE_TAG, "offline translator web view created")
        return r
    }

    /** Destroys the WebView and fails anything still waiting. Main thread. */
    fun destroy() {
        val w = web ?: return
        web = null
        ready?.completeExceptionally(IllegalStateException("translator released")); ready = null
        pending.values.forEach { it.completeExceptionally(IllegalStateException("translator released")) }
        runCatching { w.stopLoading(); w.removeJavascriptInterface("VelaMt"); w.destroy() }
        android.util.Log.i(PHOTO_TRANSLATE_TAG, "offline translator released")
    }

    /** Answers the page's requests from the add-on folder; anything outside it, or any other host, is a 403. */
    internal fun serve(root: File, url: String): WebResourceResponse {
        val path = url.substringAfter("$ORIGIN/", "").substringBefore('?').substringBefore('#')
        if (!url.startsWith("$ORIGIN/")) return refuse()
        if (path == "vela-mt/index.html") return ok("text/html", PAGE_HTML.toByteArray())
        val rel = path.removePrefix("vela-mt/addon/")
        if (rel == path || !app.vela.core.phototext.OfflinePhotoManifest.safePath(rel)) return refuse()
        val f = File(root, rel)
        if (!f.isFile) return refuse()
        val mime = when {
            rel.endsWith(".js") -> "text/javascript"
            rel.endsWith(".wasm") -> "application/wasm" // instantiateStreaming refuses any other type
            else -> "application/octet-stream"
        }
        return WebResourceResponse(mime, null, 200, "OK", mapOf("Access-Control-Allow-Origin" to ORIGIN), f.inputStream())
    }

    private fun ok(mime: String, bytes: ByteArray) = WebResourceResponse(mime, "utf-8", ByteArrayInputStream(bytes))
    private fun refuse() = WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private object Bridge {
        @JavascriptInterface fun ready() { main.post { ready?.complete(Unit) } }

        @JavascriptInterface fun loadFailed(msg: String) {
            android.util.Log.w(PHOTO_TRANSLATE_TAG, "offline translator load failed: $msg")
            main.post { ready?.completeExceptionally(IllegalStateException(msg)) }
        }

        @JavascriptInterface fun done(id: Int, json: String) {
            val arr = runCatching { JSONArray(json) }.getOrNull()
            val out = if (arr == null) null else List(arr.length()) { arr.optString(it) }
            if (out == null) pending[id]?.completeExceptionally(IllegalStateException("bad reply"))
            else pending[id]?.complete(out)
        }

        @JavascriptInterface fun failed(id: Int, msg: String) {
            android.util.Log.w(PHOTO_TRANSLATE_TAG, "offline translate failed: $msg")
            pending[id]?.completeExceptionally(IllegalStateException(msg))
        }
    }

    /** The glue page: Bergamot's own translator.js with a backing that reads the pack's files from the add-on folder. */
    private val PAGE_HTML = """
<!doctype html><html><head><meta charset="utf-8"></head><body><script type="module">
import {BatchTranslator, TranslatorBacking} from './addon/engine/translator.js';
const models = new Map();
class LocalBacking extends TranslatorBacking {
  async loadModelRegistery() { return []; }
  async loadTranslationModel({from, to}) {
    const {dir, vocabs} = models.get(from + to);
    const f = async (n) => { const r = await fetch('./addon/' + dir + '/' + n); if (!r.ok) throw new Error(n + ' ' + r.status); return r.arrayBuffer(); };
    return {model: await f('model.bin'), shortlist: await f('lex.bin'), vocabs: await Promise.all(vocabs.map(f)), config: {}};
  }
  async getModels({from, to}) { return [{from, to}]; }
}
let tr = null;
try {
  tr = new BatchTranslator({workers: 1, batchSize: 8}, new LocalBacking({downloadTimeout: 0}));
  VelaMt.ready();
} catch (e) { VelaMt.loadFailed(String(e && e.stack || e)); }
window.velaTranslate = async (req) => {
  try {
    models.set(req.from + req.to, {dir: req.dir, vocabs: req.vocabs});
    const rs = await Promise.all(req.texts.map((t) => tr.translate({from: req.from, to: req.to, text: t, html: false})));
    VelaMt.done(req.id, JSON.stringify(rs.map((r) => r.target.text)));
  } catch (e) { VelaMt.failed(req.id, String(e && e.stack || e)); }
};
</script></body></html>
"""
}
