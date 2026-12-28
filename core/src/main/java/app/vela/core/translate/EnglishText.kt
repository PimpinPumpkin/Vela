package app.vela.core.translate

import app.vela.core.config.CalibrationStore
import app.vela.core.data.NoGoogle
import app.vela.core.data.OpenServiceDials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The translator's network seam: a GET, or a form POST when [form] is set. Null on any failure. */
fun interface TranslateHttp {
    suspend fun fetch(url: String, form: Map<String, String>?): String?
}

/**
 * English for a short official text in another language, such as an inspection result. Bing's web translator answers first: its
 * page hands every visitor a short-lived token, and a POST of one text returns the English and the language it was in. When it
 * gives nothing, Google's public translate address is asked, unless Google is off. One request per text, on demand, one at a
 * time, kept in memory. A text that already reads as English makes no request ([looksEnglish]).
 */
class EnglishText(
    private val http: TranslateHttp = OkTranslateHttp(),
    private val googleAllowed: () -> Boolean = { !NoGoogle.enabled },
    // Monotonic: a wall clock step backwards must not stretch the session or the pause.
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    internal class Session(val ig: String, val iid: String, val key: String, val token: String, val at: Long)

    private val mutex = Mutex()
    private var session: Session? = null
    private var pausedUntil = Long.MIN_VALUE
    private val seq = AtomicInteger()
    private val cache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > MAX_CACHED
    }

    /** The English of [text]; null when it is English already, is too long, or no translator answered. */
    suspend fun of(text: String): String? {
        val t = text.trim()
        if (t.isEmpty() || t.length > MAX_CHARS || looksEnglish(t)) return null
        return mutex.withLock {
            cache[t]?.let { return@withLock it.ifEmpty { null } }
            val got = withContext(Dispatchers.IO) { bing(t) ?: if (googleAllowed()) google(t) else null } ?: return@withLock null
            // The text unchanged, or English named as its language, is no translation; that is kept too, so it is asked once.
            val english = got.first.trim().takeIf { it.isNotEmpty() && it != t && !isEnglish(got.second) }.orEmpty()
            cache[t] = english
            english.ifEmpty { null }
        }
    }

    private suspend fun bing(text: String): Pair<String, String>? {
        if (clock() < pausedUntil) return null
        // A token refused early gets one fresh page before the pause starts.
        repeat(2) {
            val s = session?.takeIf { clock() - it.at < SESSION_MS } ?: http.fetch("$BING/translator?to=en", null)?.let { parsePage(it, clock()) } ?: return pause()
            session = s
            val url = "$BING/ttranslatev3?isVertical=1&IG=${s.ig}&IID=${s.iid}.${seq.incrementAndGet()}"
            http.fetch(url, mapOf("fromLang" to "auto-detect", "text" to text, "to" to "en", "token" to s.token, "key" to s.key))?.let { parseReply(it) }?.let { return it }
            session = null
        }
        return pause()
    }

    private fun pause(): Pair<String, String>? { pausedUntil = clock() + PAUSE_MS; return null }

    private suspend fun google(text: String): Pair<String, String>? =
        http.fetch("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=en&dt=t&q=${URLEncoder.encode(text, "UTF-8")}", null)?.let { parseGoogle(it) }

    companion object {
        const val MAX_CHARS = 1000
        private const val BING = "https://www.bing.com"
        private const val MAX_CACHED = 200
        private const val SESSION_MS = 25 * 60_000L
        private const val PAUSE_MS = 60_000L
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
        private val IG = Regex("""IG:"([A-F0-9]+)"""")
        private val IID = Regex("""data-iid="([^"]+)"""")
        private val ABUSE = Regex("""params_AbusePreventionHelper\s*=\s*\[(\d+),\s*"([^"]+)"""")

        /** One translator for the app: one session, one cache. */
        val shared: EnglishText by lazy { EnglishText() }

        /** The three values Bing's translator page embeds for its own script: request signature, instance id, and the key and token pair. */
        internal fun parsePage(html: String, now: Long): Session? {
            val ig = IG.find(html)?.groupValues?.get(1) ?: return null
            val iid = IID.find(html)?.groupValues?.get(1) ?: return null
            val ab = ABUSE.find(html) ?: return null
            return Session(ig, iid, ab.groupValues[1], ab.groupValues[2], now)
        }

        /** (English text, detected language code) from `[{"translations":[{"text":..}],"detectedLanguage":{"language":"ja"}}]`; null for anything else (an error object, a captcha). */
        internal fun parseReply(reply: String): Pair<String, String>? = runCatching {
            val first = (json.parseToJsonElement(reply) as? JsonArray)?.firstOrNull() as? JsonObject ?: return@runCatching null
            val translations = first["translations"] as? JsonArray
            val text = (translations?.firstOrNull() as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@runCatching null
            // A null or missing detectedLanguage keeps the translation; the text is still used.
            val detected = (first["detectedLanguage"] as? JsonObject)?.get("language")?.jsonPrimitive?.contentOrNull.orEmpty()
            text to detected
        }.getOrNull()

        private fun isEnglish(code: String) = code.equals("en", true) || code.startsWith("en-", true) || code.startsWith("en_", true)

        /** (English text, language code) from `[[["English","original",...],...],null,"de",...]`; null for anything else. */
        internal fun parseGoogle(reply: String): Pair<String, String>? = runCatching {
            val root = json.parseToJsonElement(reply) as? JsonArray ?: return@runCatching null
            val parts = (root.firstOrNull() as? JsonArray)?.mapNotNull { ((it as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull }.orEmpty()
            val text = parts.joinToString("").trim().takeIf { it.isNotEmpty() } ?: return@runCatching null
            text to (root.getOrNull(2) as? JsonPrimitive)?.contentOrNull.orEmpty()
        }.getOrNull()

        private val WORD = Regex("""[A-Za-z']+""")
        private val ENGLISH_WORDS = setOf(
            "the", "and", "is", "was", "were", "are", "a", "an", "to", "of", "it", "in", "for", "with", "very", "good", "great", "i", "we", "you",
            "this", "that", "my", "our", "but", "not", "had", "have", "has", "be", "so", "on", "at", "they", "their", "food", "place", "service",
            "staff", "nice", "best", "love", "loved", "friendly", "would", "will", "just", "here", "there", "as", "from", "all", "can", "if", "me",
        )

        /** The [ENGLISH_WORDS] that French, Spanish, Italian, Portuguese, German or Dutch also write: they prove nothing
         *  about the language ("On a adore ce service" is three of them out of five words). */
        private val SHARED_WORDS = setOf(
            "a", "an", "on", "in", "as", "me", "so", "i", "all", "at", "of", "we", "was", "had", "is", "will", "best", "but",
            "service", "place", "for", "be", "to", "it", "can", "if", "just", "has",
        )

        /** A cheap check that spares a request: no non-ASCII letter (code-point aware, so supplementary-plane scripts
         *  count), at least half the words are common English words, and at least one of them is a word other European
         *  languages do not share. Wrong in the safe direction: a doubtful text asks Bing once (cached), which answers
         *  "English, unchanged". Short foreign notes ("Muy bueno", "On a adore ce service") ask; a lone English word
         *  ("Nice!") does not. */
        fun looksEnglish(text: String): Boolean {
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                // A combining accent counts too: decomposed text ("The" + U+0301) would otherwise read as plain ASCII words.
                if (cp > 0x7F && (Character.isLetter(cp) || Character.getType(cp) == Character.NON_SPACING_MARK.toInt())) return false
                i += Character.charCount(cp)
            }
            val words = WORD.findAll(text).map { it.value.lowercase() }.toList()
            if (words.isEmpty()) return true
            if (words.count { it in ENGLISH_WORDS } * 100 < words.size * 50) return false
            return words.any { it in ENGLISH_WORDS && it !in SHARED_WORDS }
        }
    }
}

/** OkHttp transport with the browser name of the remote settings; the addresses follow `openDataUrls`. */
class OkTranslateHttp : TranslateHttp {
    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build()
    }

    override suspend fun fetch(url: String, form: Map<String, String>?): String? {
        val at = OpenServiceDials.openDataUrl(url) ?: return null
        val req = Request.Builder().url(at).header("User-Agent", CalibrationStore.latest.userAgent).header("Accept-Language", "en-US,en;q=0.9")
        if (form != null) req.header("Referer", "https://www.bing.com/translator").post(FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build())
        return try {
            client.newCall(req.build()).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}
