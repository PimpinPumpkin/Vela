package app.vela.ui.place

import app.vela.core.phototext.LanguageHint
import app.vela.core.phototext.OfflinePhotoPolicy
import app.vela.core.config.CalibrationStore
import app.vela.core.net.GoogleUsage
import app.vela.core.placedata.BingTranslator
import app.vela.ui.AppLocale
import app.vela.ui.GoogleFree
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray

/** One engine of a page's chain: [run] takes lines joined by a newline and returns the translation of the whole text, or null when the engine failed. */
internal class LineEngine(
    val name: String,
    val maxChars: Int,
    val maxLines: Int,
    /** A request slower than this counts as a failure while another engine is left to take over (0 = wait for the engine's own timeout). */
    val timeoutMs: Long = 0,
    val run: suspend (String) -> String?,
)

internal object PageBatching {
    class Plan(val batches: List<List<String>>, val oversize: List<String>)

    /** Greedy batches in order, each within [maxChars] (the lines plus their newlines) and [maxLines]; a line longer than [maxChars] alone goes to [Plan.oversize]. */
    fun plan(lines: List<String>, maxChars: Int, maxLines: Int): Plan {
        val batches = ArrayList<List<String>>()
        val over = ArrayList<String>()
        var cur = ArrayList<String>()
        var len = 0
        for (l in lines) {
            if (l.length > maxChars) { over += l; continue }
            if (cur.isNotEmpty() && (len + 1 + l.length > maxChars || cur.size >= maxLines)) { batches += cur; cur = ArrayList(); len = 0 }
            len += l.length + if (cur.isEmpty()) 0 else 1
            cur += l
        }
        if (cur.isNotEmpty()) batches += cur
        return Plan(batches, over)
    }

    /** The [count] translated lines of an engine's reply, or null when the engine merged or split lines. */
    fun split(reply: String, count: Int): List<String>? {
        val parts = reply.trim().split('\n').map { it.trim() }
        return parts.takeIf { it.size == count }
    }
}

/**
 * The translator chain of ONE page: batches of lines (a block each, inline parts marked with `<aN>` tags) go to the current engine,
 * a few requests at once. An engine that fails is dropped for the rest of the page (the next engine takes the failed lines and every
 * later batch), so Bing is not retried for each batch after it failed once. A reply with a different number of lines is split in
 * halves until the lines match. Logs counts, sizes and milliseconds only, never text.
 */
internal class PageEngine(
    private val engines: List<LineEngine>,
    concurrency: Int = 3,
    private val log: (String) -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val gate = Semaphore(concurrency)
    @Volatile private var cur = 0

    /** The engine the next batch goes to ("bing", "google"), or "none" once every engine failed on this page. */
    val engineName: String get() = engines.getOrNull(cur)?.name ?: "none"

    /**
     * Translates the distinct [lines]; every finished batch goes to [onPart] at once (null = the engine returned the line unchanged).
     * Returns the lines no engine could translate.
     */
    suspend fun run(lines: List<String>, onPart: (Map<String, String?>) -> Unit): List<String> = runFrom(0, lines, onPart)

    private fun drop(idx: Int) {
        synchronized(this) { if (cur == idx) { cur = idx + 1; log("engine ${engines[idx].name} dropped for this page") } }
    }

    private suspend fun runFrom(start: Int, lines: List<String>, onPart: (Map<String, String?>) -> Unit): List<String> {
        val lost = ArrayList<String>()
        var pending = lines
        var i = start
        while (pending.isNotEmpty()) {
            i = maxOf(i, cur)
            val idx = i
            val e = engines.getOrNull(idx) ?: return lost + pending
            val plan = PageBatching.plan(pending, e.maxChars, e.maxLines)
            val failed = java.util.concurrent.ConcurrentLinkedQueue<String>()
            coroutineScope {
                for (b in plan.batches) launch {
                    gate.acquire()
                    try {
                        // An engine another batch just dropped is not asked again: its lines wait for the next engine.
                        val got = if (cur > idx) null else batch(e, b)
                        if (got == null) { failed.addAll(b); drop(idx) } else onPart(got)
                    } finally { gate.release() }
                }
            }
            // A line this engine cannot take (too long) goes on to the next engine without dropping this one.
            if (plan.oversize.isNotEmpty()) lost += runFrom(idx + 1, plan.oversize, onPart)
            pending = failed.toList()
            i = idx + 1
        }
        return lost
    }

    private suspend fun batch(e: LineEngine, lines: List<String>): Map<String, String?>? {
        val joined = lines.joinToString("\n")
        val t0 = clock()
        val hasNext = engines.indexOf(e) < engines.size - 1
        val reply = try {
            if (e.timeoutMs > 0 && hasNext) withTimeoutOrNull(e.timeoutMs) { e.run(joined) } else e.run(joined)
        } catch (x: CancellationException) { throw x } catch (x: Exception) { null }
        log("request engine=${e.name} lines=${lines.size} chars=${joined.length} ms=${clock() - t0} ok=${reply != null}")
        if (reply == null) return null
        val parts = PageBatching.split(reply, lines.size)
        if (parts == null) {
            if (lines.size == 1) return mapOf(lines[0] to reply.replace('\n', ' ').trim().takeIf { it.isNotBlank() && it != lines[0] })
            log("lines mismatch engine=${e.name} sent=${lines.size} got=${reply.trim().split('\n').size}: split")
            val mid = lines.size / 2
            val a = batch(e, lines.subList(0, mid)) ?: return null
            val b = batch(e, lines.subList(mid, lines.size)) ?: return null
            return a + b
        }
        return lines.indices.associate { lines[it] to parts[it].takeIf { p -> p.isNotBlank() && p != lines[it] } }
    }
}

/** The engines a page's text goes to, one after the other. */
internal object PageTranslation {
    /** Bing answers a batch in about a second; a slower one goes to Google, so the first screen does not wait. */
    private const val BING_TIMEOUT_MS = 2500L

    /** Set once by the application. */
    @Volatile var appContext: android.content.Context? = null

    /** Bing's web translator, then Google's public one (never with "Use Vela without Google"), then a language that was
     *  downloaded for photos, which needs no connection. [onLanguage] hears the language Bing or Google says a text was in. */
    fun engine(http: OkHttpClient, log: (String) -> Unit, onLanguage: (String) -> Unit = {}): PageEngine {
        val to = AppLocale.effective().language
        val bing = BingTranslator(http)
        val list = mutableListOf(LineEngine("bing", BingTranslator.MAX_CHARS - 50, 40, BING_TIMEOUT_MS) { bing.translate(it, to, onLanguage) })
        if (!GoogleFree.on.value) {
            list += LineEngine("google", 3500, 80) { text -> withContext(Dispatchers.IO) { google(http, text, to, onLanguage) } }
        }
        appContext?.let { app ->
            if (to == "en" && OfflinePhotoAddon.installedTranslators(app).isNotEmpty()) list += LineEngine("phone", 2000, 40) { onPhone(app, it) }
        }
        return PageEngine(list, log = log)
    }

    private suspend fun onPhone(context: android.content.Context, text: String): String? {
        val lines = text.split('\n')
        val pack = OfflinePhotoPolicy.packFor(
            OfflinePhotoPolicy.photoScript(lines), "en", OfflinePhotoAddon.installedTranslators(context), LanguageHint(null, emptyList(), lines),
        ) ?: return null
        val out = OfflineTranslatorWeb.translate(context, pack, lines)
        return out.takeIf { it.size == lines.size }?.joinToString("\n")
    }

    private fun google(http: OkHttpClient, text: String, to: String, onLanguage: (String) -> Unit): String? {
        GoogleUsage.record("translate")
        val url = CalibrationStore.latest.translateUrl.replace("{TO}", if (to == "he") "iw" else to)
        val request = Request.Builder().url(url).header("User-Agent", CalibrationStore.latest.userAgent)
            .post(FormBody.Builder().add("q", text).build()).build()
        val reply = http.newCall(request).execute().use { if (it.isSuccessful) it.body?.string() else null } ?: return null
        return parseGoogle(reply)?.also { parseGoogleLanguage(reply)?.let(onLanguage) }
    }

    /** `[[["Our brunch is back","Notre brunch est de retour",..],..],null,"fr"]`: the joined segments. */
    internal fun parseGoogle(reply: String): String? = runCatching {
        val segments = JSONArray(reply).getJSONArray(0)
        buildString { for (i in 0 until segments.length()) append(segments.optJSONArray(i)?.optString(0).orEmpty()) }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    internal fun parseGoogleLanguage(reply: String): String? = runCatching { JSONArray(reply).optString(2) }.getOrNull()?.takeIf { LANGUAGE.matches(it) }

    private val LANGUAGE = Regex("[a-zA-Z]{2,3}(-[A-Za-z]{2,4})?")
}
